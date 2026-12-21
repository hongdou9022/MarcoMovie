# CT-03 / AL08　双端联调与上游更新

## 版本与构建

- 上游 36 个提交。fork main 已快进到 8a75f1c3，本地 cloudtv 合并提交 b251c282。保留合并前工作区备份和独立分支边界。合并处理手机备份、TV 续播、TV 直播入口、Flutter 测试格式及 iOS 弹幕冲突。Flutter 和 iOS 本轮没有在目标平台编译。
- 上游没有更改 TV 的 runner 或相关构建脚本。还原 TV 自身原文件，Git 对象 7fe5879b。Windows 下 Python 3.11 和 3.14 直接读取时均出现 Errno 9，随后文件缺失，原因未确证。TV 构建改为使用 AAPT2 实际打包的 runner 与 base/spider.py 计算最终版本，缺失、重复、空文件、语法错误会中止。签名后再次核对两项内容及版本。手机构建沿用独立流程。不得混用手机脚本、关闭防护或忽略资源缺失。
- 分别执行 `python -X utf8 scripts/build_android_tv.py` 和 `python -X utf8 scripts/build_android_mobile.py`。本地开发签名。首轮 TV 0.7.26 (138) 在 MuMu Android 15 安装返回 NO_MATCHING_ABIS。改在 Android 11 API 30 x86 兼容 ARM32 的独立模拟器安装，primaryCpuAbi 为 armeabi-v7a，冷启动 977 ms。手机 0.7.35 (135) 在 Android 15 MuMu 安装，冷启动 355 ms。仅为单次样本。
- 合并后两端 22 组脚本通过，覆盖账号、客户端流程、字段、快照、选集进度、收藏、首页、选线、搜索身份、WebDAV 边界及 TV 轮询和多来源播放。TV 280 项生产播放检查与 66 项测试副本旧归档检查分开计数。

## 双向播放

隔离测试包使用单独应用标识和临时 CA。真实 Worker 代码在本机 Miniflare、D1、R2 下运行，网站生成的 CMS 只提供两集自制 120 秒 H.264/AAC 测试片。两台 MuMu Android 15 上，TV 首轮测试副本因缺少 ARM32 转译只使用系统解码，未包含本地库。交付 APK 不含该 CA 或测试域名。

1. 手机搜索 Local，播放第 1 集至 39 秒暂停并返回。TV 从字母模式搜索相同片名，显示 [已续播至 00:39](tv-resume.png)。手机[添加收藏](mobile-favorite.png)，TV 显示[已收藏](tv-favorite.png)。
2. 同集快速切回手机曾从约 39 秒恢复，TV 本地已在 56 秒。此处不能判为同集接管通过。另测不同集，TV 第 2 集暂停并退出后服务端快照为 14734 ms，手机选第 2 集后[出现 16 秒画面](mobile-resume.png)，返回后服务端记录 30407 ms。不同集独立，保留同集并发验收项。

## 现有 CloudTV 服务

本机 8787 是 HTTP，使用回环 HTTPS 转发，保持原客户端对 HTTPS 的要求。只记录状态码、线路类型和能力，不保存测试账号密码、令牌、订阅地址或插件内容。手机和 TV 的登录、订阅、设置初始化和获取均返回 200。目录内全部 20 个站点均为 type 3、csp_ 接口，具有独立 HTTP JAR 和 MD5 声明。旧网站筛选只接入 CMS 和 T4，两端均显示 0 个可用。当前改为按网站下发声明进入已有 CSP 引擎，保留账号、配置对象、运行代际、插件校验和功能开关。禁止网站借用手工订阅或本地文件。HTTP 上的 MD5 只检验与网站声明一致，不能证明第三方插件可信。

### 真实账号验证结果

