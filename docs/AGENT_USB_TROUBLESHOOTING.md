# 星哨签到（`com.xingshao.checkin`）软件说明与 AI Agent USB 排障指南

本文档面向通过 **USB（ADB）** 协助排查本应用在**鸿蒙（HarmonyOS）及其他定制安卓设备上自动签到失败原因**的 AI Agent 与开发者。文档包含软件架构、运行状态机、代码文件索引、ADB 现场取证 SOP，以及鸿蒙常见卡点对照表。

> [!CAUTION]
> **隐私与安全红线**
> - 排查过程中**禁止读取、导出或打印** `nightpatrol_vault` 中的密码密文或用户明文密码，也不要在外部日志或回复中完整泄露 Cookie 值（如 `CASTGC`、`GS_SESSIONID`）。
> - 学校服务端 `addKqInfo` 接口**未在服务端校验地理围栏**（已知服务端缺陷）。严禁为绕过问题而硬编码坐标、伪造定位或跳过 `LocationValidator` 围栏校验；如定位服务确有系统兼容缺陷，只能从合法真实定位通道（如设备定位权限、定位 Provider 兼容）修复。

---

## 1. 软件基本信息与运行机制

### 1.1 应用标识
- **应用名称**：星哨签到
- **Android 包名（`applicationId`）**：`com.xingshao.checkin`
  - 注意：Kotlin 代码命名空间是 `com.nightpatrol.*`，但安装到手机上的应用 ID、ADB 调试包名与进程名均为 **`com.xingshao.checkin`**。
- **签名类型**：项目内置自定义签名（`app/xingshao.keystore`，`debug` 与 `release` 均使用同一证书，可通过 `run-as com.xingshao.checkin` 读取调试期私有文件）。
- **SDK 范围**：`minSdk = 26`（Android 8.0），`targetSdk = 36`（Android 16）。

### 1.2 核心运行流程（纯 HTTP + 本地系统定位，无 WebView）
App 不使用 WebView，全部登录、会话探测、签到提交均通过纯 HTTP（`OkHttp` / `HttpURLConnection`）完成，每日按以下 5 个 `AlarmManager` 精确闹钟槽位自动调度，同时配合 `WorkManager` 每 15 分钟自愈补排缺失闹钟：

| 槽位 ID (`ScheduleSlot`) | 触发时间 | 核心行为 | 失败是否发通知 |
| --- | --- | --- | --- |
| `slot_2100` (`PRECHECK_2100`) | `21:00:00` | 调用 `getKqInfo` 检查会话；仅在 `EXPIRED` 时执行 CAS + 滑块自动登录 | 是（仅 `AUTH_FAILED`，同日最多 1 条） |
| `slot_2120` (`RETRY_2120`) | `21:20:00` | 二次巡检会话，若掉线则自动补登 | **否**（记录日志，留给主窗口处理） |
| `slot_212950` (`MAIN_212950`) | `21:29:50` | 拉起位置前台服务；若早于 `21:30:00` 先等待至 `21:30:00`；确保会话有效；若服务端未签到且窗口未关闭，在 `21:30:00 ~ 21:35:00` 循环：`获取真实定位 -> 校验围栏 -> 等 2s -> 提交 addKqInfo -> 回读 getKqInfo.QD_INFO.hasQd`（退避间隔 3s, 4s, 5s...） | 是（仅当当日尚未签到成功时发送） |
| `slot_2135` (`VERIFY_2135`) | `21:35:00` | 只读查询 `getKqInfo` 确认 `hasQd == true`；成功静默，未签到且当天未告警过则补充通知 | 是（去重兜底） |
| `slot_2150` (`CHECKIN_2150`) | `21:50:00` | 兜底补签（截止 `21:52:00`）；若本地已记录今日签到成功或服务端返回 `hasQd=true`，静默完成且不拉起定位前台服务 | 是（仅当当日仍未签到时发送） |

> [!NOTE]
> - 15 分钟自愈任务（`SelfHealWorker`）仅补排当天仍未到时间的缺失槽位，并在 `21:25:00 ~ 21:35:00` 保护窗内严禁取消/重置已有闹钟。
> - 日志、事件队列、Cookie（按保存时间）、通知去重键均保留最近 **10 天** 并自动清理。

---

## 2. 源码与文件索引（供 Agent 快速定位）

### 2.1 三模块架构
- **`core-domain/`**：纯 Kotlin/JVM 业务与状态机（无 Android 依赖）
- **`core-protocol/`**：纯 Kotlin/JVM HTTP 协议与坐标换算
- **`app/`**：Android 系统接入层（闹钟、前台服务、原生定位、存储、UI）

