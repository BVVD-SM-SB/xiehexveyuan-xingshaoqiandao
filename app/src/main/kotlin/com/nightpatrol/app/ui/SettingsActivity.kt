package com.nightpatrol.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.app.util.DeviceProfile
import com.nightpatrol.app.util.ThemeUtil
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload

/**
 * 设置页：横幅通知、清除本地会话、主题。
 */
class SettingsActivity : AppCompatActivity() {

    private val app get() = application as NightPatrolApp
    private lateinit var permissionText: TextView

    private fun clearLoginState() {
        val acc = app.accountRepo.getDefaultAccount()
        if (acc != null) {
            app.cookieStore.clear(acc.id)
            Toast.makeText(this@SettingsActivity, "已清除登录状态", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this@SettingsActivity, "还没有默认账号", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val bg = ThemeUtil.bg(this)
        val fg = ThemeUtil.text(this)
        val sub = ThemeUtil.subText(this)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding((16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }

        fun text(t: String, size: Float, bold: Boolean = false): TextView = TextView(this).apply {
            this.text = t
            textSize = size
            setTextColor(fg)
            if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val backArrow = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(fg)
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { finish() }
        }
        headerRow.addView(backArrow)
        headerRow.addView(TextView(this).apply {
            text = "设置"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        PressableItem.attach(backArrow, ThemeUtil.isDark(this)) { finish() }
        container.addView(headerRow)

        // ---- device profile block (new) ----
        val devDark = ThemeUtil.isDark(this)
        container.addView(TextView(this).apply {
            text = "本机：" + DeviceProfile.label + " " + DeviceProfile.model
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        })
        container.addView(TextView(this).apply {
            text = DeviceProfile.hint
            textSize = 12f
            setTextColor(sub)
            setPadding(0, 0, 0, (4 * dp).toInt())
        })
        val ignoreOpt = DeviceProfile.isIgnoringBatteryOptimizations(this)
        container.addView(TextView(this).apply {
            text = if (ignoreOpt) "✅ 已允许后台运行（已忽略电池优化）" else "❌ 未允许后台运行（会被省电策略限制）"
            textSize = 12f
            setTextColor(if (ignoreOpt) ThemeUtil.chartSignedFg(this@SettingsActivity) else ThemeUtil.chartFailedFg(this@SettingsActivity))
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        val powerBtn = Button(this).apply {
            text = "打开省电设置"
            setOnClickListener {
                val msg = DeviceProfile.openPowerSettings(this@SettingsActivity)
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
        PressableItem.attach(powerBtn, devDark) {
            val msg = DeviceProfile.openPowerSettings(this@SettingsActivity)
            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
        }
        container.addView(powerBtn)

        // 横幅通知开关（长按：debug 测试通知）
        val headsUpBtn = androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "横幅通知"
            setTextColor(fg)
            isChecked = app.headsUpEnabled
            setOnCheckedChangeListener { _, checked ->
                app.headsUpEnabled = checked
                Toast.makeText(this@SettingsActivity, if (checked) "已开启横幅通知" else "已关闭横幅通知（只进通知栏）", Toast.LENGTH_SHORT).show()
            }
            setOnLongClickListener {
                if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    val today = app.clock.today()
                    getSharedPreferences("nightpatrol_notify_dedupe", MODE_PRIVATE)
                        .edit()
                        .remove("${today}_CHECKIN_FAILED")
                        .remove("${today}_SUCCESS")
                        .apply()
                    app.notificationPolicy.notifySuccessIfAllowed(
                        NotificationPayload(
                            date = today,
                            category = NotificationCategory.SUCCESS,
                            title = "星哨签到成功（测试）",
                            stageCode = "",
                            detail = "$today 已签到（测试通知）",
                            nextStep = "无需操作",
                        ),
                    )
                    app.notificationPolicy.notifyRetry(
                        NotificationPayload(
                            date = today,
                            category = NotificationCategory.CHECKIN_FAILED,
                            title = "签到失败，5 分钟后重试（测试）",
                            stageCode = "submit",
                            detail = "测试：addKqInfo 提交失败，5 分钟后重试",
                            nextStep = "稍后自动重试",
                            retryAfterMinutes = 5,
                        ),
                    )
                    app.notificationPolicy.notifyFailureIfAllowed(
                        NotificationPayload(
                            date = today,
                            category = NotificationCategory.CHECKIN_FAILED,
                            title = "签到失败（测试）",
                            stageCode = "submit",
                            detail = "测试：重试用完，最终失败",
                            nextStep = "请手动签到",
                        ),
                    )
                    Toast.makeText(this@SettingsActivity, "已发送测试通知（成功 + 重试 + 失败）", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@SettingsActivity, "仅调试版可用", Toast.LENGTH_SHORT).show()
                }
                true
            }
        }
        container.addView(headsUpBtn)

        // 申请权限（从首页移入）
        val permBtn = Button(this).apply {
            text = "申请权限 / 检查系统设置"
            setOnClickListener { requestCorePermissions() }
        }
        PressableItem.attach(permBtn, ThemeUtil.isDark(this)) { requestCorePermissions() }
        container.addView(permBtn)
        val permStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(sub)
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
            setOnClickListener { guideBackgroundLocation() }
        }
        PressableItem.attach(permStatus, ThemeUtil.isDark(this)) { guideBackgroundLocation() }
        container.addView(permStatus)
        permissionText = permStatus
        container.addView(TextView(this).apply {
            text = "提示：后台定位用于 21:30 锁屏状态下也能签到。未开启时点上面的权限状态可直接去设置。"
            textSize = 12f
            setTextColor(sub)
            setPadding(0, 0, 0, (12 * dp).toInt())
        })

        // 清除登录状态
        val clearLoginBtn = Button(this).apply {
            text = "清除登录状态"
            setOnClickListener { clearLoginState() }
        }
        PressableItem.attach(clearLoginBtn, ThemeUtil.isDark(this)) { clearLoginState() }
        container.addView(clearLoginBtn)

        container.addView(text("主题", 16f, true))
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modes = listOf(ThemeUtil.DARK to "黑色", ThemeUtil.LIGHT to "白色", ThemeUtil.SYSTEM to "跟随系统")
        val current = ThemeUtil.mode(this)
        for ((value, label) in modes) {
            val rb = RadioButton(this).apply {
                text = label
                isChecked = value == current
                setTextColor(fg)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        ThemeUtil.setMode(this@SettingsActivity, value)
                        recreate()
                    }
                }
            }
            group.addView(rb)
        }
        container.addView(group)

        container.addView(text("提示：切换主题会立即重建当前页面，并同步到首页与运行日志页。", 12f).apply {
            setTextColor(sub)
        })

        ThemeUtil.styleButtons(container, this)
        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(container) })
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionText()
    }

    private fun refreshPermissionText() {
        if (!::permissionText.isInitialized) return
        fun ok(v: Boolean) = if (v) "已开启" else "未开启"
        val fineOk = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val bgLocOk = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true
        val notifOk = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true
        val exactOk = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            (getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).canScheduleExactAlarms()
        } else true
        val batteryOk = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
        permissionText.text = "权限状态：通知 ${ok(notifOk)} | 定位 ${ok(fineOk)} | 后台定位 ${ok(bgLocOk)} | 精确闹钟 ${ok(exactOk)} | 忽略电池优化 ${ok(batteryOk)}"
    }

    private fun guideBackgroundLocation() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val bgOk = androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (bgOk) {
                Toast.makeText(this, "后台定位已开启", Toast.LENGTH_SHORT).show()
                return
            }
        }
        Toast.makeText(this, "请在「权限 → 位置信息」里选择「始终允许」，锁屏时才能签到", Toast.LENGTH_LONG).show()
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:" + packageName)
                },
            )
        }
    }

    private fun requestCorePermissions() {
        val perms = buildList {
            add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        androidx.core.app.ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
        // 前台定位授予后再引导后台定位（Android 10+ 只能跳设置）
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val fineOk = androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.ACCESS_FINE_LOCATION,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val bgOk = androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (fineOk && !bgOk) {
                Toast.makeText(this, "请把位置权限改成「始终允许」，锁屏时才能签到", Toast.LENGTH_LONG).show()
                runCatching {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = android.net.Uri.parse("package:" + packageName)
                        },
                    )
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            if (!am.canScheduleExactAlarms()) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }
            }
        }
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = android.net.Uri.parse("package:" + packageName)
                    },
                )
            }
        }
    }

}
