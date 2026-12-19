package com.nightpatrol.domain

import com.nightpatrol.domain.engine.AutoLoginUseCase
import com.nightpatrol.domain.engine.DailyOrchestrator
import com.nightpatrol.domain.engine.KqInfoBodyParser
import com.nightpatrol.domain.engine.LocationValidator
import com.nightpatrol.domain.engine.NotificationPolicy
import com.nightpatrol.domain.engine.SchedulePlanner
import com.nightpatrol.domain.engine.SessionEvaluator
import com.nightpatrol.domain.model.AccountBookService
import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.AuthStage
import com.nightpatrol.domain.model.CheckInFailureStage
import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.CoordinatePoint
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.GeofenceConfig
import com.nightpatrol.domain.model.HttpProbeResponse
import com.nightpatrol.domain.model.KqInfoSnapshot
import com.nightpatrol.domain.model.LocationSnapshot
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.port.AddKqInfoResponse
import com.nightpatrol.domain.port.ForegroundGatePort
import com.nightpatrol.domain.port.ForegroundGateResult
import com.nightpatrol.domain.port.LocationAcquisitionResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.LocalTime

class DailyOrchestratorTest {
    private val geofence = GeofenceConfig(
        center = CoordinatePoint(30.5000, 114.3000),
        radiusMeters = 200.0,
    )

    private fun createHarness(
        startTime: LocalDateTime,
        protocol: FakeProtocolClient = FakeProtocolClient(),
        foregroundGate: ForegroundGatePort = ForegroundGatePort { ForegroundGateResult.Ready },
        extraAccounts: List<Pair<String, String>> = emptyList(),
    ): Harness {
        val clock = FakePatrolClock(startTime)
        val sleeper = FakePatrolSleeper(clock)
        val accountRepo = InMemoryAccountRepository()
        val vault = InMemoryCredentialVault()
        AccountBookService(accountRepo, vault).addOrUpdateAccount(
            id = "acc-1",
            studentId = "202500000000",
            label = "主号",
            plaintextPassword = "TestPass!1",
            setAsDefault = true,
        )
        for ((accountId, studentId) in extraAccounts) {
            AccountBookService(accountRepo, vault).addOrUpdateAccount(
                id = accountId,
                studentId = studentId,
                label = studentId,
                plaintextPassword = "TestPass!$accountId",
                setAsDefault = true,
            )
        }
        val evaluator = SessionEvaluator(
            KqInfoBodyParser { body ->
                val parts = body.split("|")
                if (parts.size == 2) {
                    KqInfoSnapshot(
                        hasQd = parts[1].toBooleanStrict(),
                        windowState = CheckInWindowState.valueOf(parts[0]),
                    )
                } else {
                    null
                }
            },
        )
        val notificationPort = InMemoryNotificationPort()
        val historyStore = InMemoryRunHistoryStore()
        val eventQueue = InMemoryEventQueueStore()
        val alarmScheduler = InMemoryAlarmScheduler()
        val planner = SchedulePlanner(alarmScheduler, clock.zoneId())
        val locationProvider = FakeLocationProvider {
            LocationAcquisitionResult.Acquired(
                LocationSnapshot(
                    latitude = 30.5001,
                    longitude = 114.3001,
                    addressText = "东区宿舍 1 栋",
                    accuracyMeters = 15f,
                    capturedAtEpochMs = clock.nowEpochMs(),
                ),
            )
        }
        val orchestrator = DailyOrchestrator(
            accountRepository = accountRepo,
            autoLoginUseCase = AutoLoginUseCase(accountRepo, vault, protocol, evaluator, clock),
            protocolClient = protocol,
            sessionEvaluator = evaluator,
            locationProvider = locationProvider,
            locationValidator = LocationValidator(geofence),
            foregroundGate = foregroundGate,
            notificationPolicy = NotificationPolicy(notificationPort),
            runHistoryStore = historyStore,
            eventQueueStore = eventQueue,
            schedulePlanner = planner,
            clock = clock,
            sleeper = sleeper,
        )
        return Harness(clock, sleeper, protocol, notificationPort, historyStore, eventQueue, orchestrator)
    }

