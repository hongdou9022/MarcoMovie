# CT-138 TV 本机存储对照

独立测试包 `local.ct138.tv` 仅对自身运行 instrumentation，无权限、无主程序依赖。默认在本包 `no_backup` 新建随机目录，并在本包 `shared_prefs` 使用同名的全新偏好文件。每次新测保留一组数据供冷启核对，避免反复新建占用空间。

## 构建与复测

从工作树根目录运行。需要本地 JDK 17、Build Tools 35 和 `tools/android-36/android.jar`。构建只生成已对齐的 `android-tv/build/ct138/tv-storage-unsigned.apk`，不下载依赖、不签名、不连接设备。

```powershell
. ../.android-env/Activate.ps1
python -B -X utf8 android-tv/tests/ct138/build_tv_storage_probe.py
```

在指定 MuMu 实例上另行签名安装测试包后，执行以下两次独立调用。将 `$serial` 设为该实例序列号，第二次用首次成功输出的 `verify=` 后 32 位小写十六进制值。两次均须出现 `CT138 TV PASS` 和 `INSTRUMENTATION_CODE: -1`。第二次会检查进程已切换，在重新投影前确认库、游标和卡片已持久化，投影后复验全部偏好不变。

```powershell
adb -s $serial shell am instrument -w -r local.ct138.tv/.StorageProbe
$run = "替换为首轮返回的运行编号"
adb -s $serial shell am instrument -w -r -e verify $run local.ct138.tv/.StorageProbe
```

## 数据和判据

构建直接提取 [ViewingLibrary](../../src/main/java/com/cloud/movie/tv/ViewingLibrary.java) 的开库、请求、分页写入和投影方法，编入 TV 的绑定、版本、历史、协议及 `WorkerPreferences` 代码。设备上使用 Android SQLite、系统 JSON、SharedPreferences 和同步提交。会话、空站点列表、无界面和服务应答为夹具。复用 [TV 快照生成器](../run_tv_viewing_sync_checks.py) 和 [逐卡断言](../TvViewingSyncProbe.java.in)，不运行 JDBC、登录、播放或联网。

| 阶段 | 输入 | 实体 | 历史 / 收藏 | 主表插入或替换 / 删除 |
|---|---|---:|---:|---:|
| snapshot | 5,000 部 × 18 项，900 页 × 100 项 | 90,000 | 5,000 / 5,000 | 90,000 / 0 |
| delta | 第 0 部剪辑版改至 57,321 ms，第 1 部取消收藏，第 2 部删除历史 | 89,998 | 4,999 / 4,999 | 1 / 2 |
| replay | 只把游标回退至 90,000，重放相同增量至 90,003 | 89,998 | 4,999 / 4,999 | 0 / 0 |

以上是预期值。每轮核对历史归属、剪辑进度和两组排序。重放前后全量偏好相等。计数在主连接读取 `total_changes()` 差值，扣除键互异的临时表插入数，再按最后一次 `changes()` 分出主表插入或替换数。重放模拟游标落后，不模拟掉电。

## 计量口径

- `apply_ms` 包含生产分页、解析、写库及游标提交，快照含包内流式读取，增量应答已预读。`project_ms` 包含完整投影和偏好提交。计时排除逐卡断言，保留并发采样开销。
- `journal` 报告系统实际模式。每隔约 5 ms 及阶段边界读取文件长度，`files` 为当次值，`peaks` 为整个调用的各列最大值。八列依次为主库、WAL、SHM、回滚日志、偏好 XML、XML 备份、同次前四项之和、同次前六项之和，单位均为字节。短暂峰值可能漏采，文件长度不等于实际分配的磁盘块。
- `tempLogical` 为临时库页数乘页大小，含可复用页。`cardBytes` 为两组卡片 JSON 的 UTF-8 长度。二者单列，均不加到文件合计。统计范围排除 APK、完成标记和堆内存。
