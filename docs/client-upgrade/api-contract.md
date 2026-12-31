# Web 服务端接口与客户端接入

## CT-145　网站与客户端更新

- 管理员用 `GET` 和 `PATCH /api/v2/admin/updates` 查看和保存完整设置。用 `POST /api/v2/admin/updates/check` 检查已保存的配置。写操作校验当前网页账号、CSRF 及配置修订号。
- 已绑定的大会员设备使用 `GET /api/v2/me/updates`，提交 `build`、`abi`、`os` 和 `channel`。平台以登录设备为准。检查读已验证缓存，无须设备访问 GitHub 查询版本。
- 详见[数据结构、代理与签名](update-contract.md)、[发布流程](client-releases.md)和[验收记录](android-library/ct145.md)。

## CT-141、142　网页账号切换与直播分流

- 网页用当前会话和刷新 Cookie、同源请求及 `X-CSRF-Token` 调用 `POST /api/v2/auth/switch`。首次切换提交 `username`、`password`，切回近期账号只提交其 `id`。后者还需匹配当前浏览器的 HttpOnly 选择凭据。接口拒绝设备登录。
- 成功后浏览器更新两枚会话 Cookie，响应含 `user`、`csrf`、`expiresIn`。保留最近四个其他账号的有效网页会话，切回不顺延其原始到期时间。退出时清除切换记录。账号被停用、改密或会话过期后不能直接切回。
- 网页在会话请求和续期时可用 `X-CloudTV-Account` 标记预期的当前账号。收到 409 `account_changed` 时清空旧页面状态，收到 409 `login_required` 时要求重新输入目标账号的密码。切换不影响本账号的设备和个人网盘。
- 目录沿用原分类。托管和自定义点播列表排除 `live: true`，直播页集中显示这些记录。按分类跟随仍包含同一来源下的点播与直播。采集分别读取 `sites`、`lives`，各自缺失时才回退到 `video` 内的同名字段，显式空数组有效。

## CT-28～36　订阅备用标识与升级索引（2026-12-24）

网站订阅中每个保留的点播项可有 `ctAlternates` 字符串数组。只含该目录中相同播放配置的其他线路编号，形如 `ct_a`。禁止重复、引用自身、与直播或其他站点冲突。字段只用于读取当前账号已有记录，不能作为播放、网盘或设备授权。客户端在本机按该账号过去收到的播放参数再验证。服务器原文和本地筛选结果分开，缓存摘要不上传。旧版订阅和客户端可忽略该字段，不改变设置或观影事件协议。

Android 更新索引独立于账号服务。schema 2 含 platform、channel、versionName、versionCode、minSdk、notes 和 artifacts。artifacts 按 arm64-v8a 或 armeabi-v7a 区分 url、sha256 与字节数 size。发布准备见 [CT-35](android-library/ct28-36.md)。

## CT-27　回收站与去重（2026-12-24）

以下接口仅限管理员网页会话。写入要求同源请求和 CSRF 头。前端对还原和永久删除附上列表中的 `?removedAt=` 毫秒时间戳，避免旧弹窗处理同一 ID 再次移入的记录。失效或冲突后重读回收站。

| 请求 | 行为 |
| --- | --- |
| `GET /api/v2/admin/recycle-bin` | 返回 `items`，按移除时间倒序。含类型、名称、原来源、来源是否可用、标签、备注、开关、优先级和时间，不含播放载荷与会员选择。 |
| `POST /api/v2/admin/recycle-bin/:id/restore` | 传空对象还原到原位置。传 `{"asCustom":true}` 可将采集线路作为自定义线路保留。返回 `id` 和 `kind`。来源已删除时直接还原返回 409。不合规的自定义地址返回 400，保留回收项。 |
| `DELETE /api/v2/admin/recycle-bin/:id` | 永久删除该回收项和关联数据，返回 `{"ok":true}`。 |

采集试算和结果的 `counts.duplicate` 单列相同播放配置的重复项。排除理由新增 `duplicate`。管理目录的 `effective` 与订阅发布使用同一套去重逻辑，见 [CT-27](android-library/ct27.md)。

## CT-26　全站影视元数据（2026-12-24）

沿用 `/api/v2/me/media-settings`。管理接口仅限管理员网页会话，会员访问返回 403。设备端仍须验证大会员身份和设备归属，读取唯一管理员的资料。没有管理员配置时返回默认状态，忽略旧会员资料。网盘接口仍按个人账号独立管理。

新版 Android TV 在每次获取影视资料时携带 `X-CloudTV-Media: 2`，包括 304 后的重试。服务端在响应中添加 `Vary: X-CloudTV-Media`，使用独立的 `media-3-tv2` 缓存标识。未声明或声明未知值的 TV 保持旧版 TMDB 响应，沿用 `media-3`。切换这两种响应时，即使修订号相同也要取回完整数据。旧服务器只返回 TMDB 时，新 TV 仍可使用已有字段。

## CT-25　会话与网盘权限（2026-12-24）