    data class Harness(
        val clock: FakePatrolClock,
        val sleeper: FakePatrolSleeper,
        val protocol: FakeProtocolClient,
        val notifications: InMemoryNotificationPort,
        val history: InMemoryRunHistoryStore,
        val events: InMemoryEventQueueStore,
        val orchestrator: DailyOrchestrator,
    )

    @Test
    fun `21-29-50 waits until 21-30-00 before probing window and succeeds silently`() {
        var submitted = false
        val protocol = FakeProtocolClient(
            probeHandler = {
                // Before 21:30:00 it would report CLOSED if probed early
                val window = if (submitted) "OPEN|true" else "OPEN|false"
                HttpProbeResponse(200, body = window)
            },
            submitHandler = { _, req ->
                assertEquals("东区宿舍 1 栋", req.kqwzxx)
                submitted = true
                AddKqInfoResponse(code = 0)
            },
        )
        val h = createHarness(LocalDateTime.of(2026, 11, 20, 21, 29, 50), protocol)
        protocol.probeHandler = {
            if (h.clock.nowTime().isBefore(LocalTime.of(21, 30, 0))) {
                HttpProbeResponse(200, body = "CLOSED|false")
            } else if (submitted) {
                HttpProbeResponse(200, body = "OPEN|true")
            } else {
                HttpProbeResponse(200, body = "OPEN|false")
            }
        }

        val record = h.orchestrator.run212950Main()
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, record.outcome)
        assertEquals(1, protocol.submitCalls.size)
        // Waited 10s for 21:30 + 2s settle before submit
        assertEquals(listOf(10_000L, 2_000L), h.sleeper.sleepDurationsMs)
        assertTrue(h.notifications.sent.isEmpty())
        assertEquals(1, h.events.events.size)
    }

    @Test
    fun `code 0 without hasQd true triggers READBACK failure at 21-32 cutoff and 21-35 dedupes`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|false") },
            submitHandler = { _, _ -> AddKqInfoResponse(code = 0) },
        )
        val h = createHarness(LocalDateTime.of(2026, 11, 20, 21, 30, 0), protocol)

        val mainRecord = h.orchestrator.run212950Main()
        assertEquals(DailyRunOutcome.FAILED, mainRecord.outcome)
        assertEquals(CheckInFailureStage.READBACK, mainRecord.failureStage)
        val finalFailures = h.notifications.sent.filter {
            it.category == NotificationCategory.CHECKIN_FAILED && it.retryAfterMinutes == null
        }
        assertEquals(1, finalFailures.size)
        assertEquals(NotificationCategory.CHECKIN_FAILED, finalFailures.single().category)

        // Advance to 21:35 and run read-only verify -> must NOT send duplicate notification
        h.clock.setDateTime(LocalDateTime.of(2026, 11, 20, 21, 35, 0))
        val verifyRecord = h.orchestrator.run2135ReadOnlyVerify()
        assertEquals(DailyRunOutcome.FAILED, verifyRecord.outcome)
        assertEquals(
            1,
            h.notifications.sent.count {
                it.category == NotificationCategory.CHECKIN_FAILED && it.retryAfterMinutes == null
            },
        )
    }

    @Test
    fun `21-00 failure notifies immediately and enables 21-20 quiet retry`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(302, locationHeader = "https://cas.example.edu/login") },
            loginHandler = { _, _, _ ->
                AuthResult.Failure(AuthStage.SLIDER, "滑块重试耗尽", credentialsRejected = false)
            },
        )
        val h = createHarness(LocalDateTime.of(2026, 11, 20, 21, 0, 0), protocol)

        val precheck = h.orchestrator.run2100Precheck()
        assertEquals(DailyRunOutcome.FAILED, precheck.outcome)
        assertEquals(CheckInFailureStage.AUTH_SLIDER, precheck.failureStage)
        assertEquals(1, h.notifications.sent.size)
        assertEquals(NotificationCategory.AUTH_FAILED, h.notifications.sent.single().category)

        h.clock.setDateTime(LocalDateTime.of(2026, 11, 20, 21, 20, 0))
        val retry = h.orchestrator.run2120ConditionalRetry()
        assertEquals(DailyRunOutcome.FAILED, retry.outcome)
        // 21:20 must not send another immediate notification
        assertEquals(1, h.notifications.sent.size)
    }

    @Test
    fun `fgs denied is recorded and notified`() {
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 29, 50),
            foregroundGate = ForegroundGatePort { ForegroundGateResult.Denied("BackgroundFgsBlocked") },
        )

        val record = h.orchestrator.run212950Main()
        assertEquals(DailyRunOutcome.FAILED, record.outcome)
        assertEquals(CheckInFailureStage.FGS_DENIED, record.failureStage)
        assertEquals(1, h.notifications.sent.size)
    }

    @Test
    fun `21-50 re-logins when expired and completes check-in silently`() {
        var loggedIn = false
        var submitted = false
        val protocol = FakeProtocolClient(
            probeHandler = {
                when {
                    !loggedIn -> HttpProbeResponse(401, locationHeader = null)
                    submitted -> HttpProbeResponse(200, body = "OPEN|true")
                    else -> HttpProbeResponse(200, body = "OPEN|false")
                }
            },
            loginHandler = { _, _, _ ->
                loggedIn = true
                AuthResult.Success(KqInfoSnapshot(hasQd = false, windowState = CheckInWindowState.OPEN))
            },
            submitHandler = { _, _ ->
                submitted = true
                AddKqInfoResponse(code = 0)
            },
        )
        val h = createHarness(LocalDateTime.of(2026, 11, 20, 21, 50, 0), protocol)

        val record = h.orchestrator.run2150CheckIn()
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, record.outcome)
        assertEquals(1, protocol.loginCalls.size)
        assertEquals(1, protocol.submitCalls.size)
        assertTrue(h.notifications.sent.isEmpty())
    }

    @Test
    fun `21-29-50 delayed to 21-33-23 still succeeds before 21-35 cutoff`() {
        var submitted = false
        val protocol = FakeProtocolClient(
            probeHandler = {
                if (submitted) {
                    HttpProbeResponse(200, body = "OPEN|true")
                } else {
                    HttpProbeResponse(200, body = "OPEN|false")
                }
            },
            submitHandler = { _, _ ->
                submitted = true
                AddKqInfoResponse(code = 0)
            },
        )
        val h = createHarness(LocalDateTime.of(2026, 11, 20, 21, 33, 23), protocol)

        val record = h.orchestrator.run212950Main()
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, record.outcome)
        assertEquals(1, protocol.submitCalls.size)
        assertTrue(h.notifications.sent.isEmpty())
    }

    @Test
    fun `21-50 returns silent success without failing when server already confirms hasQd even if fgs denied`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|true") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 30, 21, 50, 0),
            protocol = protocol,
            foregroundGate = ForegroundGatePort { ForegroundGateResult.Denied("VivoBackgroundRestricted") },
        )

        val record = h.orchestrator.run2150CheckIn()
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, record.outcome)
        assertTrue(h.notifications.sent.isEmpty())
        assertTrue(protocol.submitCalls.isEmpty())
    }

    @Test
    fun `slot deadline marks remaining accounts TIMEOUT without probing or submitting them`() {
        var acc1Submitted = false
        val protocol = FakeProtocolClient(
            probeHandler = { accountId ->
                if (accountId == "acc-1" && acc1Submitted) {
                    HttpProbeResponse(200, body = "OPEN|true")
                } else {
                    HttpProbeResponse(200, body = "OPEN|false")
                }
            },
            submitHandler = { accountId, _ ->
                if (accountId == "acc-1") acc1Submitted = true
                AddKqInfoResponse(code = 0)
            },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 34, 50),
            protocol = protocol,
            extraAccounts = listOf("acc-2" to "202500000001"),
        )

        val records = h.orchestrator.runSlotForAllAccounts(
            com.nightpatrol.domain.model.ScheduleSlot.MAIN_212950,
        )

        assertEquals(2, records.size)
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, records[0].outcome)
        assertEquals("acc-1", records[0].accountId)
        assertEquals(DailyRunOutcome.FAILED, records[1].outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, records[1].failureStage)
        assertEquals("acc-2", records[1].accountId)
        assertTrue(protocol.probeCalls.none { it == "acc-2" })
        assertTrue(protocol.submitCalls.none { it.first == "acc-2" })
    }

    @Test
    fun `21-20 retry slot has hard deadline at 21-25 so it cannot drag main`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|false") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 24, 55),
            protocol = protocol,
            extraAccounts = listOf("acc-2" to "202500000001"),
        )

        val records = h.orchestrator.runSlotForAllAccounts(
            com.nightpatrol.domain.model.ScheduleSlot.RETRY_2120,
        )

        assertEquals(2, records.size)
        assertEquals(DailyRunOutcome.AUTH_OK, records[0].outcome)
        assertEquals(DailyRunOutcome.FAILED, records[1].outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, records[1].failureStage)
        assertTrue(h.clock.nowTime() >= LocalTime.of(21, 25, 0))
        assertTrue(protocol.probeCalls.none { it == "acc-2" })
    }

    @Test
    fun `main cutoff is checked after session check and before submit`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|false") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 34, 59),
            protocol = protocol,
        )

        val record = h.orchestrator.run212950Main()

        assertEquals(DailyRunOutcome.FAILED, record.outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, record.failureStage)
        assertTrue(protocol.submitCalls.isEmpty())
    }

    @Test
    fun `one account success does not suppress another account failure notification`() {
        val protocol = FakeProtocolClient(
            probeHandler = { accountId ->
                if (accountId == "acc-1") {
                    HttpProbeResponse(200, body = "OPEN|true")
                } else {
                    HttpProbeResponse(200, body = "OPEN|false")
                }
            },
            submitHandler = { _, _ -> AddKqInfoResponse(code = 0) },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 30, 0),
            protocol = protocol,
            extraAccounts = listOf("acc-2" to "202500000001"),
        )

        val records = h.orchestrator.runSlotForAllAccounts(
            com.nightpatrol.domain.model.ScheduleSlot.MAIN_212950,
        )
        val today = h.clock.today()

        assertTrue(h.history.hasSucceededToday(today, "acc-1"))
        assertTrue(!h.history.hasSucceededToday(today, "acc-2"))
        assertEquals(DailyRunOutcome.FAILED, records.first { it.accountId == "acc-2" }.outcome)
        assertTrue(
            h.notifications.sent.any {
                it.category == NotificationCategory.CHECKIN_FAILED && it.retryAfterMinutes == null
            },
        )
    }

    @Test
    fun `21-40 second pass skips accounts already succeeded today and records skipped`() {
        var submitted = false
        val protocol = FakeProtocolClient(
            probeHandler = { accountId ->
                when {
                    accountId != "acc-2" -> error("acc-1 should be skipped")
                    submitted -> HttpProbeResponse(200, body = "OPEN|true")
                    else -> HttpProbeResponse(200, body = "OPEN|false")
                }
            },
            submitHandler = { accountId, _ ->
                assertEquals("acc-2", accountId)
                submitted = true
                AddKqInfoResponse(code = 0)
            },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 40, 0),
            protocol = protocol,
            extraAccounts = listOf("acc-2" to "202500000001"),
        )
        h.history.record(
            DailyRunRecord(
                date = h.clock.today(),
                slot = ScheduleSlot.CHECKIN_2150,
                accountId = "acc-1",
                studentId = "202500000000",
                outcome = DailyRunOutcome.SUCCESS_SILENT,
                message = "done",
                recordedAtEpochMs = h.clock.nowEpochMs(),
            ),
        )

        val records = h.orchestrator.runSlotForAllAccounts(ScheduleSlot.SECOND_2140)

        assertEquals(2, records.size)
        val skipped = records.first { it.accountId == "acc-1" }
        assertEquals(ScheduleSlot.SECOND_2140, skipped.slot)
        assertEquals(DailyRunOutcome.SKIPPED, skipped.outcome)
        val signed = records.first { it.accountId == "acc-2" }
        assertEquals(ScheduleSlot.SECOND_2140, signed.slot)
        assertEquals(DailyRunOutcome.SUCCESS_SILENT, signed.outcome)
        assertTrue(protocol.probeCalls.none { it == "acc-1" })
        assertTrue(protocol.probeCalls.any { it == "acc-2" })
        assertTrue(h.history.hasSucceededToday(h.clock.today(), "acc-2"))
    }

    @Test
    fun `21-40 second pass hard deadline is 21-47`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|false") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 47, 0),
            protocol = protocol,
        )

        val records = h.orchestrator.runSlotForAllAccounts(ScheduleSlot.SECOND_2140)

        assertEquals(1, records.size)
        assertEquals(DailyRunOutcome.FAILED, records.single().outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, records.single().failureStage)
        assertTrue(protocol.probeCalls.isEmpty())
        assertTrue(protocol.submitCalls.isEmpty())
    }

    @Test
    fun `21-35 verify deadline is 21-39`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|true") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 39, 0),
            protocol = protocol,
        )

        val record = h.orchestrator.run2135ReadOnlyVerify()

        assertEquals(DailyRunOutcome.FAILED, record.outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, record.failureStage)
        assertTrue(protocol.probeCalls.isEmpty())
    }

    @Test
    fun `21-48 verify is read-only and deadline is 21-49-30`() {
        val protocol = FakeProtocolClient(
            probeHandler = { HttpProbeResponse(200, body = "OPEN|false") },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 48, 0),
            protocol = protocol,
        )

        val record = h.orchestrator.run2148ReadOnlyVerify()

        assertEquals(DailyRunOutcome.FAILED, record.outcome)
        assertEquals(CheckInFailureStage.READBACK, record.failureStage)
        assertEquals("21:48 只读复核未确认已签到: getKqInfo 回读有效 (hasQd=false, window=OPEN)", record.message)
        assertTrue(protocol.loginCalls.isEmpty())
        assertTrue(protocol.submitCalls.isEmpty())
        assertEquals(1, protocol.probeCalls.size)

        h.clock.setDateTime(LocalDateTime.of(2026, 11, 20, 21, 49, 30))
        val timeoutRecord = h.orchestrator.run2148ReadOnlyVerify()
        assertEquals(DailyRunOutcome.FAILED, timeoutRecord.outcome)
        assertEquals(CheckInFailureStage.TIMEOUT, timeoutRecord.failureStage)
        assertEquals(1, protocol.probeCalls.size)
    }

    @Test
    fun `each verify slot sends one summary notification with per-account statuses`() {
        val protocol = FakeProtocolClient(
            probeHandler = { accountId ->
                if (accountId == "acc-1") {
                    HttpProbeResponse(200, body = "OPEN|true")
                } else {
                    HttpProbeResponse(200, body = "OPEN|false")
                }
            },
        )
        val h = createHarness(
            startTime = LocalDateTime.of(2026, 11, 20, 21, 35, 0),
            protocol = protocol,
            extraAccounts = listOf("acc-2" to "202500000001"),
        )

        val firstVerify = h.orchestrator.runSlotForAllAccounts(ScheduleSlot.VERIFY_2135)
        assertEquals(2, firstVerify.size)
        val firstSummaries = h.notifications.sent.filter {
            it.category == NotificationCategory.VERIFY_2135_SUMMARY
        }
        assertEquals(1, firstSummaries.size)
        assertEquals("21:35 复核结果：1/2 已签到", firstSummaries.single().title)
        assertTrue(firstSummaries.single().detail.contains("主号（202500000000）：已签到"))
        assertTrue(firstSummaries.single().detail.contains("202500000001：未签到"))
        assertTrue(h.notifications.sent.none { it.category == NotificationCategory.CHECKIN_FAILED })
        assertTrue(h.notifications.successSent.isEmpty())

        h.clock.setDateTime(LocalDateTime.of(2026, 11, 20, 21, 48, 0))
        val secondVerify = h.orchestrator.runSlotForAllAccounts(ScheduleSlot.VERIFY_2148)
        assertEquals(2, secondVerify.size)
        val secondSummaries = h.notifications.sent.filter {
            it.category == NotificationCategory.VERIFY_2148_SUMMARY
        }
        assertEquals(1, secondSummaries.size)
        assertEquals("21:48 复核结果：1/2 已签到", secondSummaries.single().title)
        assertTrue(secondSummaries.single().detail.contains("主号（202500000000）：已签到"))
        assertTrue(secondSummaries.single().detail.contains("202500000001：未签到"))
        assertEquals(1, h.notifications.sent.count { it.category == NotificationCategory.VERIFY_2135_SUMMARY })
    }
}
