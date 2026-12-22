# 构建与检查

仓库包含一个 Android `app` 模块和十个内部 JVM 库，使用 Kotlin／Java 与 Jetpack Compose Material 3。需要 JDK 17+、Android SDK `android-37.0`、Gradle Wrapper 8.14.4。源码包为 `dev.local.sunwindowdemo`，安装身份为 `dev.nativecomplements.module`；仅构建 `full` 主产品。

在仓库根目录运行相应检查。下例使用 PowerShell；Linux 对应使用 `bash gradlew` 和 `python3`。

```powershell
.\gradlew.bat --no-daemon --console=plain :app:assembleFullRelease
python -X utf8 tests/verify_adaptation_docs.py
python -X utf8 tests/verify_runtime.py
python -X utf8 tests/verify_target.py
python -X utf8 tests/verify_stacked_signal.py
```

按变更选择必要的定向检查。部分接口检查读取仓库内签名快照，另一些需要本地系统归档或固定上游源码；缺少资料按 `SKIP`／不可执行处理。小窗改动使用 [Demo8.2 不可变回归基线](<../testing/demo8.2-baseline.md>)；[设备验收](<../testing/device-acceptance.md>)单独确认实际效果。

## 正式打包

在维护者的正式签名环境运行 `python -X utf8 tests/package_release.py`。脚本使用本地升级签名，核验身份、作用域、宿主入口与 R8 产物，只输出 APK。社区构建使用自己的测试签名，不能覆盖正式签名安装。签名与发布 APK 不提交 Git；版本命名和提交规则见 [AGENTS.md](<../../AGENTS.md>)。

适配新的 Android 发行版从[完整接入合同](<../adaptation/contracts/README.md>)开始，再查[当前架构](<../adaptation/architecture.md>)和[社区协作](<contributing.md>)。
