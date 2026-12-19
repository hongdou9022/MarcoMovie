# CloudTV 客户端升级档案

> 下一阶段交接为 [Web 观影数据同步](web-sync/README.md)，仅完成设计。原 Android 任务独立推进。

**当前交接入口：[Android 手机、平板与 TV 改造设计](design/README.md)。** 本阶段以网站作为唯一订阅来源。已在两个 Android 工程实施，手机和平板可安装测试，TV 正式打包受阻。以[分端实施与实测交付报告](android-delivery-2026-12-19.md)为最新状态，未完成跨设备验收。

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
