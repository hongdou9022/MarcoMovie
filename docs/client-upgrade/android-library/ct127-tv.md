# CT-127　Android TV 6.0 解析与 7.0 遥控分段诊断

2026-12-29，基线 `75e3a5e4`。**只完成宿主模拟与独立探针编译。两个旧系统上的故障仍待同次取证。** [CT-115 复测](ct111-116.md#播放与菜单)的 7.0 菜单失败同时检查了多个条件，6.0 只在出错后重查过 Range。沿用 [CT-97](ct97.md) 的欠载与播放意图区分、[CT-116](ct116.md) 的暂停语义和 [CT-117](ct117.md) 的回环路径。未从模拟器耗时推导电视阈值。

- `6caf6d45` 在 Activity、遥控弹窗、「更多」、菜单视图和 MoviePlayer 增加 [TV 观察入口](../../../android-tv/src/main/java/com/cloud/movie/tv/TvPlaybackObserver.java)。默认空引用，无设置开关、轮询、日志或独立线程。只在测试 Activity 安装，MoviePlayer 仅向该观察者开放 IPv4 回环准备点。
- `3bfc6acf` 提供 [独立 Instrumentation](../../../android-tv/tests/diagnostics/ct127/Ct127Probe.java)、[Media3 观察器](../../../android-tv/tests/diagnostics/ct127/LoopbackTrace.java)、[有界事件记录](../../../android-tv/tests/diagnostics/ct127/PlaybackTrace.java)和[宿主检查](../../../android-tv/tests/diagnostics/ct127/host/PlaybackChecks.java)。只有精确匹配测试地址和当前播放器时才追加传输、分析监听器，包装原提取器并原样转抛异常。未改后端、音量、自动恢复、重试、缓存、播放器控制器、同步或用户选择。
- 回退时先撤探针再撤观察入口。应用和探针需用同一版接口。严禁将独立探针类打入产品 DEX。

## 本轮实测

| 项目 | 结果及限制 |
| --- | --- |
| 宿主专项 | 94 项断言通过。JDK 17、Java 8 目标、Media3 1.10.0。合成 473 字节 MP4，内存 HTTP 替身返回 0–464、465–472 两段 206。走实际 `MoviePlayer.ChunkedProxyDataSource`、`DefaultExtractorInput` 和 `Mp4Extractor`。正常样本有无观察器都解析到底。仅改 NAL 长度字段首字节后，两者都实际抛出 `Invalid NAL length`。无需网络、文件服务器或解码器。 |
| 关联与脱敏 | 第一次坏样本 `p=1 fault=1 r=4`，响应声明 8 字节，异常点读了 4 字节，`pos=peek=469`。再发生 `fault=2 r=6`、建立另一准备代次后，给首错注入加载失败及 3001 回调，仍命中 `fault=1`。另测两个线程交错、无关异常与非网络传输。测试地址、查询值、Cookie、异常原文均未出现在记录中。3001 回调由夹具构造，未重现 CT-115 当次损坏原因。 |
| 菜单与主线程 | 对七个菜单条件逐个置假、恢复、丢失所属关系。注入 19,435 ms 消息等待、800 ms 未回消息、缓冲有意图无输出和 1,000 次欠载，验证不会堆积探针，计数完整并报告超限。这里是模拟时钟和事件，不是设备耗时、音频测量或真实布局。 |
| 编译与独立包 | TV 全量 Java 与探针通过，1,798 个应用与探针类通过 API 23 回调依赖检查。D8 最低 API 23、DEX 入口与回调、APK 清单、CRC、zipalign 已核对。保留 Kotlin 注解、弃用和未检查操作提示。未制 TV 应用包，未签名、安装或接触设备和服务。 |
| 现有离线回归 | 播放压力、再缓冲暂停、音频停滞、播放器收藏 799 项、首页遥控、缓冲恢复、播放 UI、连续定位、稳定性 154 项和 TV 生命周期 256 轮均通过。未跑会启动 HTTP 服务的整组菜单夹具。 |

本树最终未签名探针为 `android-tv/build/ct127-qa/ct127-tv-probe-unsigned.apk`，SHA-256 `faa063697cc20b131b2f4cc4455aef21cddad1c7066c9f8a4c1f5bfc6a7a5003`。包名 `local.ct127.probe`，目标 `local.ct127.tv`。这是本次文件的摘要，重编译和签名后另记。

### 宿主复跑

从工作树根目录执行，使用本树已备齐的 Android 36、JSON 和锁定依赖。输出路径须在本树 `android-tv/build` 内且尚不存在。省略 `--apk` 也会编译检查，临时包不保留。

```powershell
. ../.android-env/Activate.ps1
$env:JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=3'
$env:MARCOMOVIE_ANDROID_JAR=(Resolve-Path tools/android-35/android.jar).Path
$env:MARCOMOVIE_TV_ANDROID_JAR=(Resolve-Path tools/android-36/android.jar).Path
$env:MARCOMOVIE_JSON_JAR=$null
New-Item -ItemType Directory -Force android-tv/build | Out-Null
$env:TEMP=$env:TMP=$env:TMPDIR=(Resolve-Path android-tv/build).Path
$case=Join-Path $env:TEMP ('ct127-' + [Guid]::NewGuid().ToString('N'))
$unsigned=Join-Path $case 'probe-unsigned.apk'
python -B -X utf8 android-tv/tests/run_tv_playback_diagnostics_checks.py --target local.ct127.tv --apk $unsigned
if ($LASTEXITCODE) { throw 'CT-127' }
git diff --check
python -B -X utf8 scripts/check_public_content.py
python -B -X utf8 scripts/sync_readme_versions.py --check
```

宿主输出中的 `PLAYER_ERROR code=3001` 和 `TOTAL ... ok=0` 来自故意损坏的样本，专项以最后的 94 项断言、API 检查和探针编译是否通过判定。既有回归入口为 `android-tv/tests/run_<名称>_checks.py`，名称依次为 `tv_playback_pressure`、`tv_rebuffer_pause`、`tv_audio_stall`、`tv_player_favorite`、`tv_home_remote`、`tv_buffer_recovery`、`tv_playback_ui`、`tv_seek_batch`、`tv_stability`，另跑 `python -B -X utf8 scripts/test_cloudtv_player_lifecycle.py tv`。实测把旧脚本指定在仓库根的临时目录在测试进程内重定向至本树 `android-tv/build`。

## 交给主会话的独立 AOSP 测试

仅在新建隔离 ARM32 AOSP 上使用。需包含观察入口的 QA 应用，保留 `com.cloud.movie.tv` Java 命名空间。两包由相同的本机开发证书签名。在该镜像准备独立测试账号与首页，完成引导，首焦点应在「播放」，方向上到首页页签、下回内容。只允许隔离本地网络，沿用默认 Media3。镜像与回环样片均不得使用个人数据。探针不登录、不改设置、不主动收藏，使用 `download` 独立来源和合成条目，不绑定历史分集。首次播放引导若出现会记 `GUIDE` 并按返回，单列为首次路径。

使用已有合成样片和独立的支持单区间 Range 的回环夹具。设备侧固定 `127.0.0.1`，默认端口 18127，路径 `/ct127-a.mp4` 为原 H.264 160×90、3 fps、8 kHz 单声道 AAC，`/ct127-v.mp4` 为相同视频流去音轨。确保视频流摘要一致。若需制备无音轨对照，在隔离合成片目录执行 `ffmpeg -nostdin -n -i ct127-a.mp4 -map 0:v:0 -c:v copy -an ct127-v.mp4`。探针不启动服务或设置转发，不接受任意地址。回环服务只记顺序、区间、状态、声明及实际写出长度，关闭路径和请求头日志。

下列命令供主会话在上述环境就绪后执行。本树未执行这里的签名、安装、设备命令。将 `$qaApk` 指向已装的隔离应用对应文件，`$qaKey` 指向该应用的本机开发证书库，签名密码沿用本地环境。只在独立镜像首次安装探针。一个测试文件只保存一次运行，失败也要保留。不要在已有个人应用或旧测试包上覆盖安装。

```powershell
$signer=Join-Path $env:MARCOMOVIE_BUILD_TOOLS 'lib/apksigner.jar'
$signed=Join-Path $case 'probe-signed.apk'
java -jar $signer sign --ks $qaKey --ks-pass env:MARCOMOVIE_STORE_PASSWORD --key-pass env:MARCOMOVIE_KEY_PASSWORD --out $signed $unsigned
if ($LASTEXITCODE) { throw 'QA signing' }
foreach ($file in @($qaApk,$signed)) {
  java -jar $signer verify --print-certs $file
  if ($LASTEXITCODE) { throw 'QA signature' }
  Get-FileHash -LiteralPath $file
}
```

确认两份证书 SHA-256 相同，`$serial` 是该独立 AOSP 的明确序列号，且本机 QA 应用与安装后的 APK 摘要一致。下例单跑 6.0 首次有声组，`$mode` 改为各组名称可分别复测。用 `-w -r` 同时保留中途和结束回报，按原顺序只取数值事件。不要只看 adb 退出码。

```powershell
if (-not $serial) { throw 'AOSP serial required' }
adb -s $serial install $signed
if ($LASTEXITCODE) { throw 'fresh probe install' }
$mode='audio'
$out=Join-Path $case ($mode + '-' + [Guid]::NewGuid().ToString('N') + '.txt')
adb -s $serial shell am instrument -w -r -e isolated ct127 -e mode $mode -e port 18127 local.ct127.probe/com.cloud.movie.tv.Ct127Probe |
  Where-Object { $_ -match '^CT127 (t=\d+ [A-Z_]+|TOTAL)( [A-Za-z]+=-?\d+)*$' } |
  Tee-Object -FilePath $out
```

- **6.0 / API 23** 首次有声组先跑，不做预读、探片或事后补请求来替代首轮。原应用、原样片和独立进程再各跑两次，分别保留首次与重播证据。
- **7.0 / API 24** 在同一单核、相同音频参数与宿主负载下依次跑 `idle`、`audio`、`paused`、`video`、`audio`。每次重新执行上面从 `$mode` 开始的部分，不重装。四个模式编号为 0–3。未播放组在测试页面装配真实工具栏和菜单，不创建播放内核。播放组要求首帧、进度大于零、正在输出及预期音轨选择。暂停组只在确认有声片输出后向 Activity 交付媒体暂停键，同时核实意图和实际输出为假。无音轨组使用复制视频流。各组均检查首页两个方向键、单次菜单、关闭、退出和首页焦点。完整首页长按、收藏写回和多轮连续操作仍沿用原专项。
- 每轮记录镜像、SDK、ABI、启动参数、样片与两包摘要。保留超时现场，尤其是仅有部分事件时。宿主另设运行上限，例如 600 秒，系统输入调用或进程挂起可超出应用内计时。无 `TOTAL` 不能计通过。未验实体电视、厂商遥控和音频链路、真实长播、换源续播与切集。

## 如何判读一次运行

`t` 为从本轮探针创建起的 uptime 毫秒。只在 QA 启动一个观察线程，每 500 ms 尝试投递一条主线程消息，最多一条在途，每约两秒分批回报。常规事件 768 条、关键事件 256 条封顶，`TOTAL` 另计欠载、状态回调与快照、错误和丢弃数。记录只由固定字段与数字组成，无异常原文、堆栈、截图、完整地址、片名、请求头或账号。观察本身会影响时序。以下顺序按同一进程内的时间比较，未出现的端点留空。

| 观察 | 判断 |
| --- | --- |
| `SEND → KEY → SENT` | 发送、Activity 或弹窗分发入口、发送调用返回。19/20 为上/下，23 为确认，4 为返回，127 为媒体暂停。按下与抬起用 `up=0/1` 区分。看 `age`、`repeat`、`more` 和 `dialog`。焦点由探针在发确认键前移到「更多」。菜单键本身只管控制栏。发送到返回含系统调度和应用处理，不能当作物理遥控延迟。 |
| `KEY → MORE → CREATED → SHOW → SHOWN` | 关注确认键抬起到进入菜单、条目准备和弹窗构造、视图构建、`Dialog.show()` 各段。若只到 `TOOLBAR`，先看焦点和按键送达。 |
| `LAYOUT`、`FOCUS`、`WINDOW`、`MENU` | 首次非零布局、控件焦点、窗口焦点分别记时，顺序可交叉。以 `MENU` 七位条件核对同一控制器和弹窗、已显示、已布局、当前有焦点、窗口聚焦及两个固定界面标题。状态轮询间隔 250 ms，只在条件变化时上报。首次布局不代表屏幕已显示画面。 |
| `WAIT`、`QUEUE` | 等待至少 750 ms 记录投递起点与延迟。另看完成数、最大值和仍在途的等待，`pending=-1` 表示无在途。主线程消息排队不是持锁时长，也不含未采样区间。 |
| `STATE`、`UNDERRUN` | `event=0/1/2` 为状态、实际播放、播放意图回调，3/4 为调出工具栏前和菜单就绪时快照。状态 1–4 为 IDLE、BUFFERING、READY、ENDED。区分 `intent` 与 `playing`，同时看位置、媒体余量、音频欠载、距上次送入时长和事件生成至回调的 `age`。欠载时间相关性不能证明是卡顿原因。 |
| `REQUEST → RESPONSE → END` | 同一准备代次 `p`、内层请求 `r`。请求为 DataSpec 字节坐标，`end=-1` 表示开放尾。图例 `range=0/1/2/3` 表示无区间、由数据源推导、显式匹配、显式不符。响应有 HTTP 状态、Content-Range 首尾和总长、Content-Length、实际传输回调字节数。未知为 −1。请求头最终上线路径仍需回环端当次证据。 |
| `INPUT → LOAD_ERROR → PLAYER_ERROR` | 先按 `p + fault` 关联原异常对象，再看 `INPUT.r` 对应的同线程活动请求。保留最近 8 个异常引用，仅查 12 层原因，编号 0 表示不能确定，禁止用最近一条代替。类别 1 为 Invalid NAL length，2 其他解析错误，3 EOF，4 其他 IO，0 未分类。加载任务可能跨多个请求。`INPUT.pos/peek` 为抛错时提取器字节位置，`received` 为当次传输计数。预读可跨响应，两者不要求相等。它们都不是解码器内部偏移或坏字节证明。播放器的 `pos` 和 `buffered` 单位为毫秒。 |
| `TIMEOUT`、`FAILED`、`STOP`、`TOTAL` | 阶段 0 参数，1 首页，2 方向，3 打开，4 输出，5 引导，6 暂停，7 工具栏，8 发确认，9 等菜单，10 关闭，11 返回，12 清理。观察器未匹配会有 `OBSERVER_LOST` 或缺少准备事件。核对 `ok=1`、`errors=0`、`dropped=0`、完整端点和 `RETURNED`，缺失或溢出单列。成功仅代表当次脚本走通，不代替时延对照。 |

### 主会话的卡顿取样

在 CT-127 的独立探针命令中追加 `-e stacks 1` 可开启主线程抽样。默认关闭。主线程探测消息等待 3 秒及以上时，最多每 5 秒采样一次，每轮最多 6 次。每条 `CT127 UI` 最多包含 12 个框架、播放器或应用方法名与行号，只记录等待时间、阶段和线程状态，不记录方法参数、文件路径及异常消息。仅独立测试 APK 含采样代码。用独立、已登录合成账号的 ARM32 测试镜像复跑。单次采到某个方法只能说明线程当时的位置，不足以认定耗时原因。配合等待区间、音频欠载、加载进度和有声无声对照判读。
