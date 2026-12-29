# CT-130　Android 观影同步规则拆分

2026-12-29，基线 `7f38a195`。按 [AL13 事件上传规则](al13-report.md) 和[客户端同步约定](../web-sync/client-integration.md)，分别把两端可在宿主 JVM 验证的判断从 `ViewingLibrary` 提取出来。沿用两端原有字段和恢复流程，未增加共享生产代码。

## 实现与回退范围

| 规则 | 手机、平板 | TV |
| --- | --- | --- |
| 组装收藏、历史与进度，区分跳过、冲突、接管后续写 | [MobileViewingEvent](../../../android-mobile/src/main/java/com/cloud/movie/MobileViewingEvent.java) `28e085fa` | [TvViewingEvent](../../../android-tv/src/main/java/com/cloud/movie/tv/TvViewingEvent.java) `96b1cf14` |
| 验证批次、核对原始待办、判断历史冲突能否重试 | [MobileViewingReceipt](../../../android-mobile/src/main/java/com/cloud/movie/MobileViewingReceipt.java) `9d442a54` | [TvViewingReceipt](../../../android-tv/src/main/java/com/cloud/movie/tv/TvViewingReceipt.java) `3d520892` |
| 本机采样与历史卡片归属、跨集刷新、备用卡片 | [MobileHistoryProjection](../../../android-mobile/src/main/java/com/cloud/movie/MobileHistoryProjection.java) `69ff5ece` | [TvHistoryProjection](../../../android-tv/src/main/java/com/cloud/movie/tv/TvHistoryProjection.java) `a25acaf9` |

- [手机、平板入口](../../../android-mobile/src/main/java/com/cloud/movie/ViewingLibrary.java)与 [TV 入口](../../../android-tv/src/main/java/com/cloud/movie/tv/ViewingLibrary.java)继续负责账号和绑定校验、协议版本、操作顺序、分页、存储、锁和调度。两端各用自己的续播凭据，保留手机的 `resumeRevision` 和 TV 的 `tvStart`，未改 UI、数据库、偏好键和错误处理。
- 普通计时采样只留本机。完播后回退需要明确选择重播。接管先发送对端位置，核对回执后才继续本机位置。历史移除沿用 `clearProgress=false`。
- 先核对 `batchId`、`deviceSeq` 和非负的 `appliedRevision`，再处理返回页。组合批次逐项比对原 `stamp`，旧回执不能清掉后来改写的项。单项进度附带历史更新时，仅在后者单独遭遇 409 冲突且刷新确认卡片消失或版本变新时，按原观察版本重试进度。
- 每轮投影仍在原锁内读一次偏好快照。只有已核实的普通绑定才能把另一集的争议与当前历史分开。当前进程的采样受保护，重启后旧采样不能覆盖其他设备的新进度或删除。映射归属分别沿用手机的 `mapped` 和 TV 的 `ownerCard`。
- `93a9af8b` 先在原代码锁定重放和投影行为，随后按表分端提交。宿主测试随对应步骤改为编译实际组件，保留原检查及旧版对照。`e61aedb9` 补验组合回执。回退时按提交逆序处理相关测试依赖，数据库无需迁移。

## 本机验收

