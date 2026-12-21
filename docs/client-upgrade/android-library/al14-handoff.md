# AL14 新会话交接 · 从当前成果继续

**代码基线为 `origin/cloudtv` 的 `77f950b1`。** 该提交已包含 Web v2、两端后续开发、测试工具和阶段证据。旧记录里的 `b251c282`、177 项工作区变更及“未提交”描述的是施工时点。无需从 S0 重做。产品选择已确定，最后整体验收通过的是 **S1 本地 Web**。尚无完整 S2～S6 放行证据，也没有生产迁移。

## 复制到新会话

> 云的 CloudTV 项目继续 AL14。先读 AGENTS.md 和 docs/client-upgrade/android-library/al14-handoff.md，核对当前分支、最新提交、正式 APK SHA 和已有证据。保留此前成果，先解决日期修订版 TV 的宿主构建阻塞，独立核验两端包。若环境仍阻塞，先推进两条旧回归、S2/S3 编辑与四维归属、S4 恢复预算和 S5 隔离容量复验。按本文顺序补齐缺项，已完成的部分仅作回归。分别编译、验签、隔离安装、双向联调和实际播放，失败修复后复测。同步维护需求、接口、平台矩阵、验收、变更记录、项目记忆和本页。保留原始失败和按 SHA 区分的脱敏证据。不要覆盖个人应用、重置共享库、运行来源不明的插件或发布生产。交接时逐项写明通过、失败、未验、环境条件和下一条命令。

## 先只读核对

从仓库根目录运行。换机器后 dist、build、模拟器、签名配置、本地 D1 和密钥都需要重新核实。仓库中的 JSON 是上轮证据，不能证明本机存在对应包。

```powershell
git status --short --branch
git log -3 --oneline
git merge-base --is-ancestor 77f950b1 HEAD
$d = 'docs/client-upgrade/android-library'
Get-Content -Encoding utf8 "$d/al14-evidence/current-gates.json" -TotalCount 21
Get-Content -Encoding utf8 "$d/al14-evidence/date-host-blocker.json"
if (Test-Path dist) { Get-ChildItem dist -Filter '*android-*.apk' | Get-FileHash -Algorithm SHA256 }
```

若祖先检查非零，先核对工作树和远端，勿硬重置。先读[交付状态与 P01～P24](al14-delivery-status.md)、[阶段索引](al14-evidence/current-gates.json)及[日期版构建阻塞](al14-evidence/date-host-blocker.json)。报告前半段的“最新包”指当时的完播候选，日期修订见末尾。[恢复脚本](al14-resume.py)会重写统计和交付报告，仅在具备相应输入且需要刷新时运行。刷新时间不能证明重新测试过。

## 当前包与第一步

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

1. **旧回归**　[47 项结果](al14-evidence/regression.json)中 45 过、2 败。分别复查 `mobile-run_mobile_perf_sync_ux_checks` 的旧多仓入口断言、`mobile-run_mobile_detail_overhaul_checks` 的本站候选过滤时机。保留禁导入要求并验证实际请求未回查本站。先判断实现或断言哪方偏离需求，再复跑 `python -X utf8 docs/client-upgrade/android-library/al14-regression.py`。
2. **S2/S3**　[两端日期反例](al14-evidence/date-wire-after.json)各 10/10，[隔离 Worker 回读](al14-evidence/date-crosswire-worker.json)上、下分别 41 秒和 93 秒。两端 39 组宿主身份输入已有记录。继续检查来源范围拆分、分集映射编辑、争议确认和解绑入口，逐例记录成员、规范集、实际续播位置、云端进度归属。覆盖冷快照、跨季、下架恢复、回拖、离线迟到、纠错及版本精确清除。分别跑 `al14-identity-matrix.py mobile` 和 `tv`，再做原生手机→TV→手机双向实播。
3. **S4**　补跨模块请求合并、站点冷却、备源解析和有限预取、片尾任务取消、计费网络限制。按交付状态表逐端验 24 项，记录真实 HTTP、字节、焦点、音画、恢复耗时和云端位置。稳定播放不定时上传，技术换源不重复写。核验设置 GET 不被本机采样触发，完播只结算一次，下一集首次正进度才入历史。旧 TV 的 11 个有效采样后 ADB 失败，未证明崩溃或完成一小时。旧手机隔离包登录前退出，留存日志再排查。新包重做 60 分钟和自然片尾，不能沿用早期包的长播结果。
4. **S5**　[Web 验证](al14-web-verification.md)记录原布局极端库 508,936,192 B，超过项目 350,000,000 B 门槛。同库复制峰值至少 730,984,448 B，禁止照搬到原库。候选 C 的 365 天本地模型 342,007,808 B，独立库停写复制只验证了隔离夹具。续测迁移峰值、在途写入、回放回退、留存和 10 人实际事件比例。8 小时短剧模型 20,820 行观影写超过内部 20,000 目标，18,660 依赖全部可合批假设。以新包实际合批率、设置流量与 TV 领取重算，不能直接套用计划估值。未核验真实 Worker CPU 和账单，v2 默认关闭，保留灰度阻塞。
5. **S6**　分开登记宿主、受控源、可信第三方、模拟器、实体手机／平板／ARM32 TV。上轮本地 8787 登录、能力、目录和退出成功，20 条为带 HTTP 外置插件的类型 3，只核验目录。真实播放依赖可信可执行来源。已有 MuMu #0 与 CloudTvPlayback30 仅供核对，替换仅限回读 SHA 符合上轮记录的自有隔离包。个人同名应用、真实用户数据和生产库不动。

## 查阅顺序

- [复验命令与隔离夹具](al14-reproduce.md) · [详细施工记录](al14-execution-report.md) · [完整需求与验收标准](al14-execution-plan.md)。其中的设备序号、旧包标签和环境变量是历史样例。
- [v2 契约](../../../web/contracts/library-v2.json) · [同步夹具](../../../web/contracts/fixtures/library-sync-v2.json) · [0008 迁移](../../../web/migrations/0008_library_identity.sql)。S1 本地已过，实际接口以代码与契约为准。稳定同版唯一同集可自动续播，临时分组不入云，禁止永久自动合并。
- 每次续接先记录当前提交、实际安装 SHA 和分项证据，完成后更新[平台矩阵](../platform-matrix.md)、[验收](../acceptance-tests.md)、[变更](../change-log.md)及[项目记忆](../../../AGENTS.md)。本页只交接原有成果，不代表重新执行构建、设备或容量测试。
