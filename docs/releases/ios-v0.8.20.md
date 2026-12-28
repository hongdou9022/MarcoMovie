<!-- publish-after: 2026-12-23T05:10:00Z -->

# Marco Movie iOS / iPadOS 0.8.20（构建号 127）

发布日期：2026-12-20。

## 主要新增与优化

- **首页与资源库横版 16:9 卡片原生横版剧照 / 剧集背景图拉取优化**：
  - 针对首页「继续观看」历史卡片、「光影风向标」横版卡片、iPad Bento 精选卡片以及「我的」页最近观看横版缩略卡，建立独立的横版 16:9 艺术图解析与独立缓存链路，优先拉取真实横版背景图（TMDB / 豆瓣横版剧照 / 站源横版图与手动刮削背景图），不再直接将竖版海报裁切显示。
  - 修复协议相对地址（`//...`）被误判为本地路径的问题，并补齐并发加载代际防串图保护、缓存失效回调排空及隐私空间严格隔离。
- **修复播放器开启右上角常驻进度与时间显示时的偶发卡顿**：
  - 将播放器右上角常驻时钟与进度浮层（`alwaysClockSurface`）从动态 Auto Layout 栈式重排改为纯手工 frame 布局，并缓存等宽字体、总时长属性串与分钟级文本，消除每秒 1Hz 播放心跳触发整页 `viewDidLayoutSubviews()` 重排导致的偶发掉帧。
  - 同步优化 HUD 显隐过渡时的时钟几何快照与右上角 ClearLogo 避让联动，避免淡入拉伸或重叠。
- **修复「网盘配置」页点击打开「统一配置中心」卡死问题**：
  - 将统一配置中心 11 张网盘卡片的折叠详情区（含 `UITextView` 与二维码面板）改为按需懒加载，默认打开页零同步创建 TextKit 2 输入控件，彻底消除 push 瞬间主线程卡顿与 Auto Layout 约束冲突。
  - 将站源配置中心沙盒文件扫描、JSON 凭证注入审计全部下沉至后台并发线程，并新增批量上下文复用、深层 JSON 递归深度与文件体积上限保护以及快速双击防护；同时保留手动校验失败时已粘贴/输入的未保存草稿。

## 下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.8.20-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.8.20-ios14-unsigned.ipa`。

## 验证范围

- CI 构建提交：[`38451004`](https://github.com/Pilipala9919/MarcoMovie/commit/38451004f9fe1911a0deb227a4eb87b4c9e28109)
- CI 全量验证记录：[Run #50581541538](https://github.com/Pilipala9919/MarcoMovie/actions/runs/50581541538)（4/4 全部通过：离线护栏与 50 项 iOS Python 回归测试、iPhone/iPad 横竖屏模拟器实测与全套 `MarcoIOSCore` Swift 单测、Xcode 27 主包与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 安装包 SHA-256

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.8.20-ios-iphone-ipad-unsigned.ipa` | 66187006（iOS 15.0+ 主包，推荐） | `35dc44af2285f1064ea4013bbf05ae806a35d54c26fb0e467f29af42de448da5` |
| `MarcoMovie-0.8.20-ios-unsigned.ipa` | 66187006（iOS 15.0+ 主包，同字节兼容文件名） | `35dc44af2285f1064ea4013bbf05ae806a35d54c26fb0e467f29af42de448da5` |
| `MarcoMovie-0.8.20-ios14-unsigned.ipa` | 68722285（iOS 14.0+ 兼容包） | `9dff922f6e1b78539c9082bb0fa5d63d57b723846ab07ae782e89ba3ca63b426` |
| `MarcoMovie-ios-v0.8.20-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
