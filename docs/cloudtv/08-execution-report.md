# CloudTV 重构执行报告与 MuMu 补验

**记录日期**：2026-12-19（UTC+8）。**工作区**：`CloudTV`；**分支与对照基线**：`cloudtv@3a6a4a0b9223e206811eee83f45561d9b6a7a741`。本文记录工作区实际代码和测试结果，不将未提交的修改写成已发布版本。没有推送、部署、迁移真实数据或变更正式签名。

## 1. 结论

- **Git 恢复通过**：按要求从当前 HEAD 恢复 Android TV 的 `android-tv/src/main/assets/python-native/android_runner.py`，43,277 字节，工作区与 HEAD 的 Git blob 都是 `7fe5879b4414632b2c5714147ff1814ff38a85d9`。此次不再把原先的删除视作需要保留的修改。
- **Android 手机/平板版 APK 已在 MuMu 安装并冷启动**：使用上轮产出的项目测试签名包，未改包或换 ABI。新建的专用 Android 15 实例能运行原 ARM64 产物。下方将可见页面与未验证的播放链分开。
- **Android TV 包仍未通过**：隔离副本和原始工作区分别运行原打包脚本，在首次读取 runner 时均报同一个 I/O 错误，文件随后从该路径消失。第二次复现后再次用原始 Git 命令恢复文件，核对提交对象，不再重复执行会使其消失的构建。没有可用于本次验收的新 TV APK；不能用已装的移动版代替。
- **未放行**：上轮已落地并测试本地功能，但六端真机、正式电视接播、独立预发布、受权旧库迁移和真实灰度回退均不能由该 MuMu 安装或 Web 回归代替。

## 2. 上轮实际代码框架与修改

CloudTV 是账号、托管片源、偏好设置和设备接播的控制服务，不代转视频流。客户端保留原解析器、播放器、手动订阅和本地媒体入口。登录后手工库与托管库分开；TV 接到的是稳定的片源/剧集引用与播放位置，接收端自行解析，不把播放直链当作协议。

| 区域 | 实际入口或代码 | 已落地的行为 |
|---|---|---|
| 契约与表结构 | `web/contracts/{openapi.json,settings-v1.json}`；`web/migrations/0001_cloudtv.sql` 至 `0004_run_observability.sql` | 六种终端身份、按账号和终端独立的偏好、接播状态；账号/站点/订阅、弹幕、版本冲突、可观测运行记录。契约和样本可复验。 |
| 服务端 | `web/worker/src/index.ts` 组装 Hono 路由，`auth.ts`、`clients.ts`、`subscriptions.ts`、`feeds.ts`、`publishing.ts`、`danmu.ts` 分工 | D1 管理用户、设备和订阅，R2 保存私有快照，队列与 Durable Object 合并发布；校验采集源、逐源对账，按北京时间业务日调度。托管空集合只清该账号的托管线路；撤销不能被缓存响应绕过。 |
| 后台 | `web/admin/src/app.js`，Vue + Vite | 管理员与会员分权；维护用户、标签、站点与线路；标签批量操作、改名保留 ID，管理员删除会员，会员越权请求被拒。全局/分类/单项跟随互不覆盖，取消跟随保留该层自己的值。 |
| Android 移动端 | `android-mobile/`：`CloudTvSession`、`CloudTvManagedCatalog`、`CloudTvMobilePanel`、`CloudTvPortablePrefs`；接入原 `MainActivity`、`MobileSettingsScreen`、`SourcePicker` 和 `PlaybackControls` | 手机/平板独立安装身份；会话与缓存按账号隔离，原「选择片源」入口保留；接入托管库、设置与弹幕、从当前剧集发起接播。没有替换播放器。 |
| Android TV | `android-tv/`：`CloudTvTvStation`、`CloudTvTvReceiver`、`CloudTvTvPreferences`；接入 TV 设置、播放界面 | TV 独立登录、确认配对、接收/拒绝、按稳定引用解出播放位置，持久化处理去重。代码编译与协议回归不等于在电视中播放成功。 |
| Windows | `flutter/lib/core/cloudtv_windows.dart`、`storage_service.dart`、`secure_credential_store.dart`；`flutter/lib/ui/windows/windows_cloudtv_card.dart` | 原 Flutter Windows 壳加入账号入口、托管订阅与设备设置；本地凭据按配置隔离、处理轮换和注销。原桌面播放器和随包 libmpv 未被替换。 |
| iPhone / iPad | `ios/Sources/MarcoIOSCore/Services/CloudTVAccount.swift`、`Storage/IOSStorageManager.swift`、`CloudTVAccountPanel.swift`、`CinemaPlayerViewController.swift` | Keychain 会话、按账号隔离存储、设置和托管库；播放器发起接播。已检查 Swift 语法，未声称 iOS 原生构建通过。 |
| 迁移与门禁 | `web/scripts/migrate_offline.py`、`verify_release_evidence.py`、`fixture_server.py`、`native_probe.py`；[放行与回退手册](04-staging-and-rollback.md) | 脱机只读迁移、幂等重入、冲突隔离和摘要核对；本地产生的合成视频/身份用于复验。放行工具验证清单而非自行推定验收通过。 |