| 请求 | 权限与错误 |
| --- | --- |
| 网页登录 | 管理员和大会员均可登录。管理员操作只接受网页会话，写入需要同源请求和 CSRF 头。 |
| 设备登录 | 所有 `clientKind` 都要求 `role=vip`。密码正确的管理员返回 403 `vip_required`，密码错误或用户禁用返回 401。 |
| 设备访问和续期 | 校验会话、账号状态、设备归属和撤销状态。管理员旧设备返回 401。网页 Cookie 和设备令牌不能跨类型访问或续期。 |
| 网盘配置及扫码 | 网页读写和扫码限大会员自己的会话，管理员无权限。设备只有同一大会员绑定的 Android 手机、平板和电视可读。权限校验在 ETag 比较之前完成。 |

升级说明见 [CT-25](android-library/ct25.md)。

## CT-23、CT-24　Web 网盘扫码（2026-12-24）

`/api/v2/me/drive-settings/qr/` 下的四项操作均为 POST。仅大会员同源 Web 会话，需 CSRF 头，不接受设备令牌。仅允许登录的当前用户操作自己的扫码请求，浏览器会话刷新后仍使用同一个会话族标识。响应禁止缓存。

| 操作 | 请求 | 结果 |
| --- | --- | --- |
| `start` | `drive` 和当前网盘配置的 `revision`。仅 `uc_tv` 须另传 `acceptExchange: true`。 | 返回短期 `id`、毫秒时间戳 `expiresAt` 及二维码。`uc_tv` 返回 `qrImage` 内嵌 PNG，其余返回供本地绘制的 `qr`。同一会话新码取代旧码。 |
| `poll` | `id` | 仅返回 `status`。等待、已扫、授权待保存、过期和取消分别为 `waiting`、`scanned`、`confirmed`、`expired` 和 `cancelled`。间隔三秒串行轮询。 |
| `cancel` | `id` | 返回 `cancelled`，可重复。过期或被替换的请求不会影响当前会话。 |
| `save` | `id` | 仅消费一次处于 `confirmed` 的授权，按开始时的修订写入单盘。返回脱敏的 `DriveSettings`。 |

`uc_tv` 必须经用户明示同意。未配置 UC TV 参数时返回 503 `qr_unconfigured`。`poll` 只暂存一次授权码，不发送到第三方。网页确认 `save` 后先检查账号配置修订，再由服务器通过 HTTPS 发送授权码和本次设备标识到 `api.extscreen.com` 换取令牌。若换取失败则返回 502 `qr_exchange_failed`，原配置保留。正常结果只更新 `uc_tv`，不修改 `uc`。

仅接受 `quark`、`uc`、`uc_tv`、`baidu`、`ali`、`115`、`123`。三分钟内须完成扫码和显式保存。过期或尚未授权的保存返回 410，并发修改返回 409，频率过高返回 429，上游不可用返回 502。已授权但未保存的结果使用独立的加密上下文，仅供本次操作使用。二维码和会话标识不得写日志。

## [CT-24 Go 自托管实现](web-go.md)

自 [CT-45](android-library/ct45.md) 起，Go 版的登录响应 `user` 和 `GET /api/v2/me` 保留 `adminApi: "go-v1"`，新增 `adminCapabilities` 对象。五项布尔值 `recycleBin`、`driveSettings`、`driveQr`、`sharedMetadata`、`adminWebOnly` 分别声明回收站、个人网盘、网盘扫码、全站继承管理员元数据、管理员仅网页登录。Go 管理页仅在相应值为 `true` 时启用该能力，扫码另需网盘设置能力。缺失标志时维持旧 Go 行为。服务端独立校验会话、角色和设备归属。

`/api/v2/`、`/s/{token}/tvbox.json` 与 `/health` 沿用现有路径。外部 HTTPS 入口按 `PUBLIC_ORIGIN` 生成链接并校验浏览器同源。采集在实际拨号时拒绝私网与保留地址。云端绑定、站点密钥和会话不跨实例共享。

## CT-20　追剧片单和排期（2026-12-24）

仅限已绑定的 Android 手机、平板、TV，以设备身份识别账号。路径为 `/api/v2/me/series-schedule`，与现有线路跟随接口分开。复用 `client_settings` 的独立 `series_schedule` 记录，不参与各端设置继承。

- GET 返回 `{revision,items}`，不存在时版本为 0、列表为空。支持 ETag 和 If-None-Match，匹配时返回 304。
- PATCH 使用 `If-Match` 传带双引号的版本以及 `{items}` 整份列表，成功返回新版本和片单。缺条件头返回 428，旧版本返回 412，客户端重取后只合并有待处理操作的条目。未改动的标题采用远端值。同标题并发修改时，以最后通过版本检查的显式操作为准。
- 最多 200 条，名称唯一。每项有 `title` 与 `days`，周一至周日依次为位 1、2、4、8、16、32、64，0 为未定档。可附四位年份 `year`、成对出现的公开站点键 `site` 和视频编号 `vod`。不支持附带播放链接、第三方凭证、已读标记、检查结果或播放进度。

## CT-19　订阅读取（2026-12-22）

切换存储不改变 `GET /api/v2/me/subscription/config` 和订阅链接的响应格式。保留 `X-CloudTV-Revision` 与 `ETag`，匹配 `If-None-Match` 时返回 304。迁移验证需发起不带条件头的完整请求。已发布正文缺失且不能校验恢复时返回 503，不返回部分内容或其他版本。

## CT-18　片源备份（2026-12-22）