| 用例 | 实测结果 |
| --- | --- |
| [队列重放](../../../scripts/test_cloudtv_viewing_replay.py) | 两个 JVM 输入相同。跨账号、跨站点操作未写入，跨季、剪辑和来源版本变化保留原选择。离线后原批次重发，两次相同回执不丢后来取消收藏的操作。排除随机会话 ID 后，收藏、取消收藏和明确重播的操作一致。同账号复测从手机收藏并存至 24 秒，到 TV 移除并重播，再回手机为无卡片、0 秒。 |
| 组合回执 | 历史与首帧已合发，随后分别替换历史或进度。两端都只移除未变的项，两个归属版本正确，会话写到进度键。基线和当前均通过。在临时副本中让归属判断无条件返回真，两端均被该用例检出。 |
| [卡片投影](../../../scripts/test_cloudtv_projection.py) | 同名两季和另一剪辑连续刷新两次，分别核对三组媒体、版本、集号查询，收藏只保留指定剪辑，其他账号原行不变。两端均通过 6 组仅片库、10 组撤源与恢复、跨集冲突和 16 组多绑定检查。 |
| [临时 SQLite 与同步](../../../scripts/test_cloudtv_library_client.py) | 两端双向回读、重启、错序回执、冲突保留、历史附带操作重试及混合偏好对照通过。1、99、100、101、1000、5000 部各跑首次和已有缓存两种投影，共 24 组收藏与历史输出逐字节等于基线。5000 部每组 1,970,866 字节，查询 51 次，单窗最多 100 个引用。 |
| 普通播放与冲突选择 | 两端各 3720 次普通采样均未自动上传。冲突菜单各 364 项、分集匹配各 58 项通过。另测手动同步、主动拖动、完播、收藏移除和写入失败、启动恢复及 WebDAV 边界。 |
| 完整编译与旧系统模型 | 分别编译两端完整 Java 源码。身份匹配各 85 项、全屏历史写队列与卡片读取、手机小窗路径通过。宿主锁模型在 API 23、24、25、26+ 验证空队列、有待办及异常传播，旧版对照可复现阻塞。 |

并行验证时手机 5000 部首次投影单次耗时从基线 281.7 毫秒到当前 402.4 毫秒。单独使用同一脚本的 `compile_client` 和 `bench`，按当前、基线、基线、当前、当前、基线顺序复测，三次中位数分别为当前 258.9 毫秒、基线 257.0 毫秒，六次输出一致。宿主结果未稳定复现上述差距，不能据此推断低内存设备性能。

## 复验命令

在工作树根目录使用 PowerShell、JDK 17.0.21.1、Java 8 源码目标和本机 SDK。先把环境变量 `CT55_JDBC` 指向已缓存的 sqlite-jdbc 3.50.3.0，脚本校验 SHA-256。各夹具使用合成数据和临时库。

```powershell
. ../.android-env/Activate.ps1
$env:PYTHONDONTWRITEBYTECODE = '1'
$env:MARCOMOVIE_ANDROID_JAR = (Resolve-Path tools/android-35/android.jar).Path
$env:MARCOMOVIE_TV_ANDROID_JAR = (Resolve-Path tools/android-36/android.jar).Path
$jdbc = (Resolve-Path -LiteralPath $env:CT55_JDBC -ErrorAction Stop).Path
foreach ($case in 'viewing_replay','projection','viewing_choices','favorite_removal','persistence','library_storage') {
    python -X utf8 "scripts/test_cloudtv_$case.py"
    if ($LASTEXITCODE) { throw $case }
}
python -X utf8 scripts/test_cloudtv_library_client.py --jdbc $jdbc --compare-ref 7f38a195 --cached
if ($LASTEXITCODE) { throw 'SQLite' }
foreach ($side in 'mobile','tv') {
    python -X utf8 scripts/test_cloudtv_identity.py $side
    if ($LASTEXITCODE) { throw $side }
    python -X utf8 scripts/test_cloudtv_library_client.py --jdbc $jdbc --history-queue $side
    if ($LASTEXITCODE) { throw $side }
    python -X utf8 "android-$side/tests/run_${side}_legacy_preferences_checks.py" --compare-base
    if ($LASTEXITCODE) { throw $side }
    $cases = 'event_only_outbox','event_only_progress','viewing_refresh','viewing_webdav_boundary',
             'cloud_resume_preload','cloud_episode_match',"${side}_history_startup","${side}_favorite_lock"
    if ($side -eq 'mobile') {
        $cases += 'mobile_conflict_retention','mobile_opening','inline_library_seek'
    } else {
        $cases += 'tv_progress_conflict','tv_library_order','tv_opening_batch','tv_source_edit','tv_player_favorite'
    }
    foreach ($case in $cases) {
        python -X utf8 "android-$side/tests/run_${case}_checks.py"
        if ($LASTEXITCODE) { throw "$side $case" }
    }
}
```

完整编译仍有 Kotlin 注解枚举 `MigrationStatus.STRICT` 缺失、弃用和未检查操作提示。宿主测试使用合成服务回执和 Android 替身，未打包、安装、启动模拟器、访问用户网站或读写真实账号数据。设备端切集、弱网重连和跨端实际播放尚未验证，原有未决冲突保持原状。
