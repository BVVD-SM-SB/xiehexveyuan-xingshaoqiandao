package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.Account
import com.nightpatrol.domain.model.AccountRepository
import com.nightpatrol.domain.model.AuthStage
import com.nightpatrol.domain.model.CheckInFailureStage
import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.LocationFailureReason
import com.nightpatrol.domain.model.LocationValidationResult
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.model.PatrolClock
import com.nightpatrol.domain.model.PatrolSleeper
import com.nightpatrol.domain.model.RunEvent
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.model.SessionState
import com.nightpatrol.domain.port.AddKqInfoRequest
import com.nightpatrol.domain.port.EventQueueStore
import com.nightpatrol.domain.port.ForegroundGatePort
import com.nightpatrol.domain.port.ForegroundGateResult
import com.nightpatrol.domain.port.LocationAcquisitionResult
import com.nightpatrol.domain.port.LocationProvider
import com.nightpatrol.domain.port.ProtocolClient
import com.nightpatrol.domain.port.RunHistoryStore
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/**
 * Coordinates the daily schedule slots (21:00, 21:20, 21:29:50, 21:35, 21:40, 21:48, 21:50)
 * with strict window gating, backoff, readback verification, and notification dedupe.
 */
class DailyOrchestrator(
    private val accountRepository: AccountRepository,
    private val autoLoginUseCase: AutoLoginUseCase,
    private val protocolClient: ProtocolClient,
    private val sessionEvaluator: SessionEvaluator,
    private val locationProvider: LocationProvider,
    private val locationValidator: LocationValidator,
    private val foregroundGate: ForegroundGatePort,
    private val notificationPolicy: NotificationPolicy,
    private val runHistoryStore: RunHistoryStore,
    private val eventQueueStore: EventQueueStore,
    private val schedulePlanner: SchedulePlanner,
    private val clock: PatrolClock,
    private val sleeper: PatrolSleeper,
) {
    /**
     * 21:00 slot: session check; auto-login once if expired; notify immediately on failure.
     */
    fun run2100Precheck(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = PRECHECK_DEADLINE_TIME,
    ): DailyRunRecord {
        val account = accountOverride ?: requireDefaultAccount() ?: return recordSkipped(ScheduleSlot.PRECHECK_2100, "未配置默认账号")
        val today = clock.today()
        if (!clock.nowTime().isBefore(deadlineTime)) {
            return recordTimeout(ScheduleSlot.PRECHECK_2100, account, "已超过 21:00 槽位截止时间 $deadlineTime，未执行会话检查")
        }

        return when (val outcome = autoLoginUseCase.ensureValidSession(account)) {
            is EnsureSessionOutcome.Ready -> {
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.PRECHECK_2100,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.AUTH_OK,
                        message = if (outcome.loggedInNow) "21:00 会话已失效并自动重登成功" else "21:00 会话有效",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }

            is EnsureSessionOutcome.AuthFailed -> {
                val stage = mapAuthStage(outcome.stage)
                notificationPolicy.notifyFailureIfAllowed(
                    NotificationPayload(
                        date = today,
                        category = NotificationCategory.AUTH_FAILED,
                        title = "星哨自动登录失败，请手动登录",
                        stageCode = stage.code,
                        detail = outcome.reason,
                        nextStep = stage.nextStepHint,
                    ),
                )
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.PRECHECK_2100,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = stage,
                        message = outcome.reason,
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }

            is EnsureSessionOutcome.UnknownState -> {
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.PRECHECK_2100,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = CheckInFailureStage.AUTH_SESSION,
                        message = "21:00 会话状态未知: ${outcome.reason}",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }
        }
    }

    /**
     * 21:20 slot: checks session; if valid continues quietly, if expired re-logins with default account.
     */
    fun run2120ConditionalRetry(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = RETRY_DEADLINE_TIME,
    ): DailyRunRecord {
        val today = clock.today()
        val account = accountOverride ?: requireDefaultAccount() ?: return recordSkipped(ScheduleSlot.RETRY_2120, "未配置默认账号")
        if (!clock.nowTime().isBefore(deadlineTime)) {
            return recordTimeout(
                ScheduleSlot.RETRY_2120,
                account,
                "已超过 21:20 槽位截止时间 $deadlineTime（须在 21:25 前结束，避免拖住主签到），未执行会话检查",
            )
        }

        return when (val outcome = autoLoginUseCase.ensureValidSession(account)) {
            is EnsureSessionOutcome.Ready -> {
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.RETRY_2120,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.AUTH_OK,
                        message = if (outcome.loggedInNow) "21:20 检测到掉线并重登成功" else "21:20 会话正常",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }

            is EnsureSessionOutcome.AuthFailed -> {
                val stage = mapAuthStage(outcome.stage)
                // Do not disturb immediately; leave to main check-in outcome.
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.RETRY_2120,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = stage,
                        message = "21:20 登录检查失败: ${outcome.reason}",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }

            is EnsureSessionOutcome.UnknownState -> {
                recordAndEnqueue(
                    DailyRunRecord(
                        date = today,
                        slot = ScheduleSlot.RETRY_2120,
                        accountId = account.id,
                        studentId = account.studentId,
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = CheckInFailureStage.AUTH_SESSION,
                        message = "21:20 状态未知: ${outcome.reason}",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }
        }
    }

    /**
     * 21:29:50 main launch:
     * 1. Waits until 21:30:00 before judging window state or submitting (never judges CLOSED at 21:29:50).
     * 2. Enters Android 16 foreground gate.
     * 3. Ensures valid session via getKqInfo (+ auto-login if EXPIRED).
     * 4. Loops 21:30-21:35: refresh location -> wait 2s -> addKqInfo -> getKqInfo readback hasQd.
     * 5. Failure backoff 3s, 4s, 5s...; hard cutoff at 21:35:00; notifies immediately on failure.
     */
    fun run212950Main(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = HARD_CUTOFF_TIME,
    ): DailyRunRecord {
        return executeCheckInWindow(
            slot = ScheduleSlot.MAIN_212950,
            waitUntilTime = WINDOW_OPEN_TIME,
            cutoffTime = deadlineTime,
            accountOverride = accountOverride,
        )
    }

    /**
     * 21:40 second check-in pass: same per-account check-in window loop as MAIN, but
     * only accounts without a success record today are processed (others are skipped).
     */
    fun run2140SecondPass(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = SECOND_2140_DEADLINE_TIME,
    ): DailyRunRecord {
        return executeCheckInWindow(
            slot = ScheduleSlot.SECOND_2140,
            waitUntilTime = null,
            cutoffTime = deadlineTime,
            accountOverride = accountOverride,
        )
    }

    /**
     * 21:50 slot: checks session (re-logins with default account if expired), then runs check-in
     * if not yet signed in today.
     */
    fun run2150CheckIn(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = CUTOFF_2150_TIME,
    ): DailyRunRecord {
        return executeCheckInWindow(
            slot = ScheduleSlot.CHECKIN_2150,
            waitUntilTime = null,
            cutoffTime = deadlineTime,
            accountOverride = accountOverride,
        )
    }

    /**
     * Immediate foreground check-in run within the active server window (for manual verification).
     */
    fun runImmediateWindowCheckIn(
        accountOverride: Account? = null,
        cutoffTime: LocalTime? = null,
    ): DailyRunRecord {
        val cutoff = cutoffTime ?: clock.nowTime().plusMinutes(2)
        return executeCheckInWindow(
            slot = ScheduleSlot.CHECKIN_2150,
            waitUntilTime = null,
            cutoffTime = cutoff,
            accountOverride = accountOverride,
        )
    }

    /**
     * Runs one schedule slot for every account that opted into automatic check-in
     * (status ACTIVE && autoCheckin). Accounts are processed sequentially with a
     * randomised gap so we never hammer the server in the same second.
     */
    fun runSlotForAllAccounts(slot: ScheduleSlot): List<DailyRunRecord> {
        val accounts = eligibleAccounts()
        if (accounts.isEmpty()) {
            val skipped = recordSkipped(slot, "没有参与自动签到的账号")
            notifyVerificationSummary(slot, clock.today(), emptyList(), listOf(skipped))
            return listOf(skipped)
        }
        val today = clock.today()
        val results = ArrayList<DailyRunRecord>(accounts.size)
        val pendingAccounts: List<Account>
        if (slot == ScheduleSlot.SECOND_2140) {
            val (skipped, remaining) = accounts.partition {
                runHistoryStore.hasSucceededToday(today, it.id)
            }
            for (acc in skipped) {
                results.add(recordSkipped(slot, "今日已签到，跳过 21:40 第二轮", acc))
            }
            pendingAccounts = remaining
        } else {
            pendingAccounts = accounts
        }
        if (pendingAccounts.isNotEmpty()) {
            val slotDeadlineEpochMs = deadlineEpochMs(today, slotDeadlineTime(slot))
            results.addAll(
                runAccountsWithBudget(slot, pendingAccounts, slotDeadlineEpochMs) { acc, accountDeadlineTime ->
                    when (slot) {
                        ScheduleSlot.PRECHECK_2100 -> run2100Precheck(acc, accountDeadlineTime)
                        ScheduleSlot.RETRY_2120 -> run2120ConditionalRetry(acc, accountDeadlineTime)
                        ScheduleSlot.MAIN_212950 -> run212950Main(acc, accountDeadlineTime)
                        ScheduleSlot.VERIFY_2135 -> run2135ReadOnlyVerify(acc, accountDeadlineTime)
                        ScheduleSlot.SECOND_2140 -> run2140SecondPass(acc, accountDeadlineTime)
                        ScheduleSlot.VERIFY_2148 -> run2148ReadOnlyVerify(acc, accountDeadlineTime)
                        ScheduleSlot.CHECKIN_2150 -> run2150CheckIn(acc, accountDeadlineTime)
                    }
                },
            )
        }
        notifyVerificationSummary(slot, today, accounts, results)
        return results
    }

    /** Runs the manual "immediate check-in" for every opted-in account. */
    fun runImmediateForAllAccounts(): List<DailyRunRecord> {
        val accounts = eligibleAccounts()
        if (accounts.isEmpty()) {
            return listOf(recordSkipped(ScheduleSlot.CHECKIN_2150, "没有参与自动签到的账号"))
        }
        val slotDeadlineEpochMs = clock.nowEpochMs() + IMMEDIATE_WINDOW_MS
        return runAccountsWithBudget(ScheduleSlot.CHECKIN_2150, accounts, slotDeadlineEpochMs) { acc, accountDeadlineTime ->
            executeCheckInWindow(
                slot = ScheduleSlot.CHECKIN_2150,
                waitUntilTime = null,
                cutoffTime = accountDeadlineTime,
                accountOverride = acc,
            )
        }
    }

    /**
     * Sequential account execution with a hard slot deadline and a per-account time budget.
     * Guarantees one slow account cannot consume the whole check-in window for the rest.
     */
    private fun runAccountsWithBudget(
        slot: ScheduleSlot,
        accounts: List<Account>,
        slotDeadlineEpochMs: Long,
        runOne: (Account, LocalTime) -> DailyRunRecord,
    ): List<DailyRunRecord> {
        val results = ArrayList<DailyRunRecord>(accounts.size)
        for ((index, acc) in accounts.withIndex()) {
            val nowMs = clock.nowEpochMs()
            if (nowMs >= slotDeadlineEpochMs) {
                results.add(
                    recordTimeout(
                        slot,
                        acc,
                        "已超过槽位 ${slot.id} 截止时间 ${slotDeadlineTime(slot)}，未执行",
                    ),
                )
                continue
            }
            if (index > 0) {
                val remainingBeforeGap = slotDeadlineEpochMs - nowMs
                if (remainingBeforeGap > 0) {
                    sleeper.sleepMillis(minOf(nextAccountGapMs(), remainingBeforeGap))
                }
            }
            val accountStartMs = clock.nowEpochMs()
            if (accountStartMs >= slotDeadlineEpochMs) {
                results.add(
                    recordTimeout(
                        slot,
                        acc,
                        "等待账号间隔后已超过槽位 ${slot.id} 截止时间 ${slotDeadlineTime(slot)}，未执行",
                    ),
                )
                continue
            }
            val remainingAccounts = accounts.size - index
            val remainingMs = slotDeadlineEpochMs - accountStartMs
            val fairShareMs = remainingMs / remainingAccounts
            val budgetMs = minOf(ACCOUNT_TIME_BUDGET_MS, maxOf(fairShareMs, ACCOUNT_MIN_TIME_BUDGET_MS))
            val accountDeadlineMs = minOf(slotDeadlineEpochMs, accountStartMs + budgetMs)
            val accountDeadlineTime = Instant.ofEpochMilli(accountDeadlineMs)
                .atZone(clock.zoneId())
                .toLocalTime()
            val record = try {
                runOne(acc, accountDeadlineTime)
            } catch (e: Exception) {
                recordAndEnqueue(
                    DailyRunRecord(
                        date = clock.today(),
                        slot = slot,
                        accountId = acc.id,
                        studentId = acc.studentId,
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = CheckInFailureStage.UNKNOWN,
                        message = "账号处理异常: ${e::class.java.simpleName}: ${e.message}",
                        recordedAtEpochMs = clock.nowEpochMs(),
                    ),
                )
            }
            results.add(record)
        }
        return results
    }

    private fun slotDeadlineTime(slot: ScheduleSlot): LocalTime = when (slot) {
        ScheduleSlot.PRECHECK_2100 -> PRECHECK_DEADLINE_TIME
        ScheduleSlot.RETRY_2120 -> RETRY_DEADLINE_TIME
        ScheduleSlot.MAIN_212950 -> HARD_CUTOFF_TIME
        ScheduleSlot.VERIFY_2135 -> VERIFY_2135_DEADLINE_TIME
        ScheduleSlot.SECOND_2140 -> SECOND_2140_DEADLINE_TIME
        ScheduleSlot.VERIFY_2148 -> VERIFY_2148_DEADLINE_TIME
        ScheduleSlot.CHECKIN_2150 -> CUTOFF_2150_TIME
    }

    private fun deadlineEpochMs(date: LocalDate, time: LocalTime): Long {
        return LocalDateTime.of(date, time)
            .atZone(clock.zoneId())
            .toInstant()
            .toEpochMilli()
    }

    private fun recordTimeout(slot: ScheduleSlot, account: Account, message: String): DailyRunRecord {
        if (slot == ScheduleSlot.MAIN_212950 || slot == ScheduleSlot.SECOND_2140) {
            return failAndNotifyMain(
                slot = slot,
                today = clock.today(),
                account = account,
                stage = CheckInFailureStage.TIMEOUT,
                message = message,
                fallbackUsed = false,
            )
        }
        return recordAndEnqueue(
            DailyRunRecord(
                date = clock.today(),
                slot = slot,
                accountId = account.id,
                studentId = account.studentId,
                outcome = DailyRunOutcome.FAILED,
                failureStage = CheckInFailureStage.TIMEOUT,
                message = message,
                recordedAtEpochMs = clock.nowEpochMs(),
            ),
        )
    }

    private fun eligibleAccounts(): List<Account> {
        return accountRepository.listAccounts()
            .filter { it.status == com.nightpatrol.domain.model.AccountStatus.ACTIVE && it.isDefault }
    }

    private fun nextAccountGapMs(): Long {
        // 8s .. 12s jitter
        val base = ACCOUNT_GAP_MIN_MS
        val span = ACCOUNT_GAP_MAX_MS - ACCOUNT_GAP_MIN_MS
        return base + (span * Math.random()).toLong()
    }

    private fun executeCheckInWindow(
        slot: ScheduleSlot,
        waitUntilTime: LocalTime?,
        cutoffTime: LocalTime,
        accountOverride: Account? = null,
    ): DailyRunRecord {
        val account = accountOverride ?: requireDefaultAccount() ?: return recordSkipped(slot, "未配置默认账号")
        val today = clock.today()
        if (!clock.nowTime().isBefore(cutoffTime)) {
            return failAndNotifyMain(
                slot = slot,
                today = today,
                account = account,
                stage = CheckInFailureStage.TIMEOUT,
                message = "已超过截止时间 $cutoffTime，未开始会话检查/提交",
                fallbackUsed = false,
            )
        }

        // Critical rule: wait until 21:30:00 before fetching window state or submitting.
        val nowTime = clock.nowTime()
        if (waitUntilTime != null && nowTime.isBefore(waitUntilTime)) {
            val waitMs = Duration.between(nowTime, waitUntilTime).toMillis()
            sleeper.sleepMillis(waitMs)
            if (!clock.nowTime().isBefore(cutoffTime)) {
                return failAndNotifyMain(
                    slot = slot,
                    today = today,
                    account = account,
                    stage = CheckInFailureStage.TIMEOUT,
                    message = "等待签到窗口后已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交",
                    fallbackUsed = false,
                )
            }
        }

        val sessionReady = when (val auth = autoLoginUseCase.ensureValidSession(account)) {
            is EnsureSessionOutcome.Ready -> auth
            is EnsureSessionOutcome.AuthFailed -> {
                return failAndNotifyMain(
                    slot = slot,
                    today = today,
                    account = account,
                    stage = mapAuthStage(auth.stage),
                    message = auth.reason,
                    fallbackUsed = false,
                )
            }
            is EnsureSessionOutcome.UnknownState -> {
                return failAndNotifyMain(
                    slot = slot,
                    today = today,
                    account = account,
                    stage = CheckInFailureStage.AUTH_SESSION,
                    message = auth.reason,
                    fallbackUsed = false,
                )
            }
        }

        val initialSnapshot = sessionReady.evaluation.snapshot
        if (initialSnapshot?.hasQd == true) {
            schedulePlanner.scheduleNextDay(today)
            return recordAndEnqueue(
                DailyRunRecord(
                    date = today,
                    slot = slot,
                    accountId = account.id,
                    studentId = account.studentId,
                    outcome = DailyRunOutcome.SUCCESS_SILENT,
                    message = "服务端已确认今日已签到",
                    checkedInAtEpochMs = clock.nowEpochMs(),
                    recordedAtEpochMs = clock.nowEpochMs(),
                ),
            )
        }

        if (!clock.nowTime().isBefore(cutoffTime)) {
            return failAndNotifyMain(
                slot = slot,
                today = today,
                account = account,
                stage = CheckInFailureStage.TIMEOUT,
                message = "会话检查完成时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交",
                fallbackUsed = false,
            )
        }

        if (initialSnapshot?.windowState == CheckInWindowState.CLOSED) {
            return failAndNotifyMain(
                slot = slot,
                today = today,
                account = account,
                stage = CheckInFailureStage.WINDOW_CLOSED,
                message = "21:30 后服务端仍返回签到窗口已关闭",
                fallbackUsed = false,
            )
        }

        when (val gate = foregroundGate.ensureForegroundGate()) {
            is ForegroundGateResult.Denied -> {
                return failAndNotifyMain(
                    slot = slot,
                    today = today,
                    account = account,
                    stage = CheckInFailureStage.FGS_DENIED,
                    message = "前台定位门拉起被拒: ${gate.reason}",
                    fallbackUsed = false,
                )
            }
            ForegroundGateResult.Ready -> Unit
        }

        if (!clock.nowTime().isBefore(cutoffTime)) {
            return failAndNotifyMain(
                slot = slot,
                today = today,
                account = account,
                stage = CheckInFailureStage.TIMEOUT,
                message = "前台门校验完成时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交",
                fallbackUsed = false,
            )
        }

        var dynamicFences = initialSnapshot?.allowedFences.orEmpty()
        var lastStage = CheckInFailureStage.UNKNOWN
        var lastMessage = "签到未在截止时间前完成"
        var usedFallback = false
        var backoffSeconds = INITIAL_BACKOFF_SECONDS

        while (clock.nowTime().isBefore(cutoffTime)) {
            val refreshProbe = protocolClient.probeKqInfo(account.id)
            val refreshEval = sessionEvaluator.evaluate(refreshProbe)
            if (refreshEval.state == SessionState.VALID && refreshEval.snapshot != null) {
                val snap = refreshEval.snapshot
                if (snap.allowedFences.isNotEmpty()) {
                    dynamicFences = snap.allowedFences
                }
                if (snap.hasQd) {
                    schedulePlanner.scheduleNextDay(today)
                    return recordAndEnqueue(
                        DailyRunRecord(
                            date = today,
                            slot = slot,
                            accountId = account.id,
                            studentId = account.studentId,
                            outcome = DailyRunOutcome.SUCCESS_SILENT,
                            message = "服务端已确认今日已签到",
                            checkedInAtEpochMs = clock.nowEpochMs(),
                            recordedAtEpochMs = clock.nowEpochMs(),
                        ),
                    )
                }
            }

            if (!clock.nowTime().isBefore(cutoffTime)) {
                if (lastStage == CheckInFailureStage.UNKNOWN) {
                    lastStage = CheckInFailureStage.TIMEOUT
                    lastMessage = "到达提交阶段时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交"
                }
                break
            }

            val locResult = locationProvider.acquireLocation(ACTIVE_LOCATION_TIMEOUT_MS)
            val validLocation = when (locResult) {
                is LocationAcquisitionResult.Failed -> {
                    lastStage = CheckInFailureStage.LOCATION
                    lastMessage = locResult.reason
                    null
                }
                is LocationAcquisitionResult.Acquired -> {
                    if (locResult.snapshot.isFallback) usedFallback = true
                    when (val validation = locationValidator.validate(locResult.snapshot, clock.nowEpochMs(), dynamicFences)) {
                        is LocationValidationResult.Valid -> validation
                        is LocationValidationResult.Invalid -> {
                            lastStage = if (validation.reason == LocationFailureReason.OUTSIDE_GEOFENCE) {
                                CheckInFailureStage.GEOFENCE
                            } else {
                                CheckInFailureStage.LOCATION
                            }
                            lastMessage = validation.detail
                            null
                        }
                    }
                }
            }

            if (!clock.nowTime().isBefore(cutoffTime)) {
                if (lastStage == CheckInFailureStage.UNKNOWN) {
                    lastStage = CheckInFailureStage.TIMEOUT
                    lastMessage = "定位完成时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交"
                }
                break
            }

            if (validLocation != null) {
                // Spec: refresh location/snapshot -> wait 2 seconds -> submit.
                sleeper.sleepMillis(PRE_SUBMIT_SETTLE_MS)
                if (!clock.nowTime().isBefore(cutoffTime)) {
                    if (lastStage == CheckInFailureStage.UNKNOWN) {
                        lastStage = CheckInFailureStage.TIMEOUT
                        lastMessage = "到达提交阶段时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交"
                    }
                    break
                }

                val addressToSubmit = validLocation.matchedFenceName?.takeIf { it.isNotBlank() }
                    ?: validLocation.snapshot.addressText
                val submitResp = protocolClient.submitAddKqInfo(
                    accountId = account.id,
                    request = AddKqInfoRequest(
                        kqwzxx = addressToSubmit,
                        jdzb = validLocation.convertedPoint.longitude,
                        wdzb = validLocation.convertedPoint.latitude,
                    ),
                )

                if (submitResp.networkError != null || submitResp.code != 0) {
                    lastStage = CheckInFailureStage.SUBMIT
                    lastMessage = submitResp.networkError ?: "addKqInfo 返回 code=${submitResp.code}: ${submitResp.message.orEmpty()}"
                } else {
                    // Spec: addKqInfo code:0 is NOT success; MUST readback getKqInfo QD_INFO.hasQd.
                    val readbackProbe = protocolClient.probeKqInfo(account.id)
                    val readbackEval = sessionEvaluator.evaluate(readbackProbe)
                    if (readbackEval.state == SessionState.VALID && readbackEval.snapshot?.hasQd == true) {
                        schedulePlanner.scheduleNextDay(today)
                        return recordAndEnqueue(
                            DailyRunRecord(
                                date = today,
                                slot = slot,
                                accountId = account.id,
                                studentId = account.studentId,
                                outcome = DailyRunOutcome.SUCCESS_SILENT,
                                message = if (usedFallback) "签到成功（使用 LOCATION_FALLBACK 定位）" else "签到成功",
                                checkedInAtEpochMs = clock.nowEpochMs(),
                                locationFallback = usedFallback,
                                recordedAtEpochMs = clock.nowEpochMs(),
                            ),
                        )
                    } else {
                        lastStage = CheckInFailureStage.READBACK
                        lastMessage = "addKqInfo 返回 code:0，但 getKqInfo 回读未确认 hasQd=true (${readbackEval.reason})"
                    }
                }
            }

            val remainingMs = Duration.between(clock.nowTime(), cutoffTime).toMillis()
            if (remainingMs <= 0) break
            val sleepMs = minOf(backoffSeconds * 1_000L, remainingMs)
            val retryMinutes = Math.ceil(sleepMs / 60_000.0).toInt()
            notificationPolicy.notifyRetry(
                NotificationPayload(
                    date = today,
                    category = NotificationCategory.CHECKIN_FAILED,
                    title = "签到失败，${retryMinutes} 分钟后重试",
                    stageCode = lastStage.code,
                    detail = lastMessage,
                    nextStep = lastStage.nextStepHint,
                    retryAfterMinutes = retryMinutes,
                ),
            )
            sleeper.sleepMillis(sleepMs)
            backoffSeconds += 1
        }

        if (lastStage == CheckInFailureStage.UNKNOWN) {
            lastStage = CheckInFailureStage.TIMEOUT
            if (lastMessage == "签到未在截止时间前完成") {
                lastMessage = "到达提交阶段时已超过截止时间 $cutoffTime (当前 ${clock.nowTime().withNano(0)})，未提交"
            }
        }

        schedulePlanner.scheduleNextDay(today)
        return failAndNotifyMain(
            slot = slot,
            today = today,
            account = account,
            stage = lastStage,
            message = lastMessage,
            fallbackUsed = usedFallback,
        )
    }

    /**
     * 21:35 slot: read-only confirmation of today's hasQd.
     * Quiet if signed in; if not signed in, notifies ONLY if not already notified today.
     */
    fun run2135ReadOnlyVerify(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = VERIFY_2135_DEADLINE_TIME,
    ): DailyRunRecord {
        return runReadOnlyVerify(
            slot = ScheduleSlot.VERIFY_2135,
            timeLabel = "21:35",
            accountOverride = accountOverride,
            deadlineTime = deadlineTime,
        )
    }

    /** 21:48 slot: read-only final verification after the 21:40 second pass. */
    fun run2148ReadOnlyVerify(
        accountOverride: Account? = null,
        deadlineTime: LocalTime = VERIFY_2148_DEADLINE_TIME,
    ): DailyRunRecord {
        return runReadOnlyVerify(
            slot = ScheduleSlot.VERIFY_2148,
            timeLabel = "21:48",
            accountOverride = accountOverride,
            deadlineTime = deadlineTime,
        )
    }

    private fun runReadOnlyVerify(
        slot: ScheduleSlot,
        timeLabel: String,
        accountOverride: Account?,
        deadlineTime: LocalTime,
    ): DailyRunRecord {
        val today = clock.today()
        val account = accountOverride ?: requireDefaultAccount() ?: return recordSkipped(slot, "未配置默认账号")
        if (!clock.nowTime().isBefore(deadlineTime)) {
            return recordTimeout(
                slot,
                account,
                "已超过 $timeLabel 槽位截止时间 $deadlineTime，未执行只读复核",
            )
        }

        val probe = protocolClient.probeKqInfo(account.id)
        val eval = sessionEvaluator.evaluate(probe)

        if (eval.state == SessionState.VALID && eval.snapshot?.hasQd == true) {
            return recordAndEnqueue(
                DailyRunRecord(
                    date = today,
                    slot = slot,
                    accountId = account.id,
                    studentId = account.studentId,
                    outcome = DailyRunOutcome.SUCCESS_SILENT,
                    message = "$timeLabel 只读复核确认已签到",
                    checkedInAtEpochMs = clock.nowEpochMs(),
                    recordedAtEpochMs = clock.nowEpochMs(),
                ),
            )
        }

        val stage = if (eval.state == SessionState.EXPIRED) {
            CheckInFailureStage.AUTH_SESSION
        } else {
            CheckInFailureStage.READBACK
        }
        val detail = "$timeLabel 只读复核未确认已签到: ${eval.reason}"

        return recordAndEnqueue(
            DailyRunRecord(
                date = today,
                slot = slot,
                accountId = account.id,
                studentId = account.studentId,
                outcome = DailyRunOutcome.FAILED,
                failureStage = stage,
                message = detail,
                recordedAtEpochMs = clock.nowEpochMs(),
            ),
        )
    }

    /**
     * Sends exactly one summary notification after either verify slot has processed all
     * participating accounts. Categories are separate from failure/success categories so
     * existing dedupe keys can never swallow or be swallowed by verification summaries.
     */
    private fun notifyVerificationSummary(
        slot: ScheduleSlot,
        today: LocalDate,
        accounts: List<Account>,
        results: List<DailyRunRecord>,
    ) {
        val category = when (slot) {
            ScheduleSlot.VERIFY_2135 -> NotificationCategory.VERIFY_2135_SUMMARY
            ScheduleSlot.VERIFY_2148 -> NotificationCategory.VERIFY_2148_SUMMARY
            else -> return
        }
        val resultByAccount = results.associateBy { it.accountId }
        val lines = accounts.map { acc ->
            val name = if (acc.label.isNotBlank() && acc.label != acc.studentId) {
                "${acc.label}（${acc.studentId}）"
            } else {
                acc.studentId
            }
            val signed = resultByAccount[acc.id]?.outcome == DailyRunOutcome.SUCCESS_SILENT
            "$name：${if (signed) "已签到" else "未签到"}"
        }
        val signedCount = accounts.count {
            resultByAccount[it.id]?.outcome == DailyRunOutcome.SUCCESS_SILENT
        }
        val timeLabel = if (slot == ScheduleSlot.VERIFY_2135) "21:35" else "21:48"
        val title = if (accounts.isEmpty()) {
            "$timeLabel 复核结果：暂无参与账号"
        } else {
            "$timeLabel 复核结果：$signedCount/${accounts.size} 已签到"
        }
        val detail = if (lines.isEmpty()) "没有参与自动签到的账号" else lines.joinToString("\n")
        notificationPolicy.notifyVerificationSummary(
            NotificationPayload(
                date = today,
                category = category,
                title = title,
                stageCode = "",
                detail = detail,
                nextStep = "",
            ),
        )
    }

    private fun failAndNotifyMain(
        slot: ScheduleSlot,
        today: LocalDate,
        account: Account,
        stage: CheckInFailureStage,
        message: String,
        fallbackUsed: Boolean,
    ): DailyRunRecord {
        if (!runHistoryStore.hasSucceededToday(today, account.id)) {
            notificationPolicy.notifyFailureIfAllowed(
                NotificationPayload(
                    date = today,
                    category = NotificationCategory.CHECKIN_FAILED,
                    title = "签到失败",
                    stageCode = stage.code,
                    detail = message,
                    nextStep = stage.nextStepHint,
                ),
            )
        }
        return recordAndEnqueue(
            DailyRunRecord(
                date = today,
                slot = slot,
                accountId = account.id,
                studentId = account.studentId,
                outcome = DailyRunOutcome.FAILED,
                failureStage = stage,
                message = message,
                locationFallback = fallbackUsed,
                recordedAtEpochMs = clock.nowEpochMs(),
            ),
        )
    }

    private fun requireDefaultAccount(): Account? = accountRepository.getDefaultAccount()

    private fun recordSkipped(slot: ScheduleSlot, reason: String, account: Account? = null): DailyRunRecord {
        return recordAndEnqueue(
            DailyRunRecord(
                date = clock.today(),
                slot = slot,
                accountId = account?.id ?: "",
                studentId = account?.studentId ?: "",
                outcome = DailyRunOutcome.SKIPPED,
                message = reason,
                recordedAtEpochMs = clock.nowEpochMs(),
            ),
        )
    }


    /**
     * True when this failed run was rejected because the request landed outside
     * the school's check-in window. Semantics copied from the HarmonyOS
     * SignLog.isOutOfWindow(): such attempts must not colour the 7-day chart red.
     */
    private fun isOutOfWindowFailure(record: DailyRunRecord): Boolean {
        if (record.outcome != DailyRunOutcome.FAILED) return false
        // Most reliable signal: the orchestrator already classified it as WINDOW_CLOSED.
        if (record.failureStage?.name == "WINDOW_CLOSED") return true
        val message = record.message ?: return false
        return message.contains("不在考勤时段") ||
            message.contains("不在时段") ||
            message.contains("E101080000000") ||
            message.contains("签到窗口已关闭") ||
            message.contains("窗口已关闭")
    }

    private fun recordAndEnqueue(record: DailyRunRecord): DailyRunRecord {
        if (record.outcome == DailyRunOutcome.SUCCESS_SILENT &&
            record.slot != ScheduleSlot.VERIFY_2135 &&
            record.slot != ScheduleSlot.VERIFY_2148
        ) {
            val at = record.checkedInAtEpochMs ?: record.recordedAtEpochMs
            val hhmm = java.time.Instant.ofEpochMilli(at)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalTime()
                .withNano(0)
            notificationPolicy.notifySuccessIfAllowed(
                NotificationPayload(
                    date = record.date,
                    category = NotificationCategory.SUCCESS,
                    title = "星哨签到成功",
                    stageCode = "",
                    detail = "${record.date} 已签到（$hhmm）",
                    nextStep = "无需操作",
                ),
            )
        }
        // Mirror the HarmonyOS behaviour: a failure that the server rejects with
        // "not inside the check-in window" is NOT written to the run history, so
        // the 7-day chart never shows a red cell for an out-of-window attempt.
        // The run log (event queue) still records it for troubleshooting.
        if (!isOutOfWindowFailure(record)) {
            runHistoryStore.record(record)
        }
        eventQueueStore.enqueue(
            RunEvent(
                eventId = UUID.randomUUID().toString(),
                date = record.date,
                slot = record.slot.id,
                studentId = record.studentId,
                outcome = record.outcome.name,
                stage = record.failureStage?.code,
                message = record.message,
                locationFallback = record.locationFallback,
                timestampEpochMs = record.recordedAtEpochMs,
            ),
        )
        return record
    }

    private fun mapAuthStage(stage: AuthStage): CheckInFailureStage = when (stage) {
        AuthStage.PAGE -> CheckInFailureStage.AUTH_PAGE
        AuthStage.SLIDER -> CheckInFailureStage.AUTH_SLIDER
        AuthStage.LOGIN -> CheckInFailureStage.AUTH_LOGIN
        AuthStage.TICKET -> CheckInFailureStage.AUTH_TICKET
        AuthStage.SESSION -> CheckInFailureStage.AUTH_SESSION
    }

    companion object {
        private const val ACCOUNT_GAP_MIN_MS = 8_000L
        private const val ACCOUNT_GAP_MAX_MS = 12_000L
        const val ACCOUNT_TIME_BUDGET_MS = 60_000L
        private const val ACCOUNT_MIN_TIME_BUDGET_MS = 15_000L
        private const val IMMEDIATE_WINDOW_MS = 120_000L
        val PRECHECK_DEADLINE_TIME: LocalTime = LocalTime.of(21, 15, 0)
        val RETRY_DEADLINE_TIME: LocalTime = LocalTime.of(21, 25, 0)
        val VERIFY_2135_DEADLINE_TIME: LocalTime = LocalTime.of(21, 39, 0)
        val SECOND_2140_DEADLINE_TIME: LocalTime = LocalTime.of(21, 47, 0)
        val VERIFY_2148_DEADLINE_TIME: LocalTime = LocalTime.of(21, 49, 30)
        val WINDOW_OPEN_TIME: LocalTime = LocalTime.of(21, 30, 0)
        val HARD_CUTOFF_TIME: LocalTime = LocalTime.of(21, 35, 0)
        val CUTOFF_2150_TIME: LocalTime = LocalTime.of(21, 52, 0)
        const val ACTIVE_LOCATION_TIMEOUT_MS = 9_000L
        const val PRE_SUBMIT_SETTLE_MS = 2_000L
        const val INITIAL_BACKOFF_SECONDS = 3L
    }
}
