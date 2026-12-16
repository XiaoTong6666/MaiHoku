# MaiHoku

MaiHoku 是一个基于 libxposed API 102 的 Android Xposed 模块，目前包含以下功能：

- **MIUI Screen Recorder**：根据设备支持的刷新率启用 120/144 FPS 录屏选项。
- **Termux**：双击终端左侧边缘打开侧边栏。
- **Google Messages / AOSP Messaging**：在原生设置页注入「小米网络短信」入口，支持 SIM 激活、账号验证、联系人在线状态和网络短信收发。Push 前台服务负责连接恢复、消息持久化和回执；宿主适配器复用短信 App 的原生收件、会话和发送状态流程。当前 Push 连接仅支持 SIM 1，不同宿主版本仍需分别验证兼容性。
- **Google One**：扫描订阅优惠、筛选免费首期、缓存已发现的 SKU，并通过 Google Play 结算或管理订阅。
- **Wi-Fi 高级连接**：在 Android Settings 原生 Wi-Fi 连接/修改对话框中选择 WPA2-PSK、WPA3-SAE、WPA2/WPA3 过渡、Open/OWE，并配置 PMF、BSSID、SAE H2E。原生高级选项中的隐藏 SSID、MAC 随机化、IP/DNS、代理和密码及连接/保存流程不变。
- **Telegram**：
  - 自定义 MTProto API identity。
  - 登录 / SMS 兼容处理。
  - 联系人列表显示双向联系人标记。
  - Profile 页面显示用户 ID 与 DC，支持长按复制。
  - 支持普通转发与无来源转发，并记住上次选择。

当前作用域：

```text
com.miui.screenrecorder
com.termux
com.google.android.apps.messaging
com.android.messaging
com.android.mms
com.android.phone
org.telegram.messenger
org.telegram.messenger.web
com.google.android.apps.subscriptions.red
com.android.settings
system
```

## 源码结构

`app/src/main/java/io/github/xiaotong6666/maihoku/` 按功能边界组织源码：

```text
MainHook.kt               # Xposed 入口和目标包路由
MaiHokuLog.kt             # 统一日志
hook/                     # BaseHook、HookRuntime、HookDsl、HookRegistry、dexkit 公共机制
features/
  telegram/               # Telegram Hook、功能逻辑和 translation/
  termux/                 # 双击打开侧边栏
  screenrecorder/         # MIUI 高帧率录屏
  googleone/              # Google One Hook 和查询界面
    catalog/              # SKU 预设、公开记录与候选生成
    query/                # 查询报告与本地命中缓存
    billing/              # 价格、订阅状态与替换策略
  wifi/                   # Settings 原生 Wi-Fi 高级连接
    core/                 # 原生配置读取与显式字段修改
    policy/               # 安全策略、身份与提交验证
    service/              # system_server 生命周期及 Wi-Fi APEX Hook
    host/common/          # Settings 通用入口、符号、控件和提交保护
    host/aosp/            # AOSP / LineageOS 原生界面
    host/miui/            # MIUI / HyperOS 原生界面与 MIUIX 动画
  mimessage/
    core/                 # 核心服务和运行状态
    account/              # SIM 身份、激活、Passport、Mixin
    transport/            # Xiaomi Push、Slim、XML、编解码
    presence/             # 联系人解析和在线状态
    message/              # 收发、持久化、回执
    ipc/                  # 跨 UID 通信和身份校验
    host/common/          # 短信宿主通用桥接和设置
    host/aosp/            # AOSP Messaging 适配
    host/google/          # Google Messages 适配
    telephony/            # 特权电话进程 Hook
    ui/                   # 激活、CAPTCHA 和资源帮助类
```

## Google One 优惠查询与订阅

**Play 缓存诊断不使用 Root**：在 LSPosed 中为 MaiHoku 启用 Google Play 商店 com.android.vending 作用域，重新启动商店后，通过 MaiHoku 的「通过Play进程读取订阅缓存（IPC，无Root）」按钮查询。模块 scope.list 已包含 Play 商店。Play 宿主进程通过 Android SQLiteDatabase 只读访问自身 library.db，并通过受 UID 校验的 IPC 返回脱敏字段。不复制数据库、不调用 su 或 CLI sqlite3，且不修改商店的数据库或 WAL。不提供 Root 备用路径。

