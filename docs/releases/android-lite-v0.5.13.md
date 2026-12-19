# Marco Movie Android Lite 0.5.13

发布日期：2026-12-19 · 版本代码 `63` · 适用于 Android 4.0+（API 14+）老旧电视、机顶盒与老手机的超轻量单 DEX 独立版本（包名 `com.pilipala.marcomovie.lite`，可与正式版共存，沿用正式签名可无缝覆盖升级）。应用不内置任何影视资源。

## 更新内容

- **新增云端远程公告与不可关闭强升门禁（API 14+ 兼容）**：
  - 新增轻量级 `LiteRemoteNotice`，复用 API 14+ 兼容的 `shared/java` `RemoteNoticePolicy` 规则引擎，支持按版本范围定向下发一次性公告或不可关闭的强制升级提示（含离线缓存解锁、安全 HTTPS 链接校验与官网二维码引导）。
  - 保持纯 API 14 编译兼容与极简内存占用，不影响老电视冷启动与日常观影体验。
