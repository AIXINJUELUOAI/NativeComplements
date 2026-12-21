# 外观与控制接入边界

## 规则与配置

[ShadePolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/shade/ShadePolicy.java>)接收开关、横屏／宽度、资源 ID、偏移、槽位与已采样尺寸，输出双栏、资源覆盖及视口内倍率；不持原生对象。[SignalDisplayPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/shade/SignalDisplayPolicy.java>)只处理 NR 展示阈值和原生编码，不改变网络质量、订阅或 modem。

[ShadeStore](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/ShadeStore.java>)使用独立设备保护配置。双栏默认关闭；状态栏偏移 -32～+32dp，图标比例 80～120%、默认 100%。抽屉与遮罩莫奈分别设置；遮罩沿用 cover_monet 旧配置键并触发素材刷新，小窗菜单莫奈仍恒关并忽略旧值。

## 原生执行与恢复

| 链路 | 维护合同 |
|---|---|
| 导航栏／Taskbar | [NavbarHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarHost.java>)与[NavbarTaskbarHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarTaskbarHost.java>)只对默认显示器、手势导航、存活的准确 owner 生效。原生先建参数，再缩减 navigationBars provider 尺寸。横屏底部保留 1 个物理像素的布局占位，供原生显隐动画识别边缘，模块不为该占位绘制背景；保留 IME overrides、手势 source、窗口几何及 pill 明暗。仅所属背景 draw 临时空 clip，原 draw／动画照常，finally 恢复 Canvas |
| 竖屏小白条 | [NavbarHandleHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarHandleHost.java>)在沉浸、默认显示器、手势导航、无输入法、面板未展开、已解锁且原生概览可用时，将实际小白条至屏幕底边的窄区合并到 SystemUI 导航窗原生触区，纵深上限 16 dp。相同条件下抑制导航窗向应用转交滑出触区的触摸，启动手势及动画仍由原生处理。「贴底样式」默认关闭，开启时在同导航窗按原生颜色绘制。SystemUI 的旋转备用提示条也采用同一宽高设置，沿用原生窗口和显隐。通知栏显隐、系统栏属性变化、旋转、亮屏和解锁时重绘当前提示条。触区与绘制 Hook 预检失败保留原生 |
| Launcher 手机模式 | [NavbarTaskbarHandleHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarTaskbarHandleHost.java>)沿用手机模式原生小白条的颜色和位置，在常规和揭示动画轮廓上应用贴底裁切。在默认显示器竖屏、解锁、无输入法且原生使用区域触控时，将实际小白条到屏幕底边的窄区授权给 Taskbar，并阻止该触摸滑出时转交给应用。退出条件后按原生参数恢复转交标记。宽度可设屏幕短边的 10%–75%，首次使用为竖屏 35%、横屏 38%。高度可设 0–6 dp，默认 6 dp；0 dp 隐藏绘制，手势触区仍由原生路径处理。横屏应用隐藏原生导航窗时，由无触控的提示窗显示 45% 不透明度的贴底条。临时栏显示或 Quickstep 接管时为 65%，并随原生任务变换移动。进入桌面、最近任务、锁屏、通知栏或输入法时按对应原生路径交接。横屏由 Launcher 原生合成亮度采样按实际绘制区域更新黑白前景。 |
| 运行中的锁屏显隐 | [NavbarShadeVisibility](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarShadeVisibility.java>)将通知栏／锁屏窗口的原生显隐请求应用到零占位导航源，覆盖 SystemUI 与 Launcher 持有导航源的场景。保留其他窗口、输入法和正占位导航源的原生路径。 |
| 导航关闭 | main 调原生方法重建当前及四旋转参数，不用已修改尺寸恢复；Taskbar 仅向已附着的同 owner WM／root 提交重算参数，不写原生缓存。字段／方法及必要 caller deopt 预检失败撤销本后端；不能由共享 Launcher 包名推定任意 Taskbar ABI 已支持 |
| 横屏双栏 | [LandscapeShade](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/LandscapeShade.java>)按真实 legacy／Hydrated 目标安装，只在开启、横屏且至少 600dp 覆盖。不强开 Scene、不改 DPI；native panel 更新顺序保留 |
| Compose QS | [ComposeShadeLayout](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/ComposeShadeLayout.java>)按 repository 实际字段或 getter 选择接入，保留 Pixel 字段／emit 路径；LOS getter 按真实 repository 的 Resources 身份及精确求值调用栈，仅覆盖两项 bool 资源的本次求值，不把 suspend collect 的 ThreadLocal 当作异步作用域。原生配置 callback 为必要条件，关闭时刷新恢复；不写原生 Flow／readonly StateFlow／MutableState，不强开 Scene／Dual 或固定磁贴列数 |
| 状态栏位置／比例 | [StatusBarOffset](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/StatusBarOffset.java>)仅平移可见内容，不改高度／刘海。[StatusIconScale](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/StatusIconScale.java>)采样 bounds／matrix／padding／native scale，只在 draw 临时缩放并 finally 恢复；网络、电池、时钟不进系统槽位白名单 |
| 信号 | [SignalDisplay](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/SignalDisplay.java>)保真实订阅、ServiceState／NR／NTN／primary及 Drawable 身份。synthetic emitter 路径或[MobileSignalBinder](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/MobileSignalBinder.java>)局部接入共用展示规则；[StackedSignalTargets](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/StackedSignalTargets.java>)校验不同 Compose 签名，[StackedSignalDisplay](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/StackedSignalDisplay.java>)只传展示副本，不改共享原生 model／Flow。模块 revision state仅触发重组 |

