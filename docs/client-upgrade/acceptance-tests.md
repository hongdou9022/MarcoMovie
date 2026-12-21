# 客户端验收用例

> [AL14 最新执行计划](android-library/al14-execution-plan.md)　AL14-ID 至少 32 组及特殊分集，AL14-PLAY 24 项恢复，AL14-CF 复测 10 人事件负载。全部待验。 [AL13 实施报告](android-library/al13-report.md) 已记录隔离验证。

> [AL10 多集连播、跨线路续播、下架恢复与封面](android-library/al10-series-recovery.md)　2026-12-20 双端模拟器通过真实订阅前三集、跨源续播、隔离下架恢复和封面补图，最终第 3 集 25:45。TV 运行时崩溃根因及实体机稳定性待验证。

> [AL09 本地网站真实订阅双端联调](android-library/al09-local-sync.md) AL09 双端模拟器通过真实订阅单片双向增删、续播、旧会话拒绝、接管及采用云端，手机断站补传通过。实体机与生产 HTTPS 未验。

> CT-03 / AL08　[上游合并、TV 打包修复与双端联调](android-library/integration-2026-12-20.md)。手机 0.7.35 与 TV 0.7.26 安装启动通过。网站下发 type 3 CSP 线路的适配与播放独立验收。

> 2026-12-20　[两端阶段验证与容量复算](android-library/verification.md)。手机测试包已安装启动，TV 全量 Java 编译通过，TV 整包与真实双端联调待验。

> [AL01～07](android-library/README.md) 对应两端隔离、配额、协议、搜索、替代源、选线、首页及轮询验收。WS-T11 必须独立实机验证。Web 结果见 [验证报告](web-sync/verification-report.md)。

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

### W01 接入边界 · 2026-12-19

开发中。复用 `web/worker/src/auth.ts` 的设备会话，三个 library 端点额外要求显式 Bearer；Web Cookie 及管理员代管均不获权限。保留订阅、设置、站点启停和优先级；无新增页面、全局搜索控制或客户端修改。基线已核对在 0006；本批尚未验收，不启用线上能力。验证目标：`npm run test:integration` 的权限、撤销、隔离矩阵。

### W02 存储与事务 · 2026-12-19

已实现增量迁移 `0007_library.sql`，不改旧迁移。使用按账号分区的实体表与可索引的判别类型，等价表达六类变化；外键处理账号删除，状态、自然键、置顶位、事务守卫及有界清理分别落库。空读不建行。验证：计划本地 SQLite 0006→0007、D1 集成及迁移重入，无线上操作。

### W03 原生协议 · 2026-12-19

已接入三个观影路由、能力开关、/me 的原生专属 revision。`library/{model,service,routes}.ts` 对分页用独立 HMAC 密钥，给端侧回执、游标与明确的冲突原因；未配置默认关闭。当分页期间变更时，用同一 H 完页再从 H 补拉，不宣称时间点快照。暂未部署，等待实际绑定回归。

### W04 冲突与回收 · 2026-12-19

`library/plan.ts` 实现 15 种业务操作；精确实体基线、设备水位、意图版本及范围清空水位防止离线覆盖。来源仅可绑定有效线路，合并强制确认且检查两边版本，使用集合批量事务。`maintenance.ts` 每轮最多清 100 条到期回执、100 条墓碑并处理一个孤立主体；客户端真实冲突及生产额度尚未验证。

### W05 本地验收启动 · 2026-12-19

本地 Miniflare/D1 升级含旧账号留存，第一轮主集成 24 项分组检查通过；补测合并/双方基线/影版冲突/配额与同批竞争亦通过。已核对 OpenAPI 原有接口无丢失，补记既有的续租路由。`web/tests/library-*` 使用独立临时夹具，模拟与真实客户端明确区分。容量测试和全量回归尚在进行。

### W05 完工复核 · 2026-12-19

W01–W05 Web 端本地验收：3 个原生路由、15 种操作、从 0006 升级及数据库故障回滚已测。9 个单元/契约组、95 项旧接口、25 项新标记检查及独立 race 套件、105 项（含原 95）Edge 回归、10 户 30 端容量、两种构建检查和仓库三项守卫均通过。正常模型全站每天 21,436 次请求、411,463 行读、24,443 行写。WS-T11、线上的 CPU/计费/真实终端联调未验，未部署。复跑命令、部署前置及可复现证据详见 web-sync/verification-report.md 和 cloudflare-capacity-report.md。


