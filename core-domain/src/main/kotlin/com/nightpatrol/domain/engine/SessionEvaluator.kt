package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.KqInfoSnapshot
import com.nightpatrol.domain.model.SessionEvaluation
import com.nightpatrol.domain.model.SessionState

/**
 * Parses getKqInfo HTTP responses into SessionState without trusting local cookies.
 *
 * Rules:
 * - 302 redirecting to login page or 401 without Location -> EXPIRED
 * - 401 with Location, 5xx, or network error -> UNKNOWN
 * - 200 with valid parsed payload -> VALID
 */
fun interface KqInfoBodyParser {
    fun parse(body: String): KqInfoSnapshot?
}

class SessionEvaluator(
    private val bodyParser: KqInfoBodyParser,
    private val loginLocationKeywords: List<String> = listOf("login", "cas", "auth"),
) {
    fun evaluate(response: HttpProbeResponse): SessionEvaluation {
        if (response.networkError != null) {
            return SessionEvaluation(
                state = SessionState.UNKNOWN,
                reason = "网络异常: ${response.networkError}",
            )
        }

        val code = response.statusCode
        val location = response.locationHeader?.trim().orEmpty()

        if (code in 300..399) {
            val isLoginRedirect = loginLocationKeywords.any { location.contains(it, ignoreCase = true) }
            return if (isLoginRedirect) {
                SessionEvaluation(
                    state = SessionState.EXPIRED,
                    reason = "服务端重定向至登录页 ($code -> $location)",
                )
            } else {
                SessionEvaluation(
                    state = SessionState.UNKNOWN,
                    reason = "非预期的重定向 ($code -> $location)",
                )
            }
        }

        if (code == 401) {
            return if (location.isEmpty()) {
                SessionEvaluation(
                    state = SessionState.EXPIRED,
                    reason = "401 且无 Location 头，判定会话已失效",
                )
            } else {
                SessionEvaluation(
                    state = SessionState.UNKNOWN,
                    reason = "401 但带 Location ($location)，暂判 Unknown",
                )
            }
        }

        if (code >= 500) {
            return SessionEvaluation(
                state = SessionState.UNKNOWN,
                reason = "服务端异常 HTTP $code",
            )
        }

        if (code == 200) {
            val body = response.body.orEmpty()
            val snapshot = bodyParser.parse(body)
            return if (snapshot != null) {
                SessionEvaluation(
                    state = SessionState.VALID,
                    snapshot = snapshot,
                    reason = "getKqInfo 回读有效 (hasQd=${snapshot.hasQd}, window=${snapshot.windowState})",
                )
            } else {
                // e.g., 200 OK returning an HTML login page instead of JSON
                val looksLikeLoginHtml = loginLocationKeywords.any { body.contains(it, ignoreCase = true) } &&
                    body.contains("<html", ignoreCase = true)
                if (looksLikeLoginHtml) {
                    SessionEvaluation(
                        state = SessionState.EXPIRED,
                        reason = "200 返回登录页 HTML，判定会话失效",
                    )
                } else {
                    SessionEvaluation(
                        state = SessionState.UNKNOWN,
                        reason = "getKqInfo 响应体无法解析",
                    )
                }
            }
        }

        return SessionEvaluation(
            state = SessionState.UNKNOWN,
            reason = "未处理的状态码 HTTP $code",
        )
    }

    companion object {
        fun isWindowOpen(snapshot: KqInfoSnapshot): Boolean = snapshot.windowState == CheckInWindowState.OPEN
    }
}
