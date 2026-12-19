package com.nightpatrol.app.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nightpatrol.app.ui.MainActivity
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.port.NotificationPort
import java.time.LocalDate

class AndroidNotificationPort(private val context: Context) : NotificationPort {
    private val prefs = context.getSharedPreferences("nightpatrol_notify_dedupe", Context.MODE_PRIVATE)

    init {
        ensureChannel()
    }

    override fun hasNotified(date: LocalDate, category: NotificationCategory): Boolean {
        return prefs.getBoolean(dedupeKey(date, category), false)
    }

    override fun isHeadsUpEnabled(): Boolean =
        context.getSharedPreferences("nightpatrol_config", Context.MODE_PRIVATE)
            .getBoolean(KEY_HEADS_UP, true)

    override fun send(payload: NotificationPayload) {
        if (payload.retryAfterMinutes != null) {
            sendRetryUpdate(payload)
            return
        }
        val editor = prefs.edit().putBoolean(dedupeKey(payload.date, payload.category), true)
        val cutoff = payload.date.minusDays(10L)
        for (key in prefs.all.keys) {
            val datePrefix = key.substringBefore('_')
            val parsedDate = runCatching { LocalDate.parse(datePrefix) }.getOrNull()
            if (parsedDate != null && parsedDate.isBefore(cutoff)) {
                editor.remove(key)
            }
        }
        editor.apply()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (payload.stageCode.isNotBlank()) {
                putExtra(EXTRA_FAILURE_STAGE, payload.stageCode)
                putExtra(EXTRA_FAILURE_DETAIL, payload.detail)
                putExtra(EXTRA_FAILURE_NEXT_STEP, payload.nextStep)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            payload.category.ordinal + 100,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val headsUp = isHeadsUpEnabled()
        val channel = if (headsUp) CHANNEL_ID else CHANNEL_ID_QUIET
        val body = buildList {
            if (payload.stageCode.isNotBlank()) add("卡点: ${payload.stageCode}")
            if (payload.detail.isNotBlank()) add(payload.detail)
            if (payload.nextStep.isNotBlank()) add("下一步: ${payload.nextStep}")
        }.joinToString("\n")
        val contentText = if (payload.stageCode.isNotBlank()) {
            "卡点 ${payload.stageCode}：${payload.detail.lineSequence().firstOrNull().orEmpty()}"
        } else {
            payload.detail.lineSequence().take(2).joinToString(" · ").take(180)
        }
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(payload.title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (headsUp) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(
            payload.category.ordinal + 2000,
            notification,
        )
    }

    private fun sendRetryUpdate(payload: NotificationPayload) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val headsUp = isHeadsUpEnabled()
        val channel = if (headsUp) CHANNEL_ID else CHANNEL_ID_QUIET
        val mins = payload.retryAfterMinutes ?: 0
        val title = if (mins <= 0) "签到失败，稍后重试" else "签到失败，${mins} 分钟后重试"
        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_FAILURE_STAGE, payload.stageCode)
            putExtra(EXTRA_FAILURE_DETAIL, payload.detail)
            putExtra(EXTRA_FAILURE_NEXT_STEP, payload.nextStep)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            payload.category.ordinal + 400,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(payload.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.detail))
            .setPriority(if (headsUp) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        NotificationManagerCompat.from(context).notify(RETRY_NOTIFICATION_ID, notification)
    }

    override fun sendSuccess(payload: NotificationPayload) {
        if (prefs.getBoolean(dedupeKey(payload.date, payload.category), false)) {
            return
        }
        prefs.edit().putBoolean(dedupeKey(payload.date, payload.category), true).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val headsUp = isHeadsUpEnabled()
        val channel = if (headsUp) CHANNEL_ID else CHANNEL_ID_QUIET
        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            payload.category.ordinal + 300,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.checkbox_on_background)
            .setContentTitle(payload.title)
            .setContentText(payload.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.detail))
            .setPriority(if (headsUp) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        NotificationManagerCompat.from(context).notify(payload.category.ordinal + 3000, notification)
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "星哨告警（横幅）",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "签到成功/失败时横幅提醒"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID_QUIET,
                "星哨提醒（安静）",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "只进通知栏，不横幅、不响铃"
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun dedupeKey(date: LocalDate, category: NotificationCategory): String = "${date}_${category.name}"

    companion object {
        const val CHANNEL_ID = "nightpatrol_alerts"
        const val CHANNEL_ID_QUIET = "nightpatrol_alerts_quiet"
        const val KEY_HEADS_UP = "heads_up_enabled"
        const val RETRY_NOTIFICATION_ID = 2200
        const val EXTRA_FAILURE_STAGE = "extra_failure_stage"
        const val EXTRA_FAILURE_DETAIL = "extra_failure_detail"
        const val EXTRA_FAILURE_NEXT_STEP = "extra_failure_next_step"
    }
}
