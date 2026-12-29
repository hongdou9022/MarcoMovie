# CT-125　iPhone 与 iPad 连续播放弹幕选轨

从 [CT-124](ct124.md) 的 `75e3a5e4` 快进到 `e1e8eae3`，只引入主会话提供的[跨段样本](../../../scripts/fixtures/ct125/reselection.json)和说明。保留 `eeab872a` 的综艺日期识别、私密标签过滤和超过 32 条提示时放弃推断的规则。

| 本地提交 | 作用 |
| --- | --- |
| `ce6c1eae` | 区分提前返回和完整目录，按当前窗口复查内置轨道，处理暂停、隐藏、快进和旧结果，补离线回归 |
| `cec3bbf7` | 全屏与小窗共用 `DanmuWindowPlayback` 和 `matchedDanmu`，统一请求、预取、取消、自配服务和手选策略。可单独回退这一步 |

## 复现与修复

Windows Swift 6.4.4 使用同一目录实例连续请求两个 30 秒窗口。夹具让主目录先报告 A，165 毫秒后返回包含 B 的完整结果。初次跑基线时，第一窗拿到 A 的 45 条，第二窗只剩 A 的 2 条，调用顺序是首轮目录、A0、A1、补充目录。首窗中止的主目录被当作完整结果保留了五分钟。

修复后，首窗在 B 到达前给出 A 的 45 条。第二窗先交付 A 的 2 条，补齐首轮目录后采用 B 的 80 条。实际调用顺序为首轮目录、A0、A1、首轮目录、B1。若两者一起返回，第二窗直接读已知的 B，无需重新搜索。只展示一条轨道。

- 首次选择仍优先主目录。后续先读已绑定的内置页，按当前半开区间内通过显示类型和屏蔽词的条数比较，排除上一窗尾部。原轨至少 30 条就保留。原轨 1 至 29 条时，替代轨至少 30 条并且达到原轨两倍才切换。原轨为零时可采用有内容的替代轨。
- 每轮先复用已知候选，再按需补齐未完成的目录。主、补两组分别最多试三个不同页面，保留原有请求限额和退避。复查按订阅、账号会话、节目、季、分集、窗口和筛选条件记忆，最多保留 64 条。成功决策缓存五分钟，空失败短暂退避。不会为时钟重复通知启动轮询。
- 跨平台替换还要求共享协议给出唯一精确分集、年份相符、去除平台展示标签后的片名和分集标识一致。存在版本、上下段、剪辑或时间轴疑点时维持原轨。用户手选和已选自配服务保持绑定，片源直链沿用原入口。隐私空间、本地文件、个人网盘和外部媒体库不进入内置自动选源。
- 全隐藏、暂停、缓冲或拖动会中断当前自动任务和预取。保留已有选择和用户偏好，恢复后按当前位置处理一次。任务代次、窗口、播放键和账号共同阻止迟到结果覆盖当前画面。预取仅在当前段完成并播放到有效第 18 秒后启动。

## 本机验证

- `python -B -X utf8 -m unittest discover -s ios -p "test_*.py"` 在行为修改和重构后各通过 60 项，无跳过。便携 Swift 已加入 PATH，设置 Windows SDK 和 VS 编译环境。可用 `python -B -X utf8 -m unittest discover -s ios -p "test_ct124_danmu.py"` 单跑弹幕宿主组。
- Python 向临时 Swift 可执行程序传入共享 JSON 路径，11 组逐一调用生产目录和窗口代码。通过 0 对 7、15 对 30、16 对 30、29 对 30、29 对 57、29 对 58、30 对 90 等边界。样本不随应用打包。其他用例覆盖首次匹配、目录晚到、重复通知、手选、版本冲突、筛选变化、慢回调、暂停与恢复、预取顺序及取消。所有节目、页面和网络响应均为本机夹具。
- `swiftc -sdk $winSdk -parse` 检查本次变更的 11 份 Swift 文件，另解析 `ios/Package.swift`。共享协议离线回归 `node scripts/test_portable_danmu.cjs` 通过。
- `python -B -X utf8 scripts/check_public_content.py`、`python -B -X utf8 scripts/sync_readme_versions.py --check`、`python -B -X utf8 scripts/test_readme_sync.py`（4 项）及 `git diff --check` 通过。未改变版本、更新通道或共享运行代码。

## 待验边界

Windows 缺 Apple SDK 与 Xcode。本轮未运行 Apple 原生工程编译、XCTest、模拟器、真机或外网正片。标签和窗口边界不能证明两个平台没有未标注的片头或剪辑差异。保留手选，不对不同时间轴推断补偿。