## 2026-12-20 · AL11 本轮复核

AL11 新增用例：opaque 集键对单个预告必须拒绝；明确 EP02 唯一可播可接受；零/非零/超过 4 GiB 范围且输入头大小写混合应只发一条 Range；手机线路 3/1/2 的第 2 集应标 2/E02。终端与真实订阅证据不可互代，三起历史崩溃单列。 详见[复核与证据](android-library/al11-stability-recovery.md)和[设计讨论](android-library/al12-identity-discussion.md)。

AL11/R03 追加：手机从原站下架记录进入，最后一个候选被拒绝/失效时必须结束自动查找并提供保留记录、手动搜索，不得停在恢复动画。手机 CatalogScreen 与独立校验已调整；TV 不改此回调。

AL11/R05：手机对反复返回 404/410 的同一公开图片限时冷却（仅无额外头、非私密、账号代次隔离）；保留按需加载、可见占位及到期重试。模拟器前后请求计数、代码和未验条件见 AL11 报告。

- AL11/R01：隔离站点 A 与 B 的同名同年剧拥有不同云主体，仅 A 收藏，B 的历史较新；从该收藏进详情不得标记跨源 B 的进度；若两站已确认同一主体，则允许读取同版进度。三个详情更新回调及正反例见 android-mobile/tests/run_al11_managed_resume_scope_checks.py，专项先红后绿。

- AL11/R01：分别运行两端 run_al11_zero_transition_checks.py。复用本平台生产 record 分支：E1 完→E2=0 不写，E2=1 秒产生 history+progress，第二次正进度仅 progress；接连预览未播的集不应写历史。

- AL11/R03：两端执行 run_al11_managed_empty_view_checks.py；在隔离账号网站下发 0 线路，从网站历史进入，取消保留，或在网站恢复后点击刷新；不能提示历史用户手录、不删除历史、不发起播放。

#### AL11 R01/R03/R04/R05 · 补充取证（2026-12-20）

手机正常播放器从 E01 自动到 E02；电视接 E02 自动到 E03，手机反向打开 E03。实际 TV 等待确认时由手机推进到 72.916 秒，确认后的烧录画面 74.583 秒；TV 选集弹窗 20 轮、站内切线 10 轮。空账号 B 在 TV 未出现 A 的历史/收藏；恢复 A 后出现该账号七条历史。完整截图、精确云端读数和限制见 android-library/al11-stability-recovery.md。

### AL13 · 账号面板、发现页与事件进度同步（2026-12-20）
手机独立原生不透明面板；发现页仅移除额外快捷行。手机与 TV 将普通播放采样与可上传事件分开，收藏/刷新不能携带采样；60/90 秒能力仍可解析，5000 个分集键与协议保持不变。先在当前账号原生列表/播放器开播：90 秒能力下站点从 r2（E01 1,964 ms）保持不变，暂停后只到 r3（677,681 ms），同位置返回仍 r3。分别执行每端 run_event_only_progress_checks.py 和 run_event_only_outbox_checks.py；其他窗口/能力结果分列。实测和边界详见 [AL13 报告](android-library/al13-report.md)。

AL13-03-ORDER：手机/TV 两个原 writer 复验均先红：同一窗口旧集进度被 history 字典序反超。新增真实方法回归覆盖异集顺序、无关项、同毫秒及显式冲突；两端修后均通过。

AL13 最终包原生设备回归（2026-12-20）：mF60 629.9s r23→r23；mFdefault 630.0s r25→r25；mF90 630.0s r28→r28；tF60 630.0s r2→r2；tFdefault 630.0s r2→r2；tF90 630.0s r2→r2。手机默认 MuMu（含 90 秒全屏），TV 既有 CloudTvPlayback30；6/6 稳定区间写入均为 0，132/132 运动样点。同一设备宽度模拟不等于实物平板，第三方真实源及实体设备不计通过。

AL13 补充通过：临时账号 A→B→撤销 B 设备→重登 A，两端影片画面时间码核对，手机原生开关隐藏/恢复继续观看，个人快捷行没有重新出现。已有进度冲突时保留网站选择不会擅自覆盖；明确采纳云端后，已隐藏条目不再出现于横条，底部续播独立保留。完整字段与时间见 android-library/al13-evidence.json。


