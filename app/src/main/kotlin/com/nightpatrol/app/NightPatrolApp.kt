package com.nightpatrol.app

import android.app.Application
import com.nightpatrol.app.location.AndroidLocationProvider
import com.nightpatrol.app.notify.AndroidNotificationPort
import com.nightpatrol.app.protocol.AndroidImagePixelDecoder
import com.nightpatrol.app.schedule.AndroidAlarmScheduler
import com.nightpatrol.app.schedule.SelfHealWorker
import com.nightpatrol.app.storage.AccountSessionStatus
import com.nightpatrol.app.storage.KeystoreCredentialVault
import com.nightpatrol.app.storage.PatrolLogAndQueueStorage
import com.nightpatrol.app.storage.SessionStatusStore
import com.nightpatrol.app.storage.SharedPrefsAccountRepository
import com.nightpatrol.app.storage.SharedPrefsCookiePersistence
import com.nightpatrol.domain.engine.AutoLoginUseCase
import com.nightpatrol.domain.engine.DailyOrchestrator
import com.nightpatrol.domain.engine.LocationValidator
import com.nightpatrol.domain.engine.NotificationPolicy
import com.nightpatrol.domain.engine.SchedulePlanner
import com.nightpatrol.domain.engine.SessionEvaluator
import com.nightpatrol.domain.model.AccountBookService
import com.nightpatrol.domain.model.AccountStatus
import com.nightpatrol.domain.model.CoordinatePoint
import com.nightpatrol.domain.model.GeofenceConfig
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.model.SystemPatrolClock
import com.nightpatrol.domain.model.ThreadPatrolSleeper
import com.nightpatrol.domain.port.ForegroundGatePort
import com.nightpatrol.domain.port.ForegroundGateResult
import com.nightpatrol.protocol.HttpProtocolClient
import com.nightpatrol.protocol.cas.IdsSliderChallengeSolver
import com.nightpatrol.protocol.config.ProtocolEndpoints
import com.nightpatrol.protocol.geo.Wgs84ToBd09Converter
import com.nightpatrol.protocol.kq.KqInfoParser
import com.nightpatrol.protocol.session.PerAccountCookieStore
import java.time.LocalDate

class NightPatrolApp : Application() {
    lateinit var accountRepo: SharedPrefsAccountRepository
        private set
    lateinit var credentialVault: KeystoreCredentialVault
        private set
    lateinit var accountBook: AccountBookService
        private set
    lateinit var logAndQueue: PatrolLogAndQueueStorage
        private set
    lateinit var sessionStatusStore: SessionStatusStore
        private set
    lateinit var cookieStore: PerAccountCookieStore
        private set
    lateinit var notificationPolicy: NotificationPolicy
        private set
    lateinit var protocolClient: HttpProtocolClient
        private set
    lateinit var sessionEvaluator: SessionEvaluator
        private set
    lateinit var autoLoginUseCase: AutoLoginUseCase
        private set
    lateinit var schedulePlanner: SchedulePlanner
        private set
    lateinit var orchestrator: DailyOrchestrator
        private set

    @Volatile
    var lastForegroundGateResult: ForegroundGateResult = ForegroundGateResult.Ready

    val clock = SystemPatrolClock()

    var headsUpEnabled: Boolean
        get() = getSharedPreferences("nightpatrol_config", MODE_PRIVATE).getBoolean("heads_up_enabled", true)
        set(value) {
            getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
                .edit()
                .putBoolean("heads_up_enabled", value)
                .apply()
        }

    /** Master switch for unattended check-in. Defaults to true (legacy behaviour). */
    var autoCheckinEnabled: Boolean
        get() = getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
            .getBoolean("auto_checkin_enabled", true)
        set(value) {
            getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
                .edit()
                .putBoolean("auto_checkin_enabled", value)
                .apply()
        }

    var rememberMeEnabled: Boolean
        get() = getSharedPreferences("nightpatrol_config", MODE_PRIVATE).getBoolean("remember_me_enabled", true)
        set(value) {
            getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
                .edit()
                .putBoolean("remember_me_enabled", value)
                .apply()
        }

