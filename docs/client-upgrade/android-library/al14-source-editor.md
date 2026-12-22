# AL14 S2/S3　来源拆分与分集映射

2026-12-21，`cloudtv@2cb96653` 加本地工作区修订。两端原生入口已实现，开发包、隔离包和本地协议已验证。[MuMu 两端](al14-mumu.md)已安装隔离包并实测 TV 拆分、平板映射和跨端续播。最后完整通过阶段为 S1 本地，Web v2 仍默认关闭。

## 在哪里操作

账号协商到观影库 v2 且开启观影同步后，进入「观影同步 → 来源绑定与纠错」，选择来源和版本。已有争议确认、解除绑定、本机版本选择仍可用。

- **拆分来源范围**　仅选择本账号已有的同版影片。按总集号、原站明确标注的季号或播出日期，确认 2～5 个互不重叠的范围，保留原主体一段。范围含两个端点。手机和平板用分段表单，TV 用遥控器逐段选取。只知道第 5 集时不能推定为第二季。
- **编辑分集映射**　先核对版本和原范围，最多 8 个连续区间、16 条单集例外，受来源 2 KiB 限制。例如手机输入 `13-23 2 1` 表示总第 13～23 集对应第二季第 1～11 集。另填 `24 s02-e015` 单独确认第 24 集。TV 在「添加连续区间」「指定单集例外」逐项填写。提交替换所选来源的规则，未覆盖的分集不按顺序推测。
- **分季收藏与历史**　同一站点视频覆盖多季时，收藏明确选择影片主体。置顶、取消和恢复详情按主体处理。已映射历史保留真实来源和主体，重新保存时只归入唯一命中的范围。清除时核对主体、版本和规范集，不再将规范集当成上游总集号换算。
- **冲突处理**　拆分、改映射采用已有的 `source.split`、`source.map`，按原来源和目标修订单独提交。争议状态、重叠、归属不明或修订变化不会触发自动覆盖。显式映射禁止借用同名旧集键。原始进度不批量改写。

## 本地结果

| 检查 | 结果及证据 |
|---|---|
| 两端生产 Java 与本地 Worker/D1 | [两个方向的合成账号](al14-evidence/source-crosswire.json)分别由手机和 TV 发起。原来源 ID 留在第一季，第二季另有来源 ID。每端均读到两个收藏。总第 17 集 ↔ `s02-e005`，第 24 集 ↔ `s02-e015`，25 不匹配。对端读取 83,000 ms，接管并回拖后原端读回 34,000 ms，仍只有第二季一条进度。拆分目标修订过期时整批回滚。过期的映射变更、旧来源修订和迟到会话均被拒绝，重发结果一致。 |
| 生产历史类 | [分季历史](al14-scoped-history.py)每端 69 条，覆盖同名同站同 ID 双卡、首次只带原站集号的保存、越界、回拖、单独删除和旧键。实际播放器跳转毫秒数待采样。 |
| 宿主回归 | [53/53](al14-evidence/regression-source.json)，含手机编辑 41、范围 87、收藏 10 条，TV 编辑与收藏 48、范围 107 条，两端身份各 39 组，保留[上一批 47 项](al14-evidence/regression.json)。 |
| 独立回归 | 本地 Worker 身份集成 7 组、边界 10 组、日期上下集、精确清除和双向播放协议均通过。无生产迁移。 |
| 独立兼容性检查 | [手机 86 项、TV 93 项](al14-evidence/source-native.json)通过。旧测试假设只保留 60 条历史，已按两端和 Worker 共同使用的 200 条上限验证淘汰、更新和删除。手机测试使用本端真实构建类，移除失效的 Activity 和 SourceController 模拟类。 |

## 构建与隔离

[开发包验签](al14-evidence/build-source.json)及[隔离包核对](al14-evidence/source-qa.json)按各自完整 SHA-256 识别。版本号未变，本机开发签名沿用[上一批](al14-build-recovery.md)。两个开发包包名均为 `com.pilipala.marcomovie`，不覆盖其他签名的应用。

| 平台 | 开发包 SHA-256 | 隔离包 SHA-256 |
|---|---|---|
| 手机／平板 0.7.35 (135) | `8af130334b8d6003fd559c5b7e97b79613e5168638bb0e2ff3496e839b51c805` | `241c3cd8ebd4e88cf1b98d4cde76c520cc1738ba61f5803c32e253fc008a9330` |
| TV 0.7.26 (138) | `d6ed814a90dcd577f2ac8013bb740665bcd2cf93c803f5089f66b5510eb041f8` | `716f12b672355f973f85e51acdcf0309b30c8c0473ba0c7a516551c187d9a4bc` |

- 开发包通过签名 v1～v4、CRC、zipalign、ABI、DEX 及 API 23 回调检查，手机 1,416 个类，TV 1,618 个类。Kotlin 注解、OkHttp 的 Conscrypt 和 GraalVM 类型告警仍存在。
- `build/al14-lab/{mobile,tv}/test.apk` 分别使用 `local.al14.mobile` 和 `local.al14.tv`。独立包名与更新提供方，校验 v1～v3、CRC、对齐、开发签名及资源表。DEX 与 SO 共 52、32 个文件，和各自开发包逐字节相同。仅隔离包使用本地临时证书。夹具及私钥目录已忽略，不能随开发包发布。
- 原有两台 Android 15 实例不提供 armeabi-v7a。另建专用平板和 Android 12 TV 后，[首轮模拟器验收](al14-mumu.md)已记录。待补双端冷快照、争议与解绑、下架恢复、跨季切集、回拖、离线迟到和版本精确清除。未操作个人应用或实体设备。

## 复验命令

仓库根目录配置好原构建环境及测试用 JSON 库。串行构建，结束后再跑依赖各端 `build/classes` 的测试。新一批取证前须另存当前 JSON，避免混用同版本号的包。

```powershell
python -X utf8 scripts/build_android_mobile.py
python -X utf8 android-mobile/tests/run_api23_callback_checks.py
python -X utf8 scripts/build_android_tv.py
python -X utf8 android-tv/tests/run_api23_callback_checks.py
python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label source
python -X utf8 docs/client-upgrade/android-library/al14-regression.py --source
python -X utf8 docs/client-upgrade/android-library/al14-scoped-history.py
python -X utf8 android-mobile/tests/run_compat_checks.py
python -X utf8 android-tv/tests/run_compat_checks.py
Set-Location web
npm.cmd ci --ignore-scripts --no-fund --no-audit
node tests/library-source-crosswire.mjs
node tests/library-date-crosswire.mjs
node tests/library-identity.integration.mjs
node tests/library-identity-boundaries.mjs
node tests/library-edition-clear.mjs
node tests/android-library-wire.mjs
Set-Location ..
```

本机可在仓库根目录使用 `. ..\.android-env\Activate.ps1`，或通过 `..\Build-CloudTV.ps1 -Edition both` 串行构建并显式核验 v4。仅初次准备独立 TLS 夹具时，在装有 cryptography 的本地 Python 环境执行 `al14-prepare-fixture.py`。证书有效期 14 天，过期后用独立的新夹具和新包重新取证。已有有效夹具可直接运行以下命令。

```powershell
python -X utf8 docs/client-upgrade/android-library/al14-package-qa.py mobile
python -X utf8 docs/client-upgrade/android-library/al14-package-qa.py tv
python -X utf8 docs/client-upgrade/android-library/al14-source-qa.py
```
