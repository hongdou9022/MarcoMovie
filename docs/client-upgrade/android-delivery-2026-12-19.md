# CloudTV Android 客户端升级实施与验证报告

**2026-12-19 · 分支 cloudtv · 基线 04249b2769e2616d21db849b08b311b3ea33b02b · 本地改动未提交**

**结论：手机/平板可安装测试；TV 未产出可交付 APK；整体验收未通过。** 不应使用本报告批准发布。没有修改服务端、其他客户端、更新渠道、版本、ABI 或正式签名，没有提交、推送、部署或发布。两端代码、测试和构建相互独立；原有其他工作区差异保留。

## 1. 按设备的结果

| 端别 | 软件实现 | 实际设备证据 | 未完成的验收 |
|---|---|---|---|
| 手机 | 账号与设备、托管目录、离线快照、设置与冲突、原生播放器和账号隔离 | 独立 MuMu Android 15，sw411dp，竖屏；安装最终 APK，冷启动 239 ms；从实际首页进入设置、片源与直播，打开登录窗并返回 | 真机；实际网站账号、Keystore 重启恢复、真实首帧、播放中撤销、端对端接播 |
| 平板 | 同一移动包，独立 android_pad 设置；横屏采用平板双栏设置 | 另一台独立 MuMu Android 15，sw800dp，1280×800dp 横屏；安装同一最终包，冷启动 266 ms；从双栏设置进入独立登录窗并返回 | 真平板、分屏与多窗口生命周期、跨类型首次继承的全 UI 链路；不能借用手机结果 |
| Android TV | TV 自己的账号、遥控确认与返回、订阅与设置 UI、焦点、接播接收逻辑；未复用手机页面 | 390 份 TV 生产 Java 源码独立类型检查通过（6 条编译警告），TV 侧测试及解析器另见下文 | 正式脚本在缺失原始 runner 处失败；无本轮 TV APK，未安装、未验 32 位电视、真实遥控/焦点、实际接播与拒绝 |

两台 MuMu 使用独立、专门创建的测试实例；没有覆盖日常应用。启动时间只代表对应一次冷启动，不作性能指标。未将测试主机 JVM 的文件/密钥框架替身称为 Android 系统 Keystore 或实机。

## 2. 六项需求、本次修改及边界

| 需求 | 代码落地 | 验证和限制 |
|---|---|---|
| CT-01 账号与设备 | 仅 HTTPS 网站根；安装标识与类型固定。登录、恢复、一次并发续期、退出、切换、列设备、本机标识及二次确认撤销；网络暂不可用不清会话。凭据使用系统加密存储，不存密码；无法持久保存时明确仅本次登录 | 三种类型均执行会话/故障用例；两台模拟器验证登录入口，未实际连接测试账号完成登录 |
| CT-02 离线缓存 | 账号分区、启动优先最近有效快照；原子持久化、ETag/304、合法空目录、无人工到期。断网、503、损坏响应及写失败不覆盖有效副本。明确资源拒绝后不恢复，目录变化可降版本 | 两工程各 30 个快照用例；生产 Java 的回环 HTTPS、磁盘重新打开及授权失效；离线 Android 进程重启后的实际播放待验 |
| CT-03 接入播放 | 网站线路转接现有首页、分类、搜索、选源、详情、选集和播放器。稳定键区分站点与账号；选中项保留或回落。未支持的引擎不冒充可播。独立托管弹窗不是浏览前提 | 两套生产 Java 解析器用真实回环 HTTP 访问 JSON CMS、XML CMS、type-4，选择第 3 集、读取 Range，桌面 FFmpeg 在第 95 秒解码；不是 Android 首帧证据 |
| CT-04 设置同步 | 按 settings-v1 和端侧能力映射；维护 remote 基线、本机修改及持久队列。服务端首端/首次继承后按类型独立；412 后三方逐字段合并，同字段冲突允许逐项选择；离线和会话恢复重试。未知值不写成本地默认；设置和目录互不阻塞 | 各端独立队列算法及本地 Worker 校验；实际多设备冲突、断网后恢复交互仍未验 |
| CT-08 账号隔离 | 规范站点、服务器用户 ID、代次及设备类型约束缓存/设置/异步任务；退出取消旧请求和挂起动作，延迟响应不写给新账号。当前历史/收藏/所选站点按所有者过滤，不删除旧手工资料、其他个人数据或私密空间 | HTTPS 夹具包括 A→B→A、旧响应、持久选择、收藏/历史、401/403 后隔离；物理设备上改密、撤销、播放过程中换号及冷启动待验 |
| CT-09 网站唯一来源 | 移除引导、设置、源选择、多仓、直播源、二维码/文件、旧配置自动载入等的手工订阅入口，同时封闭回调、WebDAV/备份恢复、局域网配置传输和旧后台更新。保留本地视频、字幕、弹幕、下载/投屏及单独的 Emby/AList 个人媒体，不让其改写托管配置 | 实测手机/平板“片源与直播”提供网站账号、线路选择、刷新，TV LAN 输入校验含合法旧请求也不可导入。全旧版本迁移样本、所有无障碍/外设入口实装遍历未完成 |

