# CT-124 Windows 桌面弹幕

2026-12-29，在 `codex/ct52-windows` 基于共享协议 `1dafc76e` 完成。运行器与匹配为 `f2c14bf9`，播放器、设置、排轨与回归为 `9dac4b75`。核对 Release 的 cloud_tv.exe 仍为 0.7.8+85，随包 Node 为 22.22.3。仅在此工作树本地提交。

## 播放入口和行为

- 对照 [CT-119～121](ct119-121.md)，Windows 详情的卡片、列表、网格以及播放页选集保留实际日期、期号、上下段和版本。换线或切集读取当前站点与视频，续播按待恢复位置取窗。电影文件的年份和分辨率不算综艺日期。保留原有电影版本、剧集校准和手动修改片名。
- 日期没有期号时，只从同部详情的其他线路提取带日期与期号的短标签，每条最多 96 字符，排除生成标签、网址、本地媒体和私密、凭证标识。去重后超过 32 条整批舍弃，避免裁掉冲突。提示只交给本地 JS 判断，首轮和补查都使用。只采用协议给出的唯一精确分集。无原始集名时不按数组下标补集，允许用户手选和恢复以前的选择。
- 对照 [CT-122](ct122.md)，弹幕原始默认关闭。开启、服务地址留空、普通点播才使用内置目录。配置过服务时继续原有服务路径。直播、隐私模式、私密站点、本地文件、个人网盘与媒体库不触发内置匹配。播放器设置中的手动搜索随目录分批显示，支持来源筛选、回车、点击和取消。保存用户选择时写回原校准记录，使用 `ctdm:` 摘要重新定位分集，不保存目录播放网址。自动匹配不会替换手选。
- 先查腾讯、爱奇艺、优酷、哔哩哔哩、芒果 TV、360。以当前 30 秒窗口经过时间偏移、类型开关及屏蔽过滤后的数量比较，达到 30 条即可结束。没有命中、失败或不足时才自动补查搜狐、咪咕、乐视、韩剧 TV、人人视频、爱壹帆及豆瓣目录，补查最多试 3 个不同候选。稀疏结果可先显示，有更合适的结果才切换。手动查找可浏览两轮目录。不同来源不叠加。
- Windows 只启动同包 `data/node/node.exe`，通过标准输入传递查询。各次操作独立 VM，校验协议与引擎，执行共享协议约束的 HTTPS 请求。不会传入个人配置、播放线路或账号凭据。先传回 403/429 退避再发目录分组，按协议限流键暂停 60 秒到 24 小时。自动选择总预算 14 秒，切集、关闭和退出取消在途任务。单个分段失败后间隔 5 秒重试，成功的空段可缓存。
- 对照 [CT-123](ct123.md)，内置先载当前窗，随后根据播放位置预取下一窗。复用整集和相邻覆盖区间。上一窗已经过期、被隐藏或屏蔽的 ID 不会挡住当前评论。整秒滚动弹幕同刻撞轨时按播放时间最多暂存 600 毫秒，正常到达与固定弹幕优先，拖动和切换清除旧轨道。
- 在播放器「弹幕设置」中可选「经典样式 · 小字全屏」。Windows 使用 14 逻辑像素、90% 不透明度、全区、1 倍滚速和最多 14 行。保持现有默认值、开关、偏移、屏蔽与授权设置。Windows 行为由平台判断和内置提供器限定，未改其他平台入口。

## 验证环境与结果

使用工作树内 `tools/flutter`（Flutter 3.38.9、Dart 3.10.8）、`tools/pub` 与隔离副本 `tools/ct124/flutter` 的现成依赖锁。仓库锁要求 Flutter ≥ 3.47.0、Dart ≥ 3.13.0，未更改。同步并核对 lib、test、windows_native 及共享脚本。在隔离目录执行 `cmake -S packages/quickjs_engine/native -B packages/quickjs_engine/native/build -A x64` 和 `cmake --build packages/quickjs_engine/native/build --config Release --parallel 4`，将 QuickJS 桥加到 PATH，设置 `MARCOMOVIE_TEST_MPV`、`MARCOMOVIE_PYTHON_EXE`，使用本地 FFmpeg、Miniflare 临时库与随机端口回环媒体。未连接原 8787 或使用真实账户。

