# Marco Movie Apple TV 0.2.2

发布日期：2026-12-19 · 构建号 `8` · 适用于 tvOS 16.0 及以上版本（`.ipa` 未签名包）。应用不内置任何影视资源。

## 本次更新

- **新增云端远程公告与不可关闭强升门禁**：
  - 接入与官网统一控制面联动的 `RemoteNoticeService` 与原生 SwiftUI `RemoteNoticeOverlayView`，支持按版本范围定向下发一次性公告或无法关闭的强制升级提示，并支持离线缓存状态与升级后自动解锁。
  - 触发强升门禁时自动停止当前播放、隔离遥控器返回键并保持遥控器焦点清晰可达，展示官网下载二维码与版本状态重试入口。
- **工程与版本同步**：
  - 同步 `flutter/edition-versions.json` 与 `tvos/RunnerProject` 版本号至 `0.2.2`（构建号 `8`），并通过全部 `MarcoTVCore` Swift 单元测试与 20 项片源一致性检查。
