<!-- publish-after: 2026-12-22T16:10:00Z -->

# Marco Movie iOS / iPadOS 0.8.19（构建号 126）

发布日期：2026-12-19。

> **重要升级说明**：本次版本切换至全新在线更新通道（`ios-ota.json` + 官网代理直连），老版本（`≤ 0.8.17`）需前往官网通过夸克或百度网盘手动覆盖安装（保留全部配置与收藏）；升级后自下个版本起恢复应用内与官网网盘同步直连更新，GitHub Release 延迟 72 小时同步公开。

## 主要新增与优化

- **片源自带弹幕原生读取与自动合并**：
  - 完整支持站源播放响应与剧集元数据中自带的 `danmaku` / 弹幕接口地址自动识别、B 站 XML 与 JSON 多格式解析，并与弹弹play / 自定义弹幕源无缝合并展示，无需手动重复配置。
- **云端远程公告与不可关闭强升门禁**：
  - 接入与官网统一控制面联动的 `RemoteNoticeService` 与原生全屏强制提示页，支持按版本范围定向下发一次性公告或不可关闭的强制升级提示、离线缓存状态与升级后自动解锁；触发门禁时自动暂停播放、隐藏灵动丸并安全屏蔽返回/切页交互。
- **修复「首页板块排序」对齐与按钮重叠问题**：
  - 修复「首页板块排序」中「我的资源库」开关/按钮与右侧排序拖动手柄（`拉手`）重叠以及其余行控件错位的问题，统一各行垂直与水平对齐。
- **包含 0.8.18 全部体验升级（未曾公开发布的阶段整合）**：
  - 灵动丸 3D 连续贝塞尔跟手滑卡、收窄展开间距与增大整体扇形展开弧度。
  - Liquid Glass 悬浮快捷搜索框（支持上拉手丝滑展开为完整搜索页）+ 固定源分组 & 单次单选/多选站源搜索。
  - 播放器在线搜索字幕（ASSRT 射手网 / OpenSubtitles / 自定义字幕 API）与设置页 Keychain 安全配置入口。
  - iPhone Duo 展开态竖屏顶栏对齐优化、饭太硬 / 放牛娃等主流站源播放兼容加固，以及本地文件选择上传修复。

## 下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.8.19-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.8.19-ios14-unsigned.ipa`。

## 验证范围

- CI 构建提交：[`1f5a0b5d`](https://github.com/Pilipala9919/MarcoMovie/commit/1f5a0b5d7700c818b5bc5743e295dbde3a536824)
- CI 全量验证记录：[Run #50505721722](https://github.com/Pilipala9919/MarcoMovie/actions/runs/50505721722)（4/4 全部通过：离线护栏与 48 项 iOS Python 回归测试、iPhone/iPad 横竖屏模拟器实测与全套 `MarcoIOSCore` Swift 单测、Xcode 27 主包与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 安装包 SHA-256

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.8.19-ios-iphone-ipad-unsigned.ipa` | 66087456（iOS 15.0+ 主包，推荐） | `3c96505b91d83205a80d946b2ee0d622926d51ff382e95f4f056e9524a896f09` |
| `MarcoMovie-0.8.19-ios-unsigned.ipa` | 66087456（iOS 15.0+ 主包，同字节兼容文件名） | `3c96505b91d83205a80d946b2ee0d622926d51ff382e95f4f056e9524a896f09` |
| `MarcoMovie-0.8.19-ios14-unsigned.ipa` | 68629287（iOS 14.0+ 兼容包） | `16ecc07990b18a8e329ca198afe63a19c2e66d140fc3e724b8e61a3122b4813e` |
| `MarcoMovie-ios-v0.8.19-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
