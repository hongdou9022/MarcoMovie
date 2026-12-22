# Web 功能审查与客户端验收边界

> 下文为此前基线。[观影库 Web 本地交付](web-sync/implementation-report.md) 已完成，双端接入中，预发布和线上用量待验证。

本文件依据当前工作区的 Web 源码、契约、测试及既有验收记录整理。服务端实际路由优先于 OpenAPI 草案。本文只描述本地实现，尚未证明部署环境与真实设备通过。

## 页面与服务行为

| 页面 | 已实现动作 | 客户端含义与验收边界 |
| --- | --- | --- |
| 登录与初始化 | 首次部署使用安装密钥创建唯一管理员；正常页面只登录。管理员新增、重置密码、删除大会员。用户可修改本人密码。 | 原生登录携带 clientKind、installationId，保存各自会话并处理过期、撤销和刷新令牌轮换。安装密钥仅用于部署，客户端不提供注册入口。改密后重新登录。 |
| 影视站 | 新建、编辑、启停、排序、标签、备注；粘贴 TVBox JSON 按 1–25 项预览导入，确认后跳过重复与无效项。支持所选批量更新和删除。 | Web 可发布 type 0、1、3、4。安卓托管引擎目前仅接入支持的 0、1 和符合条件的 HTTP T4。站点 key 由服务端生成。批量导入与普通本地导入仍为不同操作。 |
| 采集来源 | 管理员维护 HTTP/HTTPS 地址和点播、直播两组规则，支持分类试算、一键指定采集、立即更新、查看任务结果。来源地址加密保存，编辑详情需管理员权限。 | 客户端接收结果线路，无须读取来源地址、来源凭据或直接抓取父订阅。通过下发校验后，指定完整名称优先于黑白名单。其余按黑名单优先、空白名单不限处理，名称匹配采用 NFKC 和大小写归一。 |
| 托管线路 | 采集结果内容只读，可调整启用、优先级、标签与备注。立即更新进入队列，任务记录显示增删改、失败或重试。 | 同一来源内身份与名称和排序分离，刷新应保留稳定 lineId。父来源关闭时子线路不下发，重新开启后保留子线路自身选择。采集失败不得清空上次成功结果。 |
| 自定义线路 | 管理员独立维护站点，不依赖采集任务。支持启停、排序与批量管理。 | 自定义线路与托管线路各自保留身份，客户端按已发布顺序接收。 |
| 订阅预览 | 展示已发布线路、分类、来源、类型、API 与原始 JSON，区分等待发布和已发布。 | 已保存配置可能尚未发布。读取配置处理 503 pending、ETag 和 304。已发布空 sites 可以是纯直播配置。仅当 lives 同时为空才清空本账号托管目录。 |
| 设备与设置 | 查看及撤销设备、只读查看各类型设置档案、修改本人密码；会员可调整全局沿用。 | 设备撤销后会话失效。设置按客户端类型保存，首个类型为根档案，首次创建其他类型时复制便携字段，并使用本类型专有设置。 |
| 用户管理、任务记录 | 仅管理员可管理会员和查看采集与发布任务。 | 普通客户端无需管理入口。任务提交与实际完成分开判断。 |

页面依据为 web/admin/src/app.js。对应实现见 web/worker/src/auth.ts、subscriptions.ts、feeds.ts、publishing.ts、clients.ts，以及 web/worker/src/domain.mjs。

## 客户端同步与权限

