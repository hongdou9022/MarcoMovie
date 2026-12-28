# Marco Movie iOS / iPadOS 0.9.1（构建号 129）

发布日期：2026-12-24。

## 主要修复与优化

- **60FPS 倍速播放画面平滑与跨 API 同步加固**：
  - 恢复 libmpv 渲染预留时间窗（`video-timing-offset = 0.025`），将 `IOSurface` 渲染环缓冲升级为 4 槽并引入逐槽 Metal GPU 采样租约追踪与 GLES 3.0 `glFenceSync` / `glClientWaitSync` 同步（支持弱链接回退 `glFinish`），彻底消除 60FPS 倍速播放下的逐帧闪动、帧撕裂及连续切集/换台后的租约耗尽卡死。
  - 为 `MarcoMpvMetalView` 引入自适应 `CADisplayLink`（120Hz ProMotion 设备在有效帧率 > 62fps 时主动拉升至 80–120Hz，并锁定单 vsync 最多提交 1 个 `CAMetalLayer` drawable），结合 `MPV_RENDER_PARAM_SKIP_RENDERING` 均匀节拍跳帧与漏帧自恢复，兼顾高刷丝滑感与 60Hz / 低电量模式稳定输出。
  - 同步优化原生 `AVPlayer` 倍速链路：按速率动态切换 `.timeDomain` / `.spectral` 音高算法，在 iOS 16+ 统一同步 `player.defaultRate` 并修复音频中断恢复与首帧就绪时的瞬时倍速回弹。
- **播放器按钮触摸可靠性与横竖屏返回错位彻底修复**：
  - 加固 `CinemaPlayerViewController` 退场流程（`dismissPlayerSafely`）：严格等待自身、子弹窗及父控制器的 `transitionCoordinator` 与展示/退场过渡完全结束后，由 `presentingViewController` 统一关闭，并将横屏 iPhone 返回（含点播返回小窗及直播全屏退场）全部收敛为「先隐藏 HUD 并安全转竖屏、待过渡卸载后再退场并校对根方向」，根治点击返回偶发 90° 旋转半黑屏错位与残留子弹窗导致的退场卡死。
  - 为底部工具栏、规格徽章栏与桌面模式控制条引入可取消按钮触摸的 `CinemaHudActionScrollView`（`delaysContentTouches = false` 且允许在按钮上起手横向拖动），升级手势识别器祖先链 `UIControl` 拦截、行内调节面板代际保护及前后台/控制中心瞬态手势自愈；同时在大屏 iPhone 横屏下以 `.pageSheet` 替代溢出 `.popover`，消除播放中按钮偶发点不动的问题。

## 包信息与下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.9.1-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.9.1-ios14-unsigned.ipa`。

## 验证范围

<!-- publish-after: 2026-12-27T07:37:00Z -->

- CI 构建提交：[`76cec4dd`](https://github.com/Pilipala9919/MarcoMovie/commit/76cec4dd59ce8305a957d220a3abcc237f18797c)
- CI 全量验证记录：[Run #51531788456](https://github.com/Pilipala9919/MarcoMovie/actions/runs/51531788456)（4/4 全部通过：离线护栏与 66 项 iOS Python 回归测试、iPhone/iPad 横竖屏模拟器实测含 `testSim33` 对抗性触摸/退场测试与全套 `MarcoIOSCore` Swift 单测、Xcode 27 主包与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 文件校验（SHA-256）

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.9.1-ios-iphone-ipad-unsigned.ipa` | 67491618（iOS 15.0+ 主包，推荐） | `f38efe83d108899c3815f9c9b8a165e5d166b01f50c81ec730d0bc4ec4d5d869` |
| `MarcoMovie-0.9.1-ios-unsigned.ipa` | 67491618（iOS 15.0+ 主包，同字节兼容文件名） | `f38efe83d108899c3815f9c9b8a165e5d166b01f50c81ec730d0bc4ec4d5d869` |
| `MarcoMovie-0.9.1-ios14-unsigned.ipa` | 70042582（iOS 14.0+ 兼容包） | `f02df1750b9cc95c57630bf5be305614b9f1338bc068e0ad6909b941cd34b414` |
| `MarcoMovie-ios-v0.9.1-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
