# CT-139　iPhone 与 iPad 弹幕跨端复核

基线 `83485236`，分支 `codex/ct139-ios-review`。对照 [CT-125～132](ct125-132.md) 和 CT-136 的手机、电视样本，离线复现并修复同日选期和倍速时钟两类问题。保留手选、用户样式、集号与版本校验、账号和私密空间限制。共享脚本、网络协议、版本和更新渠道未改动。

| 本地提交 | 影响 |
| --- | --- |
| `aacf0b89` | 详情小窗和全屏的绘制时钟采用播放器倍速，隐藏、暂停和拖动时重置插值 |
| `32593c6c` | 自动选期复核纯日期条目，增加真实共享协议输入、手选与慢回调测试 |

## 同日不同期

[合成目录](../../../ios/Tests/ct139_catalog.cjs) 在本地 Node VM 里运行仓库固定的 `protocol.js`，用内存目录替代搜索。Swift 解码实际首批和最终数据包，调用生产 `PortableDanmuCatalog`。只替换该目录为基线文件重跑同一批输入，逐例记录选择和分集读取。下表计数包含明确不应自动匹配的反例。

| 样本 | 基线正确 | 修复后正确 |
| --- | ---: | ---: |
| 同日两期，有无副标题的四种组合，正倒序，明确期号、仅日期、唯一和冲突提示 | 40/40 | 40/40 |
| 其余正确对照，包括上下段、单独日期、正片、加更和抢鲜版 | 18/18 | 18/18 |
| 同一目录混有纯日期行和同日同段带期号的正片 | 0/12 | 12/12 |

手机端发现的单侧缺副标题问题在这份共享脚本中没有重现。另一个问题出现在目录中同时出现 `20261022` 和 `20261022 第2期：乙` 时。协议会把纯日期行当作唯一可选条目。调换顺序仍会选到它。另测了短日期格式、括号、跨线提示和首批只有纯日期、后续补齐其他期的情况。基线 12 次均取了不应读取的分集，修复后这 12 次没有读分集。

只有候选本身缺期号且依赖日期时，Swift 才等完整目录复核。同日同段有其他普通条目就放弃该候选，保留手选。不会自行指定另一个下标。明确期号仍可先显示。70 组均检查手选列表的期名和顺序，并按选中的页面加载后一个窗口。另测 A 首段 45 条、次段 2 条，B 的 80 条延迟返回时手选剪辑版 C，最终保持 C。

[数量门槛](../../../scripts/fixtures/ct125/reselection.json) 11 组和[时间轴](../../../scripts/fixtures/ct125/timeline.json) 16 组仍通过。时间轴样例向原生分集行注入字段。当前共享脚本只给出分集标题、页面和可选的 tvId，分段只传覆盖范围及弹幕行。真实来源未传到客户端的片头、剪辑、广告差异无法用这些样例判定。

## 倍速与恢复

原绘制时钟在两次播放器回调之间固定按 1 倍推算。用 Windows Swift 编译基线插值函数，以可控时间替代系统时钟。每 250 毫秒更新一次媒体位置，60 Hz 逐帧采样，虚拟墙钟两小时。下表为插值位置减去按实际倍速计算的媒体位置。

| 播放速度 | 基线最小至最大误差 | 修复后最小至最大误差 |
| --- | ---: | ---: |
| 0.5 倍 | 0 至 +116 毫秒 | −1 至 0 毫秒 |
| 1 倍 | 0 毫秒 | −1 至 0 毫秒 |
| 1.5 倍 | −117 至 0 毫秒 | 0 毫秒 |
| 2 倍 | −234 至 0 毫秒 | −1 至 0 毫秒 |

[Swift 回归](../../../ios/Tests/MarcoIOSCoreTests/DanmuWindowTests.swift) 另含 0.75、1.25、1.75 倍。七档各 432,001 帧，绝对误差均不超过 1 毫秒。每次回调以真实位置重新计时，切速保留未取整的插值，停滞时最多推算 1,500 毫秒媒体时间。取段和预取仍按播放器实报位置及用户偏移。滚动样式的速度独立于视频倍速。

