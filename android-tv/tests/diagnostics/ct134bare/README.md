# CT-134 旧 TV 有音轨卡顿对照

每轮只启动一个播放器。在 API 23、24 或 32 的同一台隔离设备、同一已登录的 `local.ct139.tv` 合成账号和相同主机负载下比较。保持原回环账号服务、测试网络和转发，正常进入有焦点的 TV 首页，完成首次引导，关闭私密模式。探针只接受已持久化且服务主机为 `127.0.0.1` 的登录状态，不登录、不读取账号字段、不设置转发。

- `engine=exo` 直接使用 `new ExoPlayer.Builder(activity).build()`。使用库默认选轨、取流和缓冲配置。
- `engine=movie` 沿用生产 `MoviePlayer` 的默认音频初始化、前台点播准备和启动，通过现有观察入口取得内部 Media3 实例。两组均在主线程绑定同一形式的单个 SurfaceView，只添加相同的分析监听和计时消息。没有播放控制栏、音量调整、禁用音轨、线程调度修改或采栈。
- `mode=audio` 读取 `http://127.0.0.1:18127/ct127-a.mp4`，`mode=video` 读取同一端口的 `/ct127-v.mp4`。使用 [CT-127 合成样片](../../../../docs/client-upgrade/android-library/ct127-tv.md) 的原片和仅去音轨副本。沿用支持单区间 Range 的服务，确认两份文件的视频流摘要相同。无任意 URL、端口或禁音参数。

## 离线编译

从工作树根目录执行。需要现有 JDK 17、TV API 36 编译平台及缓存依赖。输出文件必须是新的。改用 `--host-only` 可省略打包，直接省略 `--apk` 和路径则仅临时打包。

```powershell
. ../.android-env/Activate.ps1
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xmx1024m'
$dir = 'android-tv/tests/diagnostics/ct134bare/build'
$unsigned = "$dir/ct134bare-$([guid]::NewGuid().ToString('N')).apk"
python -B -X utf8 android-tv/tests/run_tv_ct134bare_checks.py --apk $unsigned
if ($LASTEXITCODE -ne 0) { throw '编译或宿主对照失败' }
Get-FileHash -Algorithm SHA256 $unsigned
```

宿主验证包名、样片路由、首帧与进度判定、投递和 CPU 统计，编译生产源码并检查 API 23 回调、探针 DEX 和 APK 对齐。设备实测另记。独立探针不进生产包。

## 指定测试设备运行

集成人员沿用目标包的测试证书给探针签名，保留 v1，验签并确认两包的证书 SHA-256 一致。`$signed` 指向已签名探针，`$serial` 显式指定隔离设备。只安装一次探针，保留目标包和数据。每次 instrumentation 都会重启目标进程。

```powershell
if (-not $serial -or -not $signed) { throw '需要指定隔离设备和已签名探针' }
adb -s $serial install -r $signed
if ($LASTEXITCODE -ne 0) { throw '探针安装失败' }
```

单轮命令如下。先跑 `exo audio`、`movie audio`、`movie video`、`exo video`，再按反序复测。两台设备分别记录系统、应用及探针摘要、宿主负载和各轮完整结果。不要同时运行两个探针。校验每一轮的最终状态并保留失败样本。

```powershell
$engine = 'exo'
$mode = 'audio'
$component = 'local.ct134bare.probe/com.cloud.movie.tv.Ct134BareProbe'
if (-not $serial) { throw '需要指定隔离设备' }
$out = adb -s $serial shell am instrument -w -r -e isolated ct134bare -e engine $engine -e mode $mode $component
$rc = $LASTEXITCODE
$out
if ($rc -ne 0 -or -not ($out -match 'ct134bare=PASS$') -or -not ($out -match '^INSTRUMENTATION_CODE: -1$')) {
    throw '本轮未通过'
}
```

## 读数

时间均为毫秒。以有效 Surface 创建为零点，包含播放器构造，排除登录与首页等待。播放观察上限 130 秒。要求当前 Surface 真正收到首帧、视频轨选中、原片选中音轨或副本确实无音轨、位置严格超过 15 秒、无播放器错误且收到释放回调。仅在结束时输出。宿主另留启动及回收时间，进程挂起、结果缺失均不能计通过。

| 输出 | 含义 |
| --- | --- |
| `result` | `attached` 为取得 Media3 实例时刻，`first` 为首次出帧回调到达时刻，`renderLag` 为渲染器发出首帧事件至监听器执行的 elapsedRealtime 差。`frames` 数的是首帧事件。`goal` 是首次采到条件成立的时刻，`pos` 为当时媒体位置，`playing` 为瞬时状态，`elapsed` 包含采样线程恢复执行的等待。 |
| `audio / tracks / underruns / maxFeedGap` | 音轨选择 1 或 0、Media3 的 AudioTrack 初始化次数、`onAudioUnderrun` 次数及欠载事件中最大的上次喂入间隔。未直接读取平台 AudioTrack 的硬件累计计数，未验证扬声器发声。 |
| `main / playback` | 采样线程每约 500 毫秒分别向主线程和 Media3 播放 Looper 投递，每条队列最多一条在途。`wait` 为已执行消息最大投递至执行时间，`sentAt` 为对应投递时刻。`waitGap / waitCpu` 是这次执行与上次采样之间的墙钟及该线程 CPU 增量，区间可能长于消息等待。`pending` 为结束时尚未交付的消息年龄。 |
| `main / playback / sampler` | `gap / gapAt / gapCpu` 为最长相邻采样间隔、区间起点与该区间线程 CPU 增量。`cpu` 为 `from` 到 `to` 间该线程 CPU 总增量。缺测或无对应事件记为 -1。`sampler` 是来宾应用进程的 instrumentation 线程，独立于两条 Looper。仅主线程等待很长与三线程同时出现长间隔应分别记录，不能仅据此断定持锁、系统停顿或宿主机过载。 |
| `cleanup` | `wait` 为回收请求到执行的等待，`release / cpu` 为释放墙钟和主线程 CPU 用时。`released` 为实际释放回调，`cleaned` 表示完成清理任务。播放器报错保留 `code`，直接因为 ExoTimeoutException 时另记 `operation`。 |
