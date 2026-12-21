# 通话、传感器与边缘触控接入边界

通话、传感器和输入过滤各自保留原生锁、调用顺序及失败路径；值规则不接收 Telecom／WM／输入对象，不以 ROM 名替代预检或权限。

## 通话拦截

- [CallBlockingRules](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/callblocking/CallBlockingRules.java>)保持号码匹配、SIM 规则优先级、陌生人豁免；`Repeats.observe(subscriptionId, number, elapsed)`只持有订阅／规范号码／时间，三分钟、512 键有界内存历史，不接收 Telecom 对象。
- [CallBlockingModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/callblocking/CallBlockingModule.java>)在 `CallsManager.onCallFilteringComplete(Call, CallFilteringResult, boolean)`读取原生结果；只在原生允许时评估，沿原调用顺序排除非来电、自管、紧急、ECBM、相关属性、终态、其他用户。实际 `PhoneAccount` 必须具有 SIM 能力，经 registrar 的 subscription 再查槽位，未知／权限失败放行；不轮询猜 SIM、不担任默认电话角色。
- 同一 Call 重复回调缓存在 Module 的 `WeakHashMap`，保留原 `equals/hashCode` 弱键语义与锁内“查缓存 → 更新纯历史 → 存结果”原子性，不擅自改成引用比较。规则拒绝历史记录仍在原生执行成功返回后去重、异步写入。
- Telecom 反射签名全部先解析，安装失败卸载已装 Hook；原生拒绝／ignore 结果不改。Builder、Binder identity、PhoneAccount、联系人权限／65 秒缓存、后台 Provider I/O 留适配侧；`finally` 恢复 Binder identity。未知联系人状态仅使陌生规则放行，显式规则仍优先。
- [CallBlockingProvider](<../../app/src/main/java/dev/local/sunwindowdemo/features/callblocking/CallBlockingProvider.java>)保持 system／管理器 UID、联系人权限校验；[Store](<../../app/src/main/java/dev/local/sunwindowdemo/features/callblocking/CallBlockingStore.java>)保留设备保护偏好、200 条本地记录与有界字段。未迁移磁盘格式，不记录异常消息中的号码。

## 短信拦截

- [SmsBlockingRules](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/smsblocking/SmsBlockingRules.java>)只接收卡槽、发送方、正文与规则值：号码沿用电话规则的 +86 归一化，字母服务号按大写通配，关键词大小写不敏感、去控制字符，验证码豁免需同时命中标记词与 4–8 位数字。规则不持有 `SmsMessage`／tracker 对象。
- [SmsBlockingModule](<../../app/src/main/java/dev/local/sunwindowdemo/features/smsblocking/SmsBlockingModule.java>)仅在 `com.android.phone` 主进程装配：`processMessagePart` 取事实并写调用线程 `ThreadLocal`，`BlockChecker.getBlockStatus` 读回并返回原生屏蔽状态。执行与清理全部交给原生 `processMessagePart`（永久删 raw 行、不投递广播），模块不写 Telephony 数据库、不接管默认短信应用。拒绝决定只存在于本次调用线程，不按发送方／reference number 跨短信缓存。多段或解码未知时不使用片段正文命中关键词；启用验证码豁免时，正文未知的陌生规则保守放行。记录须关联确切 handler／tracker 的原生永久删除，且实际影响行数大于零；未确认的异步过滤不记为已拦截。
- 判定路径只做内存规则与一次订阅→槽位查询；Provider、联系人和记录写入都在 worker。Provider 只接受自身、system 与本用户实际系统电话包 UID，电话包解析失败不回退常量 UID，联系人快照仍由持 `READ_CONTACTS` 的模块进程生成（≤4000），缺失／过期只放开陌生规则。`Binder.clearCallingIdentity` 均 `finally` 恢复，异常只记类型与位置，不含号码或正文。
- 新记录默认保存可查看／复制的正文，无额外开关。[Store](<../../app/src/main/java/dev/local/sunwindowdemo/features/smsblocking/SmsBlockingStore.java>)沿用本用户 DE 私有偏好，最多 200 条，每条正文至多 700 个 UTF-16 代码单元且不截断代理对，带 `body_truncated` 标志；旧记录、解码失败或正文未知显示“未记录到正文”。清空记录同时删除正文；不上传、不进模块结构化日志，不新增 Provider 正文读取 API。
- 正文只从本次 `filterSms` 的原生组装 `byte[][] pdus` 取得，要求精确 handler／tracker 及普通短信 `destPort=-1`。它只补充同条已确认记录，不改变多段拦截规则，也不绕过同步原生永久删除影响行数大于零的确认门；异步未确认过滤不伪记正文或拦截成功。
- 作用域因此新增 `com.android.phone`：这是承载该功能所必需的宿主，不是给普通应用放权；未补勾时仅本功能不生效。