在 **Xposed 管理器**中为 MaiHoku 勾选 Google One（`com.google.android.apps.subscriptions.red`）作为作用域，重启 Google One 后，点击应用内的「查询优惠」入口。通过 Google Play Billing 直接查询订阅商品与优惠，无需 Frida 或电脑端脚本。

- **多种查询方式**：内置 22 个常用 SKU（包含 Pro 试用候选），支持输入指定 SKU、查询付费折扣预设，以及扫描 GitHub 公开记录和 2026 年 12 月研究归档中整理的商品。也可选择免费试用、折扣价或全部候选，一次启动后自动分批查询，无需手动逐页输入。
- **自动扫描**：显示已查询的 SKU、返回商品数与 Offer 数；支持随时停止。查询采用有限并发，遇到临时错误会重试并降低并发，已取得的结果仍可通过报告查看。候选 SKU 只是待查询的名称，不代表商品一定存在。
- **优惠筛选与详情**：按免费首期、付费首期、商品 ID 或研究产品系列筛选，支持按 Play 实际返回的币种分组。每个 Offer 都可查看 SKU 来源、Play 商品名、Base Plan、Offer ID、各计费阶段的价格、币种和周期，以及免费期结束后的续费价格。使用 Billing 9.1.0 的商品查询状态辅助解释未获取商品，历史候选仍不代表当前账号可订阅。
- **本地命中缓存**：保留曾查询成功的 SKU、Offer 数量及首期免费／付费分类，支持筛选、搜索、逐项或批量重新查询、清空缓存。缓存仅作历史参考，不保存购买 Token 或 Offer Token，也不会替代结算前的实时查询。
- **订阅与结算**：选择优惠后可打开 Google Play 官方结算页。在「更多订阅操作」中支持同 SKU 恢复订阅、五种购买级替换模式、实验性的 CHARGE_FULL_PRICE（5）时长叠加，以及 Billing 9.1.0 的单商品订单商品级替换。打开结算前重新核对优惠和旧订单，不保证旧试用时长能够叠加。
- **多商品实验**：自定义组合可从查询返回的 Offer 中选取 2～5 个不同订阅商品，对照完整计费阶段并检查共同续费周期。研究归档的 MegaCart 另保留 safe / 全量两套候选规则，Pro + Ultra Stack 则按固定 Pro 试用候选、15/18 个月排除及 Ultra 末尾追加规则生成组合。所有组合在打开收银台前都会重新查询并核对条款；仅当没有当前有效 Google One 订阅时才允许手动打开官方 Play 多商品结算。
- **订单事件核验**：本地记录结算响应码、购买回调和后续订阅查询结果，供排查秒退款与订单消失。
- **跨扫描对照**：新增最近两次完整、无失败批次的 SKU/Offer 条件差异对照，保留最多 512 个返回 Offer 的商品摘要。
- **价格与兼容性诊断**：报价详情补充有限付费阶段的算术合计，明确不代表实际应付金额；可在 Google One 或 Play 诊断页查看 Play Store 版本、Billing 9.1.0 的实时功能支持状态。Play 决定实际税费、折算与续费日期。
- **购买状态事件链**：结算启动、购买回调、恢复前台、5 秒与 30 秒后的订阅复查分别记录 request、耗时和客户端状态（含待处理、取消、断连、API 失败、已购买但未经服务端验证）；不同 SKU 的购买事件分别记录。
- **跨重启订单观察**：保存不含购买 Token、订单号和账号信息的商品/状态快照，用于观察新增、消失或续订状态变化。
- **订阅状态与诊断**：只读查看当前订阅商品、订单状态、自动续订和确认情况，并比较前后两次查询的变化；提供每批响应、失败或未返回商品等统计，可复制或分享不含敏感 Token 的 JSON 报告。

- **跨应用 Play 诊断**：新增独立诊断页和自愿开启的无障碍观察服务，仅记录 Play 结算状态及金额候选，不采集完整界面文本或密码。辅助点击默认关闭，需每次分别授权并在 Play 收银台主动点击 MaiHoku 按钮才会执行一次操作。
- **网络与订单诊断**：可只读分析 Play 本地订阅缓存、查看地区及网络线索、打开官方账号地区与 VPN 设置。不修改全局代理、不强制停止其他应用。
- **多商品与 Plan A**：可对研究包的三阶段 Plan A 逐阶段选择有效 Offer、明确确认后打开官方结算，旧商品必须全部显式保留、替换或移除。

所有购买都需要用户在 Google Play 确认。能查询到优惠不代表账号一定符合领取条件；实际费用、续费时间与订阅资格由 Google Play 显示。

