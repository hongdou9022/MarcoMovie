# W04　业务操作、跨线路身份与冲突裁决

## 1. 公共约束

每项必填 type、baseRevision。observedRevision 为产生编辑时已完整应用的账号版本，省略即等于请求 cursor。离线排队后 cursor 有变化时必须显式传原值。要求 0 ≤ baseRevision ≤ observedRevision ≤ cursor ≤ 服务端版本。若 cursor 已失效先取快照。重建以后 observedRevision 仍低于 minRevision 的待办返回 409 conflict，reason=baseline_expired。用户核对后明确重新操作才可设新基线，禁止批量改版本重发。

除非下文允许，编辑须命中当前实体 revision。首次创建用 0。删除标记仍在时，已见删除的主动重建可用墓碑版本，或用 0 且 observedRevision 不早于删除版本（适用于无墓碑的快照）。未见删除的新增、更新及重绑返回 deleted。删除命中最新值才生效，过时删除不得抹去后续重建。已删除且目标仍为删除可视为无变化。并发结果相同且不会覆盖更新的请求可无变化确认。实体版本不可用账号版本代填。

- mediaId、targetMediaId、sourceId、progressId、playSessionId 均为 UUID v4 小写文本。前两者和会话 ID 由客户端生成，来源与进度行 ID 由服务端分配。不同账号可使用相同键。
- editionId 和 episodeId 为 1～64 位 ASCII 字母、数字、点、短横线或下划线。推荐正片 main，电影 feature，剧集 s01e02。特辑、预告、剪辑版使用独立键。单季一主体，季未知不得推断为第一季。仅凭列表序号或名称不能跨站覆盖进度。无法确定时使用独立临时 UUID 作为版本键，保留单独记录。
- lineId 对应订阅所指向的稳定线路 ID，按现有发布器映射站点 key，移除一次发布器添加的 ct_ 前缀。vodId 为该线路不透明内容 ID。两者分别至多 128、256 个 UTF-8 字节，不能为空或含控制符。禁止 URL、查询凭据、播放串、文件路径、请求头及个人备注。校验所有嵌套字段，拒绝额外属性。
- 首次 media.upsert 必须同批产生收藏、历史或进度。来源关系不能单独维持空影片。普通观看不要求已有来源，原站下架时仍允许写入已有主体的进度。关系变更不级联删除观影数据。
- 时间 addedAt、watchedAt 使用服务端接受业务变化的时间。客户端时钟不参与冲突裁决。所有派生修改使用同一批次的 revision。下表未标可选的字段均须提交，null 与缺失分开校验。

## 2. 写操作清单

