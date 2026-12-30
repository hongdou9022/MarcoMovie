# CT-138 手机播放历史跨进程复测

Android 9 以上的隔离测试环境使用空的 `local.ct139.mobile` 作为目标，Java 包保持 `com.cloud.movie`。仅供专用虚拟机，测试写进程会立即终止自身。不要指向日常使用的应用。这组检查覆盖真实的历史持久化队列、Android 偏好文件和重开读取，未启动播放器或联网。

在项目根目录使用本地 SDK 和编译目标。输出路径须为 `android-mobile/build` 下未使用的文件。没有编译目录时，可移除 `--classes` 使用已缓存的完整依赖。

```powershell
$check = 'android-mobile/tests/device/ct138history/build.py'
python -B -X utf8 $check --classes android-mobile/build/classes --apk android-mobile/build/history-test.apk
```

用目标应用的测试密钥在本地签名并安装探针，安装时使用 `-t`。确认 `$serial` 对应专用虚拟机，目标没有登录或普通偏好文件。每次使用新的运行编号。写入时按顺序保存普通进度 19,037 毫秒、拖动位置 60,037 毫秒和退出位置 61,537 毫秒。写入任务返回后立即结束，不另做写盘或等待。

```powershell
$probe = 'local.ct138history.probe/com.cloud.movie.History138'
$run = [guid]::NewGuid().ToString('N')
$w = "android-mobile/build/history-$run-write.log"
$r = "android-mobile/build/history-$run-resume.log"
adb -s $serial shell am instrument -w -r -e phase write -e run $run $probe > $w
if ($LASTEXITCODE) { throw 'write' }
$receipt = python -B -X utf8 $check --run $run --write $w
if ($LASTEXITCODE) { throw 'invalid write receipt' }
adb -s $serial shell am instrument -w -r -e phase resume -e run $run -e receipt $receipt $probe > $r
if ($LASTEXITCODE) { throw 'resume' }
python -B -X utf8 $check --run $run --write $w --resume $r
if ($LASTEXITCODE) { throw 'invalid resume receipt' }
```

两个进程的 PID 必须不同，启动时间递增。核对回执、未登录状态、作品、线路、第 4 集、时长、更新时间和实际恢复位置。若文件缺失、为空或残留备份，先记录打开前的状态，再报告系统恢复后能读到的毫秒数，仍判失败。`readMs=-1` 表示没有本轮可恢复的记录。拒绝跨次拼接、错误集号及只保存到拖动位置的结果。
