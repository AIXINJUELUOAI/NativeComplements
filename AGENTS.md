# NativeComplements

## 产品与代码边界

- 默认简体中文。管理界面使用 Compose Material 3、系统动态颜色与深色模式；共用 SettingsPage 标题栏和安全区，不创建占位功能或重复 Scaffold。
- 产品界面禁止自行添加解释性文案，包括功能原理、行为说明、开关／列表副标题、页脚说明及额外兼容性提示。除非用户明确要求，只保留必要的功能名称、操作入口、实际状态和操作结果／错误反馈；不得以“帮助理解”或“提示用户”为由补回已删除的说明。
- 仅维护 `app` 模块的 `full` 产品。主导航在 [ModuleApp](<app/src/full/java/dev/local/sunwindowdemo/navigation/ModuleApp.kt>)；开发者工具从“关于”连续点击版本号七次后显示。
- 应用 ID `dev.nativecomplements.module`、源码包 `dev.local.sunwindowdemo`、升级签名、签名权限及已有配置键是兼容点，不随意修改。当前宿主协议为 16。
- 静态作用域为 `system`、`com.android.systemui`、`com.google.android.apps.nexuslauncher`、`com.android.launcher3`、`com.android.phone`（仅短信拦截）及 `com.android.settings`（仅设置内图标）。旧安装需在 LSPosed 补勾新增宿主，未勾选时对应功能不生效。桌面只信任已知系统实际 HOME 及本用户真实 UID；包存在或 ROM 名称不授予权限。
- 宿主接入遵循“平台事件输入 → 共用规则／状态 → 平台执行与恢复”。相同 Hook 共用，真正不同的 ABI／安装时机放入对应功能的局部 Access／Targets，不复制整套功能或创建通用 ROM 插件平台。
- 保留 UID、user、display、锁屏、认证、nonce、租约、任务所有权及失败恢复边界。Hook 预检／安装失败保持原生，未知不冒充不支持；安装成功不是设备效果验收。
- 骚扰拦截共用管理入口，来电／短信保留独立开关与配置。短信只在 `com.android.phone` 主进程安装，同线程原生屏蔽状态交由原生路径执行；不写 Telephony 库、不改默认短信应用、不跨消息缓存拒绝。多段／正文未知时关键词及依赖验证码豁免的规则保守放行，记录须确认关联原生永久删除影响行数大于零；新记录默认保存可查看／复制的正文，最多 200 条、每条正文至多 700 个 UTF-16 代码单元且不拆代理对，带截断标志。正文仅来自同消息普通短信的原生组装 PDU，不改变多段判定保守门；随原有本用户 DE 私有记录清空同删，不上传、不进结构化日志、不新增正文 Provider 读取 API。Provider 核本用户真实系统电话 UID，失败不回退常量授权。
- 社区署名仅用于首次一次维护者提示及关于页；无已确认维护者反馈地址时回主项目。不增加逐功能“未适配／未验证”提示，不要求贡献者补测试模板或报告。见[社区协作](<docs/development/contributing.md>)。
- 当前运行合同见[接入索引](<docs/adaptation/README.md>)。旧独立小窗产品已退役，但旧身份、防双接管和恢复迁回兼容不可随资料清理删除；不恢复长侧滑、无障碍按钮或已退役的小窗菜单莫奈入口；遮罩莫奈按用户要求保留独立开关。

## 适配新的 Android 发行版

