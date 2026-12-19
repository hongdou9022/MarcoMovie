# Marco Movie iOS / iPadOS 0.8.18（构建号 125）

发布日期：2026-12-19。

## 主要新增与优化

- **灵动丸 3D 切卡手感与展开扇形弧度全面优化**：
  - 卡片滑动松手切到队尾改为连续 C² 三次贝塞尔 3D 轨道动画，按松手瞬时速度动态缩放回落时长，消除松手瞬间停顿与卡片层级 Z 轴穿插，支持连续快速滑卡无缝衔接。
  - 灵动丸展开态卡片间距收窄为更紧凑的排布，并同步增大整体弧形展开角度与手势提示胶囊安全间距，视觉层次更舒展跟手。
- **全新悬浮快捷搜索框与多维选源能力**：
  - 单击搜索按钮弹出 Liquid Glass 液态玻璃悬浮搜索框，顶部自带上拉手（`拉手`），向上一拉即可丝滑展开为完整搜索页；支持横竖屏安全区防遮挡与 iPad 外接/悬浮键盘适配。
  - 新增 **固定源分组**（支持增删改查，并与公开/私密空间数据隔离）与 **单次选源**（支持一键单源直搜、临时多选多个站源搜索，以及将临时组合一键存为固定分组），悬浮框与完整搜索页双端同步切换。
- **新增在线搜索字幕功能与多站 API 配置入口**：
  - 播放器字幕菜单新增 **「在线搜索字幕…」** 独立面板，支持 **ASSRT 射手网**、**OpenSubtitles**（选定字幕时才按需下载，避免浪费免费额度）及 **自定义字幕 API**，下载后直接加载至当前播放画面。
  - 同步在播放器与 **「设置 → 弹幕与字幕 → 在线字幕站 API 配置」** 保留统一配置入口，密钥存放在系统 Keychain 并按私密空间隔离，同时加强重定向与内网地址安全校验及流式解压上限保护。
- **修复 iPhone Duo 展开竖屏顶栏偏移、站源播放兼容与本地上传问题**：
  - 修复 iPhone Duo 展开态竖屏时顶部导航栏与 Logo 按钮下移遮挡内容的问题，与系统状态栏（时间/Wi-Fi）自然对齐。
  - 针对饭太硬、放牛娃等主流站源及夸克/网盘播放进一步加固兼容，修复特定场景下提示 `unrecognized file format` 或无法起播的问题，并修复选择本地文件后点击上传无响应的问题。
- **应用内更新通道升级**：
  - iOS / iPadOS 应用内更新通道切换至独立 OTA 清单（`updates/ios-ota.json`）；本次 `0.8.18` 从旧版升级请前往官网网盘手动覆盖安装（保留原有配置与收藏），升级到 `0.8.18` 后的后续版本将在官网首发同步支持应用内直接检测更新。

## 下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.8.18-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.8.18-ios14-unsigned.ipa`。

## 验证范围

- CI 构建提交：[`bdccc071`](https://github.com/Pilipala9919/MarcoMovie/commit/bdccc071cb42984494527d264d44d561c4ef99b5)
- CI 全量验证记录：[Run #50442987317](https://github.com/Pilipala9919/MarcoMovie/actions/runs/50442987317)（4/4 全部通过：离线护栏与 32 项 iOS Python 回归测试、iPhone/iPad 横竖屏模拟器实测与全套 `MarcoIOSCore` Swift 单测、Xcode 27 主包与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 安装包 SHA-256

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.8.18-ios-iphone-ipad-unsigned.ipa` | 65917081（iOS 15.0+ 主包，推荐） | `5f11757e2792554ffcf18dc3ccb6a01771592dee003d5bdffec5cfc8e8226fcf` |
| `MarcoMovie-0.8.18-ios-unsigned.ipa` | 65917081（iOS 15.0+ 主包，同字节兼容文件名） | `5f11757e2792554ffcf18dc3ccb6a01771592dee003d5bdffec5cfc8e8226fcf` |
| `MarcoMovie-0.8.18-ios14-unsigned.ipa` | 68456265（iOS 14.0+ 兼容包） | `1cf9fc1a5bd3ce51b3af2ddb7f425c8af39721135ed4cac1e27f9bcb7cb0a855` |
| `MarcoMovie-ios-v0.8.18-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
