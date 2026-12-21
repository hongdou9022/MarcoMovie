# W03　原生观影同步接口契约 v1

所有路径以 /api/v2 开头。三条新路由仅接受已登记且有效的原生设备 Bearer 会话。服务端从 actor 取账号与设备，不接收 userId、deviceId、角色或用户路径参数。写入使用 application/json。时间为 UTC Unix 毫秒；位置与时长为毫秒；序号和版本为非负安全整数。ID 使用 JSON 字符串。错误沿用 {error,requestId}，以下字段为允许的业务扩展。所有响应 private, no-store。

## 1. 接口总览

| 方法及路径 | 行为 | 读取与写入 |
|---|---|---|
| GET /api/v2/me/capabilities | 扩展 librarySync，保留既有字段 | 功能未就绪时不得宣告可用 |
| GET /api/v2/me | 原生响应增加 libraryRevision，网页不返回 | 不附带影片、数量或用户开关 |
| GET /api/v2/me/library/state | 获取当前账号版本、有效数量、固定上限及本设备写入水位 | 只读，首次没有行也返回 200 |
| POST /api/v2/me/library/sync | 原子提交一批操作，返回增量第一页；空数组只拉取 | 不按用户输入指定账号 |
| GET /api/v2/me/library/snapshot | 首次安装、版本过旧或本地损坏时分页读取当前有效记录 | 不接受任意用户、标题查询和站点搜索 |

能力对象的固定内容如下。limits 由同一个服务端常量产生，state 也用它。

```json
{
  "librarySync": {
    "enabled": true,
    "schemaVersion": 1,
    "maxBatchSize": 8,
    "maxPageSize": 100,
    "progressIntervalSeconds": 60,
    "limits": {"favorites":500,"history":200,"progress":5000,"pinnedFavorites":10,"sourcesPerMedia":5}
  }
}
```

enabled 表示服务能力。老服务缺少此对象时保留本地数据，停止调用新接口。只有部署迁移、路由与权限检查齐备后才开启；关闭服务能力时新路由返回 503 library_unavailable，客户端保留本地待办，不能把不可用解释成空片库。

## 2. 读取状态

```json
{
  "schemaVersion": 1,
  "revision": 108,
  "minRevision": 20,
  "deviceSeq": 12,
  "counts": {"favorites":128,"history":86,"progress":1250,"pinnedFavorites":3},
  "limits": {"favorites":500,"history":200,"progress":5000,"pinnedFavorites":10,"sourcesPerMedia":5}
}
```

revision 仅表示当前账号的观影数据变化，不与订阅、目录、偏好或其他用户共享。minRevision 是仍可增量同步的最早完整游标，等于它时仍允许增量。deviceSeq 是本设备上次成功提交的序号，未提交为 0。数量只计算有效行，读取时不全表计数。普通前台检查优先使用已有 /me 的版本提示，无需同时调用 state。

## 3. 双向增量

首次拉取请求可使用 {"schemaVersion":1,"cursor":0,"operations":[]}。有大量数据或游标失效时改走快照。cursor 为已完整应用的账号版本。写请求示例如下。

```json
{
  "schemaVersion": 1,
  "cursor": 108,
  "batchId": "10000000-0000-4000-8000-000000000001",
  "deviceSeq": 13,
  "operations": [
    {"type":"favorite.add","mediaId":"20000000-0000-4000-8000-000000000001","baseRevision":0}
  ]
}
```