- 两端均用测试账号通过原生登录窗获取网站配置。手机使用 Android 15，TV 使用支持 armeabi-v7a 的 Android 11 模拟器。接入现有服务的隔离副本保留各自 APK 的完整原生库，区别是独立包名、Provider 标识和本地证书信任。正式工程两个安装包均未加入测试证书，无法直接登录纯 HTTP 回环地址。
- 适配后 TV 选择列表能选中站点，手机同片详情返回 9 个候选。两端从站点实际取得视频，时长均为 2:10:05。拒绝额外文件访问权限后，手机画面和时间由 00:02 前进到 00:21，暂停退出后重开达到 00:22。TV 的 H.264/AAC 播放暂停后由 00:10 到 00:14，退出再进明确显示从 00:14 续播。仅验证了选中的可用线路，未逐条验证 20 个站点。
- 现有服务两次返回 librarySync.enabled=false。未改变网站配置或迁移数据库。登录、下发、设置、实际视频和本机进度用该服务验证。收藏、历史、进度的双向验证使用单独开启此功能的临时 Worker 与合成片。

### 复测发现及修正

1. 云端未识别的分集会保留 local- 标识。初测详情丢弃标识，导致第 2 集的时间错误落在第 1 集。修复后在本机投影中保存该标识，读取实时详情时仅比对本账号已托管站点、影片 ID、集名与原下标。不能还原时不使用这段时间进行猜测。未扩展弱元数据聚合。
2. 真正保留 TV 原生库的隔离包从历史打开第 2 集。手机退出时快照为 39198 ms，TV 显示 [Episode 02 · 00:39](tv-episode2-detail.png)，[从 00:39 续播](tv-episode2-resume.png)。TV 暂停退出后快照 43315 ms，手机首页重新进入后显示 [第 2 集 · 00:43](mobile-episode2-return.png)，实际播放达到 00:44。第 1 集保持 37579 ms 未被覆盖。原设备有旧播放会话时不得自动覆盖接管者的进度。
3. 观影管理弹窗统一用各端已有的应用窗口标记。手机备份路径移除对旧订阅库的直接打开和解析。账号外的源导入仍然关闭。两端单独检查窗口归属和归档库访问。

4. 手机保留旧会话继续播放第 2 集到 60 秒后，[观影同步显示 1 项冲突](mobile-conflict.png)，本地 Worker 快照仍是修订 22、43315 ms。选择[接管并使用本机位置](mobile-takeover.png)后快照为修订 24、60104 ms。TV 回前台重进历史显示 [Episode 02 · 01:00 / 02:00](tv-takeover.png)。第 1 集未变。验证了显式接管，不承诺两台设备同时播放时总是自动采用最大的秒数。

## 最终构建与回归

- 手机和 TV 独立编译，安装覆盖并冷启动，最终单次耗时分别为 557 ms 和 694 ms。签名和 zipalign 通过。真实账号播放在修复同步弹窗和分集还原之前完成，最后一轮以隔离 Worker 复测冲突弹窗和接管。未上实体设备，未部署、发布或开启 8787 的同步服务。
- 两端各 13 个专项脚本通过，含原十项及 cloud_sync、cloudtv_dialog_ownership、config_library。TV 另有 tv_receiver_poll、tv_playback_multisource、tv_history_cache_and_speed、tv_packaged_python。共 30 组。TV 的 HTTPS 测试初次并行执行在 keytool 临时证书生成阶段失败，单独复跑 40 项通过。WebDAV 旧逻辑的离线测试不代表生产入口启用。
- web 目录下的 node tests/android-library-wire.mjs 两个方向均通过。根目录 check_public_content.py、sync_readme_versions.py --check、test_readme_sync.py 及 git diff --check 通过。
- 已卸载 5 个隔离应用，关闭本次启动的模拟器和两个临时服务，移除临时密钥和测试会话文件。原有 8787 服务继续运行。测试账号在网站的设备列表可能保留本次登录记录。保留本地的测试用模拟器配置、Git stash 备份和未提交工作区。合并已在本地 cloudtv 完成，仅 main 推送到 fork。

| 最终开发包 | 大小（字节） | SHA-256 |
|---|---:|---|
| MarcoMovie-0.7.35-android-mobile.apk | 103895709 | `c3010187b4b4806e038a728a1a3d8fdada88106b36fd054ccb4dedcd25d7a8a5` |
| MarcoMovie-0.7.26-android-tv.apk | 60084156 | `922e9d6d595ec445e741ac8d1af71ec0e8cb3053f6c76f7a7c84b6de0887fad6` |
