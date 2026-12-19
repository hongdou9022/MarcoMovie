# Marco Movie Android TV 0.7.26

发布日期：2026-12-19 · 版本代码 `138` · 适用于 Android 6.0 及以上的 32 位 ARM 安卓电视与盒子（`armeabi-v7a`）。沿用正式签名，可从现有正式版无缝覆盖升级并保留本地配置、账号与收藏；安卓手机和平板不使用此安装包。应用不内置任何影视资源。

> **重要升级说明**：本次版本切换至全新在线更新通道（`android-tv-ota.json` + 官网代理直连），老版本（`≤ 0.7.25`）会收到升级提示但需前往官网通过夸克或百度网盘手动下载覆盖安装；覆盖升级至 `0.7.26` 后，自下个版本起恢复应用内与官网网盘同步直连更新，GitHub Release 延迟 72 小时同步公开。

## 核心更新

- **全新双通道 OTA 升级 + 云端远程公告与强升门禁**：
  - 应用内更新通道切换至 `android-tv-ota.json` 与 `/movie/ota/` 官网代理路线。
  - 新增 `RemoteNoticeManager`（复用 `shared/java` `RemoteNoticePolicy`），支持按版本定向下发一次性公告或不可关闭强升门禁；纳入 `MainActivity.isOwnModalDialogShowing()` 防止遥控器焦点切换漏键，并在强升时自动关闭既有账号面板、选源框与扫码气泡，确保更新页清晰操作。
- **播放 / 搜索 / 详情大屏交互全面改版**：
  - 新增真实解码参数播放详情弹窗（`TvPlaybackDetailsDialog` / `TvPlaybackTelemetry`）、播放器「更多」整合面板（`TvPlayerMoreSheet`）、单色高清规格徽章包（`TvMediaBadgePacks`）、详情页侧滑选源抽屉（`TvDetailSourceDrawer`）、跨源观看历史智能合并（`TvCrossSourceHistoryMerger`）、在线搜索联想（`TvOnlineSuggest`）与软解缩略图预览帧提取（`TvSoftwareFrameExtractor`）。
  - 支持首页片库自动展开，并增强硬件解码能力探测（`TvHardwareCapability`）。
- **蓝光 ISO / BDAV M2TS 播放与直播收藏加固**：
  - 新增蓝光/DVD ISO 本地代理挂载与 BDAV M2TS 流提取（`BlurayIsoProxy` / `BdavM2tsExtractor`），并在退出时自动释放未活跃租约。
  - 全面加固直播收藏分组步进、数字键换台清除收藏上下文与退回聚焦恢复，以及模态弹窗/二维码气泡期间遥控器防按键穿透。
