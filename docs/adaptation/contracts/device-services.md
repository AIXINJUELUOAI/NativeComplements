# 音频、配件、显示和管理器适配接口

[完整接入合同](<README.md>) · [外观与设备行为](<../appearance-boundary.md>) · [共享配置与诊断](<../shared-boundary.md>)

**已有资格门：** 应用音量与手动 HBM 有 API 37／`dada` 的宿主和管理页条件；媒体静音磁贴与户外刷新率使用 `PixelOsShade.supports`，户外设置还核 `OutdoorRefreshSettings.supportedDevice`。接入新目标需按真实播放器、系统控件或显示控制器能力更新这些局部入口及对应设置／磁贴。硬件保护、实际读回与身份门随合同保留。

## 音频与蓝牙

| 接入项 | EVL：目标事实与现有接口 | EXL：实际端口、读回与撤销 |
|---|---|---|
| 播放器出生、外部乘子及释放 | [WindowAudioGain](<../../../app/src/main/java/dev/local/sunwindowdemo/adapters/audio/WindowAudioGain.java>) 必须观察实际播放器出生及用途、UID、实例代次、原生 IPlayer 乘子与释放。向 [PlayerGain.external(value, GainPort)](<../../../audio-runtime/src/main/java/dev/local/sunwindowdemo/audio/runtime/PlayerGain.java>) 交当前原生基准，`release()` 只处理原实例。 | 经 `GainPort.run(volume)` 在同一实例串行写入，成功才提交基准或需求。未见出生不猜基准，通话等原生乘子保留；ID／UID 被复用不用旧恢复值。 |
| 窗口静音与应用音量 | [PlaybackPorts](<../../../app/src/main/java/dev/local/sunwindowdemo/adapters/audio/PlaybackPorts.java>) 是 Android 侧窄端口：`Mute.onWindowPlayer/windowPlayer` 与 `Volume.onAppPlayer/appPlayer/clientUid/isAAudio`；[AppVolumeHost](<../../../app/src/full/java/dev/local/sunwindowdemo/features/appvolume/AppVolumeHost.java>) 接经 UID、唯一应用归属、活客户端核实的 `AppLevels.update(uid, pkg, level)`；`WindowAudio` 发布各窗静音。 | 普通播放器用彼此独立的 VolumeShaper；AAudio 共用 `PlayerGain.mute/gain` 合成最新原生乘子、静音与 0–1 应用倍率。退出最后需求或 Binder 死亡释放观察并恢复实际乘子；原实例释放后停止重试。媒体／游戏及确归媒体流的用途参与；通话、闹钟、通知的原生行为独立。 |
| 原生音量面板、百分比和媒体音量磁贴 | [MediaVolumeModule](<../../../app/src/full/java/dev/local/sunwindowdemo/features/appvolume/MediaVolumeModule.java>)／[MediaPlayers](<../../../app/src/full/java/dev/local/sunwindowdemo/features/appvolume/MediaPlayers.java>) 取原生可见对话框、调节流、音量状态、合格的当前播放器和原按钮回调。`QsMediaVolumeTile.onStartListening/onClick` 取固定音量、`STREAM_MUSIC` 的 min/max/当前值。 | 面板在 SystemUI main 挂应用滑杆和百分比，关闭恢复原按钮；系统侧实际就绪才显示对应 AAudio 能力。只有[媒体静音磁贴](<../../../app/src/main/java/dev/local/sunwindowdemo/features/shade/QsMediaVolumeTile.java>)本次点击直接改媒体流为最小／设定音量，再按真实读回刷新磁贴；它与每应用增益无关。 |
| 已连接蓝牙耳机接管媒体 | [BluetoothHeadsetVolume](<../../../app/src/main/java/dev/local/sunwindowdemo/features/suggestions/runtime/BluetoothHeadsetVolume.java>) 观察真实设备新增／移除、当前媒体路由和该代次是否已处理、媒体量与 limit 设置。 | 当前连接实际接管时仅应用起始上限一次，以原生读回确定是否降低，用本次结果展示建议。仍可手动调节；失联或换路由清当前状态。 |
| 蓝牙面板、页脚和配件操作 | [BluetoothCenter](<../../../app/src/full/java/dev/local/sunwindowdemo/features/bluetooth/BluetoothCenter.java>)／[BluetoothDevices](<../../../app/src/full/java/dev/local/sunwindowdemo/features/bluetooth/BluetoothDevices.java>) 取当前已配对且连接的设备实例、连接代次、原生路由和已核能力；[BluetoothFooterAccess](<../../../app/src/full/java/dev/local/sunwindowdemo/features/bluetooth/BluetoothFooterAccess.java>) 核实页脚点击／布局 owner。 | `BluetoothDevices.connect/refresh` 发布当前连接，[EarbudControl.request](<../../../app/src/full/java/dev/local/sunwindowdemo/features/bluetooth/EarbudControl.java>) 只在已核支持的协议端口读电量、读或切换降噪等模式，靠设备反馈确认命令效果；超时、失联和旧连接结果分开，释放 socket／监听。页脚或配件能力缺失时各自保留原生路径。 |

