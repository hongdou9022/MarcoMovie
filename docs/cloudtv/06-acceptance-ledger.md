# CloudTV 验收板（不是上线放行单）

基线 `cloudtv@3a6a4a0b`。下表将**已实现**、**已在本地执行**、**仍需目标环境**分开。不会将源、凭据、账号映射及真实订单/观看记录录入这些证据。

| 任务 | 本地实现及关键证据 | 未关闭项 |
|---|---|---|
| 00 基线 | 主工程、两参考工程版本、改动、目标名单与签名约束已记录；保留原先的 TV runner 删除 | 各真实目标原版 UI/设备截图和正式签名渠道 |
| 01 契约 | OpenAPI、六端设置定义、状态机与场景夹具可重生成；同一稳定 key 的原生加载 | Mac 上的 iOS 工具链运行相同夹具（不改 macOS 客户端） |
| 02 解析 | 移动/TV 各 50 项原解析回归；两 Android、Flutter 真生产 CMS 搜索到第三集，真实 206 回环；支持/隔离矩阵见 contracts | 三端 JVM/Flutter 及 FFmpeg 不能代替四工程的应用内首帧；复杂脚本类型保持隔离，未证明支持的不要开放 |
| 03 独立服务 | Worker、Vue、D1、R2、Queues、DO 及四个本地迁移；Wrangler dry-run 成功 | 独立预发布真实绑定 |
| 04 用户设备 | 一次性引导、会员/管理、设备撤销、密码及令牌重用防护，真实浏览器验证 | 预发布套餐上的登录成本、授权管理员核对 |
| 05 站点与标签 | 手工站、线路和标签的独立维护，批量标签原子操作、分页；采集结果与手工分离 | 实际旧站样本字段比对 |
| 06 源与筛选 | 限定 HTTPS 源、重定向校验、字节/深度/时间限制，预览与入库同一规则；复用加密原文处理 304 | 获准真实兼容源样本 |
| 07 调度与差异 | 北京业务日、幂等运行记录、队列重试/死信、代际切换、任务时间与数量、旧批次不回写 | 真 UTC 16:00 边界、真实队列告警 |
| 08 三级跟随 | global/category/item、分类新增默认、有效值、版本冲突与用户隔离 | 两真实会员在预发布验收 |
| 09 生成/下载 | 持久 outbox、10 秒合并、私有 R2 条件发布、304、空订阅、个人令牌重置、回退隔离 | staging 发布 p95、跨实例并发、独立外部 TVBox |
| 10 后台业务 | 合成身份真实 Worker+Edge，权限、四分类、用户、标签、链接和二维码 | 独立 TVBox、真实套餐成本 |
| 11 设置服务 | 六类终端，唯一首端、跨端初始复制、同端独立，If-Match/增量，按端字段和设备撤销 | 双真实设备离线改同字段 |
| 12 Android 手机 | 安全会话、账号隔离的本地缓存、原搜索/详情/播放器、设置与弹幕、单独托管入口；全量实际 Java 编译和开发签 APK | 已接回原「选择片源」入口，登录时可分开进入手工库与托管库；仍需账户/弱网/退出真机矩阵 |
| 13 首条业务链 | 两个合成会员的下载、CMS 搜索→第三集、设置复制已执行 | 同一次真实手机运行的登录到播放器首帧、切集、重启全链录证 |
| 14 平板/TV | 固定安装形态、TV 独立账户入口/接收/确认/去重、遥控及设置。完整 TV Java 编译；TV APK 如下述最终记录 | 指定平板及 Android TV；TV 打包不能悄悄恢复原工作区被删除的脚本 |
| 15 Windows | 原 Flutter 桌面账户、托管订阅、播放器弹幕与设置；真实桌面 Release、真实解析与 HTTP/95 秒解码 | 完整操作与旧数据/多窗口/离线/重启；全量既有套件结果见下文 |
| 16 iPhone/iPad | Keychain 会话、各形态、账号 UI、存储隔离、播放器的发送行动与设置。Swift 6.2 语法过，Apple 工具 Python 44 项过 | Xcode 26/16、真实 iPhone 与 iPad；Linux 不提供 Apple CommonCrypto |
| 17 弹幕 | 匹配、搜索、评论与 XML、四客户端沿用本端渲染，来源/凭据与显示样式隔离 | 四工程的手选、倍速、三集切换、过滤、断网不阻断视频的真实展示 |
| 18 接播协议 | 绑定账户、短码 + 电视确认、设备间权限、租约去重、合法状态与超时；不传直链 | 预发布断线与弱网上报 |
| 19 电视接收 | 记录先落本地、重新认领、按稳定引用解析、接收/拒绝、检查首帧和起播位置 | 真电视遥控、被拒时原片不受影响、丢确认后不二次播 |
| 20 四发送端 | Android 手机/平板、iPhone/iPad 从当前托管剧集发送，发送方只传稳定引用、集号及位置 | 四个实端→真电视第三集 95 秒和拒绝，逐一核对 |
| 21 离线迁移 | 对合成共享库只读转换、稳定 ID、冲突隔离、数量/摘要/重复导入和密码隔离 | 授权脱敏旧库离线导出、账号角色映射 |
| 22 staging | 绑定与保密要求、验收与真实零点检查步骤；容量模拟 20×100 线路/100 账号/10 TV 身份 | 隔离资源权限、真实配额、队列/CPU/费用观察与真实零点 |
| 23 灰度/回退 | 放行/停线条件、回滚与切回、保留变更核对说明 | 同意的测试范围、灰度/回退窗口；此任务没有切换域名、恢复生产或推送 |

