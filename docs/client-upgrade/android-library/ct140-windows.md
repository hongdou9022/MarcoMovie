# CT-140 Windows 桌面回归

> 本页记录 Windows 工作树交回前的验证范围。[主工程验收](ct140-144.md)补做了 Windows 完整测试、包内运行时公开弹幕、系统输入法隔离窗口和两家评分接口数据回放。

基线 `6f5cecee`，实现至 `061f2a3e`。版本仍为 0.7.8+85。测试使用隔离的 Windows 目录、临时 Worker 数据库、回环夹具和合成媒体。没有向真实弹幕站、评分服务或用户网站发起查询。以下日期分布来自主工程对照，测试中的标题、地址和弹幕内容均为合成样本。

## 对照与复测

《后会友期》的沉浸版按用户确认由官方关闭弹幕。该版本允许为空，禁止自动借用正片。下表的日期和手选测试验证目录定位，合成目录中的示例期名不代表真实节目排期。弹幕加载量以主工程的第 1 期和第 11 期正片为准。

| 反馈 | 查到的问题及改动 | 复测重点 |
| --- | --- | --- |
| 最近在看反复待确认 | 手机历史可能使用基于 VOD、原始标签和下标的本地分集 ID，旧版 Windows 会再次编码。网站对相同心跳可只记会话序号而不更新可见进度，旧客户端之后可能重用该序号。现在先核对来源、主体、版本、分集、时长、完成状态及可见指针，消化相同回写。保留手动回看、修订变化和未确认来源。 | 模拟手机与 Windows 重开、暂停和退出，重放丢失回执。冷开一次、缓存重开两次都回到 20261225 的 33.001 秒，详情只请求一次。存在真实冲突时可直接去核对或选择手动选集。 |
| 多卡和内部 ID | 同一确认主体与版本的多线卡片去重。分集 ID 只用于匹配，已确认的日期在本账号内保存显示文本。 | 不按相同片名合并两个独立网站主体。调换集序、换 VOD、不同剪辑或生成标签均不能仅凭旧下标跳转。 |
| Android 组件提示 | 旧入口在确认线路不可执行后立即结束。现在沿用本机及显式配对网关能力，只有不支持此类组件时才尝试已知绑定、再查当前账号可见的公开可用线路。 | 失败、超时与一条成功线路并存时，同片同集直接续播。错日期、重复集名、版本或年份冲突不能接续。没有起始分集依据时打开详情供选择。不会启用新网关或自动建立跨站绑定。 |
| 综艺弹幕 | 仅有日期时，完整目录若证实唯一普通期号，以本地提示重跑锁定匹配器。多个版本和上下段保留手选。 | 在已开启内置弹幕的公开影片中打开弹幕设置，点“选同日弹幕”。模拟《后会友期》12 月 24 日第 11 期上下段属于正片，25 日只有沉浸版上下段。25 日只列当天两条，选择下段后保留单集绑定。明确沉浸版且分段正确时核对自动选择。 |
| 中文输入 | 宿主失活时仍请求子窗口焦点，输入上下文丢失时未恢复。搜索提交还会将折叠组合区误当成仍在选词。 | Windows 搜索框输入拼音，首次确认应保留输入焦点，中文上屏后提交。隐藏 Win32 子窗口验证丢失上下文恢复及自定义上下文保留。实际中文输入法候选窗仍需桌面复验。 |
| 管理员评分 | 旧展示依赖海报的 TMDB 身份，直入播放器也没有展示位。新增独立按片名、类别和年份唯一匹配及配置到达后刷新。 | 模拟无代理 Bearer 配置，直入《盗梦空间》2010 的普通及嵌入播放器。电影 27205 的 8.372 显示为 TMDB 8.4，另两项各显示 86%。MDBList 返回的 tmdb 83 不覆盖 TMDB。歧义结果不猜测，退出账号后迟到结果不展示。 |

同一秒内仅对有续播起点、未主动跳转且网站没有回退的自然抖动做等价判断。不同进度需要人核对时显示毫秒。正在发送的批次保留原回执重放机制。对原始截图中不同卡片的实际网站主体、冲突字段及等待时长，未读取个人数据，无法逐条归因。

### 补充评分回退

