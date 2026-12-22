# 架构与维护边界

## 产品和进程

[构建配置](<../../app/build.gradle.kts>)仅创建 `full` 产品，安装身份为 `dev.nativecomplements.module`，源码包保留 `dev.local.sunwindowdemo`。升级签名、权限、旧配置键与协议 16 是兼容点，不因重组文件而改变。

| 环境 | 职责与入口 |
|---|---|
| 管理器 | [ModuleApp](<../../app/src/full/java/dev/local/sunwindowdemo/navigation/ModuleApp.kt>)提供配置、权限、诊断和用户请求；[WindowController](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/ui/WindowController.kt>)不直接持有系统 Task |
| system_server | [SunWindowModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/SunWindowModule.java>)安装任务、视口、输入及恢复接入；[CallBlockingModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/callblocking/CallBlockingModule.java>)独立处理 Telecom |
| SystemUI 主进程 | [BackBridge](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/BackBridge.java>)连接手势和共享宿主；系统图标、导航及各功能保留局部安装边界 |
| 电话主进程 | [SmsBlockingModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/smsblocking/SmsBlockingModule.java>)在短信投递路径上取事实并向原生屏蔽号码查询作答；删除与抑制投递由原生完成 |
| 系统设置主进程 | [SettingsIconModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/iconlayers/SettingsIconModule.java>)只替换本用户应用图标底图，保留原生阴影与徽标 |
| 已知 Launcher 主进程 | 手势冲突保护、历史任务、图标和原生导航源；宿主匹配不替代桥接 UID 认证 |

准确入口为[九项注册表](<../../app/src/full/resources/META-INF/xposed/java_init.list>)；[六项静态作用域](<../../app/src/main/resources/META-INF/xposed/scope.list>)为 system、SystemUI、Pixel Launcher、Launcher3、电话及系统设置。[LauncherTargets](<../../app/src/main/java/dev/local/sunwindowdemo/core/LauncherTargets.java>)只允许白名单内系统／更新系统 HOME，授权时重新解析实际 HOME 与本用户真实 UID，不向已安装但非 HOME 的桌面回退。ROM 维护记录只用于署名和反馈，不授予 Hook 或 IPC 权限。

## 编译边界与组合

[项目清单](<../../settings.gradle.kts>)中有一个 Android 应用和十个内部 Java 17 JVM 库。[依赖约定](<../../build.gradle.kts>)对 Debug、Release 相同：

```text
app:full → window-runtime     → window-core
         → background-runtime → background-core
         → audio-runtime      → audio-core
         → feature-runtime    → feature-core
各 runtime 公开 contracts，私有依赖同领域 core
各 core → contracts → foundation
```

`app` 编译时只看见四个 runtime、`contracts` 和 `foundation`。`*-core` 不互相引用，公共方法不暴露内部实现。小功能共享 `feature-runtime` 的编译单元，独立的纯值函数可直接作为同步入口。部分 JVM 文件沿用原包名以保留包级可见性；查找实现时同时核对模块和包名。

[ProductFeatures](<../../app/src/full/java/dev/local/sunwindowdemo/ProductFeatures.java>)按进程和安装阶段注入能力；[ModuleApp](<../../app/src/full/java/dev/local/sunwindowdemo/navigation/ModuleApp.kt>)组合管理界面。跨进程契约由 Android 代理执行既有协议。新增功能按需使用以下接口：

| 方式 | 调用与所有权 |
|---|---|
| 查询 | [GameCatalog](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/GameCatalog.java>)查询本用户名单，区分未取得、未选中和选中。读取不触发 Provider 调用。 |
| 请求 | [WindowLauncher](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/WindowLauncher.java>)绑定一次原生目标。回调可能同步；取消仅结束等待。结果含义见[启动路由](<floating-window.md>)。 |
| 事件 | [Foreground](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/Foreground.java>)区分全屏应用和实际焦点。订阅方关闭自己的 [Operation](<../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/Operation.java>)，不接管发布者。 |
| 租约 | [BackgroundProtection](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/BackgroundProtection.java>)以所有者为单位替换 UID 集合；[ProtectionPool](<../../background-runtime/src/main/java/dev/local/sunwindowdemo/background/runtime/ProtectionPool.java>)仅在合并结果变化时发布。 |

## 事件、规则与执行

```text
原生回调／已认证请求
  → 采样事实：用户、显示器、任务／流身份、几何、安全及转场状态
  → 共用规则／状态决定
  → 平台在原线程／锁下重验并操作 Task、Surface、输入或窗口
  → 完成／拒绝／中断结果推进状态；失败恢复原生对象并释放自有资源
```

| 分工 | 暗处暂停 AOD 示例 |
|---|---|
| CORE：状态和决策 | [DarkAodPolicy](<../../feature-core/src/main/java/dev/local/sunwindowdemo/feature/internal/DarkAodPolicy.java>)只处理时间、阈值、样本与截止时间。 |
| EVL：事件输入 | [DarkAodRuntime](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/darkaod/DarkAodRuntime.java>)接收配置、光照、重置和到期事件，使用注入的经过时间。 |
| EXL：执行与结果 | 同一运行时通过 [DeadlinePort](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/DeadlinePort.java>)设置或撤销闹钟，旧回调失效；到期重新采样状态。 |
| AD：Android 接入 | [DarkAodHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/darkaod/DarkAodHost.java>)持有 Doze、传感器、ContentObserver、AlarmManager 和原生暂停所有权。 |