## 桌面双击息屏

[DesktopDoubleTap](<../../app/src/main/java/dev/local/sunwindowdemo/features/desktop/DesktopDoubleTap.java>)旁路观察 Workspace 空白网格触摸，不消费事件或替换原生监听器。开关默认关闭且独立于小窗；仅正常、无浮层、无拖动／页面切换的默认显示器桌面，同页单指两次短按且第二次松手后才请求。图标、小组件、底栏、长按、多指和滑动不参与。

[DesktopSleepHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/desktop/DesktopSleepHost.java>)在 SystemUI 异步读取配置并向已验证系统 HOME 发布窄 Binder。接收及执行时核实际 HOME UID、事件时效、显示器、前台组件、亮屏与未锁定状态；普通 `PowerManager.goToSleep` 电源键路径，不使用设备管理器强制锁定或改变强认证策略。读取／反射／权限失败保持原生；不增加作用域或 Provider 读者。

桌面和锁屏都把当前已核实的单指触屏、物理坐标和 `uptime` 转给 [DoubleTapGesture](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/desktop/DoubleTapGesture.java>)，在第二次松手同步判定。页面、View、原生遮挡及指纹区域由对应宿主验证，睡眠执行仍走各自受限端口。

## 控制中心与游戏输入

[QsTargets](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/QsTargets.java>)从 SystemUI 实际加载的 Compose 类识别状态工厂和滑块签名，要求目标唯一。网格另核行列资源、仓库及实际读取点；[QsLayoutPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/shade/QsLayoutPolicy.java>)只处理布局值。必要目标或资源缺失时保留该组原生行为，网格、标签和滑块各自管理安装范围。

[HandleLayout](<../../feature-runtime/src/main/kotlin/dev/local/sunwindowdemo/feature/runtime/HandleLayout.kt>)计算游戏手柄、扩展触区与面板尺寸；[HandleSwipe](<../../feature-runtime/src/main/kotlin/dev/local/sunwindowdemo/feature/runtime/HandleSwipe.kt>)区分直接触摸和扩展触区的观察／接管。原始 MotionEvent、系统手势撤销和输入所有权留在宿主。

## 游戏角落防误触

