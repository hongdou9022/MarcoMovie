# 开发与验证记录

> 2026-12-19　[Web 观影同步交接](web-sync/README.md) W01～W05 仅完成设计。新增独立同步协议和离线裁决，统一配额，无 Web 搜索策略、追剧或 WebDAV 迁移。Worker、D1 及各客户端未在本次修改，运行和容量验证待开发后执行。

## 2026-12-19 · 第二阶段设计交接

新增[实施设计](design/README.md)，CT-09 明确手机、平板、TV 只使用登录网站下发的订阅。旧手工数据保留但不再作为可选来源，网站不可达时继续使用同账号缓存。细化设备撤销与换号、偏好离线合并和冲突、各端入口与验收证据。已核对 Worker 和双端代码入口。本次仅交付设计和需求档案，未实施或验收新增行为。下列记录为此前基线。

## 2026-12-19 · Web 基线及首批 Android 改动

基于工作区 HEAD `04249b27`。用户确认两端先行，其他端待需求稳定后再按需推进。根目录 AGENTS.md 记录持续维护要求。本轮未改 Web 业务、其他端、版本号或签名。

- Web 审查对照 8 个管理导航入口、Worker、迁移、契约与测试。OpenAPI 有 52 条路径、65 个操作，Worker 多出接播续租 POST /api/v2/pushes/:id/renew。静态资源另计。契约差异与服务端待核对项见[接口档案](api-contract.md)。
- CT-02 两端独立新增 CloudTvSnapshot。浏览先校验发布结果，损坏的本地副本不阻塞全量获取。304 复用同 ETag 内容并持久化服务端实际版本。有效空数组与 503 区分处理。离线回退显示保存时间，401/403 拒绝回退。TV 先完成缓存写入再切换内存目录。
- CT-07、CT-08 移除两端 me/danmu-provider 请求，播放使用本机弹幕提供器。来源身份与引擎隔离移入各自 CloudTvManagedSites，保留退出后的旧对象识别。手机接播入口按托管来源身份判定，修复确认文案换行。
- CT-01 手机重新登录后重置前台同步节流，避免短时间换号跳过初次同步。

| 本轮实测 | 手机工程 | TV 工程 |
|---|---|---|
| JDK 21、Android API 35 生产 Java 源码编译 | 通过 | 通过 |
| 新增 CloudTV 快照断言 | 30 通过 | 30 通过 |
| 旧云同步回归 | 114 通过 | 153 通过 |
| 直接 CMS 导入 | 50 通过 | 50 通过 |
| 弹幕引擎断言 | 298 通过 | 336 通过 |

Java 编译使用各工程现有生成资源、解包依赖和本端清单指定的 JAR，包含 shared/java。存在 Kotlin 注解、废弃 API 等编译警告。Web 纯规则 7/7，本地集成和浏览器合计 105/105。复跑命令见[验收用例](acceptance-tests.md)。

尚未验证 APK 打包、设备 UI、真实网络下的缓存和会话、播放首帧及跨设备接播。未部署、未使用生产账号。下一批见[平台矩阵](platform-matrix.md)。

仓库检查通过：check_public_content.py、sync_readme_versions.py --check、test_readme_sync.py（4 项）、git diff --check。档案相对链接已核对，接口表覆盖 OpenAPI 全部 65 个操作，另记录续租。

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
