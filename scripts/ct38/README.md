# CT-38 · Android HLS 点播回归

用于手机 / 平板及 TV 的专用 MuMu 测试应用。夹具通过 Android Instrumentation 调用目标 APK 里的 `MoviePlayer`、`LocalProxy` 和 `HlsStreamProxy`，向设备自身的 `127.0.0.1:18958` 请求合成视频。无需站点、外网或端口转发，也不改账号与订阅。测试会重启目标进程，结束后需要重新打开测试应用。

## 构建

在仓库根目录操作，先准备好以下条件。

- 使用项目的 JDK 17 与 Android 构建环境。配置 `MARCOMOVIE_JDK` 或 `JAVA_HOME`、`MARCOMOVIE_BUILD_TOOLS`、`MARCOMOVIE_ANDROID_JAR`。夹具两端使用相同的编译平台，本轮用 API 35 验证。
- 对应端已做开发构建，保留 `android-mobile/build/classes` 或 `android-tv/build/classes` 和该端的开发签名。使用与目标包相同的本地开发环境，沿用项目签名环境变量。脚本不创建密钥，不接受发布签名配置。
- 准备已重打包的隔离应用 `local.al14.mobile` 或 `local.al14.tv`。默认使用 `build/al14-lab/mobile/test.apk` 和 `build/al14-lab/tv/test.apk`，可用 `--qa-root` 指定包含相同子目录结构的路径。隔离包的制作方式见[已有 QA 打包脚本](../../docs/client-upgrade/android-library/al14-package-qa.py)。测试所用生产代码来自设备实际安装的目标 APK，先核对版本。
- FFmpeg 需支持 lavfi 和 libx264。脚本按 `--ffmpeg`、`FFMPEG`、系统 PATH 的顺序查找。另有 Python 环境安装了 imageio-ffmpeg 时，可用该环境的 `python -c "import imageio_ffmpeg as f; print(f.get_ffmpeg_exe())"` 查询可执行文件路径。

```powershell
python -B -X utf8 scripts/ct38/build.py
```

默认编译两端，也可加 `--edition mobile` 或 `--edition tv` 只测一端。脚本校验目标包名、开发签名、对齐和资源完整性，输出在 `build/ct38/probe-out/`。临时清单、字节码和 TS 均在该目录下生成并随构建临时目录一起清理。构建脚本不会连接设备。

## 指定 MuMu 并运行

在 MuMu 多开器查看专用实例的 ADB 地址。若尚未连接，可先分别运行 `adb connect` 并传入所选实例的地址。通过 `adb devices -l` 核对设备，将两台专用实例的序列号分别填入环境变量 `CT38_MOBILE_SERIAL` 和 `CT38_TV_SERIAL`。以下示例使用 PowerShell。只测一端时，执行对应端的命令即可。

```powershell
$p = $env:CT38_MOBILE_SERIAL
$t = $env:CT38_TV_SERIAL
$mobile = 'local.ct38.mobile.probe/com.cloud.movie.Ct38HlsProbe'
$tv = 'local.ct38.tv.probe/com.cloud.movie.tv.Ct38HlsProbe'

adb -s $p shell pm path local.al14.mobile
adb -s $p install -r build/ct38/probe-out/mobile-probe.apk
adb -s $p shell am instrument -w -e scenario all -e rounds 20 $mobile

adb -s $t shell pm path local.al14.tv
adb -s $t install -r build/ct38/probe-out/tv-probe.apk
adb -s $t shell am instrument -w -e scenario all -e rounds 20 $tv
```

先确认 `pm path` 返回了对应的隔离包路径。不要在同一实例上并发运行两组探针。查看末行 `CT38 PASS` 或 `CT38 FAIL`。若没有结果，核对目标包、签名、端口占用与进程状态。

| scenario | 输入与判断 |
| --- | --- |
| `control` | 标准 TS，验证首帧、离屏图像回调和播放进度至少推进 300 毫秒 |
| `wrapped` | 带 8 KiB 非媒体前缀、图片 MIME 和文件名的 TS，验证代理处理后能正常出画 |
| `switch` | 旧分片请求到达后不响应，释放播放器，再准备下一次。默认 4 次，`-e rounds` 支持 1～20。最后一条正常播放。检查上游连接在每次释放后 1500 毫秒内断开，旧请求没有重复、准备与错误回调没有迟到 |
| `recover` | 同一分片首个请求不响应，第二次起正常返回，验证首次连接关闭后播放器能重试出画 |
| `all` | 依次运行以上四组，续播与播放中恢复单独执行 |
| `rebuffer` | 第一段正常播放，第二段首次请求延迟 14 秒。校验首次连接是否在约 8 秒主动关闭、是否在同一分片重试并继续出画 |
| `resume` | 两段各 6 秒的 HLS 清单，使用 `EXT-X-DISCONTINUITY` 分隔，验证准备前设置历史进度提示的效果 |

