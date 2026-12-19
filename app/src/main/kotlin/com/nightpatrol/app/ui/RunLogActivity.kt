package com.nightpatrol.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.app.util.ThemeUtil

/**
 * 独立的「运行日志」界面：日志内容、复制、清理。
 */
class RunLogActivity : AppCompatActivity() {

    private val app get() = application as NightPatrolApp
    private lateinit var logText: TextView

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

        logText = TextView(this).apply {
            textSize = 12f
            setTextColor(sub)
            setPadding(0, (8 * dp).toInt(), 0, (16 * dp).toInt())
        }
        val copyBtn = Button(this).apply {
            text = "复制最近日志"
            setOnClickListener { copyLogs() }
        }
        val clearBtn = Button(this).apply {
            text = "清理日志"
            setOnClickListener { clearLogs() }
        }
        val refreshBtn = Button(this).apply {
            text = "刷新"
            setOnClickListener { refresh() }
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
            text = "运行日志"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(fg)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        container.addView(headerRow)
        container.addView(copyBtn)
        container.addView(clearBtn)
        container.addView(refreshBtn)
        container.addView(logText)

        ThemeUtil.styleButtons(container, this)
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); addView(container) }
        val pressDark = ThemeUtil.isDark(this)
        PressableItem.attach(copyBtn, pressDark) { copyLogs() }
        PressableItem.attach(clearBtn, pressDark) { clearLogs() }
        PressableItem.attach(refreshBtn, pressDark) { refresh() }
        PressableItem.attach(backArrow, pressDark) { finish() }
        setContentView(scroll)
        refresh()
    }

    private fun refresh() {
        val bytes = app.logAndQueue.totalStorageBytes()
        val pending = app.logAndQueue.listPending().size
        logText.text = "\n存储占用：${bytes} B | 待上报事件队列：$pending 条\n\n最近运行记录：\n${app.logAndQueue.formatHumanReadableLogs(7)}"
    }

    private fun copyLogs() {
        val text = app.logAndQueue.formatHumanReadableLogs(7)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nightpatrol_logs", text))
        Toast.makeText(this, "已复制最近 7 天日志", Toast.LENGTH_SHORT).show()
    }

    private fun clearLogs() {
        app.logAndQueue.clearLogsAndQueue()
        refresh()
        Toast.makeText(this, "已清理", Toast.LENGTH_SHORT).show()
    }

}
