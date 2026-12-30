# CT-138 手机端 Android 本机同步对照

单个测试包 `local.ct138.mobile` 只对自身运行 instrumentation。没有申请权限，不启动业务应用，不登录、不联网。每轮 `run` 创建随机空目录，数据库位于测试包的 `no_backup/ct138_<run>/`。Android 在该包的 `shared_prefs/` 下管理同名随机 XML。冷读只接受有完成标记的本轮编号，不枚举其他数据。连续运行会保留各轮文件供复查。

## 构建与运行

工作树根目录执行。构建脚本只输出对齐的未签名 APK，同时检查生产方法、夹具、清单和 DEX。签名与设备操作由主会话完成。

~~~powershell
. ../.android-env/Activate.ps1
$dir = 'android-mobile/build/ct138-mobile'
python -B -X utf8 android-mobile/tests/device/ct138/build.py --apk "$dir/ct138-mobile-unsigned.apk"
~~~

主会话指定专用 MuMu 的 `$serial` 和已签名探针路径 `$signedProbe`。首次单独安装，若该包已存在先确认归属。冷读前仅停止此测试进程，保留测试文件。

~~~powershell
$pkg = 'local.ct138.mobile'
$entry = "$pkg/com.cloud.movie.Sync138"
adb -s $serial install -t $signedProbe
if ($LASTEXITCODE -ne 0) { throw 'installation failed' }
adb -s $serial shell am instrument -w -r -e phase run $entry | Tee-Object -FilePath "$dir/run.txt"
$log = Get-Content -Raw "$dir/run.txt"
if ($log -match 'SYNC138 FAIL' -or $log -notmatch 'INSTRUMENTATION_CODE: -1' -or
    $log -notmatch 'SYNC138 COMPLETE phase=run run=([a-f0-9]{32})') { throw 'run incomplete' }
$run = $Matches[1]
adb -s $serial shell am force-stop $pkg
adb -s $serial shell am instrument -w -r -e phase cold -e run $run $entry | Tee-Object -FilePath "$dir/cold.txt"
$cold = Get-Content -Raw "$dir/cold.txt"
if ($cold -match 'SYNC138 FAIL' -or $cold -notmatch 'INSTRUMENTATION_CODE: -1' -or
    $cold -notmatch "SYNC138 COMPLETE phase=cold run=$run") { throw 'cold incomplete' }
~~~

## 核对内容

| 阶段 | 实体 | 历史 / 收藏 | 游标 | 剪辑版位置 ms | 主表变动 / 最后插入 |
| --- | ---: | ---: | ---: | ---: | ---: |
| snapshot | 90000 | 5000 / 5000 | 90000 | 7000 | 90000 / 90000 |
| delta | 89999 | 5000 / 4999 | 90002 | 6500 | 2 / 1 |
| replay | 89999 | 5000 / 4999 | 90002 | 6500 | 0 / 0 |
| cold | 89999 | 5000 / 4999 | 90002 | 6500 | 不拉取 |

构建时调用[原快照生成器](../../run_mobile_sync_recovery_checks.py)，沿用 [CT-138 应答和增量](../../MobileSyncRecovery.java.in)。每部 18 条，共 900 页，每页 100 条。校验历史和收藏逐卡顺序、站点、编号及标题，历史另校验主体、版本、集号与位置。第一个主体主版保持 57000 毫秒。增量取消其收藏并回退剪辑版位置。重放只回拨偏好游标，再给同一份增量。新进程先读取磁盘、核对 PID 变化及两组卡片的合并摘要，再重新投影并复验，要求 `matchesBeforeAndAfter=true`。

## 数据边界

- 构建时提取 [ViewingLibrary](../../../src/main/java/com/cloud/movie/ViewingLibrary.java) 的开库、请求检查、分页、批量投影等生产实现，使用原 Android SQLite、SharedPreferences 和 WorkerPreferences。包内只有测试会话、合成服务应答和无界面的宿主环境。没有宿主 JDBC、备用写入 SQL、真实账号或在线协议测试。
- `OPEN`、`mergeUs`、`projectUs`、冷读 `verifyUs` 均为微秒。合并包含资产读取、合成应答、解析、事务和游标提交。投影包含偏好提交。冷读开库包含载入偏好，不含系统启动进程。诊断在生产事务外单独固定主连接读取 `total_changes()` 和 `changes()`。该夹具每个键唯一，主表变动扣除临时表每键一次插入。
- `STEP.files` 为阶段末文件字节数。`STORAGE` 约每 5 毫秒轮询，输出采样次数、最长间隔、各文件峰值、同次数据库组峰值 `dbGroupPeak`、含偏好 XML 和备份的同次峰值 `combinedPeak` 及关库后长度。数据库组包含主库、WAL、SHM 和回滚日志。使用 Android 默认日志模式，实际模式看 `storage.journal`。临时表分配和使用页字节另列，未加到文件峰值。文件长度不能代表写入量或保证捕获瞬时峰值。APK、内存和系统缓存不计。
- 离线编译与夹具校验不能替代设备结果。以两个独立进程实际输出、完成标记和结束码为准。