## Doze、亮度和刷新率

| 接入项 | EVL：目标事实与现有接口 | EXL：实际端口、读回与撤销 |
|---|---|---|
| 暗处暂停 AOD | [DarkAodHost](<../../../app/src/main/java/dev/local/sunwindowdemo/features/darkaod/DarkAodHost.java>) 核确切 Doze session、默认显示器、系统省电和用户资格、普通 AOD／pulse／认证／终态、光照与 `Boolean near`（远离／接近／未知）。[DarkAodRuntime](<../../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/darkaod/DarkAodRuntime.java>) `configure(enabled, low, high)`、`sample(lux)`、`reset()`、`pause/restore`。 | 注入实际 `DeadlinePort.schedule`、elapsed 时钟和 `invalidate` 重验。暗 10 秒、亮 2 秒；在原 Doze 状态转换确认本方拥有暂停，明确远离才恢复普通 AOD，其他所有者及 pulse／认证／DOCKED／MINMODE 走原生。会话结束撤监听和截止点；设闹钟不代表已暂停。 |
| 息屏壁纸（管理器） | [AodWallpaperControl.read(Context)](<../../../app/src/full/java/dev/local/sunwindowdemo/navigation/AodWallpaperControl.kt>) 读本用户确切资源能力和 native 壁纸设置，用户明确触发才变更。 | `set(Context, enabled)` 串行操作本功能已有授权范围，读回 `State(capability, wallpaper)`；部分失败或未知不能报成功。只管本资源与壁纸设置，不改变系统 AOD 总开关或 Doze 暂停。 |
| 手动峰值亮度磁贴 | [HbmTileService](<../../../app/src/full/java/dev/local/sunwindowdemo/features/manualhbm/HbmTileService.java>) 发用户选择、[ManualHbmModule](<../../../app/src/full/java/dev/local/sunwindowdemo/features/manualhbm/ManualHbmModule.java>) 绑定实际 DisplayPowerController、手动／自动亮度、native 资格、亮屏、耗电、热限制及电量。`ManualHbmPolicy.availability/active` 使用真实事实和 elapsed。 | 请求本 DisplaySession 的有限手动准入（最长 10 分钟），用 `updateHbmMode`／`sendUpdatePowerState` 原生重算；磁贴回报实际资格和会话，亮度由系统决定。息屏、保护、切换 controller／禁用或到期撤销该许可，保留自动 HBM 与原热保护。 |
| 户外 120Hz | [OutdoorRefreshModule](<../../../app/src/main/java/dev/local/sunwindowdemo/features/shade/OutdoorRefreshModule.java>) 采默认显示器 mode、亮屏、手动／亮度百分比／照度、当前自有 vote；[OutdoorRefreshPolicy.vote](<../../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/shade/OutdoorRefreshPolicy.java>) 处理单位与滞回。 | 通过目标 DisplayModeDirector 替换这个 owner 的投票；释放或刷新失败沿原生重算，不改全局默认模式。实际面板模式另证，投票成功本身不表示运行在 120Hz。 |
| 视频悬浮窗高刷 | [FloatingCallRefresh](<../../../app/src/full/java/dev/local/sunwindowdemo/features/callrefresh/FloatingCallRefresh.java>)、[FloatingCallRefreshPolicy.possibleVote/adjust](<../../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/callrefresh/FloatingCallRefreshPolicy.java>) 核实际窗口、明确的包级限幅来源和窗口显式请求。 | 同栈只解除已核实的包级限幅，保留其他 vote、窗口显式刷新率及热保护。关闭按原生窗口／显示更新恢复；和户外模式分别核验。 |