EVL 和 EXL 是职责，可在同一运行时按调用时序实现。同步判断直接返回，异步执行显式传回结果。输入还可来自 Binder、广播、系统回调或其他功能。[WindowAdmission](<../../window-runtime/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowAdmission.java>)、[WindowNavigation](<../../window-runtime/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowNavigation.java>)、[WindowPresentation](<../../window-runtime/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowPresentation.java>)、[WindowLifecycle](<../../window-runtime/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowLifecycle.java>)等承载值规则；Android 对象、票据、时钟、Binder、AtomicFile／Parcel、WM 锁和事务留在对应平台侧。

例如后台保活：AD 核实目标应用与原生后台事件，EVL 将已核实的事实、开关、当前输入法和停止状态交给 CORE。CORE 只决定目标的已有运行是否应受到保护；EXL 将该决定交给抽象执行端口。PID、OOM 优先级、冻结、服务和 Job 的实现手段由 AD 依据 ROM 处理，不进入逻辑层。

自启动准入与划卡停止沿用这条分工。AD 核实解析后的组件、原始调用方和当次前台操作，包括系统转发的绑定；系统 UID 或组件类型本身不赋予启动许可。用户划卡时，AD 使用原生最近任务事务及移除事件核实所属包，EVL 去重，CORE 决定关闭项是否整包停止，EXL 通过 Android 端口执行原生包级停止。现有同包卡片不改变这次决定。

自启动以实时配置、安装身份和 Thanox 仲裁作为共用事实。[StartupControl](<../../background-runtime/src/main/java/dev/local/sunwindowdemo/features/background/StartupControl.java>) 按 `Path` 接收 `UNKNOWN`／`READY`／`UNAVAILABLE`。`BackgroundHost.installPath` 在该组接线完成后发布结果；准入在当次实际入口查对应路径。`READY` 只表示可接入，不等于已取得实时配置、原生回调已命中或实机效果通过。缺少可用的停止基线时，不额外授权后台执行或保活；已核实的关闭项启动请求和真实划卡仍按各自的规则处理。Job 和闹钟的准入不依赖额度、待机或冻结适配。

Thanox 的安装与 Binder 存活由 Android 采集。运行时决定临时让权、确认后的配置清除、何时请求重新读取；保存回执和构建配置快照各是独立的事件。旧服务发布代次的回执不能解除新冲突。输入法豁免绑定当次选择的安装身份；早先同名安装或单纯包名不能继续享用。

最近任务适配用具体 `Task` 对象核对增删，后端只把已认证、实际移除的卡片交给 `StartupControl`。整包停止端口消费一次申请，原生 `forceStopPackage` 返回、未调用和结果未知分别处理；PID 死亡与服务清理仍由系统事件核实。结果未知不重新调用。划卡的服务清理由独立组接入，缺少其调度链不会关闭整包停止。

### 自启动的用户归属

- **AD → EVL：** 从 Android 核实用户及资料关系、用户序列号、运行状态、已安装应用、实时配置和变更事件。每次启动、保活或停止取原生解析后的目标用户、完整 UID 和安装身份；调用方用户、当前前台用户和任务所属用户可能不同。用户停止、资料暂停、安装变化或身份失效后，旧回调不能接管新实例。
- **EVL → CORE：** `StartupControl` 查目标用户的配置、输入法和停止状态，仍调用同一套 `StartupRules`。用户数不参与规则。同包应用在不同用户下独立；未核实的资料、身份或实时配置走原生，已确认接管且无明确设置的应用沿用默认关闭。
- **CORE → EXL：** 同步入口用原生返回与失败完成；队列派发、划卡和撤销保护在实际落点重验目标用户及安装身份。原生强停只能作用于确认移除的 Task 所属用户，不把 `CURRENT`／`ALL` 传给模块发起的停止。宿主报告实际调用和进程退出，二者分别核实。
- **配置授权：** 模块进程管理自己的用户；主界面可管理 Android 确认归其所有的应用分身资料。资料配置按用户序列号隔离，旧本用户配置保留原键，不复制给分身。系统宿主确认资料关系和应用资格，Provider 限本进程身份写设置，不接受任意跨用户寻址。其他独立用户在自己的模块中管理；未能提供独立身份的虚拟多开由原生处理。唤醒锁独立限额、窗口租约等其他功能按原有范围工作。

[WindowEngine](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/WindowEngine.java>)仍负责原生协调，不是纯平台无关核心；[FrameworkAccess](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/FrameworkAccess.java>)是反射预检／缓存，不是完整可替换平台接口。真正不同的签名或安装时机由功能侧 Access／Targets 解析，相同 Hook 和普通规则不复制，也不按 ROM 名分叉安全条件。

