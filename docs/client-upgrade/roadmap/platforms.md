# 后续平台交接计划

## 范围与前置条件

本计划覆盖 Windows、iPhone、iPad 的 CloudTV 现状和后续验收。Android 手机、平板和 TV 先按各自交接设计完成开发与验证，稳定后再启动对应平台工作。本文记录源码现状和拟实施事项，尚无本轮设备验收结果。

CT-09 网站唯一订阅来源目前只适用于已授权的 Android 两工程。Windows、iOS 是否隐藏现有手工订阅入口需单独确认。未获授权前保留其原有来源和导入能力，账号托管订阅独立隔离。

## Windows

工程位于 `flutter/`。CloudTV 代码以 Windows 平台判断保护，禁止影响同目录 HarmonyOS 等入口。

| 源码位置 | 已有行为与待核对事项 |
|---|---|
| `flutter/lib/core/cloudtv_windows.dart` | HTTPS 登录、安装标识、凭据存储、跨进程序列化、令牌刷新、账号散列目录身份、条件下载、设置同步及整体冲突选择。补查失效清理、缓存恢复、轮换响应丢失、版本变化和多进程换号。 |
| `flutter/lib/ui/windows/windows_cloudtv_card.dart`、`windows_shell.dart` | 账号卡支持登录、同步、退出和设置冲突选择。当前登录后直接等待同步，需分开显示登录、订阅、偏好结果，并补设备管理和独立重试。 |
| `flutter/lib/core/storage_service.dart` | 托管条目使用 cloudtv-managed 前缀，公开导出排除该条目。核对实际启动加载、恢复、导入、缓存写入和删除路径。有效空目录也须保留发布版本。 |
| `flutter/lib/ui/adaptive_shell.dart` | Windows 入口与通用布局共存。检查首页、搜索、详情、播放器读取的站点身份，验证普通和托管同键不串用。 |
| `flutter/test/cloudtv_contract_test.dart`、`cloudtv_fixture_media_test.dart` | 契约解析及受控媒体测试。媒体测试需独立回环夹具，不能直接当作应用界面播放通过。 |

当前 sync 先请求已下线的 danmu-provider，再获取订阅并处理偏好。移除该请求，保留本机弹幕配置。同步失败需区分网络不可达与明确失效。设置映射需核对 windowsPlaybackEngine 对契约枚举的支持，无法表示的值不得回写。补充账号覆盖层、离线待办和逐字段冲突，避免换号把上账号全局设置上传。

### Windows 工作顺序

1. Android 双端 CT-01、02、04、08 验收稳定后，核对最终 Worker 协议和 Windows 本端数据目录、凭据存储及登录行为。
2. 实现独立会话状态与设备撤销。检查并发进程、迟到请求、退出清理和离线恢复。落实设置账号隔离，保留原有 Windows 本机偏好。
3. 将网站快照完整接入现有托管目录，处理 200、304、503、空目录、损坏文件及网站离线。设置与目录分别重试。网站权限明确失效后锁定对应缓存。
4. 实现字段级离线队列与冲突处理。核对播放与现有配对接播入口，按 CT-06 的标识兼容计划验证。不在本批扩大为唯一来源。
5. Windows 独立构建、自动化测试、桌面操作与跨端复测后记录证据。

### Windows 验收

在 Windows 的 `flutter/` 下运行 `flutter pub get`、`flutter analyze --no-fatal-infos --no-fatal-warnings`、`flutter test test/cloudtv_contract_test.dart` 和新增的 CloudTV 测试。全量运行 `flutter test` 并记录已有失败与本次新增失败。按仓库 Windows 构建流程执行 `flutter build windows --release`，验证完整运行目录及原有播放运行时。

实机验证登录、重启、双进程令牌轮换、设备撤销、账号切换、仅网站断网、全机断网、不同字段合并和同字段冲突。检查键盘、鼠标、窗口缩放和播放器首帧。回环媒体测试需依照 `web/scripts/flutter_media_probe.py` 的夹具准备流程运行，保留独立日志。

## iPhone 与 iPad

工程位于 `ios/`，原生 Swift / UIKit。手机与平板共享工程，登录时固定登记 ios_phone 或 ios_pad。多任务和旋转只影响界面布局，不改变已登记类型。

