package com.nightpatrol.app.util

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate

/**
 * 主题：dark / light / system，持久化在 nightpatrol_config 的 theme_mode。
 * 三个界面统一用这里的颜色，保证黑白配色朴素一致。
 */
object ThemeUtil {
    const val PREF = "nightpatrol_config"
    const val KEY = "theme_mode"
    const val DARK = "dark"
    const val LIGHT = "light"
    const val SYSTEM = "system"

    fun mode(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, SYSTEM) ?: SYSTEM

    fun setMode(context: Context, mode: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, mode).apply()
        apply(mode)
    }

    fun apply(mode: String) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
    }

    fun isDark(context: Context): Boolean {
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return night
    }

    fun bg(context: Context): Int = if (isDark(context)) Color.parseColor("#111827") else Color.WHITE
    fun card(context: Context): Int = if (isDark(context)) Color.parseColor("#1F2937") else Color.parseColor("#F3F4F6")
    fun text(context: Context): Int = if (isDark(context)) Color.parseColor("#FFFFFF") else Color.parseColor("#111827")
    fun subText(context: Context): Int = if (isDark(context)) Color.parseColor("#E5E7EB") else Color.parseColor("#374151")

    // 图表（7 天状态）：暗色用低饱和填充 + 浅色文字，亮色保持原样
    fun chartSignedBg(context: Context): Int = if (isDark(context)) Color.parseColor("#064E3B") else Color.parseColor("#D1FAE5")
    fun chartSignedFg(context: Context): Int = if (isDark(context)) Color.parseColor("#6EE7B7") else Color.parseColor("#065F46")
    fun chartFailedBg(context: Context): Int = if (isDark(context)) Color.parseColor("#7F1D1D") else Color.parseColor("#FEE2E2")
    fun chartFailedFg(context: Context): Int = if (isDark(context)) Color.parseColor("#FCA5A5") else Color.parseColor("#991B1B")
    fun chartTodoBg(context: Context): Int = if (isDark(context)) Color.parseColor("#374151") else Color.parseColor("#E5E7EB")
    fun chartTodoFg(context: Context): Int = if (isDark(context)) Color.parseColor("#D1D5DB") else Color.parseColor("#4B5563")

    // 按钮：全站统一（暗色 #1E293B 底 + 浅字；亮色 #F3F4F6 底 + 深字）
    fun buttonBg(context: Context): Int = if (isDark(context)) Color.parseColor("#1E293B") else Color.parseColor("#F3F4F6")
    fun buttonText(context: Context): Int = if (isDark(context)) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
    fun buttonStroke(context: Context): Int = if (isDark(context)) Color.parseColor("#334155") else Color.parseColor("#D1D5DB")

    /** 递归给所有 Button 统一背景/文字/圆角/内边距。返回处理数量。 */
    fun styleButtons(root: android.view.ViewGroup, context: Context): Int {
        var n = 0
        val dp = context.resources.displayMetrics.density
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            when (child) {
                is android.view.ViewGroup -> n += styleButtons(child, context)
                is android.widget.Button -> {
                    val bg = android.graphics.drawable.GradientDrawable()
                    bg.cornerRadius = 10f * dp
                    bg.setColor(buttonBg(context))
                    bg.setStroke((1 * dp).toInt(), buttonStroke(context))
                    child.background = bg
                    child.setTextColor(buttonText(context))
                    child.setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                    n++
                }
            }
        }
        return n
    }
}
