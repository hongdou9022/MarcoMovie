# CT-34　Android 模型功能退役

## 范围

手机和平板已移除 `AiAuthManager`、`AiBetaGate`、`AiAssistantService`、`AiCinemaCopilot`、`AiSubtitleTranslator`。同步去掉内测口令与登录回调、模型地址和密钥、远程找片与问答、字幕翻译、设置搜索和播放器按钮。原实现使用 Java 代码，未发现另需移除的 Android 专属依赖、权限或资源包。

不删除用户已有文件、凭证、缓存或历史。旧模型配置不再被 Android 的设置表读取、导出或接收。保留日志里的旧口令及密钥脱敏规则，避免旧错误信息泄露。跨平台签名和发码工具保留。

## 保留行为

- `Prefs` 的 `CLEAN_SEARCH_TITLE` 仍使用旧存储名 `ai_clean_search`，它只控制本地标题处理。普通搜索、影片资料和播放器可独立运行。
- `MobileDetailScreen`、`MobileSettingsScreen` 和 `MobileHomePage` 统一使用 0 表示本地净化、1 表示原名。读到旧值 2 时按本地净化展示，备份导入也归一到 0。修正了历史卡片原先与详情页开关含义相反的问题。
- `PlaybackControls` 保留内封或外挂轨和在线字幕两页。在线检索、本地导入、编码转换与 MPV、Media3、系统播放器挂轨继续可用。由 `OnlineSubtitleDanmakuService` 校验选择序号、播放代次与剧集身份。换集、选择新字幕、手动关闭或退出时，旧下载不得覆盖新选择。
- `UiWidgets` 保留导入脚本前的本地风险提示。`AiWex` 属于网盘插件目录，保持兼容。

## 电视与第三方边界

核对 `android-tv/src/main` 和 `shared/java`，没有对应的原生模型认证、找片、问答或字幕翻译路径。本项未改 TV。两端内置的第三方 `assets/local_danmaku/engine.js` 仍包含环境字段 `AI_MODEL` 等，模型地址指向 `disabled.invalid`，密钥默认为空，未发现上述 Android 功能向它传入模型配置。该引擎承担弹幕匹配，保留原包。

## 隔离验证

在工程根目录使用本机 JDK 17 与 Android 35 编译桩运行以下脚本。未访问模拟器、真机、用户账号和真实网盘，未构建或发布 APK。

| `android-mobile/tests/` 下的脚本 | 本轮结果 |
| --- | --- |
| `run_ai_beta_checks.py` | 沿用入口名，Android 改跑 `MobileAiRetirementChecks`。32 项通过，包括两端源文件扫描、设置备份、按钮消退、本地净化、异步字幕取消和轨道去重。另保留的跨平台工具自测也通过。 |
| `run_mobile_ui_redesign_checks.py` | 343 项通过，含直达播放页、旧作者入口退场、独立账号页、字幕标签和历史集名。 |
| `run_mobile_bugfix_wave2_checks.py` | 112 项通过，保留作者页二维码校验，验证设置及索引无赞赏入口。 |
| `run_mobile_feedback_4features_checks.py` | 53 项通过，含手填剧名检索字幕和设置搜索。 |
| `run_ios_077_parity_checks.py` | 27 组通过，含线路切换、恢复与直达播放。 |
| `run_mobile_detail_primary_button_checks.py` | 去除旧授权桩，复用测试上下文的偏好方法后整组通过。 |

本项未将上述结果扩大为全仓通过。初跑 `mobile_five_issues` 的字幕用例通过，非视频源筛选用例未通过。另有搜索分组用例未通过。修订搜索边界后，五项反馈 184 项、问题回归 38 项、界面回归 344 项通过。参见 [CT-36](ct36.md)。