AL14 S0：保留 cloudtv@b251c282 的现有工作树；v1 Worker/D1 25 项、并发组和两端 Native Java wire 基线通过。原包与差异清单保存在 android-library/al14-evidence/s0-baseline.json。个人应用待办未读取。v2 尚未放行，生产不变。


### AL14 · S1 / S5 服务端首轮（2026-12-21）
见 [阶段记录](android-library/al14-web-verification.md)。v1 25 项、v2 7+9 组通过；10 账号/30 会话本地实测、场景账单推算另列。Web 身份 v2 默认关闭；8 小时短剧压力超内部预算，未放行灰度。手机/平板/TV 均未据此标记完成。

### AL14 S1 本地协议验收 / S5 容量阻塞
本地 v1 25 项、v2 7+10+1 组（含三次进程开关重启）、旧库备份恢复回放及 10 账号计量通过。S1 夹具 web/contracts/fixtures/library-sync-v2.json 冻结供本地双端开发；S5 仍不放行，极端库实际 508,936,192 B，不改线上或旧表；普通日及其他敏感性见 al14-web-verification.md。安卓版本无新验签/安装结果。

### AL14 S2/S3 施工记录：尚未放行
新 Worker 对尚未应用 0008 的 8787 旧库曾在 capabilities 返回 500。修复到可在 0007 安全读 v1 能力/保留授权；已回归 v1 写读，现场复核登录、能力、目录、退出均为 200，20 条、修订未变。未执行真实 HTTP 外置插件。双端已接入分类型 ID、非传递搜索分组、library v2 协商、旧待办保护和本地分集映射；中间包独立编译验签通过，不等同真机播放。见 al14-evidence/s2-progress.json；环境切换 Build Tools 35.0.0 不改变版本和 ABI。

### AL14 模拟器首次实播（施工中）
隔离模拟器已分别实装原包等价代码（手机 52 项、TV 32 项 DEX/SO 逐字节一致），独立包名；个人应用未覆盖。两端从原生登录、搜索及详情播放本站自制影片；前台音频和画面变化均实测。样本为中间构建，不是最终包、真实第三方播放或实体设备。最后通过阶段仍为 S1。S2/S3 冷库分范围、争议解绑、主动回拖和技术回退持续集成；S4 24 项和 S5 极限存储（超过 350 MB）仍未放行。 复验见 `al14-device-native.py`、`al14-frames.py` 和 `al14-evidence/device-installs.json`。下一条：`python -X utf8 docs/client-upgrade/android-library/al14-device-native.py tv sample`。

### AL14 S2/S3、S4 施工 · 实际观测与未放行项
两个正式工程各自的 39 组同输入 JVM 走实类，分组、成员保全、特殊标签与范围以及 0/3/5 秒本地回退策略均通过；六组旧回归通过。不能由此证明跨设备 39 项绑定/播放/进度归属。分季/映射反查进播放、离线生成时来源修订、按账号本机拆组、TV 稳定结果键和手动云端标争议/解绑定已施工。移除争议保留旧进度。被动 VOD 恢复中间包双端正式构建通过并仅替换核对上一版本 SHA 的隔离包。
首次短片链路两端均确认真实前台/音频/变化帧，手机号与 TV 各在原生表单登录。短片只有 1150 秒；结尾的云写为自然完播及下一集首次正进度，不列为单片长播。新回环 3900.039 秒受控故障视频正在独立复测。MuMu 本轮重装后首次冷启 SIGABRT，ART 堆栈报 okio.Buffer.readByte 的隐式空指针检查地址不合法，二次可打开，原因未定；不将模拟器问题归为实体机问题。TV 已在新长源出画。真实 8787 的未验证第三方插件不执行。S4 清单仍需逐端逐项完成，S5 极限存储仍阻止发布。
复验：`python -X utf8 docs/client-upgrade/android-library/al14-identity-matrix.py mobile`，分别以 tv 再跑；观测编号见 al14-evidence/matrix-{mobile,tv}.json、device-installs-s3.json、mobile-cold-start-observation.json。


### AL14 · S2–S4 本地联调接力
AL14：双端 39 组模型表的实测设备位置为空，不得替代四维验收。新增两端 14 日被动评分、失败冷却和 0/3/5s 规则回归，具备条件的原生故障清单另列。当前长播一次 TV 中途失败，实际退出 status 11；主机 JVM 构建异常与设备进程退出分别记录。 参见 docs/client-upgrade/android-library/al14-execution-report.md。

