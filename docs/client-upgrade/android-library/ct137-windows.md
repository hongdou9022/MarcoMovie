# CT-137 Windows 逐线搜索、网关与解码对照

2026-12-29 · `codex/ct137-windows` · 基线 `f6635013`。修复和关闭配对回归在 `4818c33e`，离线对照和原生取帧在 `940e4e01`。

## 结论和范围

**离线复现了网关切换后的旧结果复用，以及 HTML 错误页被当成无匹配。** Windows 的聚合搜索、缓存、统计、详情、选集和播放器均使用工程已有实现。网络响应和脚本返回来自夹具。没有连接真实片源、配对设备、用户账号或原站。以下结果不能推断当前同网 Android 与 Windows 的真实命中率、画面首显时间或线路恢复情况。

- [CT-121](ct119-121.md) 曾在同网观察到瓜子本机适配失败，而手机插件能返回结果。柚子和太奇在 Android 直接调用时也有连接中断。[CT-28](ct28-36.md) 记录过文采返回网页。文采与文才是不同来源。这些是选取故障样本的依据。
- 瓜子使用原 WEX 适配入口，模拟宿主只提供本机成功或已有适配错误。柚子、太奇、文采分别用通用 CMS 响应模拟连接中断、响应提前结束、HTTP 成功但正文为 HTML。名称仅作对照，不代表这三站当前插件、接口或真实响应。另设一个只能走已配置网关的原生插件样本。
- 两个检索词为《后会友期》《嫁金钗》，详情分别提供 20261022 第 1 期与第 1 集的合成条目。四个模拟源均经过 `WindowsCatalog`、`WindowsSearchSession`、`CmsClient.searchAcrossSites`、`playableDetail` 和 `resolveEpisodeForPlayback`。媒体使用仓库自制 HEVC/AAC 文件。

## 复现与修复

| 触发条件 | 基线实际表现 | 修复后 |
| --- | --- | --- |
| 瓜子模拟回退成功，关闭网关，保持网络和查询不变，本机已可正常返回 | 重搜在 180 秒缓存内复用旧卡片。打开详情提示网关配置已更改 | 重搜实际调用本机，正常打开脚本分集。直接打开旧卡片仍被拒绝 |
| WEX 回退或原生插件网关，同一地址更换配对，再搜同名 | 两条路径均得到旧卡片 | 搜索响应按配对隔离。同一配对重复搜索仍可命中缓存 |
| 原生插件网关，新旧配对返回相同影片 ID | 可从详情缓存读到前一次配对的详情 | 详情缓存按当前配对隔离，旧卡片和原生分集不能带到另一配对 |
| 直接网关搜索还在等待时更换配对，旧请求随后成功 | 返回旧卡片 | 丢弃旧结果，提供单线重试。搜索、详情与播放地址解析都校验请求归属。配对变化不计入线路故障 |
| 聚合搜索收到 HTML 错误页 | 宽松 XML 解析显示「没有匹配」，没有重试入口 | 明确的 HTML 文档提示「片源返回了网页」，可单独重试，正文不进入提示。合法空 XML 仍记一次无匹配 |

缓存使用进程内对象标识，未把凭证或搜索词写入统计。账号、目录、网络和筛选逻辑沿用原规则。保留 [CT-131](ct131-windows-search.md) 的提前展示、3 秒后手动重试和原始超时预算。未增加自动配对、自动重试或新的转发条件。未改网关协议、鉴权、脚本适配器、依赖锁、平台版本和发布通道。

## 本机复查

在已完成离线依赖准备的 Windows Flutter 项目目录执行。第一行指向本地构建的 Windows 播放库，按实际位置调整。未设置此环境变量时，原生取帧一项会跳过，其他回放仍可独立执行。

```powershell
$env:MARCOMOVIE_TEST_MPV = (Resolve-Path 'build/windows/x64/runner/Release/libmpv-2.dll').Path
flutter test --no-pub --concurrency=1 --reporter expanded test/ct137_windows_search_test.dart test/windows_wex_gateway_fallback_test.dart
```