[GameModeStore](<../../app/src/main/java/dev/local/sunwindowdemo/features/gamemode/GameModeStore.java>)独立默认关闭；仅游戏模式已启用、选中应用实际前台全屏且亮屏解锁时生效，不依赖游戏助手面板开关。[GameCornerGeometry](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/feature/runtime/GameCornerGeometry.java>)定义屏幕左下、右下两个四分之一圆，半径连续调节范围为 50～200 dp；保留短边比例的配置键及广播几何，按当前完整屏幕尺寸和密度换算，兼容旧整数／浮点配置并将超出范围的值夹至新边界，默认短边 10% 同样受新边界约束。[详情页](<../../app/src/main/java/dev/local/sunwindowdemo/features/gamemode/GameCornerScreen.kt>)不改变页面方向，将圆角手机示例横放并尽量放大至预览卡片内宽，界面仅显示范围预览和按实际屏幕密度换算的 dp 大小无级滑块，调节效果实时显示在示例上，预览和命中共用几何，仅在预览内模拟多指，不屏蔽设置控件。

[GameModeHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/gamemode/GameModeHost.kt>)只以实时配置授权；读取失败立即撤销角落资格并重试。使用独立、只接受真实 SystemUI UID 的三秒租约广播，不覆盖原边缘矩形。[EdgeInputFilter](<../../app/src/main/java/dev/local/sunwindowdemo/features/edgetouch/EdgeInputFilter.java>)复用唯一系统输入过滤链路与原生无障碍过滤；[GameCornerAccess](<../../app/src/main/java/dev/local/sunwindowdemo/features/edgetouch/GameCornerAccess.java>)在新触点落下时再核默认显示器实时尺寸、当前 WMS 焦点窗口、全屏 Task、键盘不可见、真实包 UID、同用户及亮屏解锁，系统面板获得焦点后不新增角落屏蔽，反射失败仅关闭游戏角落判定。

开发者工具的「显示游戏防误触范围」独立默认关闭。[GameCornerOverlay](<../../app/src/main/java/dev/local/sunwindowdemo/features/gamemode/GameCornerOverlay.kt>)只在当前游戏角落资格有效时绘制两个小型可信、不可触摸且不可聚焦的窗口；与过滤使用相同半径、屏幕坐标和保护区扣除，不创建整屏触摸遮罩。配置读取失败、退出游戏、屏幕关闭、展开助手或关闭显示时移除；绘制失败不改变输入策略，不表示每次触点的即时 WMS 门禁已通过。

每个手指只在自身 DOWN 判定：内起点屏蔽至抬起，外起点进入角落仍放行；半径／资格／租约变化只影响新触点。混合输入用原生 `MotionEvent.split` 保留有效 pointer ID、action 与历史；首个有效手指晚于被拒手指时修正整段可见流的 downTime。系统浮层／键盘／截图／展开助手暂停新角落屏蔽，模块保护触区保持可用。不用外接显示器、鼠标或普通应用 Hook 扩大范围；主机检查不能代替设备游戏多指、系统面板及旋转验收。

## 合并信号图标

Android 17 PixelOS 的「合并信号图标」默认关闭。`WifiSignalVisibility` 预检原生 StatusIconContainer／StatusIconDisplayable 接口，在可见且未被系统屏蔽的 Wi-Fi 图标存在时，仅在本次原生测量／布局期间临时忽略 mobile、stacked_mobile 两个槽位，finally 恢复系统原有集合。Wi-Fi 隐藏、系统已屏蔽 Wi-Fi 或开关关闭时不增加忽略项；设置变更请求原生重新布局，不改变信号等级、订阅和连接状态。

## 独立应用音量

Android 17 dada 的独立应用音量沿用 SystemUI 原生音量面板；媒体／游戏用途，以及未知用途但实际归媒体音量控制的播放器参与识别，排除通话、通知、闹钟、其他用户、系统 UID 和归属不明确的共享 UID。普通播放器沿用独立 VolumeShaper，与小窗静音的 shaper 分开。原音量设置按钮在功能启用时短按展开／收起应用滑杆，关闭时短按走原回调；无系统长按处理且已取得原点击回调时，长按调用同一个原回调。

