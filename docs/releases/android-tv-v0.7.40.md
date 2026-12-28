# Marco Movie Android TV 0.7.40

发布日期：2026-12-28 · 版本代码 `152` · 适用于 Android 6.0 及以上的 32 位 ARM 安卓电视与盒子（`armeabi-v7a`）。沿用正式签名，可从现有正式版无缝覆盖升级并保留本地配置、账号与收藏；安卓手机和平板不使用此安装包。应用不内置任何影视资源。

## 核心更新

- **修复海信 VIDAA 等电视外接 eARC / ARC / 光纤回音壁被误判「未接功放」的问题**：
  - 重构并统一电视端音频源码直通能力探测（`TvHardwareCapability.probePassthrough`），兼容独立 `HDMI` / `ARC` / `eARC`、光纤/同轴 `S/PDIF`（`TYPE_LINE_DIGITAL`）以及海信 `VIDAA_TV` 等通过电视扬声器通道（`TYPE_BUILTIN_SPEAKER`）透传 AC3 / E-AC3 / DD+ Atmos / DTS / TrueHD 码流的音频 HAL，普通纯 PCM 电视扬声器仍保持默认锁定不误判。
  - 接入 Android Direct Playback 平台探测（API 33+ `getDirectProfilesForAttributes`、API 29–32 `AudioTrack.isDirectPlaybackSupported`）、老盒子 `ACTION_HDMI_AUDIO_PLUG` 粘性广播、系统环绕声手动格式及 `persist.tv.sound_output` / `persist.sys.arc_connect` 路由提示；播放期间若当前路由仅为蓝牙或有线耳机则自动抑制扬声器通道码流透传。
- **MPV 与 ExoPlayer (Media3) 源码直通链路全端打通与设置页状态透出**：
  - `MpvPlayer` 复用统一探测结果下发 `--audio-spdif`（如 `ac3,eac3`），消除此前仅认独立 HDMI 设备的重复过滤逻辑。
  - `DecoderRenderersFactory` 在开启直通且未开音效 DSP 时，当 Media3 内置 `AudioCapabilities` 漏判国产电视 ROM 或老版本系统上已验证的音频 API 码流格式时自动补齐直通能力，让 ExoPlayer 与 MPV 均能正常向回音壁/功放直出源码。
  - 设置页顶部硬件探测摘要与「HDMI 音频源码直通（Exo / MPV）」开关副标题实时展示已探测到的直通通道与编码格式（如 `HDMI eARC · AC3/E-AC3`）。