全隐藏、关闭、清空旧集分别在 0 毫秒停两秒再恢复，434 毫秒的测试条目均未在 0 毫秒提前出现。1.5 倍播放到媒体位置 450 毫秒时入轨，下一帧移入视口。回跳到 0 毫秒后可再次进入。另测短距离显式拖动、跨段回跳、变速、暂停、隐藏时取消和恢复后预取。

## CT-136 脱敏分钟回放

仅从本地 Git 对象只读取得 `f0fd07e4:android-mobile/tests/fixtures/ct136-danmu.json` 和 `0168a832:android-tv/tests/fixtures/ct136-tv.json`。20 份分钟样本共 6,568 条滚动弹幕。每份用独立内存响应连续读两个窗口，全部只读取一次，40 个窗口的有效量均与输入一致。

下表为额外的本地临时宿主实验，未将跨端样本编入 iOS 测试或应用。抽取 Swift 绘制循环、游标、排轨和时钟代码，以可控显示时钟、矩形图层替身和样本字宽代替 UIKit 测量与合成。画布 720×405 和 1536×960，60 Hz，视频 1.5 倍，滚动倍率 1.5，字号 24，最多 14 行。按首次进入矩形视口的不同 ID 计数。两轮输出相同。

| 十份一分钟样本一组 | 有效量 | 小画布进入视口 | 大画布进入视口 |
| --- | ---: | ---: | ---: |
| 手机样本 | 2,796 | 2,019 | 2,712 |
| 手机样本按已有标记屏蔽 | 2,693 | 1,985 | 2,614 |
| 电视样本 | 3,772 | 2,664 | 3,696 |

例如《嫁金钗》手机样本第 20 分钟两个窗口有 244 和 191 条，合计 435 条。小画布进入 250 条，大画布进入 432 条。轨道可用空间会影响显示量。不同来源的字宽和采样批次不同，结果不能推算设备帧率、实际对白同步或平台优劣。

## 可执行复验

Windows Swift 6.4.4、Windows SDK、VS 编译环境、Node 24.14.1。便携 Swift 可用时运行以下命令。

```powershell
python -B -X utf8 -m unittest discover -s ios -p "test_ct124_danmu.py"
python -B -X utf8 -m unittest discover -s ios -p "test_*.py"
node scripts/test_portable_danmu.cjs
python -B -X utf8 scripts/check_public_content.py
python -B -X utf8 scripts/sync_readme_versions.py --check
python -B -X utf8 scripts/test_readme_sync.py
git diff --check 83485236
```

弹幕宿主 3 项、iOS 全量 61 项均通过，无跳过。全量已包含宿主组和轻量工程生成检查。实际编译运行 Foundation 生产代码，另用 `swiftc -parse` 检查七个改动的 Swift 文件及包清单。用 `swiftc -frontend -parse -swift-version 5` 分别指定 `arm64-apple-ios14.0` 和 `arm64-apple-ios15.0` 完成七个文件的语法检查。共享脚本、公共内容、版本一致性和版本同步 4 项及差异检查通过。

**仍需 Apple 环境验证。** Windows 无 Apple SDK 和 Xcode，未做原生工程类型检查、链接、XCTest、签名、IPA、模拟器或真机播放。未访问站点、真实账号或设备。在独立 macOS 副本运行以下步骤，随后分别用 AVPlayer 和 mpv 检查 iPhone 横竖屏、iPad 分屏、小窗和全屏交接、长按变速、手选后切集、暂停恢复及真实对白偏移。

```bash
python3 -B -X utf8 ios/prepare_ios.py --light-simulator --min-ios 15.0
(cd ios && swift test --filter DanmuWindowTests)
xcodebuild -project ios/RunnerProject/MarcoMovieIOS.xcodeproj -scheme MarcoMovieIOS \
  -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
python3 -B ios/run_ios_simulator_verify.py
```
