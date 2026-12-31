# CloudTV 客户端发布与检查更新

网站在「系统 → 更新配置」读取公开 GitHub 仓库的签名清单，连接网站的大会员设备按平台、已安装构建号、系统、渠道和架构取结果。普通打包不改变线上版本。仅发布新客户端时执行下文的发布流程。

## 网站管理员

1. 升级 [Worker](../../web/README.md) 或 [Go 服务](../../web-go/README.md)，核对数据库已执行 [0016](../../web/migrations/0016_client_updates.sql)。新配置默认关闭，不改变会员资料、已有片源或网盘授权。
2. 输入 `hongdou9022/MarcoMovie` 或对应的 HTTPS 仓库、Git 或 Releases 主页地址。保存后可先点「立即检查」。编辑后点「保存并检查」会先保存。没有首份清单时显示待发布状态。
3. 设定 1～24 小时的检查间隔，默认 6 小时。站点每 5 分钟检查到期任务。启用提示和自动检查后，已登录设备按本机偏好检查。关闭提示仍可由管理员手动检查。设备试算使用当前保存的结果，不访问真实设备。
4. 两条预置代理默认启用。可增加自定义 HTTPS 域名及路径前缀，合计最多 6 条，可停用或设为首选。客户端在代理前缀后拼接完整的 GitHub 原始文件地址。全部停用时仅尝试直连 GitHub。iOS 只打开经验证的分发页面。
5. 需要停止分发时，关闭「启用更新提示」并保存。网站抓取失败会保留同仓库上次通过验证且未过期的签名清单，单独删除文件不能立即清除各网站的有效缓存。换仓库会清空该站的历史与缓存。

输入任意普通仓库仅能定位清单。仓库需公开提供 `cloudtv` 分支的 `updates/index.json`，由本产品固定的密钥签名。网站不从 Release 标题猜版本，不下载或转发安装包。一次检查取回四端各渠道的最新记录，设备连接不会各自查询 GitHub。站点需要能直连 GitHub 原始文件服务。下载代理只用于客户端取文件，无法保证每条线路在所有地区、运营商和设备上都可用。详见[接口约定](update-contract.md)。

## 发布前一次性准备

- 站点、Android 两端、Windows 和 iOS 必须使用同一发布公钥。在根目录运行 `node scripts/cloudtv_update_pins.mjs` 校对六份构建内的公钥。应用安装包签名与清单签名分开维护。公钥源在 [cloudtv-update-public.pem](../../scripts/cloudtv-update-public.pem)。
- 指定发布工作站的 Windows 当前用户持有 DPAPI 保护的 `%LOCALAPPDATA%\CloudTV\Release\index-v1.pkcs8.dpapi`。使用 PowerShell 7 运行 `./scripts/cloudtv_update_key.ps1 -Action Inspect` 核对指纹。单独拷贝加密文件不能代替可恢复的保管方案。勿将私钥、解密内容、环境变量或密钥库上传到仓库或网站。
- 在目标 GitHub 仓库配置 `cloudtv-release` 环境，限制 `cloudtv` 分支并设置审批人。允许流程在核对发布后写入 Release 和该分支的更新索引。安装并登录 GitHub CLI，在指定工作站确认仓库和环境后，运行下列命令会向该环境写入或更新 `CLOUDTV_UPDATE_KEY_PKCS8`。脚本通过标准输入传值，有单独确认步骤。

```powershell
./scripts/cloudtv_update_key.ps1 -Action InstallGitHubSecret -Repository hongdou9022/MarcoMovie
```