- 写入批必须包含 UUID v4 batchId 与正整数 deviceSeq，序号只在同账号同设备下递增。首次为 1，以后等于 state.deviceSeq + 1。设备串行发送，批次持久化后再联网。丢失响应时原样重发，禁止先分配新序号。幂等单位为整个批次，操作用零基下标定位。
- operations 长度 0～8。空批禁止携带写入标识，无需占用序号；分页续拉只能为空批。一个原子批承载同一业务动作的相关操作，按数组顺序解释；不同业务动作分批排队。不得在同批对同一目标重复写入。media.merge、history.clear 和跨多行的清理操作单独成批。
- 每项可传 observedRevision 标识编辑时已应用的账号版本，离线基线规则见 [业务裁决](rules.md)。每项的 baseRevision 为编辑前该实体的版本，不是账号 cursor。不存在且从未观察到该键时使用 0；同批新影片可供后续项引用。已知删除后的重建使用墓碑版本；完整快照不含墓碑时遵循 W04 的已观察删除规则。
- 写入请求不接受分页令牌。可选 limit 为 1～100，默认 50。所有对象按白名单校验，不接受未知字段、重复实体操作或非有限数值。沿用 262144 字节硬限制，业务写请求建议控制在 64 KiB 内。
- 每批全部成功或全部回滚。任何一个业务冲突都不得留下半份影片、悬空收藏、部分计数或已消费的序号。失败后另一个无关待办可使用下个未消费的序号和新的 batchId；冲突批须重新构造。网络结果未知时必须先查清前一批结果。

### 成功响应

```json
{
  "schemaVersion":1,
  "revision":109,
  "nextCursor":109,
  "hasMore":false,
  "nextPage":null,
  "receipt":{"batchId":"10000000-0000-4000-8000-000000000001","deviceSeq":13,"appliedRevision":109,"replayed":false,"mediaAliases":[]},
  "changes":[
    {"kind":"favorite","key":"20000000-0000-4000-8000-000000000001","revision":109,"deleted":false,
     "value":{"mediaId":"20000000-0000-4000-8000-000000000001","addedAt":1797638400000,"pinnedRank":null}}
  ]
}
```

receipt 在只读请求时为 null。重复提交返回同一写入判定和 appliedRevision，replayed=true，变化页可以按当前数据重新生成。客户端先持久化成功回执和别名，再清除相应待办；清除不得覆盖请求期间产生的新编辑。别名数组元素为 {from,to}，均是该账号的 UUID。无业务变化的成功写入可以推进 deviceSeq，但不能制造新的观影 revision。

每条变化的 kind 为 media、source、favorite、history、progress 或 alias。key 为稳定不透明字符串，最长 256 字符，客户端按 (kind,key) 去重。媒体、收藏、历史使用 mediaId，来源和进度使用服务端分配的稳定行 UUID，alias 使用已合并的旧 mediaId。value 见 W04；deleted=true 时仅下发 kind、key、revision、deleted 和 value:null。客户端仅允许更高版本替换已应用的同键状态。使用服务端版本确定顺序，时间仅用于展示。

## 4. 增量与完整快照的分页算法

**同步使用版本上界和稳定排序键，避免翻页时跳过同一版本的记录。** 不用 OFFSET，不维持跨请求数据库事务，也不在 R2 为每个用户写长生命周期快照。