AAudio 使用系统侧 `AppVolumeHost` 与[共用音量乘子](<../../app/src/main/java/dev/local/sunwindowdemo/adapters/audio/WindowAudioGain.java>)，不依赖小窗总开关或后端所有权。固定广播只接受本用户真实系统 SystemUI UID，核实目标 UID 的唯一包归属、0～100 音量及客户端 Binder 存活；不开放通用音频命令。系统侧串行处理，新播放器从已观察的出生基线继承音量，应用衰减、小窗静音与最新原生通话乘子合成。关闭开关或客户端死亡清除衰减，恢复失败由原工作线程重试，播放器释放后停止；SystemUI 仅在系统侧确认通路就绪后显示 AAudio 滑杆。设置与滑杆仍在 SystemUI 本地保存，不增加应用作用域，不改全局媒体音量。

## 授权与失败

[NavbarProvider](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarProvider.java>)只向自身、系统 UID 1000、实际 SystemUI及已知系统实际 HOME／本用户 UID 返回只读配置；无普通 app Hook。配置线程异步读取，main 发布／重排。读取失败关闭覆盖、重建原生并延迟重试。

[NavbarImeHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/navbar/NavbarImeHost.java>)仅在 system_server 接入原生输入法导航标志。小白条沉浸启用、手势导航、主用户及默认显示器横屏时，清除辅助栏绘制和切换按钮标志，其余位保留；原生 IME 控制器负责移除栏位、caption inset 及额外触摸区域。竖屏、关闭沉浸、几何未知时恢复当次原生标志。旋转／配置变更主动通知现有输入法；Provider 和显示器查询均在 ImfLock 外，原生标志通知在锁内，不直接改输入法窗口或应用内容 Insets。接口与清理路径由 [IME 检查](<../../tests/verify_ime_nav_targets.py>)核验，真机仍需验证悬浮输入及旋转恢复。

[ShadeProvider](<../../app/src/main/java/dev/local/sunwindowdemo/features/shade/ShadeProvider.java>)只给自身／SystemUI完整快照；已认证 Launcher仅获抽屉布尔投影，无远程写入口。双栏／偏移／信号可保最近完整 HostSnapshot并重试，不与导航 fail-close混称。双栏刷新部分失败关闭覆盖并尽力恢复 panel／Compose callback，不保证任意异常零残留。

信号目标必须预解析；安装失败回滚本组，替代 binder 后端也须局部回滚，不能留半组 Hook。弱 Drawable 与订阅观察各有同步，重绘 main执行；关闭恢复记录的原生状态。现有检查不替代真实订阅、当前 UI owner、IME／旋转和关闭恢复的设备验证。

## 亮度、刷新率和配件

- 手动 HBM 与户外刷新率分别使用 [ManualHbmPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/manualhbm/ManualHbmPolicy.java>) 和 [OutdoorRefreshPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/shade/OutdoorRefreshPolicy.java>) 判断条件。显示器实例、原生控制器、投票和刷新回执留 Android 侧。HBM 定时及接收器属于当前显示控制器；停止或换代先撤许可，再清旧资源。户外投票随默认显示器已支持的模式重算；刷新失败撤投影，下一次真实事件继续恢复。显示器实际亮度和刷新率由原生决定。
- 蓝牙可选页脚布局有独立安装组，点击标志只属于当次原生调用栈。配件操作和读回绑定 [BluetoothDevices](<../../app/src/full/java/dev/local/sunwindowdemo/features/bluetooth/BluetoothDevices.java>) 当前连接；同一设备重连后不复用前一连接的电量或模式。

## 负一屏微件

[MinusOneActivity](<../../app/src/full/java/dev/local/sunwindowdemo/features/minusone/MinusOneActivity.java>) 绑定系统选择器返回的组件和资料用户；经过原生绑定或配置后，再核当前 AppWidget ID 与原生提供者。提交合并当时已保存的布局，避免选择器返回时覆盖其他页面已经完成的编辑。取消或失败只释放当前尚未提交的 ID。
