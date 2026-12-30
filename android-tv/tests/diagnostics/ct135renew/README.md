# CT-135 TV 过期分片自动续期

只在已经登录、仅有合成数据的 `local.ct139.tv` 测试安装上运行。探针包 `local.ct135renew.probe` 的最低 API 是 23，对应 Android 6.0，也可以在 Android 7.0/7.1 验证。沿用与基线 `657826bc` 一致的生产播放器和 `TvPlaybackObserver`。本例独立于切集、换线及 CT-127 探针，不需要它们的服务和媒体。

## 先决条件与范围

- 目标包已通过正常流程登录测试账号，配置来自已启用的合成托管站点。保持原有账号服务、CMS 及其回环转发运行。仅接受下面同一行的一对地址和由应用登记的 `ct_lab1`，不创建或替换站点，不传账号、令牌、订阅或任意媒体地址。
- 首页在前台、有焦点、无弹窗，标准 Media3、1 倍速、HLS 代理与续播均开启。关闭私密模式、跳头尾、外部弹幕与外部资源。允许恢复播放，系统网络状态为已连接，仅允许访问隔离测试网的回环服务。运行时不要操作播放器。启动 instrumentation 会重启目标进程，应避免与其他测试同时进行。
- 每轮使用新编号。应用会按正常流程记录并可能同步这一条合成影片的观影进度。保留原数据，不清空存储，不更换目标包或签名。

| 已登录的合成服务 | 配套测试站点 API |
| --- | --- |
| `https://127.0.0.1:19127` | `http://127.0.0.1:19128/lab/movies` |
| `https://127.0.0.1:19137` | `http://127.0.0.1:19138/lab/movies` |

探针只合成一条 CMS 影片、一条线、一集。它向 `MainActivity.resolvePlayer` 提交一次已解析的 HLS 直链。后续取流、错误识别、保存位置、同集重解析和重新建播放器均由应用执行。探针不设置进度、不调用 seek、重试或续期方法，也不模拟播放回调。此例验证同一清单重新签发分片地址的效果，未覆盖业务解析器、真实授权刷新、第三方站点或长期稳定性。

## 离线编译和宿主验证

从工作树根目录运行。使用已缓存的锁定依赖、JDK 17、TV 编译平台及本地 FFmpeg。两个 PowerShell 窗口分别准备环境。若 FFmpeg 已在 PATH 中，可省略指定可执行文件的那一行。

```powershell
. ../.android-env/Activate.ps1
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xmx1024m'
$env:FFMPEG = (Get-ChildItem '../.android-env/qa-python/Lib/site-packages/imageio_ffmpeg/binaries/ffmpeg*.exe' | Select-Object -First 1).FullName
```

窗口一编译。输出使用尚不存在的本地文件。只做宿主验证时将 `--apk` 和路径替换为 `--host-only`。

```powershell
$dir = "android-tv/build/ct135renew/$([guid]::NewGuid().ToString('N'))"
python -B -X utf8 android-tv/tests/run_tv_ct135renew_checks.py --apk "$dir/unsigned.apk"
if ($LASTEXITCODE -ne 0) { throw '编译或宿主检查失败' }
```

脚本编译真实 TV 源码及探针，检查 API 23 的回调依赖，临时生成并完整解码 320×180、12 fps 的 H.264 测试卡及 AAC 静音。两组短时回环测试调用生产 `HlsStreamProxy`、上游 HTTP 和 `TvSegmentRecovery`。宿主显式选择第 45 片再读第 62 片，并以输入时钟检查 59,999 / 60,000 毫秒门槛。宿主的读取位置与请求次数由测试指定，不能当作设备观察值。D8 仅打包探针和夹具，检查 DEX 类、ZIP 和对齐。设备不需要 FFmpeg。

## 测试签名与安装

仅由集成人员在已有授权的隔离环境执行以下操作。窗口一使用与目标安装相同的测试密钥。预先设置 `$testKs`、`$testAlias`、测试用密码环境变量 `CT135_KS_PASS`、`CT135_KEY_PASS`、已安装目标包对应的本机 APK 路径 `$targetApk` 和指定设备 `$serial`。不使用正式密钥。脚本不读取或保存密码内容。

```powershell
if (-not $serial -or -not $testKs -or -not $testAlias -or -not $targetApk) { throw '缺少隔离测试参数' }
$signer = "$env:MARCOMOVIE_BUILD_TOOLS/lib/apksigner.jar"
$probe = "$dir/signed.apk"
if (Test-Path -LiteralPath $probe) { throw '需使用新输出路径' }
& "$env:JAVA_HOME/bin/java.exe" -jar $signer sign --ks $testKs --ks-key-alias $testAlias `
  --ks-pass env:CT135_KS_PASS --key-pass env:CT135_KEY_PASS --min-sdk-version 23 `
  --v1-signing-enabled true --v2-signing-enabled true --v4-signing-enabled false `
  --out $probe "$dir/unsigned.apk"
