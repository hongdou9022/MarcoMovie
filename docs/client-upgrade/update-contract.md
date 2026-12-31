# CT-145 GitHub 更新接口

更新配置在「系统」下，仅网站管理员可见。旧网站不支持此能力时用 404 表示，客户端显式区分「网站不支持」和「网站已关闭」。浏览器沿用站点 Cookie、CSRF 和当前账号校验。设备调用沿用大会员 Bearer。所有 JSON 为 UTF-8，时间为 Unix 毫秒。

## 网站

`GET /api/v2/admin/updates`、`PATCH /api/v2/admin/updates` 和 `POST /api/v2/admin/updates/check` 返回相同形状。PATCH 提交完整 settings 对象，check 只提交 `{"revision":0}`，使用已保存配置。保存不访问网络。版本冲突返回 409 conflict，非法输入 400 invalid_settings。手动检查可在关闭提示时使用，并发检查复用或返回 409 check_running。检查失败正常返回结果，在 status 标记失败。定时检查在启用后每 1～24 小时执行，默认 6 小时。

```json
{
  "settings":{"revision":0,"provider":"github","repository":"hongdou9022/MarcoMovie","enabled":false,"allowPreview":false,"intervalHours":6,"proxies":[{"url":"https://gh-proxy.org/","enabled":true},{"url":"https://ghfast.top/","enabled":true}]},
  "status":{"state":"never","lastAttempt":0,"lastSuccess":0,"nextCheck":0,"expiresAt":0,"cached":false},
  "releases":[{"platform":"android-tv","channel":"stable","versionName":"0.7.28","build":140,"minOS":23,"abis":["arm64-v8a","armeabi-v7a"]}]
}
```

- `state` 为 never、checking、ready、empty、rate_limited、unavailable、invalid_manifest、expired。未发布时 releases 为空，错误仅显示分类。cached 表示本次检查失败但仍有可用清单。网站无需上传或保存 APK。
- repository 接受 owner/repo、HTTPS github.com 仓库、.git 或 /releases，规范成 owner/repo，大小写不敏感。只从固定 `https://raw.githubusercontent.com/{owner}/{repo}/cloudtv/updates/index.json` 取发布流程生成的清单，无重定向，使用 ETag。404 且本仓库无清单时为 empty。有缓存后临时失败或 404 保留同仓库上次已验证且未过期的清单。显式撤回由更新的签名清单移除对应条目表达。换仓库清空缓存和 ETag。不得回退 serial，或给同一平台的同一构建号替换不同文件。
- proxies 可空，最多 6 条。顺序即下载优先级。规范成 HTTPS 域名加可选路径，总长最多 240。仅公开 ASCII DNS 域名，不允许 IP、私有地址、账号、端口、查询、片段、编码或跳转路径。限制各路径段为字母数字及点、下划线、短横线、波浪号且非 . 和 ..。末尾补 /。不含 GitHub 直连，客户端最后追加原始地址。服务端不向代理发请求。

## 设备

`GET /api/v2/me/updates?build=139&abi=armeabi-v7a&os=24&channel=stable`。四项必填。build 为已安装整数版本号，os 为 Android SDK / Windows 主版本 / iOS 主版本，正整数。abi 使用正在运行的包架构。channel 可为 stable 或 preview。按设备种类映射平台，android_phone、android_pad → android-mobile，android_tv → android-tv，windows → windows，ios_phone、ios_pad → ios。仅 preview 请求且 allowPreview 打开时才允许预览，取所有符合条件者中最高构建号，平手优先正式版。无匹配分别返回 `{"state":"disabled"}`、`empty`、`unavailable`、`incompatible` 或 `current`。可升级时返回下列字段。

```json
{"state":"available","repository":"hongdou9022/MarcoMovie","channel":"stable","proxies":["https://gh-proxy.org/","https://ghfast.top/"],"manifest":{"schema":1,"payload":"BASE64","signature":"BASE64"}}
```

manifest 为完整的 GitHub 签名清单，最长 65536 字节。网站不得改写 payload。标准有填充的 Base64，签名是对 payload 经 Base64 解码后的原始 UTF-8 字节做 SHA256withRSA（RSASSA-PKCS1-v1_5，RSA 3072 位，指数 65537）。公钥在构建中固定，不能由网站或下载地址指定。验签后解码示例如下。