在隔离 macOS 工作树运行以下命令。宿主测试可直接读取共享样本，模拟器应用沙箱没有仓库文件时仅跳过该矩阵用例。

```bash
python3 -B -X utf8 ios/prepare_ios.py --light-simulator
(cd ios && swift test --filter DanmuWindowTests)
xcodebuild -project ios/RunnerProject/MarcoMovieIOS.xcodeproj -scheme MarcoMovieIOS \
  -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
python3 ios/run_ios_simulator_verify.py
```

后续用隔离测试媒体分别复测 AVPlayer 和 mpv，覆盖 iPhone、iPad 分屏、小窗与全屏交接、横竖屏、暂停快进、切集、切号、全隐藏后恢复、手选及自配来源。记录真实首窗延迟、第二窗密度、换轨时画面与字幕是否连续。

## CT-125 补充复核　完整目录和时间轴

基线 `f82c5c7f`，本地提交 `680f8cbc`。修改限原生 iOS 的内置弹幕目录、候选与缓存、Swift 测试和离线测试入口。小窗和全屏共用该目录。首轮密度选择、用户手选、直链与自配服务的规则保持原样。

在基线上复现了两种误切。共享时间轴样本第 4 组的两条轨道相差一秒，第二窗仍请求 B。另一组在预览中给出 A、B，最终目录撤回 B，第二窗却直接使用早期预览的 B。两组当时的调用顺序均为首轮目录、A0、A1、B1。

- 首窗仍能先显示 A 的 45 条。后续只对已绑定的自动内置轨道加验。原轨可见 2 条时先交付原轨，复用完整目录或按需完成原轨所属的那轮查询。主源和补源分开确认。原轨被撤回、候选不再唯一、预览和最终结果冲突、目录未完成时，都不能据此切换。重放已有决策同样要核实双方。
- 即使没有额外字段，两侧也须有明确且一致的年份、节目和可靠的集号、期号或日期，分段需对齐。仅同名正片、两侧年份都未知、不同上下段和不可信剪辑均维持原轨。按日期对应期号时继续使用本地提示，不按列表顺序推断。
- Swift 从分集行读取版本、剪辑、时长、时间轴、片头与偏移。字段名、单位、值和标识大小写均需一致。仅单侧有值、值不可信或单位不同就不换轨。相同页面不同时间轴隔离缓存。附加字段不写进网络请求、用户配置或持久化数据。

### 本地离线验证

- Windows Swift 6.4.4 实际编译并运行生产目录和窗口代码。`python -B -X utf8 -m unittest discover -s ios -p "test_ct124_danmu.py"` 通过 2 项，最终 `python -B -X utf8 -m unittest discover -s ios -p "test_*.py"` 通过 60 项，无跳过。
- [timeline.json](../../../scripts/fixtures/ct125/timeline.json) 的 16 组样本逐行注入两个节目候选的分集 JSON，经过生产解码和同实例连续两窗调用。3 组切至 B 的 80 条，13 组留在 A 的 2 条且未请求 B 的窗口。[reselection.json](../../../scripts/fixtures/ct125/reselection.json) 原 11 组全部通过。另测了目录先后撤回、主补源交叉复核、同页不同时间轴、快退重放、缺年份、同名正片、期号冲突、手选和首轮选择。
- `swiftc -sdk $winSdk -parse` 解析修改的 5 个 Swift 文件、播放服务、小窗和全屏入口，另解析 `ios/Package.swift`。清空当前进程的 SDKROOT 后，用 `swiftc -frontend -parse -swift-version 5 -target arm64-apple-ios15.0` 对上述 8 个源文件做语法检查。
- `node scripts/test_portable_danmu.cjs`、`python -B -X utf8 scripts/check_public_content.py`（5210 个文件）、`python -B -X utf8 scripts/sync_readme_versions.py --check`、`python -B -X utf8 scripts/test_readme_sync.py`（4 项）和 `git diff --check f82c5c7f` 通过。

**验证边界**　基线的共享 `protocol.js` 构造分集行时只输出标题、页面地址和可选的 tvId。新增保护能核对传到 Swift 的字段。本次未改共享协议，不能据离线注入样本断言上游已有的所有时间轴信息均能到达客户端，未标注的实际剪辑差异也无法自动识别。Apple SDK 编译、XCTest、模拟器、真机和真实正片未验。按上节 macOS 步骤补验，并核对目录被撤回时小窗和全屏是否保留原显示。
