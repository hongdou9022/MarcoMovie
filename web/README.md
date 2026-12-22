# CloudTV 数据站
独立的账户与订阅数据服务；不播放视频、不代理任意网址。仅用自己有权使用的来源。原有 WebDAV、局域网与本地内容不是依赖项。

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
4. `npm test`、`npm run test:integration`、`npm run test:browser`（默认用本机 Edge，可设 CLOUDTV_BROWSER_CHANNEL），`npm run test:media`。后端集成用新的 Miniflare D1/R2/DO/Queue、浏览器自动化用临时配置，不会访问实际用户账号。
5. `npm run preflight` 只构建并做 dry-run。此仓库不携带实际云账号、域名、存储桶 ID 或真实上游。不要直接 deploy 占位配置。

## 直播源和影视元数据

- 在「直播源」增加公开 M3U、TXT 列表，也可采集 TVBox 的 `lives`。生成新快照后，在客户端的「账号与设备」刷新网站订阅。没有点播的账号也能只用直播。只填写允许分享的地址，带登录信息、令牌参数或私密请求头的源会被过滤。
- 在「影视元数据」管理自己账号的 TMDB、MDBList、显示语言、代理和评分。已保存的密钥只显示配置状态。修改 TMDB API 代理时重新输入密钥，因为请求将发给该代理。切回「跟随本机」会清除该服务的网站密钥。已绑定 TV 只接收 TMDB。详见[接口说明](../docs/client-upgrade/api-contract.md)。
- 需要 `migrations/0009_media_settings.sql` 与独立的 `METADATA_KEY`，值为 32 个随机字节的 Base64。开发环境沿用已忽略的 `.dev.vars`，部署环境使用独立 Secret。不要替换已有密钥或复用目录密钥。记录以账号和修订作为附加认证数据，使用 AES-GCM 加密保存，不进入公开订阅和 settings-v1。既有观影库的 v2 迁移与此表独立。
- `npm test` 验证接口定义与规范化，`npm run test:integration` 验证账号和设备边界，`npm run test:browser` 另测浏览器增改、预览和脱敏。测试使用临时数据。

## 本地工作结构
- contracts：API 草案与不含真实凭据的样本。列入契约不等于某端已经实现，以执行证据为准。
- worker/src：身份（auth）、订阅目录与跟随（subscriptions）、拉取/对账（feeds）、私有不可变快照（publishing）、设备/设置/配对与回执（clients）。
- admin：Vue 控制台。浏览器不持有可读的会话令牌。私有订阅签发链接不要发给第三方。
- migrations：本地/staging/prod 必须分别迁移。不将授权导出的旧库、设备安装 ID 或诊断原文入库到 Git。
- ../docs/cloudtv/03-execution-evidence.md：当前真实证据与不满足的放行条件；本机模拟不得当作真机或上线结果。

### 原生观影同步（独立于 settings-v1）
迁移 `0007_library.sql`，默认关闭。仅设置 `LIBRARY_SYNC_ENABLED=1` 且单独配置 `LIBRARY_PAGE_SECRET` 后开放。操作与验收见 [实施报告](../docs/client-upgrade/web-sync/implementation-report.md)、[客户端协议](../docs/client-upgrade/web-sync/client-integration.md)、[部署/回退](../docs/client-upgrade/web-sync/deployment-guide.md)。