## 3. 上轮实际验证结果（来自前轮记录，本轮未重跑整套）

| 检查 | 已观察到 | 不能据此推断 |
|---|---|---|
| Web / API | 4 次本地 D1 迁移、规则 4 项、类型检查、Vite 与 Worker dry-run 通过。真实 Edge 对本地 Worker/D1/R2/Queues/DO，**72/72**。 | 非线上资源、非线上流量或真实账号。 |
| 发布合并 | 20 个模拟源 × 100 条，100 账号、10 个模拟 TV；30 次连续修改仅发布 1 次。最后一次修改至发布 10,060 ms，手动 64 ms，保存 p95 54 ms。 | 一轮本地容量测试，不是线上 SLA。 |
| 原解析器与播放内核 | Android 移动与 TV 各 50 项直接 CMS 检查；两端各三组合成订阅/同步/弹幕回归通过。生产解析器对本机 JSON/XML/type-4 源完成搜索、详情和第三集解析，媒体分段返回 206。Windows Release 随包 libmpv 在 **95.000 秒**解码到 240×136 非空真实帧。 | 不是六端 App 的可见首帧，也不是 TV 接播回执。 |
| Windows | 官方 Flutter 3.47.9 / Dart 3.13.7，原锁文件，Release 构建成功。专属 3/3；全量 **1,886 通过 / 20 跳过 / 13 失败**，13 个失败与同工具链原 HEAD 对照一致。静态分析无错误，240 条非致命诊断。 | 不能把“无新增失败”写成全绿。 |
| Android 构建 | 两端生产 Java 源在 JDK 21 / API 35 编译；手机/平板 APK 实际生成，签名与 zipalign 通过。既有 API 33 x86_64 AVD 不匹配原 APK ABI。 | 无正式签名；之前的 AVD 安装失败已由本轮 MuMu 移动版实测补充，但不能抵消 TV 构建失败。 |
| Apple 与迁移 | Swift 6.2 源文件语法检查、iOS 工具脚本 **44/44**；合成 SQLite 只读迁移与重复导入核对通过，原库摘要不变。 | Linux/Windows 无 Apple 原生 Xcode 验收；未转换真实旧库。 |

上轮交叉索引：[实施证据](03-execution-evidence.md) · [阶段门槛](05-stage-gates.md) · [00–23 项逐项台账](06-acceptance-ledger.md) · [上轮验证结果与命令](07-local-verification.md)。上轮文档中“保留原删除 / 尚未实测 MuMu”的描述是当时快照，本轮增量以本报告为准。

## 4. 本轮补验：恢复与 TV 构建

