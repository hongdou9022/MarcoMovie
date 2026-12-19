# Marco Movie Android 手机 / 平板 0.7.35

发布日期：2026-12-19 · 版本代码 `135` · 适用于 Android 6.0 及以上的手机与平板（`armeabi-v7a` + `arm64-v8a`）。沿用正式签名，可从现有正式版无缝覆盖升级并保留本地配置、账号与收藏。应用不内置任何影视资源。

> **重要升级说明**：本次版本切换至全新在线更新通道（`android-mobile-ota.json` + 官网代理直连），老版本（`≤ 0.7.34`）会收到升级提示但需前往官网通过夸克或百度网盘手动下载覆盖安装；覆盖升级至 `0.7.35` 后，自下个版本起恢复应用内与官网网盘同步直连更新，GitHub Release 延迟 72 小时同步公开。

## 核心更新

- **全新双通道 OTA 升级 + 云端远程公告与强升门禁**：
  - 应用内更新通道切换至 `android-mobile-ota.json` 与 `/movie/ota/` 官网代理路线。
  - 新增 `RemoteNoticeManager`（复用 `shared/java` `RemoteNoticePolicy`），支持按版本定向下发一次性公告或不可关闭强升门禁；触发强升时自动撤销活跃 DLNA 投屏中继、退出直播播放并收起已有底部弹窗与浮窗，防止更新页被遮挡。
- **多仓库源兼容、8 项手机端新特性与 MPV `sync_file` FD 泄漏修复**：
  - 多仓库网盘凭据同步（支持 `config_center.json` / `tokenm.json` / `peizhi.json` / `TVBox` 沙盒路径与夸克/UC/百度/阿里凭据隔离）、HLS 切片广告智能过滤、真实解码参数播放详情面板与防伪造规格徽章。
  - 支持免密钥剧集自动刮削（TMDB / TVMaze）、WebDAV / 网盘 / AList 备份与还原、弹幕字体样式/字重/多色渐变预设、MPV & Media3 PGS 字幕位置与缩放精细调节。
  - 新增 MPV `libplacebo` / Adreno `sync_file` FD 泄漏看门狗（`/proc/self/fd` 实时探测 + 非 DV5 自动降级 `vo=gpu` / DV5 VO 回收防紫屏）与 30 秒站点隔离自动恢复。
- **DLNA 无线投屏全面重构与加固**：
  - 重构 DLNA 设备发现、SOAP 协议兼容与本地媒体中继（`DlnaCastClient` / `LanCastMediaRelay`），显著提升不同品牌电视/盒子投屏成功率与安全性。