| 源码位置 | 已有行为与待核对事项 |
|---|---|
| `ios/Sources/MarcoIOSCore/Services/CloudTVAccount.swift` | Actor 管理 Keychain 会话、安装 ID、刷新任务和请求代次，提供配置、设置、配对、发送与状态接口。补查撤销、刷新失败、设备列表与缓存恢复。 |
| `ios/Sources/MarcoMovieIOS/Features/Settings/CloudTVAccountPanel.swift` | 设置页登录、手动同步、配对、退出及冲突整体选择。当前先同步偏好再获取订阅，偏好失败可能阻断下载。拆分触发并补启动、回前台和网络恢复。 |
| `ios/Sources/MarcoIOSCore/Storage/IOSStorageManager.swift` | 托管订阅采用 cloudtv-managed 身份，公开导出排除。核对恢复、启用、缓存和账号切换，保证空发布后旧目录不恢复。 |
| `ios/Sources/MarcoMovieIOS/Features/Settings/SettingsDetailViewControllers.swift` | CloudTV 设置入口。检查触控、旋转、分屏和返回后的状态更新。 |
| `ios/Sources/MarcoMovieIOS/Player/CinemaPlayerViewController.swift` | 已有发送电视接播和旧弹幕提供器调用。清理失效弹幕接口，核对当前账号身份、集名编码、版本及首帧回归。 |
| `ios/Tests/MarcoIOSCoreTests/CloudTVContractTests.swift` | 使用 Web 样本验证真实 CMS 解析和稳定 key，需补会话、缓存与冲突测试。 |

### iOS 工作顺序

1. 等 Android 需求与接口稳定后，先完成 iOS 会话、设备撤销、缓存和换号隔离。Keychain 不保存密码，登录失败不清除有效离线会话。
2. 接入独立订阅更新与冷启动恢复，覆盖条件请求、有效空目录和权限失效。区分网站不可达与片源不可达。
3. 完成设置字段映射与账号覆盖层。核对播放器内核枚举、弹幕单位和本机范围，禁止自动回传截断值。实现持久待办、逐字段三方合并和用户选择。
4. 分别验证 iPhone 触控与 iPad 多栏、分屏、旋转。核对配对、接播、搜索、详情、首帧与续播。独立登记两种形态的结果。

### iOS 验收

在 macOS 上先执行 `python -X utf8 -m unittest discover -s ios -p "test_*.py"`。按项目说明准备运行时后执行 `python -X utf8 ios/prepare_ios.py --light-simulator`，在 `ios/` 下执行 `swift test`，再执行 `python -X utf8 ios/run_ios_simulator_verify.py`。轻量模拟器不覆盖完整运行时和设备打包。

使用独立测试签名，分别验证 Xcode 26 的 iOS 15 和 Xcode 16 的 iOS 14 设备构建链。按 [项目规范](../../../AGENTS.md)执行 Mach-O 与 IPA 验包。iPhone、iPad 各自执行登录、断网重启、撤销、换号、设置冲突、播放及接播。模拟器、设备构建和真机结果分开记录。

## 共同验收与交付

- 对照 [Android 交接设计](../design/README.md)和 [接口档案](../api-contract.md)，逐项确认可复用业务规则及本端差异。CT-09 的跨平台扩展须单独确认。
- 使用测试网站及账号 A/B，验证相同用户名不同站点隔离、令牌轮换、延迟响应、撤销后重启、缓存损坏和有效空目录。
- 同类型设备修改不同设置自动合并，同字段异值由用户选择。确认设置故障不会阻塞订阅，离线编辑重启后仍可恢复。
- 与 Android TV 验证配对和约 95 秒接播，覆盖拒绝不断播、过期、重复消息和权限变化。服务端接口缺口另列任务。
- 每个工作包同步更新 [需求](../requirements.md)、[平台矩阵](../platform-matrix.md)、[验收](../acceptance-tests.md)、[变更记录](../change-log.md)，协议变化同步更新接口档案。记录代码位置、验证命令、实际结果及未验项。

## 其他平台待评估

macOS、tvOS、HarmonyOS、Android Lite 暂不进入开发。当前 Web 的 clientKinds 未包含这些平台。先评估账号类型、平台能力、运行时、接口和发布门槛，再单独立项。macOS 使用独立 `macos/`，tvOS 使用 `tvos/`，HarmonyOS 使用 `flutter/ohos/`，Lite 使用 `lite/`。禁止借用其他端身份或自行复制 Android 唯一来源规则。
