# CloudTV 数据站

自托管可使用 [Go + Docker 版](../web-go/README.md)。两种部署共用管理台，数据库和运行环境独立。

独立的账户与订阅数据服务；不播放视频、不代理任意网址。仅用自己有权使用的来源。原有 WebDAV、局域网与本地内容不是依赖项。

## 电视扫码登录与远程节目推送

新站按完整文件名排序建库到 [0016_client_updates.sql](migrations/0016_client_updates.sql)，共 18 份。两个开发分支分别使用了 0012、0013 前缀。按完整文件名和表结构核对，不能只比较最大序号。

| 功能 | 先执行 | 再执行 |
| --- | --- | --- |
| 个人网盘 | [0012_drive_settings.sql](migrations/0012_drive_settings.sql) | [0013_drive_qr.sql](migrations/0013_drive_qr.sql) |
| 电视登录与关联 | [0012_tv_login.sql](migrations/0012_tv_login.sql) | [0013_lan_pairs.sql](migrations/0013_lan_pairs.sql) |

旧站先备份。已完成网盘、0014 和 0015 的站点先核对并补齐缺少的电视登录和关联两项。已完成电视两项的站点核对网盘两项、0014、0015 与独立的网盘密钥。两类站点最后增量执行 0016。保留原库和已有密钥，不批量重跑迁移，不为设备配对启用 0008。客户端仅限大会员。同站跨账号的配对不授予网盘和私人资料访问权。协议和验收见 [CT-22 电视互联](../docs/client-upgrade/android-library/ct22.md)。

## 客户端更新配置

管理员在「系统 → 更新配置」填写公开 GitHub 仓库地址。新建或升级的站点默认关闭提示，可先点「立即检查」。网站读取该仓库 `cloudtv` 分支的 `updates/index.json` 签名清单。普通 Release、上游标签和 Actions 构建附件不会自动变成客户端更新。首次发布、版本编号和签名准备见[发布操作](../docs/client-upgrade/client-releases.md)。

启用后每 1～24 小时检查一次，默认 6 小时。定时任务每 5 分钟查看到期配置。保存后可以立即手动检查并按设备试算。网站只保存配置、版本和校验结果。Android 与 Windows 依次尝试启用的 HTTPS 代理，最后尝试 GitHub 直连。iPhone 和 iPad 只跳转到签名指定的分发页面。此功能不依赖 R2，站点不需要私钥或 GitHub 令牌。详见[接口约定](../docs/client-upgrade/update-contract.md)。

## 追剧片单与排期

手机、平板和 TV 使用[账号追剧接口](../docs/client-upgrade/api-contract.md)同步片名、每周排期与可用的公开资源标识。客户端在打开片单或手动检查时向已关联的片源读取集数，已读状态与检查结果保存在本机。后台不调度抓取、不发更新推送。复用现有客户端设置表，无需新增数据库迁移。已部署的旧站需更新 Worker 才能跨端同步。

## 订阅存储与旧站升级

默认使用 D1，三个环境的 `vars.CATALOG_STORAGE` 均为 `"d1"`，无需开通 R2。账号、片源、规则、发布版本保存在 D1，订阅快照和加密的采集缓存按块存入 `catalog_chunks`。保留现有 Queue、死信队列、发布用 Durable Object 和两个定时任务。

