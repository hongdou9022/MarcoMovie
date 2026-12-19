# 客户端验收用例

> 新增 [WS-T01～WS-T15](web-sync/verification.md)，全部待实施验证。关闭同步的真实设备行为另行验收。旧阶段本地数据限制仍用于 settings-v1 回归。

本阶段以[分端验收与交付记录](design/verification.md)为准。以下保留通用回归。

使用隔离环境、合成账号 A/B 和允许使用的素材。A 有多个站点，B 发布有效空目录。准备一条同键手工源。结果按手机、平板、TV 分开记录版本、设备、时间、命令和脱敏证据。不要提交密码、令牌、安装标识或真实源地址。

| 用例 | 操作 | 预期 |
|---|---|---|
| CT-01-A | 登录 A，访问令牌过期时并发刷新、回前台，再由 Web 撤销设备 | 只轮换一次，明确失效后停用旧页面，不继续浏览旧缓存 |
| CT-01-B / CT-08 | A 登录并播放，断网退出，切换 B，再进出隐私空间并导出 | B 不见 A 的目录和待发设置。敏感数据不进导出。旧手工文件保留但不可激活，历史、收藏和 WebDAV 无关功能保留 |
| CT-02-A | 有效配置 → 同 ETag 的 304，版本 19 → 3 → 4，重启读取 | 复用正文，保留响应版本。无旧副本或 ETag 不匹配时拒绝 304 |
| CT-02-B | 依次模拟 503、损坏 JSON、重复键、缺头、空 sites | 错误不覆盖旧副本，合法空配置仅清本账号托管目录。无缓存时提示稍后重试 |
| CT-02-C | 断网浏览，随后恢复；破坏本地缓存再联网；单独模拟 401/403 | 断网标注缓存时间，旧版无时间显示本地缓存。损坏时全量拉取。明确拒绝访问时不回退 |
| CT-03 | 发布改名、排序、禁用父源，手工同键源并存。触摸或遥控搜索、选第三集、退出重启 | 顺序与 Web 预览一致，改名保持身份，禁用父源后子线路消失，手工源不可激活，首帧与进度可核对 |
| CT-04 | 手机 1.25 倍首登，TV 首次登录后改成 1.5，手机再改 1.75，平板首次登录。另模拟同类型并发写 | TV 保留 1.5，平板复制 1.75。同字段冲突需选择，不同字段合并。无跨端解码器覆盖 |
| CT-05 | 同账号输码、异账号输码、过期、拒绝、确认、解绑 | 仅同账号有效票据经电视确认后可用，解绑后不可发送 |
| CT-06 | 第三集约 95 秒发送，电视分别选择拒绝和接受。再测重复投递、重名、下架、后台 | 拒绝不断播，接受准确定位，首帧才报 played。重投不重复播放，歧义不误播，后台不抢占 |
| CT-07 | 登录、刷新、切集，分别使用默认及手填弹幕服务 | 无已移除的 Web 弹幕请求，本机配置生效，失败不打断正片 |
| CT-09 | 升级留有手工源的旧安装，遍历 UI、文件、备份和远程写入，再断网站并冷启动 | 所有导入入口不可用，旧源不激活，只显示该账号已下发的缓存 |

## 复跑入口

- web 目录执行 `npm test` 和 `npm run test:browser`。后者包含类型检查、Vue 构建、Worker 集成和 Edge 浏览器测试。
- 分别执行 `python -X utf8 android-mobile/tests/run_cloudtv_snapshot_checks.py`、`python -X utf8 android-tv/tests/run_cloudtv_snapshot_checks.py`。使用各端 tests/lib/json-20240303.jar 及 web/contracts/fixtures。由本端 tests/run_checks.py 准备 JSON 测试依赖。
- 两个 tests 目录分别运行 run_cloud_sync_checks.py、run_direct_cms_import_checks.py、run_danmu_checks.py。它们验证原有同步、CMS 和弹幕行为，不覆盖 CloudTV 登录或真机播放。
- 完整包按根目录 AGENTS.md 的独立脚本构建、验签。真机测试单独留证，TV 必须匹配 armeabi-v7a。

