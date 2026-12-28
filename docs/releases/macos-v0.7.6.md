<!-- publish-after: 2026-12-30T14:17:00Z -->

# Marco Movie macOS 0.7.6

发布日期：2026-12-27。应用版本 `0.7.6`（构建号 `82`）；Apple Silicon（`arm64`）与 Intel（`x86_64`）通用纯原生桌面应用（`.app` ZIP，最低系统要求 macOS 14.0 Sonoma）。应用不内置任何影视资源。

## 本次更新

- **跨源同剧历史合并续播与收藏追更**：
  - 观看历史支持跨源同剧智能合并展示与无缝切换源续播，对齐移动端与桌面端跨端 WebDAV 进度及扩展项同步策略，启动与退出应用时自动增量同步。
  - 新增收藏剧集自动检测更新提醒，优化首页巨幕推荐策略、小封面占位视觉与多季续集海报匹配准确度。
- **在线字幕挂载、评分聚合与融合追番日历**：
  - 播放器支持在线搜索并直接挂载外挂字幕（含流式体积上限、内网地址拦截与压缩包解压安全保护），修复弹幕搜索浮窗候选结果点击焦点抢占问题，提升弹幕自动匹配准确度。
  - 详情页聚合展示多平台影视评分与演员头像，支持按文件名与 TMDB 精准刮削及单集校准，修复开启隐藏特典/预告后播放选集顺序对齐，并新增融合追番日历视图。

## 包信息与构建记录

- **macOS 桌面应用包**：`MarcoMovie-0.7.6-macos-desktop.zip`（`148585199` B，兼容别名 `MarcoMovie-0.7.6-macos.zip`），SHA-256：`24a6a025da692ca64da55184fca9aae29ba9d9a482529f79801a8c64d7570b81`。
- **对应源码包**：`MarcoMovie-macos-v0.7.6-source.zip`（精确体积与 SHA-256 见对应 GitHub Release 发布页）。
- **构建提交与 CI 记录**：精确构建 `macos/` 提交 [`63e743f4`](https://github.com/Pilipala9919/MarcoMovie/commit/63e743f4f6d15a344d3dc6f7cba28aef8a09aea8)（合并后 `macos/` 零差异）。[Build macOS Desktop (Run #52114498181)](https://github.com/Pilipala9919/MarcoMovie/actions/runs/52114498181)（公开合规守卫、14/14 macOS Runner 回归、全量 1600+ Flutter 单测、Universal `arm64 + x86_64` 与未修改 `.app` `Mpv.framework` / `codesign --verify --deep --strict` / Intel 启动冒烟全部通过，`CFBundleShortVersionString = 0.7.6` / `CFBundleVersion = 82`）。
- **公证与已知限制**：应用采用 ad-hoc 签名未做 Apple 公证，首次运行如遇系统拦截请右键点击应用选择“打开”或核对官方 `.sha256` 校验和。