- 登录后请求 /api/v2/me/capabilities，当前返回 version 2、managedSubscription true、danmu false。弹幕偏好字段存在，Web 未提供可用弹幕发现能力；不能将设置字段视作已上线弹幕服务。
- 使用账号会话获取 /api/v2/me/subscription 与 /api/v2/me/subscription/config。普通客户端下载使用 Bearer；旧式 /s/:token/tvbox.json 下载链接与账号凭据分离。管理后台不再显示复制链接入口。
- 管理员控制默认值。会员可按 global、category、item 沿用或独立设置，解除沿用时冻结当时启用值。批量操作仅作用于明确选中的条目，携带 modeRevision；409 后重新读取并让用户核对。分类默认影响新增条目。
- 四类为 feeds、subscription_lines、custom_lines、sites。CT-12 之后点播和直播分别在 sites 和 lives 中发布，parses 仍为空。排序由服务端按父来源、线路优先级等确定。管理员备注和标签不作为播放所需数据。
- 配置变更通过异步发布，默认约 10 秒合并窗口。revision 和 publishedRevision 用于辨识待发布状态。删除会提高最低有效版本，旧快照不可继续提供。个人快照尚未生成时可能回退默认快照，应验收最终收敛与删除保护。
- 缓存必须按账号隔离，换号和退出清除当前会话及托管视图。网络失败保留已有数据，不能把错误当作空集合。手工、本地、WebDAV 等原有内容不随托管同步覆盖。

## 设置与接播

- settings-v1.json 定义便携字段 playbackSpeed、resume、skipIntroSeconds、skipOutroSeconds、subtitleScale、danmuEnabled、danmuSize、danmuOpacity、danmuArea、danmuBlockedWords、theme。范围和默认值以契约文件为准。
- videoEngine、hardwareDecode、HDR 按同类设备保存，remoteNavigation 仅 TV，gestures 仅手机和平板。bootstrap 后 PATCH 设置需携带读取响应的 If-Match；缺失返回 428，版本冲突返回 412。重新读取并处理冲突。凭据、路径、历史、收藏、私密空间及原始订阅列在 localOnly。
- Web 页面不提供配对和接播操作。clients.ts 提供 TV 生成两分钟票据、移动端提交、TV 确认、配对列表和解绑。限同一账号。移动端提交消息仅包含标识、集数定位与 positionMs 等规定字段；TV claim 获得 30 秒租约，可续租、释放或确认 played/rejected/failed。消息有效期 5 分钟，单配对最多 20 个待处理消息。应验证拒绝接播不打断当前播放、重复消息和过期租约。

## 采集与运维限制

- 采集支持子订阅与跳转，每次请求重新校验地址；限制 3 层深度、16 个访问地址、24 次请求、总计 1 MiB、10 秒和 5000 条结果。源站 304 可复用加密缓存并按新规则重筛。敏感字段、不合规地址会被过滤或拒绝。部署网络出口仍需限制内网访问。
- 北京时间每日零点触发采集，其他定时任务每五分钟补偿 outbox 并清理过期数据。任务队列有重试和死信配置。手动更新采集源与生成已入库快照是两种独立行为。
- wrangler.jsonc 的环境绑定为占位值。真实预发布需独立资源、密钥、迁移和备份。唯一管理员迁移遇历史多管理员会失败，需要所有者处理。正式部署、真实跨零点及灰度回退尚无本轮证据。

## 验收证据与限制

- 既有 docs/cloudtv/10-web-implementation.md 记录本地 npm test 5/5、test:browser 99/99，涵盖角色、批量操作、长列表、采集、登录轮换与密码操作。docs/cloudtv/03-execution-evidence.md 记录容量和模拟测试。本轮重跑 npm test 7/7、npm run test:browser 105/105，覆盖 95 项 Worker 检查及 10 项 Edge 检查。容量测试沿用历史证据。
- web/tests/worker.integration.mjs 覆盖 Worker、D1、R2、Queue、DO 的合成数据流程。web/tests/domain.test.mjs、feed-url.test.mjs、browser-session.test.mjs 覆盖独立规则及浏览器会话。客户端需各自验证真实登录、首帧、续播、弱网、跨账号隔离、设置冲突、手机至 TV 接播和遥控操作。
- 本地测试、FFmpeg 解码或另一端测试不能代替本端真实应用验收。客户端实现进度以各端独立测试记录为准。

### Web 观影同步交付 · 2026-12-19

三条原生接口与两个已有响应扩展，Web 后台不增加观影数据访问入口，旧站点启停/优先级/发布语义未改。 [实施及验收](web-sync/implementation-report.md)。
