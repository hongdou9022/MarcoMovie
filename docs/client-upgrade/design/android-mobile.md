# Android 手机和平板交接设计

> **CT-10、CT-11**　[确认稿](cloudtv-review.html)优先。账号页随宽度切换单栏或双栏。片卡打开即播放，竖屏播放器下保留片名、真实资料、常用操作、选线与网格选集，宽屏直接进入全屏。简介和高级资料按需展开。

## 范围与依据

需求 CT-01、CT-02、CT-03、CT-04、CT-08、CT-09。仅修改 android-mobile/，保留包名、签名、更新通道和既有数据。网站登录成功后，首页和片源选择只使用该账号已发布的订阅。断网时继续使用同账号最近一次有效快照，无时间上限。首次登录无缓存时展示空态和重试。旧手工数据保留在原位置，不作为播放来源，也不自动导入账号。TV 由自己的工程单独实现。

## 入口与写入点

路径基于 android-mobile/src/main/java/com/pilipala/marcomovie/。

| 文件和入口 | 实施要求 |
|---|---|
| MobileSettingsScreen 的订阅与片源区 | 隐藏导入订阅或片源、订阅源与多仓管理、每日自动更新、立即刷新旧源、片源与线路编辑。默认首页片源改为托管目录内选择。新增 CloudTV 账号与设备页、刷新与同步状态。 |
| MobileHomePage.buildHomeTopActions、MobileRootShell 的顶部和空态操作 | 移除多仓与旧导入按钮。换源进入本账号目录选择，未登录跳登录，无目录时提供刷新。配置中心如仍可管理网盘账户，保留账号管理能力，禁止借此写入或启用外部订阅。 |
| SourcePicker.show、showMobileFullSourceSheet、showMobileDepotCardsSheet、showSavedConfigs、showWarehouses | 移除手工片源选择分支和管理入口。现有 show 在登录后仍可选手工片源，必须改为托管选择。托管选择支持返回首页，按稳定 key 保存本账号选中项。隐藏批量编辑、删除、恢复、导入与合并等本地管理。 |
| UiWidgets.showMobileImportDialog、MobileShell、PhoneConfigDialog、EditionImpl、MainActivity.importDialog/addressImportDialog | 全局搜索调用，包括首页、详情、搜索页、空态及旧布局。替换为登录或刷新引导。导入对话框入口增加统一拦截，避免遗留入口绕过。 |
| SourceController.addressImportDialog、onActivityResult、importLocalUri、importLocalUrisWithNames、saveConfig、runDailyAutoUpdateIfNeeded | 对订阅入口和订阅文件请求码 41、47 关闭处理，停用旧订阅自动更新。所有写入/切换处区分来源，普通导入、合并、后台任务不得改写托管缓存或选中项。保留字幕、弹幕文件请求码及播放本地视频所需逻辑。 |
| MainActivity 启动配置恢复、onResume、onNewIntent，BackupManager、CloudSyncDialog | 旧 config 恢复和备份不能成为首页回退源。检查外部 Intent、备份还原、WebDAV/LAN 同步以及网盘操作的调用链，防止写入或激活托管目录。保留历史、收藏、网盘登录、隐私数据和旧文件。隐私空间的本地订阅入口同样隐藏，账号数据不可进入隐私空间。 |
| OnboardingScreen、MobileSettingsIndex、MobileSearchPage、SettingsScreen | 更新首次引导文案及搜索空态。移除 ms-url-import、ms-sub-auto、ms-sub-refresh-now 及仓库索引，禁用旧搜索结果跳转。 |
| MobileLivePage、LiveController、ConfigTransferServer | 移除直播页顶栏和空态的添加、导入和刷新本地直播源操作。禁止配置上传服务写入订阅，保留独立的媒体播放与遥控功能。 |

## 数据流

1. CloudTvSession 登录 HTTPS 根地址，持久安装 ID 和首次确定的 phone/pad 类型。登录完成生成服务实例和用户 ID 的账号域。使用安全存储保存令牌。服务端返回 401 时串行刷新一次，刷新明确失败则使会话失效。
2. CloudTvManagedCatalog 从 /api/v2/me/subscription/config 获取配置，携带本账号 ETag。CloudTvSnapshot 校验状态、版本、唯一 ct_ 键和 CMS 解析。304 使用原正文及响应版本。200 时点播与直播都为空才视为空目录。仅有 lives 时保留直播。503 或网络故障保留最近有效快照。原子写入 noBackupFilesDir 下账号专属文件，保存成功时间。首次无缓存不读取旧 config。
3. 登录、回前台、手动刷新分别触发同步。首页进入时尝试刷新，离线只读同账号有效快照并展示保存时间。退出、换号或明确撤销时立即清除内存目录、账号缓存和待同步偏好。其他账号无法读取旧账号快照。网络超时不能视为撤销。
4. MobileHomePage 的渲染及选源目前依赖 a.config 和 shell.activeSite。实施独立的托管目录入口，将已校验配置提供给首页、搜索、详情及 SourceController.engine，保留 CloudTvManagedSites 的对象来源标记。避免调用普通 saveConfig 写入旧配置。切换账号时清空选中项、关闭旧引擎和页面，阻止旧异步结果回填。新快照中选中 key 消失时选首个可用项，空目录展示空态。
5. 离线可继续访问已缓存的站点配置，站点本身不可达时显示线路网络错误并允许重试。不得将未经验证的配置加入缓存。撤销后若设备完全离线，无法即时获知服务端撤销，恢复联网取得明确结果后停止使用。

