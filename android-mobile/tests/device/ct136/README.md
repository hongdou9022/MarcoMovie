# CT-136 移动端弹幕绘制探针

测试包 `local.ct136.drawm`，唯一目标 `local.al14.mobile`。使用目标内的 `com.cloud.movie.DanmakuView`。APK 只含 instrumentation、统计代码和从[现有夹具](../../fixtures/ct136-danmu.json)提取的数字数组，无业务类副本和额外权限。代码未启动业务 Activity，未请求节目、账号或网络。运行 instrumentation 会重启 QA 目标进程。

## 编译与联调

从工作树根目录执行。需要本地 Android 环境、已有的安卓依赖缓存和移动端源码。默认编译当前源码供探针引用，也可加 `--classes` 传入与 QA 目标匹配的移动端 classes.jar 或编译目录。脚本先跑纯 JVM 统计检查，再用 SDK 编译、D8 打包、对齐和校验，不签名、不安装、不调用 adb。

~~~powershell
. ../.android-env/Activate.ps1
$probe = 'android-mobile/tests/device/ct136/build.py'
$dir = 'android-mobile/build/ct136/draw136'
python -B -X utf8 $probe --apk "$dir/ct136-drawm-unsigned.apk"
~~~

主会话用 QA 目标同一证书签名。以下命令仅供主会话在指定 QA 设备执行，`$serial` 为设备序列号，`$signedProbe` 为已签探针文件。先用 1 份样本检查挂载和像素读取，再跑完整矩阵。测试包独立于目标包。

~~~powershell
adb -s $serial install -t -r $signedProbe
$entry = 'local.ct136.drawm/com.cloud.movie.Draw136'
adb -s $serial shell am instrument -w -r -e layout portrait -e sample 0 -e rate 1.5 -e stepMs 80 -e hidden true $entry | Tee-Object -FilePath "$dir/smoke.txt"
python -B -X utf8 $probe --verify "$dir/smoke.txt" --layout portrait --sample 0 --rate 1.5
adb -s $serial shell am instrument -w -r $entry | Tee-Object -FilePath "$dir/all.txt"
python -B -X utf8 $probe --verify "$dir/all.txt" --csv "$dir/all.csv"
~~~

| 参数 | 默认及选项 |
| --- | --- |
| layout | all 为 portrait 720×1280、landscape 1280×720、tablet 1536×960。可指定其中一种。另可单选 inline 720×405，与早期手机内嵌尺寸对应 |
| sample | all 为 10 份各一分钟。0–3 依次为《后会友期》第 1 期、第 2 期、第 3 期上、下。4–9 为《嫁金钗》第 1 集的 0、10、20、40、45、47 分钟 |
| rate | all 或单选 1、1.5。视频进度步长由取整后的墙钟步数乘倍速得出。弹幕滚动速度保持移动端默认值 |
| stepMs | 默认 80，可选 16–120 的整数。每次绘制推进合成墙钟，默认两档对应媒体时间 80、120 毫秒。减小步长可提高分辨率，会增加绘制量 |
| hidden | 默认 true，每分钟结束后另选已出现文字的时间点，先确认画布有墨迹，再把三种类型全关，要求无文字调用且整张透明。false 跳过该对照 |

每条 `-e 参数 值` 对应验收命令中的 `--参数 值`。完整默认运行应有 3 次 MOUNT、120 条 WINDOW、`DRAW136 COMPLETE windows=120`、`INSTRUMENTATION_CODE: -1`，单布局单样本单倍速应有 2 条 WINDOW。检查器要求每个预期窗口恰好一条，核对夹具数量、过滤、首个有效时间、参数、非零水位和像素证据，无提前显示、无 FAIL。迟到和未观测到的条目保留原数，不用期望的显示总量替代实测。某些平台可能拒绝创建私有显示、无法挂载或缺少同签名的 QA 包，此时不能将编译成功视为实测通过。

## 口径与边界

- 通过 Android 私有虚拟显示和 Presentation 挂载真实视图，请求密度 320 dpi。MOUNT 记录实际密度及建窗、就绪耗时。三种尺寸是固定画布，不切换系统方向，不测真实手机或平板屏幕。父布局抑制额外的自动绘制，主线程分批调用 `view.draw(Canvas)`，使用软件 ARGB 位图。无播放器解码、页面加载、硬件合成、触控和真实刷新率测量。
- 夹具共 2796 条，103 条命中固定规则。每个样本单独使用直载弹幕，均为滚动。每 24 个估算像素合成一个“甲”，余下 12 像素用“0”，命中标记的首字换成“乙”，交给生产屏蔽规则处理。实际字体、宽度和排轨由 Android 测量。每行使用独立对象与 ID，即使文字相同也分开计数。fontPx、meanWidthErrorPx、maxWidthErrorPx 记录字号及本分钟实际占位字宽与夹具估值的差。不能还原原文、字形、真实剪辑或对白同步。
- `startMs` 是媒体绝对时间。每分钟连续回放两个左闭右开的 30 秒窗口，再多画 1000 毫秒观察尾部。每次推进不等待真实媒体时间，步长会影响是否观测到排轨和迟到。额外尾段只用于判断第二窗来源的条目是否已出现。
- **按画面所在窗**统计。waterIds 是满足生产可见标记、实际在视口内的唯一 ID 数，peak 是单帧水位峰值。inkIds 只计填充文字调用前后，裁剪后的文字矩形中确有像素改变且结果非透明的唯一 ID，描边或仅有排轨都不算。每帧先清空位图。在填充调用当下取证，后续覆盖不在测量范围。跨窗仍在画面的条目两窗分别计数。firstInkMs 是本窗首个有像素证据的相对毫秒，可能来自上一窗。
- **按源时间归窗**统计。raw、blocked、eligible 分别是来源数、命中标记数和可显示数。firstEligibleMs 是首个有效源时刻，firstNewMs 是本窗来源首次出现像素的时刻，均相对本窗起点。early 为早于源时间，late 为超过源时间 600 毫秒才出现，含离散采样误差。maxLagMs 为最大延迟。spill 是第一次出现已跨过本窗结尾的数量。miss 为回放至尾段结束仍未观察到填充像素的有效条目，可能包含排轨容量限制、采样或像素判定影响。来源可见数为 eligible 减 miss。不能把 inkIds 跨窗相加当成全片唯一数。
- **耗时均为墙钟微秒**。prepUs 从构造样本条目到应用配置和就位，firstDrawUs 是首个 draw 调用耗时，可能为空帧。firstPixelUs 从开始准备到首个有填充像素的绘制结束，含测试调度，第二窗不重新准备，这三项记为 -1。firstInkDrawUs 是本窗首个有填充像素的 draw 耗时。framesPerMinute 与 drawUsPerMinute 含额外尾段，两行重复记录同一分钟的值。所有 draw 耗时包含探针读像素开销，不能作为日常播放性能或联网首条耗时。-1 表示该项未测得或不适用。

本地只完成离线统计、编译和 APK 校验。设备数据以主会话保存并验收的 instrumentation 输出为准。
