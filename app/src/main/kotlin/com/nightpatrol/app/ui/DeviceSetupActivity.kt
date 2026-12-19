package com.nightpatrol.app.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nightpatrol.app.util.DeviceProfile
import com.nightpatrol.app.util.ThemeUtil
import com.nightpatrol.app.util.VendorHealth

/**
 * First-run "adapt this phone" page: vendor-specific steps plus live health of
 * the three signals that decide whether the 21:xx alarm actually fires.
 */
class DeviceSetupActivity : AppCompatActivity() {

    private lateinit var statusBattery: TextView
    private lateinit var statusBucket: TextView
    private lateinit var statusAlarm: TextView
    private lateinit var statusRestricted: TextView
    private lateinit var statusRunBackground: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val fg = ThemeUtil.text(this)
        val sub = ThemeUtil.subText(this)
        val dark = ThemeUtil.isDark(this)

        val root = ScrollView(this).apply { setBackgroundColor(ThemeUtil.bg(this@DeviceSetupActivity)) }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        root.addView(container)

        // ---- header: back arrow + title
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backArrow = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(fg)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { finish() }
        }
        headerRow.addView(backArrow)
        headerRow.addView(TextView(this).apply {
            text = "本机适配"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        container.addView(headerRow)

        // ---- device line
        container.addView(TextView(this).apply {
            text = "本机：${DeviceProfile.label} ${DeviceProfile.model}".trim()
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        })
        container.addView(TextView(this).apply {
            text = DeviceProfile.hint
            textSize = 13f
            setTextColor(sub)
            setPadding(0, 0, 0, (10 * dp).toInt())
        })

        // ---- numbered steps
        for ((index, step) in DeviceProfile.steps.withIndex()) {
            container.addView(TextView(this).apply {
                text = "${index + 1}. $step"
                textSize = 13f
                setTextColor(fg)
                setPadding(0, (2 * dp).toInt(), 0, (2 * dp).toInt())
            })
        }

        // ---- live status block
        container.addView(TextView(this).apply {
            text = "\n当前状态："
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
        })
        statusBattery = statusLine()
        statusBucket = statusLine()
        statusAlarm = statusLine()
        statusRestricted = statusLine()
        statusRunBackground = statusLine()
        container.addView(statusBattery)
        container.addView(statusBucket)
        container.addView(statusAlarm)
        container.addView(statusRestricted)
        container.addView(statusRunBackground)

        // ---- actions
        val openBtn = Button(this).apply {
            text = "去打开厂商设置"
            setOnClickListener {
                val msg = DeviceProfile.openPowerSettings(this@DeviceSetupActivity)
                Toast.makeText(this@DeviceSetupActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
        val recheckBtn = Button(this).apply {
            text = "重新检测"
            setOnClickListener {
                refreshStatus()
                Toast.makeText(this@DeviceSetupActivity, "已重新检测", Toast.LENGTH_SHORT).show()
            }
        }
        val batteryOptBtn = Button(this).apply {
            text = "申请忽略电池优化"
            setOnClickListener { requestBatteryExemption() }
        }
        val laterBtn = TextView(this).apply {
            text = "稍后再说"
            textSize = 13f
            setTextColor(sub)
            gravity = Gravity.CENTER
            setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { markSeenAndFinish() }
        }
        container.addView(openBtn)
        container.addView(recheckBtn)
        container.addView(batteryOptBtn)
        container.addView(laterBtn)

        ThemeUtil.styleButtons(container, this)
        PressableItem.attach(backArrow, dark) { finish() }
        PressableItem.attach(openBtn, dark) {
            val msg = DeviceProfile.openPowerSettings(this@DeviceSetupActivity)
            Toast.makeText(this@DeviceSetupActivity, msg, Toast.LENGTH_LONG).show()
        }
        PressableItem.attach(recheckBtn, dark) {
            refreshStatus()
            Toast.makeText(this@DeviceSetupActivity, "已重新检测", Toast.LENGTH_SHORT).show()
        }
        PressableItem.attach(batteryOptBtn, dark) { requestBatteryExemption() }
        PressableItem.attach(laterBtn, dark) { markSeenAndFinish() }

        setContentView(root)
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::statusBattery.isInitialized) refreshStatus()
    }

    private fun statusLine(): TextView = TextView(this).apply {
        textSize = 13f
        val pad2 = (2 * resources.displayMetrics.density).toInt()
        setPadding(0, pad2, 0, pad2)
    }

    private fun refreshStatus() {
        val report = VendorHealth.check(this)

        statusBattery.text = (if (report.batteryOk) "✅ " else "❌ ") + "已加入电池优化白名单"
        statusBattery.setTextColor(
            if (report.batteryOk) ThemeUtil.chartSignedFg(this) else ThemeUtil.chartFailedFg(this),
        )

        statusBucket.text = (if (report.bucketOk) "✅ " else "❌ ") + "待机桶：${report.bucketText}"
        statusBucket.setTextColor(
            if (report.bucketOk) ThemeUtil.chartSignedFg(this) else ThemeUtil.chartFailedFg(this),
        )

        statusAlarm.text = (if (report.alarmOk) "✅ " else "❌ ") + "精确闹钟已允许"
        statusAlarm.setTextColor(
            if (report.alarmOk) ThemeUtil.chartSignedFg(this) else ThemeUtil.chartFailedFg(this),
        )

        statusRestricted.text = (if (report.restrictedOk) "✅ " else "❌ ") +
            (if (report.restrictedOk) "未被系统标记为后台受限" else "系统标记为「后台受限」")
        statusRestricted.setTextColor(
            if (report.restrictedOk) ThemeUtil.chartSignedFg(this) else ThemeUtil.chartFailedFg(this),
        )

        statusRunBackground.text = (if (report.runInBackgroundOk) "✅ " else "❌ ") +
            (if (report.runInBackgroundOk) "允许后台运行（run_in_background=允许）"
            else "后台运行被禁止（run_in_background=禁止）")
        statusRunBackground.setTextColor(
            if (report.runInBackgroundOk) ThemeUtil.chartSignedFg(this) else ThemeUtil.chartFailedFg(this),
        )
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = android.net.Uri.parse("package:$packageName")
                    },
                )
                return
            } catch (e: Exception) {
                // fall through
            }
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                return
            } catch (e: Exception) {
                // fall through
            }
        }
        Toast.makeText(this, "无法打开电池优化页面，请手动到 设置 → 电池 里操作", Toast.LENGTH_LONG).show()
    }

    private fun markSeenAndFinish() {
        getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
            .edit()
            .putBoolean("vendor_setup_done", true)
            .putInt("onboarding_version", 2)
            .apply()
        finish()
    }
}
