# AL14 · Web 本地验证记录（阶段工件，不是交付验收）
## 范围与隔离
基线 cloudtv@b251c282；开工前已有 177 项状态，未暂存、提交或覆盖。仅在隔离的 Miniflare/D1、合成账号及临时数据库执行 0007→0008，未修改 8787、本人的观影库或任何线上环境。
## 实际修复
原来的协议无法表示混季范围、映射变化和来源修订。沿用原三条 library 接口，扩展 media/source/history/progress；不发 HTTP 取证、不以相同片名推断。独立能力、账号白名单、只读不升级、首批原子升级、v1 冻结；原子维护 UTF-8 扩展预算、带源来源再验授权；映射修改既防目标消失，也防目标没变而上游集改变。默认不对任何账号开放。
## 本地运行
从仓库根目录运行：
```powershell
Push-Location web
npm.cmd test
npm.cmd run test:integration
node tests/library-identity-capacity.mjs
Pop-Location
```
TypeScript、Web 构建、既有 v1 共 25 个检查、并发套件和新增 v2 的 7+10（另加持久化停写重启 1 组） 组通过。包含 8 MiB 真实扩展行触发与事务回滚、实际禁用线路、同批首次观看与回执重放。用实际 EXPLAIN 核对部分表达式索引。原回归使用 0007 Fixtures，不能视为任意历史线上数据验收。变更文件见 web/worker/src/library、web/migrations/0008_library_identity.sql、web/scripts/library_identity_contract.py、web/contracts 和 web/tests。
## 容量
10 个合成账号、30 个原生会话。每个账号 500 个收藏、10 置顶、200 历史、5000 进度，500 个主体各 5 来源。v1 带 87000 实体，迁移后所有旧行扩展计数为 0。v1 与 v2 各用 10 台设备读 870 页/87000 行；30 设备同时执行 v2 全换机快照合计 2610 页/261000 行。路由 SQL 总数、D1 meta 行计量、响应字节、P50/P95、索引页和分位延迟见 [JSON](al14-evidence/al14-identity-capacity.json)。
以下是合成请求的实测单价 × 假设事件量，不是线上日用量。老业务仍沿用计划中的每 4 小时基线，全天 TV 是空领取敏感性而不是整站上界。
| 每人观看时间与场景 | Workers 请求/日 | D1 读/日 | D1 写/日 | 观影模块写/日 |
|---|---:|---:|---:|---:|
| 2h / normal | 3241 | 144024 | 6173 | 2340 |
| 2h / alwaysTV | 21801 | 440984 | 6173 | 2340 |
| 2h / short | 3547 | 166457 | 10073 | 6240 |
| 4h / normal | 4043 | 160896 | 7133 | 3300 |
| 4h / alwaysTV | 21963 | 447616 | 7133 | 3300 |
| 4h / short | 4655 | 205763 | 14933 | 11100 |
| 8h / normal | 5646 | 194621 | 9053 | 5220 |
| 8h / alwaysTV | 22286 | 460861 | 9053 | 5220 |
| 8h / short | 6870 | 284354 | 24653 | 20820 |
实测满库映射读从一次最多 7,769 行降至 85。已完播且下集已实际开始，两事件都已在本地持久化时可合批；本地 API 测出两事件合批单价后，8 小时短剧投影为 18,660 观影行写/日；不能同时提交的情形仍按 20,820 算。两端实际合批比例尚未知，绝不能把此优化当作客户端已经通过。
## 旧库恢复、极端规模、发布门槛
```powershell
Push-Location web
node tests/library-identity-rollout.mjs
python -X utf8 tests/library-identity-restore.py
Pop-Location
```
[恢复证据](al14-evidence/al14-identity-restore.json) 与 [灰度回滚证据](al14-evidence/al14-identity-rollout.json)。10 人、每人 5000 部不同影片、每部 5 来源，旧库共 50,000 部主体、250,000 来源、50,000 进度；5000 收藏、100 个置顶、2000 历史、10 个旧别名和逻辑数据摘要在原库、备份恢复和 0008 回放完全一致。停写仍可读，未升账号保持 v1，同一离线批次恢复后只写一次。只在临时合成库演练，不是 Cloudflare 线上恢复。
旧物理库 294,662,144 B；用整片自然键和只索引分段的部分索引，空扩展迁移仅 294,666,240 B。每人有效扩展 8,320,000 B 后，实际分配 508,936,192 B（超 350,000,000 B 发布线 158,936,192 B）。只压实 470,851,584 B；在副本更换旧表物理结构保留同样业务数据/索引后为 353,185,792 B；再试简化索引为 314,118,144 B，仅为物理布局试验，未替换现有表，未验证碰撞查询、在线迁移或叠加一年留存后的门槛。本地压力按 SQLite 计，不是线上计费。
**结论：S1 本地协议/迁移/冲突验收可供两端使用，S5 发布门槛未通过，不扩灰、不生产迁移。** 2/4/8 小时及 7/30/90/365 天日耗与增长是显式模型，不是持续观测；真实 Workers CPU、同账号其他项目、客户路径与硬件仍未验。
限额来源：[Workers](https://developers.cloudflare.com/workers/platform/limits/)、[D1 计费](https://developers.cloudflare.com/d1/platform/pricing/)、[D1 限制](https://developers.cloudflare.com/d1/platform/limits/)。

### AL14 S2/S3 施工记录：尚未放行
新 Worker 对尚未应用 0008 的 8787 旧库曾在 capabilities 返回 500。修复到可在 0007 安全读 v1 能力/保留授权；已回归 v1 写读，现场复核登录、能力、目录、退出均为 200，20 条、修订未变。未执行真实 HTTP 外置插件。双端已接入分类型 ID、非传递搜索分组、library v2 协商、旧待办保护和本地分集映射；中间包独立编译验签通过，不等同真机播放。见 al14-evidence/s2-progress.json；环境切换 Build Tools 35.0.0 不改变版本和 ABI。

### AL14 模拟器首次实播（施工中）
隔离模拟器已分别实装原包等价代码（手机 52 项、TV 32 项 DEX/SO 逐字节一致），独立包名；个人应用未覆盖。两端从原生登录、搜索及详情播放本站自制影片；前台音频和画面变化均实测。样本为中间构建，不是最终包、真实第三方播放或实体设备。最后通过阶段仍为 S1。S2/S3 冷库分范围、争议解绑、主动回拖和技术回退持续集成；S4 24 项和 S5 极限存储（超过 350 MB）仍未放行。 复验见 `al14-device-native.py`、`al14-frames.py` 和 `al14-evidence/device-installs.json`。下一条：`python -X utf8 docs/client-upgrade/android-library/al14-device-native.py tv sample`。

### AL14 S2/S3、S4 施工 · 实际观测与未放行项
两个正式工程各自的 39 组同输入 JVM 走实类，分组、成员保全、特殊标签与范围以及 0/3/5 秒本地回退策略均通过；六组旧回归通过。不能由此证明跨设备 39 项绑定/播放/进度归属。分季/映射反查进播放、离线生成时来源修订、按账号本机拆组、TV 稳定结果键和手动云端标争议/解绑定已施工。移除争议保留旧进度。被动 VOD 恢复中间包双端正式构建通过并仅替换核对上一版本 SHA 的隔离包。
首次短片链路两端均确认真实前台/音频/变化帧，手机号与 TV 各在原生表单登录。短片只有 1150 秒；结尾的云写为自然完播及下一集首次正进度，不列为单片长播。新回环 3900.039 秒受控故障视频正在独立复测。MuMu 本轮重装后首次冷启 SIGABRT，ART 堆栈报 okio.Buffer.readByte 的隐式空指针检查地址不合法，二次可打开，原因未定；不将模拟器问题归为实体机问题。TV 已在新长源出画。真实 8787 的未验证第三方插件不执行。S4 清单仍需逐端逐项完成，S5 极限存储仍阻止发布。
复验：`python -X utf8 docs/client-upgrade/android-library/al14-identity-matrix.py mobile`，分别以 tv 再跑；观测编号见 al14-evidence/matrix-{mobile,tv}.json、device-installs-s3.json、mobile-cold-start-observation.json。


### AL14 原生来源确认与撤销 / 容量副本复核
在隔离副本分别验证 10 个账号各 100 条分页行、10 条自然来源组、1 条精确自然键结果，与原逻辑一致。候选紧凑文件 314,118,144 B；只确证这三条读取路径与回放摘要，不确认完整 Worker 的写路径、索引计费、线上存储余量和迁移峰值。原库仍 508,936,192 B，所以闸门仍关闭。复跑：在 web 目录运行 python -X utf8 tests/library-identity-restore.py。


### AL14 双端设置请求根因与容量复验
候选 C 完整 6 套隔离 Worker/D1 测试（v1、竞态、v2、边界、重启、容量）通过。在实际 SQLite 页上模拟 365 天保持 11,480 有效回执和 1,800 有效墓碑，342,007,808 B，不是线上实测。旧库表复制时最低 730,984,448 B，原地切换闸门不放行。复跑 web/tests/library-layout-compat.py --capacity --related media 和 library-identity-restore.py。

### 真实套餐口径与本地模型边界（2026-12-21 核对）
云端真实用量仍未检查。按 [D1 限制](https://developers.cloudflare.com/d1/platform/limits/)，免费计划 10 库、每库 500 MB、每账号 5 GB、每次 Worker 调用 50 条查询，同一 db.batch 计一次调用，每条语句最多 100 个绑定参数。按 [D1 计价](https://developers.cloudflare.com/d1/platform/pricing/)，每天 500 万行读、10 万行写；[Workers 限制](https://developers.cloudflare.com/workers/platform/limits/) 将免费 HTTP 请求的 CPU 限额列为 10 ms。因此即使新库本地页数或加总空间达标，仍不能由此证明可在线迁移、真实计费通过或本账号留足资源。原 350,000,000 B 是本项目发布门，不是 Cloudflare 套餐上限。
