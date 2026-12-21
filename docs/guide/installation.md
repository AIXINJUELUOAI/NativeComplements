# 安装与升级

需要 Root 和兼容 libxposed API 101 的 LSPosed 环境。当前主要针对已核对的 **Android 17 / API 37** 系统接口适配；最低安装版本为 Android 14，实际可用功能取决于系统组件。当前仅维护 `full` 主模块，版本以[构建配置](<../../app/build.gradle.kts>)为准。

1. 安装 APK，在 LSPosed 中启用「类原生补全计划」。
2. 按下表选择作用域。桌面只选择当前实际使用的一项；旧安装使用新增功能前须补勾对应宿主。
3. 自行重启手机后，在模块中按需开启功能。更新模块后也需要重启，让宿主重新加载。

| 作用域 | 用途 |
|---|---|
| `system` | 系统框架 |
| `com.android.systemui` | 系统界面 |
| `com.google.android.apps.nexuslauncher` | Pixel 桌面 |
| `com.android.launcher3` | Launcher3 |
| `com.android.phone` | 仅短信拦截 |
| `com.android.settings` | 仅设置内图标适配 |

桌面接入核实际系统 HOME、同用户 UID 与宿主接口，无需给普通应用逐个添加作用域。升级用相同签名的 APK 覆盖，以保留设置。旧独立小窗包迁回主版见[兼容说明](<../adaptation/standalone-window.md>)。

社区适配包含 [LFRon 的 LOS24 贡献](https://github.com/AIXINJUELUOAI/NativeComplements/pull/4)，具体范围见 [LOS24 接入](<../adaptation/lineageos-24.0.md>)。安装后可查看[功能全览](<features.md>)；问题反馈见[隐私与反馈](<privacy-and-feedback.md>)。
