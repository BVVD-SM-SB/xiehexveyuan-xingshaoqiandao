package com.nightpatrol.domain

import com.nightpatrol.domain.model.Account
import com.nightpatrol.domain.model.AccountRepository
import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.CredentialVault
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.model.PatrolClock
import com.nightpatrol.domain.model.PatrolSleeper
import com.nightpatrol.domain.model.RunEvent
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.port.AddKqInfoRequest
import com.nightpatrol.domain.port.AddKqInfoResponse
import com.nightpatrol.domain.port.AlarmSchedulerPort
import com.nightpatrol.domain.port.EventQueueStore
import com.nightpatrol.domain.port.LocationAcquisitionResult
import com.nightpatrol.domain.port.LocationProvider
import com.nightpatrol.domain.port.NotificationPort
import com.nightpatrol.domain.port.ProtocolClient
import com.nightpatrol.domain.port.RunHistoryStore
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class FakePatrolClock(
    initialDateTime: LocalDateTime = LocalDateTime.of(2026, 11, 20, 21, 0, 0),
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai"),
) : PatrolClock {
    var currentInstant: Instant = initialDateTime.atZone(zone).toInstant()

    override fun nowInstant(): Instant = currentInstant
    override fun zoneId(): ZoneId = zone

    fun advanceMillis(millis: Long) {
        currentInstant = currentInstant.plusMillis(millis)
    }

    fun setDateTime(dateTime: LocalDateTime) {
        currentInstant = dateTime.atZone(zone).toInstant()
    }
}

class FakePatrolSleeper(private val clock: FakePatrolClock) : PatrolSleeper {
    val sleepDurationsMs = mutableListOf<Long>()

    override fun sleepMillis(millis: Long) {
        if (millis > 0) {
            sleepDurationsMs.add(millis)
            clock.advanceMillis(millis)
        }
    }
}

class InMemoryAccountRepository : AccountRepository {
    private val map = linkedMapOf<String, Account>()

    override fun listAccounts(): List<Account> = map.values.toList()
    override fun getAccount(id: String): Account? = map[id]
    override fun getDefaultAccount(): Account? = map.values.firstOrNull { it.isDefault }
    override fun saveAccount(account: Account) {
        map[account.id] = account
    }
    override fun deleteAccount(id: String) {
        map.remove(id)
    }
}

class InMemoryCredentialVault : CredentialVault {
    private val secrets = mutableMapOf<String, String>()
    override fun savePassword(accountId: String, plaintextPassword: String) {
        secrets[accountId] = plaintextPassword
    }
    override fun loadPassword(accountId: String): String? = secrets[accountId]
    override fun deletePassword(accountId: String) {
        secrets.remove(accountId)
    }
}

class InMemoryNotificationPort : NotificationPort {
    /** Failure/retry notifications. */
    val sent = mutableListOf<NotificationPayload>()
    val successSent = mutableListOf<NotificationPayload>()

    override fun hasNotified(date: LocalDate, category: NotificationCategory): Boolean {
        return sent.any { it.date == date && it.category == category && it.retryAfterMinutes == null } ||
            successSent.any { it.date == date && it.category == category }
    }

    override fun send(payload: NotificationPayload) {
        sent.add(payload)
    }

    override fun sendSuccess(payload: NotificationPayload) {
        successSent.add(payload)
    }
}

class InMemoryRunHistoryStore : RunHistoryStore {
    val records = mutableListOf<DailyRunRecord>()

    override fun record(entry: DailyRunRecord) {
        records.add(entry)
    }

    override fun findForDate(date: LocalDate): List<DailyRunRecord> = records.filter { it.date == date }

    override fun hasSucceededToday(date: LocalDate): Boolean {
        return records.any { it.date == date && it.outcome == DailyRunOutcome.SUCCESS_SILENT }
    }

    override fun hasSucceededToday(date: LocalDate, accountId: String): Boolean {
        return records.any {
            it.date == date && it.accountId == accountId && it.outcome == DailyRunOutcome.SUCCESS_SILENT
        }
    }

    override fun did2100LoginFailToday(date: LocalDate): Boolean {
        return records.any {
            it.date == date &&
                it.slot == ScheduleSlot.PRECHECK_2100 &&
                it.outcome == DailyRunOutcome.FAILED
        }
    }
}

class InMemoryEventQueueStore : EventQueueStore {
    val events = mutableListOf<RunEvent>()
    override fun enqueue(event: RunEvent) {
        events.add(event)
    }
    override fun listPending(): List<RunEvent> = events.toList()
}

class InMemoryAlarmScheduler : AlarmSchedulerPort {
    val scheduled = mutableMapOf<Pair<LocalDate, ScheduleSlot>, Long>()

    override fun scheduleSlot(date: LocalDate, slot: ScheduleSlot, triggerAtEpochMs: Long) {
        scheduled[date to slot] = triggerAtEpochMs
    }

    override fun isSlotScheduled(date: LocalDate, slot: ScheduleSlot): Boolean {
        return scheduled.containsKey(date to slot)
    }
}

class FakeProtocolClient(
    var probeHandler: (String) -> HttpProbeResponse = { HttpProbeResponse(200, body = "OPEN|false") },
    var loginHandler: (String, String, String) -> AuthResult = { _, _, _ ->
        error("loginHandler not configured")
    },
    var submitHandler: (String, AddKqInfoRequest) -> AddKqInfoResponse = { _, _ ->
        AddKqInfoResponse(code = 0)
    },
) : ProtocolClient {
    val probeCalls = mutableListOf<String>()
    val loginCalls = mutableListOf<Triple<String, String, String>>()
    val submitCalls = mutableListOf<Pair<String, AddKqInfoRequest>>()

    override fun probeKqInfo(accountId: String): HttpProbeResponse {
        probeCalls.add(accountId)
        return probeHandler(accountId)
    }

    override fun loginWithCas(accountId: String, studentId: String, password: String): AuthResult {
        loginCalls.add(Triple(accountId, studentId, password))
        return loginHandler(accountId, studentId, password)
    }

    override fun submitAddKqInfo(accountId: String, request: AddKqInfoRequest): AddKqInfoResponse {
        submitCalls.add(accountId to request)
        return submitHandler(accountId, request)
    }
}

class FakeLocationProvider(
    var handler: () -> LocationAcquisitionResult,
) : LocationProvider {
    override fun acquireLocation(activeTimeoutMs: Long): LocationAcquisitionResult = handler()
}