## 加速度传感器控制

- [MotionPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/motion/MotionPolicy.java>)承载 UID／PID 前台七秒窗口、到期及 ALLOW/FIRST_SCREEN/ALWAYS 状态；UID 排除／shared UID 最强规则位于 `targets(List<App>, fallback, overrides)`。`App`只含 UID、包名、persistent 值，`Targets`为不可变规则和命令目标映射；排除低 UID、持久系统包、模块、SystemUI 与已知桌面包，保留枚举顺序下最后非 ALLOW 包作为命令目标。
- [MotionAccess](<../../app/src/main/java/dev/local/sunwindowdemo/features/motion/MotionAccess.java>)仍在 `ActivityRecord.setState(State, String)`原执行之后，确认 RESUMED 且 focused 才向 worker 投递 UID／PID／elapsed；PM 包枚举、Package UID 再验证、配置读取与 Hook ABI 属平台。禁用／配置错误释放、已下发命令跟踪及重试、五秒失败重试、到期调度不变。
- [SensorCommand](<../../app/src/main/java/dev/local/sunwindowdemo/features/motion/SensorCommand.java>)保持 SensorService Binder shellCommand、1500ms 完成等待、结果校验、权限 identity 恢复；不是生成 shell 进程。Provider 权限、设备保护偏好、原 schema 与状态上报不改。

## 边缘防误触

- [EdgeInputPolicy](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/edgetouch/EdgeInputPolicy.java>)不再导入 MotionEvent/InputDevice，只接收 stream 键、Action、全部指针 mask、变更指针 bit 和按下时 finger／坐标事实。每指 DOWN 决定整条流；POINTER_UP 先计算本事件 accepted mask 再清抬起位，UP/CANCEL 释放流。区域关闭不截断已经抑制的指针。
- [EdgeInputFilter](<../../app/src/main/java/dev/local/sunwindowdemo/features/edgetouch/EdgeInputFilter.java>)保留原生事实采样及 source／display 短路：非默认显示器或非 touchscreen 直接返回全部指针，不触碰纯状态；仅 DOWN/POINTER_DOWN 读取 tool，只有 finger 才取坐标。设备与显示器组成原 stream 键，不模拟事件。
- 精确 ABI 仍为 InputManagerService `start`／`setInputFilter(IInputFilter)`／`filterInputEvent(InputEvent,int)`，原 native `setInputFilterEnabled`／`injectInputEvent` 与 MotionEvent.split。全收保留原 proceed；全拒回收原事件；部分通过沿现有 accessibility filter 或按 FILTERED flags 原生重注入，原锁、回收及失败永久旁路顺序不改。安装失败卸载已装 Hook，不抹掉已有无障碍过滤器。
- [EdgeTouchHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/edgetouch/EdgeTouchHost.java>)保留 SystemUI UID 认证区域广播、三秒租约／透明窗口回退、锁屏／IME／系统面板保护与 `close` 清理；[EdgeTouchGeometry](<../../feature-runtime/src/main/java/dev/local/sunwindowdemo/features/edgetouch/EdgeTouchGeometry.java>)本来就是纯坐标规则，未重复提取。Provider 与边界数组验证仍在原信任边界。
- 原厂模式由管理器先只读核实小米 15 的触控服务，再由用户启用。管理器使用自身已授予的 root 权限下发或清除竖屏下半段的条件抑制规则。SystemUI 仅发送经 UID 核验的同步请求，不携带 root 命令或触控参数。原厂模式接管期间暂停固定禁触区，清除失败时保留待清理状态。

## 实验性暗处暂停息屏显示

