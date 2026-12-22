# 自启动、已有工作保护与唤醒锁适配接口

[完整接入合同](<README.md>) · [自启动行为](<../system-policy-boundary.md#自启动管理>) · [LOS24 原生入口](<../lineageos-24.0.md#启动和后台限制入口>)

从 `system_server` 的 [BackgroundHost.install](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundHost.java>) 装配，适配器不得从 ROM 默认后台开关反推用户在模块中保存的设置。准入、明确停止、划卡、进程／资源保护和唤醒锁分别接入。有权限实际启动或执行工作的主体仍是 Android。所有自启动路径使用[实际目标用户](<../architecture.md#自启动的用户归属>)，UID 与用户、应用安装身份核实一致后才接管。

现有停止、最近任务和多组调度／保护目标在 `BackgroundHost.install` 的 API 37 条件内登记。移植到其他 API 需对各组核真实成员和原生失败时序，再接该版本；底层安装门必须与实际接线匹配。

## 共用事件与执行接口

| 链路 | EVL：必须交给 [StartupControl](<../../../background-runtime/src/main/java/dev/local/sunwindowdemo/features/background/StartupControl.java>) 的值 | EXL：接入点和确认 |
|---|---|---|
| 宿主、安装与配置 | `configure(users, identities, knownInventories)`；[StartupUserAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupUserAccess.java>) 核真实用户 ID／序列号、系统确认的资料关系、运行状态、每用户安装清单。`Identity(pkg, uid, installed, user)` 的安装代次来自本用户 `firstInstallTime`。过滤系统／更新系统、持久、共享 UID 及模块自身。 | [BackgroundStartup](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundStartup.java>)、`BackgroundHost.installPath`、[BackgroundProvider](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundProvider.java>) 发布按用户隔离的实时快照。原生增删、启停、解锁、包变更及 Provider 更新触发刷新。`capability(Path, Capability)` 分路径发布；`READY` 仍需目标用户实时配置和有效仲裁。无轮询、无退后台延时杀。 |
| 当前输入法 | [StartupInputMethod](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupInputMethod.java>) 观察实时选择、服务权限和匹配装机身份；`selectInputMethod(User, Identity)`，取消时传 `null`。 | 按实际服务用户动态开启资格；分身不能因继承父用户的设置字符串得到豁免。改变后重算对应用户，配置原值不变；明确停止及 Thanox 优先。 |
| Thanox | [ThanoxAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/ThanoxAccess.java>) 核真实安装与设备级已发布活 Binder；`thanoxEvidence(installed, liveBinder, confirmedExit)`、`serviceRegistryChanged(possibleActivation)`、`arbitration(...)`。订阅服务发布、包变更、Binder 死亡。 | `arbitrationReport(owner)` → 各自 Provider 持久化 → `arbitrationSaved(report)` → 必要时 `configurationLoaded(owner, live)`。确认激活才清除已开项，证据未知时保持原生；每个配置所有者分别核清理及读回，旧保存回执无效。 |
| 启动或唤醒准入 | `launch(Path, Identity, String component, String process, Origin) → Mode`。目标为原生解析后的组件／进程；未知字段按入口留空。独立的 `SELF_START`、`ASSOCIATED_WAKE`、`ACTIVE_SESSION`、`INTERACTION`、`EXISTING_CONNECTION`、`HCE_UNRESOLVED` 与 `UNKNOWN` 按当次真实来源归类。 | [StartupExecution.launch(decision, proceed, refused)](<../../../background-runtime/src/main/java/dev/local/sunwindowdemo/features/background/StartupExecution.java>) 用本入口原生拒绝值；`NATIVE` 原样放行，`ALLOW` 仅允许相应后台限制投影。已有 PID、原生转发、角色和绑定 flags 均不足以判是用户交互。没有已核实停止基线时不授予额外保护。 |
| 明确停止和重开 `STOP_OBSERVATION` | [StartupStopAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupStopAccess.java>) 捕获真实包／应用／组件／进程停止，`restoreStops(saved, observingStops)`、`recordStop(Stop)`；`Stop` 按 `Kind` 和当前 `Identity` 绑定。确认准确重开才 `resume(Stop)`，用当前有效令牌。 | 保存／恢复已确认停止；不让旧命令解除后一次停止或影响新安装。停止优先于背景许可和进程保活；原生系统自己的停止与权限检查仍执行。 |
| 最近任务 `RECENTS`、`RECENTS_SERVICES` | [StartupLifecycleAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupLifecycleAccess.java>) 关联实际 HOME／原生最近任务调用与确切 Task 的真实移除。`removal(target, userRemoved)`、`cardDismissed(Identity)`、`visible(Identity)`、`recentsRebuilt()`；单划及清空同包去重。 | `StartupExecution.stopAfterRemoval(control, dismissal, PackageStop)` 执行本用户原生 `forceStopPackage`，区分 `NOT_ISSUED / NATIVE_RETURNED / OUTCOME_UNKNOWN`；原 PID 退出、绑定和服务清理另核，不盲重试。开启项的真划卡只移卡，跳过该事务附带的进程／服务终止；服务清理组独立。按 Home、锁屏、无卡、自动裁剪不是用户划卡。 |

QPR2 的具体任务移除与明确停止会继续传递原始调用者 UID／PID；适配器和入口记录逐项核对。最近任务恢复完成后在 WM 锁内读回当前列表，原生读盘保持在锁外。[ServiceTeardownAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/ServiceTeardownAccess.java>) 解析精确的原生服务出口，显式停止沿用原请求身份，异步重启清理按原生无同步调用者处理。

管理器的[分身图标加载](<../../../app/src/full/java/dev/local/sunwindowdemo/features/background/StartupAppCatalog.kt>)以已授权的资料序列号和包名单为输入。选择变化、目标资料的包事件更新目录；加载器用 `LauncherApps` 核对目标用户的安装身份，读取原图并由 `PackageManager.getUserBadgedIcon` 合成系统角标。每份目录独立缓存位图，界面直接显示合成结果或占位。图标读失败不改变应用资格、开关和宿主执行。

## 全部启动渠道

以下每一路在真正派发前取最新策略。转发原因与原记录绑定；已知新后台执行即使已有目标进程也按目标开关。证据不足或已建立连接的普通调用保留原生。

| `StartupControl.Path` | EVL：核实的原生事实与当前接入 | EXL：原生出口与完成 |
|---|---|---|
| `BOOT`、`BOOT_SCHEDULING` | [BackgroundBootAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundBootAccess.java>)：真实用户 LOCKED_BOOT_COMPLETED／BOOT_COMPLETED、同用户 manifest 接收者、Direct Boot、原始队列和此次派发。 | 在 `BroadcastSkipPolicy` 保留原生拒绝；关闭项跳过本接收者，开启项在已核实允许范围内用原广播队列提前可运行时点，不造开机广播。核送达状态和真实接收者。 |
| `BROADCAST`、`ACTIVITY` | [BackgroundStartAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundStartAccess.java>)：实际站在队首的 manifest／动态接收者、来源及在途 `PendingIntent`；`ActivityStarter` 解析目标、真实 caller、创建方与触发方、是否同次用户操作。 | 广播只跳过当前接收者并保持推进；活动走原生取消与 result。支付、登录、分享、通知、深链和安全窗口的一次真实操作按原入口，不能由一个标志放行后续独立请求。 |
| `SERVICE_START`、`SERVICE_BIND` | [BackgroundBindAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundBindAccess.java>)：真实 `ServiceLookupResult`、caller／意图转发、创建新执行的事实。通知监听器重新建立连接与已有 Binder 通信分别采样；钱包 HCE 缺碰卡证据与预绑定区分时标 `HCE_UNRESOLVED`。 | 在新启动、onBind、onRebind 或新监听连接前走原生未找到／不成功返回；拒绝一次不拆其他绑定。钱包或通知的独立静默服务仍按开关，HCE 来源无法区别时原绑定继续。 |
| `SERVICE_RESTART` | [StartupServiceRestartAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupServiceRestartAccess.java>)：确切 ServiceRecord、是否被原生排入自动重启、仍在场的客户端和连接来源；配件自动连接按实际成功的 token 核实。 | 启动前拒绝后台重启，用 `scheduleServiceRestartLocked` 失败或原定 restarter 的 teardown 收口。真实会话与未核来源保原生并受已确认停止约束。 |
| `PROVIDER` | [BackgroundProviderAccess.installAdmission](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundProviderAccess.java>)：实际 Provider、授权／用户、冷启动或已运行进程的首次安装、调用来源。 | 在权限检查后、安装或启进程前返回原生空 holder；已发布 Provider 的普通通信保留。 |
| `ACCOUNT`、`SYNC_BIND` | [StartupAccountAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupAccountAccess.java>) 核账号 Session 实际选中的认证器及这次 UI／调用关系；`BackgroundBindAccess` 关联自动同步启动、前置探测、周期转换重复任务与实际 adapter。 | 新认证会话拒绝走原生 bind false、error 及 close；自动同步拒绝走原生绑定失败／结束。真实登录和当前认证界面继续原生；App 自报 UI 或手动标志不足以判交互。 |
| `COMPANION_BIND` | [StartupCompanionAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupCompanionAccess.java>)：原生选择的同用户 connector、具体 `Job`、目标组件／安装代次；区分在场／自动重连／附带次服务、实际 `ActionRequest` 和现有连接回调。 | `enqueueJobThread` 真正要建立连接时查策略；拒绝在进入原生服务队列前 `completeExceptionally`，同一被拒 job 不会被下次主动操作带出。保持系统配对、关联和观察，主服务也按来源判定。 |
| `JOB_ADMISSION`、`ALARM_ADMISSION` | [StartupScheduleAccess.installJobAdmission／installAlarmAdmission](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupScheduleAccess.java>)：实际待执行 Job、宿主和目标、Ready 条件与原始用户发起资格；到期闹钟的创建者／触发者、PendingIntent 或 listener、原生投递批次。 | Job 在 `executeRunnableJob` 前保留原生失败及 controller 撤销；闹钟跳过对应自动投递并保留其他批次、原生 tracker 清理和正常重排。仅调度真实工作，保持原权限、条件、网络、Direct Boot 和触发时间。 |

## 已有运行与资源投影

`StartupControl.protect(Identity, component, process)`／`protectUid(uid)` 查询当前快照，`StartupExecution.protect(keepRunning, restrict, preserved)` 只用于已证明是可投影的那次原生处置。窗口租约独立使用 `BackgroundProtection`；[BackgroundHost](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundHost.java>) 收 UID 状态、实际可见、播放和定位事件，分别留存必要信号是否已知。同 PID、同启动代次、原服务／连接／任务都要核验。

| 路径 | EVL 本次事实 | EXL 和恢复 |
|---|---|---|
| `FREEZER` | [BackgroundFreezerAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundFreezerAccess.java>) 取得精确进程实例、OOM 资格、自动／显式冻结原因、待冻与已冻、入队和派发。 | 允许项撤销例行待冻或原生解冻**同一进程**，刷新 OOM；显式 `am freeze`（含非 sticky）照常，所有权随原请求传递，关闭按原生重算。 |
| `RECLAIM`、`CPU_RECLAIM`、`CHILD_RECLAIM` | [BackgroundProcessAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundProcessAccess.java>) 识别缓存／待机回收、框架后台 CPU 用量清理、同 UID 真实父子进程；显式杀进程、崩溃、LMKD 不作为例行处置。 | 在准确原生决策点投影保活并重算保护，保持原有 PID，不用重拉替代。只有已核实归属的 child 受保护；无新事件不主动起进程。 |
| `SERVICE_POLICY`、`SERVICE_TIMEOUT` | [StartupRestrictionAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupRestrictionAccess.java>)／[StartupServiceTimeoutAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupServiceTimeoutAccess.java>) 核 AppStateTracker／后台准入、原服务或 FGS 类型、在途原生额度与超时。 | 只投影当前允许目标的后台服务准入、受限状态、后台清理和类型额度，关闭按原时间／限制恢复。组件权限、用户和显式停止继续有效。 |
| `JOB_PROTECTION`、`ALARM_PROTECTION` | `StartupScheduleAccess.installJobs/installAlarms` 核真正运行或待执行记录、原生就绪、配额、App Standby、Doze 和省电限制，从规则约束区别真实执行条件。 | 对允许项投影额度、在途 stop／cancel 和相关投递策略，条件变化沿原调度器重算；未满足网络、时间等原生需求不强派发。与准入路径独立。 |
| `NETWORK` | [StartupNetworkAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/StartupNetworkAccess.java>) 判真实 UID 的电源／待机网络限制、当次 firewall chain 和允许状态。 | 按目标投影省电规则，变化用原生方法重算恢复；不改通用数据策略或系统设置。 |
| 部分唤醒锁（独立于 Path 与自启动开关） | [BackgroundWakeLockAccess](<../../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundWakeLockAccess.java>) 取得真实 PowerManagerService 锁实例和 UID、acquire/release、前台、播放、定位、通话、窗口租约及额度。`BackgroundWakeBudget.holding/exhausted/deadline` 共用每应用已核实部分锁占用。 | 在原 Power 锁内按实例沿原生停用／恢复，预算和抵扣按事件推进、必要截止点重算；锁释放、期限、保护或功能退出时恢复。开启项不受模块后台额度限制。 |

**验收要点：** 关开两组用真实开机／通知访问／认证／配件／Provider／Job／闹钟核实际派发；同一已有 PID 的新静默请求也检查。前台交互要能完成；核真划卡的整包退出与开启项的同 PID、同连接保活，再核明确停止、当前输入法与 Thanox 接回。记录 `BackgroundLaunchLog` 决策与实际 `am_proc_start`、连接及退出分开。任选一个制约出口成功不能代表整个后台用量链都已适配。

## 应用多开

| 部位 | 事实、动作与结果 |
|---|---|
| [MultiAppQuotaAccess](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppQuotaAccess.java>) | API 37 的 `system_server` 启动阶段，在 `UserTypeFactory.customizeBuilders` 完成 ROM 配置后、用户类型发布前，仅把已启用且两项配额均为正数的 `CLONE` 整机／同父配额提升至至少 15 份。配额设置归 Android 适配，逻辑层只消费原生余量。预检、去优化或应用失败沿用原生，停用模块后下次启动恢复原生创建配额。 |
| [MultiAppPlatform](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppPlatform.java>) → [MultiAppControl](<../../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/multiapp/MultiAppControl.java>) | 读取 Android 确认的父用户、`CLONE` 资料、序列号、当前配额、每用户安装身份和就绪状态。共用规则选择可复用资料及编号；序号不参与权限、启动或停止判定。 |
| [MultiAppHost](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppHost.java>) | AM 第 600 阶段后独立连接。管理命令核签名权限、实际发送 UID 和本用户管理器；桌面接口只向实际系统 HOME 提供只读快照。特权写操作在 worker 串行执行，带原版与资料快照核对、原生创建／启动／`installExistingPackageAsUser` 及安装读回。管理页按指定用户发起卸载；成功回执和系统卸载事件共用同一确认出口。一次消费该安装的归属记录；超时只读回，不重发命令，也不丢弃稍后核对系统事件所需的身份。 |
| [MultiAppPackageMonitor](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppPackageMonitor.java>) | 在系统宿主注册包管理器私有回调，接受用户发起、已清除数据的单用户永久卸载。核对事件用户、完整 UID 和资料序列号。原应用仍在父用户、命中已管理安装且目标确已卸载，才向共用清理出口交付事件；更新、归档、隐藏、保留数据及父应用联动去除不触发清理。 |
| [MultiAppProfileCleanup](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppProfileCleanup.java>) | 仅清理模块创建的目标资料。普通 `removeUser` 保留权限与生命周期；在原生标记删除前，按父用户与资料的实际 ID、序列号、类型及资料关系核对，并在原生锁内读包状态。只忽略可核实的系统预装；额外安装、归档、保留数据或已发现的安装会话阻止清理。原生接入或状态无法核实时保留资料。 |
| 管理器与 [MultiAppLauncher](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppLauncher.java>) | 用 `LauncherApps` 打开明确用户的真实组件。[MultiAppLauncherAccess](<../../../app/src/full/java/dev/local/sunwindowdemo/features/multiapp/MultiAppLauncherAccess.java>) 解析 Launcher3／Pixel Launcher 的个人抽屉、模型与角标入口；仅额外纳入已核实的受管分身。数字只替换该条目的原生分身角标层，变更按包及实际用户更新模型。未知宿主与其他用户的原生筛选、主题及角标保留。 |

事件、执行和管理器共用多开的 `Status` 与 `ProfileCleanup`。应用卸载的完成、拒绝、失败和未知按回执与读回收口；资料清理区分保留、原生接受、拒绝、不可用及未知。原生接受只表示开始移除，资料消失以系统快照或原生事件确认。

多开与自启动各自接入。父用户资格、存储及权限继续由 Android 检查。包管理器共用 APK 代码与版本，每个用户独立拥有安装、UID、私有数据及运行权限。原生 `CLONE` 的媒体访问与文档选择继续走 Android 的授权、共享挂载及资料生命周期。
