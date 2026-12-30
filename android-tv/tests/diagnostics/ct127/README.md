# CT-127 / CT-135 回调缓冲统计

使用原独立探针和已登录的隔离测试包。离线构建依赖本机已有的 Android 环境、SDK 和仓库依赖缓存，输出须为 `android-tv/build` 下的新文件。

```powershell
. ../.android-env/Activate.ps1
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2'
python -B -X utf8 android-tv/tests/run_tv_playback_diagnostics_checks.py --target local.ct139.tv --apk android-tv/build/ct135-buffer/unsigned.apk
```

入口为 `local.ct139.probe/com.cloud.movie.tv.Ct127Probe`。长播参数仍为 `-e isolated ct127 -e mode audio -e port 18127 -e soakSeconds 7200`，回环样片为 `/ct135-long.mp4`。脚本仅在宿主编译、回归并生成未签名探针。

## 读数

- `CT135 SAMPLE` 的 `sampledBuffering` 累加采样瞬间处于缓冲的次数。一般每 30 秒一次，接近目标时可缩短。同编号 `CT135 BUFFERING` 显示从首个有效样本至当前的回调统计。`wallMinusMediaMs = elapsed - advanced`，正值表示媒体进度落后。差值不等同于缓冲时长。
- `CT135 REJECT` 只在长播采样检查拒绝观测时输出，保留首次不满足的条件和待采样编号。会话或首帧、音视频选轨、播放状态、计数器缺失分别用 `SESSION`、`TRACKS`、`PLAYING`、`COUNTERS` 表示。时间或进度未前进、音频或视频输出未增加、疑似跳播分别记为 `CLOCK`、`POSITION`、`AUDIO`、`VIDEO`、`JUMP`。完成后重复采样和非法负值分别记为 `COMPLETE`、`INVALID`。已读到计数且有上次有效值时一并列出四个差值。被拒绝的观测不计入有效样本。超时、系统进程中断和其他异常可能没有此行，不能用上一个样本推断哪项检查失败。
- `CT127 BUFFERING` 在原 `TOTAL` 之前输出。`preFrame` 从每代准备到首次 `FRAME`，`postFrame` 从首次出帧到检查菜单前，按代累加。`soak` 单独统计长播采样窗口，与 `postFrame` 有重叠，不能相加。`complete=1` 表示长播达到原目标，整轮仍看 `TOTAL`。中止时 `complete=0`，`elapsedMs` 计到失败、超时、释放或换代等观察终点，可长于最后一次有效采样。
- 只按当前准备代次 `onPlaybackStateChanged`（`event=0`）进入和离开 `STATE_BUFFERING` 计时。忽略重复状态、实际播放和意图回调及菜单快照。与 `t` 同用回调送达时的 uptime 毫秒，可能受主线程调度影响，不能据此推断网络、音频或画面实际停顿时长。
- `starts` 为窗口内新进入次数，`carryIn` 为从窗口前延续的段数。`sumMs`、`maxMs` 仅算与该窗口重叠的部分。采样时 `open=1` 表示当前段尚未结束，已计到采样时刻。到窗口边界仍未收到离开回调时计入 `cut` 并冻结时长，跨首帧的后半段计入下一窗口的 `carryIn`。未观测（包括精简模式）为 `-1`。
- 两类明细达到上限后汇总继续更新。宿主夹具先耗尽两类明细，再在两次采样间注入 1,003 段，断言瞬时采样命中 0 次，回调累计 3,116 毫秒，最长 114 毫秒。另覆盖跨首帧、旧代迟到、未闭合、超时和有符号进度差。统计不参与通过判定。