### 2.2 关键文件索引表

| 模块 | 文件路径 | 职责与排查关注点 |
| --- | --- | --- |
| `:app` | `app/src/main/AndroidManifest.xml` | 声明的权限（`SCHEDULE_EXACT_ALARM`、`USE_EXACT_ALARM`、`FOREGROUND_SERVICE_LOCATION`、`ACCESS_BACKGROUND_LOCATION`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`RECEIVE_BOOT_COMPLETED` 等） |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/NightPatrolApp.kt` | 全局装配：`AndroidLocationProvider`、`Wgs84ToBd09Converter`、`defaultGeofence`（半径 500m、时效 180s、精度 <= 200m）、`NightPatrolHttp` 日志标签 |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/schedule/AndroidScheduling.kt` | `AndroidAlarmScheduler`（`setExactAndAllowWhileIdle` / 无权限时降级 `setAndAllowWhileIdle`）、`AlarmReceiver`、`BootAndTimeReceiver`、`SelfHealWorker` |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/service/PatrolForegroundService.kt` | 前台服务门控：决定 `SHORT_SERVICE` vs `FOREGROUND_SERVICE_TYPE_LOCATION`，捕获 `SecurityException` 上报 `FGS_DENIED` |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/location/AndroidLocationProvider.kt` | **定位核心**：仅使用 Android 原生 `LocationManager.GPS_PROVIDER` 与 `NETWORK_PROVIDER`，主动等待 8~10s（精度 `<=60m` 提前结束），超时回退 `getLastKnownLocation`（标记 `LOCATION_FALLBACK`） |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/storage/PatrolStorage.kt` | 运行历史 `run_history.jsonl`、事件队列 `event_queue.jsonl`、账号、会话状态、Cookie 持久化（10 天清理） |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/notify/AndroidNotificationPort.kt` | 系统告警通知发送与同日去重 |
| `:app` | `app/src/main/kotlin/com/nightpatrol/app/ui/MainActivity.kt` | 首页状态展示、权限自检（通知 / 精确定位 / 始终定位 / 精确闹钟 / 忽略电池优化）、手动测试按钮与日志复制 |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/engine/DailyOrchestrator.kt` | 5 个槽位完整状态机：`run2100Precheck` / `run2120ConditionalRetry` / `run212950Main`（截止 `21:35:00`） / `run2135ReadOnlyVerify` / `run2150CheckIn` |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/engine/AutoLoginUseCase.kt` | 会话校验、每日自动登录次数上限（默认 5 次）、`NEEDS_REENTRY` 熔断 |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/engine/SessionEvaluator.kt` | 仅认 `getKqInfo` 结果判定 `VALID` / `EXPIRED` / `UNKNOWN` |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/engine/LocationValidator.kt` | 校验定位年龄（`<=180s`）、精度（`0 < acc <= 200m`）、动态围栏 `DD_LIST` / 兜底围栏距离 |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/engine/SchedulePlanner.kt` | 缺失槽位补排、保护窗（`21:25–21:35`）逻辑 |
| `:core-domain` | `core-domain/src/main/kotlin/com/nightpatrol/domain/model/ScheduleAndNotificationModels.kt` | `ScheduleSlot` 与 `CheckInFailureStage` 卡点枚举定义 |
| `:core-protocol` | `core-protocol/src/main/kotlin/com/nightpatrol/protocol/config/ProtocolEndpoints.kt` | CAS（`ids.sdxiehe.edu.cn`）与学工查寝（`xg.sdxiehe.edu.cn`）接口地址 |
| `:core-protocol` | `core-protocol/src/main/kotlin/com/nightpatrol/protocol/HttpProtocolClient.kt` | 纯 HTTP 登录、滑块交互、`getKqInfo`、`addKqInfo` 提交 |
| `:core-protocol` | `core-protocol/src/main/kotlin/com/nightpatrol/protocol/geo/Wgs84ToBd09Converter.kt` | 设备 GPS（WGS-84）转百度坐标（BD-09） |

---

## 3. 失败卡点速查表（`CheckInFailureStage`）

在 App 首页日志或 `run_history.jsonl` 中，失败记录会带 `[卡点:<code>]`，含义如下：

| `stage.code` | 含义 | 常见原因 |
| --- | --- | --- |
| `page` | 拉取 CAS 登录页失败 | 网络不通、DNS 异常、学校登录页改版 |
| `slider` | 滑块验证码未通过 | 滑块图像识别或校验重试耗尽 |
| `login` | 学号或密码被拒绝 | 密码错误（会标记账号为 `NEEDS_REENTRY`，需重录） |
| `ticket` | CAS ticket 换取或跳转失败 | 校园网/学校认证服务超时或跳转链异常 |
| `session` | 登录后 `getKqInfo` 仍判失效或未知 | 会话 Cookie 未生效、`setAppRole` 异常、服务端 `5xx` |
| `fgs_denied` | 后台启动定位前台服务被系统拒绝 | 缺少「始终允许」定位（`ACCESS_BACKGROUND_LOCATION`）、系统限制后台启动前台服务 |
| `location` | 获取或校验定位失败 | 定位开关关闭、缺少权限、室内 GPS 超时且 `NETWORK_PROVIDER` 不可用、缓存位置超 180s 或精度 `> 200m` |
| `geofence` | 不在查寝地理围栏内 | 真实定位偏差或确实不在学校允许半径内 |
| `submit` | `addKqInfo` 提交失败 | 接口超时或返回非 `0` 错误码 |
| `readback` | `addKqInfo` 返回 `0` 但 `getKqInfo` 未确认已签 | 提交未真正落库，或 `21:35` 只读复核时仍为 `hasQd=false` |
| `window_closed` | 服务端返回不在签到时间窗内 | 非 `21:30–22:30` 测试，或学校临时关闭窗口 |
| `unknown` | 未分类异常 | 例如超出截止时间仍未进入提交循环 |

---

## 4. Agent USB 调试排查 SOP（按顺序执行）

> [!TIP]
> 以下所有命令在**电脑连接手机 USB 并开启「开发者选项 -> USB 调试」**后执行。部分鸿蒙机型还需打开「仅充电模式下允许 ADB 调试」。

### 第 1 步：确认设备环境与安装状态
```powershell
# 1. 确认设备连接
adb devices -l

