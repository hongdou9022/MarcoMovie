# W02　D1 存储、并发与容量设计

## 1. 数据库落点

沿用 env.DB。当前迁移到 0006，建议新增 web/migrations/0007_library.sql，若已被占用顺延。保留原文件及生产绑定。所有业务主键、外键和唯一约束都包含 user_id。由 users.id 级联清理，不能以用户名、站点名称或设备 ID 代替用户。无需旧用户导入。

下表为逻辑结构，允许等价物理实现。文本 ID 用 TEXT，版本、计数、时间、布尔值用 INTEGER，布尔加 CHECK。所有面向设备的实体行具有 user_id、revision、updated_at、deleted_at，删除列为空表示有效。D1 行写入计费包含索引，避免在频繁变化的播放位置上建索引。

| 表 | 主键和必要列 | 不变量 |
|---|---|---|
| library_state | user_id 主键，revision、min_revision、favorite_count、pinned_count、history_count、progress_count、history_clear_rev、progress_clear_rev | 初始全 0，0 ≤ min_revision ≤ revision。计数有上下限。无数据的 state 读取不建行 |
| library_media | (user_id,media_id)，title、year、media_type、season、external_ids_json、merged_into、progress_clear_rev | merged_into 是同账号有效规范 ID，不能自指。合并后的旧键保留为别名，参见下文 |
| library_sources | (user_id,source_id)，media_id、line_id、vod_id、edition_id、match_type | 同账号活跃 (line_id,vod_id,edition_id) 唯一。来源仅存稳定引用。line_id 不与 lines 做删除级联 |
| library_favorites | (user_id,media_id)，added_at、pinned_rank | 有效置顶位置 1～10，局部唯一索引；删除后释放位置 |
| library_history | (user_id,media_id)，edition_id、episode_id、line_id、watched_at、hidden | 每部一条，隐藏仍占历史数；按服务端接收的有效观看事件排序，离线旧事件不得挤掉新记录 |
| library_progress | (user_id,progress_id)，media_id、edition_id、episode_id、position_ms、duration_ms、completed、play_session_id、session_seq、intent_rev、last_device_id | 唯一 (user_id,media_id,edition_id,episode_id)。以稳定 progress_id 标识变化，不能把站点 ID 当作分集 ID |
| library_operations | (user_id,device_id,device_seq)，batch_id、request_digest、applied_revision、result_json、expires_at | 同设备 batch_id 唯一。只保留最小回执及必要别名，不存请求原文或整个返回页，7 天后分批清理 |
| library_devices | (user_id,device_id)，last_seq、last_batch_id、last_digest、last_applied_revision | 本设备已确认序号水位，与短期回执分离。普通退出、改密、续期和清理回执不能重置。核验设备确属该账号 |

设备引用需校验同一 user_id，若用组合外键先核对原 devices 的唯一索引。媒体子表引用 (user_id,media_id)。业务删除写墓碑；物理清理时先子后父，不能级联移除仍需同步的删除标记。账号永久删除时所有观影表和临时任务随账号清理，旧引用不会被同名新用户接管。

### 别名、删除和键稳定性

- 合并把旧媒体行转为 merged_into，清除冗余展示字段并保留旧键。增量同时发出旧 media 删除和 alias 新值，两者共用 revision 但 kind 不同。完整快照只发当前主体及仍有效的别名。客户端按别名改写引用，不能因旧媒体删除顺带清掉已移到目标的进度。
- 同账号下已有别名直接解析到最终主体，合并时压平，不建立环。别名在目标仍有有效资料时保留。若最终删除，先产生 alias 墓碑再按保留期清理。媒体、映射只允许依附有效收藏、历史或进度，禁止上传搜索结果批量建库。无关联主体在清理时生成可下发的墓碑。
- 收藏和历史按 mediaId 定位，进度与来源使用行 UUID。重新添加同一进度可复用旧行并推进版本。两个来源合并后的重复行分别发删除和保留变化。对 tombstone 清空非必要资料，保留冲突所需的键、版本与删除时间。

## 2. 读写路径

### 一次提交的事务边界

1. 身份校验后只读取该账号的状态、设备水位、对应批回执和触及的实体。先算规范化请求摘要，检查去重，再校验增量游标和业务基线。相同批次的摘要包含 schemaVersion、设备序号、batchId、cursor 和有序操作及全部业务字段，排除分页大小。规定递归按键名排序的 JSON 序列化，数组保持顺序。
2. 已有同批回执且摘要与序号相同，返回原判定，不重新计算操作。不同负载复用同 batchId 返回 409 batch_reused。旧序号若无可用回执返回 409 sequence_replayed，并给出当前水位，绝不重新执行。即便七天后仍有最后一批摘要，也不凭其重建缺失的别名结果。跳号返回 409 sequence_gap。
3. 针对实际读到的版本 R 计算终态、受影响行和计数差。不能把客户端传来的旧 cursor 直接当成数据库当前版本。无冲突的其他设备写入允许合并。一次有业务变化的原子批统一分配 R+1，所有受影响行（含淘汰、别名和墓碑）共用这一版本。
4. 使用一个 D1 DB.batch 提交。先按需 INSERT OR IGNORE 初始化状态与设备行，再用数据库约束守卫复核账号启用、会话未撤销且未过期、session_version、设备未撤销、原状态版本和最小版本、设备序号、限额和必要身份条件。之后写实体、计数、版本、水位和幂等回执。同一批末尾清掉临时守卫。可参考 0003 与 0006 的有名 CHECK 守卫；不要复用其错误码。
5. 条件 UPDATE 未命中返回零行不代表事务失败。守卫不满足必须触发 SQL 错误令整批回滚，或用等价的全批条件写入并核实结果。不得先写业务后再单独更新版本；不得从 Worker 手动跨调用 BEGIN 和 COMMIT。并发失败先重读回执，若仍是新操作且预算允许最多重新计算一次，否则返回可重试的 409 conflict。失效会话必须走鉴权错误。
6. 空拉取零写入。内容相同的合法新批只推进水位和回执，无业务 revision。连续进度上报不要每次重写影片、来源与历史。对无变化播放心跳，客户端应直接跳过。独立验证响应丢失后重放、相同批同时到达、两台设备争抢最后一个名额。

