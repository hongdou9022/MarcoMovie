# Marco Movie Android TV 0.7.29

发布日期：2026-12-21 · 版本代码 `141` · 适用于 Android 6.0 及以上的 32 位 ARM 安卓电视与盒子（`armeabi-v7a`）。沿用正式签名，可从现有正式版无缝覆盖升级并保留本地配置、账号与收藏；安卓手机和平板不使用此安装包。应用不内置任何影视资源。

## 核心更新

- **全面优化盘搜 / 剧搜 / 聚搜等网盘搜索站点的浏览、检索与播放体验**：
  - **大屏 10 英尺站内网盘搜索工作台与单源限定搜索**：针对不返回首页片单或仅带占位提示分类的纯搜索型网盘搜索源，首页不再停留在「这个分类暂无内容」，直接提供遥控器可聚焦的「在此源内搜索」「全站聚合搜索」与快捷搜片入口，点击后直接进入单源限定模式的大屏搜索页（完整复用 T9 / 全键盘 / 拼音首字母联想 / 语音 / 扫码输入，并支持一键切回全站搜索）。
  - **补齐蜘蛛加载、搜索协议与 T4 聚搜兼容**：新增 `CspEngine` 的 `Guard` 类名自动兼容、空 `homeContent` / `categoryContent` 归一化、2/3 参数 `searchContent` 与 `!quick` 回退；补齐 `okhttp3.internal.http.HttpDate` 与 `com.github.catvod.Proxy` 宿主方法；修复 `Cms.query()` 对含 `|` 管道符参数的 T4 网盘聚搜地址的 URL 规范化（避免 `URISyntaxException`），并补齐 `commonConfig` / `siteUrl` 与 `clan://` 相对路径解析。
  - **打通多级文件夹与 `push://` / 裸网盘分享起播链路**：修正 `ListingRoute.isRedirect` 参数顺序并新增目录递归环路/深度保护；优化 `push_agent` 优选排序（排除 `csp_PushShare`），在详情与播放阶段对 `push://` 及主流网盘分享链接（含天翼 `h5.cloud.189.cn`）进行有界防环路展开与 `line.playbackSite` 绑定，确保网盘搜索结果可直接正常起播。
