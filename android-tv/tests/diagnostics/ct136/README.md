# CT-136 · TV 弹幕 Android 位图探针

[构建脚本](../../run_tv_danmu_ct136_device.py)仅生成独立、未签名的 instrumentation APK，测试包 `local.ct136.drawt`，目标固定为 `local.al14.tv`。业务代码由目标包提供。探针不启动首页或播放器，不读账号，不访问弹幕服务，也不需要节目媒体。

## 构建和运行

在检出目录根部使用 JDK 17、Android 36 平台和含 D8、aapt2、dexdump、zipalign 的构建工具。使用 TV 原有的依赖清单及本地缓存。下列脚本默认在临时目录检验后清理，`--apk` 保留产物，路径须为 `android-tv/build` 下尚不存在的 APK。`--host-only` 只编译并运行离线断言，不能取得设备指标。

```powershell
. ../.android-env/Activate.ps1
python -B -X utf8 android-tv/tests/run_tv_danmu_ct136_device.py --apk android-tv/build/ct136/draw-unsigned.apk
```

由联调人员用隔离目标包相同的测试密钥签名并安装，确认目标包包含这一轮 TV 的 `DanmakuView` 和排轨接口。以下命令只在指定的隔离模拟器上执行。先给 `$serial` 赋值，指向该模拟器的 ADB 序列号。先短测上、下和剧集首尾四份，再按需要运行完整对照。

```powershell
adb -s $serial shell am instrument -w -r -e samples 'upper,lower,drama0,drama30' -e hz 10 -e hidden 1 local.ct136.drawt/com.cloud.movie.tv.Ct136Draw
adb -s $serial shell am instrument -w -r -e samples all -e hz 60 -e profile both -e hidden 1 local.ct136.drawt/com.cloud.movie.tv.Ct136Draw
```

| 参数 | 值与默认行为 |
| --- | --- |
| `samples` | 默认 `all`。可用英文逗号拼接名称，不能重复 |
| `hz` | 10、15、30（默认）、60。为合成时间网格，每次都跑 1 倍和 1.5 倍 |
| `profile` | `default`（默认）、`classic`、`both` |
| `hidden` | 默认 0。1 表示每个完整分钟结束后再全隐藏，拖至该分钟第 19 秒，检查全图透明并恢复可见文字 |

- `issue1,issue2,upper,lower` 对应《后会友期》第 1、2 期和第三期上、下。`drama0,drama10,drama20,drama30` 对应《嫁金钗》第 1 集从 0、10、20、30 分钟开始的各一分钟。八份数据使用估算半字宽。
- `issue1px,drama0px` 使用 CT-123 的两份历史像素宽。与其余样本分开统计。现有[夹具](../../fixtures/ct136-tv.json)没有加更的独立分钟、字形、正文、实片或网络计时。

## 判据

- 先看 `CT136 READY`，再看每组 `BEGIN`、两条 `WINDOW`、一条 `COST`。启用全隐藏时，每组另有 `HIDDEN ink=0` 和恢复位置。末尾必须有 `CT136 COMPLETE runs=N`，结果码为 -1，无 `ERROR` 或 `FAIL`。短测为 8 组、16 窗，完整双样式为 40 组、80 窗。不要仅凭 adb 进程退出码判断。
- 探针检查每窗确有填充像素、没有提前入画、两窗唯一入画数之和等于引擎累计入画次数、同时可见峰值不超过 64。全隐藏另验无活动槽、无文字填充、全图透明和恢复后确有像素。不能挂载私有显示或缺少业务接口会失败，记录错误阶段和代码位置。
- `COMPLETE` 表示上述检查通过。迟到和未显示量仍需按样本、样式、步长、设备及字宽误差比较。10 Hz 用于连通性检查。对照[宿主历史结果](../../../../docs/client-upgrade/android-library/ct136-tv.md)时选 60 Hz，比较 `slots` 与历史几何可见数。不能用宿主估算量充当 Android 像素结果。

## 离线验收已采集的日志

