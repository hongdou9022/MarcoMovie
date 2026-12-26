# CloudTV 客户端升级档案

> **2026-12-26 · [CT-25 双 Web 管理台](change-log.md)**　Worker 和 Go 共用蓝白与深色界面。点击右上角太阳或月亮切换，在账户菜单恢复跟随系统。[验收用例](acceptance-tests.md)

> **2026-12-26 · [CT-24 Go 自托管数据站](web-go.md)**　与现有 Web 共用 Vue 页面和迁移文件。提供[源码构建、Docker 和离线安装说明](../../web-go/README.md)。

**真机测试交接**　[CT-23 播放器与 CT-22 电视互联待验证清单](android-library/待验证.md)含安装包核对、测试环境、操作步骤及回填模板。

> **2026-12-26 · [CT-23 播放器性能与稳定性](android-library/ct23.md)**　手机、平板和 TV 已分别构建。TV 连续快进快退按 250 毫秒合并，最新开发包在 `dist/ct23/`。真机长播与弱网结果待回填。

> **2026-12-26 · [CT-22 扫码登录、电视遥控与节目推送](android-library/ct22.md)**　Android 手机、平板和 TV 开发包已构建。跨账号局域网配对、远程仅保留最新一条、启动领取一次及手动领取见本条。旧站启用新接口需增量升级 0012、0013 和 Worker。

> **2026-12-24 · [CT-21 手机和平板弹幕复测](android-library/ct21.md)**　包含《嫁金钗》与旧版对照、来源选择和移动端开发包摘要。
>
> **2026-12-24 · [CT-20 播放、追剧和设置回归](android-library/ct20.md)**　含账号追剧接口、电视开发包和上轮 MuMu 专项验证。

> **2026-12-23 · [Android 设置重排](android-library/settings-native.md)**　手机、平板与电视的设置候选包、平台差异及未验范围见本条。网站接口不变。

> **2026-12-22 · [CT-10 至 CT-15 实施与复测](android-library/ct10-15.md)**　[确认稿](design/cloudtv-review.html)已在安卓端实现。可播放卡片直达播放器。Web 增加直播及按账号配置的影视元数据。联调继续使用已有 8787 及用户的采集来源。现行包和测试范围以本条为准。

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
