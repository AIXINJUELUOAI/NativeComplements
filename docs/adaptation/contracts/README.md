# 新 Android 发行版完整接入合同

本目录是 `full` 产品的适配接口表。以**功能路径**为单位，查清楚要接的原生事件、要调用的现有 Java／Kotlin 入口、要执行的原生动作及其结果。基线是仍使用 Android 原生 Task／freeform、SystemUI、Launcher 和系统服务语义的发行版；发行版若已自带另一套小窗，见[窗口所有权例外](<window.md#发行版自带小窗>)。

接口表以生产源码为准。`类.方法` 指现有调用点；标注「同栈」的执行由原 Hook 返回或继续原方法；标注「本地适配」的是现存的专用 Android 接入，并不要求新增一层 Java interface。这里的 API 是仓库内源码合同，跨进程仍沿用协议 16。

## 功能接口表

| 接入范围 | 所有需核实的能力 |
|---|---|
| [小窗与任务](<window.md>) | 角落、任务与手势、通知及跨应用启动、四路视口、焦点／安全窗口、转场、普通／迷你／贴边、会话恢复、联系人和快捷功能 |
| [自启动与后台策略](<background.md>) | 实时设置、应用／输入法／Thanox、全部启动渠道、停止及划卡、后台资源保护与既有工作、唤醒锁 |
| [应用多开](<background.md#应用多开>) | 原生 `CLONE` 资料、每用户安装与移除、分身目录与 Launcher3 角标 |
| [通知、游戏、输入与通信](<interaction.md>) | 共享前台、游戏助手、弹幕、快捷建议、旋转、触控过滤／原厂防误触、传感器、防骚扰 |
| [系统界面和桌面](<system-ui.md>) | 沉浸导航／Taskbar／IME、双栏／磁贴／滑条、状态栏和信号、各处图标、指纹与息屏、负一屏和微件 |
| [音频、配件、显示与管理器](<device-services.md>) | 应用音量／静音、蓝牙、Doze、息屏壁纸、HBM／刷新率、配置／备份／诊断 |

## 实际进程和安装阶段

源入口是[九项注册表](<../../../app/src/full/resources/META-INF/xposed/java_init.list>)与[六项静态作用域](<../../../app/src/main/resources/META-INF/xposed/scope.list>)。从[组合根 ProductFeatures](<../../../app/src/full/java/dev/local/sunwindowdemo/ProductFeatures.java>)及各入口接线，不在 ROM 名称判断里重装整套产品。

| 进程 | 必须保留的接线和授权边界 |
|---|---|
| `system_server`（`system`） | `SunWindowModule` 从系统阶段装配；小窗等 WMS ready 与 owner，自启动等 AM 会话和实时配置，建议环境独立于小窗。`CallBlockingModule` 单独接 Telecom，`NavbarModule` 单独接 IME。 |
| `com.android.systemui` 主进程 | `BackBridge` 连接 Application 和 `SystemUiHost`，安装实际输入／通知／系统界面接入；`SystemIconModule`、`NavbarModule` 各自安装。视图、动态布局与原生交互按 main 线程生命周期绑定。 |
| Pixel Launcher 或 Launcher3 主进程 | `LauncherGuard`、`IconLayerModule`、`NavbarModule` 对应真实 Quickstep／Launcher。IPC 另外经 [LauncherTargets.home／isLauncherUid](<../../../app/src/main/java/dev/local/sunwindowdemo/core/LauncherTargets.java>) 验证当前实际系统 HOME、本用户及 UID。新包或新作用域单独审阅；包名存在不能替代实际 HOME。 |
| `com.android.phone` 主进程 | `SmsBlockingModule` 只接 SIM 普通短信的原生投递／清理。实际系统电话 UID、当前用户和订阅独立验证。 |
| `com.android.settings` 主进程 | `SettingsIconModule` 只接本用户应用详情取图的底图阶段，保留后续原生徽标。 |
| 模块管理器 | [ModuleApp](<../../../app/src/full/java/dev/local/sunwindowdemo/navigation/ModuleApp.kt>)、Provider、明确的 Root／磁贴／微件操作沿 Android 接口和现有授权运行。管理器保存设置，宿主发布实际状态。 |

## EVL 与 EXL 怎么接

```text
原生回调／已认证用户请求 → AD 核实目标、来源、阶段
  → EVL 发布本次事实或当前快照 → CORE 判策略
  → EXL 返回本次判定或调用窄端口 → AD 在原生时序执行
  → EVL 接收回执、失效或恢复结果
```

1. **事件有身份和时间域。** 核对实际 UID、用户、显示器、包与安装代次、原生对象／会话及本次请求。已有 PID、系统 UID、角色、Intent、绑定 flags、对象编号单独都不构成当次授权。跨线程把事实关联到原生记录，在实际派发时重验，配置变更和宿主重建作废旧代次。默认使用物理显示器 px；尺寸阈值按实际 dp／密度换算；超时按各接口的 `elapsedRealtime` 或原生 `uptime`，不拿日志时间代替。
2. **同步原样保留原生协议。** 在原线程和原锁采样，原生放行只执行一次并保留返回／异常；拒绝走该路径的原生未派发、失败结果、回调和清理。热路径不做新增阻塞 IPC、磁盘或解码。画布、Binder identity、临时字段及 ThreadLocal 进 `finally`。
3. **异步以当次操作收口。** 先登记等待再派发，允许同步回执；每个请求最多一个终态。`Operation.close()` 结束本方持有期，已提交事项依各接口语义收尾。将已提交、原生已执行、失败和未知分开；只有接口明确允许且能证明未派发时才回退重发。
4. **覆盖有 owner 和退出路径。** 按真实宿主、对象及其代次确认唯一写入者；只撤销本方覆盖。退出按原生重算／重建，恢复失败保持待恢复状态。安装按 [Hooks.group](<../../../app/src/main/java/dev/local/sunwindowdemo/hook/bridge/Hooks.java>) 预检和回滚；一个独立路径失败保留其他能力。按各功能合同处理未知、实时配置、完整缓存、未启用和已证实不可接入。

### 直接复用的共用接口

| 接口 | 适配器要交付的值或端口 |
|---|---|
| [Foreground](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/Foreground.java>) | `fullscreenApp/fullscreen/focusedApp` 分开；加系统／截图覆盖、键盘、面板、等待状态、`imeTop`。读 [共享环境入口](<interaction.md#共享前台与原生通知>)，无可靠环境时不制造安全事实。 |
| [GameCatalog](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/GameCatalog.java>) | `selectionOf(String) → UNKNOWN / SELECTED / EXCLUDED`；`observeChanges(Runnable) → Operation`。读取进程内快照，发布者可替换，消费者只关闭自己的观察。 |
| [BackgroundProtection](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/BackgroundProtection.java>) | 当次 owner 的 `parking(uid)`、`protectsFromCleanup(uid)`、`replace(Set<Integer>)`、`close()`；各租约独立，`UNKNOWN` 不用于批准贴边暂停。 |
| [WindowLauncher](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/WindowLauncher.java>) | `open(String, Consumer<Result>) → Operation`；绑定原生一次启动，按[回执合同](<window.md#启动回执>)收尾；Task ID 仅作诊断关联。 |
| [RotationPresentation](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/RotationPresentation.java>) | `rotationSuggestion(Runnable click, Runnable restore) → boolean`、`publishRotationSettings()`；两个闭包绑定同一原生提议。 |
| [GainPort](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/GainPort.java>) | `run(float volume) → T`，按同一播放器实例写原生乘子，保留返回及异常。 |
| [DeadlinePort](<../../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/DeadlinePort.java>) | `schedule(long atMillis, Runnable due) → Operation`；绝对截止点的回调只要求重新核验，不代替原生动作回执。 |

[Operation](<../../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/Operation.java>)、[LatestOperation](<../../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/LatestOperation.java>) 和 [CoalescedRead](<../../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/CoalescedRead.java>) 负责等待、替代及合并读取，可直接复用。纯几何、规则、存储 schema、权限合同和产品 UI 本身不需要另写 ROM 实现。

## 何时算完整对接

1. **定位目标。** 固定目标构建、实际 APK／DEX／资源、进程与源码版本；核成员签名、实际调用点／caller、锁、必要回执及退出点。相同语义复用现有 Hook；字段／getter、参数和安装时机差异留相应 `Access`／`Targets`。同时核对该功能已有的设备／SDK／Launcher 资格门，确认接线实际可达；按已验证能力更新相应宿主与管理器入口，不能只改机型判断或界面。目标源码和发行归档用来解释及核对行为，不复制发行包实现。
2. **核对全部适用行。** 每一行须在目标宿主取得真实输入，在现有规则作答后兑现原生输出，并能观察失败、停止、关闭、对象替换或恢复。现有 Android 接线经该构建核实可直接计入；只接了一端、只做了反射或缺少必要恢复链，记为局部接入。专有耳机协议、原厂触控或其他硬件能力无等价后端时，保留对应原生路径并单列范围。
3. **分别确认接线和行为。** 静态查到成员、Hook 安装、原生回调命中、取得有效配置、设备行为和恢复分别验证。复用[仓库定向检查](<../../../AGENTS.md#构建与检查>)、[LOS24 示例](<../lineageos-24.0.md>)和[设备场景](<../../testing/device-acceptance.md>)。真实目标资料缺失按 `SKIP`／未核实；设备尚未验收时只报告已核实的接线。全部通用功能路径和声称支持的硬件路径完成两端接线并验证正常、关闭、失败与恢复，才称该构建完整对接。

文档记录开发者需要的接口和已核范围，不添加用户界面提示或贡献报告要求。修改入口、时序或回执时同步维护对应一行；详细规则与当前原生 ABI 继续见[维护索引](<../README.md>)。
