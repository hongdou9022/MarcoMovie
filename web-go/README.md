# CloudTV 数据站 · Go 自托管版

单个 Go 进程提供管理台、HTTP API、订阅发布和后台任务。管理台直接使用 [web/admin](../web/admin)，数据库使用 [web/migrations](../web/migrations) 的 0001～0015 共 17 份。运行时只需要容器和一个可写数据卷，无需 Cloudflare、Node.js 或外置数据库。

## 合并后的兼容范围

Go 旧库沿用原 13 份迁移的顺序和校验值，再补网盘设置、网盘扫码和 0014、0015。编号重复的 0012 和 0013 以完整文件名区分。升级前请备份数据卷，保留全部迁移原件。

管理员仅登录网页并配置全站影视元数据。大会员可登录客户端，在网页管理自己的网盘。管理台按 Go 返回的 `adminCapabilities` 显示网盘、扫码与回收站，继续兼容未声明这些能力的旧版 Go。

手动移除自定义线路、直播或采集刷新移除的托管线路可从回收站还原。删除整个采集源时，其当前线路会永久删除，已有归档仍可还原为自定义线路。订阅按个人开关和优先级选择相同播放配置的首个可用项。已执行 0015 的旧 Go 站首次升级时会重新发布旧快照，并撤销原管理员设备会话，保留网页会话。

## 从源码启动

在仓库根目录使用 Docker Compose v2 执行以下命令。

```sh
docker compose -f web-go/compose.yaml up -d --build --wait
docker compose -f web-go/compose.yaml exec -T cloudtv /cloudtv bootstrap-secret
```

