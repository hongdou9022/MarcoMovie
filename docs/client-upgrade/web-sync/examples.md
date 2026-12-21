# 联调样例　手机开播、电视换源、旧设备恢复

以下为独立场景，和 W03 中的 108 版账号无关。按顺序使用同一测试账号的手机 A 和电视 B。每个 JSON 请求均发往 POST /api/v2/me/library/sync，使用测试运行时获取的设备 Bearer 及 application/json。初始 state 全零。预先准备线路 test-a、test-b，夹具中可替换为本地测试库实际线路 ID。每步成功后应用完整变化页。

## E01　A 创建影片与收藏

```json
{
  "schemaVersion": 1,
  "cursor": 0,
  "batchId": "10000000-0000-4000-8000-000000000001",
  "deviceSeq": 1,
  "operations": [
    {
      "type": "media.upsert",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "title": "测试剧集",
      "year": 2026,
      "mediaType": "series",
      "season": 1,
      "externalIds": {}
    },
    {
      "type": "source.bind",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "lineId": "test-a",
      "vodId": "av7",
      "editionId": "main",
      "matchType": "confirmed"
    },
    {
      "type": "favorite.add",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001"
    }
  ]
}
```

预期 200，revision=1，变化依次为 favorite、media、source。重复原请求仅回执 replayed 变为 true，账号版本与收藏数保持 1。

## E02　A 观看第二集至 12 分钟

```json
{
  "schemaVersion": 1,
  "cursor": 1,
  "batchId": "10000000-0000-4000-8000-000000000002",
  "deviceSeq": 2,
  "operations": [
    {
      "type": "history.update",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "lineId": "test-a"
    },
    {
      "type": "progress.update",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "positionMs": 720000,
      "durationMs": 2700000,
      "playSessionId": "30000000-0000-4000-8000-000000000001",
      "sessionSeq": 1,
      "intent": "tick"
    }
  ]
}
```

预期 200，revision=2，历史和进度各 1 条。此时 A 离线。撤下 test-a，不改观影版本。B 使用 GET /api/v2/me/library/snapshot?limit=2 完成三页共五条记录，再从 2 空拉，确认没有其他变化。

## E03　B 确认新线路是同一版本并接管

```json
{
  "schemaVersion": 1,
  "cursor": 2,
  "batchId": "10000000-0000-4000-8000-000000000003",
  "deviceSeq": 1,
  "operations": [
    {
      "type": "source.bind",
      "baseRevision": 0,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "lineId": "test-b",
      "vodId": "b42",
      "editionId": "main",
      "matchType": "confirmed"
    },
    {
      "type": "history.update",
      "baseRevision": 2,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "lineId": "test-b"
    },
    {
      "type": "progress.update",
      "baseRevision": 2,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "positionMs": 720000,
      "durationMs": 2700000,
      "playSessionId": "30000000-0000-4000-8000-000000000002",
      "sessionSeq": 1,
      "intent": "takeover"
    }
  ]
}
```

预期 200，revision=3。来源两条，收藏、历史、进度各一条。B 从 12 分钟继续。进度 ID 不变，intentRevision=3，A 的旧会话失去写入资格。

## E04　B 主动回退到 8 分钟

```json
{
  "schemaVersion": 1,
  "cursor": 3,
  "batchId": "10000000-0000-4000-8000-000000000004",
  "deviceSeq": 2,
  "operations": [
    {
      "type": "progress.update",
      "baseRevision": 3,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "positionMs": 480000,
      "durationMs": 2700000,
      "playSessionId": "30000000-0000-4000-8000-000000000002",
      "sessionSeq": 2,
      "intent": "seek"
    }
  ]
}
```

预期 200，revision=4，intentRevision=4。历史仍为版本 3。仅更新进度。

## E05　A 恢复网络并尝试回传第 18 分钟

```json
{
  "schemaVersion": 1,
  "cursor": 2,
  "batchId": "10000000-0000-4000-8000-000000000005",
  "deviceSeq": 3,
  "operations": [
    {
      "type": "progress.update",
      "baseRevision": 2,
      "mediaId": "20000000-0000-4000-8000-000000000001",
      "editionId": "main",
      "episodeId": "s01e02",
      "positionMs": 1080000,
      "durationMs": 2700000,
      "playSessionId": "30000000-0000-4000-8000-000000000001",
      "sessionSeq": 2,
      "intent": "tick"
    }
  ]
}
```

预期 HTTP 409。以下是允许省略当前完整值的最小响应。

```json
{
  "error": "conflict",
  "requestId": "synthetic-request-05",
  "opIndex": 0,
  "kind": "progress",
  "currentRevision": 4,
  "reason": "stale_session"
}
```

A 的已提交 deviceSeq 仍为 2，云端保持 8 分钟。A 暂存冲突并空拉，不能自动把离线心跳改成 takeover。

## E06　A 先拉取，再单独取消收藏

```json
{
  "schemaVersion": 1,
  "cursor": 2,
  "operations": []
}
```

应得到版本 3 的 history 和 source，以及版本 4 的 progress。当前行增量不会重演已被覆盖的版本 3 进度。完整应用后 nextCursor=4。收藏本身的版本仍是 1。

```json
{
  "schemaVersion": 1,
  "cursor": 4,
  "batchId": "10000000-0000-4000-8000-000000000006",
  "deviceSeq": 3,
  "operations": [
    {
      "type": "favorite.remove",
      "baseRevision": 1,
      "mediaId": "20000000-0000-4000-8000-000000000001"
    }
  ]
}
```

预期 200，revision=5。仅一条 favorite 墓碑，value=null。历史和第二集进度仍在，A 的 deviceSeq=3。B 从版本 4 空拉可见删除。B 使用旧基线 1 重新收藏应返回 409 conflict，用户明确重新收藏时使用已见版本 5 和新批次。
