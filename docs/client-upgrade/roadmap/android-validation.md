# 3A　Android 构建与业务补验

**执行顺序**　先复核当前工作区，再从可复现的问题开始。基线见[实施与验证报告](../android-delivery-2026-12-19.md)。该报告记录了未提交改动，单独检出 04249b27 不能复现本批完整实现。交接时给出可用源码快照或实际提交号，并将未跟踪的生产文件与测试纳入清单。文档压缩包不含源码。

## 1. 现有证据与缺口

| 端别 | 可沿用的历史证据 | 本阶段还要取得的证据 |
|---|---|---|
| 手机 | 移动 0.7.34 本地开发签名包，MuMu Android 15、sw411dp 安装、冷启、进入登录窗 | 测试站实际登录、密钥恢复、网站断开后冷启与播放、撤销、冲突和接播 |
| 平板 | 同一移动包，独立 sw800dp 实例安装、冷启、双栏进入登录窗 | 单独验证 android_pad、横竖屏、分屏、偏好继承、换号及接播 |
| TV | 生产 Java 编译、独立 HTTPS 测试、旧配置写入拦截 | 本轮 TV APK、签名、ABI、兼容设备安装、方向键及返回、首帧与接播 |
| 协议与媒体 | 本机 Worker 合成测试、三种 Android 类型 HTTPS 夹具、原解析器及桌面 FFmpeg 解码 | 同一安装包和同一账号贯通网站发布、应用原生 UI、播放器和首帧回执 |

### 2026-12-19 回归复核

本次仅复跑以下两项脚本，退出码均为 1。工作区仍在变化，先固定待测源码和测试文件版本，再判断原因。不能由 JVM 测试异常直接断言线上应用发生同样故障。

| 编号与复现命令 | 历史日志与本次观测 | 处理步骤及完成标准 |
|---|---|---|
| M-01 · python -X utf8 android-mobile/tests/run_mobile_detail_primary_button_checks.py | 早期 results-ui-m.json 指向 SourceController.isDedicatedConfigSite。本次在 MobileDetailScreen.show 调用 MainActivity.watchRootLayout(FrameLayout) 时 NoSuchMethodError。生产 MainActivity 有该方法 | 检查脚本生成的运行时替身、参数签名及 classpath 顺序。对照真实实现补齐所需行为，保留主按钮、历史续播、延迟回调断言，再在手机和平板分别点击详情主按钮验证 |
| T-01 · python -X utf8 android-tv/tests/run_r5_dialog_styler_checks.py | 早期 results-ui-t.json 为 SharedPreferences 空引用。本次失败位于 R5DialogStylerChecks.testLiveGuide 的取消后保留管理页且不写来源列表断言 | 先确认测试操作命中的按钮与 CT-09 后允许保留的节目单功能。对仍开放的操作验证取消不写入、焦点恢复；对已关闭的订阅导入验证不可达、回调零次、目录不变。保留原测试意图，禁止重新开放导入或仅删除失败断言 |

两项均需保存首次复现、修复后独立重跑及相关回归的结果。若接手时其他改动已修复，补记对应版本及复跑证据即可。旧的 TV 远程配置检查已有通过的重跑记录，仍列入回归，不与 T-01 混淆。

## 2. TV 构建阻塞 T-02

1. 核对 android-tv/src/main/assets/python-native/android_runner.py 的工作树状态、预期版本和来源。之前的删除早于本次计划，原日志还记录了读取失败。先确认可读的原始资源及其与 TV 工程的对应关系，保留现有修改。
2. 在独立可复现的工作副本验证资源读取、打包及运行时加载。若缺少可用原件，记录阻塞、受影响验证和所需输入。不得从手机目录复制、手写空文件、跳过打包项或更改设备 ABI 来制造成功结果。
3. 运行 python -X utf8 scripts/build_android_tv.py。记录包摘要、签名类型、证书摘要、包名、tv 标记及仅 armeabi-v7a。安装至兼容电视或盒子，测试启动、遥控器焦点和媒体播放。只能启动模拟器不能替代兼容电视验证。
4. 移动端单独运行 python -X utf8 scripts/build_android_mobile.py，核对 mobile 标记和 armeabi-v7a、arm64-v8a。测试签名包在独立设备或实例验证，不覆盖正式签名用户安装。若生产代码又有变化，重建对应端并重新确认包摘要。

## 3. 三端业务复测

使用隔离 HTTPS 站点、专用账号 A/B、独立设备、合法的三集测试媒体。A 有多个网站线路，B 有合法空目录。准备旧手工源和一条与网站同键的旧记录。测试站与媒体站分别控制连通性。

- 按[第二阶段验收表](../design/verification.md)逐端执行 A01–A05、S01–S05、P01、F01–F03。特别留证重启不等待网站、认证拒绝不恢复缓存、主动退出和被动撤销分支、设置冲突取消后仍可处理。
- **CT-03**　从正常首页依次走分类、搜索、详情、第三集、首帧、切集、重启续播。分别验证 JSON CMS、XML CMS、符合条件的 HTTP T4。对不支持的运行时给出明确说明，不回退旧源。网站更名或下架时验证已选条目、历史收藏和播放的归属。
- **CT-07**　使用本机默认与自定义弹幕服务，验证关闭、手动选择、屏蔽词、透明度、调速、跳转、换集取消与断网。不可调用已移除的网站弹幕发现接口，不向网站或其他主机发送本地服务凭据。弹幕服务失败时正片继续。
- **CT-08/09**　覆盖同名不同 ID、A→B→A 迟到回调、私密空间、局域网传输、备份还原、旧引导和设置搜索。无关的本地媒体、字幕、网盘、投屏及现有 WebDAV 功能保留。扫码配对不能激活外部配置。

## 4. 独立测试清单

两个工程分别在各自 tests 下用 python -X utf8 运行以下脚本。每个脚本记录退出码和断言数。若新增脚本，先在对应工程登记其验证范围。

| 类别 | 现有脚本 |
|---|---|
| 会话与隔离 | run_cloudtv_account_checks.py、run_cloudtv_client_flow_checks.py、run_cloudtv_dialog_ownership_checks.py |
| 发布与偏好 | run_cloudtv_snapshot_checks.py、run_cloudtv_field_checks.py |
| 原有业务 | run_direct_cms_import_checks.py、run_cloud_sync_checks.py、run_danmu_checks.py、run_favorites_checks.py |
| 平台差异 | 手机补 M-01；TV 补 T-01 和 run_tv_remote_config_checks.py |

在 web 目录执行 npm test 及 npm run test:integration。使用 python -X utf8 web/scripts/native_probe.py 复核回环媒体。历史 95 项 Worker 检查不计为新增配对、接播异常用例。输出按[分端记录表](acceptance.md)归档。
