package com.nightpatrol.domain

import com.nightpatrol.domain.engine.KqInfoBodyParser
import com.nightpatrol.domain.engine.SessionEvaluator
import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.KqInfoSnapshot
import com.nightpatrol.domain.model.SessionState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class SessionEvaluatorTest {
    private val evaluator = SessionEvaluator(
        bodyParser = KqInfoBodyParser { body ->
            val parts = body.split("|")
            if (parts.size == 2) {
                KqInfoSnapshot(
                    hasQd = parts[1].toBooleanStrictOrNull() ?: return@KqInfoBodyParser null,
                    windowState = CheckInWindowState.valueOf(parts[0]),
                )
            } else {
                null
            }
        },
    )

    @Test
    fun `302 redirecting to login marks session expired`() {
        val result = evaluator.evaluate(
            HttpProbeResponse(statusCode = 302, locationHeader = "https://cas.example.edu/cas/login?service=x"),
        )
        assertEquals(SessionState.EXPIRED, result.state)
    }

    @Test
    fun `401 without location marks session expired`() {
        val result = evaluator.evaluate(HttpProbeResponse(statusCode = 401, locationHeader = null))
        assertEquals(SessionState.EXPIRED, result.state)
    }

    @Test
    fun `401 with location marks session unknown`() {
        val result = evaluator.evaluate(
            HttpProbeResponse(statusCode = 401, locationHeader = "https://cas.example.edu/retry"),
        )
        assertEquals(SessionState.UNKNOWN, result.state)
    }

    @Test
    fun `5xx and network errors mark session unknown`() {
        assertEquals(SessionState.UNKNOWN, evaluator.evaluate(HttpProbeResponse(statusCode = 502)).state)
        assertEquals(
            SessionState.UNKNOWN,
            evaluator.evaluate(HttpProbeResponse(statusCode = 0, networkError = "timeout")).state,
        )
    }

    @Test
    fun `200 with valid snapshot marks session valid`() {
        val result = evaluator.evaluate(HttpProbeResponse(statusCode = 200, body = "OPEN|true"))
        assertEquals(SessionState.VALID, result.state)
        assertNotNull(result.snapshot)
        assertEquals(true, result.snapshot?.hasQd)
    }

    @Test
    fun `200 returning login html marks session expired`() {
        val result = evaluator.evaluate(
            HttpProbeResponse(statusCode = 200, body = "<html><title>CAS Login</title></html>"),
        )
        assertEquals(SessionState.EXPIRED, result.state)
    }
}
