package com.nightpatrol.domain.model

import java.time.LocalDate
import java.time.LocalTime

enum class ScheduleSlot(
    val id: String,
    val triggerTime: LocalTime,
    val description: String,
) {
    PRECHECK_2100("slot_2100", LocalTime.of(21, 0, 0), "21:00 会话检查"),
    RETRY_2120("slot_2120", LocalTime.of(21, 20, 0), "21:20 会话检查与补登"),
    MAIN_212950("slot_212950", LocalTime.of(21, 29, 50), "21:29:50 主发签到启动"),
    VERIFY_2135("slot_2135", LocalTime.of(21, 35, 0), "21:35 只读兜底确认"),
    CHECKIN_2150("slot_2150", LocalTime.of(21, 50, 0), "21:50 会话检查与补签"),
    SECOND_2140("slot_2140", LocalTime.of(21, 40, 0), "21:40 第二轮签到"),
    VERIFY_2148("slot_2148", LocalTime.of(21, 48, 0), "21:48 只读复核"),
}

enum class CheckInFailureStage(val code: String, val nextStepHint: String) {
    AUTH_PAGE("page", "检查网络或学校登录页是否可访问，可打开 App 手动点一次自动登录"),
    AUTH_SLIDER("slider", "滑块验证多次未通过，请打开 App 手动登录一次"),
    AUTH_LOGIN("login", "学号或密码被拒绝，请在 App 内重新录入密码"),
    AUTH_TICKET("ticket", "CAS 票据换取失败，请检查网络后在 App 内重试登录"),
    AUTH_SESSION("session", "登录返回后服务端会话未生效，请打开 App 重新登录"),
    FGS_DENIED("fgs_denied", "系统拒绝后台拉起前台定位服务，请检查自启动与电池优化权限"),
    LOCATION("location", "定位超时或精度/时效不达标，请确认系统定位开关与定位权限"),
    GEOFENCE("geofence", "当前真实位置不在允许的查寝围栏内"),
    SUBMIT("submit", "addKqInfo 提交失败，请检查网络连接或稍后在 App 内查看详情"),
    READBACK("readback", "提交后服务端 getKqInfo 未确认已签到，请打开学校网页确认"),
    WINDOW_CLOSED("window_closed", "不在 21:30-22:30 有效签到窗口内"),
    TIMEOUT("timeout", "超过槽位/账号执行截止时间，未能在窗口内完成，请查看运行日志"),
    UNKNOWN("unknown", "发生未知异常，请打开 App 查看运行日志"),
}

enum class NotificationCategory {
    AUTH_FAILED,
    CHECKIN_FAILED,
    SUCCESS,
    VERIFY_2135_SUMMARY,
    VERIFY_2148_SUMMARY,
}

data class NotificationPayload(
    val date: LocalDate,
    val category: NotificationCategory,
    val title: String,
    val stageCode: String,
    val detail: String,
    val nextStep: String,
    /** null = 最终失败；非 null = 还有重试机会，值为下一次重试的分钟数（0 表示不足 1 分钟）。 */
    val retryAfterMinutes: Int? = null,
)

enum class DailyRunOutcome {
    SUCCESS_SILENT,
    AUTH_OK,
    FAILED,
    SKIPPED,
}

data class DailyRunRecord(
    val date: LocalDate,
    val slot: ScheduleSlot,
    val accountId: String,
    val studentId: String,
    val outcome: DailyRunOutcome,
    val failureStage: CheckInFailureStage? = null,
    val message: String,
    val checkedInAtEpochMs: Long? = null,
    val locationFallback: Boolean = false,
    val recordedAtEpochMs: Long,
)

data class RunEvent(
    val eventId: String,
    val date: LocalDate,
    val slot: String,
    val studentId: String,
    val outcome: String,
    val stage: String?,
    val message: String,
    val locationFallback: Boolean,
    val timestampEpochMs: Long,
)
