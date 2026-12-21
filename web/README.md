# CloudTV 数据站
独立的账户与订阅数据服务；不播放视频、不代理任意网址。仅用自己有权使用的来源。原有 WebDAV、局域网与本地内容不是依赖项。

## 本机开发
需要 Node ≥22.12、npm、Python 与 FFmpeg；Android 解码器验证另外需要 Java 21 及各工程的测试依赖。在此目录中：
1. `npm ci`：安装锁文件对应的依赖。
2. 配置仅本机的 `.dev.vars`（已忽略）：`BOOTSTRAP_SECRET` 为独立随机字符串（至少 32 字符），`CATALOG_KEY` 为 32 个随机字节的 Base64。不要重用实际生产密钥、不要贴到日志。采集来源无需预设域名，支持 HTTP 和 HTTPS，可使用域名、IPv4 或方括号包裹的 IPv6，端口范围为 1–65535。子订阅和每次跳转同样校验地址。部署时应在网络出口阻止访问内网地址。采集线路和全局插件地址保留原协议。
3. `npm run migrate` 后 `npm run dev`。前往本机控制台；新空库通过一次性引导 API 创建首个管理员，之后不能重复执行。仅在本地开发界面使用回环地址；客户端正式登录必须 HTTPS。
4. `npm test`、`npm run test:integration`、`npm run test:browser`（默认用本机 Edge，可设 CLOUDTV_BROWSER_CHANNEL），`npm run test:media`。后端集成用新的 Miniflare D1/R2/DO/Queue、浏览器自动化用临时配置，不会访问实际用户账号。
5. `npm run preflight` 只构建并做 dry-run。此仓库不携带实际云账号、域名、存储桶 ID 或真实上游。不要直接 deploy 占位配置。

## 本地工作结构
- contracts：API 草案与不含真实凭据的样本。列入契约不等于某端已经实现，以执行证据为准。
- worker/src：身份（auth）、订阅目录与跟随（subscriptions）、拉取/对账（feeds）、私有不可变快照（publishing）、设备/设置/配对与回执（clients）。
- admin：Vue 控制台。浏览器不持有可读的会话令牌。私有订阅签发链接不要发给第三方。
- migrations：本地/staging/prod 必须分别迁移。不将授权导出的旧库、设备安装 ID 或诊断原文入库到 Git。
- ../docs/cloudtv/03-execution-evidence.md：当前真实证据与不满足的放行条件；本机模拟不得当作真机或上线结果。

### 原生观影同步（独立于 settings-v1）
迁移 `0007_library.sql`，默认关闭。仅设置 `LIBRARY_SYNC_ENABLED=1` 且单独配置 `LIBRARY_PAGE_SECRET` 后开放。操作与验收见 [实施报告](../docs/client-upgrade/web-sync/implementation-report.md)、[客户端协议](../docs/client-upgrade/web-sync/client-integration.md)、[部署/回退](../docs/client-upgrade/web-sync/deployment-guide.md)。