## 可复验命令
- Web：在 `web` 执行 `npm ci`、`npm run migrate`、`npm test`、`npm run test:browser`、`npm run test:capacity`、`npm run preflight`。前述 migrate 只使用本地 D1，preflight 仅执行 deploy --dry-run。
- 契约/离线转换/媒体：`python web/scripts/generate_contracts.py`、`python web/tests/test_migrate_offline.py`、`python web/tests/test_fixture_playback.py`、`python web/scripts/native_probe.py`。所有媒体均为本机生成，用临时目录。
- Windows：使用匹配锁的官方 Flutter，执行 `flutter pub get --enforce-lockfile`、`flutter test test/cloudtv_contract_test.dart`、`python web/scripts/flutter_media_probe.py --project <隔离 Flutter 工程> --sdk <Flutter SDK>`、`flutter build windows --release`。需要本机 Visual Studio 安装的 ATL 头文件和库。
- Android：两独立工程的 `tests/run_direct_cms_import_checks.py` 和项目的原生构建脚本。临时测试签名不可覆盖正式安装，请勿把个人手机当验收机。专用 Android SDK/AVD 回归：`web/scripts/emulator_smoke.py --help`。确实看见首页与应用内播放是不同断言。
- Apple：`python -m unittest discover -s ios -p "test_*.py"`；Apple 构建机另按原计划 4.4 完整跑 `swift test` 和对应 Xcode/目标设备。语法、脚本、Linux 链与原生编译不可互换。

## 本地实测摘要（2026-12-19 UTC+8）
- 4 个实际本地 D1 migrations、build、dry-run、4 项纯规则、离线转换均过；服务 + 两种用户的浏览器与容量有独立记录。容量一轮自动快照 1 次，30 次改动中保存 p95 54 ms；最后修改至发布 10,060 ms；手动 64 ms。并非线上 p95。
- 3.50.3 SDK 在隔离副本成功构建完整 Windows Release，runner EXE 352,256 B，SHA-256 `120f74efaf6d3fa22a80c7c11084d01842420aa55175824f8e866e2bf96a1860`；桌面发布目录还需其 DLL/资源，不是单 EXE 可分发。使用此 SDK 时副本内解析 4 个传递依赖差异，原锁未改。另获取官方 Flutter 3.47.9/Dart 3.13.7，SDK SHA-256 `d8e2b5977e09082c6440f89dc1aa887b94c8fbcc3b39222797046295a3f68a9e`，原锁 enforce 成功。
- 开发签名手机 APK 的一次真实打包为 103,461,533 B，SHA-256 `125248a4e1581dc1b2d0daafd9026b1db3a6dbf489522b18ca6b53a6aab57775`；zipalign、签名及 Python bridge 依赖检查均过。该包不是商店签名，后续代码以当次实际二进制重建记录为准。
- 无 Azure/Cloudflare 真实发布、无真实项目数据库转换、无正式签名或推送。