## 账号和设置

账号页展示登录状态、服务地址、当前设备和设备列表。GET /api/v2/me/devices 读取设备；DELETE /api/v2/me/devices/:id 二次确认撤销，当前设备明确标记，撤销当前设备后清理会话。主动退出或换号发现待同步设置时，提供同步后退出、放弃未同步并退出、取消。同步失败保持当前账号和待处理内容，允许选择放弃或取消。服务端撤销时直接清理，不再上传。

CloudTvPortablePrefs 从本机支持的字段读取并发送 bootstrap，按账号和设备类型保存本地基线、远端基线与待改字段。端类型首次建立后保持独立。PATCH 使用 If-Match 修订号，412 后重读并比较原值、本地值和远端值。不同字段合并，同字段冲突逐项显示两侧值并允许选择。离线保留待同步修改，重连再提交。首次登录 B 禁止上传 A 的待同步值，首端创建遵循[设置设计](settings.md)的初始值规则。设置同步失败不能阻断订阅和播放。核对 CloudTvDanmuPrefs 与 settings-v1.json，逐字段记录单位、范围、是否支持，未映射字段保留服务端值。账号切换时恢复账号独立偏好或明确初始化，避免将上一个账号的有效值作为新账号待上传值。

## 独立验收

手机和平板各自执行以下步骤，分别记录设备、版本、日志脱敏证据和结论。布局旋转不改变安装时端类型。

- 未登录启动、空态、搜索、设置、深链和旧导入入口均无法导入或启用旧源。已有旧文件和收藏未删除。
- 登录 A 下载、保留登录并杀进程重启、断网浏览并标出缓存时间。首次离线无缓存时提示登录或重试。联网获得新快照后更新，空配置清空托管目录，损坏响应保留旧版。
- A 切 B、旧请求迟到、主动撤销当前设备、Web 撤销及断网恢复。B 不见 A 的目录与待同步设置。历史收藏保持原样。
- 手机先设倍速，平板首次登录复制后独立修改。模拟 412、不同字段合并、同字段冲突、离线修改、退出三种选择。验证失败不会阻止浏览。
- 搜索、详情、第三集首帧、续播及接播入口使用托管来源。验证旧同键手工源不被选中。运行本端构建及 tests/run_cloudtv_snapshot_checks.py，补充入口拦截、会话与冲突测试。

开发每完成一项，同步更新 docs/client-upgrade/requirements.md、platform-matrix.md、acceptance-tests.md 和 change-log.md。记录变更文件、需求编号、验证命令、实际结果与待验项。接口变化同步更新 api-contract.md。完成手机和平板各自验证后交付结果。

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

CT-08/09 归档与详情项（本轮最终）：海报选源及搜索不枚举或预取旧副仓。两工程运行时统一使用不可读取与改写历史订阅的 ConfigLibrary.forWebsiteClient；测试预置两份原始历史配置，断言枚举为空、读取/写入/删除均被拒绝，之后两份原文仍逐字节一致。手机和 TV 各自执行 run_config_library_checks.py 与生产调用位置扫描。


### AL14 / 同一会话的自然完播
手机/平板：界面本地秒数可以到片尾，云端不能因为先进入完播阈值、随后收到最终帧回调而再写一次完播。只去重同一集、版本、播放会话、绑定和来源修订、时长不变的无用户意图事件。拖动、重播、接管及显式换源使用原审查路径。实际验收必须观察上集完播次数和下集真实正进度，不能用两次界面截图或 JVM 通过代替。


### AL14 / 精确清除选中的版本与单集
旧原生队列查找和提交 `progress.clear` 均写死 main。两端现按用户确认时的账号水位、主体、剪辑版和规范集定位；不一致、不明或已争议的来源保留数据并要求重选。有效的 library-only 记录须与本账号投影的主体一致。全站数据库与正式用户数据没有做清除。协议不变。

### AL14 日期阶段／实物与阻塞
本轮最终断点（非最终验收）：日期版手机 0.7.35(135) 正式脚本及独立 v1/v2/v3、CRC、zipalign、双 ABI 核验均过，SHA 607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f。TV 日期版未产出：在 JBR 21 和 Microsoft JDK 21、BT35/36 上见宿主进程原生异常，最后为 D8 的 JVM 原生访问异常。现存 dist/ TV 是较早 0.7.26(138) 候选 2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d，不是日期版。没有降低校验或安装到个人应用。 最后整阶段 S1 本地；S2/S3 功能与四维归属、S4 恢复、S5 灰度预算、S6 均未完成。不能把宿主不稳解释成业务崩溃。恢复入口：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`；在稳定构建环境下一条实际开发命令：`python -X utf8 scripts/build_android_tv.py`。