# 2. 查看系统版本、ROM 属性、设备当前时间（核对是否为鸿蒙及系统底层 Android API 级别）
adb shell getprop ro.product.brand
adb shell getprop ro.product.model
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell getprop hw_sc.build.platform.version
adb shell getprop ro.build.version.emui
adb shell date

# 3. 确认应用已安装及包信息
adb shell pm path com.xingshao.checkin
adb shell "dumpsys package com.xingshao.checkin | grep -E 'versionCode|versionName|targetSdk|firstInstallTime|lastUpdateTime'"
```
**重点判断**：如果 `brand` 为 `HUAWEI` 且设备是 **HarmonyOS NEXT（5.0+ 纯血鸿蒙）** 运行在安卓兼容容器（如卓易通）内，请优先看第 5.5 节。

---

### 第 2 步：导出 App 内部运行日志与状态（最直接证据）
本包为 debuggable 构建（可通过 `run-as com.xingshao.checkin` 直接读取沙盒文件）：

```powershell
# 1. 列出沙盒内日志文件
adb shell "run-as com.xingshao.checkin ls -la files/nightpatrol_logs shared_prefs"

# 2. 查看最近运行记录（JSON Lines，包含日期、槽位、outcome、failureStage、message、精确时间戳）
adb shell "run-as com.xingshao.checkin cat files/nightpatrol_logs/run_history.jsonl"

# 3. 查看待上报结构化事件队列
adb shell "run-as com.xingshao.checkin cat files/nightpatrol_logs/event_queue.jsonl"

# 4. 查看最近会话探测结果与配置（注意：不要读取 nightpatrol_vault.xml）
adb shell "run-as com.xingshao.checkin cat shared_prefs/nightpatrol_session_status.xml"
adb shell "run-as com.xingshao.checkin cat shared_prefs/nightpatrol_config.xml"
adb shell "run-as com.xingshao.checkin cat shared_prefs/nightpatrol_notify_dedupe.xml"
```

**Agent 诊断分支**：
- **若 `21:00 ~ 21:50` 当晚没有任何一条记录**：说明闹钟/进程压根没被系统唤醒，重点查 **第 3 步（闹钟与鸿蒙启动管理/后台限制）**。
- **若记录时间比预设时间晚很多**（如 `21:29:50` 变成 `21:36+` 才触发）：说明 **Doze / 省电冻结 / 无精确闹钟权限** 导致系统延迟唤醒。
- **若有明确 `failureStage`**：结合第 3 节卡点表和第 4 步定向深挖。

---

### 第 3 步：检查系统权限、后台策略、闹钟队列与进程存活

```powershell
# 1. 检查运行时权限授权情况（重点看 FINE_LOCATION / COARSE_LOCATION / ACCESS_BACKGROUND_LOCATION / POST_NOTIFICATIONS）
adb shell "dumpsys package com.xingshao.checkin | grep -E 'permission\.(ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|ACCESS_BACKGROUND_LOCATION|POST_NOTIFICATIONS|SCHEDULE_EXACT_ALARM|USE_EXACT_ALARM)'"

