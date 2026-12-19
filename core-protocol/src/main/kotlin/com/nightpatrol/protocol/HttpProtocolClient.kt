package com.nightpatrol.protocol

import com.nightpatrol.domain.engine.SessionEvaluator
import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.AuthStage
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.SessionState
import com.nightpatrol.domain.port.AddKqInfoRequest
import com.nightpatrol.domain.port.AddKqInfoResponse
import com.nightpatrol.domain.port.ProtocolClient
import com.nightpatrol.protocol.cas.BoundedSliderRunner
import com.nightpatrol.protocol.cas.CasCrypto
import com.nightpatrol.protocol.cas.CasHtmlParser
import com.nightpatrol.protocol.cas.SliderChallengePort
import com.nightpatrol.protocol.cas.SliderVerifyOutcome
import com.nightpatrol.protocol.config.ProtocolEndpoints
import com.nightpatrol.protocol.kq.AddKqInfoSerializer
import com.nightpatrol.protocol.kq.KqInfoParser
import com.nightpatrol.protocol.session.PerAccountCookieStore
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class HttpProtocolClient(
    private val endpoints: ProtocolEndpoints = ProtocolEndpoints(),
    private val cookieStore: PerAccountCookieStore = PerAccountCookieStore(),
    private val sliderPort: SliderChallengePort = SliderChallengePort { _, _ -> SliderVerifyOutcome.Passed("") },
    private val rememberMeProvider: () -> Boolean = { false },
    private val debugLog: (String) -> Unit = {},
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build(),
) : ProtocolClient {
    private val sessionEvaluator = SessionEvaluator(KqInfoParser)
    private val sliderRunner = BoundedSliderRunner(sliderPort)

    override fun probeKqInfo(accountId: String): HttpProbeResponse {
        val client = clientFor(accountId, followRedirects = false)
        val request = Request.Builder()
            .url(endpoints.getKqInfoUrl)
            .post("data=%7B%7D".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("User-Agent", endpoints.userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Encoding", "identity")
            .header("Connection", "close")
            .header("Origin", "https://xg.sdxiehe.edu.cn")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", endpoints.refererUrl)
            .build()

        debugLog("PROBE url=${request.url} cookies=${cookieStore.jarFor(accountId).loadForRequest(request.url).map { "${it.name}(${it.path})" }}")
        for (attempt in 1..2) {
            try {
                client.newCall(request).execute().use { resp ->
                    val body = resp.body?.string()
                    debugLog("PROBE RESP(attempt=$attempt) code=${resp.code} loc=${resp.header("Location")} bodyLen=${body?.length ?: 0} body=${body?.take(200)}")
                    return HttpProbeResponse(
                        statusCode = resp.code,
                        locationHeader = resp.header("Location"),
                        body = body,
                    )
                }
            } catch (e: IOException) {
                debugLog("PROBE ERR(attempt=$attempt) ${e::class.java.simpleName}: ${e.message}")
                if (attempt == 2) {
                    val fallback = probeViaUrlConnection(accountId, request.url)
                    if (fallback != null) return fallback
                    return HttpProbeResponse(
                        statusCode = 0,
                        networkError = e.message ?: e::class.java.simpleName,
                    )
                }
                Thread.sleep(300)
            }
        }
        return HttpProbeResponse(statusCode = 0, networkError = "probe exhausted")
    }

    override fun loginWithCas(accountId: String, studentId: String, password: String): AuthResult {
        // Clear stale cookies before fresh CAS login.
        cookieStore.clear(accountId)

        val encodedService = URLEncoder.encode(endpoints.serviceUrl, StandardCharsets.UTF_8.name())
        val casUrlWithService = "${endpoints.casLoginUrl}?service=$encodedService"
        val noRedirectClient = clientFor(accountId, followRedirects = false)
        val redirectClient = clientFor(accountId, followRedirects = true)

        // 1. PAGE: fetch CAS login page & parse form fields
        val pageHtml = try {
            val pageReq = Request.Builder()
                .url(casUrlWithService)
                .get()
                .header("User-Agent", endpoints.userAgent)
                .build()
            redirectClient.newCall(pageReq).execute().use { resp ->
                debugLog("PAGE url=${resp.request.url} code=${resp.code} cookies=${cookieStore.jarFor(accountId).loadForRequest(resp.request.url).map { "${it.name}=${it.value.take(8)}..(${it.path})" }}")
                if (!resp.isSuccessful) {
                    return AuthResult.Failure(AuthStage.PAGE, "登录页返回 HTTP ${resp.code}")
                }
                resp.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            return AuthResult.Failure(AuthStage.PAGE, "获取登录页失败: ${e.message}")
        }

        val formFields = CasHtmlParser.parseLoginForm(pageHtml)
            ?: return AuthResult.Failure(AuthStage.PAGE, "未能从登录页解析 pwdEncryptSalt 或 execution")

        // 2. SLIDER: bounded retries (puzzle refresh only, never retry credentials)
        val sliderResult = sliderRunner.execute(redirectClient, studentId)
        val captchaToken = when (sliderResult) {
            is SliderVerifyOutcome.Passed -> sliderResult.captchaToken
            is SliderVerifyOutcome.Failed -> {
                return AuthResult.Failure(AuthStage.SLIDER, sliderResult.reason, credentialsRejected = false)
            }
        }

        // 3. LOGIN: POST to CAS with ?service=... and exact 8 fields (NO rememberMe)
        val encryptedPassword = try {
            CasCrypto.encryptPassword(password, formFields.pwdEncryptSalt)
        } catch (e: Exception) {
            return AuthResult.Failure(AuthStage.LOGIN, "密码加密失败: ${e.message}", credentialsRejected = false)
        }

        val useRememberMe = rememberMeProvider()
        val loginBodyBuilder = FormBody.Builder()
            .add("username", studentId)
            .add("password", encryptedPassword)
            .add("captcha", captchaToken)
            .add("_eventId", formFields.eventId)
            .add("cllt", formFields.cllt)
            .add("dllt", formFields.dllt)
            .add("lt", formFields.lt)
            .add("execution", formFields.execution)
        if (useRememberMe) {
            loginBodyBuilder.add("rememberMe", "on")
        }
        val loginBody = loginBodyBuilder.build()

        val loginResp = try {
            val loginReq = Request.Builder()
                .url(casUrlWithService)
                .post(loginBody)
                .header("User-Agent", endpoints.userAgent)
                .header("Referer", casUrlWithService)
                .build()
            debugLog("LOGIN POST url=${loginReq.url} exec=${formFields.execution} dllt=${formFields.dllt} cllt=${formFields.cllt} lt=${formFields.lt.take(12)} cookies=${cookieStore.jarFor(accountId).loadForRequest(loginReq.url).map { it.name }}")
            noRedirectClient.newCall(loginReq).execute().use { resp ->
                debugLog("LOGIN RESP code=${resp.code} loc=${resp.header("Location")}")
                Triple(resp.code, resp.header("Location"), resp.body?.string().orEmpty())
            }
        } catch (e: IOException) {
            return AuthResult.Failure(AuthStage.LOGIN, "登录请求网络异常: ${e.message}")
        }

        val (loginCode, location, loginHtml) = loginResp
        if (loginCode !in 300..399 || location.isNullOrBlank()) {
            val rejected = CasHtmlParser.isCredentialRejectedHtml(loginHtml)
            val reason = if (rejected) "学号或密码被 CAS 拒绝" else "登录未返回 302 ticket (HTTP $loginCode)"
            return AuthResult.Failure(AuthStage.LOGIN, reason, credentialsRejected = rejected, retryable = !rejected)
        }
        if (location.contains("/authserver/login", ignoreCase = true) && !location.contains("ticket=", ignoreCase = true)) {
            return AuthResult.Failure(AuthStage.LOGIN, "CAS 重定向回登录页 ($location)", credentialsRejected = false)
        }

        // 4. TICKET: follow ticket redirect to service to establish app session
        val ticketUrl = casUrlWithService.toHttpUrl().resolve(location)?.toString() ?: location
        val indexHtml = try {
            val ticketReq = Request.Builder()
                .url(ticketUrl)
                .get()
                .header("User-Agent", endpoints.userAgent)
                .build()
            redirectClient.newCall(ticketReq).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val body = resp.body?.string().orEmpty()
                debugLog("TICKET RESP code=${resp.code} finalUrl=$finalUrl bodyLen=${body.length}")
                if (resp.code >= 400) {
                    return AuthResult.Failure(AuthStage.TICKET, "ticket 换取会话失败 HTTP ${resp.code}")
                }
                if (finalUrl.contains("/authserver/login", ignoreCase = true) || CasHtmlParser.parseLoginForm(body) != null) {
                    return AuthResult.Failure(AuthStage.TICKET, "ticket 换取落回 CAS 登录页 ($finalUrl)")
                }
                body
            }
        } catch (e: IOException) {
            return AuthResult.Failure(AuthStage.TICKET, "ticket 换取网络异常: ${e.message}")
        }

        // 4.5 EMAP ROLE INIT: mimic MOB_INIT.getUserRoles -> setAppRole when index.do is EMAP shell
        initializeEmapRoleIfPresent(noRedirectClient, indexHtml)

        // 5. SESSION: mandatory getKqInfo readback (never trust 302 alone)
        val probe = probeKqInfo(accountId)
        val eval = sessionEvaluator.evaluate(probe)
        val snap = eval.snapshot
        return if (eval.state == SessionState.VALID && snap != null) {
            AuthResult.Success(snap)
        } else {
            AuthResult.Failure(AuthStage.SESSION, "getKqInfo 回读未生效: ${eval.reason}")
        }
    }

    override fun submitAddKqInfo(accountId: String, request: AddKqInfoRequest): AddKqInfoResponse {
        val client = clientFor(accountId, followRedirects = false)
        val formBody = AddKqInfoSerializer.toFormBody(request)
        val body = formBody.toRequestBody("application/x-www-form-urlencoded".toMediaType())

        val httpReq = Request.Builder()
            .url(endpoints.addKqInfoUrl)
            .post(body)
            .header("User-Agent", endpoints.userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", endpoints.refererUrl)
            .build()

        debugLog("SUBMIT addKqInfo addr=${request.kqwzxx} jdzb=${request.jdzb} wdzb=${request.wdzb}")
        return try {
            client.newCall(httpReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                debugLog("SUBMIT RESP code=${resp.code} body=${raw.take(200)}")
                if (!resp.isSuccessful) {
                    return AddKqInfoResponse(code = -1, message = "HTTP ${resp.code}")
                }
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (json == null) {
                    AddKqInfoResponse(code = -1, message = "非 JSON 响应: ${raw.take(120)}")
                } else {
                    val codeVal = when (val c = json.opt("code")) {
                        is Number -> c.toInt()
                        is String -> c.toIntOrNull() ?: -1
                        else -> -1
                    }
                    AddKqInfoResponse(
                        code = codeVal,
                        message = json.optString("msg").ifBlank { json.optString("message").ifBlank { null } },
                    )
                }
            }
        } catch (e: IOException) {
            debugLog("SUBMIT ERR ${e::class.java.simpleName}: ${e.message}")
            AddKqInfoResponse(code = -1, networkError = e.message ?: e::class.java.simpleName)
        }
    }

    private fun initializeEmapRoleIfPresent(client: OkHttpClient, indexHtml: String) {
        if (!indexHtml.contains("MOB_INIT.initPage") && !indexHtml.contains("WIS_CONFIG")) return
        val appId = Regex("""APPID:\s*"([^"]+)"""").find(indexHtml)?.groupValues?.get(1) ?: "5405362541914944"
        val appName = Regex("""APPNAME:\s*"([^"]+)"""").find(indexHtml)?.groupValues?.get(1) ?: "swmzncqapp"
        try {
            val rolesPayload = "data=" + URLEncoder.encode("""{"APPID":"$appId"}""", StandardCharsets.UTF_8.name())
            val rolesReq = Request.Builder()
                .url(endpoints.getUserRolesUrl)
                .post(rolesPayload.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .header("User-Agent", endpoints.userAgent)
                .header("Accept", "application/json, text/plain, */*")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", endpoints.refererUrl)
                .build()
            val roleId = client.newCall(rolesReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                debugLog("EMAP getUserRoles code=${resp.code} body=${raw.take(200)}")
                if (!resp.isSuccessful) return
                val arr = runCatching { JSONObject(raw).optJSONArray("data") }.getOrNull() ?: return
                if (arr.length() == 0) return
                arr.getJSONObject(0).optString("ROLEID").ifBlank { return }
            }

            val setPayload = "data=" + URLEncoder.encode(
                """{"APPID":"$appId","APPNAME":"$appName","ROLEID":"$roleId"}""",
                StandardCharsets.UTF_8.name(),
            )
            val setReq = Request.Builder()
                .url(endpoints.setAppRoleUrl)
                .post(setPayload.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .header("User-Agent", endpoints.userAgent)
                .header("Accept", "application/json, text/plain, */*")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", endpoints.refererUrl)
                .build()
            client.newCall(setReq).execute().use { resp ->
                debugLog("EMAP setAppRole code=${resp.code} body=${resp.body?.string()?.take(150)}")
            }
        } catch (e: Exception) {
            debugLog("EMAP role init err: ${e.message}")
        }
    }

    private fun probeViaUrlConnection(accountId: String, url: okhttp3.HttpUrl): HttpProbeResponse? {
        return try {
            val conn = (java.net.URL(url.toString()).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                doOutput = true
                val cookieHeader = cookieStore.jarFor(accountId).loadForRequest(url)
                    .joinToString("; ") { "${it.name}=${it.value}" }
                if (cookieHeader.isNotEmpty()) setRequestProperty("Cookie", cookieHeader)
                setRequestProperty("User-Agent", endpoints.userAgent)
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("Referer", endpoints.refererUrl)
            }
            conn.outputStream.use { it.write("data=%7B%7D".toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            debugLog("PROBE URLCONN code=$code loc=$loc bodyLen=${body?.length ?: 0} body=${body?.take(200)}")
            HttpProbeResponse(statusCode = code, locationHeader = loc, body = body)
        } catch (e: Exception) {
            debugLog("PROBE URLCONN ERR ${e::class.java.simpleName}: ${e.message}")
            null
        }
    }

    private fun clientFor(accountId: String, followRedirects: Boolean): OkHttpClient {
        return baseClient.newBuilder()
            .cookieJar(cookieStore.jarFor(accountId))
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .build()
    }
}
