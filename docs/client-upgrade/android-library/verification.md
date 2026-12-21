# 安卓观影升级阶段验证 · 2026-12-20

> CT-03 / AL08　[上游合并、TV 打包修复与双端联调](integration-2026-12-20.md)。手机 0.7.35 与 TV 0.7.26 安装启动通过。网站下发 type 3 CSP 线路的适配与播放独立验收。

手机最终测试包 `MarcoMovie-0.7.34-android-mobile.apk`，SHA-256 为 `4706a8626567d2b7748761a5c995e553f2dac0955edb1d4597df8f8008d491b2`。模拟器最终安装成功，冷启动 397 ms，单次样本仅证明可启动。

本轮只做本地开发与验证。手机测试包使用独立开发签名。TV 已编译 Java，尚未交付 APK。Web 推荐值已在工作区改为 90 秒，未部署。验收范围见 [分批计划](README.md) 和 [后续讨论](TODO.md)。

## 独立构建

| 工程 | 命令 | 结果 |
|---|---|---|
| 手机 | `python -X utf8 scripts/build_android_mobile.py` | 0.7.34 (134)，armeabi-v7a 和 arm64-v8a。签名、对齐、Python 桥依赖通过。Android 15 模拟器安装、冷启动和“我的 → 我的收藏”空态 0/500 已检查。 |
| TV | `python -X utf8 scripts/build_android_tv.py` | 工作区既有删除项 `android-tv/src/main/assets/python-native/android_runner.py` 导致失败。隔离目录使用 Git 索引版本尝试，读取时发生 Errno 9，随后隔离文件消失。未恢复工作树删除项，未替换为手机资源。 |
| TV | `python -X utf8 scripts/compile_library_tv.py` | SDK 36、43 个依赖，资源和 420 个 Java 源文件编译通过。未覆盖原生库整包、DEX、验签及 TV 设备。 |

## 验证证据与边界

- 两端分别执行各自 tests 下的 run_*_checks.py。通过的专项包括 cloudtv_account、cloudtv_client_flow、cloudtv_field、cloudtv_snapshot、favorites、personal_home、playback_line_selection、search_result_identity、viewing_webdav_boundary 和 episode_progress_marks，TV 另测 tv_receiver_poll。首页结构检查覆盖托管入口和隐藏记录过滤。选集标记测试覆盖已完成、进行中和未知时长展示规则，尚未实机目测。
- 两端还跑过全局搜索、云同步与隐私回归。TV 多来源播放 280 项及生产网站同步边界通过。旧归档 66 项只在测试副本开启旧逻辑后通过，不能据此认定生产仍支持 WebDAV。
- web 目录运行 `npm test`、类型检查、library.integration（25 项）和 `node tests/android-library-wire.mjs`。双端各自的 Java 载荷与本地 Worker/D1 验证了双向接管、回退、完成、重放及拒绝过期写入。
- 另在同一 Android 15 模拟器先后运行两个独立测试应用，使用实际 ViewingLibrary、账号过滤层、LibraryWire 及 Android SQLite，替换登录和网络接入，连接本机 Miniflare/D1。手机写入第 2 集 123000 ms，TV 从快照恢复后接管写入 181000 ms。关闭同步后第 3 集 456000 ms 只在本机可读，私密模式不可读。隐藏、清除单集、清空历史及进度后收藏保留，服务端修订到 8。检查曾误计其他账号，改用实际账号过滤层后保留多账号数据复跑通过。两只临时测试应用已卸载。该项是开发期隔离验证，未使用正式账号或真实视频。
- 本地高频保存和事件提交结合 90 秒播放变化兜底。服务仍回传 60 时遵循 60。退出回调缺失、网络不通及强停都可能让另一设备暂时读到较旧位置。账号间不共用待提交操作。禁止从弱相似标题推断跨站接管。

## 容量复算

运行 `python -X utf8 docs/client-upgrade/android-library/capacity.py`。基于 [原始预算](../web-sync/budget-evidence-local.json) 与 [单次本机测量](../web-sync/capacity-evidence-local.json)，替换旧 TV 查询，按 40% 观看时间在 TV、每天共 10 次前台启动、每五分钟额外预留能力和状态查询各一次推算。

| 10 人每人每日观看 | 空闲领取 | 全站请求 | D1 读行 | D1 写行 |
|---|---:|---:|---:|---:|
| 2 小时 | 680 | 3,585 | 170,483 | 10,283 |
| 4 小时 | 1,320 | 6,442 | 227,032 | 18,043 |
| 8 小时 | 2,600 | 12,155 | 340,111 | 33,563 |

4 小时场景观影模块约 14,210 写行，低于内部 20,000 目标。8 小时不能沿用该结论。独立场景下 10 台 TV 全天空闲前台，稳定 45 秒一次约 19,200 次领取请求，另计启动和接播活动。旧版本仍可能产生约 246,860 次。模型未覆盖所有短会话、额外批次、异常重试和并发操作。需用部署环境的真实请求、CPU 与 D1 统计校准。

## 仍需验收

1. 核实 TV 运行文件缺失原因，使用可信 TV 源码完成 32 位正式流程，验签后在独立 TV 设备安装。
2. 用两台设备和测试账号验证真实登录、换号、撤销、断网重连、强杀、冲突提示、跨站下架恢复、浮窗、遥控焦点及选集进度。确认海报只对可见条目请求，私密模式无残留。
3. WS-T11 单独测 TV 空闲后接播耗时、手机等待、续租和前后台切换。最长空闲等待约 45 秒外加网络延时。对旧 TV 未升级的情况另算预算。
