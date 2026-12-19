package com.nightpatrol.app.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.app.service.PatrolForegroundService
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.port.AlarmSchedulerPort
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class AndroidAlarmScheduler(private val context: Context) : AlarmSchedulerPort {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun isAutoCheckinEnabled(): Boolean =
        (context.applicationContext as? NightPatrolApp)?.autoCheckinEnabled ?: true

    /** Cancels every scheduled slot for [date]. */
    fun cancelToday(date: LocalDate) {
        for (slot in ScheduleSlot.values()) {
            val pending = buildPendingIntent(
                date, slot, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            ) ?: continue
            runCatching { alarmManager.cancel(pending) }
            runCatching { pending.cancel() }
        }
        android.util.Log.i("NightPatrol", "cancelToday done for $date")
    }

    override fun scheduleSlot(date: LocalDate, slot: ScheduleSlot, triggerAtEpochMs: Long) {
        if (!isAutoCheckinEnabled()) return
        val pending = buildPendingIntent(
            date,
            slot,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        // Idempotent re-schedule: drop whatever is registered for this exact
        // PendingIntent first, so reconcile can be called any number of times
        // without ever ending up with two alarms for the same slot.
        runCatching { alarmManager.cancel(pending) }

        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pending)
        } else {
            // Inexact alarm: it will still fire, but the system may defer it
            // (ColorOS/HarmonyOS are aggressive here), so always arm a
            // WorkManager one-shot as a parallel safety net.
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pending)
            }.onFailure {
                android.util.Log.w("NightPatrol", "setAndAllowWhileIdle failed: ${it.message}")
            }
            scheduleWorkManagerBackup(context, date, slot, triggerAtEpochMs)
        }
    }

    /**
     * Parallel safety net used when the exact-alarm permission is missing.
     * Enqueued as unique work per (date, slot) so re-scheduling replaces it
     * instead of stacking up, and it no-ops when the real alarm already succeeded.
     */
    private fun scheduleWorkManagerBackup(
        context: Context,
        date: LocalDate,
        slot: ScheduleSlot,
        triggerAtEpochMs: Long,
    ) {
        val delay = (triggerAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<CheckinFallbackWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(CheckinFallbackWorker.KEY_SLOT to slot.name))
            .addTag("np_fallback")
            .build()
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "np_fallback_${date}_${slot.id}",
                ExistingWorkPolicy.REPLACE,
                request,
            )
            android.util.Log.i("NightPatrol", "fallback work enqueued for ${slot.name} in ${delay}ms")
        }.onFailure {
            android.util.Log.w("NightPatrol", "fallback work enqueue failed: ${it.message}")
        }
    }

    override fun isSlotScheduled(date: LocalDate, slot: ScheduleSlot): Boolean {
        val pending = buildPendingIntent(date, slot, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        return pending != null
    }

    private fun buildPendingIntent(date: LocalDate, slot: ScheduleSlot, flags: Int): PendingIntent? {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "${context.packageName}.ACTION_SLOT_${slot.id}"
            putExtra(EXTRA_SLOT_NAME, slot.name)
            putExtra(EXTRA_DATE_STR, date.toString())
        }
        val requestCode = (date.toEpochDay().toInt() * 10) + slot.ordinal
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }

    companion object {
        const val EXTRA_SLOT_NAME = "extra_slot_name"
        const val EXTRA_DATE_STR = "extra_date_str"
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? NightPatrolApp
        if (app != null && !app.autoCheckinEnabled) {
            android.util.Log.i("NightPatrol", "alarm ignored, auto check-in disabled")
            return
        }
        val slotName = intent.getStringExtra(AndroidAlarmScheduler.EXTRA_SLOT_NAME) ?: return
        val slot = runCatching { ScheduleSlot.valueOf(slotName) }.getOrNull() ?: return
        PatrolForegroundService.dispatchSlot(context, slot)
    }
}


/**
 * Backup path when the exact-alarm permission is unavailable and the OS may
 * defer the inexact alarm. Runs the very same slot through the foreground
 * service, but only if today's check-in has not already succeeded, so the
 * alarm path and this path never both submit.
 */
class CheckinFallbackWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val slotName = inputData.getString(KEY_SLOT) ?: return Result.success()
        val slot = runCatching { ScheduleSlot.valueOf(slotName) }.getOrNull()
            ?: return Result.success()
        val app = applicationContext as? NightPatrolApp ?: return Result.success()
        if (app.allEligibleAccountsSucceededToday(app.clock.today())) {
            android.util.Log.i("NightPatrol", "fallback skipped, already signed today")
            return Result.success()
        }
        android.util.Log.i("NightPatrol", "fallback firing for ${slot.name}")
        runCatching { PatrolForegroundService.dispatchSlot(applicationContext, slot) }
            .onFailure { android.util.Log.w("NightPatrol", "fallback dispatch failed: ${it.message}") }
        return Result.success()
    }

    companion object {
        const val KEY_SLOT = "np_fallback_slot"
    }
}

class BootAndTimeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? NightPatrolApp ?: return
        app.reconcileTodaySchedule()
        SelfHealWorker.enqueuePeriodic(context)
    }
}

class SelfHealWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? NightPatrolApp ?: return Result.success()
        if (!app.autoCheckinEnabled) {
            android.util.Log.i("NightPatrol", "self-heal skipped, auto check-in disabled")
            return Result.success()
        }
        app.reconcileTodaySchedule()
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "nightpatrol_15m_self_heal"

        fun enqueuePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SelfHealWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