```json
{
 "schema":1,"repository":"hongdou9022/MarcoMovie","serial":1,"issuedAt":1800000000000,"expiresAt":1831536000000,
 "releases":[
  {"platform":"android-tv","channel":"stable","versionName":"0.7.28","build":140,"minOS":23,"notes":"更新说明","artifacts":{"armeabi-v7a":{"size":63000000,"sha256":"64位小写十六进制","url":"https://github.com/hongdou9022/MarcoMovie/releases/download/cloudtv-android-tv-v0.7.28/MarcoMovie-0.7.28-android-tv-armeabi-v7a.apk"}}}
 ]
}
```

- 设备独立验证签名、schema、repository、时效（issuedAt 允许最多 5 分钟未来偏移，expiresAt 必须晚于当前且不超过 issuedAt 后 366 天），在 releases 内按本机平台及响应 channel 唯一查找，不接受越权预览。核对 build 大于本机且小于 2147483647、minOS、版本、架构、文件名及原始 URL。每平台每渠道最多一条，总数最多 8。serial 为正安全整数并且每次发布递增。versionName 采用三段数字加可选的 -预发布后缀，最长 48，无连续点，正式渠道仅三段数字。notes 最多 2000 UTF-16 code units。
- Android 手机和平板 platform=android-mobile，电视 android-tv。artifacts 按 arm64-v8a、armeabi-v7a，至少一个。URL 严格为 `https://github.com/{repository}/releases/download/cloudtv-{platform}-v{versionName}/MarcoMovie-{versionName}-{platform}-{abi}.apk`。单包 1..134217728 字节。Windows platform=windows，abi=x64，相同格式以 .zip 结尾，最多 2147483647 字节。文件 SHA-256 为 64 位小写十六进制。原始 URL 与代理分离，只允许向批准的 HTTPS 前缀追加完整原始 URL。无身份头或 Cookie，不接受非 HTTPS、内网或任意跳转。完成后校验内容，Android 再校验真实包名、签名、架构和清单。不得跨线拼接未经验证的数据。
- Apple platform=ios，abi=arm64，artifacts.arm64 仅含 url，必须为本仓库对应 `https://github.com/{repository}/releases/tag/cloudtv-ios-v{versionName}` 或 HTTPS apps.apple.com / testflight.apple.com 的合法应用链接。按分发渠道跳转，不在应用内覆盖安装。
- 连接网站后异步检查，本机保留手动检查、稍后、按版本跳过。不得阻塞登录和播放、跨网站或账号复用待下载信息，也不得通过原版上游检查绕过本站关闭策略。

## 实现约定

- 管理端写入时拒绝未知字段和重复代理。合法仓库名仅 ASCII，owner 为 1～39 位字母数字及中划线，首尾不允许中划线，不能连续中划线。repo 为 1～100 位字母数字和 `._-`，排除单个点、双点和路径。允许去掉一个末尾斜杠及 .git 后缀。请求允许首尾空白。与已签名 repository 比对时忽略大小写，文件原始 URL 要与签名内拼写完全一致。
- 代理 host 必须有点，ASCII DNS 每段长 1～63，总长不超过 253，末段 2～63 个字母。拒绝私有/保留后缀 localhost、local、lan、internal、home、arpa、onion、test、invalid、example、localdomain、intranet，以及 github.com、raw.githubusercontent.com。每个非空路径段仅含 `[A-Za-z0-9._~-]`。原文校验，不先解析成规范 URL 消去端口或点段。代理不接收网站凭证。下载连接仍需检查解析到的地址及重定向。
- 版本表达式 `[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?`，stable 不允许后缀。minOS 整数 1～999，build 整数 1～2147483646。iOS 外链限 `apps.apple.com/XX/app/[slug/]id数字`（地区可省略）、`testflight.apple.com/join/字母数字` 或本仓库精确标签页。无跳转参数。清单包含零条也有效。未发布、索引不存在和清单内无对应渠道/平台为 empty。相应平台已有新版本但所有新版本均与本机不兼容为 incompatible。
- 数据表 `client_updates` 只有 id=1 一行。history 是 JSON 对象，键为 `平台:渠道`，值为上次该渠道最高版本的完整发布条目。撤回不清除历史。不同渠道同一构建可以共用同一文件，禁止用不同文件或版本号替换。改仓库清空相关历史。调度以毫秒为准。检查租约借助 revision 和 lease_until 条件更新，过期可接管，旧结果不得覆盖新设置。网站检查失败只要同仓库有未过期的可用签名索引，设备仍可匹配。未启用时 nextCheck 为 0。手动检查和设置界面必须区分缓存、失败和未发布。
- 仅 Windows x64 便携包使用此清单，Apple 使用原生 iOS 工程下的版本。公钥来自 `scripts/cloudtv-update-public.pem`，各端可在构建前运行 `node scripts/cloudtv_update_pins.mjs` 校对。私钥不随工程、网站或客户端分发。