| 管理员接口 | 行为 |
| --- | --- |
| `GET /api/v2/admin/backup` | 返回 `cloudtv.catalog` v1，包含导出时间、采集源、线路及标签。最大 4 MiB。只返回片源配置，响应禁止缓存。 |
| `POST /api/v2/admin/backup/import` | 传 `backup`、`mode`，预览返回 `applied: false`、确认用的 `token`、分类 `counts` 和变更 `details`。同一请求加 `confirm` 等于预览令牌后提交，成功返回 `applied: true`。 |

`merge` 跳过已有记录，`update` 同时更新匹配记录，均不删除无关项目。源按 ID 或地址、标签按 ID 或归一化名称、托管线路按所属来源和稳定标识关联。手工线路及影视站支持按播放列表地址或接口配置匹配。错误包含 `invalid_backup`、`backup_too_large`、`backup_conflict`、`backup_changed`。浏览器自行处理加密文件，文件密码不作为 API 参数。详情见 [OpenAPI](../../web/contracts/openapi.json)。

## CT-17　分组采集规则（2026-12-22）

管理员采集详情、创建、编辑、试算共用下列字符串字段。PATCH 和已存来源试算省略字段时沿用原值，空字符串清除。升级数据库需要 `0010_feed_rules.sql`。

| 类别 | 白名单关键词 | 黑名单关键词 | 指定采集的完整名称 |
| --- | --- | --- | --- |
| 点播 | `allowlist` | `denylist` | `includeList` |
| 直播 | `liveAllowlist` | `liveDenylist` | `liveIncludeList` |

多项用逗号、中文逗号、顿号或换行分隔，指定名称内的分隔符和反斜杠用反斜杠转义。试算保留汇总 `counts/kept/excluded`，另返回 `vod` 和 `live` 两组同结构结果。任务记录的 `counts.vod` 与 `counts.live` 各有分组统计。`pinned` 是 `keep` 中命中指定采集的数量。公开订阅格式不变。

## CT-16　管理员采集试算（2026-12-22）

- `POST /api/v2/admin/feeds/preview` 要求 `url`，可填 `allowlist` 和 `denylist`。编辑使用 `POST /api/v2/admin/feeds/{id}/preview`，省略的参数取自已保存来源。试算不保存来源、任务、缓存或线路。
- 两者返回 `counts`、保留名称 `kept` 和排除项 `excluded`。无效入口返回 400，网页或格式错误返回 422，获取失败返回 502，超时返回 504。只报告错误代码和请求编号。响应中不回显上游正文、地址或请求头。

## CT-12、CT-13、CT-22　直播订阅与账号私有设置（2026-12-24）

[OpenAPI](../../web/contracts/openapi.json) 由 `web/scripts/generate_contracts.py` 生成。直播可随订阅分享，影视服务密钥只经账号私有接口到达已绑定设备。

| 操作 | 约定 |
| --- | --- |
| 管理员 `POST /api/v2/admin/custom-lines`、`PATCH /api/v2/admin/custom-lines/{id}` | 请求选用 `site` 或 `live`，可带 `enabled`、`ordinal`。返回 `{id}`。禁止把已有点播记录原地改为直播或反向改型，冲突返回 409。 |
| `GET /api/v2/catalog` | 直播条目标记 `live: true`。采集直播归所属订阅线路，手工直播归自定义线路，沿用分类、跟随、启用与优先级。 |
| `GET /api/v2/me/subscription/config` 和令牌下载 | 直播位于 `lives`，每项含稳定的 `key`、`name` 和 `url`。可带 `epg`、`logo`、`ua`、`referer`、`origin`、`type` 和 `timeout`。上游相对路径按所在订阅解析。只接收 HTTP(S) 播放列表，过滤用户信息、查询串、片段、私密请求头和不可发布字段。 |
| 浏览器 `GET /api/v2/me/media-settings` | 管理员的 Web 会话。返回 `revision`、`updatedAt`、`tmdb`、`mdblist` 与 `ratings`。用 `configured` 表示已保存密钥，响应不回显密钥。 |
| 浏览器 `PATCH /api/v2/me/media-settings` | 管理员同源会话、CSRF 头和当前 `revision`。至少提交一个分组。过期写入返回 409，重读后由用户决定。设置密钥时传 `apiKey`，省略保留，传 null 清除。切换到非空的新 TMDB API 代理并继续用旧密钥时须重新提供密钥。 |
| 设备 `GET /api/v2/me/media-settings/device` | 使用已绑定大会员设备的 Bearer。按账号、设备种类、TV 响应类型和管理员配置修订生成 ETag。支持 `If-None-Match` 与 304。所有响应含 `schemaVersion: 1`、`revision` 和 `tmdb`。Android 手机与平板、iOS 与 iPadOS、Windows 和声明支持完整评分的新 TV 同时获得 `mdblist`、`ratings`。只有启用的服务才下发密钥。 |
| 浏览器 `GET /api/v2/me/drive-settings` | 大会员本人的 Web 会话。返回 `revision`、`updatedAt` 和 `drives`，每项只含布尔值 `configured`。 |
| 浏览器 `PATCH /api/v2/me/drive-settings` | 大会员本人的同源会话、CSRF 头、当前 `revision` 和非空的 `drives` 变更集。传单行凭证字符串保存，传 null 清除，省略保留。首次写入用修订 0。并发冲突返回 409。仅返回更新后的配置状态。 |
| 设备 `GET /api/v2/me/drive-settings/device` | 仅限本人大会员账号的已绑定 Android Bearer，返回 `schemaVersion: 1`、`revision` 和只包含已配置项的 `drives` 字符串映射。支持 `If-None-Match` 和 304。设备无写权限。 |