# 2. 检查 AppOps 细粒度状态（鸿蒙常在 AppOps 层把权限限制为 foreground / ignore）
adb shell cmd appops get com.xingshao.checkin

# 3. 检查是否在系统电池优化白名单（Doze）
adb shell "dumpsys deviceidle whitelist | grep com.xingshao.checkin"

# 4. 检查 AlarmManager 中是否还有待触发的定时槽位
adb shell "dumpsys alarm | grep -B 2 -A 4 'com.xingshao.checkin'"

# 5. 检查 WorkManager 15 分钟自愈任务与当前服务状态
adb shell "dumpsys jobscheduler | grep -A 8 'com.xingshao.checkin'"
adb shell dumpsys activity services com.xingshao.checkin
```

**常见异常判据**：
- `ACCESS_BACKGROUND_LOCATION: granted=false` 或 `appops` 中 `FINE_LOCATION` 显示 `foreground`：后台无法合法开启定位 / `location` 前台服务。
- `SCHEDULE_EXACT_ALARM` 为 `deny`/`errored`：精确闹钟被系统降级为不精确闹钟，唤醒会延迟数分钟甚至十余分钟。
- `dumpsys alarm` 里完全找不到 `com.xingshao.checkin.ACTION_SLOT_*`：应用被系统强停（Force Stop）或启动管理清理了。

---

### 第 4 步：定位能力与实时日志诊断（针对 `卡点:location` / `geofence` / 协议错误）

```powershell
# 1. 检查系统定位开关、当前可用 Provider（极重要！看有没有 network 和 gps）及最近缓存位置
adb shell settings get secure location_mode
adb shell "dumpsys location | grep -E -A 6 'gps provider|network provider|Last Known Locations'"

