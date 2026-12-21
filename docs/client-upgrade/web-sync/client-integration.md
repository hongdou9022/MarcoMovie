# 原生客户端接入：观影库 v1

适用于 Android 手机、平板、Android TV 及后续平台。**服务端协议可联调，客户端尚未接入**。本轮不改客户端、订阅 UI 或 settings-v1。依据 [协议](protocol.md)、[场景](examples.md)、`web/contracts/library-v1.json` 和 `fixtures/library-sync-v1.json`；不要从订阅快照推断收藏状态。

## 启动、离线与隔离
1. 登录走既有 native Bearer 和设备身份。以「站点规范化来源 + 不可变用户 ID」隔离实体、游标和持久队列；设备安装的序号不能与另一个设备共用。登出/换号立即取消在途任务，旧响应不能落到新账号。不得上传口令、地址、播放流、Cookie、播放器日志或手工订阅。
2. 从 capabilities.librarySync 判断能力，读取 `GET /api/v2/me/library/state`（revision、minRevision、deviceSeq、counts、limits）。`GET /api/v2/me` 对原生会话的 libraryRevision 是提示，而不是必须每次播放前调用的门槛；网络异常继续使用本账号本地数据。服务器能力关闭返回 503，不当成退出。
3. 首次或 cursor 早于 minRevision 时请求 `GET /api/v2/me/library/snapshot?limit=100`。下一页仅传服务器发的 page，不修改、不同步给别设备。以 (kind,key) 幂等落盘；保留本地临时视图直到一轮完成，最后一页才保存 nextCursor，然后从这个上界再拉增量。如果翻页期间某条记录被修改，它可能只在补拉中出现。无效/过期令牌重新启动该轮，不清空未送达队列。
4. 已有游标：`POST /api/v2/me/library/sync`，空拉取最短请求 `{"schemaVersion":1,"cursor":0,"operations":[]}`。零操作不传 batchId/deviceSeq。增量含 deleted；快照不包含已删除项。空数组不是注销，也不是无条件清空数据库的指令。

## 写入、重试与播放
- 每个写批 1–8 项、一笔事务；每个具体目标最多一次，作用域清除和影片合并独立批次。新操作在当前账号内先持久化 batchId(UUID)、deviceSeq=上一次确认序号+1、实体 baseRevision 与 observedRevision。相同请求丢失回执只重发同一批：不要重新生成 ID/序号。若回执已过 7 天，以持久设备水位+服务器数据核对用户意图，不盲目重放。
- 同一播放会话合并为最新位置，服务端当前推荐 90 秒。暂停、退出、明确 seek、重播、完成应及时同步；不要每帧请求。seek/complete 不能被旧心跳覆盖；新设备 takeover 用最新 entity rev、原 position、新 playSessionId、sessionSeq=1；restart 明确从零。等位置高序号不制造业务版本，较低的后到包仍过期。不要按客户端时间进行最后写覆盖。
- 过渡期间旧服务可能声明 60 秒。客户端从 capabilities.librarySync.progressIntervalSeconds 读取推荐值，兼容 60 和 90 秒，升级服务后按新值执行。旧客户端若将 60 写死，仍可能按原频率请求，需单独升级。协议 schemaVersion 保持 1，写入语义不变。
- 跨线路沿用同一已确认媒体，不以同名重合强制合并。来源键只用 lineId/vodId/editionId；候选由客户端判定，确认/验证后才 bind。不同季、时长明显不匹配、已有进度不一致应分开或请用户选择。合并按服务端 receipt.mediaAliases 更新本机引用；原线路下架不删除影片、收藏、历史、进度。
- 500 收藏/10 置顶/单影片 5 来源不静默挤出；历史最多 200、分集进度 5000；服务端受保护的继续播放记录不能替普通容量腾位。返回 quota_exceeded 显示哪项已满。不要把收藏删除解释成清空历史或播放进度。

| 状态 | 客户端动作 |
|---|---|
| 400 / 413 / 415 | 校验 JSON 类型、操作字段、分页令牌及包体；修改后按最新状态组新操作，不无限重试。 |
| 401 / 403 | 沿用既有续期/授权逻辑；确认为撤销/换号时隔离本地凭据和队列。浏览器未获原生权限。 |
| 409 snapshot_required / page_expired | 重取全量，补拉增量。已确认 receipt 即使同时需快照，也先记回执、保留补拉状态。 |
| 409 sequence_gap / sequence_replayed / batch_reused | 重新读取本设备水位、核对已确认批次；不能改旧 batch 的负载。 |
| 409 conflict / identity_conflict | 按最新实体基线重算，必要时展示用户选择；不要静默覆盖。 |
| 429 / 503 / 断网 | 尊重 Retry-After，指数退避加抖动，保留本地数据；后续稳定恢复。 |

客户端统一开关默认开启。关闭期间只本地操作；重开先拉云端，再询问是否合并仅本机的新数据，默认不上传。WS-T11、真机恢复、TV 遥控器上的冲突确认仅能由后续客户端交付验收。网站无相关管理页、无跨账号管理员 API，也不做 WebDAV 同步、影视站搜索或视频代理。