- 日志中的 `CT137 fixture` 为故障和恢复对照。未配对的适配错误只提示本机失败，已配对后符合原条件的瓜子样本走模拟网关。网络错误和网页响应不会因此转发。逐条重试保留已返回结果。另测网关超时后重试、搜索和详情取消后立即重试、旧回调迟到以及配对切换。
- `CT137 loopback` 为可用响应的独立对照。逐行列出搜索路径与耗时、详情路径与耗时、地址解析耗时、首次取得有效 PNG 的耗时。播放器开启视频解码、关闭音频输出，每次用新播放器读取仅绑定本机回环地址的合成样本。检查实际取流、非零画面尺寸及 PNG 签名。时间包括等待和截图开销，未测桌面窗口合成及实际屏幕首显。
- 真实同网复核需要主会话分别记录 Android 直接调用、Windows 本机及 Windows 显式配对三组。使用同一时段、同一来源和同一期集，区分缓存与真实请求。搜索、详情、首帧分别填报。上一步失败，后续步骤记未到达。记录错误类别，避免保留私有地址、令牌和响应正文。

### 一次隔离回环实测

各格依次为搜索、详情、地址解析、首次取帧毫秒数，0 表示不足 1 毫秒。已配对组中只有瓜子样本模拟了实际网关回退，其余三条仍由本机处理。所有媒体均为同一个回环文件，共 16 次成功取帧。两组用于验证处理路径，不能比较真实网络速度。

| 片名 | 来源样本 | 本机 | 已配对 |
| --- | --- | --- | --- |
| 后会友期 | 瓜子 | 39 / 2 / 3 / 72 | 9 / 3 / 1 / 73 |
| 后会友期 | 柚子 | 14 / 12 / 6 / 105 | 2 / 1 / 0 / 75 |
| 后会友期 | 太奇 | 14 / 1 / 0 / 74 | 1 / 5 / 1 / 70 |
| 后会友期 | 文采 | 14 / 1 / 0 / 69 | 1 / 2 / 0 / 74 |
| 嫁金钗 | 瓜子 | 4 / 1 / 0 / 80 | 5 / 2 / 0 / 140 |
| 嫁金钗 | 柚子 | 2 / 1 / 0 / 69 | 2 / 2 / 0 / 81 |
| 嫁金钗 | 太奇 | 2 / 1 / 0 / 72 | 2 / 1 / 0 / 86 |
| 嫁金钗 | 文采 | 2 / 1 / 0 / 72 | 2 / 1 / 0 / 73 |

## 回归与交付

- Flutter 3.38.9、Dart 3.10.8。复用本工作树的隔离构建与原生桥。逐一校对 6 个改动的 Dart 文件与 `pubspec.lock`，测试副本与工作树一致。
- 单并发 15 个文件共 126 项通过，包含原生回环取帧。静态分析 0 个错误、9 个警告、242 条提示，与基线一致，改动行无新增诊断。

```powershell
flutter test --no-pub --concurrency=1 --reporter expanded `
  test/ct137_windows_search_test.dart `
  test/windows_wex_gateway_fallback_test.dart `
  test/ct131_windows_search_test.dart `
  test/ct131_windows_search_ui_test.dart `
  test/ct121_guard_search_test.dart `
  test/ct121_wex_runtime_test.dart `
  test/ct52_search_test.dart `
  test/ct52_flights_test.dart `
  test/ct52_drives_test.dart `
  test/ct52_routes_test.dart `
  test/guard_source_test.dart `
  test/source_verification_test.dart `
  test/search_source_notice_test.dart `
  test/spider_extensions_test.dart `
  test/windows_072_rework2_test.dart
flutter analyze --no-pub --no-fatal-infos --no-fatal-warnings
```

- 工作树根目录检查项为 `git diff --check f6635013`、`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`。均通过，版本同步含 4 项正反例。
- 仅本分支本地提交。未执行完整 Release 构建、重新打包、部署、推送或合并。取消只保证本机不再接受旧回复，不保证远端已停止工作。
