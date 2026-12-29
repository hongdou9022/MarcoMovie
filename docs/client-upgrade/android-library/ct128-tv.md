# CT-128　Android TV 播放页回调与错误恢复

基线 `6b550af8`，代码至 `73f16197`。本轮仅在本机 JVM 验证结构调整。六参数 [playerPage](../../../android-tv/src/main/java/com/cloud/movie/tv/PlaybackController.java#L3271) 从 2,456 行缩到 791 行。保留初始化、输出面交接、遥控焦点及页面布局的原顺序。没有改后端、重试阈值、播放意图、菜单、历史与同步协议或 [CT-127 观察点](ct127-tv.md)。

## 变更与回退

| 提交 | 审查重点 |
| --- | --- |
| `9ae4974c` | [页面回调测试](../../../android-tv/tests/run_tv_player_page_checks.py)先在原实现执行，再对照新实现。 |
| `fec26835` | `PlayerPageOwner` 区分页面与会话仍有效、界面可用、当前播放器、当前播放器可更新界面。生命周期脚本只补提取交接回调捕获的对象，保留旧分支和断言。 |
| `0e332010` | 单独修复分片续期夹具。基线的 `releaseFailedVod` 已是包可见，旧脚本仍搜私有签名，也缺初始化、时钟、控制条的撤销替身。加断言检查三项撤销，未改生产释放逻辑。 |
| `1524e0ce` | [TvPlaybackErrorPolicy](../../../android-tv/src/main/java/com/cloud/movie/tv/TvPlaybackErrorPolicy.java) 单独决定位置、原源刷新门槛、重连、硬解重试、换线前处理和备用书签资格。`PlayerErrorHandler` 按顺序执行有副作用的动作。 |
| `b5eabb64` | 增加准备、完播、迟到交接、解绑与已投递事件的行为对照。 |
| `73f16197` | `PlayerListeners` 在输出面绑定前安装屏幕常亮监听，绑定后依次安装字幕、轨道、HDR、缓冲、视频输出、准备、大小、完播及错误监听。保留直播与首帧处理次序。 |

生产步骤按监听器、错误恢复、所有权的逆序回退。测试随相应提交回退。分片续期夹具可以单独保留。

## 需要保持的差异

- 页面或会话已换，过期初始化结果仍由独立交接消息释放对应播放器和挂载。系统播放器丢失有效输出面时允许再次初始化。切集、退出、失败释放时先失效旧会话，`detachPlayer` 撤销回调、清空当前播放器，再调用后端释放。三种后端沿用 `markBaseReleased()` 清空监听。没有新增长期持有播放器的登记表。
- 首帧、准备、缓冲和异步格式探测还要核对实例及 `isFinishing()`。错误清理只核对页面、会话和实例。已经排队的重开与换线保持各自原有页面条件。屏幕常亮只认会话和播放器，文本与音频轨道另认原控制条。
- 先处理片库限制和直播，再判断分片续期、音频停滞、外部回环、原源重解析、网络重连、后端及解码回退。拒绝访问时先尝试原 CMS 刷新。符合条件的格式探测仍异步执行。随后依次尝试清晰度、下一条线路、历史跨源、终态手动操作。保留 `TvPlaybackRecovery` 的缓冲时钟和预算。
- 原集和解析结果共享最多 2 次网络重连，延迟 500 毫秒。卡住时首次可直开，第二次最多回退 5 秒。自动解码时满足原条件且当前位置至少 5 秒才重试硬解一次，延迟 250 毫秒。提前完播仍最多续连 3 次，每次延迟 450 毫秒。按原路径保留启动位置、精确备用书签、暂停意图及换线时钟。

## 离线复现

从 TV 所在仓库根目录执行。使用本机已有 JDK、Android SDK 和依赖缓存。页面与策略专项只需要 JDK、Git、Python 和仓库内 AOSP JSON 源码。其他脚本沿用原依赖。

```powershell
. ../.android-env/Activate.ps1
$env:MARCOMOVIE_TV_ANDROID_JAR = (Resolve-Path tools/android-36/android.jar).Path
$env:MARCOMOVIE_ANDROID_JAR = (Resolve-Path tools/android-35/android.jar).Path
python -B -X utf8 android-tv/tests/run_tv_player_page_checks.py --compare-ref 6b550af8
python -B -X utf8 scripts/test_cloudtv_player_lifecycle.py tv --compare-ref 569e21be
python -B -X utf8 android-tv/tests/run_tv_rebuffer_pause_checks.py --compare-ref 3f70c739
python -B -X utf8 android-tv/tests/run_tv_playback_pressure_checks.py --compare-ref 7051be7e
python -B -X utf8 android-tv/tests/run_tv_playback_ui_checks.py --compare-ref d502f39c
python -B -X utf8 android-tv/tests/run_tv_audio_stall_checks.py --compare-ref 570d8d6f
$cases = 'tv_segment_renewal','tv_seek_batch','tv_player_favorite','tv_home_remote','tv_buffer_recovery','tv_history_startup','tv_live_autoplay','player_lock','tv_stability'
foreach ($case in $cases) {
    python -B -X utf8 "android-tv/tests/run_${case}_checks.py"
    if ($LASTEXITCODE -ne 0) { throw $case }
}
```

## 实测和边界

- [回调夹具](../../../android-tv/tests/TvPlayerPageProbe.java.in)提取实际绑定、交接、释放和监听代码，使用可控主线程队列、假播放器及下游动作记录。基线与本次实现各过 146 项。另有 [76 项策略检查](../../../android-tv/tests/TvPlaybackErrorPolicyChecks.java)。临时内存副本逐个去掉页面、会话、实例检查，漏释放晚到播放器，强制直开时播放，放宽重连上限，去掉换线前复核，忽略准备时的暂停意图。8 个故意破坏的版本均编译成功并触发预期断言，未写回源码。
- 生命周期负对照中，销毁时晚到的 256 个播放器及挂载在旧版均未释放，本版各释放 256 个，退出后积压和过期隐藏回调均为零。旧暂停用例把暂停发成启动，本版暂停意图保留。压力对照的 240 次缓冲变化在本版只触发 1 次准备、1 次重绘。音频停滞负对照的两次网络重连在本版为零，按既有路径恢复至 4,400 毫秒。
- TV 实际 Java 源码编译通过，保留既有 Kotlin 注解、弃用与未检查操作提示。其余离线回归覆盖分片续期 94 项、收藏和更多菜单 799 项、播放锁 34 项、稳定性 154 项、连续定位、首页遥控、缓冲恢复、历史启动与直播。另在真实编译类上单独执行多源套件的 `testPlaybackFallbackProbeLimit`、`testExpiredPlaybackRecovery` 和 `testFailedDecoderRelease`。未跑会启动网络监听的多源整组。
- 宿主无法确认实际窗口焦点、设备首帧耗时、硬件解码与音频输出、真实网络换线。未制包、安装、启停设备或服务。联调由主会话在隔离环境复核切集后旧回调、暂停再缓冲、换线续播、收藏返回更多菜单、退出途中初始化晚到。若出现焦点丢失、首帧变慢、错集或释放遗漏，保留复现条件及对应版本后再定位。

后续主工程单独处理首帧等待和解绑后的播放器归属。对照命令、两个系统的隔离取样和剩余设备验证见 [CT-127](ct127-tv.md)。