## 播放中恢复

```powershell
adb -s $p shell am instrument -w -e scenario rebuffer $mobile
adb -s $t shell am instrument -w -e scenario rebuffer $tv
```

第一段立即发送，第二段仅首次请求延迟 14 秒，重试直接响应。检查 `readyFirst`。若为 false，播放器在准备回调前已预取第二段。这一结果只能说明预取恢复。另跑以下对照，确保验证准备后的请求。

```powershell
adb -s $p shell am instrument -w -e scenario rebuffer -e readyGate 1 $mobile
adb -s $t shell am instrument -w -e scenario rebuffer -e readyGate 1 $tv
```

`readyGate` 对照立即发出第一段的全部内容，仅保留最后一个 188 字节的 TS 包至准备回调到达，最长等待 2500 毫秒。此组强制要求 `readyFirst=true`。若 `gateExpired=true`，记录该机型未在等候期内准备完成。

以第二段首次请求为起点计时。通过要求 `peerCloseAfterMs` 在 6500～11000 毫秒内，`retryAfterMs` 在 6500 毫秒至 14 秒之前，`natural=false`，没有播放错误。要求恢复前已有首段进度，收到第二段后播放位置超过 6100 毫秒并继续推进至少 300 毫秒，且新增图像回调。若仅靠 14 秒后第一次请求自然返回才继续播放，记录 `natural_14s_response`。请使用默认 ImageReader 运行本组。

## 续播与边界对照

视频由 FFmpeg 生成，无声、H.264、320 × 180、24 fps。第一段为水平翻转的负片，第二段为原色，两段各 144 帧，时间戳分别从零开始。第一段默认延迟 3500 毫秒，第二段立即响应。可传 `-e firstDelayMs 500` 缩短延迟，范围为 0～12000 毫秒。

```powershell
foreach ($hint in '7000', 'none', '0', '11000', '14000') {
    adb -s $p shell am instrument -w -e scenario resume -e hintMs $hint $mobile
    adb -s $t shell am instrument -w -e scenario resume -e hintMs $hint $tv
}
```

| hintMs | 预期 |
| --- | --- |
| `7000`，默认 | 准备回调确认已预定位，直接请求第二段。若第一段请求已发出，应在延迟期间被取消 |
| `none` | 不调用提示接口。从头播放，加载第一段 |
| `0` | 显式传入零。从头播放 |
| `11000` | 刚好进入 12 秒视频的最后一秒。忽略提示，从头播放 |
| `14000` | 超出时长。忽略提示，从头播放 |

夹具仅在 `prepareAsync` 前调用 `setHlsResumeHint`。准备回调查询 `atHlsResume` 并开始播放，不补发 seek。旧包缺少接口时输出 `hintApi=missing`，有效的 7000 毫秒提示将判为未通过。无提示或越界对照还应单独检查是否确实安装了待测版本。

## 读数与范围

- `firstMs` 取生产播放器的首帧计时。`preparedMs` 从构造播放器前开始计时。默认使用 ImageReader。若模拟器无法输出 PRIVATE 图像，可加 `-e sink texture`，仅核对首帧和离屏纹理回调，记录中需注明没有验证持续推进。
- `preparedPos`、`firstImagePos` 对应准备回调与首次离屏图像回调中查询到的当前位置，允许与预期位置相差 1100 毫秒。这些数值不能当作帧的 PTS。
- `firstRequests`、`firstCanceled` 同为 0 表示根本没有加载第一段。若请求到达且对端在延迟期内关闭，取消计数才会增加。`secondRequests` 和 `secondSentMs` 记录第二段请求及完成发送时间。失败时查看 `reason`、`playbackError` 与 `failure`。
- `slowRanges` 记录携带 Range 的慢分片数。`maxCancelMs` 从调用 release 前到测试端读到连接关闭或 reset。`maxReleaseMs` 记录主线程执行 release 的时间。`late` 只统计释放后到达的准备和错误回调。
- 这个测试单独构造解码器和输出，不覆盖真实选集界面、第三方解析、账号同步或跨线路恢复。续播提示直接由夹具传入，不读写实际历史。

## 测试结束

可卸载本次生成的夹具并重新打开原隔离应用。保留目标包和登录数据。

```powershell
adb -s $p uninstall local.ct38.mobile.probe
adb -s $t uninstall local.ct38.tv.probe
adb -s $p shell am start -W -n local.al14.mobile/com.cloud.movie.MainActivity
adb -s $t shell am start -W -n local.al14.tv/com.cloud.movie.tv.MainActivity
```
