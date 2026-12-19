package com.nightpatrol.domain.model

enum class AuthStage(val code: String, val label: String) {
    PAGE("page", "获取登录页"),
    SLIDER("slider", "滑块人机验证"),
    LOGIN("login", "提交账密登录"),
    TICKET("ticket", "票据换取会话"),
    SESSION("session", "服务端会话回读"),
}

enum class SessionState {
    VALID,
    EXPIRED,
    UNKNOWN,
}

enum class CheckInWindowState {
    OPEN,
    CLOSED,
    NOT_OPEN_YET,
    UNKNOWN,
}

data class HttpProbeResponse(
    val statusCode: Int,
    val locationHeader: String? = null,
    val body: String? = null,
    val networkError: String? = null,
)

data class KqInfoSnapshot(
    val hasQd: Boolean,
    val windowState: CheckInWindowState,
    val addressHint: String? = null,
    val allowedFences: List<AllowedFence> = emptyList(),
    val rawSummary: String? = null,
)

data class SessionEvaluation(
    val state: SessionState,
    val snapshot: KqInfoSnapshot? = null,
    val reason: String,
)

sealed interface AuthResult {
    data class Success(val snapshot: KqInfoSnapshot) : AuthResult

    data class Failure(
        val stage: AuthStage,
        val reason: String,
        val credentialsRejected: Boolean = false,
        val retryable: Boolean = true,
    ) : AuthResult
}
