package com.nightpatrol.domain.port

import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.LocationSnapshot
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.model.RunEvent
import com.nightpatrol.domain.model.ScheduleSlot
import java.time.LocalDate

data class AddKqInfoRequest(
    val kqwzxx: String,
    val jdzb: Double,
    val wdzb: Double,
)

data class AddKqInfoResponse(
    val code: Int,
    val message: String? = null,
    val networkError: String? = null,
)

/**
 * Pure protocol port implemented by :core-protocol.
 */
interface ProtocolClient {
    fun probeKqInfo(accountId: String): HttpProbeResponse
    fun loginWithCas(accountId: String, studentId: String, password: String): AuthResult
    fun submitAddKqInfo(accountId: String, request: AddKqInfoRequest): AddKqInfoResponse
}

sealed interface LocationAcquisitionResult {
    data class Acquired(val snapshot: LocationSnapshot) : LocationAcquisitionResult
    data class Failed(val reason: String) : LocationAcquisitionResult
}

interface LocationProvider {
    fun acquireLocation(activeTimeoutMs: Long = 9_000L): LocationAcquisitionResult
}

sealed interface ForegroundGateResult {
    data object Ready : ForegroundGateResult
    data class Denied(val reason: String) : ForegroundGateResult
}

fun interface ForegroundGatePort {
    fun ensureForegroundGate(): ForegroundGateResult
}

interface NotificationPort {
    fun hasNotified(date: LocalDate, category: NotificationCategory): Boolean
    fun send(payload: NotificationPayload)

    /** true = heads-up 横幅；false = 静默进通知栏（低优先级通道）。 */
    fun isHeadsUpEnabled(): Boolean = true

    /** 签到成功通知（与失败通知分开，避免误报）。 */
    fun sendSuccess(payload: NotificationPayload) {
        send(payload)
    }
}

interface RunHistoryStore {
    fun record(entry: DailyRunRecord)
    fun findForDate(date: LocalDate): List<DailyRunRecord>
    fun hasSucceededToday(date: LocalDate): Boolean
    fun hasSucceededToday(date: LocalDate, accountId: String): Boolean =
        findForDate(date).any { it.accountId == accountId && it.outcome == DailyRunOutcome.SUCCESS_SILENT }
    fun did2100LoginFailToday(date: LocalDate): Boolean
}

interface EventQueueStore {
    fun enqueue(event: RunEvent)
    fun listPending(): List<RunEvent>
}

interface AlarmSchedulerPort {
    fun scheduleSlot(date: LocalDate, slot: ScheduleSlot, triggerAtEpochMs: Long)
    fun isSlotScheduled(date: LocalDate, slot: ScheduleSlot): Boolean
}
