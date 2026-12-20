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

## 后台管理

- [BackgroundHost](<../../app/src/main/java/dev/local/sunwindowdemo/features/background/BackgroundHost.java>)先验证 AM 连接点；缺失时停止本次工作线程。窗口通过 [BackgroundProtection](<../../contracts/src/main/java/dev/local/sunwindowdemo/contracts/BackgroundProtection.java>)发布可见、交接和前台恢复中的 UID。正常窗和迷你窗可保护同一 UID；一个所有者关闭只撤销自己的请求。播放、GPS 或必要原生信号未知时不准入贴边暂停。后台决策读取已发布的本进程状态，不在 WM 锁内查询 Provider。

- `full` 从既有 system_server 入口安装，主页顶部是后台管理和自启动两个开关，均初始关闭。主用户自行安装且 UID 独占的第三方应用适用。单应用页设置自启动、后台运行和保持运行；高级设置可搜索和配置单个进程。批量冻结／放行也覆盖后续出现的进程；其菜单中的恢复默认只清除冻结／放行覆盖。
- 参考魅族 22 Flyme 12.7.0.0A 的 Cached／UID Idle 分类及 5 秒基础冻结等待。只有已获宿主调度的进程才缩短基础等待；保留原生最早可冻时间、Binder 及 cgroup 执行。UID Idle 扩展仍限已空闲、未绑定且未执行的普通后台服务，仅豁免因 adj 产生的固有 CPU 保护；前台服务、被依赖进程、实际工作、信号不完整均不扩展。执行前重核，不改进程优先级、工作能力或临时解冻期限。兼容的 V2 路径仅在限制档或明确冻结规则使用，只写独占进程 cgroup；失败交回原生，保留旧 STOP 恢复。
- 前台、普通／可见迷你小窗、有效交接、原生活跃工作、播放和 GPS 继续受保护。普通无活跃工作的贴边迷你窗在完成原生暂停后不再单因持有窗口而豁免冻结；恢复展示前重新保护 UID。游戏、活跃音轨、已有有效贴边继续运行能力和未知状态不走这条暂停路径。智能继承档尊重系统长期 Doze 豁免，不写入名单；已识别微信／QQ 消息进程继续保留窄保护。宿主原有组件临时解冻及重新排程不变。
- 自启动参考 [Thanox 后台启动](https://tornaco.github.io/Thanox-Docs/zh/guide/bg_start.html)。仅两个总开关都开启时限制系统自启动；自启动总开关关闭时按 Android 原生规则走，并保留逐应用设置。启用后，只有逐应用保存的布尔 `true` 放行模块的自启动限制。主用户两类原始开机广播逐接收者拦截；实时配置未到时可用已确认模块仍安装的宿主末次配置，完全无配置则保持原生；已启动后的定向补发也保持原生。可核实的系统冷启动也遵守开关：普通 Job、原生普通周期同步、明确标注为后台的普通服务请求，以及普通时间／电源／网络状态广播。系统组件、除下述限制外的账号认证、同步就绪探测及无法区分手动的一次性同步、加急／用户发起的 Job、带临时授权或交互标记的广播、用户小组件和包更新维护广播保持原生。
- 后台管理开启即默认拒绝可确认的后台第三方应用跨应用冷启动，不再读取独立的「限制后台拉起」旧键；目标开启自启动也不放行这类请求。普通服务启动／绑定、清单广播、直接 Provider 获取和直接 Activity 请求均在各自的原生失败处理点决定；不在进程或 zygote 入口一刀切。实时配置未到、目标已运行／待前台或归因不完整，以及可见调用方、用户主动打开／通知、同 UID 和原生关键工作保持原生。首次解锁不扫包启动，LMKD 后不主动复活，仍有需要的服务按原生重启。样本中的私有 FGS 资格、收包解冻、LMKD 压力窗口和贴边息屏临时授权不冒充已对齐。
- 旧「严格／默认」读为智能、旧「系统」读为允许；保留批量、放行、冻结和原有可选保护。原低内存裁切的私有子进程读为冻结，无法确认是子进程的条目和原结束进程规则回到应用档；模块不另跑一套内存回收或主动结束进程。高级里的降低进程回收优先级按进程设置，只修改缓存档内的分值，不等同于免冻或常驻；旧主进程设置只沿用到应用清单声明的默认进程，不扩展到其他进程。
- 后台唤醒锁限制默认覆盖符合条件的第三方应用，开发者工具可关闭总开关或为单个应用调整额度和设置豁免。来自同一应用的部分唤醒锁共用时长额度，重复获取不重置额度。前台、迷你和贴边小窗、通话、媒体播放及 GPS 活跃时暂停限制。额度用尽后沿用 Android 的停用和恢复流程。
- 账号认证的例外限制只在后台管理与自启动总开关都开启、身份及运行信号完整时生效：特征查询的跨应用绑定服从目标自启动设置；后台 token 认证按实际绑定限频；`addAccount`、`addAccountAsUser`、`startAddAccountSession` 在目标关闭自启动、来源后台且跨 UID 时限制实际认证服务绑定。添加账号保留声明需要界面、可见来源、同 UID、受保护目标／工作及最近 10 秒状态切换；未传 Activity 不等于无需登录界面。失败沿用原生 bind 失败、Session 回调并关闭路径，不修改账号库。
- 后台管理启用时自动留存最近 256 条启动判定、账号认证绑定及实际进程启动事件。记录只含时间、类型、结果、调用 UID 及目标包／组件／进程／PID，私有本地保存；从「关于 → 诊断日志」手动导出，不需要 Root 或开启手动录制。仅同线程、同一个 Intent 能关联到账户 Binder 操作时记录原始调用 UID，否则为 `-1`；`ACCOUNT_ADD` 表示添加账号入口，`ACCOUNT_WARM` 表示来源未知且目标未通过完全冷启动检查。诊断本身不改变决策，不保存账号、token 或请求 Bundle。
- `tests/verify_background_targets.py` 核对两套 Android 17 归档的接口及 Binder／进程调用次序。冻结时序、锁屏消息、蓝牙播放、静音导航及贴边小窗恢复需要设备对比。

## 核验边界

复用现有通话、MotionPolicy和 EdgeInputPolicy／Filter定向检查。Telecom私有成员、SensorService命令、输入 split／注入均依赖真实平台；编译及假宿主检查不代表来电、传感器恢复、多指或已有无障碍链已在目标设备验收。传感器命令用户固定 0，不宣称多用户或逐个加速度事件过滤；未知／不完整配置时释放限制，命令超时不等于肯定未生效，须保留已提交跟踪与重试。