D1 的 batch 会按顺序执行同一事务，批内异常会回滚，见 [Cloudflare D1Database.batch](https://developers.cloudflare.com/d1/worker-api/d1-database/)。本项目应在本地真实绑定验证，不能只靠 mock。

### 查询与分页

- 各实体按 (user_id,revision,稳定键) 建索引。按 kind 的固定分支取按键排序的变化，使用 UNION ALL 或等价有界查询。限制每个分支的扫描范围后再归并。若 media 行能同时投影删除和别名，两个 kind 都须参与分页。
- 读取 H、minRevision、会话有效性与当页内容使用同一 SQL 读视图或同批一致读。首轮把 H 固定为这次查询得到的值，后续严格使用令牌 H。分页读不查询其他账号数据。返回正文建议上限 256 KiB，按完整变化条目截断且留下一页，分页边界使用最后实际返回的元组。单条不能因长度超过页预算而被跳过。
- 历史按 (user_id,watched_at,media_id) 定位最旧记录，来源按 (user_id,media_id) 定位。优先给有效记录使用局部索引。进度回收只在接近配额时查候选，不为每次心跳重复全量计数。通过 EXPLAIN QUERY PLAN 和 D1 meta 校验读放大。

## 3. 清空、过期和维护

- history.clear 以及 progress.clear 的范围见 W04。清空操作在事务内核对当前范围版本，设范围删除水位，逐条标记或使用等价的范围失效机制。若采用范围失效，必须让所有老游标在跨过清空版本时强制快照，不能只隐藏在服务端。禁止循环发 5,000 条 SQL。大范围清空可在同一事务推进 minRevision 到清空版本、切换逻辑代并归零相应计数，物理删除分批执行。此时提交者也要拿到回执后重建快照。
- 删除标记至少保留 90 天。清理前将 min_revision 推进到被物理清理的最高删除版本，推进和清理同一事务完成。携带更早基线的旧待办应保留其观察版本，由 W04 判断能否自动重放。网站无授权失效时不得因长期离线清空客户端数据。
- 现有每五分钟任务中按索引查到期记录，建议单轮选一个账号、最多处理 100 行并轮转，监测积压，必要时分轮扩容。清理自身要幂等。待处理回执以 expires_at 索引查找。清理孤立媒体、别名和来源时也须遵守同账号版本竞争和计数一致性。不要让每次播放请求承担全表过期清理。
- 控制滥用与占用。空批不得写日志行；限制无意义高频提交，重放不续回执期限。维护统计只记数量、耗时、请求代号和错误类别。禁止保存播放地址、用户原始搜索词、凭据或敏感日志。

## 4. 免费额度约束

按 [D1 限制](https://developers.cloudflare.com/d1/platform/limits/)，免费计划单库 500 MB，每次 Worker 调用最多 50 次 D1 查询，每条查询最多 100 个绑定参数。按最坏路径计入认证、守卫、读前校验、事务、重试和变化页；内部目标常规请求低于 30 次查询。使用有界 JSON 输入、json_each 和集合写入，不要按每条操作循环十几次。依据 [Workers 定价](https://developers.cloudflare.com/workers/platform/pricing/)校验每次调用 10 ms CPU 的适配性。

按 [D1 定价](https://developers.cloudflare.com/d1/platform/pricing/)，索引也会增加写入计量。以 10 人每天各 4 小时、每分钟一批计算，普通进度每天约 2,400 批。若每批计费 8 行，仅这部分就会达到 19,200 行。W05 必须测实际值，包括守卫、去重、过期删除和索引维护。若超出目标，优先优化守卫及日志写入、合并无变化心跳，再评估 90～120 秒间隔。不得以降低数据一致性换额度。

### W02 存储与事务 · 2026-12-19

已实现增量迁移 `0007_library.sql`，不改旧迁移。使用按账号分区的实体表与可索引的判别类型，等价表达六类变化；外键处理账号删除，状态、自然键、置顶位、事务守卫及有界清理分别落库。空读不建行。验证：计划本地 SQLite 0006→0007、D1 集成及迁移重入，无线上操作。


### AL14 原生来源确认与撤销 / 容量副本复核
AL14 原有 0007/0008 布局：十账号极限物理文件 508,936,192 B，压实后仍 470,851,584 B。只在隔离副本验证行存与紧凑索引组合 314,118,144 B，10 账号×分页/同源/精确自然键三条查询结果一致；尚未证明全套查询计划、行计费、迁移峰值和回滚。因此不落 production schema，也不调整既有用户配额。


### AL14 双端设置请求根因与容量复验
物理副本 B/C 结果分别 348,086,272、334,389,248 B。C 对相同 UUID 不同 owner 确认站内只返回本账号内容；仍不改原表与原始生产查询，候选 schema 仅在临时测试副本生成。摘要、三种索引变体、影子复制峰值、留存页数见 al14-evidence/al14-identity-restore.json。