网盘标识为 `quark`、`uc`、`baidu`、`ali`、`115`、`189`、`139`、`123`、`thunder`、`pikpak`、`uc_tv`。凭证限 10 至 8192 个可打印 ASCII 字符，另按服务校验格式。D1 表 `account_drive_settings` 使用独立的 `DRIVE_KEY` 和账号、修订绑定。浏览器不回显，设备不写入网盘配置文件。清除后保留修订号。

元数据只采用网站配置。写入服务时 `enabled` 要求有效密钥或沿用已保存的密钥，`disabled` 须显式提交 `apiKey: null` 清除。旧 `local` 按未启用读取，既有未启用密钥不会自动启用。TMDB 语言支持 `zh-CN`、`zh-TW`、`en-US`。API 和图片代理接受空值或无用户信息、查询、片段的 HTTPS 地址。评分按 `managed`、`douban`、`tmdb`、`mdblist`、`rotten` 整组提交，`managed` 固定为 true。私有接口使用 HTTPS，仅本地阶段允许回环 HTTP。表或密钥不可用时返回 503，保留用户配置，不自动清空。

> [AL14 新会话交接](android-library/al14-handoff.md)　library v2 已在隔离环境验证，默认关闭。详见 [v2 契约](../../web/contracts/library-v2.json) 和 [Web 实测](android-library/al14-web-verification.md)。

> [AL09 本地网站真实订阅双端联调](android-library/al09-local-sync.md) 记录 0007 迁移、观影同步开启、双向播放、冲突及修复验证。

> CT-03 / AL08　[上游合并、TV 打包修复与双端联调](android-library/integration-2026-12-20.md)。手机 0.7.35 与 TV 0.7.26 安装启动通过。网站下发 type 3 CSP 线路的适配与播放独立验收。

> 2026-12-20　[两端阶段验证与容量复算](android-library/verification.md)。手机测试包已安装启动，TV 全量 Java 编译通过，TV 整包与真实双端联调待验。

> Web 观影 v1 已在本地实现。详见 [接入说明](web-sync/client-integration.md)。AL03 能力推荐间隔改为 90 秒，客户端兼容旧值 60。仅 snapshot 放行签名分页参数，账号会话传递 409 业务详情，settings-v1 仍独立。

依据 web/worker/src、web/contracts 和 web/tests 的静态核对。接口运行行为以 Worker 实现为准。OpenAPI 是目标契约，发布环境及设备实测需要另行验证。

## 通用约定

- HTTPS 请求使用 JSON 对象，写请求发送 Content-Type: application/json（无请求体的操作除外）。服务端限制请求体 262144 字节。错误形如 {"error":"code","requestId":"uuid"}，响应头 X-Request-Id 可用于排查。响应默认 private, no-store。
- 大会员原生登录 POST /api/v2/auth/login，发送 username、password、clientKind、installationId。installationId 为安装实例持久随机标识，clientKind 在安装生命周期保持稳定。手机使用 android_phone，平板使用 android_pad，电视使用 android_tv。响应含 accessToken、refreshToken、expiresIn（900 秒）、user 和 deviceId。凭据存系统安全存储，日志不得记录。网页省略 clientKind，使用 HttpOnly Secure SameSite=Strict Cookie，写操作要求同源 Origin 和 X-CSRF-Token。
- 原生后续请求使用 Authorization: `Bearer <accessToken>`。POST /api/v2/auth/refresh 发送 refreshToken，成功返回新的一对令牌和 expiresIn。刷新令牌单次轮换，复用会撤销整个会话族。并发请求应共享一次刷新，原子保存新令牌。刷新明确返回 401/403 时清除会话并要求重新登录，网络故障保留会话。退出调用 logout 后清理本地令牌。密码修改后重新登录。
- 403 表示权限、设备或 CSRF 不满足。409 表示版本冲突或状态不允许，应重新读取状态再让用户确认。412 表示设置版本过期，应重新获取并合并用户实际修改。428 要求 If-Match。429 采用退避。503 表示尚未发布或服务不可用，保留现有有效数据并重试。错误码以响应 error 为准。
- 所有 /api/v2 下的业务接口需要会话，bootstrap/status、bootstrap、auth/login、auth/refresh 例外。管理员接口另需 admin 角色。用户角色为 admin 或 vip。/s/ 下载令牌仅可下载，不可作为账号凭据。

## 账号与能力

