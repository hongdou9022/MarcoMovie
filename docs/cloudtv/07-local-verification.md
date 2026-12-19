# CloudTV 本地验证结论

**状态：未放行。** 本文件记录最近一次可核验的构建和本地试验。它不是六端真机验收、预发布放行或生产切换。全计划分项见 [00–23 验收板](06-acceptance-ledger.md)，预发布和回退步骤见 [手册](04-staging-and-rollback.md)。

| 证据 | 实际结果 |
|---|---|
| API / 网页 | 本地 4 次 D1 迁移成功；类型/Vite 构建、Worker dry-run、4 项纯规则通过。真实 Edge + 本地 Worker/D1/R2/Queue/DO，72/72（含标签改名保留 ID、管理员删除和会员越权拒绝）；两个真实浏览器角色视图分别写出本地合成截图。 |
| 后台容量 | 20 个模拟源 × 100 行、100 个账号、10 个模拟 TV 身份；30 次突发变更只生成 1 次，最后改动至发布 10060 ms，手动 64 ms，保存 p95 54 ms。不能当作真实 Cloudflare 套餐的 p95／成本。 |
| 授权合成片 | Android 手机/TV 各自原始 Cms/JsonCmsEngine/HttpT4Engine、Windows 原有 CmsParser/CmsClient：JSON、XML 和 type-4 HTTP 的分类→搜索→详情→第三集。type-4 由自身解析器解出播放地址。HTTP 分段 206。Windows Release 自带 libmpv 实际停在 95.000 s，读取 240×136 非空视频，帧 PNG 的 SHA-256 为 `c4c2ec724eefb68ec0ef8113760eb435b91f53264b56f0c2176a9d5704e0d54b`。这是随包内核实测而非六端 UI 录像。 |
| Windows | 官方 Flutter 3.47.9/Dart 3.13.7、原仓库锁、MSVC/ATL，完整 Release 成功。应用载荷 `data/app.so` SHA-256 `a9a4557a4249cd81b83f525951cf5264522593650a02817b5a263980a43dc255`；runner EXE SHA-256 `120f74efaf6d3fa22a80c7c11084d01842420aa55175824f8e866e2bf96a1860`。不可仅分发 runner。专属 3/3，包含独立安全存储客户端的跨进程令牌轮换/注销；点名的订阅/重定向/同步/弹幕重点组原跑 49/49。 |
| Android | 两份完整生产源码集在 JDK 21/Android API 35 重新编译。最终手机/平板测试签名 APK 为 103,465,629 B，SHA-256 `220952d3dc0c756fc7d8a0e4108a539b39b213aceeaa4643709ef0df0767dfda`（签名/zipalign 均通过）。手机与 TV 的三组既有订阅、同步、弹幕回归均通过；两个直接 CMS 套件各 50 项。安装受限测试没有操作任何实体手机。 |
| Apple | Swift 6.2 对变更文件做语法解析；仓库原有 iOS Python 工具测试 44/44；原生 SwiftPM 在 Linux 确认缺 Apple CommonCrypto/CryptoKit。未跑 Xcode 或宣称原生全模块和真机通过。 |
| 迁移与仓库 | 使用授权合成库实跑离线只读迁移、重复导入、行数核对和敏感隔离；源库摘要一致。README 版本/工具检查、git diff --check、既有公开范围检查（3795 个文件）通过。没有真实迁移、远端推送或发布。 |

## 尚不能交付的具体原因

1. **原生电视**：进入任务前 `android-tv/src/main/assets/python-native/android_runner.py` 就在工作区中被删除。当前原始树无法正式打包。曾仅在隔离副本用对应 HEAD 文件做对照，该文件随即读取失败且在副本路径消失；原因未证实。没有恢复原工作区删除、下载替代脚本或绕过系统安全措施。需项目认可的可信 TV 受控资源/构建方式。
2. **设备覆盖**：本机新建官方 API 33 的空白 x86_64 AVD 实际启动，系统安装正式 ABI 组合 APK 的返回值为 `INSTALL_FAILED_NO_MATCHING_ABIS`；正式 APK 是 arm64-v8a/armeabi-v7a。未将改造包、另一形态、FFmpeg 或模拟握手冒充真机。需要指定测试 Android 手机/平板/32 位 TV，以及带 Xcode 26/16 的 Mac 和 iPhone/iPad。四发一收分别做第三集 95 秒回执及拒绝不断播。
3. **数据与放行**：需要不含不必要个人信息的旧库只读导出、批准的用户角色映射、只用于预发布的 Cloudflare 绑定、允许测试的两个账号、灰度范围/窗口。至少观察一个北京时间零点，完成其他端强制退出、恢复和回退演练；不在聊天里传密码、API token、正式签名或个人订阅链接。
4. **回归判断**：完整 Flutter 套件并非全绿：最终 1,886 通过、20 跳过、13 失败；同工具链原始 HEAD 对照中这 13 项同样失败，无新增失败，另修复 1 项旧首页加载 mock 签名（该测试文件 3/3）。完整静态分析无错误、报告 240 条非致命诊断。不以改写无关断言、绕过来源校验或修改不在范围内的 Harmony/macOS 实现消除红灯。仍需逐项判定正式放行是否接受既有项。

## 可复制的复验命令
```powershell
# 从仓库根目录执行
cd web
npm ci
npm run migrate
npm test
npm run test:browser
npm run test:capacity
npm run preflight
cd ..
python -X utf8 web/tests/test_migrate_offline.py
python -X utf8 web/tests/test_fixture_playback.py
python -X utf8 web/scripts/native_probe.py
python -X utf8 web/scripts/flutter_media_probe.py --sdk <FlutterSDK> --project <隔离Flutter工程>
python -X utf8 web/scripts/native_mpv_probe.py --dll <Release目录>/libmpv-2.dll --output <本地证据目录>
python -X utf8 -m unittest discover -s ios -p "test_*.py"
python -X utf8 web/scripts/verify_release_evidence.py --manifest <本地脱敏验收清单.json>
```
最后一条不会联网；把 `web/contracts/acceptance.template.json` 复制到保密 QA 证据目录，使用相对路径和 SHA 记录**已完成**的证据。空白清单会返回 `NOT RELEASED`，不能作签收。模拟器仅在目录中保存隔离日志，已释放临时虚拟磁盘，未使用用户 AVD。