[全量接入合同](<contracts/README.md>)按功能列出现有 EVL／EXL、原生回执与恢复，供适配者选择最小改动范围。原生 ABI 或时序可映射到共用语义时复用规则；发行版自带小窗并改写 Task／Surface 所有权时，需先[确定专用的交接与恢复逻辑](<contracts/window.md#发行版自带小窗>)。

## 配置与通信

- 管理器写本包配置，经各功能 UID 校验 Provider 向宿主提供最小数据；不同 Provider 的授权范围不能统一放宽为“系统应用可读”。
- [ConfigProvider](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/ConfigProvider.java>)只允许自身／实际 SystemUI UID，除读取外仅提供快捷目标列表的窄写入。迁移和完整复制完成后才发布 ready。
- [Wire](<../../app/src/main/java/dev/local/sunwindowdemo/features/floatingwindow/legacy/Wire.java>)使用显式目标和共享发送身份。广播接收核验实际发送 UID；Binder 另核 descriptor、操作、协议、数据边界、token、受控 session 和租约。不能凭 action 或自报包名授权。
- 帧通道仅接受 system UID，验证协议后合并到 SystemUI main；管理器结果接收同时核 action、system UID 和接收权限。预测返回含同步结果／事务所有权，不能改成普通异步控制。
- [HostSnapshot](<../../app/src/main/java/dev/local/sunwindowdemo/core/HostSnapshot.java>)可保留最近完整配置，不是统一故障策略。导航失联关闭覆盖；其他功能可能保旧快照并重试，详各功能文档。
- [CoalescedRead](<../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/CoalescedRead.java>)由串行线程请求、完成及关闭，每个来源最多一项读取和一次后续刷新。工作线程可提前停止过期读取；发布前由所有者确认代次。[LatestOperation](<../../foundation/src/main/java/dev/local/sunwindowdemo/foundation/LatestOperation.java>)用于新请求取代旧请求的场景；不同通知点击分别等待回执。
- 小窗启用页的 Freeform／宿主检查是提醒，可由用户明确继续保存开关；不会写系统设置、伪装能力通过或绕过后端接管预检。关闭开关也不是全量动态卸载。

## 线程、锁和所有权

- server Hook 可由 Binder、WM traversal、动画或显示线程进入。Task／Session 重验、布局与事务遵守 `mGlobalLock`；模块 display-priority worker 上的 SF Choreographer 不能成为并发共享事务的借口。
- Provider、配置、包查询、解码与磁盘工作留允许的 worker；不能在持 WM／Power 锁的帧路径增加阻塞 IPC。原生要求同步追加的事务不随意 post。
- SystemUI／Launcher View 和 WindowManager 操作在 main；宿主设置读取后整体发布快照。ThreadLocal、临时字段和 Canvas 修改必须 `finally` 恢复。
- 原生 Task Surface 是借用对象；自有 cover、背板、装饰与输入窗口须在替换、退出及 detach 路径释放。alpha 为零不等于禁触。
- 安装异常只撤销该安装器拥有的 handles；`PROTECTIVE` 不保证字段、窗口、journal 自动回滚。宿主死亡、锁屏、安全确认、旋转与关闭有不同恢复语义，不能合成一个粗暴 close。
- [HookModule](<../../app/src/main/java/dev/local/sunwindowdemo/hook/bridge/HookModule.java>)桥接入口生命周期，[LibXposedHooks](<../../app/src/main/java/dev/local/sunwindowdemo/hook/bridge/LibXposedHooks.java>)映射优先级、参数和异常模式。功能只依赖 [Hooks](<../../app/src/main/java/dev/local/sunwindowdemo/hook/bridge/Hooks.java>)。交给原生的调用保留原线程、次数、返回与异常；规则拒绝使用该入口的原生失败结果。一组必需目标先预检再安装，子组成功后交给父组，未提交的组逆序撤销。独立安装的能力有各自的清理范围。
- 同一原生资源明确唯一写入者：输入过滤由 `EdgeInputFilter` 持有，AAudio 乘子由 `WindowAudioGain` 合成，游戏名单由游戏宿主发布。图标快照、绘制与白名单诊断沿用进程内 Android 接口；日志导出限管理器。新增消费者不得直接访问其他功能的 Store、Host 或任意原生令牌。

## 兼容与检查

旧独立产品已停止构建，但[身份、资格与 first-claim 墓碑](<standalone-window.md>)仍保护旧包共存，不强抢或跨包迁移恢复记录。主模块其他功能不随小窗 owner 冲突整组关闭。

`python3 tests/verify_architecture.py` 检查[源码依赖与生产接线](<../../tests/verify_architecture.py>)，`:app:verifyFeatureBoundaries` 检查 Gradle 实际解析的编译与运行依赖。小窗运行改动按[差异原因清单](<../../tests/runtime-changes.json>)记录，不改不可变基线掩盖差异。R8、签名、入口／作用域及必要定向检查不能证明设备动画、功耗、输入或其他 ROM 兼容。接入应针对真实 ABI 差异补最小检查，不要求贡献者另交模板或报告。各功能入口见[索引](<README.md>)。