| type | 附加字段与 baseRevision 指向 | 成功条件和效果 |
|---|---|---|
| media.upsert | mediaId、title、year、mediaType、season、externalIds。基线指主体 | 完整替换展示资料。title 去首尾空白后 1～160 字符。year 为 null 或 1800～2200，season 为 null 或 0～999，mediaType 为 movie、series、variety、other。externalIds 为仅允许 tmdb、imdb、douban 的对象，值为 1～40 位字母数字或短横线。不得静默修改既有身份、季或强 ID |
| media.merge | mediaId 为旧主体、targetMediaId、targetRevision、confirmed=true。基线指旧主体 | 单独成批。用户确认且双方资料与关联数据均未发生未见变化才执行。返回别名 |
| source.bind | mediaId、lineId、vodId、editionId、matchType。基线指来源自然键 | matchType 为 confirmed 或 verified，分别代表客户端人工确认或强证据匹配。拒绝待定映射。新增时查当前账号有效线路；下架后不得新绑失效线路。同键指向不同影片返回 identity_conflict |
| source.unbind | mediaId、sourceId。基线指来源 | 仅删除该绑定，已撤下线路也能解绑。替换第 5 条时先解绑再绑定，整批失败则原绑定保留 |
| favorite.add | mediaId。基线指收藏 | 新增未置顶收藏。已有收藏不改变时间或置顶 |
| favorite.remove | mediaId。基线指收藏 | 取消并释放置顶位置，历史与进度保留 |
| favorite.pin | mediaId、pinnedRank。基线指收藏 | null 取消置顶，1～10 指定空位。已占用返回 rank_taken，不自动挪动别人 |
| history.update | mediaId、editionId、episodeId、lineId（可为 null）。基线指此片历史 | 在开播确认、切集或用户再次观看时更新最近一集，解除隐藏。只在有效播放事件时写，离线旧事件不得替换新历史。非空线路须与该主体版本的绑定一致 |
| history.hide | mediaId。基线指历史 | 从继续观看隐藏，仍在历史中，保留进度 |
| history.remove | mediaId、clearProgress 布尔值。基线指历史 | 删除该片历史。仅 true 时一并清除此片所有版本进度，需校验范围且单独成批 |
| history.clear | clearProgress 布尔值。基线指当前账号 revision | 单独成批，删除全部历史。true 同时删除账号全部进度。保留收藏 |
| progress.update | 下述播放字段及 intent。基线指该剧集进度 | 普通心跳、明确跳转或接管播放，执行第 4 节规则 |
| progress.complete | 同播放字段，不带 intent | 客户端确认看完，记录实际位置并标记完成，禁止用时长自动填充未知位置 |
| progress.restart | 同播放字段，不带 intent | 明确重播，必须新会话、sessionSeq=1、positionMs=0，解除完成标记 |
| progress.clear | scope 为 episode、media 或 all。episode 带 mediaId、editionId、episodeId，media 只带 mediaId，all 无其他字段 | 单独成批。单集基线指该进度，范围清空基线指账号版本。保留历史和收藏，历史不再提供已清位置 |

清空范围前核对账号版本，history.remove 联删进度额外要求 observedRevision 等于当前账号版本。每次全量清空即使本来为空也要写范围水位，防止离线新增复活。新历史需越过账号 history_clear_rev，新进度需越过账号和主体 progress_clear_rev。清除尚不存在的单集不创建独立垃圾行，可改为提升该主体进度写入基线，保留其他集已有记录。旧基线写回返回 cleared。单独清历史时允许独立进度更新，但不能隐式重建历史。

## 3. 增量与快照的 value

| kind | 有效行完整字段 |
|---|---|
| media | mediaId、title、year、mediaType、season、externalIds |
| alias | from、to |
| source | sourceId、mediaId、lineId、vodId、editionId、matchType |
| favorite | mediaId、addedAt、pinnedRank |
| history | mediaId、editionId、episodeId、lineId、watchedAt、hidden |
| progress | progressId、mediaId、editionId、episodeId、positionMs、durationMs、completed、playSessionId、sessionSeq、intentRevision |

同步返回整条实体。内部设备 ID、摘要和清理状态不下发。删除时 value 为 null。若用相同自然键重新绑定来源，应复用尚在的行 ID 或完整保留旧键删除变化。智能选线结果、失败次数、网速和临时地址仅留本机。

## 4. 播放冲突判定顺序

播放字段为 mediaId、editionId、episodeId、positionMs、durationMs、playSessionId、sessionSeq。位置为 0～604800000 的整数，时长为 null 或 1～604800000 的整数。已知时长时位置不得超过时长。sessionSeq 为正安全整数，允许本机压缩心跳后跳号。intent 为 tick、seek 或 takeover。网络批次 deviceSeq 与播放会话 sessionSeq 各自独立。