1. 初次增量以写入判定完成后读到的账号 revision 为上界 H，返回 revision=H。按 (revision,kind,key) 的升序读取 cursor < revision ≤ H 的当前行，包含删除标记。kind 用预先固定的 ASCII 字符串二进制顺序。一次最多 limit 行，查询多取一行判断是否还有下一页。
2. 首次快照使用 GET /me/library/snapshot?limit=50。单独读取 H，返回与 sync 相同的页结构但 receipt=null。只取 revision ≤ H 的有效记录，含有效别名，不返回删除标记。快照起点为 0，允许 0 低于 minRevision。所有页在本机临时空间组装，完成后替换已确认的云端视图，绝不覆盖待处理的本地编辑。
3. 有下页时 hasMore=true、nextCursor=null，nextPage 为服务端生成的不透明令牌，绑定用户、设备、schema、模式、起点、H、末行排序键和到期时间。建议用独立 Worker secret 与标准 Web Crypto HMAC 校验，禁止复用引导或目录密钥。令牌不含业务正文和明文凭据，禁止日志记录。设置 30 分钟有效期；过期仅重启本轮拉取。
4. 增量续页 POST sync 传相同 cursor、schemaVersion、operations:[]、page 和可选 limit。快照续页 GET snapshot?page=…&limit=50。严格校验模式、绑定、范围和末键，按大于上一元组继续。无更多记录时 hasMore=false、nextPage=null、nextCursor=H。只有完整落盘后才持久推进游标。
5. 翻页期间某行被改到 H 之后，可能不在该页出现。完成后立即从 H 增量补齐新增、更新和删除，直到追上已观察到的版本。服务端保证最终收敛，不承诺历史时点的一致快照。展示前暂存依赖关系，禁止把临时缺失解读为用户删除。频繁写入时可分轮追赶，避免无限阻塞首屏。
6. 每页用同一一致读检查当前 minRevision、当前版本和返回记录。增量起点低于 minRevision，或快照 H 已低于 minRevision，统一返回 409 snapshot_required。重新建快照，保留本地待办。已提交批重试先查回执，旧游标无法增量时返回 snapshot_required 并附已确认 receipt，不重复执行。

## 5. 错误与重试

| HTTP / error | 客户端处理 |
|---|---|
| 400 invalid_request、invalid_operation、invalid_page、unsupported_schema | 修正字段或客户端版本。不得自动丢掉本地数据。非法页令牌重启拉取 |
| 401 unauthenticated | 走既有会话单次续期，明确失效时停止旧账号任务 |
| 403 native_device_required、forbidden | 拒绝网页会话、无设备、错误作用域。禁止切换身份重试 |
| 409 snapshot_required、cursor_ahead、page_expired | 旧游标或未来游标先校对账号，重建快照。过期页从本轮起点重拉 |
| 409 conflict、identity_conflict、quota_exceeded | 返回 opIndex、实体类别、当前实体版本、可读原因和必要的同账号当前值；配额附 limit 和 count。不得附他人记录。整批未提交 |
| 409 sequence_gap、sequence_replayed、batch_reused | 校对 state 与本机队列，旧回执过期后核对实际记录；禁止把旧请求换新编号盲目重传 |
| 413 body_too_large、415 invalid_content_type | 控制请求体并使用正确媒体类型，不拆散需原子提交的动作 |
| 429、5xx 或超时 | 保留本地状态，遵循 Retry-After 或有限指数退避。提交结果不确定时只重试同批，避免重复修改 |

校验错误与业务拒绝不占用序号。HTTP 非成功一般不表示提交成功，唯一特殊情形是带已确认 receipt 的读页恢复错误。响应丢失不能按失败清队列。错误字段和联合类型需进入生成契约与夹具。

## 6. 客户端联调约束

开关关闭后停止新请求、重试及该设备的数据上报，其他类型同步照常。切换前有待办时提示保留待办或放弃，默认保留并暂停；已发请求可能已提交，保留待核对回执。关闭期间的新增观看数据仅本机保存，重新开启时先拉云端，提示是否合并仅本机产生的数据，默认不自动上传。选择合并才按原始基线逐项判定冲突。关闭不等于删除云端数据。

客户端本地约每 10 秒保存，云端连续播放建议 60 秒一次；暂停、退出、切集时去重补传。播放期间不强制跳至其他设备上报位置。私密空间、播放 URL、Cookie、请求头、文件路径及原始订阅永不进入此协议。该段供后续客户端实施，本次只用测试驱动器模拟。

### W03 原生协议 · 2026-12-19

已接入三个观影路由、能力开关、/me 的原生专属 revision。`library/{model,service,routes}.ts` 对分页用独立 HMAC 密钥，给端侧回执、游标与明确的冲突原因；未配置默认关闭。当分页期间变更时，用同一 H 完页再从 H 补拉，不宣称时间点快照。暂未部署，等待实际绑定回归。