## Telegram API identity

在项目根目录的 `local.properties` 中配置：

```properties
telegram.api_id=<api-id>
telegram.api_hash=<api-hash>
```

两项必须同时提供。未配置时模块仍可正常构建，但 API identity override 默认关闭。

这些值会被编译进 APK，请不要把它们当作秘密存储。

## Telegram 配置

Telegram 功能通过 libxposed remote preferences 读取配置：

| Key | 默认值 | 说明 |
| --- | --- | --- |
| `identity.enabled` | 自动 | 启用 API identity override |
| `identity.api_id` | 构建配置 | API ID |
| `identity.api_hash` | 构建配置 | API Hash |
| `sms.profile_enabled` | `true` | 登录 / SMS 兼容 |
| `ui.mutual_contact_enabled` | `true` | 双向联系人标记 |
| `ui.profile_identity_enabled` | `true` | Profile ID / DC |
| `forward.source_free_enabled` | `true` | 无来源转发 |

无来源转发复用 Telegram 原有转发流程，仅切换 `forwardFromMyName`，不会绕过禁止转发或内容保护限制。

## Wi-Fi 高级连接

在 Xposed 管理器勾选 `com.android.settings` 和 `system`，重启设备。在系统 Wi-Fi 连接、添加或修改网络界面展开「MaiHoku · Wi-Fi 高级连接」。支持 AOSP / LineageOS 的原生布局和 MIUI / HyperOS 的 MIUIX 控件，未识别到兼容界面时不注入。

- **配置**：选择系统默认、WPA2-PSK、WPA3-SAE、WPA2/WPA3 过渡、开放或 OWE，以及 PMF、BSSID、SAE H2E-only。密码沿用系统输入框，必要时提供补充输入框。仅覆盖显式修改的字段，不改变原生 IP/DNS、代理、隐藏网络、MAC 随机化或计费设置。
- **保存与策略**：使用原生 WifiManager 保存/连接接口；保存后按完整网络身份验证安全类型及明确修改的 PMF、H2E、BSSID。仅验证成功后提交策略，失败时提示。策略使用版本化身份哈希，不保存密码、不依赖跨重启的 networkId。设置进程内按请求代次丢弃过期回调；临时策略限定当前启动且有效期为 20 秒。成功修改身份或忘记网络后，清理不再使用的旧策略键。
- **自动升级**：`system` 作用域按已验证签名或 DexKit 指纹识别 Wi-Fi APEX 服务，针对单个 WPA2/Open 网络抑制自动 SAE/OWE 升级，不全局关闭 WPA3。仅勾选 Settings 不保证长期锁定。对于已有 PSK/SAE 配置，部分 ROM 会保留合并后的旧安全类型；保存成功不等于切换成功，MaiHoku 会验证实际配置而不直接修改 WifiConfigStore。
- **兼容性**：实际支持情况取决于 ROM、无线驱动及接入点，配置保存成功不代表连接成功。

## 构建

```bash
./gradlew assembleRelease
```

输出：

```text
app/build/outputs/apk/release/
```

构建环境：

- Compile SDK 36
- Min SDK 26
- Java 17
- libxposed API 102

## 小米网络短信

在 Xposed 管理器中启用短信宿主，以及用于提供特权 SIM 身份的系统电话 / MIUI 短信作用域，重启对应进程后进入短信 App 设置中的「小米网络短信」。首次激活需要确认发送运营商短信；后续可独立刷新网络短信凭据，无需重复发送激活短信。

SIM 激活账号、Mixin 凭据和 Passport 验证状态保存在 MaiHoku UID 的私有 SharedPreferences 中，不使用应用层加密或 Android Keystore。短信宿主通过账号桥获取状态和操作结果，不接收账号密钥。模块不新增短信 App 或桌面入口，也不修改系统 APK。

Google Messages 与 AOSP/Lineage Messaging 使用各自的 DexKit 适配器。原生收件流程分别复用 Google 的 SmsReceivePipeline 与 AOSP 的 ReceiveSmsMessageAction；宿主升级后需要重新校验符号匹配和运行时兼容性。

## CI