1. 按账号、主体、版本、剧集找到唯一进度。先检查删除、清空、别名和版本。不同集互不覆盖。同一集已知时长差同时超过 120 秒和较短时长的 5% 时返回 identity_conflict，要求核对版本，禁止服务端按比例换算。未知时长不得覆盖已知时长。
2. 首次记录允许 tick 或 complete。已有记录换会话必须显式 takeover 或 restart，要求最新基线、新 ID、序号 1。takeover 保留当前续播点，不能解锁已完成记录。旧会话提交 tick、seek 或 complete 一律返回 409 conflict，reason=stale_session。旧设备的 tick 不能自动升级成接管。会话 ID 相同但设备不同时也拒绝。
3. 同会话同设备序号不大于当前值时返回 stale_session，只有原批重试走幂等回执。tick 只允许前进，基线落后时仅在 baseRevision 不低于 intentRevision、会话一致且位置更靠前时合并。等位置无变化，倒退返回 position_regressed。已完成后普通心跳不能重新打开。
4. seek、complete、restart 和 takeover 都要求最新基线。seek 可显式回退未完成的进度，complete 锁定已完成状态。首次创建和每次显式动作将 intentRevision 设为新版本。旧心跳即使位置更远也不能覆盖主动回退。冲突时保留本地位置并返回云端当前值，由用户选择继续云端或明确接管。绝不远程强制改变正在播放的画面。
5. 同一剧集换线路且版本已确认相同，沿用原进度键。无需因线路切换开启新云端会话。设备切换时先取得最新值，再申请接管。无法确认同版时由客户端另存独立进度，禁止模糊归并。

## 5. 原线路下架与重复影片

线路 A 下架后，保留关联和影片资料。新设备可从快照获得片名、年份、季、强 ID 及每集位置。客户端自行寻找 B，确认同片同版后提交 source.bind 指向原 mediaId，继续使用原 episodeId。绑定满额时由客户端明确选择要替换的来源。Web 不访问 A 或 B，不返回播放链接。两台设备离线各建主体时，先返回冲突供客户端确认，不能只靠标题自动合并。

合并必须检查双方主体基线、targetRevision ≤ observedRevision、双方全部受影响行版本及范围水位。存在未见变化、相同命名空间强 ID 矛盾、已知年份或季冲突、类型不符、别名环、不同账号、合并后超过来源上限时整批拒绝。旧 ID 后续写入返回 identity_conflict 并给出规范 ID，客户端核对后重新提交。

- 来源迁至目标。收藏取较早 addedAt，优先保留目标置顶，否则沿用旧置顶。历史取 watchedAt 较晚者，同时间优先目标，保留该条隐藏状态。
- 独有进度迁移时保留行 ID。同集位置、完成状态或版本时长冲突时拒绝合并，用户先在客户端明确保留哪一条并清除重复进度，再重新核对版本提交。相同进度保留目标行，另一行发墓碑。合并时保留较高的清空水位。
- 对旧键发删除和别名，对变动后的目标实体发完整值。同一事务更新计数，不能重复占用名额。合并触及大量行时按 W02 进行集合写入和预检，超出安全预算返回 409 conflict，reason=merge_too_large，保留双方数据。

## 6. 达到上限时

按整批终态计算。收藏超过 500、置顶超过 10、每片来源超过 5 时返回 quota_exceeded。历史超过 200 时按 watchedAt 升序、mediaId 升序淘汰最早的旧历史，仅删除历史。进度超过 5,000 时优先淘汰已完成且不再是最近续播点的记录，再选无收藏且无历史的旧进度。各组按 updated_at、progress_id 升序。保护当前批涉及的记录、各片历史指向的进度及最近 24 小时活跃的未完成进度。候选不足则拒绝整批，不能删除收藏或当前续播点来腾空间。所有淘汰都须发删除变化。

批次失败返回首个失败项 opIndex。统一使用 W03 的 HTTP 错误，reason 区分上述情况。冲突携带 kind、currentRevision 和可选 current（同账号完整 value 或 null）。限额携带 resource、limit、count，count 为提交前已用量。不要把 SQL、凭据、其他用户数据或整个原始请求写进错误。

### W04 冲突与回收 · 2026-12-19

`library/plan.ts` 实现 15 种业务操作；精确实体基线、设备水位、意图版本及范围清空水位防止离线覆盖。来源仅可绑定有效线路，合并强制确认且检查两边版本，使用集合批量事务。`maintenance.ts` 每轮最多清 100 条到期回执、100 条墓碑并处理一个孤立主体；客户端真实冲突及生产额度尚未验证。
