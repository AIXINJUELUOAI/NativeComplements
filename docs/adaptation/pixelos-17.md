# PixelOS 17 QPR2 接入

## 目标

[PixelOS manifest `9a1763be2da6`](https://github.com/PixelOS-AOSP/android_manifest/tree/9a1763be2da6f2763fefac2f0d6e9d381bedbcb8) 选择 `seventeen-qpr2`、AOSP `android-17.0.0_r2` 和 PixelOS 17.2。Framework／SystemUI 来自 [PixelOS `ec8f3f4e679e`](https://github.com/PixelOS-AOSP/android_frameworks_base/tree/ec8f3f4e679e4c964840182c1c6fa8b83aa8bca6)；开启 GMS 的产品配置从 [Launcher 预置仓库 `a26288c54f8e`](https://gitlab.com/PixelOS-AOSP/proprietary_vendor_pixel_launcher/-/tree/a26288c54f8e2187941b3279d8eda1fe8cf0a542) 选择 Pixel Launcher 907。手机／平板 APK 资源不同，DEX 相同。最终设备的 HOME 仍以系统实际解析结果和本用户 UID 为准。

manifest 中的 [AOSP Launcher3](https://android.googlesource.com/platform/packages/apps/Launcher3/+/91b64952f67240db038e90bfeed2c7e297697d9c) 及其 [iconloader](https://android.googlesource.com/platform/frameworks/libs/systemui/+/0299634ef3abacd2110085a93bbd5ae8752c3950/iconloaderlib/) 按标签对应的源码单独核对。Launcher3 个人抽屉用 `int` 字段和 `LauncherAppState` 的模型 getter；随附 Pixel Launcher 用 `byte` 字段及 `Companion` 入口。两个接入共用分身身份、模型刷新和角标规则。

## 原生路径

| 接入 | 源码和预置包能确认的行为 |
|---|---|
| [应用多开](<contracts/background.md#应用多开>) | QPR2 仍提供 `CLONE`、同一 APK 的逐用户安装、指定用户启动，以及原生卸载后的包事件。在 Pixel Launcher 复用个人抽屉、逐用户包模型刷新和角标层；该版本的原生装载已经跳过没有应用的资料。卸载由桌面把条目真实 `UserHandle` 交给原生安装器，再由受管资料的永久卸载确认和锁内空资料检查收口。 |
| [自启动与划卡](<contracts/background.md>) | Quickstep 仍发出单卡／清空的原生请求。QPR2 在解析具体任务、明确停止及服务清理时携带真实调用者，恢复最近任务在 WM 锁外读盘、锁内合并。适配器在锁内采样当前列表，关联本次任务移除和同用户停止；服务关闭沿原生带调用者的出口。 |
| [窗口与视口](<contracts/window.md>) | 使用返回 `AddWindowResult` 的初次视口接线。普通入口和全屏任务交接用 `ActivityOptions`／`ActivityRecord` 的气泡来源及 TaskView 所有权；不同任务、认证、转场与恢复继续用共用合同。Pixel Launcher 的窗口／Quickstep 入口由随附 DEX 核对。 |
| [系统界面与桌面](<contracts/system-ui.md>) | 横屏双栏可在 Hydrated `ShadeConfigRepository.updateFromResources` 的原生求值中投影，沿配置回调刷新。QS 展开布局仍有亮度／磁贴／媒体三个槽，紧凑布局为磁贴／媒体两个槽。Pixel Launcher 的 Taskbar 刷新、负一屏 overlay 重建均核到了原生调用。 |
| [通信、设置与设备服务](<contracts/interaction.md#来电和短信>) | 来电原生过滤、短信阻止状态和永久删除、Settings 应用详情取图继续使用现有接线。原厂触控、手动 HBM、户外刷新率和配件控制仍依各自的[设备能力](<contracts/device-services.md>)。 |

QPR2 的音量面板 `bind` 源码另有 `shouldAnimateVisibility`；两槽紧凑布局的亮度使用当前原生滑条模型。指纹外观取原生传感器能力和指纹图标绑定。手动 HBM 绑定 `DisplayPowerController` 的直接控制器，从 `HighBrightnessModeState` 读取实际限制；户外刷新率在原生投票时复核默认面板模式及保护。Pixel Launcher 的预置 DEX 只验证桌面与 Quickstep。

## 验证范围

[源码与 DEX 检查](<../../tests/verify_pixelos17.py>)固定 manifest、相关仓库提交和两份 Launcher APK 的摘要，可用 `--manifest`、`--source` 指定浅克隆目录。检查包事件、资料锁、任务与服务出口、SystemUI 求值，并读取原 APK 的真实声明与调用关系。SystemUI／Framework 的发行 DEX、ART Hook 命中及[设备效果](<../testing/device-acceptance.md>)需要分别验证。

`CLONE` 默认共享父用户媒体，MediaProvider 仍按实际调用者 UID 检查图片权限和 AppOps。该源码的 `StorageManagerService` 反向关联仍是一对一，vold 每卷也只记录一个共享挂载路径。资料创建配额不能证明多份同时运行时的媒体访问。应用内相册的选图、原图读取和发送，以及停用、删除一份后的媒体连续性，仍需分别验证。