## 设置、诊断和管理器操作

这组按现有 Android 管理能力接线；如果 Provider、存储与界面所用的原生 API 可直接复用，只需核目标的生命周期及读者身份。

| 接入项 | EVL：事实与现有接口 | EXL：实际端口与结果 |
|---|---|---|
| 设置、启动期与备份 | [HostSnapshot.open/read/cached](<../../../app/src/main/java/dev/local/sunwindowdemo/core/HostSnapshot.java>) 领受已认证的首次加载、配置变化、包／宿主代次、完整快照，`Result(config, live, report, summary)` 区分实时／缓存。`ModuleIdentity` 保留旧键、签名权限和 Direct Boot 兼容。 | 按功能在 owner 线程发布最新完整快照；导航失联恢复原生，自启动需实时，其他策略见各页。[SettingsBackup.export/read/parse/restore](<../../../app/src/main/java/dev/local/sunwindowdemo/core/backup/SettingsBackup.java>) 在管理器授权的文件选择下工作，验证并恢复现有 schema，完整提交才通知各宿主。不能借备份改写权限、作用域、原生设置或恢复记录。 |
| 结构化诊断 | [Diagnostics.event(Context, source, event, exception)](<../../../app/src/main/java/dev/local/sunwindowdemo/features/diagnostics/Diagnostics.java>) 与 [DiagnosticsEvents](<../../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/diagnostics/DiagnosticsEvents.java>) 只接白名单及当前会话，`Worker.after(delayMs, action)`、`Destination.observe/recording/send` 注入串行合批、回报和有界失联处理。 | [DiagnosticsProvider](<../../../app/src/main/java/dev/local/sunwindowdemo/features/diagnostics/DiagnosticsProvider.java>) 根据真实本用户 Binder UID 认证来源，批次整体验证。宿主只可上报固定值；采集开关、原文导出与清空留管理器。自启动的通道另外按 `BackgroundLaunchLog` 白名单记录执行与实际 PID。 |
| 主动系统日志与宿主重启 | [DiagnosticsStore](<../../../app/src/main/java/dev/local/sunwindowdemo/features/diagnostics/DiagnosticsStore.java>)、[DiagnosticsCapture](<../../../app/src/main/java/dev/local/sunwindowdemo/features/diagnostics/DiagnosticsCapture.java>) 和 [HostRestartActions](<../../../app/src/main/java/dev/local/sunwindowdemo/home/HostRestartActions.kt>) 取明确用户确认、真实 Root 授权和所选宿主身份。 | [DiagnosticsRecordingService](<../../../app/src/main/java/dev/local/sunwindowdemo/features/diagnostics/DiagnosticsRecordingService.java>) 只持有当前录制、原生读取和用户选择位置的本地导出；中断、权限、截断及停止分开回报。宿主只按管理器选定且已核身份的目标操作，不开放通用长驻 Root／原始日志 Provider 接口。 |

**验收要点：** 核同一播放器或配件切换／断开后不使用旧读回；启闭与宿主失联后恢复实际音量、亮度资格或投票。AOD 另验普通暂停、接近未知及原生脉冲功能；功耗、面板实际亮度／Hz 和蓝牙模式须设备读回。配置和诊断只在相应进程与授权内生效。
