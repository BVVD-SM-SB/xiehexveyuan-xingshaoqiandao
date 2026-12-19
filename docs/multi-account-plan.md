# 多账号自动签到 — 勘察与方案

> 勘察日期 2026-12-14，源码 `<repo-root>`
> **本文件仅为方案，未改任何代码。**

## 0. 版本核对

| 项 | 值 |
|---|---|
| 目录 | `<repo-root>` ✅ |
| applicationId | `com.xingshao.checkin` |
| versionCode | **13** |
| versionName | **1.1.3**（不是 1.0.8 / 9）|
| 模块 | `app` / `core-domain` / `core-protocol` / `docs` |
| kt 文件 | 713 |

## 1. 账号存储现状（已支持多账号）

```kotlin
// core-domain/.../model/AccountModels.kt
data class Account(
    val id: String,
    val studentId: String,
    val label: String,
    val isDefault: Boolean,          // 仅"默认"标记，不是唯一约束
    val status: AccountStatus,       // ACTIVE / NEEDS_REENTRY
    val dailyAutoLoginAttempts: Int = 0,
    val lastLoginAttemptDate: LocalDate? = null,
)
```

| 组件 | 位置 | 说明 |
|---|---|---|
| `SharedPrefsAccountRepository` | `app/.../storage/PatrolStorage.kt:25` | SharedPreferences `nightpatrol_accounts`，`KEY_ACCOUNTS` = JSON 数组 |
| `KeystoreCredentialVault` | `app/.../storage/KeystoreCredentialVault.kt:31` | 密码按 **accountId** 存 Android Keystore |
| `AccountBookService` | `AccountModels.kt:78` | 50 账号上限、单默认账号不变式、`NEEDS_REENTRY` |
| **`PerAccountCookieStore`** | `core-protocol/.../session/AccountCookieJar.kt:17` | **已按 accountId 隔离 cookie jar**：`jarFor(accountId)`；`CookiePersistencePort` 可持久化 |

**存储层 / 密码层 / cookie 层都已按账号隔离。多账号不需要动 schema。**

`AccountCookieJar.kt:15` 注释：

> Pure HTTP path: never reads or writes Android WebView CookieManager.

## 2. "只用默认账号"的全部位置

| 文件 | 行 | 上下文 |
|---|---|---|
| `core-domain/.../engine/DailyOrchestrator.kt` | 55 | `run2100Precheck()` |
| 同上 | 121 | `run2120ConditionalRetry()` |
| 同上 | 217 | `executeCheckInWindow()`（21:29:50 主签到 & 21:50 兜底共用）|
| 同上 | 435 | `run2135ReadOnlyVerify()` |
| 同上 | 524 | `requireDefaultAccount() = accountRepository.getDefaultAccount()` |
| `app/.../service/PatrolForegroundService.kt` | 56 | 执行完 slot 后 `probeAndSaveSessionStatus(defAcc.id)` |
| 同上 | 140 | FGS 拉起失败时记录 `accountId`（用默认账号）|
| `app/.../ui/MainActivity.kt` | 548, 626, 644, 650, 834 | UI 层"立即签到/状态显示" |
| `app/.../ui/SettingsActivity.kt` | 30 | 设置页读默认账号 |

签到链路核心是 `DailyOrchestrator` 的 5 处；其余是 UI/FGS 侧。

## 3. CAS 静默重登 —— 结论：**可以，不需要 WebView 滑块**

### 依据

```kotlin
// core-domain/.../engine/AutoLoginUseCase.kt:92
fun ensureValidSession(account: Account, bypassDailyCap: Boolean = false): EnsureSessionOutcome {
    val initialProbe = protocolClient.probeKqInfo(account.id)          // ① 先探会话
    val initialEval = sessionEvaluator.evaluate(initialProbe)
    when (initialEval.state) {
        SessionState.VALID   -> return Ready(initialEval, loggedInNow = false)
        SessionState.UNKNOWN -> return UnknownState(...)
        SessionState.EXPIRED -> Unit                                    // ② 过期才登录
    }
    ...
    val password = credentialVault.loadPassword(account.id)             // ③ Keystore 取密码（:58）
    return when (protocolClient.loginWithCas(account.id, account.studentId, password)) {  // ④ 纯 HTTP CAS（:131）
        is AuthResult.Success -> {
            val verifyProbe = protocolClient.probeKqInfo(account.id)    // ⑤ 回读验证（:134）
            if (verifyEval.state == SessionState.VALID) Ready(...) else AuthFailed(...)
        }
        is AuthResult.Failure -> { ... }
    }
}
```