- 从[完整接入合同](<docs/adaptation/contracts/README.md>)按功能找 EVL 输入和 EXL 输出，核对实际构建、宿主、原生时序和回执。先复用现有接线；真实 ABI 差异只改对应功能的 AD。适配接口是当前源码合同，已有同步方法、Hook 返回和异步执行端口均可直接沿用。
- 每条适用路径都要能提供核实后的事件、兑现原生执行并完成失败／关闭恢复；有差异或缺项逐链记录。构建、接口预检、宿主回调命中和设备效果分别核验。修改事件、执行或恢复边界时更新对应合同，不另建 ROM 插件、测试报告或产品分支。
- 发行版已自行改变功能语义时单独设计对应功能的逻辑，例如[自带小窗的任务所有权与交接](<docs/adaptation/contracts/window.md#发行版自带小窗>)。先定义可核实的所有权、接管、退出和恢复规则，再映射原生接入；其他独立功能继续走原合同。

## 文档目录

- [docs/README.md](<docs/README.md>)是正式文档索引。用户说明放 `docs/guide/`，构建和协作放 `docs/development/`，宿主规则和接入接口放 `docs/adaptation/`，设备验收和回归基线说明放 `docs/testing/`，资源署名与授权声明放 `docs/legal/`。
- 根目录 `README.md` 保留项目导航，`AGENTS.md` 保留工作约定，`LICENSE` 保留许可证入口；随 APK 打包的 `META-INF/LICENSE`／`NOTICE` 和 `baseline/` 的固定归档、摘要及签名快照保留原位。
- 本地计划、讨论、现场记录及参考附件放在 Git 忽略的 `docs/local/`，公开文档不链接本地材料。增删或移动正式文档时，同步更新索引及相关链接，并运行文档检查。

## 构建与检查

- [构建指南](<docs/development/build.md>)：JDK 17+、Android SDK `android-37.0`、Gradle Wrapper 8.14.4。机器路径通过 `JAVA_HOME`、`ANDROID_HOME` 等环境变量配置，不提交本机配置。
- 必要定向：`gradlew.bat --no-daemon --console=plain :app:testFullDebugUnitTest --tests ...`。按风险选择现有检查，不因小改动反复全量回归或堆测试套件。
- Release 版本命名：在 `main` 分支打包时，`versionName` 必须使用无后缀的正式版本号 `0.xx.xx`（如 `0.12.4`）；`test`、`preview` 及其他后缀仅允许用于非 `main` 分支的构建。合并测试分支后，在 `main` 打包前须去除后缀，并保持 `versionCode` 可升级；不得只改 APK 文件名冒充正式版本。
- Release：`gradlew.bat --no-daemon --console=plain :app:assembleFullRelease`；正式签名产物用 [package_release.py](<tests/package_release.py>) 校验身份、9 入口、6 作用域、R8、Direct Boot 及退役边界。本地测试签名不能声称可覆盖正式安装。
- [verify_runtime.py](<tests/verify_runtime.py>)读取不可变 Demo8.2 源码基线并运行主机检查；修改小窗运行文件需更新[差异原因](<tests/runtime-changes.json>)，不改[基线摘要](<baseline/runtime-sha256.json>)隐藏差异。
- [verify_target.py](<tests/verify_target.py>)核对接口快照；[LOS24 合同检查](<tests/verify_lineageos24.py>)等依赖仓库外资料的检查，缺资料应明确 SKIP／不可执行，不记为通过。
- [文档检查](<tests/verify_adaptation_docs.py>)应从 Git 公开文件验证本地链接，不依赖本机忽略的产物和现场材料。可选设备场景见[检查清单](<docs/testing/device-acceptance.md>)；构建、主机检查不代替设备视觉、功耗或恢复验收。

## 协作与仓库卫生

- `main` 是本仓库唯一推送目标。改动完成必要检查和 Review 后直接推送到 `origin/main`，不推送任务、测试、ROM 或其他分支。已合入 `main` 的临时分支及时清理；遗留并行 worktree 不随意删除或新增。
- 团队写入按共享任务划分不重叠范围，集成者统一构建和 Git 操作。保留用户未提交工作，不用全库 `git add -A` 收进他人未完成工作，不 reset、不强推。推送必须核远端回执，正式发布才打版本标签。
- 公开仓库只保留当前源码、构建依赖、必要测试／基线、简明维护合同和授权声明。讨论过程、设备现场、发布草稿、一次性补丁／评审包、实验 Demo 不提交；历史可由 Git 查询，不在文档复制逐轮会话或交付回执。
- `.local/` 内签名和个人资料仅本地；生成物放忽略的 `deliverables/`、`verification/` 或 `build/`。不要提交密钥、设备数据、本机配置、额外源码 ZIP 或逐轮备份。必要基线及第三方依赖不能按通用二进制规则误删。
- 不自动安装、重启、修改设备设置或 LSPosed 数据库。宿主诊断事件遵循内容白名单；用户主动确认后的 Root logcat 录制不按标签过滤，仅本地受限保存并由用户选择导出，不能扩大成 Provider 原文读取或通用 Root 命令入口。不将日志、通知、照片、号码或设备现场写入公开文档。
- 第三方资源与实现来源必须保留实际适用的许可证、NOTICE 和固定来源；用户本地导入的受限素材不能随模块分发。清理文档不能放宽授权或安全边界。
- 官方及第三方适配 ROM、应用等样本的反编译内容仅供研究参考，用于理解功能行为、接口、状态和调用时序。模块功能必须独立实现，不得直接复制、改名搬运或合入反编译代码，不得随模块分发样本中的私有资源或库。参考结论须注明来源，并与项目实现分开记录；反编译产物不得提交到公开仓库。
