# Marco Movie iOS / iPadOS 0.9.0（构建号 128）

发布日期：2026-12-23。

## 主要新增与优化

- **三合一物理卡包与全网盘授权**：将订阅源、直播源与 11 家网盘整合为悬浮堆叠卡包，支持双指连续捏合缩放间距、当前订阅源自动置顶标星、直播源独立启停开关及点击上浮弹窗与阻尼回落；11 家网盘统一支持弹窗扫码登录与唤起官方 App 授权，修复迅雷网盘网页登录滑动问题，网盘目录支持按文件类型分组排序，并新增网盘 Cookie 随 WebDAV 加密同步。
- **独立盘搜中心与片源播放加固**：新增独立「盘搜」页面归集站源内网盘搜索线路，源导入、源管理与配置中心支持自定义分组与修改备注；升级 CatPaw 运行时（ES2023 兼容、60 秒冷启动预算、多分类站点聚合、HLS 分片修复与百度网盘 4K 原画续传），支持当剧独立记忆倍速及切后台回前台静默自动续播。
- **无字高清海报、多源评分与演员资料库**：升级无字高清海报拉取管线，结合 TMDB 无字图库、豆瓣多候选池与本地 OCR 剧名过滤消除海报文字与艺术字重叠，修复首页海报简介闪隐；新增烂番茄、IMDb、Metacritic、Trakt 等多源评分矢量徽章与 API 线路配置，以及高清写真轮换、中文拼音/角色名对齐与三列作品墙的演员资料库。
- **AI 多账号卡包、`danmu_api` 弹幕与界面焕新**：AI 模型与账号配置升级为可自定义优先级排序的多账号卡包卡片，修复 AI 搜字幕、AI 搜弹幕与字幕精译实机链路；弹幕系统支持接入自定义 `danmu_api` 网关并优化双遍描边渲染；焕新液态玻璃品牌气泡菜单、丝滑全屏搜索动效、小卡片资源库、图文设置中心与更新页，并将小窗播放页「下载」移至「正序」右侧。

## 包信息与下载

- iOS 15.0 及以上（含 iPhone Duo / iPad）选择 `MarcoMovie-0.9.0-ios-iphone-ipad-unsigned.ipa`。
- iOS 14 选择 `MarcoMovie-0.9.0-ios14-unsigned.ipa`。

## 验证范围

<!-- publish-after: 2026-12-26T15:15:00Z -->

- CI 构建提交：[`f66ec75c`](https://github.com/Pilipala9919/MarcoMovie/commit/f66ec75caee13908c8e66aa6074594ad006ee65a)
- CI 全量验证记录：[Run #51357925322](https://github.com/Pilipala9919/MarcoMovie/actions/runs/51357925322)（4/4 全部通过：离线护栏与 65 项 iOS Python 回归测试、iPhone/iPad 横竖屏模拟器实测与全套 `MarcoIOSCore` Swift 单测、Xcode 27 主包与 Duo 姿态旋转测试、Xcode 16 iOS 14.0+ 兼容包构建验包）

## 文件校验（SHA-256）

| 文件 | 大小 / 说明 | SHA-256 |
|---|---|---|
| `MarcoMovie-0.9.0-ios-iphone-ipad-unsigned.ipa` | 67465720（iOS 15.0+ 主包，推荐） | `b3d2871d7d319435db02ebe744cf82d8842a04372ec4f421d54e6769fcf9a775` |
| `MarcoMovie-0.9.0-ios-unsigned.ipa` | 67465720（iOS 15.0+ 主包，同字节兼容文件名） | `b3d2871d7d319435db02ebe744cf82d8842a04372ec4f421d54e6769fcf9a775` |
| `MarcoMovie-0.9.0-ios14-unsigned.ipa` | 70007549（iOS 14.0+ 兼容包） | `262b269c09d1c2f23c6d2d77fd65f829ae9d2f38dec5dcc6cad7cad891f04475` |
| `MarcoMovie-ios-v0.9.0-source.zip` | 见 Release 页 | 对应主线提交完整源码包（精确字节与 SHA-256 见对应 GitHub Release 发布页） |