| 方法与路径 | 用途及主要字段 |
| --- | --- |
| GET /health | 健康检查，service、contract |
| GET /api/v2/bootstrap/status | 是否初始化，initialized |
| POST /api/v2/bootstrap | 部署引导管理员，部署密钥 Bearer，username、password；201 或 409 |
| POST /api/v2/auth/login | 登录，见上文 |
| POST /api/v2/auth/switch | 网页切换账号，见 CT-141 |
| POST /api/v2/auth/refresh | 轮换令牌 |
| POST /api/v2/auth/logout | 撤销会话族，返回 ok |
| GET /api/v2/me | id、username、role、kind、deviceId、modeRevision |
| GET /api/v2/me/capabilities | version、managedSubscription、danmu；当前分别为 2、true、false |
| POST /api/v2/me/password | currentPassword、newPassword，返回 requiresLogin |
| GET /api/v2/me/devices | 设备数组，id、kind、last_seen、revoked |
| DELETE /api/v2/me/devices/:id | 撤销本人设备及相关会话、配对 |
| GET /api/v2/admin/users | 管理员读取账号列表 |
| POST /api/v2/admin/users | 创建 vip，username、password、可选 enabled，201 返回 id |
| PATCH /api/v2/admin/users/:id | 修改 vip 的 enabled，失效现有会话 |
| POST /api/v2/admin/users/:id/password | newPassword，重置 vip 密码 |
| DELETE /api/v2/admin/users/:id | 删除 vip，管理员账号不可通过这些接口修改或删除 |

首次创建管理员、新增会员、重置会员密码和本人改密时，新密码长度为 7 至 256 个字符。超出范围返回 HTTP 400 和 `password_policy`。登录与本人改密时验证的当前密码保留既有凭据兼容性。原生客户端没有内置账号。登录接口对登录名做非空校验，安装标识最长 128 字符。

## 托管订阅与目录

| 方法与路径 | 用途及主要字段 |
| --- | --- |
| GET /api/v2/catalog | modeRevision、global、categories、items |
| PUT /api/v2/me/follow | modeRevision、scope（global/category/item）、follow，按范围提供 category、itemId |
| PATCH /api/v2/me/selections | modeRevision、items 数组，每项 category、itemId、enabled，仅已独立项 |
| PATCH /api/v2/me/follow/batch | modeRevision、follow、items（category、itemId）；解除跟随可附 enabled，最多 1000 项 |
| GET /api/v2/me/subscription | target、revision、publishedRevision、dueAt、hasLink |
| POST /api/v2/me/subscription/rotate | 生成新的下载 URL，旧下载令牌失效 |
| POST /api/v2/me/subscription/generate | 主动生成当前快照，返回 target、revision、published |
| GET /api/v2/me/subscription/config | 会话鉴权下载 TVBox JSON，支持 If-None-Match |
| GET /s/:token/tvbox.json | 独立下载令牌鉴权，支持 If-None-Match |

category 为 feeds、subscription_lines、custom_lines、sites。目录项目包含 id、name、category、feedId、tags、following、enabled、effective。跟随管理员时不保存独立标记，解除跟随冻结当时值。订阅子线路须同时满足自身和父 feed 启用。全局及分类统计含 following、total、mode，分类另含 newItemsFollow。使用 modeRevision 进行乐观并发控制，冲突重新获取目录。写入后发布可能延迟，检查 publishedRevision。

下载成功响应包含 ETag 和 X-CloudTV-Revision，304 无正文。先完成鉴权，再使用对应账号的 ETag。JSON 包含 sites、lives 和 parses。点播与直播可以分别为空，parses 目前为空。每个条目带稳定 key（ct_ 加线路 ID）。空 sites 只清理托管点播，保留 lives 中的直播。两者都空才清除当前账号的托管目录。历史手工数据独立保存。503 pending 时保留上次有效托管快照。删除目录项目时旧快照可能被禁用，等待新版本。

## CT-22 扫码登录、局域网关联与节目页推送

客户端登录和扫码批准限有效大会员。局域网跨账号配对及推送不授予对方网盘、个人设置或账号权限。网盘迁移 `0012_drive_settings.sql`、`0013_drive_qr.sql` 与电视互联迁移分开按完整文件名登记。CT-23 写入调度调整不改变接口或新增迁移。

[同网免填网站](android-library/ct37.md)只新增端到端握手，网站接口沿用下表。TV 在当前私有 IPv4 地址临时监听，展示 `cloudtv://login?host=<IP>&port=<端口>&fp=<SHA-256>&nonce=<随机值>`。手机校验目标及 TLS 证书指纹后用长度前缀帧发送 `login.start`，载荷限 nonce、当前会话 HTTPS 站点 server。TV 单次接收，向该站申请登录码，返回 `login.ready`，载荷限 qr，内容同下表异网码。两帧均为版本 1、序号字符串 1。手机严格核对本站和登录代次后提交授权，电视独立兑换。局域网码 180 秒有效，刷新或离开销毁，扫码前不向网站轮询。此过程不创建遥控配对，手机会话、密码及 TV 兑换秘密不经过局域网握手。

路径均相对 `/api/v2`，服务端依赖 [0012](../../web/migrations/0012_tv_login.sql) 和 [0013](../../web/migrations/0013_lan_pairs.sql)。除 start、exchange 外需要当前设备会话。

