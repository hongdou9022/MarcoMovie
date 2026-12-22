# Android TV 账号与订阅交接设计

> **CT-10、CT-11**　[确认稿](cloudtv-review.html)优先。账号导航适配方向键。可播放卡进入解析和播放状态，顶部显示标题、集数与实测规格，底栏可选集、换线和设置。解析失败提供重试或换源，不能卡在海报中间页。

## 目标和范围

对应 CT-01、CT-02、CT-03、CT-04、CT-08、CT-09。TV 仅使用当前 CloudTV 网站账号发布的订阅。首次登录必须联网，成功获取并校验订阅后保存在本机。已有同账号有效副本时，网络不可达仍可浏览和使用其线路。退出、换号或明确撤销后停止该会话使用。旧手工订阅和原始配置原样保留，TV 业务入口不再读取它们。设备类别固定为 android_tv，保留原包名、签名、更新通道、遥控和播放器。

本文是交接设计，实施进度以 [平台矩阵](../platform-matrix.md) 和 [变更记录](../change-log.md) 为准。所有代码改动限 android-tv/，按需维护 docs/client-upgrade/，不得同步手机端代码。

## 现状和需要改动的位置

下列 Java 文件位于 android-tv/src/main/java/com/pilipala/marcomovie/。

| 位置 | 当前路径 | 实施要求 |
|---|---|---|
| MainActivity | 启动读取 config.json、origin、TvMultiSourceStore，调用 SourcePicker.applyEdits；chooseOrImport、importDialog、onActivityResult 可进入导入；applyMultiSourceEffectiveBuild 可直接替换 config | 建立仅由 CloudTvTvStation 当前账号快照构造的运行时 config。启动恢复会话后优先加载同账号缓存。没有合法缓存显示登录或重试页。禁止旧配置回退、旧选择键恢复和异步旧任务写回。旧文件留存。 |
| TvV17WelcomeHomeScreen.show | 欢迎页导入我的配置、添加新源、管理订阅 | 替换为登录 CloudTV、刷新网站订阅、查看账号。无账号或无线路时仍能进入账号页。 |
| SettingsScreen.show 和另一组设置导航 | settings-import、settings-source-manager、settings-live-import、远程配置入口；settings-cloudtv-account 已有 | 两套入口都核查。隐藏导入、旧订阅管理、直播导入、远程配置；保留账号、设备、同步、配对及普通播放设置。 |
| SourcePicker | showManageSubscriptions、showSavedConfigs、showWarehouses、showUnified 及按钮添加/更新，缓存和预热 | 隐藏旧导入和仓库入口，选择器仅展示当前账号托管站点。改造列表、分组、默认选择、缓存预热，禁止旧本地覆写及删除操作修改托管目录。 |
| SourceController | addressImportDialog、fetchAndMergeImportSpecs、saveConfig、mergeOrSaveConfig、showLiveImportDialog、onActivityResult | 在 UI 和写入边界阻止旧订阅导入、地址刷新和文件选择结果；保留受控的托管解析与引擎调用。检查直接调用、旧返回结果及后台任务。 |
| TvLocalSourceImporter、LocalConfigBrowser、PhoneConfigDialog | 文件、扫码、二维码上传服务与本地包 | 关闭配置导入入口和启动路径。拒绝配置文件导入；本地视频文件播放作为独立功能保留，不能借此加载订阅。 |
| TvRemoteConfigDialog、TvRemoteConfigServer、TvLanConfigBridge、ConfigTransferServer | 局域网配置控制台、import 请求、临时传输和代理 | 不启动能写入或导入订阅的服务，关闭已运行监听并撤销临时授权；服务端处理入口同时拒绝配置写入。保留独立的遥控、接播和局域网播放控制，不能借其导入订阅。 |
| TvMediaLibraryPicker、LiveController、TvV17LiveScreen、TvV17WelcomeHomeScreen | 媒体库和直播入口，部分可进入订阅管理或直播导入 | 保留独立本地媒体播放。隐藏本地或非网站订阅、直播源配置入口。网站将点播与直播分别放在 sites 和 lives 中。parses 仍为空，保留旧直播配置但不启用。Emby/AList 独立账号数据与订阅分开，禁止混入托管站点。 |
| CloudTvTvStation、CloudTvSnapshot、CloudTvManagedSites、CloudTvTvReceiver | 已有登录、令牌刷新、原子缓存、托管来源身份、配对与接播 | 扩展为启动可恢复的唯一订阅数据源。保持服务地址和账号 ID 分区，保留来源身份，所有入口遵循会话代次校验。 |
| CloudTvTvPreferences、CloudTvDanmuPrefs | 当前偏好快照及服务端同步 | 按下文处理首次登录、字段差异、离线修改、冲突与换号。 |

