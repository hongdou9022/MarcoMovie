# CT-135 TV 切集、换线与跨进程续播探针

只用于已登录、只含合成数据的独立包 `local.ct139.tv`。仪器包为 `local.ct135switch.probe`，最低 API 23，不携带应用类、原生库、账号、签名或媒体文件。清单和运行时都限定包名。目标应用需包含同版本的 TV 播放器和 `TvPlaybackObserver`。使用正常前台首页、默认 Media3、默认倍速和已开启的续播，关闭私密模式。不传入地址、账号或凭据。探针不会代为改设置或登录。

## 编译

从本工作树根目录执行。使用现有的 JDK、SDK、TV API 36 编译平台和仓库校验的依赖。输出必须是 `android-tv/build` 下尚不存在的 APK。只做编译及宿主检查时，用 `--host-only` 替换 `--apk` 及路径。

```powershell
. ../.android-env/Activate.ps1
$env:MARCOMOVIE_ANDROID_JAR = (Resolve-Path tools/android-35/android.jar).Path
$env:MARCOMOVIE_TV_ANDROID_JAR = (Resolve-Path tools/android-36/android.jar).Path
python -B -X utf8 android-tv/tests/run_tv_ct135switch_checks.py --apk android-tv/build/ct135switch/unsigned.apk
```

入口编译真实生产源码，检查 API 23 回调依赖，执行离线的片单解析、线路匹配、历史解码、进程和播放判定测试。打包时仅将探针和片单类交给 D8，检查 DEX 类名、ZIP 内容和对齐。宿主合成历史 JSON 仅用于离线单元测试，`host` 不进入设备包。

## 联调

由集成人员用与目标包相同的测试密钥签名并安装探针。只在指定的独立测试设备上运行。设备内 `127.0.0.1:18127` 需能返回 `/ct127-a.mp4` 与 `/ct135-long.mp4`，支持带 `?ct135=<run>-A1`、`-A2`、`-B2` 查询标记的请求和 Range。沿用已有路由即可。长片约 8,100 秒，两个文件都要有音视频轨。

两次启动使用同一台设备、同一个新生成的 8 位小写十六进制编号。每轮保留一条合成的本地观影记录。第二阶段必须从第一阶段输出提取完整的 `receipt`。不要清空数据、覆盖目标包、重登或手工设定位置。以下 PowerShell 示例假定 `$serial` 已指定。

```powershell
if (-not $serial) { throw '需要指定隔离测试设备序列号' }
$run = [Guid]::NewGuid().ToString("N").Substring(0,8)
$component = 'local.ct135switch.probe/com.cloud.movie.tv.Ct135SwitchProbe'
$seed = adb -s $serial shell am instrument -w -r -e isolated ct135switch -e phase seed -e run $run $component
$seed
if ($LASTEXITCODE -ne 0 -or -not ($seed -match 'ct135switch=PASS_seed') -or -not ($seed -match 'INSTRUMENTATION_CODE: -1')) { throw 'seed 未通过' }
if (($seed -join "`n") -notmatch '(?m)^INSTRUMENTATION_RESULT: receipt=([0-9a-f-]+)\s*$') { throw '缺少回执' }
$receipt = $Matches[1]
$resume = adb -s $serial shell am instrument -w -r -e isolated ct135switch -e phase resume -e run $run -e receipt $receipt $component
$resume
if ($LASTEXITCODE -ne 0 -or -not ($resume -match 'ct135switch=PASS_resume') -or -not ($resume -match 'INSTRUMENTATION_CODE: -1')) { throw 'resume 未通过' }
```

## 判读

- `seed` 阶段的内存 `SourceEngine` 只提供合成片单和精确匹配的播放地址。在来源缓存没有同名项时临时注册 `download`，收尾只撤销自己注册的对象。通过生产 `resolvePlayer` 播放甲线第 1 集，调用控件 `step(1)` 切至第 2 集。经生产遥控合并快进约 10 分钟，再通过 `TvInPlayerSourceSwitcher` 匹配和 `changeEpisode` 换至乙线同集。乙线剧集倒序，不能依靠原下标。确认继承换线时的实际位置后再快进 3 分钟，区分乙线退出点与甲线旧进度。
- 每段要求命中预期回环地址并收到媒体加载和首帧回调，当前表面已出帧，音视频轨都已选中，真实播放时钟两次取值至少推进 1 秒。定位必须由播放器确认完成，命中目标且时钟继续前进。切换要求新播放器、新会话和旧播放器释放回调。欠载数随结果保留，静音样片不能证明扬声器出声。
- `leavePlayback` 后检查播放器、控件、播放时钟、当前线路与剧集均已清空，首页重新获焦。等待原历史存储队列执行到读取任务，核对最新历史的更新时刻、线路、集、时长和退出位置。第一阶段读取的是应用可见的存储状态，跨进程持久化由第二阶段验证。
- `resume` 阶段要求不同 PID、相同编号、相同历史记录和完整回执。用生产历史匹配器恢复线路与剧集，再调用 `resolvePlayer` 自动续播。回执只用于比对。探针不赋值 `resumeAt`，不写入历史、不调用播放器定位来模拟恢复。检查实际定位目标与保存值一致，继续出帧和推进后再次退出。正常情况下第一阶段 `opened=3 released=3`，第二阶段 `opened=1 released=1`。
- 只接受两轮均返回对应的 `PASS` 和 `INSTRUMENTATION_CODE: -1`。失败时查看 `FAIL_<阶段>_<原因>` 和 `last`。重复编号会触发 `reuse_run`，同进程或进度变化会拒绝通过。单独的编译通过、准备完成或进度条变化均不算设备通过。本探针覆盖生产播放器及本地历史，不测遥控器逐键导航、网站目录、云端同步和跨账号迁移。

- 切集、换线及退出额外记录旧会话号、新会话号、同步调用总耗时与主线程 CPU 时间，单位为毫秒。调用耗时不含等待主线程接收任务的时间。
- 出错时的 `playerError` 记录首次报错的播放器序号、所属会话、当时的活动会话、绑定和释放回调状态、错误码及可识别的 Media3 超时操作。旧播放器报错也会使该轮失败。切换后才收到旧错误时，应以会话号和操作类型判断归属，不能仅看阶段名。

- 快进前在同一个主线程任务中重新核对播放器、会话和播放意图。仅当原播放器仍有播放意图、未受抑制且正在缓冲时，在原 60 秒内等待恢复，记录 `bufferingChecks`，恢复后只提交一次快进。主动暂停、失去播放权、换错播放器和超时均判失败。