`d61b0505` 的模拟 HTTP 客户端用 `type_name=电影`、`vod_name=盗梦空间`、`vod_year=2010`、`vod_en=Inception` 读取真实详情模型并直入播放器组件。模拟 TMDB 网络失败后，MDBList 中文查询空，外文名加年份在三项中命中唯一完整同名电影，从搜索行的 `ids.tmdbid` 取得 27205，再与详情的 `ids.tmdb` 交叉核对。综合分和烂番茄均为 86%，无 TMDB 分数时不借用第三方的 83。

有可信类型和 TMDB 号时直接查详情。仅开启 MDBList 也支持有效 IMDb 编号。无编号时先按片名、类型和年份查询，只在成功却未命中时允许一次受限的外文名补查。禁用、截断、同名同年多项、年份或类型不符、ID 冲突均有保护。上、下篇和续集不通过英文别名猜测。拒绝拼音、链接、凭据形态及 URL 参数，重用同账号查询，较大响应离开 UI 线程解码。保守过滤可能跳过不常见的原名写法。

## 离线命令

在独立 Flutter Windows 工程副本准备好对应的 SDK、已锁依赖、QuickJS 桥、JDK 及测试回环夹具。运行时测试前按项目构建脚本将 Node 和当前弹幕目录放到 `build/windows/x64/runner/Release/data/node`。

```powershell
python -B -X utf8 -m unittest -q test_prepare_windows_runner
python -B -X utf8 prepare_platform.py
flutter --no-version-check build windows --no-pub --release --build-name=0.7.8 --build-number=85
flutter --no-version-check test --no-pub --concurrency=1 --reporter expanded `
  test/cms_parser_test.dart `
  test/ct140_windows_test.dart test/ct140_windows_fallback_test.dart test/ct140_windows_danmu_test.dart `
  test/ct140_windows_ratings_test.dart test/ct140_windows_resume_ui_test.dart test/ct52_account_test.dart `
  test/ct52_library_test.dart test/ct52_flights_test.dart test/ct52_records_widget_test.dart `
  test/ct52_routes_test.dart test/ct52_danmu_test.dart test/ct124_windows_danmu_test.dart `
  test/ct124_windows_runtime_test.dart test/ct124_windows_ui_test.dart test/ct125_windows_danmu_test.dart `
  test/ct131_windows_search_ui_test.dart test/ct137_windows_search_test.dart test/ct139_windows_danmu_clock_test.dart `
  test/desktop_player_hud_test.dart test/windows_danmu_and_mdk_test.dart test/detail_loading_test.dart `
  test/detail_player_transition_integration_test.dart test/windows_073_history_and_ai_lab_test.dart test/windows_wex_gateway_fallback_test.dart
dart analyze --no-fatal-warnings
```

从工作树根运行包内校验，测试包与 Release 副本均位于忽略的构建目录中。

```powershell
tools/ct140/Release/data/node/node.exe flutter/test/ct124_windows_runner.cjs tools/ct140/Release/data/node/danmu
python -B -X utf8 scripts/verify_windows_package.py --release tools/ct140/Release --zip tools/ct140/CloudTV-0.7.8-CT140-windows-x64.zip
python -B -X utf8 scripts/check_public_content.py
python -B -X utf8 scripts/sync_readme_versions.py --check
python -B -X utf8 scripts/test_readme_sync.py
git diff --check 6f5cecee
```

## 已验范围和边界

- 隔离环境 Flutter 3.38.9、Dart 3.10.8。上述 25 个测试文件共 297 项通过。Dart 静态检查无错误，仓库已有 9 个警告、242 个提示。未跑完整 Flutter 全库。
- Python 窗口生成四项通过。另在隔离测试进程中编译生成文件的输入上下文处理函数，使用隐藏的 Win32 子窗口分别验证恢复和保留。未切换系统输入法，未操作个人桌面配置。
- 随包 Windows JS 虚拟机 89 组原有和日期补全用例、10 组十二月版别分段用例通过。另测 403/429 退避和窗口拒绝。Flutter 端以临时副本替换传输为模拟数据，观察首批无匹配、最终目录选中、33.001 秒只请求窗口 1、读取 40 条后命中缓存。实际线路限流、目录缺失和真实弹幕时间轴仍需在线对照。
- Windows x64 Release 按现有版本构建。包由本机既有同版离线运行时和本次编译产物装配，使用本次提交的 Windows 弹幕宿主和仓库锁定的 JS 资源。没有签名、发布、推送或替换用户包。真实网关、真实账号、原始冲突及用户机器上的候选词上屏留作主工程联调。
