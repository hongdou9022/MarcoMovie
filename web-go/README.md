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

停止用 `docker compose -f web-go/compose.yaml stop`。更新前按下文[备份并预演恢复](#源码部署的升级与回滚)，再执行第一条启动命令。保持项目名和数据卷不变。普通重建会沿用数据，**不要对有数据的站点执行 `down -v`**。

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
| `CLOUDTV_IMAGE` | `cloudtv-web-go:local` | 源码 Compose 的本地镜像标签。并行验证或保留前一版本时分别指定独立标签。 |
| `PUBLIC_ORIGIN` | 空 | 例 `https://tv.example.invalid`。用于浏览器同源校验、生成订阅链接和传输检查。无子路径，包含非标准端口。留空时使用实际连接协议和 Host，不采信外部转发头。 |
| `LIBRARY_SYNC_ENABLED` | `1` | 启用原生设备观影同步 |
| `LIBRARY_IDENTITY_ENABLED` | `0` | 观影身份 v2 默认关闭。仅 `1` 对白名单开放，`paused` 暂停已升级账号写入。 |
| `LIBRARY_IDENTITY_ACCOUNTS` | 空 | 以逗号分隔的账号 ID，升级前先备份 |
| `UC_TV_CLIENT_ID` / `UC_TV_SIGN_KEY` | 空 | 可选的 UC TV 扫码参数。源码 Compose 从环境或 `.env` 注入，缺省留空。缺少参数时该扫码入口返回 `qr_unconfigured`，仍可手动填写。 |

登录限流使用连接来源 IP。通过同一代理访问的用户共享该 IP 的限额。远程使用请在代理侧配置访问控制。外部采集只允许公网 HTTP/HTTPS，域名解析、跳转和子订阅都会检查地址，拒绝私网、回环和保留地址。没有给外部来源执行脚本的权限。

## 数据、兼容范围与备份

- 单实例使用 SQLite WAL。首次启动生成 `/data/cloudtv.sqlite` 和 `/data/secrets.json`，分别存业务数据和五个独立密钥。可在首次运行容器时显式注入 `BOOTSTRAP_SECRET`、`LIBRARY_PAGE_SECRET`（至少 32 字符）、`CATALOG_KEY`、`METADATA_KEY`、`DRIVE_KEY`（各 32 个随机字节的 Base64）。默认 Compose 自动生成。旧版四密钥文件升级时只补网盘密钥。若库内已有网盘配置或扫码记录，须恢复原网盘密钥。已有数据库缺密钥文件、传入密钥不一致、已有迁移摘要变化或未知数据库会阻止启动。
- 整站备份先停止服务，再备份整个数据卷，含 SQLite 辅助文件和密钥。将备份加密保管。恢复到独立空卷，保留文件权限，确认登录、目录和订阅后再切流量。不要让多个实例共写一个卷。
- 原 Worker 站可在「系统 → 数据导入导出」导出片源配置，再到 Go 站预览并确认导入。支持加密备份。**该流程不迁移会员、设备、会话、观影数据或影视服务密钥。** 不要把 D1、Wrangler 或 R2 数据目录直接挂到 Go 站。
- 账号、设备、扫码登录、配对、节目推送、追剧排期、设置、元数据、目录跟随、直播、采集、标签、分享链接、备份和观影同步沿用现有 [API](../docs/client-upgrade/api-contract.md)。没有启用站端弹幕服务。页面和迁移共用源码，后端业务规则独立维护，修改 Worker 后需复跑契约测试。
- 每天北京时间零点排队采集并清理旧快照，每 5 分钟维护观影及设备数据。待处理采集和发布任务存入 SQLite，重启继续。采集失败间隔 30 秒重试，首次加 3 次重试后记录为 `dead`。停机期间错过的零点采集可在管理台手动刷新。

## 源码部署的升级与回滚

以下为本地 Docker Engine、Compose v2 和 POSIX shell 操作示例。命令从仓库根目录执行，沿用现有项目名和环境。若原来用了 `-p`，把相同参数加到 `station` 函数中。若指定了 `--env-file`，两个函数都要带上原配置文件路径。数据卷备份包含全部密钥，请选加密存储上的私有目录，避免经日志或文本管道传输。以下示例使用同一终端保留变量。

**停机前**记录当前镜像和实际卷名。先构建用于读写 tar 的辅助镜像，使用 Dockerfile 的 Node 构建阶段。正式镜像没有 shell。

```sh
set -eu
umask 077
station() { docker compose -f web-go/compose.yaml "$@"; }
id=$(station ps -q cloudtv)
test -n "$id"
volume=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}' "$id")
test -n "$volume"
docker volume inspect "$volume" >/dev/null
stamp=$(date -u +%Y%m%d%H%M%S)
previous=cloudtv-before:$stamp
helper=cloudtv-volume:$stamp
docker image tag "$(docker inspect -f '{{.Image}}' "$id")" "$previous"
docker build --target ui -f web-go/Dockerfile -t "$helper" .
```

**冷备份**先停止写入。将 `BACKUP_DIR` 设为已准备好的备份目录绝对路径。保存原项目名、配置、原镜像标识和卷名，密钥和归档一起按私密数据保管。

```sh
backup="${BACKUP_DIR:?}/cloudtv-$stamp.tar"
test ! -e "$backup"
station stop cloudtv
docker run --rm --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$volume,dst=/data,readonly" --entrypoint tar "$helper" \
  -C /data -cf - . > "$backup"
tar -tf "$backup" ./secrets.json ./cloudtv.sqlite
```

**恢复预演**新建独立项目并用原镜像初始化空卷。解包后先核对文件，保留原卷。辅助容器只接触指定的恢复卷。下面只创建容器，未启动站点。

```sh
restore=cloudtv-restore-$stamp
recovery() {
  CLOUDTV_IMAGE="$previous" PORT=0 BIND_ADDRESS=127.0.0.1 \
    docker compose -p "$restore" -f web-go/compose.yaml "$@"
}
recovery create --no-build --pull never cloudtv
target="${restore}_data"
test "$target" != "$volume"
docker volume inspect "$target" >/dev/null
docker run --rm -i --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$target,dst=/data" --entrypoint sh "$helper" \
  -ec 'test -z "$(ls -A /data)"; tar -C /data --no-same-owner --same-permissions -xf -' < "$backup"
docker run --rm -i --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$target,dst=/data,readonly" --entrypoint tar "$helper" \
  -C /data -df - < "$backup"
```

**升级**用 `station up -d --build --wait` 更新原站。核对 `station exec -T cloudtv /cloudtv healthcheck`、原有登录、设备设置、订阅修订和回收站。迁移报错时保留原始文件，按完整文件名核对 SQL，勿手改摘要。库中已有网盘数据但缺少网盘密钥时，须恢复原密钥。

**回滚**先 `station stop cloudtv` 并保留升级后的卷，再用 `recovery up -d --no-build --pull never --wait` 启动已恢复的旧镜像和旧卷副本。用 `recovery port cloudtv 8080` 核对回环映射，按原有 `PUBLIC_ORIGIN` 核对同源访问后再切换入口。回滚到备份时刻会缺少此后的新写入。不要直接让旧版进程打开升级后的库。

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

部署回归使用 Node.js 24 和宿主机 `tar`。在 `web-go/` 运行以下命令。

```sh
node --test docker-harness.test.mjs
node docker-smoke.mjs --local
node docker-smoke.mjs
```

第一条检查隔离规则，有 Docker Compose CLI 时还会离线校验默认配置和临时项目。第二条使用本机 Go 和已构建的管理台。第三条需要本机 Linux 容器引擎、Compose v2 和 BuildKit，会构建独立应用镜像和辅助镜像，创建随机项目、临时命名卷、随机回环端口，退出时只清理本轮项目和镜像标签。拒绝 TCP、SSH 和远端命名管道，不读取站点 `.env`。两种模式都用合成数据做新装、停止备份、旧库升级、重启、回滚到独立副本和再次升级。旧数据来自 0013、0015 的 SQL 夹具，未运行历史二进制。实测范围见 [CT-57](../docs/client-upgrade/android-library/ct57.md) 和 [CT-45](../docs/client-upgrade/android-library/ct45.md)。