- **订阅存储**依赖 [0011_catalog_storage.sql](migrations/0011_catalog_storage.sql)。已有 0010 对应表结构的站点先备份，核对实际结构与迁移登记，再增量执行 0011。两种存储模式都需要该表。已有站点沿用原库和密钥。
- **从 R2 迁移**时先保留原私有桶的 `SNAPSHOTS` 绑定，切为 `"d1"`。在默认订阅及每份独立的个人订阅下，登录后完整请求 `GET /api/v2/me/subscription/config`，不要带 `If-None-Match`。D1 缺失的快照会从旧桶校验后复制。核对返回 200、版本、正文摘要及 ETag，再验证条件请求返回 304。确认所有在用目标均已写入 D1 后再移除绑定。按需复制只覆盖读到的版本，历史快照如需留档应单独备份。采集缓存会在下次更新时重新建立。
- **旧桶已解绑**时，当前发布版本与目录版本一致且重建正文匹配原摘要，服务会补回快照。否则缺失的正文请求会返回 503，应恢复原绑定或备份再核验。
- **启用或切回 R2**时，在相应环境加入 `"r2_buckets": [{ "binding": "SNAPSHOTS", "bucket_name": "your-private-bucket" }]`，将该环境的 `vars.CATALOG_STORAGE` 改为 `"r2"`。保留 D1 和 0011，按上面的完整请求核验，缺失的快照会反向复制到桶。回退到只支持 R2 的旧 Worker 前先确认桶中包含所有当前版本。

北京时间每天零点清理。各有效目标保留当前发布版、实际上一发布版和待发布版本，其余历史快照及未引用的 D1 正文超过 24 小时后可清理。采集缓存有效期 7 天。每次分别最多清理 256 条历史记录、256 份未引用正文和 256 份过期缓存。绑定了旧桶时，清理也会移除对应的过期快照对象。R2 的过期采集缓存读时失效，如需自动回收空间，可仅对 `feed-cache/` 前缀设置 7 天生命周期。

## 片源配置备份与迁移

管理员进入「系统 → 数据导入导出」。备份包含采集地址和规则、已采集的线路、影视站、自定义线路、直播源、标签、排序、备注及启用状态。会员与设备、影视服务密钥、收藏和观看记录均不随片源迁移。

1. 选择「导出备份」。默认使用至少 7 位的独立备份密码，输入两次后下载 JSON。密码只在浏览器使用，遗忘后无法找回。取消加密时，文件中可直接看到采集地址。普通文件上限 4 MiB，加密文件上限 6 MiB。
2. 在目标站选择可信的 CloudTV 片源备份。加密文件需要原备份密码。选择「仅添加缺失项」保留现有配置，或「更新已有项」同时恢复匹配项的内容与规则。
3. 点击「预览导入」，核对分类统计及变更明细，再点「确认导入」。两种模式都保留备份外的记录。若期间目标数据已变化，请重新预览。
4. 等待订阅发布后，客户端可刷新网站订阅。恢复会保留已采集快照，后续可在「采集来源」按需更新。

仅在需要迁移时下载并妥善保管文件。备份功能使用 `0010_feed_rules.sql` 对应的采集规则字段。运行当前版本还需完成上方的订阅存储升级。

## 点播与直播的采集规则

在「采集来源」编辑对应订阅。点播、直播各有一组白名单、黑名单、指定采集。先点击「筛选试算」，再展开被排除的条目，点「指定采集」即可自动填入名称并重新试算。保存后队列会更新托管线路。

指定采集按完整名称匹配，忽略大小写与全半角差异，跳过本组的白名单和黑名单。其他条目按关键词匹配，黑名单优先，白名单留空时不限。指定项也要通过地址和敏感字段检查。多个名称用逗号分隔，名称本身含逗号可直接用试算中的按钮添加。

数据库升级需要 `migrations/0010_feed_rules.sql`。原有筛选规则保留在点播组，直播默认独立采集，下一次刷新生效。托管线路启停和会员选择独立于采集规则。

## 采集 TVBox 订阅

在「采集来源」新增或编辑，粘贴完整接口地址，保留端口、路径和查询参数。先点「筛选试算」检查保留和排除的线路，保存后自动排队采集。试算和更新都从 Web 服务所在网络发起。返回下载页时检查接口地址，连接失败时检查服务端能否访问该端口。

采集器优先使用 `okhttp/3.15`，遇到网页或 HTTP 406 会从入口按普通 JSON 请求再试一次。入口页若明确标出唯一的「主用」复制地址（空壳、TVBox 或影视接口分类），可跟进一次同主机、同协议且无查询参数的完整接口。不会从普通网页猜测接口。按正文识别 JSON、带注释及尾逗号的 JSON 和 Base64 文本，读取 `sites`、`lives`、`video.sites`、`urls` 与 `storeHouse`。服务端不运行来源的脚本或插件。每次采集共享 10 秒、1 MiB 正文及 24 次请求上限，网络或解析失败保留原线路。