### CT-01 / CT-08 · Android 登录与设备第一批（2026-12-19）

手机/平板 `CloudTvSession`、`MobileCloudDevices`；TV `CloudTvTvStation`、`TvCloudDevices`：登录保存服务器 deviceId；旧会话先调用 `GET /me` 核验身份再允许设备操作；设备页显示本机、最近登记及撤销状态，默认取消的二次确认，提交结果不确定时重读列表。普通断网不作鉴权失效；令牌轮换分代防止回写，退出先本地失效。网页接口不变。两端独立运行 `python -X utf8 android-mobile/tests/run_cloudtv_account_checks.py` 和 `python -X utf8 android-tv/tests/run_cloudtv_account_checks.py`，规范化、非法端口、路径、用户信息等各 13/13。手机、平板与 TV 的真实设备撤销、生命周期和换号仍待验证。

### CT-02 / CT-03 / CT-09：运行目录改接网站发布（2026-12-19）

手机/平板：MainActivity 和 MobileWebsiteSources 以当前账号本地 AtomicFile 取代旧文件、多仓恢复；MobileRootShell 在普通首页选择网站线路。TV：MainActivity、TvWebsiteSources 和 CloudTvTvStation 从本机已验证快照进入正常首页，不等网站网络请求。新快照先校验、解析、落盘再发布；ETag 不匹配的 304 仅重取一次；配置 403 持久停用该资源。原配置保留，不随登录导入。两端 SourceController、SourcePicker、ConfigTransferServer 截断旧导入/切换，TV 额外关闭远程订阅写入。设置同步和目录更新使用独立工作线程，保留原配对及接播接口。

已分端运行 tests/run_cloudtv_snapshot_checks.py（各 30/30）及 tests/run_direct_cms_import_checks.py（原解析器各 50/50）；这些不证明手机、平板或 TV 全入口、网络、UI、首帧或原生安装通过。上述项目逐端待验，需继续验证备份/局域网/旧布局、异步代次及设备行为。未修改 Worker 接口。

### CT-04 / CT-08：字段级同步实施记录（2026-12-19）

手机、平板使用 MobileAccountSettings / MobilePreferenceQueue，TV 独立使用 TvAccountSettings / TvPreferenceQueue。本阶段替换整份偏好覆盖，以网站、用户及 clientKind 隔离待提交状态；首次按契约初始化/继承之后独立，持久保存 remote 基线与逐字段本地编辑序号。不支持的字段不作默认补写。412 重新取值，分字段合并；同字段有冲突进入选择框，可保留本机或采用网站，取消保留队列。设置与目录使用独立任务。退出存在待同步项时需明确选择；离线不能声称同步成功。手机/平板触控、TV 遥控器采用各自设置页，TV 弹窗默认取消优先。无修改服务端协议。

两端分别执行 `python -X utf8 android-{mobile,tv}/tests/run_cloudtv_field_checks.py`，生产队列算法各 17/17。覆盖离线编辑、同值、并发不同字段/同字段、选择过期、撤销及序列化；不等于已通过真实账号跨端验收。真机、多设备授权与端到端回归另列。

### CT-01/02/03/04/08/09 · 交互与旧路径复核（2026-12-19）

手机/平板仍使用原首页、选源、搜索、详情和播放器；设置「片源与直播 → 网站账号与设备 / 选择网站线路 / 获取最新线路」，登录后进入同一入口。走查发现旧新手引导、直播空态和底栏长按仍有“导入”，已移除或换成账号入口。TV 用平台原生弹窗、返回键和焦点，设备撤销与冲突选择默认可取消。网站订阅不经 WebDAV、备份或局域网导入激活，无关的 WebDAV 进度/收藏、字幕、本地播放、网盘仍由原模块负责。旧手工资料不删除。网站订阅历史与收藏使用含 owner 的键；无法证明归属的旧 ct_ 不会冒充另一账号，后台旧代次不能继续调用原接口。缓存/网站账号为准，前台开放的媒体线路下架时关闭它，普通刷新不打断仍有效的播放。