| 方法与路径 | 约定 |
| --- | --- |
| POST /auth/tv/start | TV 提交 installationId，返回 ticket、secret、expiresAt。有效 180 秒，二者分别为独立的 64 位十六进制串。异网二维码及同网应答仅含 `cloudtv://login?server=<编码后的 HTTPS 站点>&ticket=<ticket>` |
| POST /auth/tv/approve | 已登录本站的手机或平板提交 ticket，成功返回 ok。扫码端只向已登录网站发送请求 |
| POST /auth/tv/exchange | TV 提交 ticket 和 secret，等待时 202，成功时 200 和独立 TV 登录会话，失效时 410。并发只允许一次兑换，兑换时重新核验授权设备和会话 |
| POST /lan-pair-tickets | TV 提交已确认的局域网 clientId，返回 code、tvId、expiresAt。120 秒内单次使用，由本地加密连接的 cloud.pair 命令交给该手机 |
| POST /lan-pairs | 手机提交 tvId 和 code，允许同站跨账号，成功返回 tvId 和 active 状态。相同 LAN 身份换绑时清除原关系及待领消息 |
| GET /lan-pairs | 手机得到 pairId、tvId，电视得到 pairId、clientId、mobileId |
| DELETE /lan-pairs/:clientId | TV 撤销该设备的云授权及在途关联码。手机调用 DELETE /pairs/:id 解除云配对 |
| POST /pushes | 手机发送 messageId、targetDeviceId、page，要求当前设备有有效 LAN 关联。只允许 vod 节目页 |

page 包含 kind、lineId（去掉 ct_）、vodId、title、positionMs，groupId 与 episodeId 要么一起提供，要么一起省略。messageId 与 lineId 限 1～128 个 ASCII 字母数字、下划线或连字符。vodId 最多 512 字符，其余文本最多 200 字符，进度为 0～2147483647 毫秒。禁止额外字段和远程控制指令。

每台电视跨配对只保留最新节目页，24 小时有效。重复提交同一 messageId 不重新排队。新页替换已领取或排队的旧页时，将其置为 replaced 并作废租约。沿用下方 claim、renew、release、ack 与状态查询，打开页面回 opened，不能据此认定已播放。旧版直接接播仍限同账号，队列混合时优先领取节目页。TV 首次连通和手动点击时领取，登录弹窗兑换与已有消息续租都不会触发新领取。

## 旧版设备配对与直接接播

| 方法与路径 | 用途及主要字段 |
| --- | --- |
| POST /api/v2/pair-tickets | TV 创建 code、expiresAt，票据有效 120 秒 |
| POST /api/v2/pairs | 手机或平板提交 code，返回 id、status |
| GET /api/v2/pairs | 当前设备可见配对，id、status、mobile_id、tv_id |
| POST /api/v2/pairs/:id/confirm | TV 发送 accept 布尔值，返回 accepted |
| DELETE /api/v2/pairs/:id | 任一配对设备解除配对 |
| POST /api/v2/pushes | 手机或平板发送 messageId、targetDeviceId、publishedRevision、lineId、vodId、groupId、episodeId、positionMs |
| POST /api/v2/pushes/claim | TV 领取消息，message 为 null 或含消息内容、expiresAt、lease |
| POST /api/v2/pushes/:id/ack | lease、status（played/opened/rejected/failed） |
| POST /api/v2/pushes/:id/release | lease，返回 queued |
| POST /api/v2/pushes/:id/renew | lease，延长领取租约 |
| GET /api/v2/pushes/:id | id、status、finished_at |

旧 pair-tickets 仅同账号可用，TV 确认后才激活。标识符最长 128 字符，限制为字母数字、空格和 _ . ( ) -。positionMs、publishedRevision 为非负安全整数。每个配对最多 20 个待处理消息，直接接播消息有效 5 分钟，领取租约 30 秒。messageId 重试须保持负载一致。TV 依据当前托管版本和本地可用线路核对后播放，使用 lease 确认，过期返回 409 stale_lease。直接接播状态可为 queued、claimed、played、rejected、failed、expired。

## 设置

| 方法与路径 | 用途及主要字段 |
| --- | --- |
| POST /api/v2/me/settings/bootstrap | 原生设备发送 fields 或直接发送设置对象，初始化当前 kind |
| GET /api/v2/me/settings/:kind | 返回设置元信息、fields 和 ETag；网页只返回元信息 |
| PATCH /api/v2/me/settings/:kind | If-Match: "revision"，发送 fields 或设置对象，返回新 revision、fields 和 ETag |

portable 字段及范围见 web/contracts/settings-v1.json。playbackSpeed、resume、skipIntroSeconds、skipOutroSeconds、subtitleScale、danmuEnabled、danmuSize、danmuOpacity、danmuArea、danmuBlockedWords、theme 可跨类型继承。videoEngine、hardwareDecode、HDR 按类型独立，remoteNavigation 仅 TV，gestures 仅手机和平板。首次初始化从账号首个设备类型继承便携设置，已存在的类型记录保持不变。未知字段与越界值返回 400。个人凭据、路径、历史、收藏、私密空间、原始订阅和设备 ID 不进入设置同步。能力接口当前声明 danmu=false，设置字段存在不代表弹幕服务已开放。

## 管理端路由索引