- 推送到 `main`：自动构建并更新 `nightly` Release。
- 推送 tag：发布对应正式 Release。
- 推送到 `main` 且构建、`nightly` 发布成功后：将同一份正式 APK 同步到 [Xposed Module Repository](https://github.com/Xposed-Modules-Repo/io.github.xiaotong6666.maihoku)，版本标签为 `VersionCode-VersionName`。
- 修改 `README*.md`：自动同步至 Xposed 模块仓库；`SUMMARY`、`SCOPE` 和 `SOURCE_URL` 等元数据由模块仓库独立维护。

# Credits

[EzXHelper](https://github.com/KyuubiRan/EzXHelper)  
[DexKit](https://github.com/LuckyPray/DexKit)  
[libxposed API](https://github.com/libxposed/api)  

**Pro 研究归档原生替代**：Google One 结果页可按归档规则筛选首期免费、去重、按时长排序并排除 15/18 个月试用；推荐 Pro 试用组合仍以 5 项只读预览和逐阶段手动结算为主。归档 Pro + Ultra Stack 使用固定的 17 个 Pro 候选并把 Ultra 放在最后，MegaCart 则保留 safe / 全量两种目录选择。Plan A 按阶段重新查询 Offer、记录非敏感状态并在返回后重新核验购买结果。Play 诊断页提供原生环境检查，不调用 `su`、ADB 或 Frida。

**ZIP 原版功能参考（2026-12-06）**：Google One 的 SKU 扫描、优惠查询、订阅状态、Plan A、Pro 试用与 Ultra 组合规则参考三份研究归档，并采用 Android Billing API 实现。

Google One 内嵌菜单把历史扫描向量合并为功能分类：公开记录、研究归档基础、免费试用、折扣与促销、AI Pro / Ultra / 大容量以及全部候选。底层仍保留原归档的候选顺序和矩阵生成规则，不再把迁移前的脚本名暴露为第二套扫描器。ArchiveSkuProfileGoldenTest 使用直接从原始归档计算出的候选数量和有序 SHA-256 金样本，对 10 组历史向量执行回归核对。

Play 页面观察补充折算摘要（金额候选、天数、抵扣天数、日期、周期价格）及升级报价结果分类。ArchivedUpgradeProbeTest、ArchivedTrialPolicyTest、ArchivedMultiItemPlannersTest、GoogleOneArchiveBundlePlannerTest 等纯逻辑测试核对页面分类、15/18 个月排除、试用排序、MegaCart 目录及 Pro + Ultra 组合规划。Plan A 对前后商品、订单确认及旧 Purchase Token 的 SHA-256 摘要执行交叉核对。

当前订阅页补充只读来源诊断：分别展示 Play Billing 返回、Play 本地缓存和 Google One 可见方案线索；任何单一本地缓存或页面文本都不会被当作服务端权益证明。另有「方案与权益只读核验」汇总最近观察到的方案、存储与福利页面线索。

### Google One 升级收银台探针

在 Xposed 的 Google One 作用域中启用 MaiHoku，重启 Google One 后打开「查询优惠 → 升级收银台探针（30个SKU）」。流程先查询已有的有效订阅，再按原归档顺序逐一查询 30 个候选 SKU，选取 Play 返回的第一个 Offer，默认使用 CHARGE_FULL_PRICE (5)，也可选择其他兼容替换模式。使用当前订阅的原始 Purchase Token 仅在内存中构造官方 SubscriptionUpdateParams；本地只保存 Token 的 SHA-256 摘要，用来检查多次探针是否针对同一旧订阅。若 Play Billing 没有返回可用旧 Token，只能说明当前查询拿不到升级来源，不能据此断言订阅来自网页、运营商或促销。

每次打开官方 Play 收银台查看报价，按返回键回 Google One 后记录 PULLED、REFUSED、NOPROD、NOOFFER、NOLAUNCH、SILENT、ERROR 等结果，再选择下一 SKU。若启用 MaiHoku 的 Play 收银台无障碍观察服务，可以由模块读取经过脱敏的价格、日期和页面状态；否则无法验证收银台页面的实际显示。结果保存在 Google One 本地，可继续上次探针、重置或复制兼容结果映射的 JSON（包含失败返回码，不含账号和购买 Token）。

当前只保留逐项手动模式：打开一次官方报价页，用户自行返回 Google One，再记录本项并选择下一 SKU。无障碍观察服务只用于读取脱敏的报价/日期/页面状态，不自动点击购买或认证。每次探针有独立 ID，跨进程结果必须与该 ID 对应；离线测试覆盖 SKU 数量、持久化、唯一 ID、结果隔离、页面分类和 IPC，真实升级是否可用仍取决于 Play 返回的旧 Purchase Token 和官方收银台。
