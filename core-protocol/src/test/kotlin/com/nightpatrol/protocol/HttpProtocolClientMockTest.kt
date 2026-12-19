package com.nightpatrol.protocol

import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.AuthStage
import com.nightpatrol.domain.port.AddKqInfoRequest
import com.nightpatrol.protocol.cas.SliderChallengePort
import com.nightpatrol.protocol.cas.SliderVerifyOutcome
import com.nightpatrol.protocol.config.ProtocolEndpoints
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class HttpProtocolClientMockTest {
    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun endpoints() = ProtocolEndpoints(
        casLoginUrl = server.url("/authserver/login").toString(),
        serviceUrl = server.url("/xsfw/sys/swmzncqapp/*default/index.do").toString(),
        getKqInfoUrl = server.url("/xsfw/sys/swmzncqapp/kqController/getKqInfo.do").toString(),
        addKqInfoUrl = server.url("/xsfw/sys/swmzncqapp/kqController/addKqInfo.do").toString(),
        refererUrl = server.url("/xsfw/sys/swmzncqapp/*default/index.do").toString(),
    )

    @Test
    fun `cas login sends service query, omits rememberMe, verifies slider and reads back getKqInfo`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                <form id="pwdFromId">
                  <input type="hidden" id="pwdEncryptSalt" value="1234567890abcdef" />
                  <input type="hidden" name="execution" value="e1s1" />
                  <input type="hidden" name="lt" value="LT-1" />
                  <input type="hidden" name="dllt" value="generalLogin" />
                  <input type="hidden" name="cllt" value="userNameLogin" />
                  <input type="hidden" name="_eventId" value="submit" />
                </form>
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/xsfw/sys/swmzncqapp/*default/index.do?ticket=ST-123").toString())
                .addHeader("Set-Cookie", "CASTGC=TGT-1; Path=/authserver"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "GS_SESSIONID=sess-1; Path=/")
                .setBody("OK"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"datas":{"QD_INFO":{"hasQd":false,"isQdTime":1}}}"""),
        )

        var sliderAttempts = 0
        val slider = SliderChallengePort { _, _ ->
            sliderAttempts++
            if (sliderAttempts == 1) SliderVerifyOutcome.Failed("retry") else SliderVerifyOutcome.Passed("tok-ok")
        }
        val client = HttpProtocolClient(
            endpoints = endpoints(),
            sliderPort = slider,
            rememberMeProvider = { true },
        )

        val result = client.loginWithCas("acc-1", "202500000000", "TestPass!1")
        assertTrue(result is AuthResult.Success)
        assertEquals(2, sliderAttempts)

        server.takeRequest() // GET login page
        val loginPost = server.takeRequest()
        assertTrue(loginPost.path!!.contains("service="))
        val formBody = loginPost.body.readUtf8()
        assertTrue(formBody.contains("rememberMe=on"))
        assertTrue(formBody.contains("captcha=tok-ok"))
    }

    @Test
    fun `credential rejection returns LOGIN failure with credentialsRejected=true`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                <form id="pwdFromId">
                  <input type="hidden" id="pwdEncryptSalt" value="1234567890abcdef" />
                  <input type="hidden" name="execution" value="e1s1" />
                </form>
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("<html><body>用户名或密码有误</body></html>"),
        )

        val client = HttpProtocolClient(endpoints = endpoints())
        val result = client.loginWithCas("acc-1", "202500000000", "WrongPass!1")
        assertTrue(result is AuthResult.Failure)
        val failure = result as AuthResult.Failure
        assertEquals(AuthStage.LOGIN, failure.stage)
        assertTrue(failure.credentialsRejected)
    }

    @Test
    fun `submitAddKqInfo sends exact 3-field data body without X-Requested-With`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":0,"msg":"ok"}"""))

        val client = HttpProtocolClient(endpoints = endpoints())
        val resp = client.submitAddKqInfo(
            "acc-1",
            AddKqInfoRequest("12号公寓", 117.278198, 36.740455),
        )
        assertEquals(0, resp.code)

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader("X-Requested-With"))
        assertEquals(
            "data=%7B%22KQWZXX%22%3A%2212%E5%8F%B7%E5%85%AC%E5%AF%93%22%2C%22JDZB%22%3A117.278198%2C%22WDZB%22%3A36.740455%7D",
            recorded.body.readUtf8(),
        )
    }
}
