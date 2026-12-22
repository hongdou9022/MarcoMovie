# AL14 新会话交接 · 从当前成果继续

> **当前交接 · 2026-12-22**　先读 [CT-10 至 CT-15](ct10-15.md) 和 [TODO](TODO.md)。别更换用户配置好的 8787。MuMu 标签 18942 是原服务的 HTTPS 入口。既有观影库使用 v1，仅补 0009，保留 0008 的审批边界。当前 APK 核对 [build-ct10-13](al14-evidence/build-ct10-13.json) 和 [ct10-13-qa](al14-evidence/ct10-13-qa.json)。点视频直接播放，勿恢复海报中间页。下文各版“当前包”指当时的证据。

> **TV 包变更**　当前 TV 对照[弹幕专项](ct07tv.md)、[开发包](al14-evidence/build-ct07tv-tv.json)、[常用隔离包](al14-evidence/ct07tv-qa.json)和 [MuMu 记录](al14-evidence/ct07tv-mumu.json)。电视端独立实现，默认关闭。复测时在普通空间网站点播页选「弹幕 → 开启弹幕 → 本剧集」。MuMu #3 常用包已原位更新，账号、20 条线路和《1921》02:35 保留。B 站有失败及恢复样本，未判定稳定。下列 AL14 长播证据保留原构建身份。

> **手机包变更**　当前对照[CT-07A 第三轮](ct07c.md)、[开发包](al14-evidence/build-ct07c-mobile.json)、[常用隔离包](al14-evidence/ct07c-qa.json)与[按版本分组的 51 条实测](al14-evidence/ct07c-mumu.json)。已验密集窗口、360 缺号补齐与刷新、B 站上屏及两次暂停后重新播放恢复。MuMu #2 已原位更新，账号、20 条线路名称和首页《1921》02:35 保留。已恢复平板显示。[第二轮](ct07b.md)两次 B 站失败保留作历史对照。Lane E1 已有 9 个文件、44 处同步写入待审计。

> **AL14 最新进度**　[第二阶段](al14-phase2.md)已完成本地长播及并发复测。历史基线见[开发包](al14-evidence/build-phase2.json)、[隔离包](al14-evidence/phase2-qa.json)、[MuMu 实测](al14-evidence/phase2-mumu.json)与 [57 项宿主回归](al14-evidence/regression-phase2.json)。[容量候选 D](al14-layout-d.md)仅做隔离实验。后文早期包的构建阻塞、第一轮长播失败和旧任务均为历史记录。

> **前一阶段**　[第一阶段稳定性修复与验证](al14-stability.md)已完成本地双端实测。复核 [build-stability.json](al14-evidence/build-stability.json)、[stability-qa.json](al14-evidence/stability-qa.json) 和 [stability-mumu.json](al14-evidence/stability-mumu.json)。下列为旧包基线。

> **历史进度**　[MuMu 双端实播](al14-mumu.md)已核对隔离包 SHA，受控分季和真实《1921》两条链路均完成双向接播。[来源编辑与双向回读](al14-source-editor.md)已完成本机验证。分别核对[开发包 SHA](al14-evidence/build-source.json)和[隔离包 SHA](al14-evidence/source-qa.json)。[上一批日期修订](al14-build-recovery.md)和旧机器轨迹保留作历史对照。

**本轮本地基线为 `cloudtv@2cb96653` 加工作区修订。** 早期交接基线为 `77f950b1`。 该提交已包含 Web v2、两端后续开发、测试工具和阶段证据。旧记录里的 `b251c282`、177 项工作区变更及“未提交”描述的是施工时点。无需从 S0 重做。产品选择已确定，最后整体验收通过的是 **S1 本地 Web**。尚无完整 S2～S6 放行证据，也没有生产迁移。

## 复制到新会话

