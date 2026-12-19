# 夜巡（Night Patrol）架构决策与交付文档

## 1. 分层与模块划分

- **`:core-domain`**（纯 Kotlin/JVM，零 Android/网络依赖）
  - 账号风控与管理：`AccountBookService`（上限 50 账号、单默认账号、每日自动登录次数上限、`NEEDS_REENTRY` 账密拒登标记，界面模型不持有明文密码）。
  - 会话判定：`SessionEvaluator`（仅认 `getKqInfo` 响应；`302` 回登录页或 `401` 无 `Location` 判 `EXPIRED`；`401` 带 `Location`、`5xx`、网络异常判 `UNKNOWN`；绝不把本地 Cookie 或登录 `3xx` 当成有效会话）。
  - 自动登录用例：`AutoLoginUseCase`（仅在 `EXPIRED` 时触发 CAS 登录，记录卡点阶段 `page` / `slider` / `login` / `ticket` / `session`，登录后强制回读 `getKqInfo`）。
  - 位置门控：`LocationValidator`（真实定位坐标换算、围栏距离校验、`LOCATION_FALLBACK` 降级仍受 `age` 与 `accuracy` 门限约束）。
  - 调度与状态机：`SchedulePlanner` & `DailyOrchestrator`（`21:00` 检查、`21:20` 条件重试、`21:29:50` 必须等到 `21:30:00` 再取窗口事实与提交、`21:30–21:32` 退避与硬截止、`21:35` 只读去重兜底、15 分钟自愈仅补缺失槽位且严禁在 `21:25–21:35` 执行 `cancelAll`）。
  - 通知与结构化事件：`NotificationPolicy`（成功静默，失败同日同类最多一条）、`RunEvent` 本地队列。

- **`:core-protocol`**（纯 Kotlin/JVM HTTP 协议层，后续接入）
  - 纯 HTTP CAS 登录流程（动态提取 `service` 参数、滑块换题有界重试、ticket 跟踪、`getKqInfo` 回读）。
  - `addKqInfo` 提交（严格 3 字段 `data={"KQWZXX":"...","JDZB":<数字>,"WDZB":<数字>}`，不含 `SOURCE`；`code:0` 后强制回读 `QD_INFO.hasQd`）。

- **`:app`**（Android 壳层与系统能力，后续接入）
  - Android Keystore 加密凭证库、`AlarmManager` 精确闹钟 + `BOOT_COMPLETED` / 改时 / 升级重排 + 15 分钟自愈、Android 16 无 WebView 最小前台门（捕获 `FGS_DENIED`）、真实定位服务、失败详情与日志轮转 UI。

## 2. 权限清单与失败表现

| 权限 / 系统设置 | 何时需要 | 未授权 / 失败表现 |
| --- | --- | --- |
| 通知权限 (`POST_NOTIFICATIONS`) | 首次配置 | 失败通知发不出，App 内显式提示开启 |
| 精确闹钟 (`SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM`) | 首次配置 | 闹钟不准或不触发，引导跳转系统设置开启 |
| 前台服务 + 前台服务定位 | `21:29:50` 运行时 | `startForeground` 被拒 → 记录 `FGS_DENIED` 并发送失败通知 |
| 精确定位 `FINE` / 粗略定位 `COARSE` | 首次配置 | 无法定位或围栏校验失败，发出签到失败通知 |
| 始终允许定位 (`ACCESS_BACKGROUND_LOCATION`) | 首次进设置 | 后台定位受限由 `21:29:50` 前台门兜底；仍失败则记录并通知 |
| 忽略电池优化 / 允许后台运行 | 首次配置 | Doze 延迟或任务不跑，引导用户允许 |
| 开机自启 (`RECEIVE_BOOT_COMPLETED`) | 安装后 | 重启后闹钟丢失，依赖 15 分钟自愈或用户重开补回 |

## 3. 已知服务端安全缺陷声明

> [!WARNING]
> 学校服务端 `addKqInfo` 接口仅信任客户端上报的 `KQWZXX`、`JDZB`、`WDZB`，**未在服务端复核地理围栏**。这属于**服务端已知安全缺陷**，不得作为本产品的能力利用。正式应用必须使用设备真实定位，经本地坐标系换算与 `LocationValidator` 围栏校验后才允许提交，严禁写死或伪造坐标。