### AL14 受管自动恢复 / 核实来源更新
移动及 TV 在本地开发中：最近 14 天被动评分（30/25/15/10/10/10），仅同一站点候选比较时站点先验为相同值；同集和权限过滤不放松。按实际打开播放的站点详情保留有限导演、主演和地区，模糊 TMDB 命中不标为原站证明。发现可核实的原站强 ID 冲突时冻结旧关联并排队争议审查；近源 L2 借用进度须有核实 ID 或同年同季、共同导演和两位主演补证，之后仍须真实出画观察。客户端自动搜索每批最多 3、每次 6 站、最多拉取 3 个不同详情；手动全网搜索不受影响。独立两端 39 组身份＋18 组策略通过 JVM，宿主回归入口 27 项通过、0 失败、0 缺失（见 al14-evidence/regression.json）；模型不替代逐例设备证据。两端隔离候选已再次登录／出画。


### AL14 原生来源确认与撤销 / 容量副本复核
AL14-恢复：分别用可证实强 ID、无 ID 主创组合和不相符时间轴试播，再由另一设备主动回拖，核对本机不能用陈旧检查点覆盖。另在新设备拉快照后选择「其他版本」，验证收藏主体不变、进度分开。目前具有规则/JVM和 Worker 证据，但没有逐例双端完整验收。回放入口 docs/client-upgrade/android-library/al14-regression.py；模拟器命令见 al14-reproduce.md。


### AL14 已落盘切集事件合批（候选复验）
AL14-S3/S5：执行 android-library/al14-episode-transition.py：每端 12 项通过，含 0 秒预览、不同集/版次/来源修订、seek 与未完播。十账号 Worker 曾真实执行 3 操作同批；尚未按 8h 用户行为实测客户端能匹配的比例，18,660 仍是敏感性模型。


### AL14 双端设置请求根因与容量复验
AL14/CT-04/S5：检查移动与 TV 的 WATCH_HISTORY、收藏、游标、outbox、flight 等模拟本地变更均不触发设置 GET；对应实际播放设置、弹幕设置的正反例各 27 项。用两个独立合成 Worker / 原生播片统计旧包时窗，再测新包连续三分钟及 60 分钟；不得以另一个版本的长播证明修复。


### AL14 自然完播重复与分库演练
真实较早 TV 候选 E01 先后上报 3,898,605 ms 和 3,900,040 ms，随后自然进入 E02。两端各增 11 条完播边界断言，`node tests/android-library-wire.mjs`（在 web/）两向通过，29 项宿主回归通过。设备取证单独按 SHA 见 al14-evidence/completion-edge.json、latest-endurance-terminal.json；平板/真机未测。


### AL14 / 精确清除选中的版本与单集
每端生产选择判定 11 例；本地 Worker/D1 用两个设备类型会话写入同一主体同一集：主版 37,000 ms、另类剪辑 82,000 ms，仅清另类剪辑再重放，主版仍 37,000 ms，两个来源都保留。见 `al14-evidence/history-clear-{target,worker}.json`。这是本地测试账户结果，暂无真实终端点选删除的证据，不要在真实 8787 上验证删除。 根目录运行 `python -X utf8 docs/client-upgrade/android-library/al14-history-clear.py`；从 web/ 运行 `node tests/library-edition-clear.mjs`。

### AL14-S3 / 日期范围例外和旧回归分账
原两端各 4 个实测反例，修复后各 10/10 宿主 JVM；另保留原 39 身份输入。命令：python -X utf8 docs/client-upgrade/android-library/al14-date-wire.py --label after。详见 al14-evidence/date-wire-{before,after}.json。未在实体手机、平板、TV 或可信供应方实播日期例外。

### AL14 日期阶段／实物与阻塞
本轮最终断点（非最终验收）：日期版手机 0.7.35(135) 正式脚本及独立 v1/v2/v3、CRC、zipalign、双 ABI 核验均过，SHA 607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f。TV 日期版未产出：在 JBR 21 和 Microsoft JDK 21、BT35/36 上见宿主进程原生异常，最后为 D8 的 JVM 原生访问异常。现存 dist/ TV 是较早 0.7.26(138) 候选 2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d，不是日期版。没有降低校验或安装到个人应用。 最后整阶段 S1 本地；S2/S3 功能与四维归属、S4 恢复、S5 灰度预算、S6 均未完成。不能把宿主不稳解释成业务崩溃。恢复入口：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`；在稳定构建环境下一条实际开发命令：`python -X utf8 scripts/build_android_tv.py`。
