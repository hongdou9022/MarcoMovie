# CT-134　电视有声播放、焦点和退出

以 `f6635013` 为代码对照。本次只做 TV 播放器和独立诊断探针的宿主验证。已复现并修正暂停后误续播、菜单关闭消息滞后和初始化线程超时后漏掉释放的路径。**Android 7.0 有声播放时数十秒的主线程等待仍待设备复测。**

## 旧日志能说明什么

原始记录为 `New/build/ct125/qa/finalqa-24-{0-idle,1-video,2-audio,3-paused}.log`。对应[上次隔离包及运行条件](ct127-tv.md#最后一次设备复核)，包来自 `659443a7`。下表是该轮单核 ARM32 Android 7.0 完整探针的读数。前四个时间从各进程启动算起，最长等待只统计已执行的主线程消息，单位均为毫秒。

| 模式 | 首次确认输出 | 菜单七项就绪 | 关闭四项就绪 | 返回首页 | 最长等待 | 欠载 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 未播放 | — | 27,204 | 30,181 | 32,722 | 4,470 | 0 |
| 同视频流去音轨 | 46,013 | 48,801 | 51,005 | 56,170 | 9,284 | 0 |
| 带音轨 | 47,470 | 173,474 | 229,478 | 246,518 | 58,143 | 91 |
| 带音轨后暂停 | 58,860 | 未发确认键 | — | — | 27,466 | 11 |

- 仅视频组一条 `stage=4 delay=3127 state=BLOCKED` 的主线程栈从 `PlaybackControls.<init>` 进入 `TvHardwareCapability.readStaticHardware`，停在 `MediaCodecList.initCodecList`。可以确定控件构造调用了会争锁的接口。采样无法给出单次持锁时长，也无法解释带音轨组的全部等待。
- 带音轨组在 106,507 发送确认键，119,931 显示，157,349 布局，173,270 弹窗拥有窗口焦点，173,474 首次满足七项检查。174,948 内容视图已移除，208,626 仍为 `hidden=1 cleared=0 window=1 focus=1`。229,478 才确认引用清空。播放器错误为 0。225 条状态事件包含多种回调和快照，不能按 225 次再缓冲计。栈中的 `LoopbackTrace.onIsPlayingChanged` 只存在于完整探针。
- 暂停组在 87,953 确认意图和实际输出都为假，87,971 的 `BEFORE_MENU` 仅 `window=0`，随后第 7 步失败。同期系统界面无响应，因果关系未定。此次失败与下文注入的临时音频焦点丢失分别处理。
- 同包精简探针带音轨和暂停组都返回，最长等待仍为 76,022 和 12,868，未采集欠载。更早的 `1003 operation=1` 为另一次释放超时。本轮四份日志均未记录播放器错误。此前 Android 6.0 四组均返回，不能据此推断其他电视表现。

## 修复与对照

| 宿主注入条件 | 基线 | 当前行为 |
| --- | --- | --- |
| 已准备的标准 Media3 点播暂失音频焦点，随后手动暂停或切换 | 8 种输入在焦点恢复后全部误续播 | 0/8 误续播。3 种明确播放命令保留意图，暂停后可再次主动播放 |
| 移除「更多」窗口，推迟分发关闭通知 | 引用和打开标记仍在，旧回调可覆盖新选择，替换弹窗后旧返回回调执行 1 次 | 同步清空归属，旧返回回调 0 次，保留新按钮或时间轴选择 |
| 人为阻塞首次解码器枚举 | 在 UI 线程发起 | 复用 `player-init`。正常、取消、换页三次均能处理 UI 消息，仅当前页绑定预览 |
| 模拟 API 23 和 24，正常音量，播放图标刷新 92 次且状态只变化一次 | 每组主线程查音量 2 次，按钮重绘请求 92 次 | 主线程查询 0 次，重绘请求 2 次，标题刷新检查保留 92 次 |
| 音轨创建和释放配置取值相同、引用不同 | 释放回调后保留旧快照 | 最后一条释放回调清空快照，旧音轨迟退时保留新配置 |
| 后台等待超时，释放仍在排队或引擎仍在构造 | 两种情况下底层释放各 0 次 | 交还主线程后各释放 1 次，普通过期命令仍取消 |

**焦点与返回**　 [Media3 的播放状态](https://github.com/androidx/media/blob/1.10.0/libraries/common/src/main/java/androidx/media3/common/Player.java#L1254-L1284)区分播放意图、实际输出和抑制原因。保留原再缓冲判断，新增已准备、无错误、仍想播放且处于 `STATE_READY` 的临时音频失焦。其他抑制原因、片尾重播、直播、投屏和其他内核沿用原逻辑。窗口失焦独立处理。按 [Android 7 Dialog 的关闭顺序](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-7.0.0_r1/core/java/android/app/Dialog.java#L323-L350)，在 `onStop` 清理当前弹窗，延迟的取消操作再核对页面、会话、弹窗序号及替代窗口。播放控件注册和注销[窗口焦点监听](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-7.0.0_r1/core/java/android/view/ViewTreeObserver.java#L420-L442)。窗口重新获焦时只修复缺失或无效的焦点，避开锁定、其他弹窗、切换中、后台、小窗和画中画，不主动抢系统窗口或启动播放。

**主线程**　 播放器初始化前读取原静态硬件报告，交回仍有效的页面再注册预览设置。该查询仍可能延后播放器就绪，未消除系统枚举成本。没有内核的空闲探针不再绑定预览。若在初始化完成前主动打开「更多」，菜单原有硬件判断仍可能遇到冷缓存。静音提示改由现有工作线程查询，回到主线程后重新验证播放器、会话、页面和前台状态。120 轮本地 `download` 缓冲起止没有读取片库身份或恢复模式，受管片源每次符合条件的缓冲开始读取一次模式。保留 240 次缓冲状态边沿以及原恢复、重试和切线策略。

**退出**　 对项目锁定的 Media3 1.10.0 用 `javap -p -c` 检查 `DefaultAudioSink$Configuration.buildAudioTrackConfig` 和 `DefaultAudioSink$AudioOutputListener.onReleased`，[两处各自构造配置对象](https://github.com/androidx/media/blob/1.10.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/DefaultAudioSink.java#L1839-L1921)。按同一播放器回调的未释放数量管理详情快照，播放器释放的清理块也会复位，忽略迟到初始化。快照清空只证明应用侧状态已清。按 [ExoPlayer 线程约束](https://github.com/androidx/media/blob/1.10.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/ExoPlayer.java#L135-L147)，引擎操作仍在指定主线程。后台调用方超过既有 15 秒预算仍收到超时，但保留已排队的释放。构造失败或超时时，在同一队列随后清理未交出的引擎。测试用两个线程和闩锁控制实际 `FutureTask` 的取消与执行，模拟等待到期，不需睡眠 15 秒。主线程本身的同步 `release()` 仍可能等待系统。

## 回归入口

在工作树根目录激活 Android 环境，依次运行。宿主测试抽取生产回调，使用可控的窗口、服务和播放器替身。诊断入口另编译真实 TV Java 源码及独立探针。

```powershell
. ../.android-env/Activate.ps1
python -B -X utf8 android-tv/tests/run_tv_audio_focus_checks.py --compare-ref f6635013
python -B -X utf8 android-tv/tests/run_tv_rebuffer_pause_checks.py --compare-focus-ref f6635013 --compare-ref 3f70c739
python -B -X utf8 android-tv/tests/run_tv_playback_pressure_checks.py --compare-preview-ref f6635013 --compare-ref 7051be7e
python -B -X utf8 android-tv/tests/run_tv_buffer_recovery_checks.py
python -B -X utf8 android-tv/tests/run_tv_playback_diagnostics_checks.py
python -B -X utf8 scripts/test_cloudtv_player_lifecycle.py tv
```

- 焦点与音轨回归 120 项，CT-127 诊断 215 项。TV 1,815 个应用类通过 API 23 回调依赖检查，独立未签名探针通过 D8、归档和对齐检查。另用同一编译结果运行音频回退 422 项、播放详情 58 项、稳定性 154 项。编译器提示缺少 Kotlin 注解枚举 `MigrationStatus.STRICT` 的类文件，以及弃用 API 和未检查操作。
- 输出看门狗 155 项、播放页归属 147 项、错误策略 76 项、对话框焦点 69 项、播放页收藏 799 项、锁定 34 项通过。另验播放 UI、音频停滞、合并快进和弹窗归属。生命周期覆盖 256 次切换，退出残留任务为 0，256 次待交接销毁各释放一次。

## 联调判读

沿用 [CT-127 四种模式](ct127-tv.md#独立-aosp-测试步骤)及原时限。探针使用合成 `download`，没有当前线路、剧集和书签。播放组走真实播放器、出帧与音轨检查。探针主动显示工具栏并请求「更多」焦点，发送确认和返回键，最后直接调用 `leavePlayback()`。这些步骤未覆盖从任意控件连续遥控导航、片库进度结算或扬声器实际出声。

- 完整模式新增 `ACTIVITY_WINDOW` 区分宿主窗口和弹窗的 `WINDOW`，`SUPPRESSION` 记录播放器抑制原因，`AUDIO_TRACK` 记录音轨初始化或释放、采样率和缓冲字节，`PLAYER_RELEASED` 标记播放器释放回调。仅记录已交付的回调，监听解绑或进程收尾后缺失的事件无法证明泄漏。
- 两种模式的 `AFTER_MENU.cleared` 同时要求弹窗引用和打开标记清空。`EXIT` 至 `EXIT_DONE` 单独记录同步退出调用的经过时间和主线程 CPU 毫秒，包含离页处理。播放器、控件、播放时钟三个引用必须全部清空，然后还须等到首页就绪。宿主注入 3,100 毫秒经过时间和 19 毫秒 CPU，仅用于验证字段和判定条件。
- 仍需在相同条件下对照完整与精简探针，在新系统和实体电视分别记录有声音轨、欠载、窗口归属、菜单可操作时刻、关闭和退出。若暂停后检查时窗口仍无焦点，原用例继续报失败。本轮未连接设备，未修改模拟器、音频优先级、默认音量或超时。
