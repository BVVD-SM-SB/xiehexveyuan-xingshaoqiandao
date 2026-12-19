package com.nightpatrol.protocol.cas

import com.nightpatrol.protocol.config.ProtocolEndpoints
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

data class SliderImagePixels(
    val width: Int,
    val height: Int,
    val argb: IntArray,
) {
    fun alphaAt(x: Int, y: Int): Int = (argb[y * width + x] ushr 24) and 0xFF

    fun lumaAt(x: Int, y: Int): Double {
        val p = argb[y * width + x]
        val r = (p ushr 16) and 0xFF
        val g = (p ushr 8) and 0xFF
        val b = p and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b
    }
}

fun interface ImagePixelDecoder {
    fun decode(bytes: ByteArray): SliderImagePixels?
}

data class TrackPoint(val a: Int, val b: Int, val c: Int)

object SliderGapFinder {
    private const val CANVAS_LENGTH = 280
    private const val ALPHA_OPAQUE = 200

    fun computeMoveLength(board: SliderImagePixels, piece: SliderImagePixels): Int? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1

        for (y in 0 until piece.height) {
            for (x in 0 until piece.width) {
                if (piece.alphaAt(x, y) < ALPHA_OPAQUE) continue
                if (x < left) left = x
                if (y < top) top = y
                if (x > right) right = x
                if (y > bottom) bottom = y
            }
        }
        if (right < left || bottom < top) return null

        val innerOffsets = ArrayList<IntArray>()
        val outerOffsets = ArrayList<IntArray>()
        val pw = right - left + 1
        val ph = bottom - top + 1

        for (dy in 0 until ph) {
            for (dx in 0 until pw) {
                val isOpaque = piece.alphaAt(left + dx, top + dy) >= ALPHA_OPAQUE
                if (isOpaque) {
                    innerOffsets.add(intArrayOf(dx, dy))
                } else {
                    // Check 2px neighborhood for ring around puzzle silhouette
                    var nearOpaque = false
                    loop@ for (oy in -2..2) {
                        for (ox in -2..2) {
                            val nx = left + dx + ox
                            val ny = top + dy + oy
                            if (nx in 0 until piece.width && ny in 0 until piece.height &&
                                piece.alphaAt(nx, ny) >= ALPHA_OPAQUE
                            ) {
                                nearOpaque = true
                                break@loop
                            }
                        }
                    }
                    if (nearOpaque) {
                        outerOffsets.add(intArrayOf(dx, dy))
                    }
                }
            }
        }
        if (innerOffsets.isEmpty() || outerOffsets.isEmpty()) return null

        var bestX = -1
        var bestScore = Double.NEGATIVE_INFINITY
        val maxSearchX = board.width - pw
        val yBase = top.coerceIn(0, (board.height - ph).coerceAtLeast(0))

        for (x in 0..maxSearchX) {
            var innerSum = 0.0
            for (off in innerOffsets) {
                innerSum += board.lumaAt(x + off[0], yBase + off[1])
            }
            var outerSum = 0.0
            for (off in outerOffsets) {
                outerSum += board.lumaAt(x + off[0], yBase + off[1])
            }
            val score = (outerSum / outerOffsets.size) - (innerSum / innerOffsets.size)
            if (score > bestScore) {
                bestScore = score
                bestX = x
            }
        }
        if (bestX < 0) return null

        val gapCss = bestX.toDouble() * CANVAS_LENGTH / board.width
        val pieceCss = left.toDouble() * CANVAS_LENGTH / board.width
        return (gapCss - pieceCss).roundToInt().coerceIn(1, 240)
    }
}

object SliderTrackGenerator {
    fun generate(distance: Int, seed: Long = System.nanoTime()): Pair<List<TrackPoint>, Int> {
        val rnd = Random(seed)
        val dragMs = rnd.nextInt(1150, 1480)
        val settleMs = rnd.nextInt(120, 240)
        val totalMs = dragMs + settleMs

        val overshoot = minOf(2.0 + rnd.nextDouble() * 3.0, (240 - distance).coerceAtLeast(0).toDouble())
        val drift = 2.0 + rnd.nextDouble() * 2.0

        val points = ArrayList<TrackPoint>()
        points.add(TrackPoint(0, 0, 0))

        var t = 0.0
        var lastT = 0.0
        var lastX = 0

        while (t < totalMs) {
            val step = 12.0 + rnd.nextDouble() * 20.0
            t = (t + step).coerceAtMost(totalMs.toDouble())
            val rawX = if (t <= dragMs) {
                val f = (t / dragMs).coerceIn(0.0, 1.0)
                // Ease-in-out cubic with slight overshoot near end
                val eased = if (f < 0.92) {
                    val u = f / 0.92
                    val cubic = if (u < 0.5) 4 * u * u * u else 1 - Math.pow(-2 * u + 2, 3.0) / 2.0
                    distance * cubic + overshoot * (u * u)
                } else {
                    distance + overshoot
                }
                eased
            } else {
                val g = ((t - dragMs) / settleMs).coerceIn(0.0, 1.0)
                distance + overshoot * (1.0 - g)
            }

            val ix = rawX.roundToInt()
            val iy = (drift * sin((t / totalMs) * 2 * PI) + (rnd.nextDouble() - 0.5)).roundToInt()
            val dt = (t - lastT).roundToInt().coerceAtLeast(1)
            if (ix != lastX || t >= totalMs) {
                points.add(TrackPoint(ix, iy, dt))
                lastX = ix
                lastT = t
            }
        }

        if (points.last().a != distance) {
            points.add(TrackPoint(distance, 0, rnd.nextInt(25, 60)))
        }
        return points to totalMs
    }