> 云的 CloudTV 项目继续 AL14。核对 AGENTS.md、本页、al14-source-editor.md、当前工作树及两套 APK SHA。S2/S3 双端来源拆分、映射和分季收藏已接入，先读 al14-phase2.md，保留 MuMu #2、#3 和本地 Web 的配置，双机并发与离线迟到已验证，继续补剩余跨端用例、S4 恢复预算、S5 实际分布与切换回退及 S6。已记录 TV 连按回退的多次写入，后续单独评估。弹幕专项先看 ct07tv.md 与 ct07c.md，按端核对 SHA。开发包和隔离包分别核验，设备记录按 SHA 区分。保留原始失败，不覆盖个人应用、不重置共享库、不运行来源不明的插件或发布生产。

## 先只读核对

从仓库根目录运行。换机器后 dist、build、模拟器、签名配置、本地 D1 和密钥都需要重新核实。仓库中的 JSON 是上轮证据，不能证明本机存在对应包。

```powershell
git status --short --branch
git log -3 --oneline
git merge-base --is-ancestor 77f950b1 HEAD
$d = 'docs/client-upgrade/android-library'
Get-Content -Encoding utf8 "$d/al14-evidence/build-ct07c-mobile.json"
Get-Content -Encoding utf8 "$d/al14-evidence/ct07c-qa.json"
Get-Content -Encoding utf8 "$d/al14-evidence/ct07c-mumu.json" -TotalCount 30
Get-Content -Encoding utf8 "$d/al14-evidence/build-ct07tv-tv.json"
Get-Content -Encoding utf8 "$d/al14-evidence/ct07tv-qa.json"
# 按对应构建只读复核，需要本地 Android 构建环境及两端测试包
python -X utf8 "$d/al14-build-evidence.py" --kind mobile --label ct07c --check
python -X utf8 "$d/al14-source-qa.py" --label ct07c --check
python -X utf8 "$d/al14-build-evidence.py" --kind tv --label ct07tv --check
python -X utf8 "$d/al14-source-qa.py" --label ct07tv --check
# 以下为 AL14 长播当时的基线
Get-Content -Encoding utf8 "$d/al14-evidence/build-phase2.json"
Get-Content -Encoding utf8 "$d/al14-evidence/phase2-qa.json"
Get-Content -Encoding utf8 "$d/al14-evidence/phase2-mumu.json" -TotalCount 65
Get-Content -Encoding utf8 "$d/al14-evidence/current-gates.json" -TotalCount 21
Get-Content -Encoding utf8 "$d/al14-evidence/date-host-blocker.json"
if (Test-Path dist) { Get-ChildItem dist -Filter '*android-*.apk' | Get-FileHash -Algorithm SHA256 }
```

若祖先检查非零，先核对工作树和远端，勿硬重置。先读[交付状态与 P01～P24](al14-delivery-status.md)、[阶段索引](al14-evidence/current-gates.json)及[日期版构建阻塞](al14-evidence/date-host-blocker.json)。报告前半段的“最新包”指当时的完播候选，日期修订见末尾。[恢复脚本](al14-resume.py)会重写统计和交付报告，仅在具备相应输入且需要刷新时运行。刷新时间不能证明重新测试过。

## 旧工作区的包与构建阻塞（历史）

本次交接在原工作区重新读取 dist 文件并核对 SHA-256。签名、ABI、CRC、zipalign 沿用上轮记录。

| 平台 | 本地正式包 | SHA-256 | 可用证据 |
|---|---|---|---|
| 手机／平板 | 0.7.35 (135) | `607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f` | [日期修订构建与验签](al14-evidence/build-date-mobile.json)通过，仍缺该包的设备验收 |
| TV | 0.7.26 (138) | `2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d` | 较早完播候选。**日期修订未成功打包**，不可据此出具新包验收 |

TV 先查 [构建尝试](al14-evidence/date-build-attempts.json)。JBR 和 Microsoft JDK 21、Build Tools 35/36 上曾有 AAPT2 中间包 CRC、宿主原生异常及 D8 JVM 退出。区分宿主故障和 Android 运行时崩溃。优先在稳定构建机检查 SDK、JDK、磁盘和已有进程，再运行原脚本。不要降低签名、ABI、压缩包完整性检查或循环重装设备。

