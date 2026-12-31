# CloudTV 数据站 · Go 自托管版

单个 Go 进程提供管理台、HTTP API、订阅发布和后台任务。管理台直接使用 [web/admin](../web/admin)，数据库使用 [web/migrations](../web/migrations) 的 0001～0016 共 18 份。运行时只需要容器和一个可写数据卷，无需 Cloudflare、Node.js 或外置数据库。

## 合并后的兼容范围

Go 旧库沿用原 13 份迁移的顺序和校验值，再补网盘设置、网盘扫码和 0014、0015、0016。编号重复的 0012 和 0013 以完整文件名区分。升级前请备份数据卷，保留全部迁移原件。

管理员仅登录网页并配置全站影视元数据。大会员可登录客户端，在网页管理自己的网盘。管理台按 Go 返回的 `adminCapabilities` 显示网盘、扫码与回收站，继续兼容未声明这些能力的旧版 Go。

手动移除自定义线路、直播或采集刷新移除的托管线路可从回收站还原。删除整个采集源时，其当前线路会永久删除，已有归档仍可还原为自定义线路。订阅按个人开关和优先级选择相同播放配置的首个可用项。已执行 0015 的旧 Go 站首次升级时会重新发布旧快照，并撤销原管理员设备会话，保留网页会话。

## 客户端更新配置

启动时会补齐 `0016_client_updates.sql`。管理员打开「系统 → 更新配置」，填写公开 GitHub 仓库后可手动检查。自动提示默认关闭。启用后独立的后台任务每 5 分钟检查一次是否到期，实际抓取间隔可设 1～24 小时。无需配置 R2、签名密钥或 GitHub 令牌。发布需要 CloudTV 签名清单，见[发布操作](../docs/client-upgrade/client-releases.md)和[接口约定](../docs/client-upgrade/update-contract.md)。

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

