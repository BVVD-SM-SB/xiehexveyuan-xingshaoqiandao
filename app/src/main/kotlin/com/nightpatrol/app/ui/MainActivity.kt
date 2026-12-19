package com.nightpatrol.app.ui

import android.Manifest
import android.app.AlarmManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import androidx.appcompat.widget.SwitchCompat
import android.widget.CheckBox
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.result.contract.ActivityResultContracts
import com.nightpatrol.app.NightPatrolApp
import com.nightpatrol.app.util.ThemeUtil
import com.nightpatrol.app.notify.AndroidNotificationPort
import com.nightpatrol.app.storage.AccountSessionStatus
import com.nightpatrol.domain.engine.EnsureSessionOutcome
import com.nightpatrol.domain.model.Account
import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.model.SessionState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val app get() = application as NightPatrolApp
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private lateinit var statusText: TextView
    private lateinit var accountSummaryText: TextView
    private lateinit var accountListContainer: LinearLayout
    private lateinit var weeklyChartRow: LinearLayout
    private lateinit var autoCheckinLabel: TextView
    private lateinit var autoCheckinAction: TextView
    private lateinit var vendorBanner: LinearLayout
    private lateinit var vendorBannerText: TextView
    private lateinit var vendorBannerAction: TextView
    private var bannerActionIsCheckin = false
    private var onboardingActive = false
    private var onboardingStep = 0

    private val vendorSetupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        onboardingStep++
        continueOnboarding()
    }

    private val onboardingPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val denied = result.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            Toast.makeText(
                this,
                "已跳过：可在系统设置里补开（${denied.joinToString { it.substringAfterLast('.') }}）",
                Toast.LENGTH_LONG,
            ).show()
        }
        onboardingStep++
        continueOnboarding()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val bg = ThemeUtil.bg(this)
        val fg = ThemeUtil.text(this)
        val sub = ThemeUtil.subText(this)
        val root = ScrollView(this).apply {
            setBackgroundColor(bg)
        }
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

        val titleText = TextView(this).apply {
            text = "星哨 · 自动查寝签到"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, 0, 0, (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val moreBtn = TextView(this).apply {
            text = "⋮"
            textSize = 20f
            gravity = android.view.Gravity.CENTER
            setTextColor(fg)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(ThemeUtil.buttonBg(this@MainActivity))
                setStroke((1 * dp).toInt(), ThemeUtil.buttonStroke(this@MainActivity))
            }
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt())
            setOnClickListener { showMoreMenu(it) }
        }
        titleText.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        val versionText = TextView(this).apply {
            text = "v" + runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrDefault("?")
            textSize = 11f
            setTextColor(sub)
            alpha = 0.75f
            setPadding((5 * dp).toInt(), 0, 0, (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(titleText)
            addView(versionText)
            addView(moreBtn)
        }
        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(sub)
            setPadding(0, 0, 0, (12 * dp).toInt())
            text = "状态：未验证（点「登录并启动自动签到」先验证）"
        }
        accountSummaryText = TextView(this).apply {
            textSize = 13f
            setTextColor(sub)
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
        }
        accountListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (12 * dp).toInt())
        }

        val addAccountBtn = Button(this).apply {
            text = "添加账号"
            setOnClickListener { showAccountDialog() }
        }
        val manageAccountBtn = Button(this).apply {
            text = "管理账号"
            setOnClickListener { startActivity(Intent(this@MainActivity, AccountManageActivity::class.java)) }
        }
        val autoLoginBtn = Button(this).apply {
            text = "登录并启动自动签到"
            setOnClickListener { triggerAutoLogin() }
        }
        val refreshStatusBtn = Button(this).apply {
            text = "刷新登录状态"
            setOnClickListener { refreshDefaultSessionStatus(manual = true) }
        }
        val testCheckInBtn = Button(this).apply {
            text = "立即签到一次"
            setOnClickListener { triggerImmediateCheckIn() }
        }

        autoCheckinLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(sub)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        autoCheckinAction = TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), 0, (4 * dp).toInt())
            setOnClickListener { toggleAutoCheckin() }
        }
        val autoCheckinRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10 * dp).toInt())
            addView(autoCheckinLabel)
            addView(autoCheckinAction)
        }

        val chartTitle = TextView(this).apply {
            text = "\n最近 7 天签到："
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
        }
        weeklyChartRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (10 * dp).toInt())
        }

        vendorBannerText = TextView(this).apply {
            textSize = 13f
            setTextColor(ThemeUtil.chartFailedFg(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        vendorBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            addView(vendorBannerText)
            vendorBannerAction = TextView(this@MainActivity).apply {
                text = "去处理 ›"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ThemeUtil.buttonText(this@MainActivity))
                setPadding((10 * dp).toInt(), 0, 0, 0)
            }
            addView(vendorBannerAction)
            visibility = android.view.View.GONE
            setOnClickListener { onVendorBannerTap() }
        }
        PressableItem.attach(vendorBanner, ThemeUtil.isDark(this@MainActivity)) { onVendorBannerTap() }

        container.addView(titleRow)
        container.addView(vendorBanner)
        container.addView(statusText)
        container.addView(autoCheckinRow)
        container.addView(chartTitle)
        container.addView(weeklyChartRow)
        container.addView(addAccountBtn)
        container.addView(manageAccountBtn)
        container.addView(autoLoginBtn)
        container.addView(refreshStatusBtn)
        container.addView(testCheckInBtn)
        container.addView(accountSummaryText)
        container.addView(accountListContainer)

        ThemeUtil.styleButtons(container, this)

        // HarmonyOS-style press feedback for every tappable element
        val pressDark = ThemeUtil.isDark(this)
        PressableItem.attach(moreBtn, pressDark) { showMoreMenu(moreBtn) }
        PressableItem.attach(addAccountBtn, pressDark) { showAccountDialog() }
        PressableItem.attach(manageAccountBtn, pressDark) {
            startActivity(Intent(this@MainActivity, AccountManageActivity::class.java))
        }
        PressableItem.attach(autoLoginBtn, pressDark) { triggerAutoLogin() }
        PressableItem.attach(refreshStatusBtn, pressDark) { refreshDefaultSessionStatus(manual = true) }
        PressableItem.attach(testCheckInBtn, pressDark) { triggerImmediateCheckIn() }
        PressableItem.attach(autoCheckinAction, pressDark) { toggleAutoCheckin() }
        setContentView(root)
        maybeShowMultiAccountNotice()
        handleAlertIntent(intent)
        refreshUi()
        val bootPrefs = getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
        if (!bootPrefs.getBoolean("onboarding_done", false) ||
            bootPrefs.getInt("onboarding_version", 1) < 2
        ) {
            root.post { startOnboarding() }
        }
    }

    private fun maybeShowMultiAccountNotice() {
        val prefs = getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
        if (prefs.getBoolean("multi_account_notice_v114", false)) return
        val eligible = app.accountRepo.listAccounts()
            .count { it.status == com.nightpatrol.domain.model.AccountStatus.ACTIVE && it.isDefault }
        prefs.edit().putBoolean("multi_account_notice_v114", true).apply()
        if (eligible <= 1) return
        AlertDialog.Builder(this)
            .setTitle("现在会对多个账号自动签到")
            .setMessage("检测到 ${eligible} 个账号参与自动签到。\n如果不想让某个账号自动签到，可以在「管理账号」里把它的开关关掉。")
            .setPositiveButton("知道了", null)
            .setNeutralButton("去管理账号") { _, _ ->
                startActivity(Intent(this, AccountManageActivity::class.java))
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        refreshVendorBanner()
        refreshDefaultSessionStatus(manual = false)
    }

    private fun onVendorBannerTap() {
        if (bannerActionIsCheckin) {
            triggerImmediateCheckIn()
        } else {
            startActivity(Intent(this@MainActivity, DeviceSetupActivity::class.java))
        }
    }

    /**
     * Shows the warning strip while either the phone restricts background work or a
     * slot that should already have run today has no record at all.
     */
    private fun refreshVendorBanner() {
        if (!::vendorBanner.isInitialized) return
        val healthText = com.nightpatrol.app.util.VendorHealth.bannerText(
            com.nightpatrol.app.util.VendorHealth.check(this@MainActivity),
        )
        val missedText = missedSlotHint()
        val text = listOfNotNull(healthText, missedText).joinToString("；")
        if (text.isEmpty()) {
            vendorBanner.visibility = android.view.View.GONE
            return
        }
        vendorBannerText.text = text
        bannerActionIsCheckin = missedText != null
        vendorBannerAction.text = if (bannerActionIsCheckin) "立即签到" else "去处理 ›"
        vendorBanner.visibility = android.view.View.VISIBLE
    }

    /** Returns a warning when a slot whose time already passed has no run record today. */
    private fun missedSlotHint(): String? {
        if (!app.autoCheckinEnabled) return null
        val today = app.clock.today()
        val records = runCatching { app.logAndQueue.findForDate(today) }.getOrNull() ?: return null
        val ran = records.map { it.slot }.toSet()
        val nowTime = java.time.LocalTime.now()
        val due = com.nightpatrol.domain.model.ScheduleSlot.values()
            .filter { it.triggerTime.isBefore(nowTime) }
            .sortedBy { it.triggerTime }
        if (due.isEmpty()) return null
        val missed = due.filter { it !in ran }
        if (missed.isEmpty()) return null
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val names = missed.joinToString("、") { it.triggerTime.format(fmt) }
        return "今天 $names 的自动签到没有执行记录（可能被系统拦住）"
    }

    override fun onDestroy() {
        bgExecutor.shutdown()
        super.onDestroy()
    }

    private fun handleAlertIntent(intent: Intent?) {
        val stage = intent?.getStringExtra(AndroidNotificationPort.EXTRA_FAILURE_STAGE) ?: return
        val detail = intent.getStringExtra(AndroidNotificationPort.EXTRA_FAILURE_DETAIL).orEmpty()
        val nextStep = intent.getStringExtra(AndroidNotificationPort.EXTRA_FAILURE_NEXT_STEP).orEmpty()
        AlertDialog.Builder(this)
            .setTitle("签到失败（$stage）")
            .setMessage("$detail\n\n下一步建议:\n$nextStep")
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun showAccountDialog(
        onDone: (() -> Unit)? = null,
        prefillStudentId: String = "",
        prefillLabel: String = "",
        prefillPassword: String = "",
        prefillDefault: Boolean? = null,
    ) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val studentIdInput = EditText(this).apply {
            hint = "学号（完整显示）"
            setText(prefillStudentId)
        }
        val labelInput = EditText(this).apply {
            hint = "标签（可选，如 主号）"
            setText(prefillLabel)
        }
        val passwordInput = EditText(this).apply {
            hint = "密码（Keystore 加密保存，不回显）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefillPassword)
        }
        val isFirstAccount = app.accountRepo.listAccounts().isEmpty()
        val defaultCheck = CheckBox(this).apply {
            text = "设为默认账号"
            isChecked = prefillDefault ?: isFirstAccount
            isEnabled = !isFirstAccount
        }
        layout.addView(studentIdInput)
        layout.addView(labelInput)
        layout.addView(passwordInput)
        layout.addView(defaultCheck)

        // 输入学号后：若命中已有账号，勾选初值 = 该账号是否默认
        studentIdInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isFirstAccount) return
                val sid = s?.toString()?.trim().orEmpty()
                if (sid.isEmpty()) return
                val match = app.accountRepo.listAccounts().firstOrNull { it.studentId == sid }
                if (match != null) {
                    defaultCheck.isChecked = match.isDefault
                }
            }
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("保存账号（上限 50）")
            .setView(layout)
            .setPositiveButton("保存并设为默认", null)
            .setNegativeButton("取消", null)
            .setOnDismissListener {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                onDone?.invoke()
            }
            .create()
        dialog.setOnShowListener {
            val saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun refreshLabel() {
                saveBtn.text = if (defaultCheck.isChecked) "保存并设为默认" else "保存为备用账号"
            }
            refreshLabel()
            defaultCheck.setOnCheckedChangeListener { _, _ -> refreshLabel() }
            saveBtn.setOnClickListener {
                val sid = studentIdInput.text.toString().trim()
                val pw = passwordInput.text.toString()
                val label = labelInput.text.toString().trim()
                if (sid.isEmpty()) {
                    Toast.makeText(this, "请填写学号", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val accounts = app.accountRepo.listAccounts()
                val existing = accounts.firstOrNull { it.studentId == sid }
                var finalDefault = defaultCheck.isChecked
                if (existing != null && existing.isDefault && !finalDefault) {
                    val others = accounts.filter { it.id != existing.id }
                    if (others.isEmpty()) {
                        finalDefault = true
                        Toast.makeText(this, "至少需要保留一个默认账号，已保持为默认", Toast.LENGTH_LONG).show()
                    } else {
                        app.accountBook.setDefaultAccount(others.first().id)
                    }
                }
                val saved = runCatching {
                    app.accountBook.addOrUpdateAccount(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        studentId = sid,
                        label = label,
                        plaintextPassword = pw,
                        setAsDefault = finalDefault || isFirstAccount,
                    )
                }.getOrElse { e ->
                    Toast.makeText(this, e.message ?: "保存失败", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val isDefaultAccount = finalDefault || isFirstAccount
                saveBtn.isEnabled = false
                saveBtn.text = "正在登录…"
                bgExecutor.execute {
                    val outcome = app.autoLoginUseCase.ensureValidSession(saved, bypassDailyCap = true)
                    runOnUiThread {
                        when (outcome) {
                            is EnsureSessionOutcome.Ready -> {
                                if (isDefaultAccount) {
                                    app.enableAutoCheckin(true)
                                    Toast.makeText(
                                        this,
                                        "已保存为默认账号，登录成功，自动签到已开启",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        this,
                                        "已保存为备用账号，登录验证通过",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                                dialog.dismiss()
                                refreshUi()
                            }
                            is EnsureSessionOutcome.AuthFailed -> {
                                saveBtn.isEnabled = true
                                saveBtn.text = if (defaultCheck.isChecked) "保存并设为默认" else "保存为备用账号"
                                AlertDialog.Builder(this)
                                    .setTitle("账号或密码错误，是否继续添加？")
                                    .setPositiveButton("继续添加") { _, _ ->
                                        Toast.makeText(
                                            this,
                                            "已保存为${if (isDefaultAccount) "默认" else "备用"}账号，登录失败",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                        dialog.dismiss()
                                        refreshUi()
                                    }
                                    .setNegativeButton("返回修改") { _, _ ->
                                        dialog.dismiss()
                                        showAccountDialog(
                                            onDone = onDone,
                                            prefillStudentId = sid,
                                            prefillLabel = label,
                                            prefillPassword = pw,
                                            prefillDefault = defaultCheck.isChecked,
                                        )
                                    }
                                    .show()
                            }
                            is EnsureSessionOutcome.UnknownState -> {
                                val stageCode = outcome.reason.substringBefore(' ')
                                Toast.makeText(
                                    this,
                                    "登录验证失败：网络或服务异常（$stageCode），账号已保存",
                                    Toast.LENGTH_LONG,
                                ).show()
                                dialog.dismiss()
                                refreshUi()
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showManageAccountsDialog() {
        val accounts = app.accountRepo.listAccounts()
        if (accounts.isEmpty()) {
            Toast.makeText(this, "暂无已保存账号", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = accounts.map { a ->
            val tag = if (a.isDefault) "[默认] " else ""
            "$tag${a.studentId} (${a.label})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("选择账号（点击设为默认，长按或点删除）")
            .setItems(labels) { _, idx ->
                val chosen = accounts[idx]
                AlertDialog.Builder(this)
                    .setTitle("${chosen.studentId} (${chosen.label})")
                    .setPositiveButton("设为默认") { _, _ ->
                        app.accountBook.setDefaultAccount(chosen.id)
                        refreshUi()
                    }
                    .setNegativeButton("删除账号") { _, _ ->
                        app.accountBook.deleteAccount(chosen.id)
                        refreshUi()
                    }
                    .setNeutralButton("取消", null)
                    .show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun triggerAutoLogin() {
        val accounts = app.accountRepo.listAccounts()
        if (accounts.isEmpty()) {
            Toast.makeText(this, "请先录入并保存账号", Toast.LENGTH_SHORT).show()
            return
        }
        // 点了「登录并启动自动签到」= 先开启总开关并排好闹钟，再逐个账号做 HTTP 登录
        app.enableAutoCheckin(true)
        refreshUi()
        statusText.text = "正在纯 HTTP 自动登录 ${accounts.size} 个账号并回读 getKqInfo..."
        bgExecutor.execute {
            var okCount = 0
            var failCount = 0
            var unknownCount = 0
            for ((index, acc) in accounts.withIndex()) {
                if (index > 0) {
                    try {
                        Thread.sleep(350L)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
                val outcome = runCatching {
                    app.autoLoginUseCase.ensureValidSession(acc, bypassDailyCap = true)
                }.getOrNull()
                when (outcome) {
                    is EnsureSessionOutcome.Ready -> {
                        okCount++
                        app.sessionStatusStore.save(
                            AccountSessionStatus(
                                accountId = acc.id,
                                state = SessionState.VALID,
                                hasQd = outcome.evaluation.snapshot?.hasQd == true,
                                detail = outcome.evaluation.reason,
                                checkedAtEpochMs = app.clock.nowEpochMs(),
                            ),
                        )
                    }
                    is EnsureSessionOutcome.AuthFailed -> {
                        failCount++
                        app.sessionStatusStore.save(
                            AccountSessionStatus(
                                accountId = acc.id,
                                state = SessionState.EXPIRED,
                                hasQd = false,
                                detail = "[卡点:${outcome.stage.code}] ${outcome.reason}",
                                checkedAtEpochMs = app.clock.nowEpochMs(),
                            ),
                        )
                    }
                    is EnsureSessionOutcome.UnknownState -> {
                        unknownCount++
                        app.sessionStatusStore.save(
                            AccountSessionStatus(
                                accountId = acc.id,
                                state = SessionState.UNKNOWN,
                                hasQd = false,
                                detail = outcome.reason,
                                checkedAtEpochMs = app.clock.nowEpochMs(),
                            ),
                        )
                    }
                    null -> {
                        unknownCount++
                        runCatching {
                            app.sessionStatusStore.save(
                                AccountSessionStatus(
                                    accountId = acc.id,
                                    state = SessionState.UNKNOWN,
                                    hasQd = false,
                                    detail = "登录流程异常",
                                    checkedAtEpochMs = app.clock.nowEpochMs(),
                                ),
                            )
                        }
                    }
                }
            }
            runOnUiThread {
                app.reconcileTodaySchedule()
                val msg = buildString {
                    append("登录完成：${accounts.size} 个账号")
                    append("，成功 $okCount")
                    if (failCount > 0) append("，失败 $failCount")
                    if (unknownCount > 0) append("，未知 $unknownCount")
                    append("；自动签到已开启")
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshUi()
            }
        }
    }

    private fun triggerImmediateCheckIn() {
        val defaultAccount = app.accountRepo.getDefaultAccount()
        if (defaultAccount == null) {
            Toast.makeText(this, "请先录入并保存默认账号", Toast.LENGTH_SHORT).show()
            return
        }
        val displayAccount = selectedAccount(app.accountRepo.listAccounts()) ?: defaultAccount
        statusText.text = "当前登录账号：${displayAccount.studentId}\n正在前台执行真实定位与签到提交，请稍候..."
        bgExecutor.execute {
            val records = app.orchestrator.runImmediateForAllAccounts()
        val record = records.firstOrNull() ?: com.nightpatrol.domain.model.DailyRunRecord(
            date = app.clock.today(),
            slot = com.nightpatrol.domain.model.ScheduleSlot.CHECKIN_2150,
            accountId = "",
            studentId = "",
            outcome = com.nightpatrol.domain.model.DailyRunOutcome.FAILED,
            message = "没有参与自动签到的账号",
            recordedAtEpochMs = app.clock.nowEpochMs(),
        )
        val totalAccounts = records.size
            runCatching { app.probeAllAccounts() }
            runOnUiThread {
                val stage = record.failureStage?.let { " [卡点:${it.code}]" } ?: ""
                Toast.makeText(this, "${record.outcome.name}$stage: ${record.message}", Toast.LENGTH_LONG).show()
                refreshUi()
            }
        }
    }

    private fun clearSessionCookiesForTest() {
        val defaultAccount = app.accountRepo.getDefaultAccount() ?: return
        app.cookieStore.clear(defaultAccount.id)
        refreshDefaultSessionStatus(manual = true)
    }

    private fun refreshDefaultSessionStatus(manual: Boolean) {
        val accounts = app.accountRepo.listAccounts()
        val selected = selectedAccount(accounts)
        if (manual) {
            statusText.text = if (selected == null) {
                "当前账号：暂无账号"
            } else {
                "当前账号：${selected.studentId} | 正在向服务端 getKqInfo 核验全部账号在线状态..."
            }
        }
        if (accounts.isEmpty()) return
        bgExecutor.execute {
            val statuses = app.probeAllAccounts()
            runOnUiThread {
                refreshUi()
                if (manual) {
                    val online = statuses.count { it.state == SessionState.VALID }
                    Toast.makeText(
                        this,
                        "核验完成：${statuses.size} 个账号，${online} 个在线",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun requestCorePermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)

        val fineOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (fineOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bgOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!bgOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        },
                    )
                    Toast.makeText(this, "请在权限-位置中设为「始终允许」，并在省电策略中设为「无限制」", Toast.LENGTH_LONG).show()
                } else {
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 1002)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (!am.canScheduleExactAlarms()) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
            }
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                },
            )
        }
    }

    private fun startOnboarding() {
        if (onboardingActive) return
        onboardingActive = true
        onboardingStep = 0
        continueOnboarding()
    }

    private fun continueOnboarding() {
        if (!onboardingActive) return
        when (onboardingStep) {
            0 -> {
                val perms = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                onboardingStep++
                if (perms.isEmpty()) continueOnboarding()
                else onboardingPermLauncher.launch(perms.toTypedArray())
            }
            1 -> {
                onboardingStep++
                onboardingPermLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            }
            2 -> {
                onboardingStep++
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val bgOk = ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!bgOk) {
                        Toast.makeText(this, "后台定位用于 21:30 锁屏时也能签到，请在设置里改成「始终允许」", Toast.LENGTH_LONG).show()
                        runCatching {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:$packageName")
                                },
                            )
                        }
                    }
                }
                continueOnboarding()
            }
            3 -> {
                onboardingStep++
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                    Toast.makeText(this, "请允许「忽略电池优化」，否则闹钟可能被系统延迟", Toast.LENGTH_LONG).show()
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            },
                        )
                    }
                }
                continueOnboarding()
            }
            4 -> {
                onboardingStep++
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                    if (!am.canScheduleExactAlarms()) {
                        Toast.makeText(this, "请允许「闹钟和提醒」，保证准点签到", Toast.LENGTH_LONG).show()
                        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }
                    }
                }
                continueOnboarding()
            }
            5 -> {
                onboardingStep++
                val health = com.nightpatrol.app.util.VendorHealth.check(this)
                if (!health.allOk) {
                    Toast.makeText(this, "先按机型把后台保活设置一次，避免漏签", Toast.LENGTH_LONG).show()
                }
                runCatching {
                    vendorSetupLauncher.launch(
                        Intent(this, DeviceSetupActivity::class.java),
                    )
                }.onFailure {
                    continueOnboarding()
                }
            }
            else -> finishOnboarding()
        }
    }

    private fun finishOnboarding() {
        if (!onboardingActive) return
        onboardingActive = false
        getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_done", true)
            .putInt("onboarding_version", 2)
            .apply()
        showAccountDialog(onDone = {
            refreshUi()
            Toast.makeText(this, "引导完成，可在「⋮ → 设置」调整权限与主题", Toast.LENGTH_LONG).show()
        })
    }

    private fun showMoreMenu(anchor: android.view.View) {
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "运行日志")
        popup.menu.add(0, 2, 1, "设置")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> startActivity(Intent(this, RunLogActivity::class.java))
                2 -> startActivity(Intent(this, SettingsActivity::class.java))
            }
            true
        }
        popup.show()
    }

    private fun refreshUi() {
        val accounts = app.accountRepo.listAccounts()
        val selectedAcc = selectedAccount(accounts)
        val timeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
        if (selectedAcc == null) {
            statusText.text = "当前登录账号：暂无账号（请先录入账号）\n今日签到状态：未签到"
        } else {
            val st = app.sessionStatusStore.get(selectedAcc.id)
            val todaySuccess = app.logAndQueue.findForDate(app.clock.today())
                .lastOrNull { it.accountId == selectedAcc.id && it.checkedInAtEpochMs != null }
            val signedIn = (st?.state == SessionState.VALID && st.hasQd) || (todaySuccess != null)
            val qdLine = when {
                st?.state == SessionState.VALID && st.hasQd -> "已签到（服务端 getKqInfo 确认）"
                todaySuccess != null -> "已签到（记录于 ${timeFmt.format(Instant.ofEpochMilli(todaySuccess.checkedInAtEpochMs!!))}）"
                st?.state == SessionState.VALID && !st.hasQd -> "未签到（服务端 getKqInfo 确认）"
                else -> "未确认（需在线后核验）"
            }

            if (st == null) {
                statusText.text = "当前登录账号：${selectedAcc.studentId} (${selectedAcc.label})\n在线状态：未检测（点击下方「刷新当前登录状态」）\n是否已签到：$qdLine"
            } else {
                val onlineStr = when (st.state) {
                    SessionState.VALID -> "在线（服务端会话有效）"
                    SessionState.EXPIRED -> "不在线（会话已失效，需自动或手动重登）"
                    SessionState.UNKNOWN -> "状态未知（网络或服务端异常）"
                }
                val checkedTime = timeFmt.format(Instant.ofEpochMilli(st.checkedAtEpochMs))
                statusText.text = "当前登录账号：${selectedAcc.studentId} (${selectedAcc.label})\n在线状态：$onlineStr\n是否已签到：$qdLine\n最近核验：$checkedTime"
            }
        }

        if (accounts.isEmpty()) {
            accountSummaryText.text = "\n账号列表（0/50）：暂无账号"
        } else {
            accountSummaryText.text = "\n账号列表（${accounts.size}/50，不显示密码，点击账号切换上方状态）："
        }
        renderAccountList(accounts, selectedAcc)


        val autoOn = app.autoCheckinEnabled
        autoCheckinLabel.text = "自动签到：" + (if (autoOn) "已开启（每日 21:00-21:50 自动执行）" else "未开启")
        autoCheckinAction.text = if (autoOn) "点击关闭" else "点击开启"
        autoCheckinAction.setTextColor(
            if (autoOn) ThemeUtil.chartFailedFg(this) else ThemeUtil.buttonText(this)
        )

        refreshVendorBanner()
        renderWeeklyChart()
    }

    /** Persisted home-page selection; falls back to the first account if deleted/invalid. */
    private fun selectedAccount(accounts: List<Account>): Account? {
        if (accounts.isEmpty()) return null
        val prefs = getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
        val savedId = prefs.getString(KEY_SELECTED_ACCOUNT_ID, null)
        val chosen = accounts.firstOrNull {
            it.id == savedId && it.status == com.nightpatrol.domain.model.AccountStatus.ACTIVE
        } ?: accounts.first()
        if (savedId != chosen.id) {
            prefs.edit().putString(KEY_SELECTED_ACCOUNT_ID, chosen.id).apply()
        }
        return chosen
    }

    private fun renderAccountList(accounts: List<Account>, selected: Account?) {
        accountListContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        val dark = ThemeUtil.isDark(this)
        for (a in accounts) {
            val st = app.sessionStatusStore.get(a.id)
            val onlineTag = when (st?.state) {
                SessionState.VALID -> "在线"
                SessionState.EXPIRED -> "不在线"
                SessionState.UNKNOWN -> "未知"
                null -> "未检测"
            }
            val qdTag = when {
                st?.state == SessionState.VALID && st.hasQd -> "已签到"
                st?.state == SessionState.VALID && !st.hasQd -> "未签到"
                else -> "未核验"
            }
            val isSelected = a.id == selected?.id
            val defTag = if (a.isDefault) "[默认] " else ""
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, 0, (6 * dp).toInt()) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 8f * dp
                    setColor(
                        if (isSelected) ThemeUtil.buttonBg(this@MainActivity)
                        else ThemeUtil.bg(this@MainActivity),
                    )
                    setStroke(
                        (1 * dp).toInt(),
                        if (isSelected) ThemeUtil.chartSignedFg(this@MainActivity)
                        else ThemeUtil.buttonStroke(this@MainActivity),
                    )
                }
            }
            row.addView(TextView(this).apply {
                text = if (isSelected) "✓" else "○"
                textSize = 16f
                setTextColor(
                    if (isSelected) ThemeUtil.chartSignedFg(this@MainActivity)
                    else ThemeUtil.subText(this@MainActivity),
                )
                setPadding(0, 0, (8 * dp).toInt(), 0)
            })
            row.addView(TextView(this).apply {
                text = buildString {
                    append(defTag)
                    append(a.studentId)
                    if (a.label.isNotBlank() && a.label != a.studentId) append("（${a.label}）")
                    append(" | $onlineTag | $qdTag | ${a.status.name}")
                }
                textSize = 13f
                setTextColor(ThemeUtil.text(this@MainActivity))
                if (isSelected) setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            PressableItem.attach(row, dark) {
                getSharedPreferences("nightpatrol_config", MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SELECTED_ACCOUNT_ID, a.id)
                    .apply()
                refreshUi()
            }
            accountListContainer.addView(row)
        }
    }

    /** Toggles the master switch, re-aligning today's alarms accordingly. */
    private fun toggleAutoCheckin() {
        val enabled = !app.autoCheckinEnabled
        if (enabled) {
            app.enableAutoCheckin(true)
        } else {
            app.autoCheckinEnabled = false
            com.nightpatrol.app.schedule.AndroidAlarmScheduler(this).cancelToday(app.clock.today())
        }
        refreshUi()
        Toast.makeText(
            this,
            if (enabled) "已开启自动签到" else "已关闭自动签到（今日不再自动执行）",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun renderWeeklyChart() {
        weeklyChartRow.removeAllViews()
        val dp = resources.displayMetrics.density
        val today = app.clock.today()
        val fmt = DateTimeFormatter.ofPattern("MM/dd")
        for (offset in 6 downTo 0) {
            val day = today.minusDays(offset.toLong())
            val records = app.logAndQueue.findForDate(day)
            val signed = records.any { it.outcome == com.nightpatrol.domain.model.DailyRunOutcome.SUCCESS_SILENT }
            val failed = !signed && records.any { it.outcome == com.nightpatrol.domain.model.DailyRunOutcome.FAILED }
            val (bgColor, fgColor, icon) = when {
                signed -> Triple(ThemeUtil.chartSignedBg(this), ThemeUtil.chartSignedFg(this), "已签")
                failed -> Triple(ThemeUtil.chartFailedBg(this), ThemeUtil.chartFailedFg(this), "失败")
                else -> Triple(ThemeUtil.chartTodoBg(this), ThemeUtil.chartTodoFg(this), "待办")
            }
            val cell = TextView(this).apply {
                text = "${day.format(fmt)}\n$icon"
                textSize = 11f
                gravity = android.view.Gravity.CENTER
                setTextColor(fgColor)
                setBackgroundColor(bgColor)
                val padV = (8 * dp).toInt()
                setPadding(2, padV, 2, padV)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                }
            }
            weeklyChartRow.addView(cell)
        }
    }

    private fun ok(v: Boolean): String = if (v) "已授权" else "未授权"

    companion object {
        private const val KEY_SELECTED_ACCOUNT_ID = "home_selected_account_id"
    }
}
