package com.nightpatrol.app.util

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * Runtime health check for "will the 21:xx alarm actually fire on this phone".
 *
 * Five signals, all cheap (<1ms) so they can be re-checked on every onResume:
 *   1. battery optimisation exemption      (PowerManager.isIgnoringBatteryOptimizations)
 *   2. app standby bucket                  (UsageStatsManager.getAppStandbyBucket, API 28+)
 *   3. exact alarm permission              (AlarmManager.canScheduleExactAlarms, API 31+)
 *   4. system "background restricted" flag (ActivityManager.isBackgroundRestricted, API 28+)
 *   5. RUN_IN_BACKGROUND app-op            (AppOpsManager, catches ColorOS/MIUI style limits)
 *
 * Standby buckets: 5=EXEMPTED 10=ACTIVE 20=WORKING_SET 30=FREQUENT 40=RARE 45=RESTRICTED.
 * RARE(40)/RESTRICTED(45) are the two levels where the system may defer alarms for hours,
 * so anything >= 40 counts as a failure.
 */
object VendorHealth {

    data class Report(
        val vendorLabel: String,
        val model: String,
        val batteryExempt: Boolean,
        val bucket: Int,
        val exactAlarmOk: Boolean,
        val backgroundRestricted: Boolean,
        val runInBackgroundAllowed: Boolean,
    ) {
        val bucketKnown: Boolean get() = bucket > 0
        val bucketOk: Boolean get() = !bucketKnown || bucket < BUCKET_RARE
        val batteryOk: Boolean get() = batteryExempt
        val alarmOk: Boolean get() = exactAlarmOk
        val restrictedOk: Boolean get() = !backgroundRestricted
        val runInBackgroundOk: Boolean get() = runInBackgroundAllowed

        val allOk: Boolean
            get() = batteryOk && bucketOk && alarmOk && restrictedOk && runInBackgroundOk

        val bucketText: String
            get() = when {
                !bucketKnown -> "未知（系统版本过低，跳过检测）"
                bucket <= BUCKET_ACTIVE -> "活跃（豁免）"
                bucket <= BUCKET_WORKING_SET -> "工作集"
                bucket <= BUCKET_FREQUENT -> "常用"
                bucket <= BUCKET_RARE -> "少用"
                else -> "受限"
            }
    }

    private const val BUCKET_EXEMPTED = 5
    private const val BUCKET_ACTIVE = 10
    private const val BUCKET_WORKING_SET = 20
    private const val BUCKET_FREQUENT = 30
    private const val BUCKET_RARE = 40

    fun check(context: Context): Report {
        val battery = DeviceProfile.isIgnoringBatteryOptimizations(context)

        var bucket = -1
        var restricted = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            bucket = try {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                usm.appStandbyBucket
            } catch (e: Exception) {
                -1
            }
            restricted = try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                am.isBackgroundRestricted
            } catch (e: Exception) {
                false
            }
        }

        var exactOk = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            exactOk = try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.canScheduleExactAlarms()
            } catch (e: Exception) {
                false
            }
        }

        val runInBackground = try {
            val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = ops.unsafeCheckOpNoThrow(
                "android:run_in_background",
                Process.myUid(),
                context.packageName,
            )
            mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
        } catch (e: Exception) {
            true // unknown -> do not raise a false alarm
        }

        return Report(
            vendorLabel = DeviceProfile.label,
            model = DeviceProfile.model,
            batteryExempt = battery,
            bucket = bucket,
            exactAlarmOk = exactOk,
            backgroundRestricted = restricted,
            runInBackgroundAllowed = runInBackground,
        )
    }

    /** One-line banner text for health problems, or null when everything is healthy. */
    fun bannerText(report: Report): String? {
        if (report.allOk) return null
        val problems = buildList {
            if (!report.batteryOk) add("未关电池优化")
            if (!report.bucketOk) add("待机桶=${report.bucketText}")
            if (!report.alarmOk) add("精确闹钟未授权")
            if (!report.restrictedOk) add("系统标记为后台受限")
            if (!report.runInBackgroundOk) add("后台运行被禁止")
        }
        return "本机后台可能被限制（${problems.joinToString("、")}），自动签到可能漏签"
    }
}
