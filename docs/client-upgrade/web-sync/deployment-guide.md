# 数据库迁移与启停手册

**本轮仅本地验证。没有远程迁移、部署、真实账号压测或 Web Git 推送。** 不要把仓库示例 binding ID 当作真实线上资源。

## 本地验证
在 `web/` 用锁文件执行 `npm ci`，依次执行 `npm test`、`npm run typecheck`、`npm run test:integration`、`npm run test:browser`、`npm run test:capacity`、`npm run preflight`。根目录三项守卫见 [验证报告](verification-report.md)。测试自动创建隔离的本地 D1/模拟 R2、Queue、DO；不要传入生产数据、正式账号或持久化目录。手工演练可用 `npx wrangler d1 migrations apply cloudtv-local --local`。禁止以 `--remote` 代替本地命令。预检使用 dry-run，不代表部署。

## 需要单独批准的发布顺序
1. 值班人核实目标账号、环境、D1/私有 R2、Queue/DLQ、SQLite Durable Object、一个 5 分钟 Cron 及绑定；备份并验证恢复点，记录旧版 Worker 标识及现有用量。在数据量相近的预发布库先测索引创建时间和锁占用。
2. 保持 LIBRARY_SYNC_ENABLED 关闭；先按现有顺序应用迁移至 `0007_library.sql`。它新增带外键的观影表/触发器/索引、及原有轮询与定时查询的索引；不导入旧 WebDAV 或客户端数据，不改旧主体数据。验证旧账号、订阅、轮询、队列和定时业务仍正常。
3. 将独立、足够熵的随机密钥存入目标环境的 secret 管理器（建议至少 32 随机字节编码成文本），绑定为 `LIBRARY_PAGE_SECRET`，不要复用账号、快照或其他 secret，不要把值提交或打印。发布兼容 Worker 后，只有显式字符串 `LIBRARY_SYNC_ENABLED=1` 且密钥长度至少 32 字符才开放。现有 STAGE/CATALOG_KEY、DB/SNAPSHOTS/JOBS/PUBLISHER 等保持原职责。默认关闭。
4. 使用两个合成账号、三种原生设备在隔离预发布执行 [验证矩阵](verification.md)，特别是跨账号、回执丢失、撤销、5000 进度、权重/沿用、旧 TV 配对、采集发布和 00:00 时区。校验 D1 dashboard 实际行数、P95/P99、CPU >10ms 错误、limit、R2、DO、Queues/Wakeups、Cron 失败/重试，观察至少一个采集周期及 GC 周期；未达到门槛不要正式开放。
5. 客户端版本必须先识别能力门和错误码。上线后记录告警阈值（全站 50k D1 写/日内部目标、模块 20k、Workers 50k 请求预警），检查剩余免费额度与账号内其他应用，不对真实服务跑负载。

## 回退
先关闭 `LIBRARY_SYNC_ENABLED`：capabilities 转为 disabled，新路由拒绝服务，GC 同步停止，原数据与已存回执保留；客户端应退避并保留队列。若必须回退 Worker，将其移回已确认兼容旧版，**不 DROP 表、不清空 D1/R2、不改设备或用户**。恢复原 Worker/能力后先核对 state/水位；超出回执或删除保留期按协议快照补拉。仅轮换分页密钥会使在途页令牌失效，可重新发起快照；不会解密/丢失业务数据。生产恢复只能在独立批准、校验副本后进行，不是日常降级步骤。


### AL14 原生来源确认与撤销 / 容量副本复核
AL14 的单库空间门仍失败（350,000,000 B）；冻结契约不等于开放账号。紧凑索引副本尚没有整个 Worker/D1 带负载演练，禁止直接把副本实验转成线上迁移；生产远程还原、账单和 CPU 另需授权。


### AL14 双端设置请求根因与容量复验
即使紧凑空开候选兼容所有已测 Worker 读写并低于目标，也不等于旧库可原地重排；本机实测影子表共存时已至少 730,984,448 B，禁止把试验 DDL 用于现有测试或生产实例。