把上面每条 `am instrument -w -r` 命令的完整标准输出分别保存为一个文件，保留原始状态行和返回码。支持 UTF-8 和带 BOM 的 UTF-16。已有日志可直接校验，无需 ADB、JDK 或重新打包。以下路径是示例。

```powershell
$check = 'android-tv/tests/diagnostics/ct136/check_log.py'
python -B -X utf8 $check build/ct133/qa/drawt-full.log --csv build/ct133/qa/drawt-full.csv
python -B -X utf8 $check build/ct133/qa/drawt-short.log --short --csv build/ct133/qa/drawt-short.csv
python -B -X utf8 android-tv/tests/diagnostics/ct136/test_check_log.py -v
```

- [校验脚本](check_log.py)默认验收 `all`、60 Hz、两种样式、开启隐藏恢复的 40 组 80 窗。加 `--short` 验收 `upper,lower,drama0,drama30`、10 Hz、默认样式、开启隐藏恢复的 8 组 16 窗。两者均含 1 倍和 1.5 倍，不会把截断的完整日志当成短测。
- 按探针输出顺序核对各组身份、计数、时间网格、字宽来源和耗时，要求每条状态码为 1，末尾有正确的 `COMPLETE` 组数和 `INSTRUMENTATION_CODE: -1`。全隐藏要求每组记录 `ink=0`，恢复位置须为该分钟绝对起点加 19,000 毫秒。探针确认恢复后出现新像素才会输出 `HIDDEN`，没有输出恢复后的像素数量。
- 用夹具核对原时间戳归窗、可观测时间范围和末尾截断。前 30 秒的条目可在后 30 秒才入画，第二窗的首次时刻以第二窗起点为零。每窗都要求有实报的 `ink`、`early=0` 和相符的缺失分项，两窗 `slots` 之和要等于该组 `admissions`。允许如实报告迟到、未显示和仅几何相交。日志没有逐条像素或原始位图，离线检查只能核对探针汇总，不能重新测量像素或独立证明设备来源。
- 成功输出 `PASS CT136` 和各窗合计，退出码为 0。缺窗、重复、错组、计数矛盾或失败码均报错并返回非零。可省略 `--csv`。指定时须在已有目录中使用新的 CSV 文件名，通过后才写入，每窗一行，UTF-8 带 BOM。隐藏时的 `ink` 单列为 `hiddenInk`。汇总耗时应按 `sample,profile,speed,hz` 每组取一次 `COST` 字段，整份日志只取一次 `assetUs`。
- [离线测试](test_check_log.py)用合成日志校验两种规模、跨窗、缺失与拒绝条件，不产生设备实测结果。

## 分钟结束时的计数复核

MuMu #3 使用 `db22dabb` 时，短测和完整日志都在 `upper` 默认样式 1 倍处报 `repeat admission`，两窗合计 349 个 ID，排轨器累计 350 次。另一次单测的 `drama30` 经典样式 1.5 倍为 393 个 ID、394 次。这些运行均失败，不能用于交付验收。

旧探针先把可读位置设成 60,000 毫秒才判断结束，没有同位置的位图采样，累计次数却在之后的另一次主线程任务读取。用生产 `LayoutEngine` 和近似字宽回放，逐帧去重，再单独加一次旧终点排轨。三个差值都来自新 ID，未复现相同 ID 再次接纳。旧日志没有系统绘制调用栈，不能确认触发额外绘制的具体回调。

| 回放 | 最后采样位置（毫秒） | 采样内唯一数 / 累计数 | 仅补 60,000 毫秒后新增的行号与时间戳 |
| --- | ---: | ---: | --- |
| upper 默认 1 倍 10 Hz | 59,900 | 349 / 349 | 346，59,997 毫秒 |
| upper 默认 1 倍 60 Hz | 59,983 | 349 / 349 | 346，59,997 毫秒 |
| drama30 经典 1.5 倍 60 Hz | 59,975 | 393 / 393 | 473，59,980 毫秒 |