## 本机开发
需要 Node ≥22.12、npm、Python 与 FFmpeg；Android 解码器验证另外需要 Java 21 及各工程的测试依赖。在此目录中：
1. 使用 `npm ci` 安装锁文件对应的依赖。
2. 配置仅本机的 `.dev.vars`（已忽略）：`BOOTSTRAP_SECRET` 为独立随机字符串（至少 32 字符），`CATALOG_KEY` 为 32 个随机字节的 Base64。不要重用实际生产密钥、不要贴到日志。采集来源无需预设域名，支持 HTTP 和 HTTPS，可使用域名、IPv4 或方括号包裹的 IPv6，端口范围为 1–65535。子订阅和每次跳转同样校验地址。部署时应在网络出口阻止访问内网地址。采集线路和全局插件地址保留原协议。
3. 全新开发库可运行 `npm run migrate` 和 `npm run dev`，通过一次性引导 API 建立首个管理员。已有库保留原工作目录、密钥与存储，按已批准的迁移范围升级。客户端正式登录必须 HTTPS。
4. `npm test`、`npm run test:integration`、`npm run test:browser`（默认用本机 Edge，可设 CLOUDTV_BROWSER_CHANNEL），`npm run test:media`。后端集成使用隔离的 Miniflare D1、DO、Queue，仅存储切换测试额外模拟 R2。浏览器自动化用临时配置，不会访问实际用户账号。
5. `npm run preflight` 只构建并做 dry-run。此仓库不携带实际云账号、域名、存储桶 ID 或真实上游。不要直接 deploy 占位配置。

## Cloudflare 部署

生产 Worker 名为 `tvmgr`，使用 `wrangler.jsonc` 的 `production` 环境：D1 `tvmgr-production`、队列 `tvmgr-production-jobs` / 死信队列 `tvmgr-production-dead`、SQLite Durable Object `PublishCoordinator`、两个 Cron。`CATALOG_STORAGE=d1`，不需要 R2。当前入口为 `tvmgr.se7ez.qzz.io`，该主机名的 DNS 由外部 CNAME 托管，因此 `production` 不声明 Workers custom_domain（避免部署报 DNS 冲突）；域名 `tvmgr.tv` 接入 Cloudflare 后在 `production.routes` 追加 custom_domain 即可。

- 生产 Secret（`BOOTSTRAP_SECRET`、`CATALOG_KEY`、`METADATA_KEY`、`DRIVE_KEY`、`LIBRARY_PAGE_SECRET`）只写入 Cloudflare，不要提交到仓库。首次打开站点用 `BOOTSTRAP_SECRET` 作为部署密钥初始化管理员（本机留存于已忽略的 `private-exports/tvmgr-production-secrets.json`）。
- 每日自动部署见 `.github/workflows/deploy-tvmgr-web.yml`。它在默认分支 `main` 上（GitHub 的 schedule 只在默认分支运行），实际检出并部署 `cloudtv` 分支；仓库 Actions secrets 需要 `CLOUDFLARE_API_TOKEN` 与 `CLOUDFLARE_ACCOUNT_ID`。每天北京时间 04:00 检查 `cloudtv` 最新提交是否已部署，有更新时构建、测试、应用 D1 迁移并执行 `wrangler deploy --env production`。
- 手动部署：在 `web/` 运行 `npm run build` 和 `npx wrangler deploy --env production`；迁移用 `npx wrangler d1 migrations apply DB --env production --remote --force`。

## 回收站与订阅去重

