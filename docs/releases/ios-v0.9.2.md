# Marco Movie iOS / iPadOS 0.9.2（构建号 130）

发布日期：2026-12-25。

## 主要修复与优化

- **60FPS 原速（`1.0x`）与高倍速（`>1.0x`）画面平滑度彻底重构**：
  - 移除 `MMMpvNativeBridge.mm` 中阻塞 libmpv 时钟线程的 `glClientWaitSync` CPU 等待，改为跨上下文共享 `IOSurface` 下的轻量 `glFlush()` 提交，并严格收敛 `mpv_render_context_update` 为单帧唯一调用（修复二次调用吞掉 `MPV_RENDER_UPDATE_FRAME` 导致的偶发漏帧），消除 60FPS `1.0x` 正常播放掉帧。
  - 在 `>= 48fps` 资源下即解锁 120Hz ProMotion 高刷区间（`80–120Hz`），并将 `CAMetalLayer` 上屏队列与主线程 `CADisplayLink` 解耦；高帧率倍速播放时结合 `MPV_RENDER_PARAM_NEXT_FRAME_INFO` 精确目标 PTS Bresenham 节拍判跳、动态 `framedrop=decoder+vo` + `vd-lavc-framedrop=nonref`、硬件双线性缩放及临时旁路重型着色器，解决「倍速下声音不卡但画面仍卡顿」问题。
- **`libmpv` 起播提速与缓冲提示防抖自愈**：
  - 默认采用关键帧优先定位（`hr-seek=default` + `hr-seek-framedrop=yes`）与按容器自适应的快速 `probesize` / `analyzeduration` 探测参数，移除废弃的 `cache-secs=28` 属性覆盖，并仅在命中杜比视界提示词的非回环流上后台执行 Range 探测，消除起播长时间缓冲与首屏竞争。
  - 为播放中瞬时 `paused-for-cache` 增加 `0.55s` 缓冲遮罩防抖，并在暂停、定位与 `time-pos` 推进时自动清理残留缓冲态，彻底解决频繁弹出「libmpv 正在缓冲...」提示的问题。
- **`danmu_api` 聚合网关连接超时修复（DoH + 直连 SNI 竞速）**：
  - `DanmuService` 全量请求统一接入 `0.30s` 并发 DoH 解析 + `NWConnection` 直连 IP TLS SNI 竞速（内置 Cloudflare Anycast 优选边缘候选 IP 交错回退、安全重定向校验与 `Content-Encoding` 归一化），解决运营商 DNS 污染导致的聚合网关配置测试与弹幕拉取连接超时。
- **自建服务器海量弹幕 120Hz 防掉帧渲染升级**：
  - 新增后台线程 `DanmuService.prepareCommentsForPlayback` 预处理管线（空白清洗、`DanmuBlockFilter` 关键词/正则过滤、时序重排与 `250ms` 时间桶多平台重复弹幕限流），切集与开关切换全程接入单调代际取消保护。
  - 重写 `DanmakuMetalLayerView`：采用无高斯阴影模糊的线程安全 CoreText `CTLineDraw` 双通道外描边光栅化、`CTFont` 缓存、256 项 LRU 位图缓存与 36 条后台前瞻预渲染，配合先判轨道余量再查字形、单 `CATransaction` 批量步进及倍速感知单调 PLL 时钟平滑，根治自建弹幕源一顿一顿的掉帧感。
- **订阅源、直播源与媒体库卡片新增显式「编辑」按钮及原位「覆盖保存」**：
  - 为订阅源卡片、独立直播源卡片、订阅内置直播源卡片、源配置中心详情、直播页独立源管理列表及媒体库服务器条目全面增设显式「编辑」按钮与右上角快捷编辑菜单。
  - 新增 iOS 14.0+ 兼容的 `SourceCardOverwriteEditorViewController`，支持远程 URL 与内联配置/频道列表文本双模式编辑、剪贴板快捷填入、JSON 格式化及内置直播源一键恢复默认；点击「覆盖保存」即可原位更新对应卡片（保留原有标星、启停状态与卡片排序，并自动记录旧订阅地址 WebDAV 墓碑防止云同步重复复活）。

## 包信息与下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.9.2-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.9.2-ios14-unsigned.ipa`。

## 验证范围

<!-- publish-after: 2026-12-28T03:25:00Z -->

- CI 构建提交：[`8512c0b3`](https://github.com/Pilipala9919/MarcoMovie/commit/8512c0b310c81b649303860a336a756ca23d36ab)
- CI 全量验证记录：[Run #51711284074](https://github.com/Pilipala9919/MarcoMovie/actions/runs/51711284074)（4/4 全部通过：离线护栏与 66 项 iOS Python 回归测试、423 项 `MarcoIOSCore` Swift 单测 + iPhone / iPad 横竖屏三形态模拟器全量实测、Xcode 27 主包构建与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 文件校验（SHA-256）

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.9.2-ios-iphone-ipad-unsigned.ipa` | 67591933（iOS 15.0+ 主包，推荐） | `0f775c56525a4b7bf2552b83cf0a4f31e75822f8e39435421ad4534ead315219` |
| `MarcoMovie-0.9.2-ios-unsigned.ipa` | 67591933（iOS 15.0+ 主包，同字节兼容文件名） | `0f775c56525a4b7bf2552b83cf0a4f31e75822f8e39435421ad4534ead315219` |
| `MarcoMovie-0.9.2-ios14-unsigned.ipa` | 70147855（iOS 14.0+ 兼容包） | `00cb666a577e14eb000f230ade025c55ab5188a6389e320cc9cc0a791f5691a2` |
| `MarcoMovie-ios-v0.9.2-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