## 3. 工程、接口及关键修复

生产 Java 均在各自模块的 `src/main/java/com/pilipala/marcomovie/`。主要修改如下，已有用户文件没有复位。

| 模块 | 手机/平板 | Android TV |
|---|---|---|
| 身份、加密存储对接、设备与生命周期 | CloudTvSession、CloudTvMobilePanel、MobileAccountOrigin、MobileCloudDevices、MobileAccountSyncLifecycle | CloudTvTvStation、CloudTvTvReceiver、TvAccountOrigin、TvCloudDevices、TvAccountSyncLifecycle |
| 目录、缓存、归属、真实业务入口 | ConfigLibrary.forWebsiteClient、MobileDetailRoutePicker、CloudTvManagedCatalog、CloudTvSnapshot、CloudTvManagedSites、MobileWebsiteSources、MobileScopedLibrary、MobilePersonalMedia、MainActivity、SourceController、PlaybackController | ConfigLibrary.forWebsiteClient、CloudTvTvStation、CloudTvSnapshot、CloudTvManagedSites、TvWebsiteSources、TvScopedLibrary、TvPersonalMedia、MainActivity、SourceController、PlaybackController |
| 设置与 UI | MobileAccountSettings、MobilePreferenceQueue、MobileSettingsActions、MobileWebsiteDialog；MobileSettingsScreen/Index、MobileRootShell、OnboardingScreen | TvAccountSettings、TvPreferenceQueue、TvSettingsActions、TvWebsiteDialog；SettingsScreen、TvV17WelcomeHomeScreen、TvV17LiveScreen |
| 关闭入口又不误伤其他业务 | 片源选择、搜索、直播、备份/CloudSyncDialog、ConfigTransferServer、Emby/AList、下载与媒体详情 | 相应独立实现；额外核查 TvRemoteConfigServer、TvLanConfigBridge、ConfigTransferServer、接播及确认 |
| 自动化 | android-mobile/tests 下的账号、快照、偏好、生产会话回环、原生弹窗归属、历史收藏等 | android-tv/tests 下独立测试及 TV 输入矩阵 |

以 `web/worker/src/`、`web/contracts/` 的现有行为为准：对接登录与刷新、账号/设备、托管配置、分类偏好与版本、配对及接播回执。本轮未改变接口或数据库。取消撤销不发请求；撤销响应不确定，先读设备状态；401 与暂时断网分开处理；配置 403 不借缓存继续访问、304 必须与有效正文匹配、429 读 Retry-After，503 pending 不当作有效空目录；设置 412 重读后合并。过期的成功响应也需通过账号代次检查。

在验证中修复的边界：
- 海报路线选择器旧代码能枚举已有副仓。两端所有客户端入口现在使用隔离的归档视图；不能枚举、读取、改写或删除历史订阅。移动详情不建立额外副仓项、不能从旧 URL 缓存重新取出。新增有真实归档文件的文件系统测试。
- 实际触控发现已有插件弹窗拦截器会隐藏原生网站登录窗。只为应用自己创建的登录、设备、选源、冲突和接播窗口标上现有受信标记，两台 MuMu 重新安装最终包再从首页点入。没有给第三方插件增加例外。
- 旧测试曾要求本地有效订阅能通过 TV LAN 写入，与 CT-09 冲突。同一输入矩阵保留并改验 405 / 导入回调零次，继续验原有来源、过期、数量、非订阅业务；保留 CMS 解析测试以区分“解析可用”和“手工导入能生效”。亦修正收藏测试启动器缺失的生产依赖，未删原断言。

## 4. 设计验收逐项核对

自动化通过不等于完整用例在物理设备过关。以下为 design/verification.md 原编号；没有标记三端全部通过。

