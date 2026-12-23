# CloudTV 设置复核

对照[当前演示](settings-review.html)与当前仓库原生 Android 设置。手机、平板共用 MobileSettingsScreen，电视以 SettingsScreen 的 tv*Rows 为准。追踪可见入口、偏好写入、运行时读取和网站托管条件。下文行号对应本次工作树。未执行外部片源、联网更新、投屏、清理或设备实测。演示里的模拟按钮不作为原生功能有效的证据。

## 优先修正的开关与说明

| 平台与项目 | 核查结果 | 建议 |
|---|---|---|
| 手机、平板 · DLNA 无线投屏 | MobileSettingsScreen:2326 写 CAST_ENABLED，MainActivity:3885–3919 在非 TV 设备停止接收服务。PlaybackControls:8441–8506 调 DlnaCastClient:1350–1366，发送端不读这个开关。 | 移除手机上的接收开关，保留播放器投屏。TV CastScreen:44、91–92 的接收开关有效。 |
| 手机、平板 · 搜索片名净化 | MobileSearchPage:3437–3439、3566 仍需 AiBetaGate 解锁，只整理结果标题。EpisodeNameCleaner:314 使用本地规则。 | 解耦后保留为「净化搜索结果标题」。当前未解锁时开关无效。 |
| TV · 默认倍速 | SettingsScreen:1196–1220、PlaybackControls:850–851、3945–3949 将长期默认值恢复到 1.0×。同一部剧连播会话可临时调速。 | 改为说明，去掉长期倍速选择。 |
| TV · 解码组件 | SettingsScreen:1337 附近打开组件信息页，未提供演示里的自动、系统、内置三选一。 | 只读查看，保留独立的「解码方式」。 |
| TV · 直链分块缓存与视频缓存上限 | SettingsScreen:1320–1337 只有一个 MEDIA_CACHE_MB 容量选项，0 即关闭。TV 总缓存管理是另一项。 | 两个演示控件合为一个，默认 256 MB。另保留自动清理策略。 |
| TV · 方向键快进时长、确认键暂停、搜索分组、左侧筛选栏、起播失败自动切核、全局角落信息 | 在 TV 原生对应设置分组中未找到这些独立选项。播放中能执行某个动作不代表可以改键或改默认值。 | 从原版对照稿移出，若要新增单独立项。TV 进度与时间沿用「外观与遥控」。 |
| 两端 · 媒体库由网站统一下发 | web/worker/src/media-settings.ts:61–96 只接受 TMDB、MDBList 和评分配置，TV 目前只取 TMDB。Emby、AList、网盘、Bangumi / Trakt、媒体徽章均不在这个协议里。 | 保留「规划中」标识。切换到只读前保留本机管理路径。TMDB、MDBList 区分跟随本机、网站启用、网站停用。 |
| 两端 · 旧手工订阅和导入 | MobileWebsiteSources:7 与 TvWebsiteSources:7 均固定网站模式。TV SourceController:2324 旧刷新直接返回，2856 直播导入转入账号页。 | 不补回旧入口。账号里的「刷新订阅和设置」仍有效。 |

## 原版有用但演示缺失或过度简化

