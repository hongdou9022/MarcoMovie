# CT-131 Windows 搜索反馈与逐线重试

2026-12-29，`codex/ct131-windows-search`，基线 `b5ea4171`。请求与回归见 `41292c24`，桌面入口和窗口回归见 `e46cb967`。测试夹具调整见 `e2645da0`。如需撤回功能，按从新到旧的顺序撤回这三项。

## 从搜索页验证

- 原有聚合搜索已经按完成顺序返回各线路的结果。[CT-121](ct119-121.md) 已有本机适配、已配对网关回退和类型化错误。原来的失败浮条自动消失后，桌面页没有持久入口，只有验证码验证后能按单源重读。
- 从搜索框或 Ctrl+K 提交，结果卡片沿用原有分批展示。片源栏下方的「线路进度」在搜索结束后仍可打开。单条失败也能从浮条「详情」进入。进度列表只列实际派发的来源，显示本机、已配对网关或缓存。请求耗时使用单调时钟，从派发到返回，含本机尝试及实际发生的网关回退，排队时间不计。缓存不显示网络耗时。
- 失败后即可重试。等待满 3 秒仍未返回时也提供「重试」。这是手动重试按钮的显示门槛。没有自动重试，普通、脚本、符合回退条件的 WEX 线路仍沿用原有 12、20、35 秒请求上限。重试沿用已提交的词和精准匹配开关，保留其他线路结果，未提交的输入不参与。
- 使用实际网关调用标记路径。仅配对但仍由本机执行的请求显示本机。按类型、已知错误码和独立 HTTP 状态码显示原因。连接、读响应、脚本执行、插件校验和超时各有提示。证据不足时只提示读取失败。失败文案不插入原始异常、堆栈、搜索词、订阅账号、请求和响应内容。可疑片源名使用编号，同名用序号区分。
- 成功空列表与精准筛选后为空显示「没有匹配」。原有响应校验发现异常时仍允许重试，响应内已有的影片继续展示。真实的单源重试按原统计口径独立采样。缓存、取消、超时后的迟到结果、验证码验证后的重读和连接标识未知的请求不新增样本。沿用原有账号、网络、目录和来源隔离。
- 重试替换该行的请求身份。新搜索、离开、换账号、切目录、实际退出及销毁窗口时，旧请求失效。搜索页离开后再返回保留已收到的卡片。退出从保存窗口状态前开始取消，最小化到托盘照旧。Windows 桌面外观和实际 Windows 平台同时匹配时才启用新流程。
- 沿用已有网关显式启用、权限与回退条件。未改传输协议、签名、鉴权、网络适配器、爬取方式、依赖锁、打包或版本。没有新增请求日志或诊断持久化。

## 隔离回归

Windows 本机隔离副本使用 Flutter 3.38.9、Dart 3.10.8。复用本机依赖缓存和原生测试桥，禁用重新解析依赖。核对了此次涉及的 Dart 文件及 `pubspec.lock`，隔离副本与工作树内容一致。只使用模拟客户端、内存配置、临时存储及本机回环夹具。

在隔离的 Flutter 工程中执行以下命令。

```powershell
flutter analyze --no-pub --no-fatal-infos --no-fatal-warnings
flutter test --no-pub --concurrency=4 --reporter expanded `
  test/ct131_windows_search_test.dart `
  test/ct131_windows_search_ui_test.dart `
  test/ct52_search_test.dart `
  test/ct52_routes_test.dart `
  test/ct52_flights_test.dart `
  test/ct52_titles_test.dart `
  test/ct52_drives_test.dart `
  test/ct52_account_test.dart `
  test/ct121_guard_search_test.dart `
  test/ct121_wex_runtime_test.dart `
  test/windows_wex_gateway_fallback_test.dart `
  test/search_source_notice_test.dart `
  test/listing_search_title_test.dart `
  test/source_verification_test.dart `
  test/windows_exit_lifecycle_test.dart `
  test/windows_v4_ui_test.dart `
  test/windows_optimization_20261219_test.dart `
  test/windows_ux_optimization_20261121_test.dart `
  test/windows_072_rework2_test.dart
```

- 19 个文件共 158 项通过。覆盖首个来源提前返回、后续来源持续等待、迟到成功与失败、重复点按、超时、精准筛选、空结果、带异常状态的响应、验证重读、网关实际回退、本机网络错误和统计计数。窗口测试使用 720×520、1280×800，覆盖浮条消失、改词未提交、换搜索、离页、换账号及退出。
- 调试时发现失效回调残留 3 秒计时器，以及在 Windows 测试主机上误向移动界面显示桌面文案。已分别补齐计时器清理和界面入口判断，保持原移动验证断言，整组复跑通过。
- 分析结果为 0 个错误、9 个警告、242 条提示，与基线总数一致。逐行对照本次差异，没有新增诊断。
- 工作树根目录执行 `git diff --check b5ea4171`、`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`，全部通过。公共内容初次检查标记了夹具中的两种模拟网址，已分开构造账号与地址样本，未调整检查规则。复跑扫描 5,212 个文件通过。版本同步的 4 组测试中包含故意构造不匹配的反例。

## 尚未验证

未连接真实线路、用户账号或配对设备，未测实际同网命中率和网关延迟。底层服务未响应取消时，旧调用可能仍在远端运行，本机丢弃其返回值。此轮未做完整 Release 构建、制包或发布。主会话联调时可用测试包再核对真实同网的路径标记、耗时和逐线重试。