实施模块：两端独立 MainActivity、SourceController、*WebsiteSources、CloudTvManagedSites、PlaybackController、*ScopedLibrary、CloudSyncDialog；移动 OnboardingScreen、MobileRootShell、MobileLivePage；TV TvLanConfigBridge、ConfigTransferServer、SettingsScreen。TV 旧用例曾要求有效局域网文件能导入，与 CT-09 冲突；保留原输入矩阵，改断言为“405 且导入回调零次”，仍测试过期、来源、数目、非订阅同步和直播输入。

验证：两个独立新建的 MuMu Android 15 实例已安装该阶段移动 APK 并冷启动分别展示实际首页，原有实例未被覆盖。隔离 HTTPS 故障测试调用真实生产会话/快照逻辑：手机、平板、TV 各通过 28 项（后续新增收藏断言另见最终记录），TV 输入回归 65 项、真实本地 Worker 95 项。JVM 替身只承载 Android 框架 API，不是实机、系统密钥或跨机播放证明。TV 缺少批准的可读原始构建资源；指定 HTTPS 测试站、多设备真实账号流仍未验收。

### 2026-12-19：CT-01/02/03/04/08/09 模拟器实测修正

手机/平板进行真实触控时发现，现有插件弹窗保护会把原生网站账号对话框当作插件窗口收起。移动端 MobileWebsiteDialog 与 TV 独立的 TvWebsiteDialog 只标记应用自建的账号、设备、选源、设置和接播弹窗，不改变第三方插件防护。更新两端 tests/run_cloudtv_dialog_ownership_checks.py（检查生产入口与原有识别规则）。具体构建、截图、不同端别的实测与待验状态以[分端实施与实测交付报告](android-delivery-2026-12-19.md)为准。

### CT-03/09：最后一次用户入口复查

移动海报详情没有可播来源时不再提示“添加订阅资源”，而是未登录点入原生账号窗、已登录刷新网站线路。TV 远程控制台即使被独立启动，也不再提供多仓、编辑线路、导入或恢复的页面与数据；旧写入不调度到委托；独立显示/缓存策略、弹幕和节目单等非订阅设置保留。同一回环测试逐项验证旧动作不可生效并验证独立缓存清理仍有效，未删除原测试输入。见最终交付报告的证据与限制。

TV 直播额外验证：现有 R5 遥控/弹窗回归从真实直播选择器发现有历史直播源时仍能打开手工编辑。TvV17LiveScreen 移除此入口，TvLiveSourceManager 在旧回调边界拒绝编辑/清空；保留原数据，网站源开关与直播收藏不受影响。R5 回环/界面测试验证不可写且历史不丢，171 项通过。

CT-08/09 归档与详情项（本轮最终）：海报选源及搜索不枚举或预取旧副仓。两工程运行时统一使用不可读取与改写历史订阅的 ConfigLibrary.forWebsiteClient；测试预置两份原始历史配置，断言枚举为空、读取/写入/删除均被拒绝，之后两份原文仍逐字节一致。手机和 TV 各自执行 run_config_library_checks.py 与生产调用位置扫描。

### 2026-12-19：CT-01/02/03/04/08/09 分端验收结论

手机与平板共用移动构建和源码套件（24/24 脚本）；最终 APK 分别在两台隔离 MuMu 的手机竖屏、平板横屏安装冷启动，并分别从设置和海报详情开关原生登录窗。TV 套件独立 24/24；原版构建被预先缺失的 android_runner.py 阻断，无本轮 TV APK。3 项指定通用检查均通过；模拟器触控不替代在真实授权站登录、实际播放、跨端接播或真机验收。 逐需求的文件、用例、命令、API 差异、证据和未验范围见[实施与验证报告](android-delivery-2026-12-19.md)。