# 2. 清理并开始实时抓取 App HTTP 与系统关键日志（在设备端执行 grep，兼容 Windows/macOS）
adb logcat -c
adb shell "logcat -v time | grep -E 'NightPatrolHttp|PatrolForeground|AndroidLocation|com.xingshao.checkin|AlarmManager|LocationManagerService|PowerGenie|HwAlarmManager'"
```

在抓 `logcat` 的同时，可以在手机上打开「星哨签到」点击：
1. **「刷新当前登录状态 (getKqInfo)」**：验证网络、Cookie 与服务端当前窗口/签到状态（只读安全操作）。
2. **仅在排查认证问题时**点击「自动登录并布防」，观察 `NightPatrolHttp` 日志中的 CAS 页面、滑块、ticket 与 `getKqInfo` 回读全过程。
3. **非 `21:30–22:30` 窗口期不要误判**：窗口外手动点「立即执行一次真实签到」会正常返回 `WINDOW_CLOSED`。

> [!TIP]
> 如果需要测试定时槽位触发本身（**注意这会真实执行对应槽位逻辑，不要在未确认账号状态时随意触发签到大窗口**）：
> 可以先在 App 内查看首页权限自检行，或用 `adb logcat` 观察锁屏后 `AlarmManager` 能否准时拉起 `slot_2100` / `slot_2120` 广播（Action 形如 `com.xingshao.checkin.ACTION_SLOT_slot_2100`）。

---

## 5. 鸿蒙（HarmonyOS）高频失败根因与对应排查重点

针对朋友的鸿蒙手机，请 Agent 优先按以下 5 项顺序核对：

### 5.1 鸿蒙「应用启动管理」未改手动（最高频，导致定时完全不触发或整晚无日志）
- **机制差异**：鸿蒙系统的 **PowerGenie / iAware** 后台管控独立于原生 Android `Doze` 白名单。即使 App 内显示「忽略电池优化=已授权」，只要系统「应用启动管理」保持默认的**自动管理**，锁屏几分钟后仍会被冻结甚至强杀，同时清空 `AlarmManager` 闹钟。
- **表现**：`run_history.jsonl` 在对应日期毫无记录，或 `dumpsys alarm` 看不到 `com.xingshao.checkin`。
- **排查与处理**：
  - 打开系统 **设置 -> 应用和服务 -> 应用启动管理 -> 星哨签到**：关闭「自动管理」，改为**手动管理**，同时开启 **允许自启动、允许关联启动、允许后台活动**。
  - 若最近任务列表支持锁定卡片，顺手下拉加锁；「电池 -> 更多电池设置」中确认开启「休眠时始终保持网络连接」。

### 5.2 室内 `NETWORK_PROVIDER` 缺失或超时（高频导致 `卡点:location`）
- **代码事实**：查看 `app/src/main/kotlin/com/nightpatrol/app/location/AndroidLocationProvider.kt`（L39-L85），当前定位实现**仅依赖原生 Android `LocationManager.GPS_PROVIDER` 与 `NETWORK_PROVIDER`**，未接入 HMS Core 定位（Location Kit）或高德/百度 SDK。
- **鸿蒙隐患**：
  1. 在宿舍室内，`GPS_PROVIDER` 往往无法完成冷启动搜星（8~10 秒内无回传）。
  2. 部分鸿蒙设备精简或限制了原生 `LocationManager.NETWORK_PROVIDER`（或要求系统打开「WLAN 扫描」/「高精度定位」），导致 `NETWORK_PROVIDER` 不存在、返回 `null` 或 `lastKnownLocation` 超过 180 秒（`TOO_OLD`）/ 精度大于 200 米（`LOW_ACCURACY`）。
- **Agent 验证方法**：运行 `adb shell dumpsys location`，查看 `network provider` 是否处于 `enabled=true` 且能产生近期坐标。如果 `network` 始终无坐标、室内 `gps` 又搜不到星，这就是**鸿蒙硬件/系统定位通道与当前 `LocationManager` 实现不匹配**，后续需要考虑在代码层接入系统/第三方网络定位兜底或放宽/适配定位策略。

### 5.3 鸿蒙后台定位权限 / `FGS_DENIED`
- **现象**：日志出现 `卡点:fgs_denied`（`SecurityException: Starting FGS with type location ...`）。
- **原因**：在较高 Android 底层版本（或兼容层）上，如果权限停留在「仅使用期间允许」而非「始终允许」，后台拉起 `FOREGROUND_SERVICE_TYPE_LOCATION` 会被直接拦截；部分国产 ROM 在锁屏后台对「始终允许」的判定也比原生更严格。
- **排查**：用第 3 步的 `dumpsys package` 和 `cmd appops get com.xingshao.checkin` 核实 `ACCESS_BACKGROUND_LOCATION` 与 `FINE_LOCATION` 状态。

### 5.4 纯血鸿蒙 HarmonyOS NEXT（5.0+）安卓容器限制
- **说明**：如果朋友使用的是 **HarmonyOS NEXT（鸿蒙 5.0+）**，Android APK 无法原生安装，只能运行在「卓易通」等兼容容器中。
- **限制**：外层宿主系统休眠后，容器内的 `AlarmManager` 闹钟与后台定位服务普遍会被统一挂起，极易出现 `21:29:50` 根本不唤醒、或唤醒后定位全超时的情况。Agent 应在第一步通过设备系统属性确认是否为容器环境；若是纯血鸿蒙容器，需向用户明确系统层限制，避免在业务代码上无效打转。

### 5.5 夜间锁屏断网 / 校园网休眠（导致 `卡点:page` / `ticket` / `session`）
- **现象**：白天手动点没问题，晚上 `21:00` / `21:30` 报网络超时或登录失败。
- **排查**：检查鸿蒙「休眠时始终保持网络连接」是否开启，以及学校宿舍 Wi-Fi 夜间是否需要重新认证或有空闲断开策略。

---

## 6. Agent 输出排查结论的标准格式建议

请接手排查的 AI Agent 在执行完上述 USB 检查后，按以下结构向用户汇总结论，避免只给猜测：

1. **设备与环境事实**：机型、系统版本（是否 HarmonyOS 2/3/4 还是 NEXT 容器）、`com.xingshao.checkin` 版本、系统时间是否准确。
2. **日志实证**：贴出 `run_history.jsonl` 中最近异常记录的精确时间、`slot`、`failureStage` 与 `message`（脱敏敏感凭据）。
3. **权限与后台实证**：`ACCESS_BACKGROUND_LOCATION`、`SCHEDULE_EXACT_ALARM`、电池优化白名单、`dumpsys alarm` 是否存在待触发闹钟、`dumpsys location` 中 `gps`/`network` Provider 是否可用。
4. **明确归因分类**：归入「① 鸿蒙权限/启动管理设置问题」「② 系统环境不支持（如容器休眠 / 原生 `NETWORK_PROVIDER` 缺失）」「③ 业务代码需针对性修复（指明具体文件与行号）」。