- 开发者工具提供默认关闭的暗处暂停开关与 0–5 lux 暗阈值；[DarkAodPolicy](<../../feature-core/src/main/java/dev/local/sunwindowdemo/feature/internal/DarkAodPolicy.java>)仅处理暗 10 秒／亮 2 秒防抖和亮阈值滞回，不持有 Android 对象。
- [配置桥接](<../../app/src/main/java/dev/local/sunwindowdemo/features/darkaod/DarkAodProvider.java>)仅允许本应用与同用户真实系统 SystemUI UID 读取设备保护快照；配置变更通过 ContentObserver 传递，不修改系统 AOD 开关。
- SystemUI 宿主仅介入普通默认显示器 AOD，会话结束撤销传感器与延迟回调；依赖唤醒型环境光与有效原生 proximity。黑暗与遮挡各自保留原因，恢复仅释放本功能拥有的暂停；未知 proximity 不冒充远离。通知 pulse、认证、终态、DOCKED／MINMODE 不套用普通暂停规则。实际真熄屏、休眠唤醒与功耗仍需设备验收。
- 原生距离传感器发布新状态后重新检查恢复条件。亮度已恢复且距离状态从未知或遮挡变为明确远离时，可以释放模块自己的暂停。

## 自启动管理

- [BackgroundHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundHost.java>)先验证 AM 连接点；缺失时停止本次工作线程。窗口通过 [BackgroundProtection](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/BackgroundProtection.java>)发布可见、交接和前台恢复中的 UID。正常窗和迷你窗可保护同一 UID；一个所有者关闭只撤销自己的请求。播放、GPS 或必要原生信号未知时不准入贴边暂停。后台决策读取已发布的本进程状态，不在 WM 锁内查询 Provider。