| 用例 | 已验证的部分 | 剩余设备验证 |
|---|---|---|
| A01 | 非法 URL、HTTP/路径/凭据拒绝、登录响应、设备类型；两种 MuMu 的原生登录界面 | 系统密钥持久化、有效登录/错密码/重复点击及进程重启 |
| A02 | 并发 401、轮换与延迟响应、明确失效与临时网络错误分别处理 | 网站实际改密/禁用、电视播放中断和完整恢复 |
| A03 | 接口/Worker 撤销与设备检查，取消、确认与结果未知复核逻辑 | 另一台、自己、响应丢失后的设备 UI；终端自撤销后重新登录 |
| A04 | 站点/账号隔离、A→B→A、过时代次不写入、历史收藏与持久选择分区 | 正在搜索/播放/接播时换号、多网站同名用户实装测试 |
| A05 | 本地清理、私密与旧来源不可生效的入口检查；离线会话/缓存矩阵 | 手机、平板、TV 上逐一在清理中杀进程、私密空间来回 |
| S01 | 两台设备的常用设置入口；回调、恢复、旧后端和 TV LAN 拦截；保留个人媒体、历史收藏 | 从真实旧版历史配置升级后完整遍历，需脱敏历史样本 |
| S02 | 503 pending、不变 304、版本降低、有效空目录与落盘后重读 | 登录设备与真网站端到端重启及排序 |
| S03 | 回环站关闭后复用缓存；既有文件冷读，缓存无人工过期 | 网站离线而媒体可达时在 Android 播出首帧，整机断网 UI |
| S04 | 损坏响应、重复键、写失败、无正文 304、空发布、不回滚 | 模拟器或真机系统进程被杀/设备存储异常再启动 |
| S05 | 配置受拒与会话撤销分开；403 持久禁用、旧缓存不重新激活 | 网站端撤销离线设备后恢复联网、UI 与播放联动 |
| P01 | 正常解析器首页/分类/搜索/详情/集数、稳定键、桌面 FFmpeg 解码 | Android 第三集首帧、重启续播、95 秒接播与拒绝不断播 |
| F01 | 字段三方比较，跨字段合并、相同值消除、同字段待人工选择；过时选择不覆盖新值 | 同类型两台终端真实交互竞争、连续冲突与响应丢失 |
| F02 | 队列持久化、退出选择、网络恢复与待同步不跨账号 | 设备上改两次、杀进程、重启和取消/放弃/同步退出 |
| F03 | 契约映射、未知与截断值保护、设置和目录独立；本地 Worker 校验 | 逐字段两端遥控/触控；手机 1.75/TV 1.5/新平板继承实际跨机链路 |

## 5. 构建、签名与验证证据

