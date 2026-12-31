# CloudTV 客户端升级档案

- [CT-145 网站统一检查四端更新](android-library/ct145.md)。管理员操作和首次发版见[发布说明](client-releases.md)，接口与签名格式见[更新协议](update-contract.md)。家庭电视、Apple 设备及实际部署按[待验证清单](android-library/待验证.md#ct145)记录。

- [CT-140～144 Windows、网页账号、直播、版本与评分](android-library/ct140-144.md)。包括文档问题对照、手机平板和 TV 评分显示、旧电视网站接口兼容与[版本机制](android-library/ct143.md)。

- [CT-125～132 四端弹幕、播放交接和同步复核](android-library/ct125-132.md)。包括统一分段样本、电视输入与音频对照、手机进度保存、观影事件拆分、Windows 单线重试和自动回归。真机按[当前待验证清单](android-library/待验证.md#home)记录。

- [CT-124 Windows、iPhone 和 iPad 弹幕](android-library/ct124.md)。含原 CT-51、CT-52 交接、同日分期与跨段回退对照、Windows 测试包校验和 Apple 验收边界。

- [CT-123 Android 弹幕跨段合并、整秒排轨与跳转优先级](android-library/ct123.md)。含固定样本对照、MuMu 分段耗时、126 段跳转播放和四个开发包摘要。

- [CT-122 旧版弹幕差异与 Android 补齐](android-library/ct122.md)。含实际来源、匹配和过滤、经典样式、三种布局的密度和跳转对照，以及四个开发包摘要。

- [CT-119～121 综艺期名、弹幕和 Windows 搜索](android-library/ct119-121.md)。含《后会友期》双端实测、Windows 网关使用条件和五个本地包摘要。

- [CT-118 网盘搜索与个人目录](android-library/ct118.md)。双端按盘筛选，空配置隐藏入口，TV 默认收起网盘页签。含开发包摘要及 MuMu 三种布局验证。

- [CT-117 选择性移植 Android 上游改动](android-library/ct117.md)　旧电视兼容与外接音频、平板识别、切集与离线拼音、CatPaw。含验证边界和本地开发包摘要。

- [CT-111～116 合并复测](android-library/ct111-116.md)　双端 Python 缓存与 Android 6.0 加载、TV 首页遥控和再缓冲暂停。含开发包摘要、模拟器结果与未闭环项。

> [CT-109、110](android-library/ct109-110.md) · TV 首次加载片库、旧系统重启与分包命令回归。另见[待办](android-library/TODO.md)和[实机清单](android-library/待验证.md)。

> [CT-106～108](android-library/ct106-108.md) · 6.0、7.0 登录与重启、TV 片库失败返回和双端片名评分对照。6.0 首次联网耗时另见[后续](android-library/TODO.md)，实机按[待验证](android-library/待验证.md)回填。

> [CT-104、105](android-library/ct104-105.md)　移动端收藏回读、TV 直达点播收藏、隔离站双向同步与旧电视遥控测试。片库未就绪时的返回停顿见[下轮](android-library/TODO.md)。

> [CT-100～103](android-library/ct100-103.md)　手机、平板和 TV 密集弹幕与收藏响应。复核旧电视首页、模拟写入和隔离站双向回读。下一步见[待办](android-library/TODO.md)，实体设备见[待验证](android-library/待验证.md)。

> [CT-94～99](android-library/ct94-99.md) 合并复测涵盖 Android 6.0、7.0 保留登录重启、点播恢复、网速与电量、搜索缓存及三端离线弹幕。家庭电视回填见[待验证](android-library/待验证.md)。

> [CT-89～93](android-library/ct89-93.md) 已验证短窗、两端线路采样、TV 主线程与直播空状态。回环 Go 站完成 CT-80 自然连播、CT-87 直播切换和 CT-88 双向同集再看。回填见[待验证](android-library/待验证.md)。

> [CT-82～88 合并复测](android-library/ct82-88.md)记录双端 Android 6 / 7 登录验证、窄窗引导、搜索统计、同名识别、直播缓存和再次观看排序。

> **2026-12-27 · [CT-74～81 合并复测](android-library/ct74-81.md)**　旧电视系统上首登及已登录重启、双端逐源搜索、配对备注、网络回退及播放器生命周期。后续见[计划](android-library/TODO.md)。

> **2026-12-27 · [CT-67～73 合并复测](android-library/ct67-73.md)**　同步冲突、换线、弹幕、直播、设置、旧版盘点和容器恢复。下一轮先查 Android 6.0 / 7.0 TV 登录后首页遥控，详见[计划](android-library/TODO.md)。

> **2026-12-27 · [CT-60～66 合并复测](android-library/ct60-66.md)**　两端直播、起播与续播、高密弹幕、大库内存、设置交互、Docker 回滚和安卓原位升级。[剩余事项](android-library/TODO.md)和[真机回填](android-library/待验证.md)单列。

> **2026-12-26 · [CT-37 电视免填网站扫码与 MuMu 复测](android-library/ct37.md)**　同一局域网下，TV 登录页左侧自动出码，已登录的手机或平板扫码带入网站和账号。异网扫码仍可选。原 8787 已补齐两项电视互联迁移。

> **2026-12-26 · [CT-25 双 Web 管理台](change-log.md)**　Worker 和 Go 共用蓝白与深色界面。点击右上角太阳或月亮切换，在账户菜单恢复跟随系统。[验收用例](acceptance-tests.md)

> **2026-12-26 · [CT-24 Go 自托管数据站](web-go.md)**　与现有 Web 共用 Vue 页面和迁移文件。提供[源码构建、Docker 和离线安装说明](../../web-go/README.md)。

**真机测试交接**　[CT-23 播放器与 CT-22 电视互联待验证清单](android-library/待验证.md)含安装包核对、测试环境、操作步骤及回填模板。

> **2026-12-26 · [CT-23 播放器性能与稳定性](android-library/ct23.md)**　手机、平板和 TV 已分别构建。TV 连续快进快退按 250 毫秒合并。手机原 44 处写入与两端主线程阻塞续查完成。当前开发包用 `dist/` 下的手机 0.7.36、TV 0.7.27，真机 CT23-01～17 待回填。

> **2026-12-26 · [CT-22 扫码登录、电视遥控与节目推送](android-library/ct22.md)**　Android 手机、平板和 TV 开发包已构建。跨账号局域网配对、远程仅保留最新一条、启动领取一次及手动领取见本条。旧站启用新接口需按文件名增量升级 `0012_tv_login.sql`、`0013_lan_pairs.sql` 和 Worker。

> **2026-12-24 · [CT-28～36 双端交付与复测](android-library/ct28-36.md)**　手机和平板 0.7.36、TV 0.7.27。线路实播、备用标识、弹幕、网盘授权、观影恢复、设置清理和更新通道。参见 [Old 功能对照](android-library/ct36.md)。

> **2026-12-24 · [CT-27 网页回收站与订阅去重](android-library/ct27.md)**　管理员可恢复采集更新移除的线路与手动移除的自定义线路。启停保留列表位置。

> **2026-12-24 · [CT-26 管理员统一配置影视元数据](android-library/ct26.md)**　全站大会员设备统一继承，网页按角色显示设备或元数据页签。网盘仍按账号隔离。

> **2026-12-24 · [CT-25 管理员仅限网页，网盘按大会员隔离](android-library/ct25.md)**　原 8787 已升级至 0014。两台 MuMu 已改用同一大会员。

> **2026-12-24 · [CT-24 UC TV 扫码](android-library/ct24.md)**　现有 Web 共七项支持扫码，UC TV 为普通 UC 的可选加速。

> **2026-12-24 · [CT-23 Web 网盘扫码](android-library/ct23-drive-qr.md)**　网站增加六种网盘扫码添加和替换，沿用 CT-22 客户端。

> **2026-12-24 · [CT-22 网站网盘与影视元数据](android-library/ct22-drives.md)**　该阶段的开发包、配置入口、部署前提、网盘优先级和验证范围。

> **2026-12-24 · [CT-21 手机和平板弹幕复测](android-library/ct21.md)**　包含《嫁金钗》与旧版对照、来源选择和移动端开发包摘要。
>
> **2026-12-24 · [CT-20 播放、追剧和设置回归](android-library/ct20.md)**　含账号追剧接口、电视开发包和上轮 MuMu 专项验证。

> **2026-12-23 · [Android 设置重排](android-library/settings-native.md)**　手机、平板与电视的设置候选包、平台差异及未验范围见本条。网站接口不变。

> **2026-12-22 · [CT-10 至 CT-15 实施与复测](android-library/ct10-15.md)**　[确认稿](design/cloudtv-review.html)已在安卓端实现。可播放卡片直达播放器。Web 增加直播及按账号配置的影视元数据。联调继续使用已有 8787 及用户的采集来源。当时的包和测试范围见该记录。

> [AL14 第二阶段](android-library/al14-phase2.md)　当前 Android 产物与设备结果使用 phase2 标签。双端长播通过，存储候选仅在隔离副本测试。

> [AL14 新会话交接](android-library/al14-handoff.md)　从已提交的 AL14 进度继续，S1 本地通过，S2～S6 分项接续。

> [AL10 多集连播、跨线路续播、下架恢复与封面](android-library/al10-series-recovery.md)　按集独立保存，跨站关联需先确认同版和集号，来源不可用时保留原记录。封面在客户端按需补全。

> [AL09 本地网站真实订阅双端联调](android-library/al09-local-sync.md) 记录 0007 迁移、观影同步开启、双向播放、冲突及修复验证。

> CT-03 / AL08　[上游合并、TV 打包修复与双端联调](android-library/integration-2026-12-20.md)。手机 0.7.35 与 TV 0.7.26 安装启动通过。网站下发 type 3 CSP 线路的适配与播放独立验收。

> 2026-12-20　[两端阶段验证与容量复算](android-library/verification.md)。此为早期记录。后续打包与联调结果见 AL08～10。

> 当前任务为 [安卓观影升级](android-library/README.md)。两端分批开发和验证。Web 已本地交付，详见 [接入说明](web-sync/client-integration.md)。

[Android 手机、平板与 TV 改造设计](design/README.md)与[早期交付报告](android-delivery-2026-12-19.md)保留托管订阅的设计及实施背景。TV 打包已恢复，跨端同步和实际播放已在模拟器验证。实体设备稳定性仍待验收。

2026-12-19 起恢复客户端开发。首批完成 Web 审查并推进 Android 手机、平板与 TV 的托管订阅。当前处于本地验证阶段。

| 要查的问题 | 文档 |
|---|---|
| Web 页面、角色、采集和发布完成到哪里 | [Web 审查](web-audit.md) |
| 客户端调用什么接口，有哪些契约差异 | [接口档案](api-contract.md) |
| 应实现什么，按什么顺序做 | [需求和业务规则](requirements.md) |
| 哪一端完成到哪里，下一项做什么 | [平台矩阵](platform-matrix.md) |
| 如何复现，什么结果才算通过 | [验收用例](acceptance-tests.md) |
| 每轮改变了什么，验证证据在哪里 | [变更记录](change-log.md) |

沿用[原设计](../cloudtv/01-refactoring-design.md)与[验收板](../cloudtv/06-acceptance-ledger.md)的发布门槛。[Web 优先记录](../cloudtv/09-web-first.md)的暂停安排已结束。发生冲突时，按当前实现、可复现实测及本档案中的最新决策核对差异。

每次以需求编号关联实现、平台状态、测试与变更记录。新增或修改协议须核对 Worker、契约和实际响应，分别记录现有能力与目标行为。手机和 TV 都验证稳定后再安排其他平台。每个客户端单独记录构建、交互、回归、设备和未通过项。

### Web 观影同步交付 · 2026-12-19

本地 Web 服务端已可联调；Android、TV 等平台尚未接入。 [实施及验收](web-sync/implementation-report.md)。
