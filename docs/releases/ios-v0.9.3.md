# Marco Movie iOS / iPadOS 0.9.3（构建号 131）

发布日期：2026-12-25。

## 主要修复与优化

- **全内核通用画中画（4 层解码器全覆盖）与无画中画切后台极速秒恢复**：
  - 新增 `MarcoSampleBufferPiPEngine` 与 `MMMpvNativeBridge` 纯 CPU 帧提取管线，为 `AVPlayer`、`libmpv` 硬解、`libmpv` 软解及增强管线全部打通系统级画中画（PiP）；后台自动停用 Metal GPU 呈现并切换至纯 CPU `vImage` BGRA 缩放与双语精译字幕烧录，彻底杜绝 iOS 后台 GPU `0xdeadfa11` 强杀。
  - 未开启画中画切到其他 App 再返回时，新增 `<40ms` 本地代理回环健康探测、`35s` 短暂退后台瞬断保护窗口与 `<0.25s` `fastReopenCurrentResolvedStream` 原流精准定位快重连，消除切回前台长时间缓冲或连接失败问题。
- **起播速度、缓冲吞吐与解码能力全面跃升**：
  - `LocalHeaderProxyServer` 升级 `k+1..k+3` 并行分片预取窗口、主分片 `1.0` 最高优先级抢占与 `12` 路主机连接复用；`NetdiskRangeProxyServer` 并发流控与首包响应全面提速。
  - `libmpv` 启用独立异步音视频解码预读队列（`vd-queue-enable=yes` / `ad-queue-enable=yes`）、A17 Pro / M3+ 硬件 AV1 解码识别及 `videotoolbox,videotoolbox-copy,auto-safe` 零延迟无缝回退，大幅缩短起播耗时并提升高码率 4K / HDR / 60FPS 吞吐。
- **全新按需「模块管理」中心（3 大核心引擎调度 + 12 项扩展模块）**：
  - 新增纯 Foundation `MarcoModuleManager` 与设置中心「模块管理」页面（同时打通源配置中心与播放器报错页一键直达），内置 MPV 多源协议防断流包、CAS / Deband / 暗部清晰 GLSL 着色器包、多声道人声动态压缩 DSP 包、非标 HDR 映射校准包、Python 高阶爬虫兼容库、防盗链请求头伪装包、JS / DRPY / CatVod 语法补丁包、TVBox CSP JSON / MacCMS 免网关本地转译包、HLS 去广告增强指纹库、深度嗅探蜜罐过滤包、港台字幕地道简体转换包及 IPTV 直播多协议与频道归并包。
  - 支持「一键安装推荐套件」、SHA-256 完整性校验、原子落盘热生效、预设档位切换、自定义 JSON 模块导入与第三方 HTTPS 模块仓库订阅。
- **实时 AI 双语精译引擎、可拖拽悬浮 AI 伴侣窗与多场景一键 AI 工具集**：
  - 新增 `RealtimeAiSubtitleTranslator` 非取消并发微批队列与播放进度滑动窗口抢占调度，实现真正的播放中实时双语精译与日语/中文字幕地道润色。
  - 将播放页 AI 导览、情绪策展等全屏遮挡弹窗重做为可自由拖拽、可展开、可贴边收纳的悬浮窗 `CinemaFloatingAiWindowView`（窗外点击 100% 穿透回视频控制层），并在播放页、详情页与搜索页新增剧情速览、同好片单、播放故障诊断及自然语言智能搜片等一键实用能力。
- **软件更新「版本更新日志」独立精排子页面、首页无缝下拉刷新与 iPad 日间模式对比度修复**：
  - 将软件更新页原先的原始文本弹窗升级为原生推入式子页面 `ReleaseChangelogViewController`，内置 `ReleaseChangelogDocument` 结构化解析器、日/夜间 WCAG AAA/AA 高对比度色板、真实悬挂缩进特性卡片、行内代码芯片、自适应流式版本徽章与 SHA-256 一键复制资产卡片。
  - 修复首页下拉刷新时大屏沉浸式海报与 ClearLogo 艺术字闪烁丢失再重载的问题，实现新旧内容就地平滑过渡；修复 iPad 日间模式下收藏按钮与毛玻璃胶囊变白看不清的问题。

## 包信息与下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.9.3-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.9.3-ios14-unsigned.ipa`。

## 验证范围

<!-- publish-after: 2026-12-28T17:20:00Z -->

- CI 构建提交：[`a8c10df5`](https://github.com/Pilipala9919/MarcoMovie/commit/a8c10df56c541e93d16463277f99e7ffa2cbffce)
- CI 全量验证记录：[Run #51815679898](https://github.com/Pilipala9919/MarcoMovie/actions/runs/51815679898)（4/4 全部通过：离线护栏与 50 项 iOS Python 工程及打包测试、429 项 `MarcoIOSCore` Swift 单测 + iPhone / iPad 横竖屏三形态模拟器 38/38 全量实测、Xcode 27 主包构建与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 文件校验（SHA-256）

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.9.3-ios-iphone-ipad-unsigned.ipa` | 68079101（iOS 15.0+ 主包，推荐） | `dbd3b2af2b06e858b830e72cafb27825625affb457535a91b0a8cad73295a68f` |
| `MarcoMovie-0.9.3-ios-unsigned.ipa` | 68079101（iOS 15.0+ 主包，同字节兼容文件名） | `dbd3b2af2b06e858b830e72cafb27825625affb457535a91b0a8cad73295a68f` |
| `MarcoMovie-0.9.3-ios14-unsigned.ipa` | 70647694（iOS 14.0+ 兼容包） | `bf9578a5d15e29250cd545ac677bbd224c97649527ed2c056af5ff3b76b2a8c9` |
| `MarcoMovie-ios-v0.9.3-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
