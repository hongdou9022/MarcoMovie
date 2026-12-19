# Web 服务端接口与客户端接入

> [W03 目标契约](web-sync/protocol.md) 计划新增 /api/v2/me/library/ 下的 state、sync、snapshot，扩展 me 和 capabilities。当前尚未实现，不得按已上线接口调用。settings-v1 继续排除观影数据。

依据 web/worker/src、web/contracts 和 web/tests 的静态核对。接口运行行为以 Worker 实现为准。OpenAPI 是目标契约，发布环境及设备实测需要另行验证。

## 通用约定

- HTTPS 请求使用 JSON 对象，写请求发送 Content-Type: application/json（无请求体的操作除外）。服务端限制请求体 262144 字节。错误形如 {"error":"code","requestId":"uuid"}，响应头 X-Request-Id 可用于排查。响应默认 private, no-store。
- 原生登录 POST /api/v2/auth/login，发送 username、password、clientKind、installationId。installationId 为安装实例持久随机标识，clientKind 在安装生命周期保持稳定。手机使用 android_phone，平板使用 android_pad，电视使用 android_tv。响应含 accessToken、refreshToken、expiresIn（900 秒）、user 和 deviceId。凭据存系统安全存储，日志不得记录。网页省略 clientKind，使用 HttpOnly Secure SameSite=Strict Cookie，写操作要求同源 Origin 和 X-CSRF-Token。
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

密码新建和重设长度 12 至 256。原生客户端没有内置账号。登录接口对登录名做非空校验，安装标识最长 128 字符。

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

下载成功响应包含 ETag 和 X-CloudTV-Revision，304 无正文。先完成鉴权，再使用对应账号的 ETag。JSON 包含 sites、lives、parses；当前后两项为空数组。每个站点带稳定 key（ct_ 加线路 ID）。合法空 sites 表示清除该账号托管条目，手动导入数据独立保存。503 pending 时保留上次有效托管快照。删除目录项目时旧快照可能被禁用，等待新版本。

## 设备配对与推送

| 方法与路径 | 用途及主要字段 |
| --- | --- |
| POST /api/v2/pair-tickets | TV 创建 code、expiresAt，票据有效 120 秒 |
| POST /api/v2/pairs | 手机或平板提交 code，返回 id、status |
| GET /api/v2/pairs | 当前设备可见配对，id、status、mobile_id、tv_id |
| POST /api/v2/pairs/:id/confirm | TV 发送 accept 布尔值，返回 accepted |
| DELETE /api/v2/pairs/:id | 任一配对设备解除配对 |
| POST /api/v2/pushes | 手机或平板发送 messageId、targetDeviceId、publishedRevision、lineId、vodId、groupId、episodeId、positionMs |
| POST /api/v2/pushes/claim | TV 领取消息，message 为 null 或含消息内容、expiresAt、lease |
| POST /api/v2/pushes/:id/ack | lease、status（played/rejected/failed） |
| POST /api/v2/pushes/:id/release | lease，返回 queued |
| POST /api/v2/pushes/:id/renew | lease，延长领取租约 |
| GET /api/v2/pushes/:id | id、status、finished_at |

仅同账号设备可配对，TV 确认后才激活。标识符最长 128 字符，限制为字母数字、空格和 _ . ( ) -。positionMs、publishedRevision 为非负安全整数。每个配对最多 20 个待处理消息，消息有效 5 分钟，领取租约 30 秒。messageId 重试须保持负载一致。TV 依据当前托管版本和本地可用线路核对后播放，使用 lease 确认，过期返回 409 stale_lease。状态可为 queued、claimed、played、rejected、failed、expired。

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
| DELETE /api/v2/admin/custom-lines/:id | 删除自定义线路 |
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
