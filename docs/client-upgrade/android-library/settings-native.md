# SET-01～06 · Android 原生设置重排

> 网盘与影视元数据的现行入口和授权规则见 [CT-22](ct22-drives.md)。下文记录 12 月 23 日的设置重排。

2026-12-23，基于[设置演示](../design/settings-review.html)、[入口核查](../design/settings-audit.md)与[待办](TODO.md)。仅修改 Android 手机／平板和电视。保留原生主题、布局控件、偏好键和默认值，未迁移用户数据。未修改网站、协议、版本清单或发布通道。

## 平台与验收

| 平台 | 原生入口和差异 | API 30 隔离模拟器观察 |
| --- | --- | --- |
| 手机 | MobileSettingsScreen 单栏，搜索经 MobileSettingsIndex 定位，播放与手势保留原有播放器设置 | 竖屏进入设置，独立账号打开网站登录表单，关于显示 v0.7.35 和更新入口 |
| 平板 | 复用移动工程的自适应双栏和触屏交互，保留原有设备条件 | 横屏 1920 × 1080、240 dpi，两列八组。外观显示跟随系统、经典蔚蓝、100%、灵动胶囊、9/9 首页栏目。搜索 DLNA 无设置项 |
| 电视 | 独立 TvSettingsRegistry 和 SettingsScreen，左侧分类、右侧内容，保留遥控、播放提示、壁纸、HDMI 和播放器工具栏 | 方向键走到最后一组并进入内容，当前版本 0.7.26，有新版时更新行显示目标版本。回到账号可打开登录表单。欢迎页复测无多端同步按钮 |

## 变更与边界

- SET-01 独立账号页集中管理线路、订阅刷新、登录设备和设置冲突。删除重复的设置入口与配对跳转。保留网站观影事件和历史操作，来源纠错等高级操作仍受协议版本限制。电视首次使用引导改为网站订阅流程。
- SET-02 网站接管的字段只读，手机和平板按 TMDB、MDBList、评分分别处理，电视读取 TMDB。未托管时保留本机配置。Emby、AList、网盘等不在现有网站协议内，继续本机管理。
- SET-03、06 隐藏隐私空间与 AI 入口，旧 AI 解锁状态不再开放功能。旧数据和底层实现未整体删除，清理见待办。
- SET-04、05 保留各端原有外观、播放、字幕弹幕与搜索能力。局域网保留蜘蛛网关。普通 DLNA 沿用播放页发送和电视接收，设置页无开关。已有用户明确禁用接收时，可在电视投屏页恢复。手机遥控配对是独立能力。
- 存储与关于保留缓存和记录管理。关于仅有版本与更新。已移除设置内的备份恢复、联系、诊断入口。

## 验证记录

两端分别执行 `python -X utf8 scripts/build_android_mobile.py` 和 `python -X utf8 scripts/build_android_tv.py`。使用 Build Tools 35.0.0，移动端 API 35、电视 API 36。下表为本地开发签名候选，非商店发行包。

| APK | SHA-256 |
| --- | --- |
| MarcoMovie-0.7.35-android-mobile-armeabi-v7a.apk | `725acde1e4e809361fdff1894039348a1be48923310356949440a039581c869a` |
| MarcoMovie-0.7.35-android-mobile-arm64-v8a.apk | `4c6440d74ad21dfe5a42891cf6ccd338f3c8a8debae483100a01591e4be20191` |
| MarcoMovie-0.7.26-android-tv-armeabi-v7a.apk | `dfb5d277d46c628b9eb55242e643bfec25a367d7c607a3ca57e6c4838a35173b` |
| MarcoMovie-0.7.26-android-tv-arm64-v8a.apk | `c022a888798da7323c58c205bec3d96f41624abf3e657474a7a3f39b8ae3ed4e` |

- 通过的宿主检查采用 `python -X utf8 android-{mobile,tv}/tests/run_<名称>_checks.py`。两端均通过 cloudtv_account、cloudtv_client_flow、cloudtv_dialog_ownership、cloudtv_field、cloudtv_snapshot、cast_search_picker。移动端另通过 mobile_feedback_4features、ai_beta，电视通过 tv_settings_layout、m6_integration。公共内容与 README 版本检查通过。
- 综合回归未全部通过。mobile_ui_redesign 已通过设置索引检查，后续失败于 MobilePosterTransition 海报转场。tv_ux_optimization 已通过分类检查，后续要求 12 键而现有现代点播工具栏为 11 键。tv_overhaul_acceptance 修正旧包名路径并用 UTF-8 输出复跑后，停在首页 ClearLogo 与详情主按钮断言。本次未改这些界面行为。
- 设备验证使用同一全新模拟器切换屏幕配置，安装 armeabi-v7a 包。未实测 ARM64 或实体设备、真实账号切换、网站下发与冲突、投屏链路、缓存删除、在线升级和全部偏好持久化。版本号未递增，更新入口可能指向与本候选不同的线上版本。
