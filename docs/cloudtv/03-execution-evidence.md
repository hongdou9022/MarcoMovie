# CloudTV 重构 · 执行与证据
**最新数据请先看 [本地验证结论](07-local-verification.md) 和 [00–23 验收板](06-acceptance-ledger.md)。** 下文保留执行过程的阶段快照，不代表最后结果。

这是工作记录，不是放行单。只有确实在目标环境完成的验收才算通过。模拟客户端类型、FFmpeg 解码、预检打包均不等同于真机通过。任务编号对应 02-execution-plan.md。没有运行过的检查不记为通过。

## 基线与边界
- 本仓库在 cloudtv 分支 3a6a4a0b 起步。参考仓库 cloudtv_js/main@f80df1fc9、Box/main@25aa37940 仅查阅；未移植源站代码、未读取密钥、未连接旧生产库。
- 保留原有本地改动（含 android-tv 的 android_runner.py 删除）。改造范围不包含 Lite、macOS、HarmonyOS 或 tvOS。
- Windows 主机具备 Java 21、Android SDK、Node 24.11.1、npm 11.12、Python 3.14、FFmpeg。ADB 枚举的两个传输均报告同一 2201123C 型号，Android 35、无电视特性；不能作为两种形态的验收设备。不占用未明确指定的测试设备、不覆盖个人应用或数据。
- 数据和媒体仅来自本机生成的合成样本，所有默认绑定均为本地／占位值。没有操作生产、上传二进制或替换域名。

## 当前已跑过的检查
|项目|验证方式|结果/边界|
|---|---|---|
|Android mobile、TV 两份解析器|各工程 tests/run_direct_cms_import_checks.py (Java 21)|各 50 项。修正了两个现有脚本漏编 ProxyAddress，未改原有解析行为。|
|现有 Android 同步/弹幕|各工程 run_cloud_sync_checks.py、run_danmu_checks.py|本地基线，与新端的联网、原生 UI 和真实电视区分。|
|合成媒体|web/tests/test_fixture_playback.py|搜索、三集详情、206、FFmpeg 在第 95 秒成功解码；不是在应用内首帧。另用 web/scripts/native_probe.py，以两个 Android 工程各自的 Cms 与 JsonCmsEngine 对真实回环 HTTP 逐一验证。两份循环都通过原始 key 重载、分类、搜索、详情、第三集、206 和 95 秒 FFmpeg 解码。|
|Web 工程|npm install（固定 package-lock）；npm run build；wrangler d1 migrations apply DB --local；wrangler deploy --dry-run|TypeScript、Vue、D1 建库及 Worker 打包均已在本机验证。没有远程部署。|
|Web 纯规则|npm test|初始 4 项测试通过。|
|Web 集成|node tests/worker.integration.mjs|本地 Miniflare 真实绑定执行到第 34 个断言，包括两个会员的不同 JSON、空快照、链接撤销、设置首端复制及各端独立、配对与拒绝回执、刷新令牌重用与会话撤销。随后在真实 Edge 中通过登录、显示两位会员和退出；随后扩展到 47 项通过（含真实队列、预览无副作用、改名保留 key 与删除生效）。修复了静态资产响应不可直接修改头部导致的 500。|

## 新增本地证据
- Android 移动端实际生产 Java 源码在 JDK 21 + Android 35 上编译通过；既有设置回归 25/25。尚未替代应用内登录、播放首帧、换号及弱网测试。
- 离线迁移工具在临时 SQLite 副本实跑：初次导入、重复导入、只读复核、停用账户、旧文本布尔 0、敏感来源隔离及源副本哈希一致均通过。未碰真实旧库；未核准的角色映射不得进入生产。

## 最近一次本地复核
- Web：63 项在 Miniflare / Edge 通过，包括 304 复用加密原文后用新规则重筛；同版本两次并发写只成功一项；批量标签含失效 ID 全部不写；改密后重登；弹幕发现不携带个人凭据。测试命令 `cd web && npm run test:browser`。
- 容量：`npm run test:capacity`。模拟 20 源 × 100 条、100 个账号（10 部分跟随、10 全部独立）及 10 个模拟 TV 身份；连续 30 次开关仅生成一个自动快照，最后改动后 10,109 ms 发布，手动生成 79 ms，保存延时 p95 67 ms。这是一次本机负载，不是预发布多样本 p95，不代表真实电视在线。
- Android：加入电视托管搜索、遥控解绑、同端设置及 Android 两工程现有弹幕提供器接线后，JDK 21 / API 35 实际编译两拨全部生产源码均通过。手机与 TV 的托管来源不会覆盖手工来源，也不向新弹幕主机附带原 API 密钥。实际 APK 构建使用隔离副本和测试签名；以单独记录的最终打包结果为准。
- Windows：Flutter 3.50.3 的真实测试运行器执行 Windows 原有 CmsParser，合成多站 key 重载 1/1；4 个 SDK 传递依赖仅在验证副本重新解析，原锁未改。真正的 CMake/MSVC 已编译 Release QuickJS DLL；它本身不是完整桌面应用。
- Apple：Swift 6.2 语法检查（账号、设置、接播和契约测试）；工具/打包脚本的 Python 回归 44/44。原生全模块测试在 Linux 实际尝试，止于 Apple 专有 CommonCrypto。不得记为 Xcode／真机成功。

## 不可替代的门槛
- G0：每工程须以各自真实解析器和播放器验证同一合成片，不得以 Web/FFmpeg 或另一平台代替。
- G3–G5：手机/平板/TV/Windows/iPhone/iPad 各自验收。需使用 Xcode 26 与 16 的两条设备构建链；四条真实移动端到电视的 95 秒接播/拒绝接播链路需保留脱敏证据。
- G6：需独立预发布绑定、允许使用的旧库只读副本、可用于灰度的测试账号及明确切换窗口。至少一个真实北京时间零点、回退演练与生产灰度不能用本机模拟计为通过。请勿将备份、密码、访问密钥、个人订阅链接或日志原文提交到仓库。