## 数据流和状态

1. 首次启动没有有效会话时显示登录入口。登录输入 HTTPS 根地址、账号、密码，调用 auth/login，持久化安装标识、设备类型及加密令牌。不能将密码写入日志。登录成功后并行逻辑上独立调度订阅和设置，任一失败可单独重试。
2. 以服务地址和用户 ID 的散列定位 noBackupFilesDir/cloudtv-tv 下的 AtomicFile。冷启动先恢复该账号缓存，校验 JSON、唯一 ct_ key、ETag、正整数版本和可解析站点。没有合法副本时显示无订阅，不能读取旧 config.json。
3. 登录、回前台、手动刷新及定期前台检查调用 me/subscription/config，带该账号的 If-None-Match。200 先完整校验、解析并原子写盘，再将快照发布给主线程。304 仅接受匹配的缓存和响应版本，版本可能降低。合法空 sites 只清理点播，若 lives 非空则保留直播入口。503 或普通断网保留最近有效快照并显示缓存时间、离线状态。离线不设过期上限。损坏响应不能覆盖旧副本。
4. 主线程以账号代次和快照版本确认结果仍有效，更新 config、站点选择和首页、搜索、详情的缓存。选择仅从当前快照解析；清除失效选择，保持网站顺序。清理 SourcePicker、GlobalSearchScreen、HomeScreen 中可能混入旧源的缓存。播放期间可保留已授权播放会话，换号和明确撤销时停止托管播放及领取。
5. 401 尝试串行刷新一次。刷新明确返回 401/403 或已确认会话失效时清除该会话、该账号托管缓存和待同步偏好，关闭旧托管页面及接播轮询，返回登录。配置单项 403 仅锁定订阅，按[账号设计](account.md)复核身份。网络超时、DNS 失败不视为撤销。无法联网时不能即时获知远端撤销，恢复网络后首次校验立即执行撤销处理。
6. 每次登录和退出递增会话代次。后台响应、UI 回调、播放器选择、搜索、接播都核对账号与代次；切换到 B 后 A 的迟到结果不得更新内存或写入 B。主动退出有待同步设置时显示同步后退出、放弃未同步并退出、取消。同步失败保留选择；退出调用 auth/logout，离线时也清本地令牌和本会话数据。只清 CloudTV 数据，旧本地资料、历史收藏保留。

## 账号和设备交互

入口统一进入 CloudTvTvReceiver.show 对应账号页。遥控器可用方向键、确认键和返回键完成登录、刷新、设备列表、配对、处理冲突和退出。密码使用遮蔽输入，网络请求期间禁用重复提交，失败后保留重试入口。

设备列表调用 GET me/devices，用登录返回的 deviceId 标记当前设备。显示设备类型、最近登记时间、撤销状态，选中后确认 DELETE me/devices/:id。撤销当前设备后清本会话并回登录，撤销其他设备刷新列表。403/404 后重新获取状态。Web 撤销后在线设备在下一次受保护请求或前台检查时停用。设备撤销不会删除账号的同类型偏好档案。保留原配对码、确认拒绝、解绑和接播流程，清除失效配对与轮询。

## 设置同步与冲突

现有 CloudTvTvPreferences 已覆盖倍速、片头片尾、字幕大小、弹幕开关、播放器内核和硬解。逐项核对 CloudTvDanmuPrefs 与实际 TV 设置控件，建立字段映射表并记录转换范围。theme、resume、HDR、remoteNavigation 等只有能准确映射现有控件时才同步；未支持字段保留服务端值，不以默认值覆盖。手势不适用于 TV。凭据、路径、原始配置、历史、收藏和私密空间留在本地。

- 登录后 POST me/settings/bootstrap，首次类型由服务端复制首端便携字段，后续读取本类型档案。使用服务端 revision 与 If-Match PATCH。
- 按账号、设备类型保存上次成功应用的本机值、远端值、远端版本和待上传字段。第一次登录先采用服务端该类型设置，避免把上一个账号的同步值上传。切换账号时恢复本地偏好基线或隔离的账号偏好视图，确保首次初始化使用原本地偏好。
- 本地设置变化立即应用，离线累积按字段的变更。恢复网络读取远端，与上次成功远端值比较。不同字段合并，同字段同值视为完成，同字段不同值进入冲突。412 重读并重新比较，有限重试。失败保留待同步状态。
- 冲突页逐字段展示本机与服务器值，用户选择保留本机或采用服务器，可取消并保留待处理项。按选中字段提交，成功后更新基线，避免整份覆盖。退出时按上文提供三种选择。明确撤销时丢弃该会话待同步值。
- 应用设置前核对账号代次、隐私状态和当前 prefs 引用。偏好失败不能阻止订阅下载与本地播放。