打开 [本机管理台](http://localhost:8080/)，把第二条命令的输出粘贴到「部署密钥」，设置唯一管理员的用户名和密码。部署密钥只用于首次建号，登录用刚设置的密码。不要把密钥发给他人或存入日志。通过 [健康检查](http://localhost:8080/health) 确认进程和数据库可用。

停止用 `docker compose -f web-go/compose.yaml stop`。更新前备份，再执行第一条启动命令。保持项目名和数据卷不变。普通重建会沿用数据，**不要对有数据的站点执行 `down -v`**。

单独构建镜像时，在仓库根目录执行 `docker build -f web-go/Dockerfile -t cloudtv-web-go:local .`。使用 Dockerfile 专属白名单排除本地数据库、导出文件和密钥。镜像仅包含 Linux 程序、CA、打包后的 Vue 页面和 SQL，默认以 UID/GID 65532 运行。

## 从离线包启动

解压 Linux amd64 离线包，在解压目录执行以下命令。离线配置只使用本地镜像。

```sh
docker image load -i cloudtv-web-go-linux-amd64.tar
docker compose up -d --wait
docker compose exec -T cloudtv /cloudtv bootstrap-secret
```

## 对外访问和设置

Compose 默认只绑定回环地址。若在 NAS 或服务器上运行，可先在本机执行 `ssh -L 8080:127.0.0.1:8080 用户名@服务器`，然后访问本机管理台。给手机或电视使用时，在服务器上配置 HTTPS 反向代理，把站点根路径转发到 `127.0.0.1:8080`，保留 Host，允许至少 6 MiB 请求体，并将 `PUBLIC_ORIGIN` 设为实际公网 HTTPS 源。HTTPS 由代理终止。浏览器使用 Secure、HttpOnly、SameSite=Strict Cookie，普通局域网 HTTP 地址不适合登录。

在 Compose 文件旁创建本机 `.env`，按需修改下表中的配置，然后重新执行 `up -d`。请勿提交该文件。

| 配置 | 默认值 | 用途 |
| --- | --- | --- |
| `BIND_ADDRESS` / `PORT` | `127.0.0.1` / `8080` | 宿主机监听地址和端口 |
| `PUBLIC_ORIGIN` | 空 | 例 `https://tv.example.invalid`。用于浏览器同源校验、生成订阅链接和传输检查。无子路径，包含非标准端口。留空时使用实际连接协议和 Host，不采信外部转发头。 |
| `LIBRARY_SYNC_ENABLED` | `1` | 启用原生设备观影同步 |
| `LIBRARY_IDENTITY_ENABLED` | `0` | 观影身份 v2 默认关闭。仅 `1` 对白名单开放，`paused` 暂停已升级账号写入。 |
| `LIBRARY_IDENTITY_ACCOUNTS` | 空 | 以逗号分隔的账号 ID，升级前先备份 |
| `UC_TV_CLIENT_ID` / `UC_TV_SIGN_KEY` | 空 | 可选的 UC TV 扫码参数。需向 Go 进程注入，默认 Compose 未传入。缺少参数时该扫码入口返回 `qr_unconfigured`，仍可手动填写。 |

登录限流使用连接来源 IP。通过同一代理访问的用户共享该 IP 的限额。远程使用请在代理侧配置访问控制。外部采集只允许公网 HTTP/HTTPS，域名解析、跳转和子订阅都会检查地址，拒绝私网、回环和保留地址。没有给外部来源执行脚本的权限。

## 数据、兼容范围与备份

- 单实例使用 SQLite WAL。首次启动生成 `/data/cloudtv.sqlite` 和 `/data/secrets.json`，分别存业务数据和五个独立密钥。可在首次运行容器时显式注入 `BOOTSTRAP_SECRET`、`LIBRARY_PAGE_SECRET`（至少 32 字符）、`CATALOG_KEY`、`METADATA_KEY`、`DRIVE_KEY`（各 32 个随机字节的 Base64）。默认 Compose 自动生成。旧版四密钥文件升级时只补网盘密钥。若库内已有网盘配置或扫码记录，须恢复原网盘密钥。已有数据库缺密钥文件、传入密钥不一致、已有迁移摘要变化或未知数据库会阻止启动。
- 整站备份先停止服务，再备份整个数据卷，含 SQLite 辅助文件和密钥。将备份加密保管。恢复到独立空卷，保留文件权限，确认登录、目录和订阅后再切流量。不要让多个实例共写一个卷。
- 原 Worker 站可在「系统 → 数据导入导出」导出片源配置，再到 Go 站预览并确认导入。支持加密备份。**该流程不迁移会员、设备、会话、观影数据或影视服务密钥。** 不要把 D1、Wrangler 或 R2 数据目录直接挂到 Go 站。
- 账号、设备、扫码登录、配对、节目推送、追剧排期、设置、元数据、目录跟随、直播、采集、标签、分享链接、备份和观影同步沿用现有 [API](../docs/client-upgrade/api-contract.md)。没有启用站端弹幕服务。页面和迁移共用源码，后端业务规则独立维护，修改 Worker 后需复跑契约测试。
- 每天北京时间零点排队采集并清理旧快照，每 5 分钟维护观影及设备数据。待处理采集和发布任务存入 SQLite，重启继续。采集失败间隔 30 秒重试，首次加 3 次重试后记录为 `dead`。停机期间错过的零点采集可在管理台手动刷新。

## 开发与验证

本机使用 Go 1.23.2 或更高版本，前端和测试建议 Node.js 24。进入 `web/` 后执行 `npm ci`、`npm run build:admin`，再进入 `web-go/` 执行以下命令。

```sh
go test -count=1 ./...
go vet ./...
go mod verify
node integration.mjs --browser
go run .
```

本机模式默认监听 `127.0.0.1:8080`，另开终端在同目录执行 `go run . bootstrap-secret`。可用 `LISTEN_ADDR`、`DATA_DIR`、`ADMIN_DIR`、`MIGRATIONS_DIR` 指定路径和地址。默认数据目录为 `web-go/data`。

`node integration.mjs` 复用原 Web 的 10 组集成断言，在临时目录以 Go 测试程序替换 Miniflare，SQLite 实际执行原 SQL，外部来源和网盘授权由测试夹具响应。每组都会核对 Go 测试服务的响应标记。`--browser` 额外调用 Edge。原测试输出中的 D1、Queue 等名称沿用原测试描述，Go 版测的是本地实现。Go 将回执检查和写入放入同一事务，重叠回执测试在事务前调度竞争提交，另有原生并发测试。

构建镜像后可在此目录运行 `node docker-smoke.mjs`。脚本创建随机项目名、临时卷和回环端口，验证容器重启和待发布任务，最后清理该测试项目。没有 Docker 时可用 `node docker-smoke.mjs --local` 在临时目录编译 Go 程序，复用相同的 HTTP 和重启断言。该模式不验证容器和镜像。详见 [CT-45 验证记录](../docs/client-upgrade/android-library/ct45.md)。