    fun buildSignPayload(moveLength: Int, tracks: List<TrackPoint>, canvasLength: Int = 280): String {
        val sb = StringBuilder(64 + tracks.size * 28)
        sb.append("{\"canvasLength\":").append(canvasLength)
        sb.append(",\"moveLength\":").append(moveLength)
        sb.append(",\"tracks\":[")
        tracks.forEachIndexed { idx, p ->
            if (idx > 0) sb.append(',')
            sb.append("{\"a\":").append(p.a).append(",\"b\":").append(p.b).append(",\"c\":").append(p.c).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }
}

class IdsSliderChallengeSolver(
    private val endpoints: ProtocolEndpoints,
    private val pixelDecoder: ImagePixelDecoder,
    private val debugLog: (String) -> Unit = {},
) : SliderChallengePort {

    override fun solve(client: OkHttpClient, studentId: String): SliderVerifyOutcome {
        val now = System.currentTimeMillis()
        val encodedUser = URLEncoder.encode(studentId, StandardCharsets.UTF_8.name())
        val referer = "${endpoints.casLoginUrl}?service=${URLEncoder.encode(endpoints.serviceUrl, StandardCharsets.UTF_8.name())}"

        // 1. Check whether captcha is needed + initialize slider page
        try {
            val checkReq = Request.Builder()
                .url("${endpoints.checkNeedCaptchaUrl}?username=$encodedUser&_=$now")
                .get()
                .header("User-Agent", endpoints.userAgent)
                .header("Referer", referer)
                .header("X-Requested-With", "XMLHttpRequest")
                .build()
            client.newCall(checkReq).execute().use { resp ->
                debugLog("SLIDER checkNeedCaptcha code=${resp.code} body=${resp.body?.string()?.take(100)}")
            }

            val toSliderReq = Request.Builder()
                .url("${endpoints.toSliderCaptchaUrl}?_=$now")
                .get()
                .header("User-Agent", endpoints.userAgent)
                .header("Referer", referer)
                .header("X-Requested-With", "XMLHttpRequest")
                .build()
            client.newCall(toSliderReq).execute().use { resp ->
                debugLog("SLIDER toSliderCaptcha code=${resp.code}")
            }

            // 2. Open slider puzzle
            val openAt = System.currentTimeMillis()
            val openReq = Request.Builder()
                .url("${endpoints.openSliderCaptchaUrl}?_=$openAt")
                .get()
                .header("User-Agent", endpoints.userAgent)
                .header("Referer", referer)
                .header("X-Requested-With", "XMLHttpRequest")
                .build()
            val openJson = client.newCall(openReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return SliderVerifyOutcome.Failed("openSliderCaptcha HTTP ${resp.code}")
                }
                JSONObject(resp.body?.string().orEmpty())
            }

            val smallBytes = Base64.getDecoder().decode(openJson.getString("smallImage"))
            val bigBytes = Base64.getDecoder().decode(openJson.getString("bigImage"))
            if (smallBytes.size < 16) {
                return SliderVerifyOutcome.Failed("smallImage 长度不足", retryable = false)
            }
            val safeSecure = String(smallBytes, smallBytes.size - 16, 16, StandardCharsets.ISO_8859_1)

            val board = pixelDecoder.decode(bigBytes)
                ?: return SliderVerifyOutcome.Failed("底图解码失败", retryable = false)
            val piece = pixelDecoder.decode(smallBytes)
                ?: return SliderVerifyOutcome.Failed("拼图解码失败", retryable = false)

            val moveLength = SliderGapFinder.computeMoveLength(board, piece)
                ?: return SliderVerifyOutcome.Failed("缺口定位失败")

            val (tracks, totalMs) = SliderTrackGenerator.generate(moveLength)
            val payload = SliderTrackGenerator.buildSignPayload(moveLength, tracks)
            val sign = CasCrypto.encryptPassword(payload, safeSecure)

            val elapsed = System.currentTimeMillis() - openAt
            val waitMs = (totalMs + 250L - elapsed).coerceAtLeast(0L)
            if (waitMs > 0) Thread.sleep(waitMs)

            val verifyReq = Request.Builder()
                .url(endpoints.verifySliderCaptchaUrl)
                .post(FormBody.Builder().add("sign", sign).build())
                .header("User-Agent", endpoints.userAgent)
                .header("Referer", referer)
                .header("X-Requested-With", "XMLHttpRequest")
                .build()

            val verifyResp = client.newCall(verifyReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                debugLog("SLIDER verify code=${resp.code} move=$moveLength pts=${tracks.size} body=$raw")
                if (!resp.isSuccessful) {
                    return SliderVerifyOutcome.Failed("verifySliderCaptcha HTTP ${resp.code}")
                }
                JSONObject(raw)
            }

            return if (verifyResp.optInt("errorCode", -1) == 1) {
                SliderVerifyOutcome.Passed("")
            } else {
                SliderVerifyOutcome.Failed("滑块校验未通过 (errorCode=${verifyResp.optInt("errorCode", -1)})")
            }
        } catch (e: IOException) {
            return SliderVerifyOutcome.Failed("滑块网络异常: ${e.message}")
        } catch (e: Exception) {
            return SliderVerifyOutcome.Failed("滑块异常: ${e.message}")
        }
    }
}