**链路：`probeKqInfo` → 若 EXPIRED → `loadPassword(accountId)` → `loginWithCas` → `probeKqInfo` 回读。**

- **没有 WebView、没有滑块、没有人工介入。**
- `AccountCookieJar.kt:15` 明确写"纯 HTTP 路径，永不读写 WebView CookieManager"。
- 每个账号独立 cookie jar（`jarFor(accountId)`）+ 独立密码（`loadPassword(accountId)`）+ 独立失败计数（`dailyAutoLoginAttempts` / `NEEDS_REENTRY`）。

**结论：多账号自动签到技术上可行。**

## 4. 顺序 / 间隔 / 重试 / 记录

### 建议流程

```
21:00:00  PRECHECK_2100
    for each account（isDefault 优先，其余按创建顺序）:
        ensureValidSession(account)
        sleep 8~12s（随机抖动）

21:29:50  MAIN_212950  ← 签到窗口开始
    for each account:
        ensureValidSession(account)
        提交签到（沿用现有 backoff）
        sleep 8~12s

21:35     VERIFY_2135（只读核验）
    for each account: probeKqInfo → 记录

21:50     CHECKIN_2150（兜底）
    for each account where !hasSucceededToday(today, accountId):
        再试一次
```

- **间隔 8~12 秒**（随机），50 个账号最多约 10 分钟，仍在窗口内。
- **失败重试按账号独立**：现在 `lastStage/lastMessage/usedFallback` 是全局变量（`executeCheckInWindow` 内），要改成 per-account 状态。

### `run_history` 已含账号维度

```kotlin
data class DailyRunRecord(
    val date: LocalDate,
    val slot: ScheduleSlot,
    val accountId: String,        // ← 已有
    val studentId: String,        // ← 已有
    val outcome: DailyRunOutcome,
    val failureStage: CheckInFailureStage? = null,
    val message: String,
    val checkedInAtEpochMs: Long? = null,
    val locationFallback: Boolean = false,
    val recordedAtEpochMs: Long,
)
```

**只需把 `hasSucceededToday(today)` 加 `accountId` 重载。**

## 5. 改动清单 + 预估 + 迁移

| 文件 | 改动 | 预估 |
|---|---|---|
| `DailyOrchestrator.kt` | 5 个 slot 方法改成遍历账号；`executeCheckInWindow` 加 `account` 参数；per-account 重试状态；新增 `runAllAccounts(slot)` 编排 + 抖动间隔 | +180 ~ 250 行 |
| `DailyRunLog` / `run_history` | `hasSucceededToday(today, accountId)` 重载 | +30 行 |
| `PatrolForegroundService.kt` | 56/140 行改用本次实际处理的账号 | +20 行 |
| `MainActivity.kt` | 548/626/644/650/834 的"立即签到"改为对全部账号（或选账号） | +60 行 |
| `SettingsActivity.kt` | 30 行同上 | +10 行 |
| `NightPatrolApp.kt` | 无需改（依赖注入已齐） | 0 |
| 测试 | 多账号用例 | +80 行 |
| **合计** | | **约 380 ~ 450 行** |

### 数据迁移：**不需要动 schema**

- `accounts_json` 已经是数组，天然支持多个 Account。
- 老版本单账号数据里只有一条 `isDefault = true` 的记录。

**"老数据怎么变成全部参与"**：语义改动，不改数据。

- 现在：`isDefault` 决定"谁能被签到"。
- 改后：**`isDefault` 只用于 UI 排序/默认选中**（列表里先显示），**签到遍历全部 `status == ACTIVE` 的账号**。
- 所以老用户升级后，原来那个默认账号**自动参与**（它本来就在列表里），只是今后新增的账号也会参与。
- **无需迁移脚本，无需升级 `accounts_json` 版本号。**

### 建议同时处理

`NEEDS_REENTRY` 的账号跳过签到并在结果里标明"需重填密码"（现有行为，保持）。

## 6. 待确认的 4 个点

1. **所有 `ACTIVE` 账号都签到，还是只签 `isDefault` 那个？**（建议：全部 ACTIVE）
2. **间隔 8~12 秒可以吗？**（50 账号约 8 分钟）
3. **某账号失败，其它账号继续？**（建议：独立，互不影响）
4. **"立即签到"按钮**：对全部账号执行还是弹选择框？（建议：全部 + 进度提示）