- 已完成 0014 的站点先备份并核对迁移登记，增量执行 [0015_line_recycle.sql](migrations/0015_line_recycle.sql)。该迁移为现有订阅安排一次重新发布。开发环境可手动生成订阅。沿用原存储和密钥。
- 管理员在「回收站」按名称、来源或类型查找已移除线路。成功更新采集来源时消失的点播、直播线路和手动移除的自定义线路进入回收站。禁用、更新失败不会回收。删除整个采集来源或影视站仍直接删除相应记录。
- 还原会保留原 ID、开关、排序、备注、仍存在的标签和会员选择。原来源再次提供相同标识的线路时自动恢复，使用最新内容。要脱离来源长期保留，选择「转为自定义线路」。来源已删除时只能这样还原，并须满足自定义线路的地址要求。
- 回收站不随活动片源导出，不自动清空。永久删除需再次确认。旧版已删除的项目不能自动补回。
- 采集先应用安全和筛选规则，再在同一来源内按播放配置去重。不同来源中的候补项保留在管理目录。每位用户的订阅按生效状态、来源优先级、线路优先级和 ID 依次选取。优先线路被关闭后，下一条可用项递补。点播和直播分别判断。详见 [CT-27](../docs/client-upgrade/android-library/ct27.md)。

## 管理员和大会员

- 管理员仅登录网站。通过「用户管理 → 添加大会员」为每位使用者创建独立账号。客户端只接受大会员登录。
- 网盘入口只对大会员开放。用同一个大会员账号登录网站和设备，配置只同步到本人的 Android 手机、平板和电视。管理员不能代配。切换账号后，原账号的网盘和个人记录均不迁入新账号。管理员不显示「设备与设置」，在「用户管理」修改自己的密码。
- 已完成 0013 的站点备份并核对迁移登记后，增量执行 [0014_admin_web_only.sql](migrations/0014_admin_web_only.sql)。仅撤销管理员的旧设备和对应会话，保留历史行、网页会话、会员设备与片源。已在客户端使用管理员的用户须改用大会员。详见 [CT-25](../docs/client-upgrade/android-library/ct25.md)。

## 直播源、影视元数据和网盘配置