| 方法与路径 | 用途 |
| --- | --- |
| GET /api/v2/admin/feeds | 源列表 |
| POST /api/v2/admin/feeds | 新建源，name、url、allowlist、denylist、enabled |
| GET /api/v2/admin/feeds/:id | 读取源配置及解密 URL |
| PATCH /api/v2/admin/feeds/:id | 更新源并排队刷新 |
| DELETE /api/v2/admin/feeds/:id | 删除源 |
| POST /api/v2/admin/feeds/:id/preview | 预览 url、allowlist、denylist 筛选结果 |
| POST /api/v2/admin/feeds/:id/refresh | 排队刷新，202 返回 runId |
| GET /api/v2/admin/runs | 最近 100 条运行记录 |
| GET /api/v2/admin/runs/:id | 单次运行记录 |
| GET /api/v2/admin/sites | 站点列表 |
| POST /api/v2/admin/sites | 新建，site、enabled、ordinal、metadata |
| PATCH /api/v2/admin/sites/:id | 更新站点 |
| DELETE /api/v2/admin/sites/:id | 删除站点 |
| POST /api/v2/admin/sites/import | sites 数组最多 25，dryRun 默认 true |
| POST /api/v2/admin/sites/delete-batch | ids 数组最多 1000 |
| GET /api/v2/admin/custom-lines | 自定义线路列表 |
| POST /api/v2/admin/custom-lines | 新建自定义线路，site、enabled、ordinal |
| PATCH /api/v2/admin/custom-lines/:id | 更新自定义线路 |
| DELETE /api/v2/admin/custom-lines/:id | 将自定义点播或直播线路移入回收站 |
| PATCH /api/v2/admin/defaults | items 含 category、itemId、enabled，修改默认值 |
| PATCH /api/v2/admin/catalog/batch | category、ids，及 enabled、priority、remark、tags 中至少一项 |
| GET /api/v2/admin/tags | 标签列表 |
| POST /api/v2/admin/tags | name，201 返回 id |
| PATCH /api/v2/admin/tags/:id | name |
| DELETE /api/v2/admin/tags/:id | 删除标签 |
| PUT /api/v2/admin/lines/:id/tags | tagIds 替换线路标签 |
| POST /api/v2/admin/lines/tags/batch | lineIds、tagIds、operation（add/remove） |