| 运行项 | 结果 |
| --- | --- |
| `node scripts/test_portable_danmu.cjs` | 通过，含同日冲突、版本、别名、窗口和限流 |
| 隔离目录执行 `flutter build windows --no-pub --release --build-name=0.7.8 --build-number=85` | Windows x64 通过，最终构建 46.9 秒 |
| `python -X utf8 ../scripts/prepare_catpaw_runtime.py --platform windows --destination build/windows/x64/runner/Release/data/node` | Release 和便携目录的协议、引擎、运行器、许可和说明均与源码字节一致 |
| 使用 Release 的 node.exe 运行 `flutter/test/ct124_windows_runner.cjs`，参数为 Release 的 `data/node/danmu` 目录 | 模拟 403/429、提示留在本地、次轮暂停和非目录地址拒绝通过 |
| `flutter analyze --no-pub --no-fatal-infos --no-fatal-warnings` | 0 错误，9 个警告，242 个提示，逐行比对无新增行诊断 |
| `flutter test --no-pub --reporter expanded` 弹幕相关 7 个文件 | 62 项通过，含 29/30 阈值、缓存、取消、屏蔽、暂存、手选、两种窗口宽度和播放器绘制 |
| 使用 Flutter SDK 中 Dart 直接运行 `flutter_tools.snapshot test --no-pub --reporter expanded -j 4`，显式传入排除文件名含 harmony 或 ohos 的 225 个文件 | 全部夹具就绪后 1936 项通过，0 跳过、0 失败，耗时 2 分 13 秒 |
| `python -X utf8 web/scripts/flutter_media_probe.py --sdk tools/flutter --project tools/ct124/flutter` 和单跑 `test/ct52_account_test.dart test/ct52_library_test.dart` | 3 项和 12 项通过，含 95 秒取帧、临时账号与同步冲突 |
| `python -X utf8 -m unittest discover -s flutter -p "test_*.py"` | 33 项通过 |
| `git diff --check`、`scripts/check_public_content.py`、`scripts/sync_readme_versions.py --check`、`scripts/test_readme_sync.py` | 通过，版本回归 4 项 |

初次全量测试暴露电影分辨率和文件名被当作综艺日期的问题，已修正，并复测电影多版本和 AI 整理后的 S01E01 标签。最初隔离环境还缺 QuickJS 桥和合同夹具，补齐后重测。协议 SHA-256 为 `870efdf15ab962fcdc1e39484689acbcb5e7442e1413e4c2c2ed22a7d5834f96`。

## 在线抽样与边界

显式开启 `flutter test --no-pub --dart-define=CT124_PUBLIC_PROBE=true test/ct124_windows_runtime_test.dart`。仅用公开片名和期名。下表是一次运行的分段条数，不代表同时在屏条数或未来保证。耗时从选源开始到取得首窗，包含进程和网络。

| 样本 | 来源 | 前两个 30 秒窗 | 首窗毫秒 |
| --- | --- | --- | --- |
| 后会友期 20261022，另一线标第 1 期 | 芒果 TV | 132 / 105 | 1199 |
| 后会友期 20261022 第 2 期 | 芒果 TV | 115 / 61 | 1209 |
| 后会友期 20261029 第 3 期上 | 芒果 TV | 87 / 72 | 1244 |
| 后会友期 20261029 第 3 期下 | 芒果 TV | 78 / 33 | 1228 |
| 嫁金钗 2026 第 1 集 | 优酷 | 228 / 116 | 1396 |
| 三体 2023 第 1 集 | 腾讯视频 | 600 / 596 | 841 |
| 法医秦明 2016 第 1 集 | 搜狐 | 422 / 363 | 2441 |

每组用实际缓存和排轨器跳到 0、18.8、29.3、37、59.3、61.5 秒并回到 18.8 秒。1280 × 720，按 14 像素估算字宽，每次推进 1.7 秒，49 段都有可见项。另运行 `flutter test --no-pub --dart-define=CT124_PUBLIC_PROBE=true test/windows_danmu_and_mdk_test.dart --plain-name "CT124 PlayerScreen"`，用模拟视频和时钟进入真实播放器组件，读取另一线路提示，经 Release Node 在线取回《后会友期》弹幕，在 1.5 秒检查绘制器有活动项。组件测试未加载原生 window_manager 插件，不能证明系统全屏切换。

尚未验证真实片源片头、广告或不同剪辑的长时同步、实机高 DPI 多屏全屏切换和安装包覆盖升级。外部目录可用性与限流会变化。下一步由主会话合并后按 Windows 制包流程复核实际设备播放、切集、手选恢复和关闭时的进程退出。本分支未推送、未合并到主工程、未发布。