- 在「直播源」增加公开 M3U、TXT 列表，也可采集 TVBox 的 `lives`。生成新快照后，在客户端的「账号与设备」刷新网站订阅。没有点播的账号也能只用直播。只填写允许分享的地址，带登录信息、令牌参数或私密请求头的源会被过滤。
- 管理员在「影视元数据」统一设置 TMDB、MDBList、显示语言、代理和评分。所有大会员设备继承管理员设置。会员网页没有该入口，也不能自行覆盖。旧个人设置保留但不再生效。已保存的密钥只显示配置状态。可保留、替换或明确清除密钥，清除后新版 Android 不会改用本机旧密钥。网站只下发配置，客户端按影片匹配结果向服务查询评分。烂番茄评分由 MDBList 提供，个别影片可能缺项。
- TMDB 使用 v3 API Key 或不带 Bearer 前缀的 v4 读取令牌。接口代理和图片代理留空时使用官方地址，也可填写可信 HTTPS 基址，分别可带 `/3` 和 `/t/p`，不带账号、查询参数或片段。地址编码后最多 1024 个字符。修改接口代理时重新输入密钥，因为请求会发给该代理。旧代理地址若含无效主机名或路径，请在后台修正后重新保存。MDBList 只填写其 API Key。
- 仅已绑定的大会员设备能读取已启用服务的密钥。手机、平板和 Windows 接收 TMDB、MDBList 和评分设置。新版 Android TV 请求 `GET /api/v2/me/media-settings/device` 时须带 `X-CloudTV-Media: 2`，重试也须携带。缺少或无法识别该头时，TV 仍只接收 TMDB。两种响应均使用 `schemaVersion: 1`，ETag 分开，旧站可能只返回 TMDB。详见 [OpenAPI](contracts/openapi.json)。
- 需要 `migrations/0009_media_settings.sql` 与独立的 `METADATA_KEY`，值为 32 个随机字节的 Base64。开发环境沿用已忽略的 `.dev.vars`，部署环境使用独立 Secret。不要替换已有密钥或复用目录密钥。记录以账号和修订作为附加认证数据，使用 AES-GCM 加密保存，不进入公开订阅和 settings-v1。既有观影库的 v2 迁移与此表独立。
- 大会员在「系统 → 网盘配置」分别保存或清除当前账号的 11 项凭证。网站已配置的网盘优先使用网站凭证，未配置的网盘仍可在本机授权。本机已有凭证不会上传。登录同一账号的 Android 设备能读取凭证。对第三方 Pan 线路授权前请确认可信，服务方撤销与网站清除相互独立。具体支持范围见 [CT-22](../docs/client-upgrade/android-library/ct22-drives.md)。
- 升级已有 0011 的站点时，备份并核对迁移登记，增量应用 `migrations/0012_drive_settings.sql`。本地 `.dev.vars` 和各部署环境分别新增独立的 `DRIVE_KEY`，值为 32 个随机字节的 Base64。生产通过 `npx wrangler secret put DRIVE_KEY --env production` 交互录入，勿在仓库或日志中留值。请妥善保留密钥，直接更换会导致原记录无法读取。网盘数据使用独立的表和 AES-GCM 密钥，不随片源备份、订阅或通用设置导出。
- 夸克、UC、百度、阿里、115、123 可选「扫码添加」或「扫码替换」。用对应官方 App 扫码并授权，回到网页点击「确认保存」或「确认替换」。三分钟内有效，超时请重新获取。只扫描本人发起的授权码，不要转发。网盘可能将扫码视为一次网页登录。取消网站保存不会撤销网盘端已经批准的登录，如有需要请在网盘端退出。
- 只扫一次选普通 UC。UC TV 是可选的第二次授权。电视使用网站加速时，两项都要在网站用同一 UC 账号授权。UC TV 二维码由 UC 服务返回，网页确认保存后才通过 HTTPS 将授权码、本次设备标识及客户端参数发送至第三方 `api.extscreen.com` 换取令牌。客户端续期也使用该服务。详见 [CT-24](../docs/client-upgrade/android-library/ct24.md)。
- 启用 UC TV 扫码时在已忽略的 `.dev.vars` 或部署环境的 Worker Secrets 设置 `UC_TV_CLIENT_ID` 与 `UC_TV_SIGN_KEY`，使用该环境获授权的 UC TV 应用参数。缺失时可继续手动配置及使用其余六项扫码。无需追加数据库迁移。
- 已有 0012 的站点增量应用 [0013_drive_qr.sql](migrations/0013_drive_qr.sql)。沿用原 `DRIVE_KEY`。临时表使用独立的加密上下文，过期立即失效，原五分钟维护任务清理逾期行。前六种二维码由浏览器本地绘制。详见 [CT-23](../docs/client-upgrade/android-library/ct23-drive-qr.md)。
- `npm test` 验证接口定义与规范化，`npm run test:integration` 验证账号和设备边界，`npm run test:browser` 另测浏览器增改、预览和脱敏。测试使用临时数据。

## 本地工作结构
- contracts：API 草案与不含真实凭据的样本。列入契约不等于某端已经实现，以执行证据为准。
- worker/src：身份（auth）、订阅目录与跟随（subscriptions）、拉取/对账（feeds）、私有不可变快照（publishing）、设备/设置/配对与回执（clients）。
- admin：Vue 控制台。浏览器不持有可读的会话令牌。私有订阅签发链接不要发给第三方。
- migrations：本地/staging/prod 必须分别迁移。不将授权导出的旧库、设备安装 ID 或诊断原文入库到 Git。
- ../docs/cloudtv/03-execution-evidence.md：当前真实证据与不满足的放行条件；本机模拟不得当作真机或上线结果。

### 原生观影同步（独立于 settings-v1）
迁移 `0007_library.sql`，默认关闭。仅设置 `LIBRARY_SYNC_ENABLED=1` 且单独配置 `LIBRARY_PAGE_SECRET` 后开放。操作与验收见 [实施报告](../docs/client-upgrade/web-sync/implementation-report.md)、[客户端协议](../docs/client-upgrade/web-sync/client-integration.md)、[部署/回退](../docs/client-upgrade/web-sync/deployment-guide.md)。