以下命令会操作现有站点。只验证升级流程时，使用[跨版本隔离演练](#跨版本隔离演练)。实际运维示例要求本地 Docker Engine、Compose v2 和 POSIX shell。命令从仓库根目录执行，沿用现有项目名和环境。若原来用了 `-p`，把相同参数加到 `station` 函数中。若指定了 `--env-file`，两个函数都要带上原配置文件路径。数据卷备份包含全部密钥，请选加密存储上的私有目录，避免经日志或文本管道传输。以下示例使用同一终端保留变量。

**停机前**记录当前镜像和实际卷名。下列命令使用本版支持 `CLOUDTV_IMAGE` 的 Compose 文件。若现有站点使用历史文件，先核实相同项目名能查到正在运行的原容器。保留原镜像及原配置。先构建用于读写 tar 的辅助镜像，使用 Dockerfile 的 Node 构建阶段。正式镜像没有 shell。

```sh
set -eu
umask 077
station() { docker compose -f web-go/compose.yaml "$@"; }
id=$(station ps -q cloudtv)
test -n "$id"
volume=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}' "$id")
test -n "$volume"
docker volume inspect "$volume" >/dev/null
old_id=$(docker inspect -f '{{.Image}}' "$id")
stamp=$(date -u +%Y%m%d%H%M%S)-$(od -An -N 8 -tx1 /dev/urandom | tr -d ' ')
previous=cloudtv-before:$stamp
helper=cloudtv-volume:$stamp
for tag in "$previous" "$helper"; do
  taken=$(docker image ls -aq --filter "reference=$tag")
  test -z "$taken"
done
docker image tag "$old_id" "$previous"
docker build --target ui -f web-go/Dockerfile -t "$helper" .
helper_id=$(docker image inspect -f '{{.Id}}' "$helper")
```

**冷备份**先停止写入。将 `BACKUP_DIR` 设为已准备好的备份目录绝对路径。保存原项目名、配置、原镜像标识和卷名，密钥和归档一起按私密数据保管。

```sh
backup="${BACKUP_DIR:?}/cloudtv-$stamp.tar"
test ! -e "$backup"
station stop cloudtv
test "$(docker inspect -f '{{.State.Status}}:{{.State.ExitCode}}' "$id")" = exited:0
docker run --rm --pull never --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$volume,dst=/data,readonly" --entrypoint tar "$helper_id" \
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
target="${restore}_data"
test "$target" != "$volume"
label="label=com.docker.compose.project=$restore"
used=$(docker container ls -aq --filter "$label")
nets=$(docker network ls -q --filter "$label")
vols=$(docker volume ls -q --filter "name=$target")
test -z "$used$nets$vols"
test "$(docker image inspect -f '{{.Id}}' "$previous")" = "$old_id"
recovery create --no-build --pull never cloudtv
restore_id=$(recovery ps -aq cloudtv)
test "$(docker inspect -f '{{.Image}}' "$restore_id")" = "$old_id"
test "$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}' "$restore_id")" = "$target"
test "$(docker volume inspect -f '{{index .Labels "com.docker.compose.project"}}' "$target")" = "$restore"
docker run --rm --pull never -i --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$target,dst=/data" --entrypoint sh "$helper_id" \
  -ec 'test -z "$(ls -A /data)"; tar -C /data --no-same-owner --same-permissions -xf -' < "$backup"
docker run --rm --pull never -i --read-only --network none --cap-drop ALL --user 65532:65532 \
  --mount "type=volume,src=$target,dst=/data,readonly" --entrypoint tar "$helper_id" \
  -C /data -df - < "$backup"
```

**升级**用 `station up -d --build --wait` 更新原站。核对 `station exec -T cloudtv /cloudtv healthcheck`、原有登录、设备设置、订阅修订和回收站。迁移报错时保留原始文件，按完整文件名核对 SQL，勿手改摘要。库中已有网盘数据但缺少网盘密钥时，须恢复原密钥。

**回滚**先 `station stop cloudtv` 并保留升级后的卷，再用 `docker start "$restore_id"` 启动已核对镜像 ID 和恢复卷的旧容器。确认 `docker inspect -f '{{.State.Health.Status}}' "$restore_id"` 返回 `healthy`，用 `recovery port cloudtv 8080` 核对回环映射，按原有 `PUBLIC_ORIGIN` 核对同源访问后再切换入口。回滚到备份时刻会缺少此后的新写入。不要直接让旧版进程打开升级后的库。再次升级前应停止恢复站点，为回滚后的新写入另做整卷冷备，在独立卷上复验，再决定切换。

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

第一条检查隔离规则，有 Docker Compose CLI 时还会离线校验默认配置和临时项目。第二条使用本机 Go 和已构建的管理台。第三条需要本机 Linux 容器引擎、Compose 和 BuildKit。Compose 与 Buildx 插件须能在空的 Docker CLI 配置下使用。脚本构建独立应用镜像和辅助镜像，创建随机项目、临时命名卷、随机回环端口，退出时只清理本轮项目、卷和镜像标签。拒绝 TCP、SSH 和远端命名管道，不读取站点 `.env`。两种模式都用合成数据做新装、停止备份、旧库升级、重启、回滚到独立副本和再次升级。旧数据来自 0013、0015 的 SQL 夹具，未运行历史二进制。实测范围见 [CT-73](../docs/client-upgrade/android-library/ct73.md)、[CT-57](../docs/client-upgrade/android-library/ct57.md) 和 [CT-45](../docs/client-upgrade/android-library/ct45.md)。

### 跨版本隔离演练

在包含历史提交的完整 Git 仓库里进入 `web-go/`。两种模式都需要 Git、Node.js 24 和宿主机 `tar`。临时目录要有足够空间放构建输入、合成站点和备份。关闭 Node 的环境代理。命令不接收站点、卷名、标签或端口参数。

| 命令 | 前提与结果 |
| --- | --- |
| `node --test docker-harness.test.mjs docker-rollback.test.mjs` | 规则、模拟 Docker 响应、故障清理及快照检查。没有 Compose CLI 时仅跳过 Compose 配置用例。 |
| `node docker-rollback.mjs --local` | Go 工具链、可用的 Go 模块以及两个锁文件对应的 npm 缓存。分别离线安装前端依赖并跳过安装脚本，构建两版页面和 Go 程序，使用三个临时目录。 |
| `node docker-rollback.mjs` | 本机 Linux 容器引擎、Docker CLI、默认 BuildKit 构建器和系统可发现的 Buildx。需有两版 Dockerfile 所需的基础镜像、依赖下载条件或可复用构建缓存。直接使用 Docker CLI，无需 Compose。 |

脚本从 Git 对象导出 `13972d389edfdf54521ce4effa2019d2b550a772` 和当前 `HEAD` 的白名单输入，分别使用各自的 Dockerfile、管理台和 SQL。先提交要验证的构建输入，未跟踪文件不会进入镜像。旧版来自仓库源码重建，不能据此确认任何已发布镜像的内容。

容器路径只接受本机套接字或本机 Docker 命名管道，使用临时 CLI 配置、随机回环端口和引擎分配的新卷。依据 BuildKit 的 `--metadata-file` 构建元数据与引擎返回的完整 ID、提交和本轮标签核对镜像。运行时禁止拉取，根只读，以 UID/GID 65532 写入 `/data`。辅助容器断网，备份时卷只读。新版要求新卷为 0700。旧镜像初始化的测试空卷若为 0755，核对属主后由该 UID 收紧到 0700。已有部署的卷权限不随镜像更新改变。

1. 旧程序经 HTTP 创建合成管理员与会员，保存设备设置、加密元数据、两条等价线路和分享订阅。停机后归档整个卷。
2. 将冷备解到第一个空副本，启动前比对所有文件摘要。新版迁移 13 → 17，原四项密钥保持，补第五项。验证登录、旧会话、管理员设备撤销、订阅去重及重启后模拟网盘配置。
3. 保留已升级卷。将同一份冷备恢复到另一个空卷，用第一次的旧镜像 ID 启动并重新登录，核对原两条线路和全部旧快照，再切换到新版。两次升级都在同一容器 ID 上停启复测，最后核对原卷与第一次升级卷未变化。

回滚脚本正常结束或报错时清理本轮容器、卷和无标签镜像。收到中断信号后会在可退出的检查点进入清理。若宿主断电或强制终止，用输出中 `Docker scope` 后的完整 `io.cloudtv.ct65.run=…` 设置 `scope`，只在原本机引擎逐项列出残留。

```sh
test -n "${scope:?}"
docker container ls -a --no-trunc --filter "label=$scope"
docker volume ls --filter "label=$scope"
docker image ls -a --no-trunc --filter "label=$scope"
```

逐一核对完整 ID、本轮标签、卷挂载与镜像引用，仅按容器、卷、无标签镜像的顺序处理确认属于本轮的残留。归属不明时保留，不运行全局清理。结果与边界见 [CT-65](../docs/client-upgrade/android-library/ct65.md)。

### 在独立引擎复测完整构建

选择本机专用的空 Linux 引擎，确认默认构建器指向该引擎。不要在运行站点的项目上做演练。以下命令从干净仓库的 `web-go/` 执行。若要证明冷构建，请使用新引擎，保留已有引擎的镜像和构建缓存。两个入口使用临时 Docker CLI 配置，不继承个人登录。

```sh
set -eu
git merge-base --is-ancestor 13972d389edfdf54521ce4effa2019d2b550a772 HEAD
git rev-parse HEAD
docker version --format '{{.Server.Os}} {{.Server.Version}}'
docker compose version
docker buildx version
node --test docker-harness.test.mjs docker-rollback.test.mjs
node docker-rollback.mjs
node docker-smoke.mjs
```

- 两版均使用 `node:24-bookworm-slim`、`golang:1.26-bookworm`。构建需能取得基础镜像、npm 锁定包和 Go 模块。可用 `docker image load` 预载已核验来源、平台与摘要的官方镜像。预载基础镜像后仍需执行依赖安装、管理台打包、Go 测试、编译及最终层组装。分别记录基础镜像来源、构建缓存复用情况和脚本输出的镜像 ID。基础镜像标签会变化。
- 先跑回滚脚本，核对旧版、新版、辅助镜像的提交和完整 ID 以及最后的清理结果。再跑 Compose，核对新装、0013 和 0015 两组升级与独立恢复。每次 `docker compose restart` 都须保留容器 ID 并更新启动时间，`up --force-recreate` 须更换容器 ID。两种操作都须沿用本轮镜像与数据卷。
- Compose 输出的 `Compose scope` 是随机前缀。异常退出后，以该前缀核对 `-fresh`、`-upgrade-0013`、`-restore-0013`、`-upgrade-0015`、`-restore-0015` 五个项目的容器、网络和 `_data` 卷。应用标签为前缀加 `:smoke`，项目标签应属于首个项目。辅助标签为前缀加 `:ui`，镜像的 `io.cloudtv.smoke.run` 应等于前缀。核对完整 ID 和归属，出现变更时保留并调查。脚本不清理基础镜像和构建缓存。