行号从 0 开始，位置及时间戳相对样本分钟起点。构建脚本在宿主运行上述三项对照。现场须使用新探针重跑短测和完整矩阵。新版只公布实际绘制帧的位置，结束时停在最后一帧。每批之间视图临时不可见，避免系统独立刷新。测量时逐帧核对累计接纳次数和唯一可见数，批间和末尾另查计数是否改变，原有跨窗、提前和隐藏恢复检查仍执行。隐藏测试先确认视图本身已恢复可见，单独关闭弹幕类型并检查全图透明。

## 计量口径

真实 Android 主线程在私有显示上挂载 TV 业务视图。禁止父容器另画子视图，显式调用 `DanmakuView.draw`，每帧清空 1920 × 1080 的 ARGB 软件位图。采用真实 `Paint` 和默认或经典 TV 配置。用“测”和“0”构造近似目标字宽的独立占位字符串，ID 保留样本行号，按时间稳定排序。以 `setLegacyItems` 注入整个分钟，每分钟独立起跑，前后相邻分钟没有数据。

模拟播放位置按 `round(round(frame × 1000 / hz) × speed)` 毫秒单调推进，传给实际播放中绘制入口，满 60 秒停止，不为真实帧间隔等待。每批约 32 毫秒让出主线程。原有自适应行数会受测量负荷影响，`minRowCap` 记录观察到的最低行数上限。结果只覆盖绘制和排轨，不含视频、解码、网络、预取、设备屏幕合成及真实帧率。

| 输出 | 口径 |
| --- | --- |
| `WINDOW startMs, valid` | 按原时间戳归入两个 30 秒窗。绝对媒体起点与夹具条数，跨窗入画仍归原窗 |
| `slots, ink` | 前者按引擎几何条件统计首次相交的唯一 ID。后者在同一软件画布调用真实文字填充前后读取字形覆盖区域，仅在有非透明像素发生变化时确认。仅描边露出不计 |
| `missing, noSlot, noInk, tailMissing` | 未确认像素量为 `valid - ink`，由未到视口和到视口但未证实填充两部分构成。最后一项是其中靠近一分钟末尾、剩余观察时间不足迟到阈值的子集。拥挤或截断也可能造成未显示 |
| `firstSlotMs, firstInkMs` | 本窗条目第一次进入视口、第一次确认填充的媒体时间，相对本窗起点。-1 表示未见 |
| `early, late, maxWaitMs` | 提前进入视口数、首次填充超过 600 毫秒加一个最大媒体步长的条数、首次填充相对原时间戳的最大等待。阈值见 `lateLimitMs` |
| `COST widthInput, textPx, meanErrPx, maxErrPx` | `estimatedEm` 按当前字号换算，`historicalPx` 按对应样式的历史像素宽。记录当前字号和 Android 字宽对目标的平均、最大绝对误差 |
| `frames, peak, admissions` | 主动绘制帧数、同时相交峰值、引擎累计入画次数。以上均非像素计数 |
| `READY assetUs, COST prepUs` | 整份资产首次读取及解析时间。各组独立记录视图创建、配置、挂载、生成文字、量字、排序及注入耗时。均为设备单调时钟微秒 |
| `firstDrawUs, firstInkDrawUs, firstInkUs` | 首次绘制耗时（可能空白）、首次出现填充那一帧的绘制耗时，以及从该组准备开始到该帧结束的累计墙钟微秒 |
| `totalDrawUs, elapsedUs` | 组内所有 `draw` 耗时之和，包含探针像素读回。整组墙钟还含准备、清屏、计数和调度，不含额外隐藏场景。不能据此推断实时播放延迟 |

离线验证覆盖 10 份夹具的 3,772 行、两种字宽单位、8 组速度与时间网格、边界归窗、提前、迟到、缺失与末尾截断统计。另检验 API 23 回调依赖、DEX 类范围、包名、目标、无权限声明、APK 对齐和夹具字节一致性。宿主排轨对照不能替代修复后的设备像素复测。