1. `git ls-tree -l HEAD -- android-tv/src/main/assets/python-native/android_runner.py` 命中单一 Git blob。使用 `git restore --source=HEAD --worktree -- <该路径>` 后，`git hash-object --path=<该路径> <该路径>` 与 HEAD 一致，`git status --short -- <该路径>` 没有条目。
2. 隔离构建目录和原始工程各用原版 `python -X utf8 scripts/build_android_tv.py` 测试一次。使用项目本机 Android 工具链和临时测试签名，不读取或覆盖生产签名。
3. 两次均在 `scripts/build_python_android.py:214` 的 `runner_src.read_bytes()` 遭遇 `OSError: [Errno 9] Bad file descriptor` 并中止。每次都核对到被读路径不再存在；原始工程复现后 Git 一度重新显示 ` D android-tv/src/main/assets/python-native/android_runner.py`。不推断是杀毒软件、Git 或某个具体进程，仅凭 Python 堆栈不能认定删除者。
4. 保留的原始日志：`web/artifacts/android-qa/tv-mumu-restored.log`（隔离副本）及 `web/artifacts/mumu-verify/tv-product-build.log`（原工程）。未关闭安全软件或增加排除项，未改名绕过读取、改构建规则、拼装或替换 APK。最后再次从 Git 还原并检查，未在最后一次还原后再次触发故障构建。

## 5. 本轮补验：MuMu Android

- **环境隔离**：MuMu 6.6.4.0，专用新实例 `CloudTV-QA-15`（索引 1，ADB `127.0.0.1:16416`），Android 15，ABI 为 `x86_64,arm64-v8a,x86`。未使用个人实例安装、覆盖应用或登录；未使用个人片源和账号。
- **实际安装的包**：`web/artifacts/android-qa/dist/MarcoMovie-0.7.34-android-mobile.apk`，103,465,629 字节，SHA-256 `220952d3dc0c756fc7d8a0e4108a539b39b213aceeaa4643709ef0df0767dfda`，与上轮经过签名校验的产物一致。`adb install --no-streaming` 返回 `Success`；`pm path` 返回安装路径。
- **冷启动**：`am start -W -n com.pilipala.marcomovie/.MainActivity` 返回 `Status: ok`、`LaunchState: COLD`、`TotalTime: 278 ms`；进程及前台 Activity 均确认为本包。该时间是 Activity 启动工具的值，不是可交互首页或视频首帧时间。通过 UI 树实际读到“官方渠道与安全提示”“欢迎使用 Marco Movie v0.7.34”“我知道了，开始使用”，不是只检查进程号。
- **实际页面操作**：从新装首次引导进入首页，UI 树出现「发现／直播／我的／搜索／设置」。进入「设置 → 云同步与隐私互联」，可见「CloudTV 账号与托管线路」「登录、同步、配对电视」以及独立的 WebDAV／局域网同步入口。页面证据为 `web/artifacts/mumu-verify/mobile-settings.xml`、`mobile-sync.xml`。未在此实例登录测试账号、验证托管线路播放或电视接播，不把显示入口写作整条业务通过。
- **电视模拟器条件**：本机现有 MuMu Android 15 未列出 `armeabi-v7a`；项目电视目标是 32 位 ARM。通过 MuMu 官方引擎管理查询/安装 Android 12.0，返回 `102: Failed to fetch engine download URL`，引擎未装。即使补齐 32 位环境，仍须先获得原构建正常生成的 TV APK。没有用移动版或自行转换 ABI 的 APK 冒充电视版。

## 6. 未关闭项与建议执行顺序

1. **先定位 TV 原文件读取失败**：用获准的文件事件跟踪记录这一个确切路径的读取/删除进程，或在干净、受控的 Windows 构建机从同一 Git 对象运行原打包脚本；保留日志。找到根因后，构建需退出 0，验证 APK 测试签名、对齐、ABI 和 runner 内容，再在支持 `armeabi-v7a` 的 MuMu 实例验证 TV 安装、启动及接收行为。本报告没有把这一步判通过。
2. **客户端业务链**：在受控测试后端用两个合成账号和本地合成片，实录登录、切库、设置隔离、退出、重启、第三集首帧与 95 秒位置。Android 模拟器结果按机型和表单分别记录，不替代实机。计划要求的 Android 手机/平板、32 位电视、Windows、iPhone/iPad 和 Xcode 16/26 仍须逐项核对。
3. **端到端与放行**：四个发送端分别向同一测试电视接播，在 95 秒附近接收，并验证拒绝保持原播放；获得授权的只读旧库后再对账，隔离 Cloudflare 绑定观察真实北京时间零点，执行获批灰度和回退。材料没有齐全以前保持 **NOT RELEASED**，不动生产域名或数据。