    override fun onCreate() {
        super.onCreate()
        com.nightpatrol.app.util.ThemeUtil.apply(com.nightpatrol.app.util.ThemeUtil.mode(this))
        accountRepo = SharedPrefsAccountRepository(this)
        credentialVault = KeystoreCredentialVault(this)
        accountBook = AccountBookService(accountRepo, credentialVault)
        logAndQueue = PatrolLogAndQueueStorage(this).apply { pruneExpiredLogs() }
        sessionStatusStore = SessionStatusStore(this)

        val notificationPort = AndroidNotificationPort(this)
        notificationPolicy = NotificationPolicy(notificationPort)

        val endpoints = ProtocolEndpoints()
        val logger: (String) -> Unit = { msg -> android.util.Log.d("NightPatrolHttp", msg) }
        val cookiePersistence = SharedPrefsCookiePersistence(this).apply { pruneExpiredAll() }
        cookieStore = PerAccountCookieStore(cookiePersistence)
        protocolClient = HttpProtocolClient(
            endpoints = endpoints,
            cookieStore = cookieStore,
            sliderPort = IdsSliderChallengeSolver(
                endpoints = endpoints,
                pixelDecoder = AndroidImagePixelDecoder(),
                debugLog = logger,
            ),
            rememberMeProvider = { rememberMeEnabled },
            debugLog = logger,
        )
        sessionEvaluator = SessionEvaluator(KqInfoParser)
        autoLoginUseCase = AutoLoginUseCase(
            accountRepository = accountRepo,
            credentialVault = credentialVault,
            protocolClient = protocolClient,
            sessionEvaluator = sessionEvaluator,
            clock = clock,
        )

        val alarmScheduler = AndroidAlarmScheduler(this)
        schedulePlanner = SchedulePlanner(alarmScheduler, clock.zoneId())

        // Fallback campus geofence (BD-09); overridden dynamically by getKqInfo DD_LIST at runtime.
        val defaultGeofence = GeofenceConfig(
            center = CoordinatePoint(36.740455, 117.278198),
            radiusMeters = 500.0,
            maxAgeMs = 180_000L,
            maxAccuracyMeters = 200f,
        )
        orchestrator = DailyOrchestrator(
            accountRepository = accountRepo,
            autoLoginUseCase = autoLoginUseCase,
            protocolClient = protocolClient,
            sessionEvaluator = sessionEvaluator,
            locationProvider = AndroidLocationProvider(this),
            locationValidator = LocationValidator(defaultGeofence, Wgs84ToBd09Converter),
            foregroundGate = ForegroundGatePort { lastForegroundGateResult },
            notificationPolicy = notificationPolicy,
            runHistoryStore = logAndQueue,
            eventQueueStore = logAndQueue,
            schedulePlanner = schedulePlanner,
            clock = clock,
            sleeper = ThreadPatrolSleeper(),
        )

        SelfHealWorker.enqueuePeriodic(this)

        // Every process start re-aligns today's alarms. This is what recovers from
        // "data cleared" (app left in FLAG_STOPPED, so BOOT_COMPLETED /
        // MY_PACKAGE_REPLACED never arrived) and from the system dropping alarms.
        // Runs off the main thread because it touches persisted history.
        Thread {
            runCatching {
                reconcileTodaySchedule()
                android.util.Log.i("NightPatrol", "onCreate reconcile done")
            }.onFailure {
                android.util.Log.w("NightPatrol", "onCreate reconcile failed: ${it.message}")
            }
        }.apply { name = "np-reconcile"; isDaemon = true }.start()
    }

    /** Turns the master switch on/off; enabling re-arms today's remaining alarms. */
    fun enableAutoCheckin(enabled: Boolean) {
        autoCheckinEnabled = enabled
        if (enabled) {
            reconcileTodaySchedule()
        }
    }

    fun reconcileTodaySchedule() {
        if (!autoCheckinEnabled) {
            android.util.Log.i("NightPatrol", "reconcile skipped, auto check-in disabled")
            return
        }
        val today = clock.today()
        val need2120 = logAndQueue.did2100LoginFailToday(today)
        schedulePlanner.reconcileMissingSlots(clock.nowDateTime(), includeConditional2120 = need2120)
        if (allEligibleAccountsSucceededToday(today) || clock.nowTime().isAfter(ScheduleSlot.CHECKIN_2150.triggerTime)) {
            schedulePlanner.scheduleNextDayIfMissing(today)
        }
    }

    /** True only when every ACTIVE auto-check-in account has a success record for [date]. */
    fun allEligibleAccountsSucceededToday(date: LocalDate): Boolean {
        val accounts = accountBook.activeAutoCheckinAccounts()
        return accounts.isNotEmpty() && accounts.all { logAndQueue.hasSucceededToday(date, it.id) }
    }

    fun probeAndSaveSessionStatus(accountId: String): AccountSessionStatus {
        val eval = sessionEvaluator.evaluate(protocolClient.probeKqInfo(accountId))
        val status = AccountSessionStatus(
            accountId = accountId,
            state = eval.state,
            hasQd = eval.snapshot?.hasQd == true,
            detail = eval.reason,
            checkedAtEpochMs = clock.nowEpochMs(),
        )
        sessionStatusStore.save(status)
        return status
    }

    /**
     * Probes every account's server session (getKqInfo), serially with a small gap so we
     * never hit the server concurrently. NEEDS_REENTRY accounts are skipped (their password
     * was rejected, so auto probing would just fail again).
     * Per-account failures are swallowed and recorded as UNKNOWN so the UI still shows a row.
     */
    fun probeAllAccounts(intervalMs: Long = PROBE_GAP_MS): List<AccountSessionStatus> {
        val accounts = accountRepo.listAccounts()
            .filter { it.status == AccountStatus.ACTIVE }
        val results = ArrayList<AccountSessionStatus>(accounts.size)
        for ((index, acc) in accounts.withIndex()) {
            if (index > 0 && intervalMs > 0) {
                try {
                    Thread.sleep(intervalMs)
                } catch (e: InterruptedException) {
                    break
                }
            }
            val st = runCatching { probeAndSaveSessionStatus(acc.id) }.getOrElse { e ->
                val fallback = AccountSessionStatus(
                    accountId = acc.id,
                    state = com.nightpatrol.domain.model.SessionState.UNKNOWN,
                    hasQd = false,
                    detail = "探测失败: ${e::class.java.simpleName}: ${e.message}",
                    checkedAtEpochMs = clock.nowEpochMs(),
                )
                runCatching { sessionStatusStore.save(fallback) }
                fallback
            }
            results.add(st)
        }
        return results
    }

    companion object {
        const val PROBE_GAP_MS = 350L
    }
}
