# CT-124　iPhone 与 iPad 弹幕对齐

本轮分支 `codex/ct51-ios` 快进到共享协议 `1dafc76e`。核心和离线测试见 `5ef2e2fd`，播放器与设置见 `268e9e3d`。变动限于 `ios/` 和本记录，版本、更新通道、共享脚本和其他平台保持原样。

## 入口与行为

| 对照 | iOS / iPadOS 落点与验证重点 |
| --- | --- |
| [CT-119～121](ct119-121.md) 的分集与综艺 | 详情页、分屏小窗、桌面模式及全屏选集保留日期、期号、上下段和版本文字。全屏按可用宽度换行，综艺卡片不按列表位置套用剧集元数据。内置自动匹配只接受共享协议给出的唯一分集。对日期标签，从同一详情其他线路取最多 32 个含日期和期号的公开、非生成短标签，只在本地消歧，不用顺序猜期。 |
| [CT-122](ct122.md) 的来源与密度 | 开启后保留片源自带弹幕、自配或订阅服务器。未配置服务器才查询内置六主源。当前 30 秒按类型、屏蔽规则过滤后满 30 条就停止，失败、无精确项或过稀再查六补源与豆瓣目录，各阶段最多取三个候选窗口。首个候选失败或过稀才并行尝试其余候选，每阶段总限时 10 秒。只使用一条轨道。 |
| 手动匹配 | 在播放器弹幕菜单显式搜索，内置手选并行列出两轮目录，先显示先到的分集，后续去重追加，保留筛选和位置。分集链接只作内存键，不展示、写盘或打印。手选在同一播放会话的小窗和全屏间沿用，切集或恢复自动后解除。关闭列表、切集、关闭弹幕、账号或隐私变更时取消旧查询。 |
| [CT-123](ct123.md) 的缓存与播放时钟 | 公开账号会话和订阅隔离，整集仅留最近一份，最多 12,000 条。分段复用实际覆盖区间，最多 24 段和 18,000 条。先完成当前窗，播放至有效第 18 秒才预取未覆盖的下一窗。暂停、切集及跳离时取消预取。保留跨窗活跃图层，过期、屏蔽项不抢占后续同 ID。 |
| 轨道与样式 | 正常到达与固定弹幕优先。同一整秒后续滚动弹幕遇到碰撞，100 毫秒内可按可用行数暂存，按播放时钟最多等 600 毫秒。拖动、重绑、关闭和筛选变化清空暂存。保留原生 28 点安全间隔及字幕避让。设置和播放器均可主动应用经典样式，11.2 点常规字、90% 不透明度、1.5 倍速度、全屏最多 14 行。原默认样式和用户开关保持不变。 |

## 隔离与资源

`prepare_ios.py` 规范化换行后核对协议及引擎 SHA-256，连同许可和声明复制到生成目录，加入 Xcode 应用资源阶段和 SwiftPM。运行时再校验。协议固定为 `870efdf15ab962fcdc1e39484689acbcb5e7442e1413e4c2c2ed22a7d5834f96`。

每次查询新建受限 QuickJS 上下文，只提供随机数和字符解码，再按顺序装入协议和引擎。用 `begin/tick/take` 驱动微任务。原生临时 URLSession 只允许固定 HTTPS 主机，拒绝跳转，禁用应用 Cookie、凭据和缓存，单响应最多 4 MiB。仅在优酷指定接口允许协议所需的临时访客字段。每个虚拟机最多 6 个请求，全局最多 8 个。按协议对受限端点执行 60 秒至 24 小时退避。关闭时不搜索，私密、个人网盘、外部媒体库和本地文件不进入联网目录。自配鉴权、播放地址、请求头和目录路径不进入内置查询。

## Windows 实测

- 在便携 Swift 6.4.4、Windows SDK 和 VS 开发环境中运行 `python -B -X utf8 -m unittest discover -s ios -p "test_*.py"`，60 项通过，无跳过。含轻量工程生成、资源打包引用、校验失败拒绝覆盖和实际 Swift 可执行夹具。没有 `swiftc` 的机器会跳过该 Swift 夹具。
- 可移植夹具从生产文件抽取 Foundation 模型、屏蔽、分段和窗口类型，与真实目录、HTTP、排轨代码共同编译。覆盖 30/29 条阈值、手选分批与取消、重名歧义、失败补查、整集跳转、跨账号隔离、邻窗和预取边界、屏蔽与过期 ID、碰撞时限、样式存取、拒绝跳转及超限响应。测试用离线目录和模拟响应，未接入用户站点、设备或真实授权。
- `swiftc -sdk $winSdk -parse` 检查本轮 18 个 Swift 源码和测试文件，独立解析 `ios/Package.swift`，均通过。解析只核对语法。
- `node scripts/test_portable_danmu.cjs` 通过，含《后会友期》日期期号、分段、版本和其他协议离线样本。
- `python -B -X utf8 scripts/check_public_content.py`、`python -B -X utf8 scripts/sync_readme_versions.py --check`、`python -B -X utf8 scripts/test_readme_sync.py`（4 项）、`git diff --check` 通过。

## Apple 端待验

Windows 缺 Apple SDK、Xcode 和模拟器。尚未完成原生工程类型检查、链接、SwiftPM/XCTest、iPhone/iPad 界面与真机播放。主会话另行执行的协议和网络对照不计入 Apple 设备验收。macOS 可执行以下步骤。

```bash
python3 -B -X utf8 ios/prepare_ios.py --light-simulator
(cd ios && swift test)
xcodebuild -project ios/RunnerProject/MarcoMovieIOS.xcodeproj -scheme MarcoMovieIOS \
  -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
python3 ios/run_ios_simulator_verify.py
xcrun simctl list devices available
```

对隔离 iPhone、iPad 模拟器分别设置 `SIMULATOR_UDID`，在应用宿主运行资源、受限 VM、模拟腾讯回包和手选列表用例。

```bash
xcodebuild -project ios/RunnerProject/MarcoMovieIOS.xcodeproj -scheme MarcoMovieIOS \
  -destination "platform=iOS Simulator,id=$SIMULATOR_UDID" \
  -only-testing:MarcoMovieIOSTests/PortableDanmuTests \
  -only-testing:MarcoMovieIOSTests/CT51InterfaceTests test
```

真机用测试媒体分别复测 AVPlayer、mpv，覆盖横竖屏、分屏、安全区、字幕避让、切集切号与前后台取消。再对照《后会友期》同日多期和上下段、《嫁金钗》第 1 集、《三体》2023 第 1 集、《法医秦明》2016 第 1 集。记录首批结果延迟、跨窗连续性、内存和掉帧。外部目录可用性、剪辑时间轴偏差和限流仍会影响实际密度。
