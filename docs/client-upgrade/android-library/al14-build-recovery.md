# AL14 本机恢复构建与回归

2026-12-21，基线 `cloudtv@2cb96653`，包含本轮未提交修订。两端开发包已在新工作区构建并独立验包。原机器的 [AAPT2、D8 和宿主 JVM 故障](al14-evidence/date-host-blocker.json)在本机未复现，旧故障根因未确定。未安装设备、部署或切换数据库。最后整阶段仍为 S1 本地。

## 构建与版本

| 平台 | 版本 | 架构 | 本轮最终 APK 的 SHA-256 |
|---|---|---|---|
| 手机及平板 | 0.7.35 (135) | armeabi-v7a、arm64-v8a | `43d2009ddff0eaa36438faaee7eb52f810565d832e52c9df43207cb5b36b7c75` |
| TV | 0.7.26 (138) | armeabi-v7a | `3f06345077072fc902f82794917053c17b5570a5b00bf5e30a87c8cf87f0ef92` |

两端包名均为 `com.pilipala.marcomovie`。本机各端独立生成开发签名，不能覆盖其他证书的安装。保留[修复前的本机基线](al14-evidence/build-date-baseline.json)与[最终双端验包记录](al14-evidence/build-date.json)。后续设备验收应使用最终 SHA 及对应隔离构建。不要套用旧 APK 的实播结论。

- 独立检查包名、版本号、ABI、签名 v1/v2/v3、ZIP CRC 和 zipalign。另显式传入各自的 `.apk.idsig` 核对 v4，核对证书指纹与构建记录、APK 与校验文件、各自两份 DEX 与本轮编译输出。
- 构建仍有 Kotlin 注解及 OkHttp 的 Conscrypt、GraalVM 类型告警。未降低签名、ABI 或打包校验。仅在宿主验证，未证明设备运行或可覆盖升级。

## 本轮修复

[上轮 45/47](al14-evidence/regression-before-recovery.json)的两项失败在本机复现并修正。本轮初次全量回归与 TV 重建重叠，策略检查读取不到正在重编译的 `TvRouteHistory.class`，结果为 46/47。构建完成后单独复跑策略检查，两端各 21/21。随后独立重跑[全套 47 项](al14-evidence/regression.json)，0 失败、0 缺失。

- **CT-09**　手机两套首页原来就提供网站换源、登录和配置。更新仍要求“多仓”的旧测试，分别检查两套入口，保留禁导入约束。首页测试由 40 过、1 败变为 43 过、0 败。
- **AL14-PLAY**　失效站点原先仅在活跃搜索会话里排除。无会话时备用搜索会直接消费候选列表。现在收集时排除指定站点，正常搜索不限制。回环 HTTP 用例让被排除的站点同时为首选和热源，只收到另两个站的请求。详情测试由 48 过、1 败变为 51 过、0 败。测试结束后关闭模拟服务器线程池。
- **AL14 旧系统兼容**　手机 2 个、TV 3 个类引用了 [API 24 才提供的 BooleanSupplier](https://developer.android.com/reference/java/util/function/BooleanSupplier)。两端各自采用本地封面状态回调，保留可见性、账号代次和回收检查。编译后 API 23 回调检查覆盖手机 1,409 个、TV 1,609 个类，均通过。
- **宿主补测**　[日期分集](al14-evidence/date-wire-after.json)两端各 10 例，身份输入[手机](al14-evidence/matrix-mobile.json)和 [TV](al14-evidence/matrix-tv.json)各 39 例。封面测试均通过。现有弹幕测试手机 298 条、TV 336 条断言均通过。CT-07A 仍待实施。

## 复验

Windows x64，Python 3.14.6、Temurin 17.0.21.1、Build Tools 35.0.0、NDK 28.2.13676358，手机编译 API 35、TV 编译 API 36。按[构建说明](../../BUILD.md)配置工具，并指定 `ANDROID_HOME` 和 `ANDROID_NDK_HOME`。在仓库根目录运行，每条成功后再继续。构建期间不要并发运行依赖同一端 `build/classes` 的检查。

```powershell
python -X utf8 scripts/build_android_tv.py
python -X utf8 android-tv/tests/run_api23_callback_checks.py
python -X utf8 scripts/build_android_mobile.py
python -X utf8 android-mobile/tests/run_api23_callback_checks.py
python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label date
python -X utf8 docs/client-upgrade/android-library/al14-date-wire.py --label after
python -X utf8 docs/client-upgrade/android-library/al14-regression.py
```

验包脚本固定当前两端版本，复跑会刷新同名 JSON，留存上一批证据后再使用。日期用例需要各端测试依赖中的 JSON 库。分别运行各端 `tests/run_danmu_checks.py` 可按仓库锁定的校验值准备该库。

## 接下来

按[交接清单](al14-handoff.md)推进 S2/S3 来源范围拆分、分集映射编辑与双向续播。先检查隔离环境、测试包身份与新包 DEX/SO，再做手机 → TV → 手机实播。逐项登记候选成员、规范集、实际位置和进度归属。S4 的 24 项故障与长播、S5 容量及灰度预算、S6 实体设备仍未验收。