## 分步实施及验收

1. 先建立会话代次、设备列表和退出状态机。测试 A/B 切换、并发 401、设备撤销、网络超时以及迟到回调。
2. 接入启动缓存与首页数据源，屏蔽导入入口及写入边界。预置旧 config.json、多源、直播与局域网请求，确认旧数据文件保留且不进入主页。逐项检查 TV 设置、欢迎页、选择器、扫码、文件选择回调和 LAN 控制台。
3. 覆盖 200、304 版本下降、503、断网重启、坏 JSON、重复 key、合法空目录和权限拒绝。验证离线无时间上限，重连后以服务端发布结果替换缓存。
4. 完成设置字段映射、离线变更和冲突 UI。测试跨类型首次复制、同类两台电视不同字段合并、同字段冲突、退出三选项和撤销清理。
5. 新增 android-tv/tests 下独立账号、订阅和设置测试，保留 run_cloudtv_snapshot_checks.py、run_cloud_sync_checks.py、run_direct_cms_import_checks.py、run_danmu_checks.py 回归。运行 python -X utf8 scripts/build_android_tv.py，核验原签名、32 位 ABI 和更新通道。使用兼容 TV 设备按遥控器完整验证登录、冷启动、断网、重连、撤销、搜索、选集、播放和拒绝接播。编译与设备验收分别记录。

## 项目档案维护

每完成一项同步更新 [需求](../requirements.md) CT-01、CT-02、CT-03、CT-04、CT-08、CT-09，[平台矩阵](../platform-matrix.md)、[验收用例](../acceptance-tests.md) 和 [变更记录](../change-log.md)。记录文件、行为、验证命令、结果、设备证据与未验项。接口改变时更新 [接口档案](../api-contract.md)。不得提交账号密码、令牌、安装标识或真实订阅地址。实施者应记录涉及的设置映射及兼容行为，真实设备通过后才能标记设备通过。

### CT-02 / CT-03 / CT-09：运行目录改接网站发布（2026-12-19）

手机/平板：MainActivity 和 MobileWebsiteSources 以当前账号本地 AtomicFile 取代旧文件、多仓恢复；MobileRootShell 在普通首页选择网站线路。TV：MainActivity、TvWebsiteSources 和 CloudTvTvStation 从本机已验证快照进入正常首页，不等网站网络请求。新快照先校验、解析、落盘再发布；ETag 不匹配的 304 仅重取一次；配置 403 持久停用该资源。原配置保留，不随登录导入。两端 SourceController、SourcePicker、ConfigTransferServer 截断旧导入/切换，TV 额外关闭远程订阅写入。设置同步和目录更新使用独立工作线程，保留原配对及接播接口。

已分端运行 tests/run_cloudtv_snapshot_checks.py（各 30/30）及 tests/run_direct_cms_import_checks.py（原解析器各 50/50）；这些不证明手机、平板或 TV 全入口、网络、UI、首帧或原生安装通过。上述项目逐端待验，需继续验证备份/局域网/旧布局、异步代次及设备行为。未修改 Worker 接口。

### CT-01/02/03/04/08/09 · 交互与旧路径复核（2026-12-19）

手机/平板仍使用原首页、选源、搜索、详情和播放器；设置「片源与直播 → 网站账号与设备 / 选择网站线路 / 获取最新线路」，登录后进入同一入口。走查发现旧新手引导、直播空态和底栏长按仍有“导入”，已移除或换成账号入口。TV 用平台原生弹窗、返回键和焦点，设备撤销与冲突选择默认可取消。网站订阅不经 WebDAV、备份或局域网导入激活，无关的 WebDAV 进度/收藏、字幕、本地播放、网盘仍由原模块负责。旧手工资料不删除。网站订阅历史与收藏使用含 owner 的键；无法证明归属的旧 ct_ 不会冒充另一账号，后台旧代次不能继续调用原接口。缓存/网站账号为准，前台开放的媒体线路下架时关闭它，普通刷新不打断仍有效的播放。