if ($LASTEXITCODE -ne 0) { throw '测试签名失败' }
function Get-Ct135TestCertificate($apk) {
    $info = & "$env:JAVA_HOME/bin/java.exe" -jar $signer verify --min-sdk-version 23 --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw '验签失败' }
    $digest = @($info -match '^Signer #\d+ certificate SHA-256 digest: [0-9a-fA-F]{64}$')
    if ($digest.Count -ne 1) { throw '无法确认唯一测试证书' }
    return $digest[0]
}
if ((Get-Ct135TestCertificate $targetApk) -ne (Get-Ct135TestCertificate $probe)) { throw '测试证书不一致' }
adb -s $serial install -r $probe
if ($LASTEXITCODE -ne 0) { throw '安装探针失败' }
```

## 每个状态码独立跑一轮

窗口一先生成参数。第二轮把状态码改为 404，重新生成编号。

```powershell
$run = [guid]::NewGuid().ToString('N').Substring(0, 8)
$status = 403
$approach = 'continuous'
"python -B -X utf8 android-tv/tests/ct135renew_origin.py --run $run --status $status"
```

窗口二进入同一工作树并准备环境，执行上面打印出的命令。等待 `READY 127.0.0.1:18135`，确认编号和状态码一致。只绑定 IPv4 回环，480 秒后退出。每轮结束可用 Ctrl+C 提前结束，再换新编号和状态码启动。不要用浏览器预读清单，探针会拒绝非全新的回环状态。

窗口一在指定设备新建独立反向映射并启动探针。保留服务终端和探针的两份输出。下例遇到端口占用会停止，只清理由本次成功创建的映射。

```powershell
if (-not $serial -or $run -cnotmatch '^[0-9a-f]{8}$' -or $status -notin 403,404) { throw '缺少测试参数' }
if ($approach -cnotin 'continuous','seek') { throw '场景错误' }
$expected = if ($approach -ceq 'seek') { "PASS_seek_$status" } else { "PASS_$status" }
$component = 'local.ct135renew.probe/com.cloud.movie.tv.Ct135RenewProbe'
adb -s $serial reverse --no-rebind tcp:18135 tcp:18135
if ($LASTEXITCODE -ne 0) { throw '回环映射不可用或已存在' }
try {
    $result = adb -s $serial shell am instrument -w -r -e isolated ct135renew -e run $run -e status $status -e approach $approach $component
    $code = $LASTEXITCODE
    $result
    if ($code -ne 0 -or -not ($result -contains "INSTRUMENTATION_RESULT: ct135renew=$expected") -or
        -not ($result -match '^INSTRUMENTATION_CODE: -1$')) { throw '续期验证未通过' }
} finally {
    adb -s $serial reverse --remove tcp:18135
}
```

## 顺播和快进分开验证

- 默认 `continuous` 与省略参数时均从头连续播放，保留原有判定。先跑这一组。
- 补测将 `$approach` 设为 `'seek'`，换新编号和回环服务。选中音视频并画出首帧后，等待播放器累计实际播放满 60 秒。暂停和缓冲不算。然后通过 `remoteSeekDelta` 发一次快进到约 96 秒，观察原播放器的目标和完成代次、实际进度与恢复播放。读到旧代次、超过目标范围、播放器被替换和失败后才收到确认均不能通过。若有效时间达到要求时已播到 94 秒，本次没有留下足够的快进空间，也判失败。
- 两种场景都在初次出画后用同一个 210 秒时限等待，故障仍在第 62 片。快进场景还须出现 `seek queued` 和 `confirmed seek`，结果分别为 `PASS_seek_403`、`PASS_seek_404`。快进组通过不抵消顺播失败。

## 验收与排查

1. 旧清单从序号 0 开始读。第一位播放器选中音视频轨、从头出帧并实际播放。180 秒片源每片 2 秒，序号从 0 起。旧 `062.ts` 起点为 124,000 毫秒，早于此处发起预读属正常。按 1 倍速和最多 50 秒预缓冲留出应用要求的 60 秒实际播放窗口。
2. 旧 `062.ts` 的 GET 永久返回指定 403 或 404，HEAD 不触发切换。每次 GET 在服务端记录 `index`、`mediaStartMs`、规范化的请求范围、响应范围、状态和长度。探针 `open` 记录传输初始化次数及字节位置，`read`、`load_error`、`complete` 记录 Media3 任务号、媒体起点、读偏移和字节数，`player_error` 必须出现 2004、对应 HTTP 状态和播放位置。请求数、初始化次数、加载错误数分别统计，允许策略直接重取清单而不重复请求失效地址。
3. 只有重新读取同一清单才能得到新地址。要求原集出现应用的 `_segmentRenewed` 标记、失败播放器确认分片归属、恰有两个不同的播放器、播放会话和代理会话。探针比对错误位置与新播放器恢复提示，偏差最多 1.5 秒。新清单首个分片起点及新首帧位置都须在提示位置 4 秒内，不能从头读取。两份日志的首个新分片、完整新 `062.ts` 字节数必须一致。
4. `crossed` 显示实际播放越过第 62 片末尾 126 秒，随后 `continued` 须至少再推进 1 秒且视频解码器渲染计数增加。还要求当前 Surface 已出帧、音视频轨均选中、仍在播放、未在 seek。离开后两播放器均释放、归还首页焦点。最终同时看到 `ct135renew=PASS_403` 或 `PASS_404` 与 `INSTRUMENTATION_CODE: -1` 才算该轮通过。
5. `FAIL_preflight` 先核对登录、站点组合、转发和编号。`FAIL_managed` 核对正常订阅下发、网络与播放设置。`FAIL_renewal` 对照最近的 `waiting`、`player_error`、`prepare`、`frame`、`last`。有新清单但读到片头、未能继续出帧、只收到 200、测试被中断，均不能记作恢复通过。回环请求记录使用服务启动后的时间，探针使用启动后的单调时间，按编号、分片序号和媒体位置交叉核对。

播放器报 1003 时，另记 `timeout` 的播放会话、Media3 超时操作号和回调到达时探针是否已开始清理。`operation=-1` 表示因果链中没有识别到操作号。`cleanupStarted=true` 只能说明回调到达的阶段，不能单独证明清理导致错误。任何超时仍按失败处理。
