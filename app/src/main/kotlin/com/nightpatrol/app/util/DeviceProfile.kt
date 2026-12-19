package com.nightpatrol.app.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Detects the phone vendor and provides the most common "why was my check-in
 * missed" hint plus a best-effort deep link into that vendor's power settings.
 */
object DeviceProfile {

    enum class Vendor { XIAOMI, OPPO, VIVO, HUAWEI, SAMSUNG, MEIZU, OTHER }

    val manufacturer: String = Build.MANUFACTURER.orEmpty()
    val brand: String = Build.BRAND.orEmpty()
    val model: String = Build.MODEL.orEmpty()
    val sdkInt: Int = Build.VERSION.SDK_INT

    val vendor: Vendor = run {
        val m = (manufacturer + " " + brand).lowercase()
        when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> Vendor.XIAOMI
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> Vendor.OPPO
            m.contains("vivo") || m.contains("iqoo") -> Vendor.VIVO
            m.contains("huawei") || m.contains("honor") -> Vendor.HUAWEI
            m.contains("samsung") -> Vendor.SAMSUNG
            m.contains("meizu") -> Vendor.MEIZU
            else -> Vendor.OTHER
        }
    }

    val label: String
        get() = when (vendor) {
            Vendor.XIAOMI -> "小米 / 红米"
            Vendor.OPPO -> "OPPO / realme / 一加"
            Vendor.VIVO -> "vivo / iQOO"
            Vendor.HUAWEI -> "华为 / 荣耀"
            Vendor.SAMSUNG -> "三星"
            Vendor.MEIZU -> "魅族"
            Vendor.OTHER -> "其他"
        }

    val hint: String
        get() = when (vendor) {
            Vendor.XIAOMI -> "这类机型最常见漏签原因：省电策略要设为「无限制」，并打开「自启动」。"
            Vendor.OPPO -> "这类机型最常见漏签原因：关掉「应用速冻」，并在「耗电管理」里允许后台运行。"
            Vendor.VIVO -> "这类机型最常见漏签原因：允许后台高耗电，关闭「后台清理」。"
            Vendor.HUAWEI -> "这类机型最常见漏签原因：「应用启动管理」设为手动管理，并允许后台运行。"
            Vendor.SAMSUNG -> "这类机型最常见漏签原因：把应用从「休眠应用」移出，并关闭电池优化。"
            Vendor.MEIZU -> "这类机型最常见漏签原因：允许自启动与后台运行。"
            Vendor.OTHER -> "请确认已允许后台运行、关闭电池优化，并打开自启动。"
        }

    /** Step-by-step text shown on the first-run setup page. */
    val steps: List<String>
        get() = when (vendor) {
            Vendor.XIAOMI -> listOf(
                "设置 → 电池与性能 → 省电策略 → 本应用 → 无限制",
                "设置 → 应用 → 本应用 → 自启动 → 打开",
                "最近任务里下拉本应用卡片 → 加锁",
            )
            Vendor.OPPO -> listOf(
                "设置 → 电池 → 更多设置 → 应用速冻 → 关闭本应用",
                "设置 → 电池 → 耗电管理 → 本应用 → 允许后台运行",
                "最近任务里下拉本应用卡片 → 加锁",
            )
            Vendor.VIVO -> listOf(
                "设置 → 电池 → 后台耗电管理 → 本应用 → 允许",
                "i 管家 → 应用管理 → 自启动 → 本应用 → 打开",
                "设置 → 电池 → 后台高耗电 → 允许",
            )
            Vendor.HUAWEI -> listOf(
                "设置 → 应用 → 应用启动管理 → 本应用 → 手动管理（三项全开）",
                "设置 → 电池 → 更多电池设置 → 保持后台活动",
                "最近任务里下拉本应用卡片 → 加锁",
            )
            Vendor.SAMSUNG -> listOf(
                "设置 → 电池 → 后台使用限制 → 从休眠应用里移除本应用",
                "设置 → 电池 → 电池优化 → 本应用 → 未优化",
            )
            Vendor.MEIZU -> listOf(
                "手机管家 → 权限管理 → 后台管理 → 本应用 → 允许",
                "手机管家 → 权限管理 → 自启动 → 本应用 → 打开",
            )
            Vendor.OTHER -> listOf(
                "设置 → 应用 → 本应用 → 电池 → 不受限制",
                "设置 → 应用 → 本应用 → 自启动 → 打开",
            )
        }

    /** Deep links tried in order: vendor page first, generic fallbacks last. */
    fun vendorDeepLinks(): List<Pair<String, String>> = when (vendor) {
        Vendor.XIAOMI -> listOf(
            "com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        )
        Vendor.OPPO -> listOf(
            "com.oplus.battery" to "com.oplus.powermanager.fuelgaue.PowerConsumptionManagingActivity",
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        )
        Vendor.VIVO -> listOf(
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        )
        Vendor.HUAWEI -> listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        )
        Vendor.SAMSUNG -> listOf(
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        )
        Vendor.MEIZU -> listOf(
            "com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity",
        )
        Vendor.OTHER -> emptyList()
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }

    /** Tries vendor-specific power pages, then generic fallbacks. Returns a toast message. */
    fun openPowerSettings(activity: Activity): String {
        val candidates: List<Pair<String, String>> = vendorDeepLinks()

        for ((pkg, cls) in candidates) {
            try {
                activity.startActivity(Intent().apply {
                    setClassName(pkg, cls)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                return "已打开厂商省电设置"
            } catch (e: Exception) {
                // next candidate
            }
        }

        try {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            return "已打开系统电池优化列表（该厂商专用页跳不过去）"
        } catch (e: Exception) {
            // next fallback
        }

        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null),
                )
            )
            return "已打开应用详情页（请手动进电池/后台设置）"
        } catch (e: Exception) {
            // give up
        }

        return "无法打开任何设置页，请手动进「设置 → 应用 → 本应用 → 电池/后台」"
    }
}
