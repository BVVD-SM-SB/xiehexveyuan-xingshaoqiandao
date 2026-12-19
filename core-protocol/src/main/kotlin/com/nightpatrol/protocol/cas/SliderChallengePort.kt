package com.nightpatrol.protocol.cas

import okhttp3.OkHttpClient

sealed interface SliderVerifyOutcome {
    data class Passed(val captchaToken: String = "") : SliderVerifyOutcome
    data class Failed(val reason: String, val retryable: Boolean = true) : SliderVerifyOutcome
}

/**
 * Port for solving CAS slider captcha (toSliderCaptcha -> openSliderCaptcha -> gap -> track -> verifySliderCaptcha).
 */
fun interface SliderChallengePort {
    fun solve(client: OkHttpClient, studentId: String): SliderVerifyOutcome
}

/**
 * Runs slider verification with bounded puzzle-refresh retries (default max 2 retries),
 * never retrying credentials on slider failure.
 */
class BoundedSliderRunner(
    private val challengePort: SliderChallengePort,
    private val maxAttempts: Int = 3,
) {
    fun execute(client: OkHttpClient, studentId: String): SliderVerifyOutcome {
        var lastFailure = SliderVerifyOutcome.Failed("滑块验证未通过", retryable = false)
        for (attempt in 1..maxAttempts) {
            when (val res = challengePort.solve(client, studentId)) {
                is SliderVerifyOutcome.Passed -> return res
                is SliderVerifyOutcome.Failed -> {
                    lastFailure = res
                    if (!res.retryable) break
                }
            }
        }
        return lastFailure
    }
}
