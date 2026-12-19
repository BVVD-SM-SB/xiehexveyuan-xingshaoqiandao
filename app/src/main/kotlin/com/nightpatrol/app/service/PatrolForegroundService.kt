package com.nightpatrol.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.domain.model.CheckInFailureStage
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.port.ForegroundGateResult
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * Minimal no-WebView foreground gate:
 * - HTTP-only slots (21:00, 21:20, 21:35, 21:48) use shortService (no location permission needed).
 * - Location check-in slots (21:29:50, 21:40 second pass, 21:50) use location FGS when needed,
 *   recording FGS_DENIED cleanly if blocked.
 */
class PatrolForegroundService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val workLock = Any()
    private var pendingTasks = 0
    private var latestStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val appCtx = applicationContext as? NightPatrolApp
        if (appCtx != null && !appCtx.autoCheckinEnabled) {
            android.util.Log.i("NightPatrol", "service ignored, auto check-in disabled")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val slotName = intent?.getStringExtra(EXTRA_SLOT) ?: ScheduleSlot.MAIN_212950.name
        val slot = runCatching { ScheduleSlot.valueOf(slotName) }.getOrNull() ?: ScheduleSlot.MAIN_212950

        val app = applicationContext as NightPatrolApp
        synchronized(workLock) {
            pendingTasks++
            latestStartId = startId
            acquireWakeLockLocked()
        }
        val fgsResult = enterForegroundSafely(slot)

        try {
            executor.execute {
                try {
                    app.lastForegroundGateResult = fgsResult
                    app.orchestrator.runSlotForAllAccounts(slot)
                    runCatching {
                        val probeStartMs = app.clock.nowEpochMs()
                        val accounts = app.accountRepo.listAccounts()
                            .filter { it.status == com.nightpatrol.domain.model.AccountStatus.ACTIVE }
                        for (acc in accounts) {
                            if (app.clock.nowEpochMs() - probeStartMs > PROBE_TOTAL_BUDGET_MS) break
                            app.probeAndSaveSessionStatus(acc.id)
                        }
                    }
                } finally {
                    synchronized(workLock) {
                        pendingTasks = (pendingTasks - 1).coerceAtLeast(0)
                        if (pendingTasks == 0) {
                            releaseWakeLockLocked()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf(latestStartId)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(workLock) {
                pendingTasks = (pendingTasks - 1).coerceAtLeast(0)
                if (pendingTasks == 0) releaseWakeLockLocked()
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLockLocked() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NightPatrol:slot").apply {
                setReferenceCounted(false)
            }
        }
        val lock = wakeLock
        if (lock != null && !lock.isHeld) {
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLockLocked() {
        val lock = wakeLock
        if (lock != null && lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private fun enterForegroundSafely(slot: ScheduleSlot): ForegroundGateResult {
        ensureServiceChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("星哨正在执行")
            .setContentText("正在后台核验会话与位置，完成后自动退出")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        val app = applicationContext as? NightPatrolApp
        val allAccountsSigned = app != null &&
            app.allEligibleAccountsSucceededToday(app.clock.today())
        val alreadySignedInToday = slot == ScheduleSlot.CHECKIN_2150 && allAccountsSigned
        val needsLocation = when (slot) {
            ScheduleSlot.MAIN_212950 -> true
            ScheduleSlot.SECOND_2140 -> !allAccountsSigned
            ScheduleSlot.CHECKIN_2150 -> !alreadySignedInToday
            else -> false
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val fgsType = if (needsLocation) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                }
                startForeground(NOTIF_ID, notification, fgsType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (needsLocation) {
                    startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } else {
                    startForeground(NOTIF_ID, notification)
                }
            } else {
                startForeground(NOTIF_ID, notification)
            }
            ForegroundGateResult.Ready
        } catch (e: Exception) {
            // Avoid ForegroundServiceDidNotStartInTimeException when location FGS is denied.
            if (needsLocation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
                }
            }
            ForegroundGateResult.Denied("${e::class.java.simpleName}: ${e.message}")
        }
    }

    private fun ensureServiceChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "星哨后台运行", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onDestroy() {
        synchronized(workLock) {
            releaseWakeLockLocked()
            wakeLock = null
        }
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "nightpatrol_fgs"
        private const val NOTIF_ID = 1001
        private const val EXTRA_SLOT = "extra_slot"
        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val PROBE_TOTAL_BUDGET_MS = 30_000L

        fun dispatchSlot(context: Context, slot: ScheduleSlot) {
            val intent = Intent(context, PatrolForegroundService::class.java).apply {
                putExtra(EXTRA_SLOT, slot.name)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                val app = context.applicationContext as? NightPatrolApp ?: return
                val acc = app.accountRepo.getDefaultAccount()
                val detail = "${e::class.java.simpleName}: ${e.message}"
                val today = app.clock.today()
                app.logAndQueue.record(
                    DailyRunRecord(
                        date = today,
                        slot = slot,
                        accountId = acc?.id ?: "",
                        studentId = acc?.studentId ?: "",
                        outcome = DailyRunOutcome.FAILED,
                        failureStage = CheckInFailureStage.FGS_DENIED,
                        message = "后台拉起前台服务被系统拒绝: $detail",
                        recordedAtEpochMs = app.clock.nowEpochMs(),
                    ),
                )
                if (!app.allEligibleAccountsSucceededToday(today)) {
                    app.notificationPolicy.notifyFailureIfAllowed(
                        NotificationPayload(
                            date = today,
                            category = NotificationCategory.CHECKIN_FAILED,
                            title = "星哨前台服务拉起被拒 (fgs_denied)",
                            stageCode = CheckInFailureStage.FGS_DENIED.code,
                            detail = detail,
                            nextStep = CheckInFailureStage.FGS_DENIED.nextStepHint,
                        ),
                    )
                }
            }
        }
    }
}