实施模块：两端独立 MainActivity、SourceController、*WebsiteSources、CloudTvManagedSites、PlaybackController、*ScopedLibrary、CloudSyncDialog；移动 OnboardingScreen、MobileRootShell、MobileLivePage；TV TvLanConfigBridge、ConfigTransferServer、SettingsScreen。TV 旧用例曾要求有效局域网文件能导入，与 CT-09 冲突；保留原输入矩阵，改断言为“405 且导入回调零次”，仍测试过期、来源、数目、非订阅同步和直播输入。

验证：两个独立新建的 MuMu Android 15 实例已安装该阶段移动 APK 并冷启动分别展示实际首页，原有实例未被覆盖。隔离 HTTPS 故障测试调用真实生产会话/快照逻辑：手机、平板、TV 各通过 28 项（后续新增收藏断言另见最终记录），TV 输入回归 65 项、真实本地 Worker 95 项。JVM 替身只承载 Android 框架 API，不是实机、系统密钥或跨机播放证明。TV 缺少批准的可读原始构建资源；指定 HTTPS 测试站、多设备真实账号流仍未验收。

### 2026-12-19：CT-01/02/03/04/08/09 模拟器实测修正

手机/平板进行真实触控时发现，现有插件弹窗保护会把原生网站账号对话框当作插件窗口收起。移动端 MobileWebsiteDialog 与 TV 独立的 TvWebsiteDialog 只标记应用自建的账号、设备、选源、设置和接播弹窗，不改变第三方插件防护。更新两端 tests/run_cloudtv_dialog_ownership_checks.py（检查生产入口与原有识别规则）。具体构建、截图、不同端别的实测与待验状态以[分端实施与实测交付报告](../android-delivery-2026-12-19.md)为准。

### CT-03/09：最后一次用户入口复查

移动海报详情没有可播来源时不再提示“添加订阅资源”，而是未登录点入原生账号窗、已登录刷新网站线路。TV 远程控制台即使被独立启动，也不再提供多仓、编辑线路、导入或恢复的页面与数据；旧写入不调度到委托；独立显示/缓存策略、弹幕和节目单等非订阅设置保留。同一回环测试逐项验证旧动作不可生效并验证独立缓存清理仍有效，未删除原测试输入。见最终交付报告的证据与限制。

TV 直播额外验证：现有 R5 遥控/弹窗回归从真实直播选择器发现有历史直播源时仍能打开手工编辑。TvV17LiveScreen 移除此入口，TvLiveSourceManager 在旧回调边界拒绝编辑/清空；保留原数据，网站源开关与直播收藏不受影响。R5 回环/界面测试验证不可写且历史不丢，171 项通过。

CT-08/09 归档与详情项（本轮最终）：海报选源及搜索不枚举或预取旧副仓。两工程运行时统一使用不可读取与改写历史订阅的 ConfigLibrary.forWebsiteClient；测试预置两份原始历史配置，断言枚举为空、读取/写入/删除均被拒绝，之后两份原文仍逐字节一致。手机和 TV 各自执行 run_config_library_checks.py 与生产调用位置扫描。


### AL14 / 同一会话的自然完播
TV：界面本地秒数可以到片尾，云端不能因为先进入完播阈值、随后收到最终帧回调而再写一次完播。只去重同一集、版本、播放会话、绑定和来源修订、时长不变的无用户意图事件。拖动、重播、接管及显式换源使用原审查路径。实际验收必须观察上集完播次数和下集真实正进度，不能用两次界面截图或 JVM 通过代替。


### AL14 / 精确清除选中的版本与单集
旧原生队列查找和提交 `progress.clear` 均写死 main。两端现按用户确认时的账号水位、主体、剪辑版和规范集定位；不一致、不明或已争议的来源保留数据并要求重选。有效的 library-only 记录须与本账号投影的主体一致。全站数据库与正式用户数据没有做清除。协议不变。

### AL14 日期阶段／实物与阻塞
本轮最终断点（非最终验收）：日期版手机 0.7.35(135) 正式脚本及独立 v1/v2/v3、CRC、zipalign、双 ABI 核验均过，SHA 607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f。TV 日期版未产出：在 JBR 21 和 Microsoft JDK 21、BT35/36 上见宿主进程原生异常，最后为 D8 的 JVM 原生访问异常。现存 dist/ TV 是较早 0.7.26(138) 候选 2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d，不是日期版。没有降低校验或安装到个人应用。 最后整阶段 S1 本地；S2/S3 功能与四维归属、S4 恢复、S5 灰度预算、S6 均未完成。不能把宿主不稳解释成业务崩溃。恢复入口：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`；在稳定构建环境下一条实际开发命令：`python -X utf8 scripts/build_android_tv.py`。
