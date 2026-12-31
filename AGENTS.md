# Marco Movie 仓库开发规范

## CloudTV 客户端升级项目记忆（2026-12-31）

- [CT-145 网站更新配置与四端发布](docs/client-upgrade/android-library/ct145.md) 集成至 `f389592b`。管理员在「系统 → 更新配置」管理 GitHub 签名清单、检查间隔和下载代理。设备按平台、构建号与渠道匹配。已核对两套网站、MuMu 三种布局和 Windows 便携包。默认只构建，未对外发布。见[首次启用](docs/client-upgrade/client-releases.md)与[设备补测](docs/client-upgrade/android-library/待验证.md#ct145)。

- [CT-140～144 Windows、网站和影片评分](docs/client-upgrade/android-library/ct140-144.md) 主工程代码至 `740f7e96`。Windows 改进续播确认、原生组件换线、弹幕选期和拼音。网页可切换账号，点播与直播分开。四端修复管理员评分，TV 需要配套的新网站。MuMu 三种布局已核验。未发版，当时机制见[版本与更新](docs/client-upgrade/android-library/ct143.md)，设备补测见[现行清单](docs/client-upgrade/android-library/待验证.md)。

- [CT-133～139 首页、播放、弹幕与观影同步](docs/client-upgrade/android-library/ct133-139.md)。TV 修复首页分批加载的焦点与重复建卡、暂停和取流区间问题。手机和 TV 在后台确认播放边界写盘，保持计时采样和账号隔离。四端分别修正同日多期及弹幕时钟。Windows 本机与显式配对分别验证。旧系统模拟器仍有带音轨时长等待和音频欠载，见[实机清单](docs/client-upgrade/android-library/待验证.md#play)。

- [CT-125～132 四端弹幕、播放交接和同步复核](docs/client-upgrade/android-library/ct125-132.md)。自动内置弹幕按当前段的可见数量补查，保留手选和时间轴保护。TV 与手机播放器继续独立。Windows 可查看各线路进度和单独重试。旧 TV 实验见 [CT-127](docs/client-upgrade/android-library/ct127-tv.md)，真机按[现行清单](docs/client-upgrade/android-library/待验证.md#home)回填。

- [CT-124 Windows、iPhone 和 iPad 弹幕](docs/client-upgrade/android-library/ct124.md)。CT-52 合入 `346a4ab1`，CT-51 合入 `0e33c947`。校正综艺日期和跨线提示上限。两端各 7 组在线匹配，Windows 测试包已解压校验。Swift 核心在 Windows 验证。Apple 工具链、设备与真实正片见[待验证](docs/client-upgrade/android-library/待验证.md)。

- [CT-123 Android 弹幕排轨与预取](docs/client-upgrade/android-library/ct123.md) 代码至 `9dd09500`。跨段只索引可见 ID，整秒滚动弹幕拥挤时最多等 600 毫秒，内置来源先取当前段。MuMu 三种布局 126 段播放均有可见弹幕。真实片头、低内存电视长播见[待验证](docs/client-upgrade/android-library/待验证.md)。

- [CT-122 旧版弹幕差异与双端补齐](docs/client-upgrade/android-library/ct122.md) 代码至 `7a4af018`。六个补查来源和豆瓣目录，按有效弹幕数选源，分段缓存和手选保留。经典样式由用户选用。MuMu 验证五部节目和三种布局。真实片头与时间轴、Android 6.0 / 7.0 家庭电视见[待验证](docs/client-upgrade/android-library/待验证.md)。

- [CT-119～121 综艺期名、弹幕和 Windows 搜索](docs/client-upgrade/android-library/ct119-121.md) 代码到 `15d69673`。两端芒果正片与沉浸版分开，MuMu 核对《后会友期》四段弹幕和三种布局。Windows 本机适配失败时可使用已配对的手机网关。纯序号、柚子和太奇、真机播放见[待验证](docs/client-upgrade/android-library/待验证.md)。原网站、用户线路和版本保留。

- [CT-118 网盘搜索与个人目录](docs/client-upgrade/android-library/ct118.md)。Android 双端按盘筛选，网盘和 AList 都无可浏览项时「我的」隐藏入口。TV 首页网盘页签默认隐藏。配置在设置内。主机 271 组及 MuMu 双端模拟挂载通过，真实网盘和家庭电视见[待验证](docs/client-upgrade/android-library/待验证.md)。

- [CT-117 Android 上游移植](docs/client-upgrade/android-library/ct117.md)。上游截止 `b2aafe4d`，仅选择性移植。TV 列表、低内存、旧系统网页与解码、外接音频、分类防抖和回环媒体，移动端小平板、离线拼音、请求和切集，共享 CatPaw。未放开客户端订阅。真机验证见[待验证](docs/client-upgrade/android-library/待验证.md)。

- [CT-111～116 合并复测](docs/client-upgrade/android-library/ct111-116.md)。双端稳定内置 Python 资源、关键缺件恢复、6.0 兼容库，TV 降低缓冲重复工作、修复再缓冲期间的暂停意图。CT-115 合入 1c0f078d，TV CT-116 合入 94c61b24。主机 259 组含一组修正替身后重测，CT-116 另验 34 组。家庭电视待用户回填，7.0 模拟器有声播放中菜单慢、6.0 首次解析、MuMu #2 偶发崩溃保留。原 8787 及两项冲突保留。按用户安排本批只写回和验证，暂停后续任务。

- [CT-109、110 合并复测](docs/client-upgrade/android-library/ct109-110.md)至 `97f0e509`。TV 6.0 首次片库与制包入口修复。254 组回归、16 项预检通过。两台 32 位 ARM 模拟器均测覆盖登录、重开、长按。后续 [CT-111～113](docs/client-upgrade/android-library/TODO.md) 处理重复解压及缓存缺件。[家庭电视](docs/client-upgrade/android-library/待验证.md)待用户回填。原站、两项冲突、CT-51 和 CT-52 保留。

- [CT-106～108 合并复测](docs/client-upgrade/android-library/ct106-108.md)合至 `6601366c`，检查修正至 `bfe0d6a1`。TV 片库失败、加载中返回和两端片名、评分匹配复测完成。252 组回归和 16 项制包预检通过。6.0、7.0 旧系统均覆盖首登、重开、长按和点播收藏。[下轮 CT-109](docs/client-upgrade/android-library/TODO.md)处理 6.0 TV 首次加载片库时重复遍历系统证书。家庭设备见[待验证](docs/client-upgrade/android-library/待验证.md)。保留原站、两条未决冲突和独立 CT-51、52。

- [CT-104、105 合并复测](docs/client-upgrade/android-library/ct104-105.md)合至 `d5655488`。移动端收藏回读、TV 直达播放收藏、隔离站双向回读、237 组回归、16 项制包预检和 6.0 / 7.0 首页重启通过。[待办](docs/client-upgrade/android-library/TODO.md)接续 CT-106～108 的片库失败返回和标题匹配耗时。[家庭电视](docs/client-upgrade/android-library/待验证.md)由用户另测。CT-51、52 独立，原站和两条未决冲突保留。

- [CT-100～103 合并复测](docs/client-upgrade/android-library/ct100-103.md)合至 `fadf3c5a`。手机、平板与 TV 分别修正固定弹幕满轨和收藏等锁、覆盖。236 组回归与 16 项制包预检通过，旧电视首页另见 [CT-74～81](docs/client-upgrade/android-library/ct74-81.md)。两台 MuMu 在隔离站完成收藏互通。接续 CT-104、105 的空列表指引与 TV 直达播放收藏。见[待办](docs/client-upgrade/android-library/TODO.md)及[真机清单](docs/client-upgrade/android-library/待验证.md)。CT-51、52 独立，原 8787 和未决冲突保留。

- [CT-94～99](docs/client-upgrade/android-library/ct94-99.md) 合至 `b3cc1572`。两台 ARM32 镜像各 54 次方向切换、3 次长按、4 次进程重启和 11 项移动端布局通过。播放恢复另用注入条件验证。212 组主机回归、16 项预检通过。待测[家庭电视](docs/client-upgrade/android-library/待验证.md)，下轮分端复查固定弹幕、点播和网盘收藏。

- [CT-89～93](docs/client-upgrade/android-library/ct89-93.md) 合入 `570d8d6f`。163 组主机入口含一次夹具修正后复测，16 项预检。两台 ARM32 镜像各 54 次方向切换、3 次长按和 11 次移动端短窗布局。MuMu 的上一版合成媒体长播、同集再看和本轮直播撤源恢复分开记录。旧电视首页锁环已修，播放中的模拟器音频耗尽另列 CT-97，真机见待验证。

- [CT-82～88 合并复测](docs/client-upgrade/android-library/ct82-88.md)生产变更至 `5eb211c2`，补测至 `93f15335`。移动端也在 6.0 / 7.0 32 位 ARM 镜像复现、消除观影同步死锁。TV 首登及重开复测通过。160 组主机、16 项预检通过，未发布。CT-51、52 独立，保留原站及两项冲突。见[下轮](docs/client-upgrade/android-library/TODO.md)和[真机](docs/client-upgrade/android-library/待验证.md)。

- [CT-74～81 合并复测](docs/client-upgrade/android-library/ct74-81.md)至 `4ec170ec`，上轮推送 `569e21be`。Android TV 6.0 与 Android 7.0 32 位 ARM 镜像复现并消除登录及重开时的观影同步死锁。主机 154 组和 16 项预检通过，未发布。移动端 API 24 独立复现，优先 CT-82。原 8787 与两项未决冲突保持，CT-51、52 独立。见[待办](docs/client-upgrade/android-library/TODO.md)及[真机回填](docs/client-upgrade/android-library/待验证.md)。

- [CT-67～73 合并复测](docs/client-upgrade/android-library/ct67-73.md)至 `86da2e92`，上轮已随 `d59a6167` 推送。双端 146 组、16 项预检、MuMu 播放与直播、Web Go 本机验证通过。复用原 8787，保留两项冲突，未发布。下轮优先 Android 7.0 登录进首页后遥控无响应和 Android 6.0 兼容，见[待办](docs/client-upgrade/android-library/TODO.md)与[待验证](docs/client-upgrade/android-library/待验证.md)。CT-51、52 独立。

- [CT-60～66 合并复测](docs/client-upgrade/android-library/ct60-66.md)已合入本地 New。上轮已推送到 `21a530a7`。第一批验证到 `196d1ae8` 后启动第二批。当前四个开发包来自 `64abbe86`，TV 安装器探针修正 `84b9ff42`。144 组回归、16 项本地预检、MuMu 双端独立三版覆盖和 Linux 离线跨镜像回滚通过。复用原 8787，网盘仅模拟，保留两项未决冲突。综合直播响应前断开、XMLTV 403、不同剪辑弹幕、完整联网构建与实体设备仍待验证。本轮未推送、部署或发布。CT-51、52 独立。见[待办](docs/client-upgrade/android-library/TODO.md)和[真机清单](docs/client-upgrade/android-library/待验证.md)。
- [CT-53～59 合并复测](docs/client-upgrade/android-library/ct53-59.md)已合入本地 New。该轮开发包来自 `9362eeba`，后随 `21a530a7` 推送，未部署或发布。手机「我的」云盘右侧为「同步」，底部弹窗标题也叫「同步」，设置保留「记录与同步」。MuMu 双向回读第 4 集至 04:44 / 53:08，原冲突未处理。复用原 8787，网盘只用模拟授权。该轮待验项的后续结果见 CT-60～66。CT-51、52 独立。见[待办](docs/client-upgrade/android-library/TODO.md)及[真机清单](docs/client-upgrade/android-library/待验证.md)。
- [CT-44～50 合并复测](docs/client-upgrade/android-library/ct44-50.md)已合入本地 New，上一轮已推送到 `047a787c`，该轮开发包来自 `421dca66`，已随 `656d4db4` 推送，未部署或发布。当时手机「我的 → 观影历史 → 记录与同步」，TV「播放设置」与「外观与遥控」。原 8787 沿用，Go 用隔离夹具。MuMu 已双向回读，保留未决冲突。TV 第 4 集重试 2004、综合直播单源和同版弹幕对照未闭环。见[后续计划](docs/client-upgrade/android-library/TODO.md)和[真机补测](docs/client-upgrade/android-library/待验证.md)。
- [CT-40～43 合并复测](docs/client-upgrade/android-library/ct40-43.md)已完成四分支合入及 TV 直播连接修复。基线 `384e2336` 已推送，原本地实现到 `73dc7f3d`，已随 `047a787c` 推送。双端隔离包已在专用 MuMu 验证，#2 另安装 PandaTV 参考包，未发布。续办项见[下一阶段计划](docs/client-upgrade/android-library/TODO.md#下一阶段计划)，保留已有观看冲突，按用户要求暂缓点播中途 403/404 和冷启动卡顿。

- 最新 [CT-39 TV 首页页签与续播](docs/client-upgrade/android-library/ct39.md)。TV「设置 → 首页页签」为本机设置，首页、设置固定，其他 8 项可选。原 8787 使用现有协议，双端记录管理支持立即同步。MuMu #3 还原顶部 10 项。12 月 27 日完成 [MuMu 两小时观察](docs/client-upgrade/android-library/ct39.md#两小时观察与手机回读)，自动跨集与手机回读通过，分片 403 后有一次手动重试。真机测试请按[待验证清单](docs/client-upgrade/android-library/待验证.md)回填。
- [CT-38 切集、续播和旧快照合并](docs/client-upgrade/android-library/ct38.md)。两端分开维护。重测使用原 8787 及隔离 MuMu，未部署、未发布。受控分片结果不能代替真实线路、冷启和 TV 长播，按[待验证清单](docs/client-upgrade/android-library/待验证.md)回填。
- [CT-37 电视免填网站扫码及 MuMu 复测](docs/client-upgrade/android-library/ct37.md)。TV 登录页默认生成同网码，手机从「账号与设备 → 扫码登录电视」操作。两端都需更新。仅异网模式需在 TV 预填网站。原 8787 已备份并按完整文件名补齐电视互联两项迁移，勿重复执行。只用专用 MuMu #2、#3，真机结果由用户回填。
- [CT-23 同步写入续查](docs/client-upgrade/android-library/ct23.md)与[真机 CT23-01～17](docs/client-upgrade/android-library/待验证.md)。手机 0.7.36、TV 0.7.27 开发包请核对最新摘要，MuMu 实测使用隔离包，未发布。原 44 处审计与双端工作线程检查见 `scripts/test_cloudtv_persistence.py`。
- 合并后 [CT-22 电视互联](docs/client-upgrade/android-library/ct22.md) 和 CT-23 播放器保留原文件名。网盘见 [CT-22 账号配置](docs/client-upgrade/android-library/ct22-drives.md)、[CT-23 扫码](docs/client-upgrade/android-library/ct23-drive-qr.md)。旧站电视互联需核对 `0012_tv_login.sql`、`0013_lan_pairs.sql` 完整文件名，勿与网盘迁移混用。首轮仅验证隔离库，后续本机执行记录见 CT-37。

## 2026-12-24 交接

- 当时开发包和验证见 [CT-28～36](docs/client-upgrade/android-library/ct28-36.md)。手机和平板 0.7.36、TV 0.7.27。模拟器使用隔离标识，正式渠道未发布。隐私空间与模型功能已在 Android 退役，不触碰旧数据。沿用 8787，无新增数据库迁移。另见 [Old 功能对照](docs/client-upgrade/android-library/ct36.md)。
- [CT-27 网页回收站与订阅去重](docs/client-upgrade/android-library/ct27.md)已在原 8787 增量执行 0015，未更换目录或密钥。相同播放配置只下发一条，回收站限管理员。测试还原、移除和永久删除用隔离夹具。
- 当时开发包和权限见 [CT-26 统一影视元数据](docs/client-upgrade/android-library/ct26.md)。管理员在 Web 配置影视元数据，全站大会员设备统一继承。网盘仍归大会员本人。管理员改密在「用户管理」。
- [CT-25 账号与设备权限](docs/client-upgrade/android-library/ct25.md)记录设备登录与个人网盘隔离。原 8787 已应用 0014，管理员仅限网页，网盘归大会员本人。MuMu #2 和 #3 使用同一专用大会员，禁止复用管理员给客户端登录。账号凭据不入库。
- [CT-24 UC TV 扫码](docs/client-upgrade/android-library/ct24.md)已在原 8787 配置，沿用 0013 和 CT-22 客户端。普通 UC 可单独使用，UC TV 需要第二次授权。部署环境单独设置 `UC_TV_CLIENT_ID` 和 `UC_TV_SIGN_KEY`，禁止将值写入前端和日志。
- [CT-23 Web 网盘扫码](docs/client-upgrade/android-library/ct23-drive-qr.md)已在原 8787 增量应用 0013。沿用 CT-22 的密钥和 Android 包。六项支持扫码，未用真实网盘账号实播。
- 两端此前开发包、网盘授权范围和网站配置见 [CT-22](docs/client-upgrade/android-library/ct22-drives.md)。原 8787 已有 0012 和独立的 `DRIVE_KEY`。部署到其他环境前分别准备，勿替换已有密钥。网站逐盘优先，原有本机凭证不上传。影视元数据只在 Web 编辑。
- 手机和平板弹幕来源、样式和构建见 [CT-21](docs/client-upgrade/android-library/ct21.md)。电视开发包、其余测试边界和网站追剧接口见 [CT-20](docs/client-upgrade/android-library/ct20.md)。已更换正式包名，专用测试包沿用原隔离标识。下方旧构建清单仅作历史对照。

- 先读 [CT-10 至 CT-15 实施与复测](docs/client-upgrade/android-library/ct10-15.md)。工作目录 CloudTV，New 开发，Old 与 PandaTV 只读。继续复用 New/web 已配置的本机 8787 和同一个持久目录。MuMu 的 18942 只转发 HTTPS，不能另起空站替代，也不要在原库自动应用 0008 或重建管理员。CT-10~13 当时的构建以 [ct10-13 清单](docs/client-upgrade/android-library/al14-evidence/build-ct10-13.json)及[隔离包核对](docs/client-upgrade/android-library/al14-evidence/ct10-13-qa.json)为准，下方旧构建号与 SHA 是历史记录。
- [CT-19 订阅存储](web/README.md#订阅存储与旧站升级)已在原 8787 单独应用 0011 并校验 14 份快照，默认 D1，无 R2 绑定。保留原持久目录和密钥，勿重复迁移。CT-18 片源配置可在「系统 → 数据导入导出」备份，范围不含账号与观影数据。
- 已确认并落地账号和播放器设计。可播放卡片直达播放页，保留特殊入口、选集、分季与资料操作。直播随网站目录同步，TMDB、MDBList 由网站管理员统一设置。网盘按账号私有下发，本机授权仅对网站未配置的网盘生效。后续按 [TODO](docs/client-upgrade/android-library/TODO.md) 推进。

- [CT-07A TV 独立移植](docs/client-upgrade/android-library/ct07tv.md)接入 Old 的固定版脚本，保留 TV 默认关闭、单剧设置和自定义服务。MuMu #3 实测腾讯、爱奇艺、优酷、360 分集补号，B 站曾拒绝请求、冷却后上屏。常用隔离包已原位更新，保留账号、20 条线路和原历史。TV 当前开发包与常用隔离包分别核对 build-ct07tv-tv.json 和 ct07tv-qa.json。旧的 phase2 数据只对应当时构建。
- [CT-07A 手机和平板第三轮](docs/client-upgrade/android-library/ct07c.md)已修密集分片末窗、360 补号和目录刷新、手动开关提示及同名跨年误用元数据。当前手机包核对 build-ct07c-mobile.json 与 ct07c-qa.json。MuMu #2 常用隔离包已原位更新，保留账号、20 个线路名称和首页《1921》02:35。51 条记录按构建分组。B 站遇过暂停，两次保留进程并在冷却后重新播放均恢复，仍未判定稳定。16 组回归已通过。当时 Lane E1 审计的 9 个文件共 44 处为历史基线，后续核查见 CT-23。[第二轮记录](docs/client-upgrade/android-library/ct07b.md)为历史对照。
- [AL14 新会话交接](docs/client-upgrade/android-library/al14-handoff.md)与[来源编辑和双向回读](docs/client-upgrade/android-library/al14-source-editor.md)优先于下方历史记录。两端已实现 S2/S3 来源拆分、分集编辑、分季收藏和历史归属。57 项宿主回归与本地 Worker 双向回读通过。TV 续测前按上方 CT-07A 记录核对 SHA。[MuMu 联调](docs/client-upgrade/android-library/al14-mumu.md)已测受控分季和真实线路双向续播，[第一阶段稳定性](docs/client-upgrade/android-library/al14-stability.md)已验首次历史卡、底栏、自动接管和同站 404 恢复，[第二阶段](docs/client-upgrade/android-library/al14-phase2.md)已验两端各 61 次音画采样、自然连播、并发接管、离线重放、换源立即退出与主动回拖。[存储候选 D](docs/client-upgrade/android-library/al14-layout-d.md)仅在临时库验证，待实体设备、完整恢复矩阵与迁移复核，S2～S6 未整阶段通过，Web v2 默认关闭。规则见[执行计划](docs/client-upgrade/android-library/al14-execution-plan.md)。 Web 新密码为 7～256 位，登录兼容原密码。
- [AL10 多集与恢复](docs/client-upgrade/android-library/al10-series-recovery.md) 真实订阅跨端第 1～3 集已验证至 r76。缺失来源仅使用同账户已绑定版本或明确确认后关联，避免按下标猜集。封面本地按需补全，805 视频解码丢失触发回退。TV 模拟器中途崩溃根因及实体设备稳定性仍待核验。
- [AL09 观影同步验收](docs/client-upgrade/android-library/al09-local-sync.md) 已在本地 8787 应用 0007 并启用同步。手机与 TV 隔离测试包通过真实订阅单片双向同步、续播及冲突复测，原包分别验签并冷启动。同步变更后维护需求、变更和验收档案，区分真实播放与协议验证。禁止提交本地密钥或把测试 CA 放进交付包。

- 当前阶段已从 Web 优先转为 Android 手机/平板和 Android TV 先行。先读 [升级档案](docs/client-upgrade/README.md)，以当前 Worker、Web 实测和最终业务规则为准。旧记录中的客户端暂停安排已结束。
- 先在手机与 TV 按功能分别实现、分别验证，需求稳定后再按平台范围推进其他客户端，各自验收。用户已授权这轮修改两个 Android 工程，后续单端任务仍遵守下方隔离规则。不要将代码、版本号或构建产物跨端同步。
- 每次变更同步更新档案中的需求编号、业务规则、平台矩阵、验收用例及变更记录。接口变化更新接口档案。保留决策原因、验证命令、结果及未验项。编译、本地模拟和真机验收分开记录。
- 现有 settings-v1 仍排除收藏、历史、进度。[Web 观影同步](docs/client-upgrade/web-sync/client-integration.md) 已本地交付。按 [AL01～07](docs/client-upgrade/android-library/README.md) 独立实施手机端和 TV，按 AL13 转为事件上传，[阶段验证](docs/client-upgrade/android-library/verification.md) 已记录手机测试包和 TV 全量 Java 编译，[AL08](docs/client-upgrade/android-library/integration-2026-12-20.md) 已解决 TV 打包，原包安装与本地 HTTPS 测试包的联调结果分别登记。缺少元数据的识别、聚合和收藏结构列入 [TODO](docs/client-upgrade/android-library/TODO.md)，未确认不自动合并。取消 WebDAV 同步，无迁移。所有启用且下发的站点含影视站均参与客户端搜索，Web 不加搜索策略。保留本地弹幕、可同步弹幕偏好及无关 LAN 功能，Android 隐私空间退役以 CT-34 为准，Web 不提供弹幕服务。
- Android 手机、平板和 TV 实施以[第二阶段交接设计](docs/client-upgrade/design/README.md)为准。订阅仅由登录网站下发，旧手工数据保留但禁用导入和激活。断网继续使用同账号有效缓存。开发时同步维护需求档案，完成后分别验证。

## Android 电视端与手机端彻底分离规则（强制）

`android-tv/` 与 `android-mobile/` 是两个**完全独立、互不同步、各自演进**的原生 Android 工程，严禁再合并回单一 `android/` 目录：

1. **目录边界（各做各的，绝不互同步）**：
   - **Android 电视端（TV / 盒子）**：仅修改 `android-tv/`，版本清单位于 `android-tv/edition-versions.json`，构建脚本为 `scripts/build_android_tv.py`（默认拆分编打 32 位 `armeabi-v7a` 与 64 位 `arm64-v8a`，可用 `--abi` 单独构建），测试位于 `android-tv/tests/`。
   - **Android 手机 / 平板端**：仅修改 `android-mobile/`，版本清单位于 `android-mobile/edition-versions.json`，构建脚本为 `scripts/build_android_mobile.py`（默认拆分编打 `armeabi-v7a` 与 `arm64-v8a`，可用 `--abi` 单独构建），测试位于 `android-mobile/tests/`。
   - **Android Lite（API 14+）**：位于 `lite/`，版本清单位于 `lite/edition-versions.json`，构建脚本为 `scripts/build_lite.py`（默认拆分编打 32 位与 64 位，可用 `--abi` 单独构建）。
   - **禁止跨端同步**：除非用户明确提出「同时改两端」，否则修改 `android-tv/` 时不得顺带改动 `android-mobile/`，修改 `android-mobile/` 时也不得顺带改动 `android-tv/`。两端 UI、交互、设置项、功能节奏与版本号完全各自独立。

2. **包名、签名与更新隔离**：
   - 电视端包名为 `com.cloud.movie.tv`，手机 / 平板端包名为 `com.cloud.movie`，Android Lite 包名为 `com.cloud.movie.lite`；电视端与手机端**保持原正式签名不变**。
   - 电视端与手机端通过 `AndroidManifest.xml` 中的 `com.cloud.movie.tv.EDITION` / `com.cloud.movie.EDITION`（`tv` / `mobile`）与独立更新通道（`updates/android-tv.json` / `updates/android-mobile.json`）严格隔离，严禁混发或跨通道覆盖。

3. **跨平台公共层约束**：
   - `shared/script-host/`（`python-host` / `js-host` / `python-native`）服务于 Flutter / iOS 与跨平台单测；`android-tv/src/main/assets/` 与 `android-mobile/src/main/assets/` 各自保留独立副本，互不耦合。
   - 改动 `shared/java/` 时必须保持 API 14+ 兼容（因为 `lite/` 也编译 `shared/java/`），且仅放真正跨端通用的底层修复。

4. **独立验证命令**：
   - TV 端：`python -X utf8 scripts/build_android_tv.py` + `android-tv/tests/run_*.py`
   - 手机端：`python -X utf8 scripts/build_android_mobile.py` + `android-mobile/tests/run_*.py`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`

## macOS 桌面端独立目录规则（强制）

`macos/` 是**独立于 `flutter/` 的 macOS 桌面端工程目录**，与 `flutter/`（Windows / HarmonyOS）彻底解耦、各自演进、严禁互同步：

1. **目录与版本边界**：
   - **macOS 桌面端**：仅修改 `macos/`，版本清单位于 `macos/edition-versions.json`，CI 构建由 `.github/workflows/build-multiplatform.yml` 的 `build-macos` 任务驱动（`working-directory: macos`），更新通道为 `updates/macos.json`。
   - **其他 Flutter 端（Windows / HarmonyOS）**：位于 `flutter/`，版本清单位于 `flutter/edition-versions.json`。其中 Windows 桌面端主程序可执行文件名为 `cloud_tv.exe`（Flutter/Dart 工程名仍为 `marco_movie`）。
   - **禁止跨端同步**：除非用户明确要求「同时改动 macOS 与其他 Flutter 端」，否则修改 `flutter/` 时不得顺带修改 `macos/`，修改 `macos/` 时也不得顺带修改 `flutter/`。

2. **独立验证命令**：
   - macOS Runner 回归：`python -X utf8 -m unittest discover -s macos -p "test_*.py"`
   - macOS Dart 分析与测试：在 `macos/` 下运行 `flutter pub get`、`flutter analyze --no-fatal-infos --no-fatal-warnings`、`flutter test`
   - macOS 成品验包：`python -X utf8 scripts/verify_macos_candidate.py --app <MarcoMovie.app> --flutter-dir macos`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`

## iOS / iPadOS 原生客户端独立目录规则（强制）

`ios/` 是**完全独立于 `flutter/`、`macos/`、`tvos/`、`android-tv/`、`android-mobile/` 与 `lite/` 的原生 Swift / UIKit + C/ObjC++ iOS / iPadOS 客户端工程目录**，各自演进、严禁互同步：

1. **目录、包名与版本边界**：
   - **iOS / iPadOS 原生端**：仅修改 `ios/`，保持包名 `com.cloud.movie` 不变，版本清单位于 `ios/edition-versions.json`，更新通道为 `updates/ios.json`。
   - **禁止跨端同步**：除非用户明确要求「同时改动 iOS 与其他端」，否则修改 `ios/` 时不得顺带改动 `flutter/`、`macos/`、`tvos/`、`android-tv/`、`android-mobile/` 或 `lite/`。

2. **构建脚本与双模式 / 双工具链约束**：
   - 工程生成与资源同步：`ios/prepare_ios.py` 同时支持：
     - **完整设备构建模式**：按传入的暂存目录开启 `MARCO_HAS_CPYTHON`、`MARCO_HAS_CATPAW`、`MARCO_HAS_MPV` 并链接/嵌入 `Python.framework`、`NodeMobile.framework` 与 `Mpv.framework` 全套运行时。
     - **轻量模拟器模式（`--light-simulator`）**：不定义上述 3 个重型宏，仅编译 `CQuickJS` + 纯 Swift 与桩 ObjC++ 桥接，适配 8GB M1 Mac 快速本地迭代与 CI 模拟器 UI 验证。
   - **双工具链 CI 构建**：同时维护 Xcode 26（`--min-ios 15.0`，iOS 26 Liquid Glass SDK）与 Xcode 16（`--min-ios 14.0` 兼容构建，自动注入 `-Wl,-no_fixup_chains` 与 `-fno-objc-msgsend-selector-stubs`）。
   - **严格 Mach-O 验包与打包**：`ios/patch_ios_ipa.py` 清理 `.dSYM`、裁剪 fat 二进制至 `arm64`、严格核验所有 Mach-O 的 `LC_BUILD_VERSION` / `LC_VERSION_MIN_IPHONEOS` 与 `Info.plist`（严禁篡改 `minos`），使用 TrollStore entitlements 临时签名并打包 `.ipa`。

3. **独立验证命令**：
   - 工程与脚本回归：`python -X utf8 -m unittest discover -s ios -p "test_*.py"`（或 `python -X utf8 ios/test_ios_project.py`）
   - 核心单测（macOS）：`python -X utf8 ios/prepare_ios.py --light-simulator` 后在 `ios/` 下运行 `swift test`
   - 模拟器验证（macOS）：`python -X utf8 ios/run_ios_simulator_verify.py`
   - 成品验包：`python -X utf8 ios/patch_ios_ipa.py <MarcoMovieIOS.app> --min-ios <15.0|14.0> --expected-version <ver> --expected-build <build> --ipa <out.ipa>`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`


### CloudTV AL11 / AL12（2026-12-20）
双端严格单区间续播与未知分集误配已实测修复；手机乱序选集按来源集号显示。历史三次 TV 崩溃尚无根因，不得因模拟器通过而标记修复。AL12 四项仅为讨论。见 [AL11 证据](docs/client-upgrade/android-library/al11-stability-recovery.md)。

AL11/R03 追加：手机从原站下架记录进入，最后一个候选被拒绝/失效时必须结束自动查找并提供保留记录、手动搜索，不得停在恢复动画。手机 CatalogScreen 与独立校验已调整；TV 不改此回调。

AL11/R05：手机对反复返回 404/410 的同一公开图片限时冷却（仅无额外头、非私密、账号代次隔离）；保留按需加载、可见占位及到期重试。模拟器前后请求计数、代码和未验条件见 AL11 报告。

- AL11 手机托管详情展示进度时，使用所选主体的已确认同版来源；不要用标题相似的独立云主体覆盖当前记录。AL12 的弱匹配阈值仍待定。

- AL11：新集刚打开的 0 秒不是实际观看；应记住集切换，在第一笔正进度时移动网站历史锚点，以后心跳只发进度。

- 网站托管历史遇到有效空目录：保留记录并提供刷新网站订阅，不引导导入手工片源。

### 2026-12-20 · AL11 / AL12 交接

下次先看 docs/client-upgrade/android-library/al11-stability-recovery.md 和 al11-evidence.json。真实订阅只读，隔离模拟器用合成片验证，不能代替外部站点和真实 ARM32 盒子。AL10 三起 TV 崩溃暂未复现；不应标为已修。AL12 尚待确认；按 al12-identity-discussion.md 与 al12-samples.json 讨论，不默认实施。

### 2026-12-20 · AL13

两端的正常连续播放只保存到当前账号本机，不再按网站声明的 60、90 秒或缺省间隔上传。首次正进度、暂停/退出、转入后台、切集、完播、明确操作仍按原协议结算。刷新和收藏不能顺便提交普通采样。发现页不增加个人并排快捷行；保留旧继续观看栏和“我的”。网站自有弹窗使用不透明面板，不改全局插件弹窗。施工与证据见 docs/client-upgrade/android-library/al13-report.md。

AL13 当前规则：两端连续播放采样只存本机，事件才提交。最终原包用相同 DEX/原生库的独立安装验证：每个平台在 60/90/缺省各 630 秒，稳定区间 0 个进度操作；手机到 TV / TV 到手机同集双向原生续播均已验证。保留旧发现页历史横栏与底部续播卡，不恢复并排个人快捷行。真实第三方播放与实体设备仍未验证。


AL14 S0：保留 cloudtv@b251c282 的现有工作树；v1 Worker/D1 25 项、并发组和两端 Native Java wire 基线通过。原包与差异清单保存在 android-library/al14-evidence/s0-baseline.json。个人应用待办未读取。v2 尚未放行，生产不变。


### AL14 · S1 / S5 服务端首轮（2026-12-21）
见 [阶段记录](docs/client-upgrade/android-library/al14-web-verification.md)。v1 25 项、v2 7+9 组通过；10 账号/30 会话本地实测、场景账单推算另列。Web 身份 v2 默认关闭；8 小时短剧压力超内部预算，未放行灰度。手机/平板/TV 均未据此标记完成。
最后已通过：S0 基线、S1 首轮和 S5 服务端首轮；S1 完整放行未通过。下一条：`cd web; npm.cmd run test:integration`。

### AL14 S1 本地协议验收 / S5 容量阻塞
本地 v1 25 项、v2 7+10+1 组（含三次进程开关重启）、旧库备份恢复回放及 10 账号计量通过。S1 夹具 web/contracts/fixtures/library-sync-v2.json 冻结供本地双端开发；S5 仍不放行，极端库实际 508,936,192 B，不改线上或旧表；普通日及其他敏感性见 al14-web-verification.md。安卓版本无新验签/安装结果。

### AL14 S2/S3 施工记录：尚未放行
新 Worker 对尚未应用 0008 的 8787 旧库曾在 capabilities 返回 500。修复到可在 0007 安全读 v1 能力/保留授权；已回归 v1 写读，现场复核登录、能力、目录、退出均为 200，20 条、修订未变。未执行真实 HTTP 外置插件。双端已接入分类型 ID、非传递搜索分组、library v2 协商、旧待办保护和本地分集映射；中间包独立编译验签通过，不等同真机播放。见 al14-evidence/s2-progress.json；环境切换 Build Tools 35.0.0 不改变版本和 ABI。

### AL14 模拟器首次实播（施工中）
隔离模拟器已分别实装原包等价代码（手机 52 项、TV 32 项 DEX/SO 逐字节一致），独立包名；个人应用未覆盖。两端从原生登录、搜索及详情播放本站自制影片；前台音频和画面变化均实测。样本为中间构建，不是最终包、真实第三方播放或实体设备。最后通过阶段仍为 S1。S2/S3 冷库分范围、争议解绑、主动回拖和技术回退持续集成；S4 24 项和 S5 极限存储（超过 350 MB）仍未放行。 复验见 `al14-device-native.py`、`al14-frames.py` 和 `al14-evidence/device-installs.json`。下一条：`python -X utf8 docs/client-upgrade/android-library/al14-device-native.py tv sample`。

### AL14 S2/S3、S4 施工 · 实际观测与未放行项
两个正式工程各自的 39 组同输入 JVM 走实类，分组、成员保全、特殊标签与范围以及 0/3/5 秒本地回退策略均通过；六组旧回归通过。不能由此证明跨设备 39 项绑定/播放/进度归属。分季/映射反查进播放、离线生成时来源修订、按账号本机拆组、TV 稳定结果键和手动云端标争议/解绑定已施工。移除争议保留旧进度。被动 VOD 恢复中间包双端正式构建通过并仅替换核对上一版本 SHA 的隔离包。
首次短片链路两端均确认真实前台/音频/变化帧，手机号与 TV 各在原生表单登录。短片只有 1150 秒；结尾的云写为自然完播及下一集首次正进度，不列为单片长播。新回环 3900.039 秒受控故障视频正在独立复测。MuMu 本轮重装后首次冷启 SIGABRT，ART 堆栈报 okio.Buffer.readByte 的隐式空指针检查地址不合法，二次可打开，原因未定；不将模拟器问题归为实体机问题。TV 已在新长源出画。真实 8787 的未验证第三方插件不执行。S4 清单仍需逐端逐项完成，S5 极限存储仍阻止发布。
复验：`python -X utf8 docs/client-upgrade/android-library/al14-identity-matrix.py mobile`，分别以 tv 再跑；观测编号见 al14-evidence/matrix-{mobile,tv}.json、device-installs-s3.json、mobile-cold-start-observation.json。


### AL14 · S2–S4 本地联调接力
AL14 接力：8787 真实目录只读保留，未运行其未知外置插件；手机使用既有 MuMu #0、TV 本轮专用既有 CloudTvPlayback30。系统曾自行恢复 ADB，未重启/清理个人应用。仅可替换 local.al14.* 且须回读上次 SHA。两端和 JBR 21 构建异常与设备崩溃分开记录；见执行报告。 参见 docs/client-upgrade/android-library/al14-execution-report.md。

AL14 更新：实际站点元数据才标 origin；自动争议仍走原 source.review＋来源修订。自动恢复只限制客户端，未新增正式 HTTP 路径。27 项脚本通过不代表原生播放清单通过。参见 docs/client-upgrade/android-library/al14-execution-report.md。


### AL14 原生来源确认与撤销 / 容量副本复核
AL14 跟进：仅在 cloudtv 本地工作区；按 docs/client-upgrade/android-library/al14-execution-plan.md 末尾继续。区别正式构建文件、隔离安装 SHA 和实际播放的候选；S1 本地通过，旧库和生产不可改，三条副本查询不是迁移授权。用现有隔离测试包，不要读取个人应用资料或向不明供应方传凭据。


### AL14 已落盘切集事件合批（候选复验）
AL14 当前候选：以 android-library/al14-evidence/build-retest.json 为最新正式构建证据，不能与 P01 较早候选混称；故障原生结果在 faults-*.json，origin-check 仅为 HTTP 源端。


### AL14 双端设置请求根因与容量复验
AL14 本地接力：最新正式包是 build-retest.json 的 66b9b100fbc8 / 8d4ad1083904；早期合批包留在 build-transition.json。当前状态优先看 docs/client-upgrade/android-library/al14-delivery-status.md，并从该目录下 current-gates、post-long、joint-device、latest-endurance 各 JSON 核实，不把排队视为执行完成。


### AL14 自然完播重复与分库演练
守住三种证据：自然播放跨尾回调可重报，须按会话、来源修订和用户意图区分；早期候选、设置修复候选、最新完播修复候选以正式 SHA 分层。不得用独立库静态文件核对代替在线 D1 切库。


### AL14 / 精确清除选中的版本与单集
旧原生队列查找和提交 `progress.clear` 均写死 main。两端现按用户确认时的账号水位、主体、剪辑版和规范集定位；不一致、不明或已争议的来源保留数据并要求重选。有效的 library-only 记录须与本账号投影的主体一致。全站数据库与正式用户数据没有做清除。协议不变。

### AL14-S3 / 日期范围例外和旧回归分账
2026-12-21。手机/平板共用的 MobileEpisodeScope 和独立 TV 的 TvSourceEdition，均在按日期划分的来源范围用网站原始坐标 YYYYMMDD[-分段] 查例外，规范目标仍原样沿用；仅变更后续匹配，不重写既有记录。无效日期拒绝，旧 whole 坐标不变。 原两端各 4 个实测反例，修复后各 10/10 宿主 JVM；另保留原 39 身份输入。命令：python -X utf8 docs/client-upgrade/android-library/al14-date-wire.py --label after。详见 al14-evidence/date-wire-{before,after}.json。未在实体手机、平板、TV 或可信供应方实播日期例外。

### AL14 日期阶段／实物与阻塞
本轮最终断点（非最终验收）：日期版手机 0.7.35(135) 正式脚本及独立 v1/v2/v3、CRC、zipalign、双 ABI 核验均过，SHA 607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f。TV 日期版未产出：在 JBR 21 和 Microsoft JDK 21、BT35/36 上见宿主进程原生异常，最后为 D8 的 JVM 原生访问异常。现存 dist/ TV 是较早 0.7.26(138) 候选 2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d，不是日期版。没有降低校验或安装到个人应用。 最后整阶段 S1 本地；S2/S3 功能与四维归属、S4 恢复、S5 灰度预算、S6 均未完成。不能把宿主不稳解释成业务崩溃。恢复入口：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`；在稳定构建环境下一条实际开发命令：`python -X utf8 scripts/build_android_tv.py`。