```powershell
python -X utf8 scripts/build_android_tv.py
if ($LASTEXITCODE -ne 0) { throw 'TV 构建失败，保留日志及旧包标识' }
python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label date --kind tv
```

确认确实新产出且包含本轮源码。若缺手机包或又改了手机代码，独立运行 `python -X utf8 scripts/build_android_mobile.py`。两个新包均具备时再运行 `python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label date`。该脚本固定上述版本及 Windows 工具路径，版本变化时先按 edition-versions.json 校正预期，另存旧证据。核对正式包和隔离包 DEX/SO、安装后回读 SHA，避免将不同构建的功能和设备结果混记。

## 后续任务与通过条件

1. **宿主验证**　当前使用 `python -X utf8 docs/client-upgrade/android-library/al14-regression.py --phase2`。[57 项通过](al14-evidence/regression-phase2.json)。保留[原始 45 过、2 败](al14-evidence/regression-before-recovery.json)及历轮证据。
2. **S2/S3**　[分季双向回读](al14-evidence/source-crosswire.json)验证总第 17 集映射至第二季第 5 集、83 秒接管后回拖至 34 秒及旧更新拒绝。[两端日期反例](al14-evidence/date-wire-after.json)各 10/10，[隔离 Worker 回读](al14-evidence/date-crosswire-worker.json)上、下分别 41 秒和 93 秒。[MuMu 实播](al14-mumu.md)已测平板→TV→平板，继续补设备用例，逐例记录成员、规范集、实际续播位置、云端进度归属，覆盖来源编辑、争议解绑、冷快照、跨季、下架恢复、回拖、离线迟到及版本精确清除。
3. **S4**　[第二阶段](al14-phase2.md)已在专用模拟器完成 60 分钟、自然连播、换源立即退出、主动回拖和同集双机迟到验证。继续补跨模块请求合并、站点冷却、备源解析、片尾任务取消、计费网络和实体设备验证。按交付状态表逐端验 24 项，保留真实 HTTP、字节、焦点、音画、恢复耗时和云端位置。早期包的失败留档，不与 phase2 混记。
4. **S5**　[优化后的短剧模型](al14-phase2.md#同步成本)中，720 集全拆批为 22,930 观影写，全部合并起播为 18,610，实际合批率待测。原布局极端库为 508,936,192 B。[候选 C](al14-cutover.md)高留存量仍超限，[候选 D](al14-layout-d.md)最紧样本距项目线仅 344,960 B。仅做临时库对照。真实分布、在途写入、失败回退和线上用量无充分证据，保留灰度阻塞。
5. **S6**　分开登记宿主、受控源、可信第三方、模拟器、实体手机／平板／ARM32 TV。上轮本地 8787 登录、能力、目录和退出成功，20 条为带 HTTP 外置插件的类型 3，只核验目录。本轮用户确认本次插件可信，已在专用实例完成真实影片续播。其他插件仍需单独确认来源。已有 MuMu #0 与 CloudTvPlayback30 仅供核对，替换仅限回读 SHA 符合上轮记录的自有隔离包。个人同名应用、真实用户数据和生产库不动。

## 查阅顺序

- [复验命令与隔离夹具](al14-reproduce.md) · [详细施工记录](al14-execution-report.md) · [完整需求与验收标准](al14-execution-plan.md)。其中的设备序号、旧包标签和环境变量是历史样例。
- [v2 契约](../../../web/contracts/library-v2.json) · [同步夹具](../../../web/contracts/fixtures/library-sync-v2.json) · [0008 迁移](../../../web/migrations/0008_library_identity.sql)。S1 本地已过，实际接口以代码与契约为准。稳定同版唯一同集可自动续播，临时分组不入云，禁止永久自动合并。
- 每次续接先记录当前提交、实际安装 SHA 和分项证据，完成后更新[平台矩阵](../platform-matrix.md)、[验收](../acceptance-tests.md)、[变更](../change-log.md)及[项目记忆](../../../AGENTS.md)。本页只交接原有成果，不代表重新执行构建、设备或容量测试。
