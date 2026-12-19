package com.nightpatrol.app.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.app.util.ThemeUtil

/**
 * 独立「管理账号」页面：列表、设为默认、删除。
 */
class AccountManageActivity : AppCompatActivity() {

    private val app get() = application as NightPatrolApp
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val bg = ThemeUtil.bg(this)
        val fg = ThemeUtil.text(this)
        val sub = ThemeUtil.subText(this)

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val accBack = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(fg)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { finish() }
        }
        headerRow.addView(accBack)
        headerRow.addView(TextView(this).apply {
            text = "管理账号"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        container.addView(headerRow)

        val rememberSwitch = androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "7 天免登录"
            textSize = 15f
            setTextColor(fg)
            isChecked = app.rememberMeEnabled
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            setOnCheckedChangeListener { _, checked -> app.rememberMeEnabled = checked }
        }
        container.addView(rememberSwitch)

        PressableItem.attach(accBack, ThemeUtil.isDark(this)) { finish() }
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); addView(container) }
        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::container.isInitialized) render()
    }

    private fun render() {
        // keep header (index 0), remove the rest
        while (container.childCount > 2) container.removeViewAt(container.childCount - 1)
        val dp = resources.displayMetrics.density
        val fg = ThemeUtil.text(this)
        val sub = ThemeUtil.subText(this)
        val accounts = app.accountRepo.listAccounts()
        if (accounts.isEmpty()) {
            container.addView(TextView(this).apply {
                text = "还没有账号。回到首页点「添加账号」录入。"
                textSize = 14f
                setTextColor(sub)
                setPadding(0, (24 * dp).toInt(), 0, 0)
            })
            return
        }
        for (acc in accounts) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
            }
            row.addView(TextView(this).apply {
                text = buildString {
                    if (acc.isDefault) append("[默认] ")
                    append(acc.studentId)
                    if (acc.label.isNotBlank() && acc.label != acc.studentId) append("（${acc.label}）")
                }
                textSize = 16f
                setTextColor(fg)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })

            val defaultBtn = Button(this).apply {
                text = if (acc.isDefault) "默认 ✓" else "设为默认"
                textSize = 11f
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                minWidth = 0
                minimumWidth = 0
                setOnClickListener {
                    val next = !acc.isDefault
                    app.accountBook.setDefaultAccount(acc.id, next)
                    Toast.makeText(
                        this@AccountManageActivity,
                        (if (next) "已设为默认（参与自动签到）：" else "已取消默认（不自动签到）：") + acc.studentId,
                        Toast.LENGTH_SHORT,
                    ).show()
                    render()
                }
            }
            PressableItem.attach(defaultBtn, ThemeUtil.isDark(this)) {
                val next = !acc.isDefault
                app.accountBook.setDefaultAccount(acc.id, next)
                Toast.makeText(
                    this,
                    (if (next) "已设为默认（参与自动签到）：" else "已取消默认（不自动签到）：") + acc.studentId,
                    Toast.LENGTH_SHORT,
                ).show()
                render()
            }
            row.addView(defaultBtn)

            val labelBtn = Button(this).apply {
                text = "标签"
                textSize = 11f
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                minWidth = 0
                minimumWidth = 0
                setOnClickListener { showEditLabel(acc) }
            }
            PressableItem.attach(labelBtn, ThemeUtil.isDark(this)) {
                showEditLabel(acc)
            }
            row.addView(labelBtn)

            val delBtn = ImageButton(this).apply {
                setImageResource(com.nightpatrol.app.R.drawable.ic_delete)
                setColorFilter(Color.parseColor("#EF4444"))
                contentDescription = "删除账号"
                background = null
                layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
                setOnClickListener { confirmDelete(acc.id, acc.studentId) }
            }
            PressableItem.attach(delBtn, ThemeUtil.isDark(this)) {
                confirmDelete(acc.id, acc.studentId)
            }
            row.addView(delBtn)
            container.addView(row)
        }
        ThemeUtil.styleButtons(container, this)
    }

    private fun showEditLabel(acc: com.nightpatrol.domain.model.Account) {
        val input = EditText(this).apply {
            setText(acc.label)
            hint = "留空则只显示学号"
            setSingleLine(true)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("编辑标签")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                app.accountBook.setLabel(acc.id, input.text.toString())
                Toast.makeText(this, "已保存标签：${acc.studentId}", Toast.LENGTH_SHORT).show()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(id: String, studentId: String) {
        AlertDialog.Builder(this)
            .setTitle("删除账号")
            .setMessage("删除 $studentId 后，该账号的密码也会一并删除，确定吗？")
            .setPositiveButton("删除") { _, _ ->
                app.accountBook.deleteAccount(id)
                Toast.makeText(this, "已删除 $studentId", Toast.LENGTH_SHORT).show()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
