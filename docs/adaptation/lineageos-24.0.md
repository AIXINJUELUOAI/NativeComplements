# LineageOS 24.0 接入

## 来源与边界

贡献者：[LFRon](https://github.com/LFRon)（提交作者 mozixun）。来源为 [PR #4](https://github.com/AIXINJUELUOAI/NativeComplements/pull/4)（`89b0c783518b833da5f39bfa5de0131a13de392b`）、后续 [PR #10](https://github.com/AIXINJUELUOAI/NativeComplements/pull/10) 与 [PR #23](https://github.com/AIXINJUELUOAI/NativeComplements/pull/23) 的锁屏、弹幕和蜂窝绑定修复；当前范围以源码与本目录合同为准，不沿用旧版本的验收结论。

维护者信息仅用于首次一次提示、关于页署名与反馈路由，不作为权限或兼容性认证。维护者仓库未开启 Issues 时使用[主项目反馈](https://github.com/AIXINJUELUOAI/NativeComplements/issues)，不要求贡献者补测试模板或报告，不在各功能页添加兼容警告。

仅维护 `full` 主模块。静态作用域为 system、SystemUI、Pixel Launcher、Launcher3、电话（仅短信拦截）和系统设置（仅设置内图标），不新增普通应用作用域。当前无额外 flavor。

[LauncherTargets](<../../app/src/main/java/dev/local/sunwindowdemo/core/LauncherTargets.java>)核已知系统实际 HOME 与本用户真实 UID；ROM 名称或包存在不授予权限。相同 Hook、规则与恢复共用，真正不同的签名和安装时机放在功能局部 Access／Targets，必要目标未知则保持原生。

## 当前接入合同

| 范围 | 接入与保留边界 |
|---|---|
| 小窗 | 共用 FrameworkAccess、任务准入和恢复；参数布局按宿主真实方法解析，不复制引擎 |
| 返回／通知／截图 | 保留原生角落准入、通知正文原 PendingIntent、派发前回退与派发后不重发；字段／getter 仅局部解析，不恢复长侧滑 |
| 桌面与图标 | getter、缓存参数及协变返回值局部解析，空白双击仍核真实桌面状态；不自动写 Minimal／ThemePreference |
| [应用多开](<contracts/background.md#应用多开>) | 使用原生 `CLONE` 和每用户包状态；Launcher3 个人抽屉与角标按实际用户接入。官方 astonc 基线的整机／同父配额为 3／1；通过启动预检后调整为 15／15。创建容量、运行并发和分身启停后的共享媒体访问分别核验。 |
| 锁屏与弹幕 | 锁屏按实际交互处理器核验当前和即将进入的状态，保留指纹、认证和内容命中保护；弹幕仅替换已识别的原生横幅决策，保留全屏意图 |
| 导航 | 保既有 SystemUI／Taskbar owner、显示器及原生手势边界，不恢复旧逐应用模板 |
| 横屏双栏 | 保 Pixel 字段／emit；LOS getter 在真实 repository 的 Resources 身份及精确求值调用栈内逐次投影，配置刷新 callback 为必要条件；不把 suspend collect 当异步作用域，不写 Flow 或强开 Scene／Dual |
| 快捷设置 | 紧凑与展开布局均有三个原生槽，保留磁贴和媒体内容、原生自动亮度按钮及点击。底置遇到原生横排无底部槽时使用上方槽。网格按 `ConfigurationRepository` 与原生 Flow getter 接入，保留原生采集和取消。 |
| [独立应用音量、指纹与显示](<contracts/device-services.md>) | astonc 原生 `bind` 接收 scope、dialog、方向，竖向面板保留原生左右位置；`viewModel` 和触区集合为 Kotlin 私有成员。指纹外观核实际图层与状态。手动 HBM 从 `BrightnessRangeController` 绑定实际控制器并读其限制字段；户外刷新率复核本机模式、原生锁和投票。 |
| 信号／旋转 | Kotlin 静态 binder 与接口 getter 局部接入；保原生订阅、输入、点击和超时，各组 deopt／安装失败局部回滚 |
| 自启动管理 | 从 Settings 的 `Allow background usage` 追到 `OP_RUN_ANY_IN_BACKGROUND` 与电源名单。按目标接入服务准入、Job 约束及额度、闹钟策略、进程冻结和例行回收、节电网络及部分唤醒锁。使用原生最近任务事件确认用户移除，配置、包、输入法和 Thanox 状态由事件更新。内联常量按固定源码核对；完整豁免和同进程保活须以设备行为确认 |
| 暗处 AOD | mDozeHost 接口／实现按可赋值关系解析，保用户、系统 AOD、原生省电和接近保护；不丢已有接近事件回调 |
| 来电／短信／边缘 | 共用规则与原生执行；电话作用域仅短信使用，不扩大 Provider 或输入过滤授权 |

## 资料与验证

[固定来源清单](<../../tests/lineageos24-provenance.json>)及[源码合同检查](<../../tests/verify_lineageos24.py>)对应官方 manifest `8f999e214b91`，AOSP 项目为 `android-17.0.0_r1`。审核版本固定到 framework、SystemUI、Launcher3、Settings、电话、主题和 Lineage SDK 的提交，Kotlin 导航边缘属性继续使用原 JVM 布尔 getter。自启动可另用 `python3 tests/verify_background_targets.py --lineageos <归档目录>` 核对设备的 `services.jar` 和 `framework.jar`。缺少资料时不计为通过。

源码目标、主机回归、R8／签名检查与设备效果分别判断，不凭方法存在或构建成功宣称全部适配。未随仓库提供的设备材料不作验收依据，也不要求补材料才允许使用。当前入口见[接入索引](<README.md>)；历史由 [Git 提交](https://github.com/AIXINJUELUOAI/NativeComplements/commits/main) 保留，不在此复制合并过程或逐轮回执。不自动安装、重启、改 LSPosed 或设备设置。

## 启动和后台限制入口

| 原生入口 | 关闭项准入与原生行为 |
|---|---|
| `BroadcastSkipPolicy`、`BroadcastQueueImpl` | 核对开机及解锁、时间／语言、电源／网络／存储、包变更等原生广播。后台发送、后台触发自身或他人的 `PendingIntent`，以及到期闹钟投递，以实际接收者的用户、UID 和入队来源判定；按原生跳过当前接收者，保留队列推进和结果回调。交互标志、临时电源白名单和优先级不证明用户操作。 |
| `ActiveServices`、`ContentProviderHelper`、`ActivityStarter` | 拒绝后台来源的新服务执行、绑定和可确认的服务重启；Provider 在解析、验证权限后、首次安装或起进程前判定，即使目标进程已经存在。后台活动请求走原生取消结果；真实前台支付、登录、分享、深链和通知点击依原生执行。已发布 Provider 的普通通信与配置变化引起的当前界面恢复走原生。 |
| `PendingIntentRecord`、`AlarmManagerService`、`JobSchedulerService`、`SyncManager` | 到期闹钟按真实触发方与解析目标判定；直接回调也受开关约束。普通 Job、自动同步、同步前置探测及由周期任务衍生的重试使用原生记录判定。用户发起且通过原生校验的 Job、无法与前台操作区分的同步走原生。 |
| `AccountManagerService`、通知访问、配件和 NFC | 认证会话在原生选择认证器后判定，拒绝就走原生会话失败。通知访问新连接受开关约束。配件在场、自动重连和额外绑定次服务时，新连接按目标开关判定；已建立连接上的回调和实际 `ActionRequest` 配件操作走原生，后者新建连接仍受明确停止约束。默认钱包的 HCE 原生预绑定和实际碰卡在现有作用域无法分别判定，绑定沿用原生。 |

配件的 `DevicePresenceProcessor` 与 `ActionRequestProcessor` 都可经 `CompanionAppBinder` 选择主服务。适配层分别核实原生调用，把来源与确切 `CompanionServiceConnector` 的 job 一起交到 `ServiceConnector.Impl.enqueueJobThread`。只有此 job 会触发新的原生绑定时才按当次来源重验。拒绝用 `completeExceptionally` 收尾，发生在 job 进入原生服务队列之前；CDM 的订阅仍能接收后续系统事件，实际绑定和进程应按原生连接回执与 PID 验证。`COMPANION_PRESENCE`、`COMPANION_REBIND`、`COMPANION_SECONDARY` 与 `COMPANION_ACTION` 是判定类型；`ALLOWED_UNREADY` 表示当时未接管。

`BatteryOptimizeUtils`／`BatteryUtils.setForceAppStandby` 的后台用量设置可改变 `OP_RUN_ANY_IN_BACKGROUND` 和电源名单。服务按 `getAppStartModeLOSP`、AppStateTracker 的限制查询、后台 FGS 准入及类型配额判定；Job 分别核对待机、Doze 就绪／在途停止和省电超时，闹钟核对投递策略槽与原生待发队列。进程保护覆盖 OOM／缓存回收、待机清理、冻结的入队与执行、框架后台 CPU 清理和有已核实同 UID 父进程的子进程例行裁剪。电源和网络只投影目标的部分唤醒锁与省电策略，不改系统设置或通用数据策略。

冻结保护覆盖 `OomAdjuster.getFreezePolicy`、`CachedAppOptimizer.freezeAppAsyncInternalLSP` 和 `FreezeHandler` 原生派发；启用后通过框架 OOM 更新撤销待冻结或解冻同一进程。原生显式 `am freeze`（含 `--sticky`）沿用框架队列和 Binder／cgroup 操作，分别关联在途请求与已完成的同一次冻结。原生可以自行解冻；显式来源不延续到后续例行冻结。冻结、回收与启动准入分别预检。

以 [astonc 官方 2026-12-18 Nightly 构建清单](https://mirrorbits.lineageos.org/full/astonc/20261218/build-manifest.xml)为例，`frameworks/base` 提交 `1688fd18778d` 中，`freezeAppAsyncImmediateLSP` 只从 `deferOutgoingBroadcasts` 可选路径调用。该发行 DEX 不含这条分支及包装方法，常规冻结、已排队冻结和解冻路径均保留。归档检查核对实际反射成员及原生调用关系。

系统自动转发如果与用户操作在原生入口无法区分，保留原生结果。全屏来电／闹钟通知、用户已启用的真实系统功能、自带通信通道中的既有工作仍由 Android 管理。设备资源竞争、应用任务本身的条件、权限、崩溃和内核强杀不属于模块的后台用量豁免。确认保活须核对原 PID、启动代次、服务、连接与原有任务。