- 手机/平板：`python -X utf8 scripts/build_android_mobile.py` 成功。产物 `dist/MarcoMovie-0.7.34-android-mobile.apk`，103,477,917 字节，包名 `com.pilipala.marcomovie`，versionName 0.7.34、versionCode 134，ABI `armeabi-v7a` 和 `arm64-v8a`。APK SHA-256：`9ce5e3b153010bba7d02de111da803ced171ee51c366eff2cb557ed3ab17aded`。原脚本签名及 zipalign 验证通过，证书 SHA-256：`ef6e318459351b2a566c7864d0afd2664eaa92bee01a3d52e9c2c8969984e64a`。它是工程既有本地开发签名，非应用商店正式发布签名。
- TV：`python -X utf8 scripts/build_android_tv.py` 已实际执行，在读取 `android-tv/src/main/assets/python-native/android_runner.py` 时抛出 FileNotFoundError。该文件在开始前就已从当前工作区删除。独立临时测试目录尝试从 Git HEAD 还原后，首次回读即报 Bad file descriptor，无法确认可用。不确定底层原因，未采取关闭防护、伪造文件、改构建脚本或拿旧包替代等处理。工程配置仍是 0.7.25 (137)，要求仅 armeabi-v7a；**没有本轮 TV APK 或签名/ABI 产物验证**。
- 可复制的环回解析测试：`python -X utf8 web/scripts/native_probe.py`；在 web 目录执行 `node tests/worker.integration.mjs`（真实 Worker/本地 Miniflare、D1/R2，95/95，合成测试身份）。两项均不是 Android 播放 UI 结果。
- 主要自动化：手机、TV 各自执行 `run_cloudtv_account_checks.py`（13）、`run_cloudtv_field_checks.py`（17）、`run_cloudtv_snapshot_checks.py`（30）、`run_cloudtv_client_flow_checks.py`（每种设备类型 38，分别跑 phone、pad、TV）及 `run_cloudtv_dialog_ownership_checks.py`（各 5）；均在本工程 tests 目录使用 `python -X utf8`。HTTPS 测试调用生产会话和目录实现，使用合成证书与 CPU 上的 Android 框架替身，未修改 APK 中的证书信任。回归包括收藏、字幕/弹幕关联、首页刷新、搜索、Emby、更新；移动另验投屏和下载，TV 另验远控和历史/倍速。精确脚本清单与退出码见 results 文件。
- 桌面/通用：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`，另运行隔离回环媒体 fixture。
- 证据目录 `build/cloudtv-android-verification/`：`build-mobile.log`、`build-tv.log`、`device-evidence.json`、`results-final.json`（以最后一次复跑为准）、`results-release-{m,t,common}.json`（初次整组）和 `results-last-m.json`（详情单独复跑）、`worker-local-e2e.log`、`native-media.log` 和每项脚本日志。最终界面图：`screens/{phone,pad}-release-{home,settings,sources,login,back}.png`。两端海报详情和登录入口另见 screens/{phone,pad}-release-detail-{empty,login}.png。不会上传包含未知用户数据的整个工作区、设备日志或密钥。
- 历史诊断：修复前手机模拟器发生过一次 Android 15 系统框架 ViewRootImpl 异常，同时多个系统进程报错。重启并安装最终包后已完成两端上述导航；这不是长期稳定性认证。移动 CMS 测试曾在 javac 本身发生 0xc0000005，相同命令、代码及断言单独重跑通过，保留初次与复跑日志。

### 自动化计数（按退出码，脚本与断言不相加）

| 套件 | 通过 | 失败 | 备注 |
|---|---:|---:|---|
| android-mobile 相关脚本 | 24 | 0 | 共 24；详情主按钮扩展回归的单独复测见下 |
| android-tv 相关脚本 | 24 | 0 | 含 171 项弹窗/直播操作回归；TV 构建失败另列，不算测试通过 |
| 项目通用与媒体 fixture 脚本 | 4 | 0 | 三个指定通用检查 + 1 个回环媒体测试 |
| 本地真实 Worker 集成断言 | 95 | 0 | 合成身份，不是生产服务或 Android 实装登录 |
| 双端真实 Java 解析器回环及桌面解码 | 2 | 0 | 两份独立解析器各过一次完整媒体场景，不计作 APK 播放 |

移动历史详情回归（`android-mobile/tests/run_mobile_detail_primary_button_checks.py`）首次因历史 JVM 测试环境未跟上实际界面而中断。修复模拟窗口的附着/卸载、缓存与帧回调，改为在当前原生选线浮窗的真实视图树中点击指定线路的“管理”。经 Git 基线与当前界面对照，两者都显示当前线路名称；测试现在精确要求单线时显示“百度”，而非过时的通用文案“换源”。保留所有切源、选集、播放起点、隐藏、置顶及去重的业务断言。单独复跑退出码 **0**，C1–C4 以及 R13–R16 均执行到末尾，覆盖线路下架、手动选择、分页、延迟刷新、主播放按钮与离线队列。该结果是生产界面逻辑在 JVM 测试环境中的行为，不代替测试站上的实际播放。

## 6. 档案、外部阻塞与下一步

各实施阶段同步补记 requirements、platform-matrix、acceptance-tests、change-log 和对应 design 文件；另补 api-contract 既有接口行为。最终又以两台 MuMu 核对从海报详情直接进入网站登录，未登录时不再提示导入资源。TV 的直播选择器不呈现手工编辑/清空，直接调用旧回调也不能改变历史资料；远程控制台不再输出多仓或线路配置 UI、数据和可生效的接口，独立缓存、导航等操作保留。原设计及先前的中间结果保留，以上实际分端结果优先。未冒用旧的 APK、既有 Web 浏览器登录或其他终端证据。

解除下一道门槛需要：（1）工作区内供原版构建脚本正常读取的、来源可确认的 TV runner；（2）系统正常信任证书、供三端访问的隔离 HTTPS 验收站，两组可专用/撤销的账号以及有权播放的测试片源；（3）可用于验收的手机、平板与 32 位 TV。资料就绪后先补 TV 正式构建、签名与 ABI，再执行 A01–F03 真机矩阵及跨端接播/拒绝，不能据本报告直接发布。