- `full` 从既有 system_server 入口安装。「应用自启动管理」按用户和包名保存自启动、关联启动共用的开关。管理器显示自己的用户，以及 Android 确认归它所有的分身资料；其他独立用户在各自安装的管理器中设置。过滤系统、更新过的系统应用、持久应用、共享 UID 和模块自身。本用户 `autostart:true` 升级后继续有效；已核实可接管的应用默认关闭。分身设置按本机用户序列号保存，不随旧备份键迁移。
- 一个规则决定目标是否应当继续运行。EVL 交给规则的输入仅包含核实后的应用、事件、配置和停止状态；OOM、冻结、服务、调度、网络和电源策略的实现手段均在 Android 适配层。
- 开启项使用原生开机记录、Job、同步、闹钟和已核实的服务请求。适配器按目标投影 `Allow background usage` 的服务准入和后台服务清理、待机、Job 和闹钟额度、Doze／省电停 Job、冻结、例行缓存及同 UID 子进程回收、后台 CPU 用量清理、部分唤醒锁与省电网络规则。系统设置保留原值；组件权限、用户隔离、Direct Boot、应用请求的触发条件、真实网络和正常设备资源调度仍由原生判断。开关不会创建新工作。
- 关闭项在确认自主启动或静默唤醒的新执行入口统一按解析后的目标应用开关拒绝，不按应用包名制定规则。已有进程、同包子进程和系统转发不能单独证明是交互或普通通信。支付、登录、分享、通知等当次交互沿用原生处理。手动打开后按 Home、切换应用或锁屏不触发模块清理，现有进程和工作继续由原生 `Allow background usage` 等设置管理。
- LineageOS 24.0 的 [NFC 宿主](https://github.com/LineageOS/android_packages_modules_Nfc/blob/d242f590ed98cad862fb88b063bb91b58e2a2266/NfcNci/src/com/android/nfc/cardemulation/HostEmulationManager.java)在切换默认钱包和碰卡时可发出相同的 HCE 绑定。现有系统框架作用域保留这条原生绑定，诊断标记为 `NFC_HCE`。钱包后台另行安装 Provider 或启动服务时按各自入口判定。
- 当前选中的受管输入法按实际服务所属用户允许自启动，界面显示实际状态，开关仍保存用户设置。宿主核对系统选择的组件、输入法服务权限和安装身份；切换后原输入法恢复按其开关处理。资料继承父用户输入法设置不会豁免资料中的同包应用。豁免不写入备份，仍尊重明确停止和 Thanox 让权。
- 单划和清空最近任务要求真实 HOME、原生最近任务身份和明确的卡片所属用户、包及 UID。开启时持续保护已运行的主进程、同 UID 子进程和服务，不依赖是否有卡片或当下是否有任务。关闭时，原生移除事务确认用户实际划掉一张卡片即停止该用户的整包；清空按用户和安装身份去重。系统裁剪、自行结束页面和单纯无卡片均不触发整包停止。设置强停、任务管理器停止和受支持的系统管理命令按实际用户、包、组件或进程保存停止。
- `system_server` 核可验证的用户安装与设备级已发布的 Thanox Binder，后续由安装变化、服务发布与 Binder 死亡更新。确认激活即撤销自启动准入、保活、后台限制豁免与划卡停止，并把已开开关写回关闭、置灰。解除冲突后各配置所有者确认清理及读回后再接管。仅安装或证据未知时可保存设置。宿主使用用户生命周期、配置通知、Provider 发布、包与原生执行事件更新状态，无定时重读或退后台杀进程检查。
- 小窗可见与交接保护继续使用独立租约。贴边暂停要求播放、GPS 等信号已知且没有有效后台工作；游戏、活跃音轨和开启贴边继续运行的窗口沿用各自保护。旧 STOP 标记仍可恢复。
- 后台唤醒锁限制默认覆盖符合条件的第三方应用，开发者工具可关闭总开关或为单个应用调整额度和设置豁免。来自同一应用的部分唤醒锁共用时长额度，重复获取不重置额度。前台、迷你和贴边小窗、通话、媒体播放及 GPS 活跃时暂停限制。额度用尽后沿用 Android 的停用和恢复流程。
- 通知访问重新建立监听连接时按目标开关判定。Android 账户认证在 `AccountManagerService.Session` 本次解析真实认证器的结果处判定，连已有进程和已有 Binder 的新会话也适用；关闭项走原生绑定失败、错误回调及会话清理。应用自行发起的厂商认证服务绑定走通用服务准入，以真实调用进程和解析后的服务为准。同次可见前台的登录／添加账号、当前可见应用的本包认证和系统账户界面走原生。无法关联本次原生账号调用时按未知来源保留原生；系统 UID、`AccountAuthenticator` 声明或请求里的 UI 标志均不能单独证明交互。
- 配件设备管理器因 BLE 在场、蓝牙连接、自动重连或附带次服务而新建绑定，按解析后的目标应用开关判定，主服务也适用。同一原生连接上的设备回调及 `ActionRequest` 核实的实际配件操作继续走原生；需要新建连接的操作仍尊重明确停止。判定随本次 connector job 交给实际派发线程，拒绝的 job 走原生失败完成，设备关联、系统观察和以后的真实操作仍可使用。
- 宿主接管后由目标用户的配置管理器留存最近 256 条启动判定、通知访问／账号认证绑定及实际进程启动事件。记录只含时间、类型、结果、调用 UID 及目标包／组件／进程／PID，私有本地保存；从「关于 → 诊断日志」手动导出。无权管理的其他用户不共享记录或其调用 UID；账号调用也须核原生会话与同线程请求相符。不可确认的调用 UID 为 `-1`，不保存账号、token 或请求 Bundle。
- [LineageOS 24.0 启动和后台限制入口](<lineageos-24.0.md#启动和后台限制入口>)列出固定源码核实的派发、准入及保活范围。[源码检查](<../../tests/verify_lineageos24.py>)与[Android 17 归档检查](<../../tests/verify_background_targets.py>)核对成员和失败路径。锁屏工作、同 PID 保活、真实交互及 Thanox 共存另做设备验收。

## 核验边界

复用现有通话、MotionPolicy和 EdgeInputPolicy／Filter定向检查。Telecom私有成员、SensorService命令、输入 split／注入均依赖真实平台；编译及假宿主检查不代表来电、传感器恢复、多指或已有无障碍链已在目标设备验收。传感器命令用户固定 0，不宣称多用户或逐个加速度事件过滤；未知／不完整配置时释放限制，命令超时不等于肯定未生效，须保留已提交跟踪与重试。