| 分组 | 值得保留的能力 | 依据 |
|---|---|---|
| 账号与设备 | 网站线路按直播源、点播线路分开，标出当前线路和不支持的来源。唯一刷新入口覆盖订阅、设置和元数据。仅有冲突时展示网站值与本机值、选择保留版本。 | MobileAccountPage:191–243、325–373，CloudTvMobilePanel:22–74，TvAccountPage:190–240、318 起 |
| 历史与续播 | 保留单集续播冲突、离线记录合并、管理网站观看记录的路径，放历史页或冲突提示。网站历史可选择保留或同时清除分集进度。无需恢复多端同步总菜单。 | CloudSyncDialog:1144–1148 仍调用 ViewingLibrary.show，ViewingLibrary:397–429、548–554。来源纠错和换线检查点额外要求协议 v2，当前不默认展示。 |
| 播放与手势 | 手机补回按影片独立跳过记录、清零全局片头片尾、分区长按、每种状态信息的锚点和偏移、跟随控件隐藏、艺术字位置与大小。TV 按剧管理规则和按集打点。 | MobileSettingsScreen:1180–1294、1700–1809，TV SettingsScreen:1220–1270 |
| 字幕与弹幕 | 字幕预览应可调水平偏移、字号、底距、字重及样式。弹幕补时间偏移、滚动／顶部／底部开关、屏蔽规则与自定义服务管理。在线字幕原来分别管理 ASSRT、OpenSubtitles 凭据。 | 手机 PlaybackControls:6456–6473、DanmuSettingsPanel:41–58、766–783、MobileSettingsScreen:1959–1970，TV SettingsScreen:1356–1425 |
| 搜索与直播 | 手机片源分组支持命名、编辑、删除、选用，跟随当前目录。直播卡顿换源支持关、3、5、8、10、15 秒和自定义，默认 5 秒。EPG 可配置和清除地址。TV 补片库视图与搜索源核验，核验只应针对当前可用来源。 | MobileSearchPage:641–790、3605–3635，MobileSettingsScreen:5268 起，LiveQualityPolicy:34–51，SourceController:2878–3001，TV SettingsScreen:992–1036 |
| 存储与关于 | 手机按图片与首页快照、边播边存视频、推荐与评分缓存分项清理，另保留清搜索记录。TV 补自动清理、容量策略。个人记录独立确认。关于仍只有版本和软件更新。 | MobileSettingsScreen:2708–2829，TV SettingsScreen:1707–1815 |
| 局域网 | Spider 网关要能查看运行地址、设备名和访问凭证，按需开启。TV 手机遥控与账号配对分属不同服务。 | 手机 SpiderGatewayDialog:35–60、174、295，MainActivity:3946 起，TV SettingsScreen:1481 起 |

## 设置值和适用条件

- **电视专属数值**。搜索并发是 2、4、6，等待时间为 10、20、30 秒。默认音轨为智能、优先中文、优先原声。响度为关、+4、+8、+12 dB。当前演示套用了手机或示例档位。见 TV SettingsScreen:1072–1086、1270–1291、1380–1403。
- **手机默认值**。跨源历史合并、自动跳过片头、默认弹幕、HLS 分片修复、来源扩展原版默认为开，HTTPS 插件限制默认为关，直链缓存默认 256 MB。演示初值有偏差。见 MobileSettingsScreen:986–1065、1095–1124、1433、1974–1987、2452，PlaybackController:6193–6224。默认值核对不等于建议放宽插件限制。
- **播放条件**。MPV HDR 和 Anime4K 需要对应内核与硬件，TV HDMI 直通还需接收设备支持。兼容音频解码和 AAC 优先仅作用于 Media3。直链缓存不覆盖全部直播和 HLS。自动跳片头依赖可匹配资料，画中画依赖系统能力。没有匹配条件时应标明原因。
- **扩展引擎**。两端 CloudTvManagedSites:29–53 和网站来源筛选先限制可用线路。来源扩展总开关对托管 CSP 有实际影响。Python、JS 兜底、CatPaw 还取决于来源类型、引擎路径与设备能力，不宜默认认定全部失效。无匹配来源时折叠或禁用。
- **本机清理与网站删除**。手机 MobileSettingsScreen:2811–2828 的提示声称清除云端记录。CloudSyncDialog:231–270、418–422 只看到本机清空与发送已有任务，ViewingLibrary:308–311 未在此处新增网站删除操作。不要用这个入口承诺清空网站历史。恢复默认也要另核范围，MobileSettingsScreen:2428 只清 mobilePrefs，核心播放偏好还使用 a.prefs。
- **外观保持原版**。手机和平板保留两组八项和九个专题。TV 保留自己的外观与遥控，导航名称编辑、壁纸配置与硬件降级不能用简单列表代替。见 MobileSettingsScreen:666–866、MobileHomeSections:54–102 和 TV SettingsScreen:1481–1696。

## 复测建议

用隔离账号、测试设备和合成记录，分别验证投屏发送与接收、设置冲突选择、片头规则优先级、本地与网站历史清理范围。按手机、平板、电视各自支持的内核检查可用性，重启后回读偏好。未对原库、原生代码或演示页面做修改。
