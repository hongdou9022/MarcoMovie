<!-- publish-after: 2026-12-22T17:05:00Z -->

# Marco Movie macOS 0.7.5

发布日期：2026-12-19。应用版本 `0.7.5`（构建号 `81`）；Apple Silicon（`arm64`）与 Intel（`x86_64`）通用纯原生桌面应用（`.app` ZIP，最低系统要求 macOS 14.0 Sonoma）。应用不内置任何影视资源。

> **重要升级说明**：本次版本切换至全新在线更新通道（`macos-ota.json` + 官网代理直连），老版本（`≤ 0.7.4`）会收到升级提示但需前往官网通过夸克或百度网盘手动下载覆盖安装（保留全部配置、片源与观看记录）；升级到 `0.7.5` 后，自下个版本起恢复应用内与官网网盘同步直连更新，GitHub Release 延迟 72 小时同步公开。

## 本次更新

- **切换全新双通道 OTA 升级架构**：
  - 应用内更新通道切换至 `macos-ota.json` 与 `/movie/ota/` 官网代理路线，兼容后续应用内与官网网盘同步发布、仅 GitHub Release 延迟 72 小时公开的发布节奏。
- **新增云端远程公告与不可关闭强升门禁**：
  - 接入与官网统一控制面联动的 `RemoteNoticeService` 与原生 SwiftUI 全屏门禁视图，支持按版本范围定向下发一次性公告或无法关闭的强制升级提示、离线缓存状态与升级后自动解锁。
  - 触发强升门禁时自动暂停当前播放并安全屏蔽应用内切页交互，提供官网下载跳转与版本状态重新检测入口。
- **工程与测试加固**：
  - 对齐 `macos_headless_core_bridge_test` 更新检查链路至 `macos-ota.json`，同步提升全量原生 / Flutter 回归套件稳定性。

## 包信息与构建记录

- **macOS 桌面应用包**：`MarcoMovie-0.7.5-macos-desktop.zip`（`147091926` B，兼容别名 `MarcoMovie-0.7.5-macos.zip`），SHA-256：`b00d818a736c4669c8141f5ca48cf9d3fed490b4af5e064fa8eee5b4257ea023`。
- **对应源码包**：`MarcoMovie-macos-v0.7.5-source.zip`（精确体积与 SHA-256 见对应 GitHub Release 发布页）。
- **构建提交与 CI 记录**：精确构建 `macos/` 提交 [`1c4b7fa9`](https://github.com/Pilipala9919/MarcoMovie/commit/1c4b7fa948c7a0d0e211f23f86564e8ea920a89d)（合并后 `macos/` 零差异）。[Build macOS Desktop (Run #50509966678)](https://github.com/Pilipala9919/MarcoMovie/actions/runs/50509966678)（公开合规守卫、14/14 macOS Runner 回归、全量 1600+ Flutter 单测、Universal `arm64 + x86_64` 与未修改 `.app` `Mpv.framework` / `codesign --verify --deep --strict` / Intel 启动冒烟全部通过，`CFBundleShortVersionString = 0.7.5` / `CFBundleVersion = 81`）。
- **公证与已知限制**：应用采用 ad-hoc 签名未做 Apple 公证，首次运行如遇系统拦截请右键点击应用选择“打开”或核对官方 `.sha256` 校验和。
