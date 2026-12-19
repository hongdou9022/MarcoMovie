# 分阶段验收状态

**最新记录：[本地验证结论](07-local-verification.md)、[00–23 验收板](06-acceptance-ledger.md)。** 下表是此前的阶段快照。

本表区分“功能在本地写入”“经过本地工具验证”“在计划指定的目标环境放行”。前两项均不等于最后一项；未改动原始计划的待办框。基线为 `cloudtv@3a6a4a0b`。不要用本地模拟账号或临时测试签名参与真实迁移。

|任务|已实现或执行|未关闭的门槛|
|---|---|---|
|00–02 基线/契约/四个解析器|统一稳定 key、空/非法、多源、设置、状态样本；两个 Android 原解析器、Windows Flutter 原解析器已运行；本地 HTTP + 媒体第 95 秒解码|iOS 模块需要 Apple SDK；四工程实际界面与配套播放首帧、第三方插件逐项矩阵与基线截图不可代替|
|03–05 Web 管理|隔离 Worker、数据库迁移、身份/设备、公开站点、线路、标签及批量操作|真实预发布资源尚未绑定；生产权限或数据均未动|
|06–10 个人订阅|规则预览、条件请求、私有加密原文重筛、版本对账、独立选择、十秒合并、个人链接及撤销|独立 TVBox 联测、真实零点和正式容量/延时需要留证|
|11–13 手机首链|独立账号/缓存/设置、按同账号隔离、手工来源保留、真实生产 Java 编译|Android 手机中登录、搜索、切集、重启及播放器首帧未在指定设备验收|
|14–17 多端/弹幕|平板固定身份、TV 搜索/偏好、Windows 桌面与 iOS/iPad 原生入口、弹幕服务协议及合成 XML|六类平台需逐项完成真实登录、播放、弹幕和偏好；Linux Swift 语法解析并非 Apple 原生构建|
|18–20 配对/接播|确认/拒绝、消息租约、去重、超时、接收端按来源与集重新解析，客户端发出播放引用而非直链|要求四个真实发送端到实际 Android 电视分别验证第 95 秒与拒绝；协议模拟不能放行|
|21–23 迁移/灰度|只读离线迁移、重复导入对账、异常隔离、预发布及回退说明|授权导出副本、独立环境、核准测试范围、真实零点、灰度观测、回退及切换申请尚未实际执行|

## 可复跑的本地检查
- Web：在 `web/` 依次运行 `npm ci`、`npm test`、`npm run test:browser`、`npm run preflight`。浏览器用例启动自己的本机 Worker 和 Edge，只使用生成的测试账号。
- 数据：`python web/tests/test_migrate_offline.py`；`python web/tests/test_fixture_playback.py`；`python web/scripts/native_probe.py`。请勿以个人账号、节目链接或生产库替换测试样本。
- Android：从两个应用目录的 `tests/run_direct_cms_import_checks.py` 运行真实解析器检查，设置本机 JDK 21 与 Android 35；发布证书指纹、ABI 及应用内真机音视频验证独立登记。
- Windows：在隔离 checkout 生成 runner，再用 `flutter test test/cloudtv_contract_test.dart` 和 `flutter build windows --release`。已用 Flutter 3.50.3 在隔离副本成功运行真实解析器测试；该 SDK 与原锁文件的 4 项依赖不同，没有修改仓库内原锁文件。CMake 已成功生成 Release 的 QuickJS DLL，不能以它代替完整 EXE。
- Apple：Xcode 环境中运行 `swift test --package-path ios --filter CloudTVContractTests` 及计划第 4.4 节两条构建链；应使用相应的 SDK/模拟器/真机。此 Windows 环境仅能证明 Swift 6.2 语法检查和仓库 Python 工具回归，Linux 无 CommonCrypto，不能据此宣布 XCTest 或 iOS 播放已通过。
- 目前未推送、未换域、未发布制品、未向任何真实账号或终端发出接播。灰度、回退和发布流程参见 `04-staging-and-rollback.md`。