站点支持 type 0、1、3、4，需有效 name、api，部分 type 3 可使用 csp_ 标识及 jar。导入按 type、api、jar 去重。源刷新为异步任务，返回 runId 后查询运行记录。管理端包含敏感配置，应避免将其写入日志。GET /、GET /assets/* 用于网页静态资源。

## 契约差异与验证

- OpenAPI 目标包含 52 个路径、65 个 HTTP 操作。运行路由另有 POST /api/v2/pushes/:id/renew，静态资源 GET / 和 GET /assets/*。OpenAPI 不描述静态资源。
- 设置 bootstrap 的 fields 包装与直接对象均被实现接受。GET 设置在网页会话下省略 fields；PATCH 返回字段集合可能与 GET 不完全相同。客户端依照响应 ETag 或 revision 更新本地版本。
- capabilities 返回 danmu=false，设置契约仍含弹幕偏好。当前客户端不得据设置存在推断服务可用。
- OpenAPI 中 priority 上限为 9999，Worker 的 revision 校验只限制非负安全整数。客户端遵守较窄范围。
- session 中存在认证边界风险。Cookie 写请求的 CSRF 检查应按实际认证方式触发。列为服务端待核对和回归项，未在生产环境测试。
- 测试参考 web/tests/worker.integration.mjs、domain.test.mjs、feed-url.test.mjs、browser-session.test.mjs、account-controls.mjs、catalog-controls.mjs。Android 真机端到端验证需单独执行。

本地验证已运行 npm test（7 项通过）、npm run typecheck（通过）、node tests/worker.integration.mjs（95 项通过）。集成测试使用 Miniflare 和合成身份，另跑 npm run test:browser 共 105 项通过，含上述 95 项。未覆盖真实 Android 设备。

### 2026-12-19：Android CT-01/02/04/08/09 对接

两个 Android 客户端分别实现现有接口，不改 Worker 和数据库。会话续期使用轮换 token，客户端协调同一代次的并发请求；设备取消不发撤销请求，响应不明先重查。配置返回 304 必须能匹配本地有效正文；版本可回退，不以“大于旧版本”判断有效。403 禁止再显示当前资源，429 遵循 Retry-After，503 的 pending 不冒充空目录。偏好 412 后重读当前服务器状态并逐字段合并，不支持的字段透传、不补默认。验证命令、证据和未验项见[分端实施与实测交付报告](android-delivery-2026-12-19.md)；隔离 Worker 测试不是生产或物理设备验收。

### W01 接入边界 · 2026-12-19

开发中。复用 `web/worker/src/auth.ts` 的设备会话，三个 library 端点额外要求显式 Bearer；Web Cookie 及管理员代管均不获权限。保留订阅、设置、站点启停和优先级；无新增页面、全局搜索控制或客户端修改。基线已核对在 0006；本批尚未验收，不启用线上能力。验证目标：`npm run test:integration` 的权限、撤销、隔离矩阵。

### W02 存储与事务 · 2026-12-19

已实现增量迁移 `0007_library.sql`，不改旧迁移。使用按账号分区的实体表与可索引的判别类型，等价表达六类变化；外键处理账号删除，状态、自然键、置顶位、事务守卫及有界清理分别落库。空读不建行。验证：计划本地 SQLite 0006→0007、D1 集成及迁移重入，无线上操作。

### W03 原生协议 · 2026-12-19

已接入三个观影路由、能力开关、/me 的原生专属 revision。`library/{model,service,routes}.ts` 对分页用独立 HMAC 密钥，给端侧回执、游标与明确的冲突原因；未配置默认关闭。当分页期间变更时，用同一 H 完页再从 H 补拉，不宣称时间点快照。暂未部署，等待实际绑定回归。

### W04 冲突与回收 · 2026-12-19

`library/plan.ts` 实现 15 种业务操作；精确实体基线、设备水位、意图版本及范围清空水位防止离线覆盖。来源仅可绑定有效线路，合并强制确认且检查两边版本，使用集合批量事务。`maintenance.ts` 每轮最多清 100 条到期回执、100 条墓碑并处理一个孤立主体；客户端真实冲突及生产额度尚未验证。

### W05 本地验收启动 · 2026-12-19

本地 Miniflare/D1 升级含旧账号留存，第一轮主集成 24 项分组检查通过；补测合并/双方基线/影版冲突/配额与同批竞争亦通过。已核对 OpenAPI 原有接口无丢失，补记既有的续租路由。`web/tests/library-*` 使用独立临时夹具，模拟与真实客户端明确区分。容量测试和全量回归尚在进行。

### W05 完工复核 · 2026-12-19

W01–W05 Web 端本地验收：3 个原生路由、15 种操作、从 0006 升级及数据库故障回滚已测。9 个单元/契约组、95 项旧接口、25 项新标记检查及独立 race 套件、105 项（含原 95）Edge 回归、10 户 30 端容量、两种构建检查和仓库三项守卫均通过。正常模型全站每天 21,436 次请求、411,463 行读、24,443 行写。WS-T11、线上的 CPU/计费/真实终端联调未验，未部署。复跑命令、部署前置及可复现证据详见 web-sync/verification-report.md 和 cloudflare-capacity-report.md。


AL14 S0：保留 cloudtv@b251c282 的现有工作树；v1 Worker/D1 25 项、并发组和两端 Native Java wire 基线通过。原包与差异清单保存在 android-library/al14-evidence/s0-baseline.json。个人应用待办未读取。v2 尚未放行，生产不变。


### AL14 · S1 / S5 服务端首轮（2026-12-21）
见 [阶段记录](android-library/al14-web-verification.md)。v1 25 项、v2 7+9 组通过；10 账号/30 会话本地实测、场景账单推算另列。Web 身份 v2 默认关闭；8 小时短剧压力超内部预算，未放行灰度。手机/平板/TV 均未据此标记完成。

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
AL14 本地应用映射：仅原站详情核实过的分类型 TMDB/豆瓣写入 profile.idProvenance；模糊补图命中不作已核实 ID。观察期不得发起云绑定，核实后与真实事件合批，记录来源旧修订；手工确认被服务端接受后才清本机排除。接口没有新增正式路径。测试 Worker 只在回环合成环境提供脱敏证据视图。 参见 docs/client-upgrade/android-library/al14-execution-report.md。

AL14 更新：实际站点元数据才标 origin；自动争议仍走原 source.review＋来源修订。自动恢复只限制客户端，未新增正式 HTTP 路径。27 项脚本通过不代表原生播放清单通过。参见 docs/client-upgrade/android-library/al14-execution-report.md。


### AL14 原生来源确认与撤销 / 容量副本复核
v2：客户端「其他版本」先写已存在主体的稳定 edition，再用回执后的最新版次绑定或更新来源；不可因网络重放复制影片。选取当前来源/版次时以有效绑定为准，碰到多个结果须人工选择。不增加 Web 路由、不改 v1。服务端 source.map/split 的正反例以 Worker 隔离测试为准，不能替代端侧全部交互路由验证。


### AL14 已落盘切集事件合批（候选复验）
不新增接口；Android 有确切三项时按 complete→history.update→progress.update 顺序用一个 v2 batchId/deviceSeq 和既有源修订。发送前复核三条原始待办，回执只清理仍匹配的 stamp；400/409 无回执不丢任何条，按旧顺序分别核对，远端接管不被该批覆盖。


### AL14 双端设置请求根因与容量复验
不改任何服务端路由、数据字段或身份认证。手机和 TV 的设置监听只受对应本地可同步字段驱动；已投影的相同值不会导致重复 GET。schema v2、设备水位、三方合并与只读回滚保持既有契约。


### AL14 自然完播重复与分库演练
手机/平板共用及 TV 两端，已完成同一集的尾段回调不重复发送完成事件。仅同一播放会话、同一来源与修订、相同时长、位置前进，且不是主动拖动或重播时折叠。近尾暂停、换源、重播、接管或修订变化保留各自原有冲突规则；Web 接口和幂等回执不变。


### AL14 / 精确清除选中的版本与单集
旧原生队列查找和提交 `progress.clear` 均写死 main。两端现按用户确认时的账号水位、主体、剪辑版和规范集定位；不一致、不明或已争议的来源保留数据并要求重选。有效的 library-only 记录须与本账号投影的主体一致。全站数据库与正式用户数据没有做清除。协议不变。 每端生产选择判定 11 例；本地 Worker/D1 用两个设备类型会话写入同一主体同一集：主版 37,000 ms、另类剪辑 82,000 ms，仅清另类剪辑再重放，主版仍 37,000 ms，两个来源都保留。见 `al14-evidence/history-clear-{target,worker}.json`。这是本地测试账户结果，暂无真实终端点选删除的证据，不要在真实 8787 上验证删除。

### AL14-S3 / 日期范围例外和旧回归分账
source.mapping.exceptions.from 在 date 范围以原站日期为首 8 位；d 是常见规范目标前缀，不是强制上游前缀。此次是双原生与现有 Worker 对齐，未更改 Web 契约、迁移和既有数据。
