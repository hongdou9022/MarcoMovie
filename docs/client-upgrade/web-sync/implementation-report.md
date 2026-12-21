# CloudTV 原生观影数据同步 · 实施报告

分支：`cloudtv`。Web 工作基于前一轮 Android 提交 `3c0184c190adc06f2be9bbe42ae45fd0fa39a0c2`；**本轮 Web 仅本地修改，无提交、推送、部署或线上迁移**。原有客户端工作区变动、其他需求档案和本地资料未回退。此次不开发客户端、Web 前台/后台观影页面或 WebDAV，不改设置数据模型。

| 工作包 | 实际交付 | 验证边界 |
|---|---|---|
| W01 接入 | 原有 auth 中间件+当前设备和账号状态，原生 bearer 才有权限；native me 增 revision，capabilities 增独立能力门 | 撤销、改密、禁用、账号隔离、永久删除级联；浏览器和管理员无法跨账号查看 |
| W02 持久层 | D1 添加列族式实体、账号计数/清空水位、设备水位、回执、孤立候选、索引/事务断言 | 本地空库、从 0006 升级；最后一步触发 D1 错误也不会部分写入 |
| W03 接口 | state/sync/snapshot，0–8 操作、游标下界/高水位、每页≤100、带签名的 30 分钟设备绑定令牌 | 账号/设备/使用方式绑定；翻页时变动在上界后补拉收敛；无变化不造业务版本 |
| W04 裁决 | media.upsert/merge；source.bind/unbind；favorite.add/remove/pin；history.update/hide/remove/clear；progress.update/complete/restart/clear，共 15 个 | 来源下架保留、合并、seek/takeover/restart、删除保护、限额及并发；无最后写覆盖 |
| W05 验证 | 单测、契约重生成、Worker/D1 集成、Edge 后台回归、满额负载、网站预算和发布前 dry-run | [功能验证](verification-report.md)、[容量与配额](cloudflare-capacity-report.md)；没有预发布或生产账单验证 |

## 主要文件与决策

- `web/migrations/0007_library.sql`：五张观影数据表，以 user_id 为根；`library_entities` 的六类行分别代表 media/alias/source/favorite/history/progress，种类与键组合隔离、自然键索引保证唯一；无需六张表 UNION 全扫。无用户条目时读 state 不建数据。站点线路删除不关联删除观影资料。回执只存摘要、判定、必要别名；不保存请求原文。
- `web/worker/src/library/model.ts, plan.ts, service.ts, routes.ts, maintenance.ts`：输入白名单/目标冲突；业务终态与配额策略；账号和设备生效检查/事务/分页；三个路由；有界清理。提交时再验证账号身份、账户版本、删除和设备水位。提交竞争重新规划一次；仍冲突时返回可重拉的 409。每设备每分钟最多 120 个新写批，已有回执先重放，不用限流把客户端困在重试中。
- `web/worker/src/auth.ts, common.ts, index.ts, feeds.ts`：接入现有错误/认证/五分钟任务；每日采集按配置集合入队，不变线路不重写和不重复发布。TV 领取时按过期索引查候选，不扫描整月会话。业务主体、订阅发布规则、站点排序/沿用与本机播放接口不变。
- `web/scripts/generate_contracts.py, library_contract.py`、`web/contracts/openapi.json, library-v1.json, fixtures/library-sync-v1.json`：统一生成器与原生示例，补全原本已有的接播续租路由；不把观影库字段混入 settings-v1。
- `web/tests/library-{harness,contract.test,races,capacity,budget}.mjs`、`library.integration.mjs, library-storage.py, worker.integration.mjs`：使用真实本地 Worker/D1 绑定与合成账号；容量负载单独统计已有网站，测试专用端点不进入生产打包。详情命令见验证报告。
- `scripts/check_public_content.py`：只为两份既有 Android URL 解析测试登记其已审查的三个精确回环/保留域合成 authority；不改任何客户端、全局域表或敏感值规则。
- `docs/client-upgrade/{requirements,platform-matrix,acceptance-tests,api-contract,change-log}.md` 与 `web-sync/` 相应设计章节在分阶段施工时同步更新。本次保留既定产品规则；物理表、索引、事务守卫、批量 SQL、独立能力门属于实现选择。人工部署与真机联调仍是独立阶段。

## 交付结论：十个问题

1. **实现范围**：W01–W04 规定的 Web 端接口、15 操作、存储、冲突与隔离均已实现。W05 本地部分已执行；不把客户端或线上环境列作已验收。
2. **测试**：逐条结果及失败处理见[验证报告](verification-report.md)。本地 API/数据库/浏览器回归不代表跨端操作已上线验证。
3. **剩余问题**：旧版前台配对 TV 高频轮询、网站旧数据长期累积以及 Workers 线上 CPU 都是具体上线风险；默认 60 秒不保证严格满足模块内部写入预算。
4. **10 人正常使用**：在报告列明的观看时长、设备占比、采集频率、元数据增长与账号无其他高负载应用前提下，模型支持免费计划。不能据本地结果承诺每种使用习惯都免费。
5. **10 人重度**：存在风险。短间隔、10 台配对 TV 长时间前台、频繁切集/发布、初始化同时进行均会压缩余量；10 台配对 TV 全天前台，仅查询配对和领单就超过免费请求数。
6. **先遇到哪个上限**：心跳/切集密集时是 D1 写；配对 TV 长时间前台时，Workers 的每日请求上限先到。CPU 是最重要的未实测硬门槛。
7. **同步间隔**：保留设计默认 60 秒；若部署必须长期守住 2 万新增写入/日，建议经客户端配置评估 90 秒，且紧急事件仍立即发送，不削弱回执及保护。重度/旧轮询另计。
8. **进一步优化**：已经定位并消除热点全扫描、无变化采集重写。建议接入后对无意义轮询退避，监测长期旧元数据/对象增长，再决定保留策略；不以降低一致性换取预算。
9. **客户端可接入吗**：可以据[接入说明](client-integration.md)开发及隔离联调；不是 Android、TV 或其他端已具备该功能。
10. **必须补的验证**：真实 Worker CPU/duration、实际 D1 计费、R2/Queue/DO 指标和长期清理、时区定时、Web 预发布 smoke；原生离线队列/换号/开关/TV 焦点与真实接播。没有运行或创建模拟器；后续 Android 测试只用现有默认 MuMu。