- Android 构建还需要原有的 `ANDROID_KEYSTORE_BASE64`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_PASSWORD` 和对应的 `yh-release` 别名。发布检查以 [CloudTV 固定证书](../../scripts/android_release_identity.py) 为准。先核对现有用户安装包签名与发布证书。若不同，停止覆盖测试并保留原数据。
- 首次接入时，已有客户端要先通过其原渠道或手动安装支持本协议的过渡版。没有固定公钥的旧包不会凭网站开关获得本次新增的检查逻辑。应用签名、站点凭证和清单密钥均不得互相代替。

## 每次发布一个平台

只修改准备发布的平台。提高展示版本 `versionName` 和同平台整数构建号，并运行 `python scripts/sync_readme_versions.py` 与 `python scripts/sync_readme_versions.py --check`。构建和重跑不会自动加号。以已经分发的最高编号为基准，为预览与正式版分配独立的新版本名和编号。

| 工作流 target | 版本文件 | 整数 | 交付 |
| --- | --- | --- | --- |
| android-mobile | [Android 手机、平板](../../android-mobile/edition-versions.json) | versionCode | 两种 ABI 的 APK，最低 API 23 |
| android-tv | [Android 电视](../../android-tv/edition-versions.json) | versionCode | 两种 ABI 的独立电视 APK，最低 API 23 |
| windows | [Flutter 的 windows 项](../../flutter/edition-versions.json) | buildNumber | Windows 10 及以上，x64 便携 ZIP |
| ios | [原生 iPhone、iPad](../../ios/edition-versions.json) | buildNumber | 工作流生成 iOS 15+ 未签名 IPA，客户端只打开对应发布页，不能直接安装 |

提交并推送待发布的源代码到 `cloudtv` 后，选择[多平台构建工作流](../../.github/workflows/build-multiplatform.yml)。默认 `build-only` 只构建。明确指定 `stable` 或 `preview` 才会进入发布。仓库的默认分支也要存在同名且启用了手动触发的工作流。若网页未显示分支新增参数，可按 [GitHub 手动运行说明](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow) 用 CLI 明确指定分支与参数。

**下例会触发 Android TV 正式发布**，只在相应版本已准备好时执行。

```sh
gh workflow run build-multiplatform.yml --repo hongdou9022/MarcoMovie --ref cloudtv -f target=android-tv -f cloudtv_channel=stable -f cloudtv_notes="本次电视版更新说明"
```

1. 工作流检查源码、版本、公钥和单端产物。Android 检查两种 ABI 的应用身份、签名与摘要。Windows 检查版本资源、布局与处理器类型。iOS 检查包标识、系统版本、构建号及可执行文件。
2. 经环境批准后仅签名步骤读取清单私钥。先上传到对应平台和版本的草稿 Release，并核对 GitHub 返回的各文件大小和 SHA-256。公开后再次确认标签、提交和资产。任何检查失败都不会前移站点索引。
3. 将签名的 `updates/index.json` 写回 `cloudtv`，保留其他平台和渠道的记录。原仓库的 Android 同时写入旧版分端清单。GitHub 上单一的 Latest 不代表四个平台的全部最新版本。
4. 管理员点「立即检查」验证。分别试算同版、低一版、低系统版本或不匹配的架构，再用真实设备验证提示、播放期间延后、镜像失败切换及安装保留数据。无法验证的包不得安装。

## 故障核对

| 现象 | 核对方法 |
| --- | --- |
| 仓库已识别，尚无发布 | 确认公开分支、清单路径及发布作业最后一次索引提交。普通 CI 附件没有发布索引。 |
| 限流、超时或显示缓存 | 检查网站到 GitHub 的网络、上次成功时间及下次检查时间。切换下载代理只改变设备的下载顺序。 |
| 签名、过期或回退错误 | 核对公钥、系统时间、仓库、构建号和文件。清单有效期 365 天。过期前用经过验证的更高版本续发。禁止修改清单正文后复用签名。 |
| 已有草稿或索引推送失败 | 先核对源提交、标签、摘要和分支保护。若原作业只在发布阶段失败，使用相同构建产物重跑失败的作业。已发布文件不能替换。若构建内容改变，用新版本重新发布。 |
| 设备未提示 | 查看网站和本机开关、已登录账号、系统和 ABI。预览还需网站允许且设备使用预览渠道。检查播放状态和跳过记录，本机手动检查可以再查看已跳过的版本。 |
