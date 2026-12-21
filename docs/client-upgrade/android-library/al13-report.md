# CloudTV AL13 · Android 实施与验证报告

本轮只修改两个 Android 工程及其测试、档案。分支 cloudtv，基线 b251c282。保留旧工作区，未提交、推送或部署；不实施 AL12，不改网站、数据库及配额。

## 平台结论

- 手机：默认 MuMu（API 35）安装独立包，使用正式代码，通过原生首页、搜索、详情、选集、播放器和设置入口实测。为避免覆盖个人安装，原包没有装到这台模拟器上；签名、原生库和 DEX 对照见后文。
- 平板：与手机共用 mobile APK；调节同一模拟器的可用宽度只验证视口，不算单独的平板或真机。
- TV：独立构建和验签，正式包为 armeabi-v7a；默认 MuMu 不支持。用户已另行授权本轮使用既有 CloudTvPlayback30，不新建模拟器。专用运行与双向接续只按本轮实测数据填写。
- 真实站点：在临时浏览器会话核对 127.0.0.1:8787。登录、能力、目录和退出均为 HTTP 200；库同步开启，能力 90 秒，20 个站点均为 Type 3。未运行未知插件，没有改写订阅或观影数据。以下播放证据来自隔离 Worker/D1 与合成 CMS，不是外部线路测试。

## 修复内容

1. 手机 MobileWebsiteDialog 只给网站自有弹窗绘制不透明圆角面板；保留 app-dialog 窗口识别、原生滚动列表与按钮，表单可随键盘调整。MobileSectionGroup / MobileSettingsScreen 把长入口分作主副标题，模拟器检查还发现从水平布局复用的零宽标签，已修正。没有全局更改插件弹窗或账号退出业务。
2. MobileHomePage 只移除个人并排快捷行与分类切换挂载。保留旧版继续观看横栏、“全部”历史、底部续播卡、“我的”收藏入口、隐藏过滤及按需补图。TV 首页没有改。
3. 手机/TV 的 ViewingLibrary、WatchHistory、PlaybackController、MainActivity 分开实现；手机另有 MobileInlinePlayer、MobileFloatingMiniPlayer。普通采样保存在当前账号本机，不进入待发送队列。收藏、刷新、重试不会顺带上传。首个正进度、主动暂停/退出、切集、完播、真正后台及明确意图保留。主动同步先固化正在播放的引擎位置并等待本地写入；无引擎时只提升本账号、本进程的有效采样。
4. 停用的是两端定时上传，不是本地保存、网站能力字段或其他同步。旧队列的在途、明确操作、完播、冲突、带历史锚点的工作受保护；旧版本没有标记的普通进度无法精确区分定时/暂停，保守降为本机。异常终止后不会用过时采样强推网站。配额不变：每账号收藏 500、历史 200、分集进度键 5000；同一影片/版本/集写 100 次仍只占一个键。

## 实际连播

自动下一集实测还发现：同一防抖窗口，按键名遍历有时先发新集 history、后发旧集 complete（本轮捕获间隔约 30 毫秒）。两端正式代码现只前移同来源同影片已经结算的旧集，保持其他队列优先级及在途操作；两个旧 writer 用同一复现都红，修后各通过 17 项出队/迁移/边界检查。下表分别标出排序修复前的包与重新编译的最终包。

每个合成视频超过 19 分钟。每 30 秒比较两帧，核对前台和进程；统计网站实际收到的 progress 操作，不以 HTTP 请求数或静态间隔设置推算。首笔正进度与稳定区间分开。未观测到的工况不算通过。

| 工况 | 持续时间；运动样点 | 云端修订：开始→结束 | 稳定区间进度写入 | 事件后网站分集位置 |
|---|---|---|---|---|
|90 秒／内嵌初版|630.0 秒；22/22|r2 → r2|0|ep-1 677681 ms（r3）|
|手机 60 秒／排序修复前|630.0 秒；22/22|r6 → r6|0|ep-1 721391 ms；ep-2 636952 ms（r7）|
|手机缺省／排序修复前|630.0 秒；22/22|r8 → r8|0|ep-1 721391 ms；ep-2 887103 ms（r9）|
|手机 90 秒全屏／排序修复前|629.9 秒；22/22|r12 → r12|0|ep-1 721391 ms；ep-2 889586 ms（r13）|
|手机 60 秒／最终包|629.9 秒；22/22|r23 → r23|0|ep-1 1150000 ms；ep-2 835343 ms（r24）|
|手机缺省／最终包|630.0 秒；22/22|r25 → r25|0|ep-1 1150000 ms；ep-2 835332 ms（r26）|
|手机 90 秒全屏／最终包|630.0 秒；22/22|r28 → r28|0|ep-1 1150000 ms；ep-2 838374 ms（r29）|
|TV 60 秒／排序修复前|630.0 秒；21/22|r2 → r2|0|ep-1 666389 ms（r3）|
|TV 90 秒／排序修复前|630.0 秒；22/22|r6 → r6|0|ep-1 669254 ms；ep-2 662299 ms（r7）|
|TV 60 秒／最终包|630.0 秒；22/22|r2 → r2|0|ep-1 647570 ms（r3）|
|TV 90 秒／最终包|630.0 秒；22/22|r2 → r2|0|ep-1 647341 ms（r3）|
|TV 缺省／最终包|630.0 秒；22/22|r2 → r2|0|ep-1 648084 ms（r3）|

90 秒第一轮：E01 首次正进度 1,964 ms（r2），实际暂停只写一次 677,681 ms（r3），同位置返回仍为 r3。切换第二集时先结算旧集 E01 721,391 ms，再产生 E02 历史和首个正进度 1,956 ms。第一轮之后补齐了主标题、主动同步及重启时对自身回执的处理；早期包和最终包的结果分别标明。

## 界面与其他状态

| 账号面板：前 | 后 |
|---|---|
| ![前](al13-images/account-before.png) | ![后](al13-images/account-after.png) |

| 发现页：前 | 后 |
|---|---|
| ![前](al13-images/home-before.png) | ![后](al13-images/home-after.png) |

以上为同一默认 MuMu 上的真实界面，合成账号；推荐海报可随时间变化，应比较布局和入口。逐项附加现场证据如下，未列入的场景不宣称完成。
- titleBounds："[122,254][627,292]"
- portrait-dark：{"reachable": 7, "close": true}
- outsideTapStillOnSettings：true
- panel-浏览托管线路：{"opened": true}
- keyboardVisible：true
- panel-配对电视（输入配对码）：{"opened": true}
- panel-退出此账号：{"opened": true}
- panel-登录设备：{"opened": true}
- panel-观影同步：{"opened": true}
- panel-处理设置冲突：{"opened": false}
- panel-刷新订阅和设置：{"opened": true}
- light：{"reachable": 7, "close": true, "pixels": [720, 1280], "orientation": "portrait", "fontScale": "1.0", "panelColorSample": [255, 255, 255]}
- narrow-large：{"reachable": 7, "close": true, "viewport": [580, 1000], "fontScale": "1.35", "orientation": "narrow-large"}
- landscape：{"reachable": 7, "close": true, "viewport": [1280, 720], "fontScale": "1.0", "orientation": "landscape"}
- tablet-width：{"reachable": 7, "close": true, "pixels": [1600, 2000], "orientation": "portrait", "fontScale": "1.0", "panelColorSample": [21, 23, 30]}
- keyboardVisual：{"hardwareKeyboardPrevious": "0", "reportedShown": true, "lowerThirdPixelChange": 0.0, "noCredentialsTyped": true}
- imeSettingRestored：true
- forceKill：{"beforeRevision": 9, "playingAfterRevision": 9, "afterKillRevision": 9, "same": true}
- offline：{"old": {"ep-1": 721391, "ep-2": 887103}, "whileOffline": {"ep-1": 721391, "ep-2": 887103}, "reconnected": {"ep-1": 721391, "ep-2": 914538}, "isolatedSiteOnly": true}
- favoriteWhilePlaying：{"audioAfter": true, "ops": [{"ms": 1797775149243, "operation": "favorite.add", "episode": null, "positionMs": null, "source": "mobile_or_test_fixture"}], "favoriteCountBefore": 0, "favoriteCountAfter": 1}
- refreshWhilePlaying：{"audioAfter": true, "ops": []}
- completion：{"completeOperations": [{"ms": 1797775221178, "operation": "progress.complete", "episode": "ep-1", "positionMs": 1150000, "source": "mobile_or_test_fixture"}], "progressRows": [{"kind": "progress", "rev": 17, "episodeId": "ep-2", "positionMs": 917889, "completed": false}, {"kind": "progress", "rev": 20, "episodeId": "ep-1", "positionMs": 1150000, "completed": true}]}
- settingsConflict：{"baseline": "system", "local": "light", "other": "dark", "visibleFields": 2, "choiceDialog": true}
- 跨端晚到暂停的保护：{"nativeStatus": "观影同步 · 1 项冲突待处理", "peerEventMs": 460161, "websiteStayedAtPeerRevision": 38}
- 浮窗播放中手动立即同步：{"audioAtReadback": true, "revisions": [43, 44], "acceptedProgress": [{"ms": 1797778946341, "operation": "progress.update", "episode": "ep-2", "positionMs": 498096, "source": "mobile_or_test_fixture"}]}
- accountA：{"verifiedAccount": "A", "cloudCounts": {"favorites": 1, "pinnedFavorites": 0, "history": 1, "progress": 2}}
- toggleEnabledDisabled：{"offStateObserved": true, "backOn": true}
- accountB：{"verifiedAccount": "B", "home": {"historyTitle": 1, "synthTitle": false, "pairedQuickFavorites": false, "historyAll": false}, "websiteCounts": {"favorites": 0, "pinnedFavorites": 0, "history": 0, "progress": 0}}
- onlySyntheticBDeviceRevoked：{"revoked": 1}
- revokedCurrentDevice：{"loginRequired": true}
- returnedA：{"verifiedAccount": "A", "home": {"historyTitle": 1, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": true}, "cloudCounts": {"favorites": 1, "pinnedFavorites": 0, "history": 1, "progress": 2}}
- 有历史的原生发现页：{"historyTitle": 1, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": true}
- 全部进入历史：{"screen": true, "card": true}
- 网站离线后重启发现页：{"historyTitle": 1, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": true}
- 隐藏唯一条目：{"allHidden": true, "home": {"historyTitle": 0, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": false}, "stillRetainsProgress": true, "afterExplicitConflictResolution": true}
- 关闭继续观看专题：{"historyTitle": 0, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": false}
- 重新开启继续观看专题：{"historyTitle": 1, "synthTitle": true, "pairedQuickFavorites": false, "historyAll": true}
- 私密空间：{"nativePrivateModeVerified": true, "syntheticPublicSeriesExposed": false, "visibleNativeHistoryAll": false}

本轮交接中，TV 快进并暂停后的同集锚点是 460.161 秒。手机按该锚点续播，但用旧会话再按暂停时网站没有静默被覆盖：手机原生面板显示“1 项冲突待处理”。在隔离测试账号明确选择保留云端版本后，隐藏状态正常落到首页横栏；“我的”与独立底部续播卡不是被隐藏的横栏。

显示测试中默认 MuMu 使用硬件/输入桥：系统报告已显示输入法、输入框可输入，画面底部像素没有出现真实系统键盘。本轮不宣称已验证实体电话软键盘弹起遮挡。

## 构建、签名与回归

| 正式产物（dist/） | ABI | SHA-256 |
|---|---|---|
| MarcoMovie-0.7.35-android-mobile.apk | arm64-v8a, armeabi-v7a | fa74dd600762071022638b0784095e786c972581fc2e6241cbe9708f810408d2 |
| MarcoMovie-0.7.26-android-tv.apk | armeabi-v7a | e05459bb67586395542ea1b6fbdb390d06e225988411449f56b329084dd48d5e |

两端原包及隔离包均通过开发签名 v1/v2/v3、zipalign -c 4、ZIP CRC；逐字节比对所有 DEX 和 .so：手机 52 项、TV 32 项。证书指纹、包名、版本、SDK 和隔离包哈希见 JSON。不是商店签名或正式发布。

| 自动化命令组 | 通过 | 失败 |
|---|---:|---:|
| mobile | 17 | 0 |
| tv | 10 | 0 |
| other | 5 | 0 |

计数按脚本退出码，一个脚本一组。覆盖两端 viewing refresh、云端集匹配、封面和首页、事件分类和真实入队方法；手机弹窗归属、姿态与首页补充；TV 代理内部 51 项；Web 双向 Native Java wire、Worker/D1 集成 25 项及三项公共守卫。每端 JVM 分类测试以三组连续 620 次本机采样验证队列，不等于设备播放时长。详见 JSON 中的脚本清单。

复跑：按仓库说明设置 Android SDK 和 JDK；执行 scripts/build_android_mobile.py、scripts/build_android_tv.py，再逐一运行证据 JSON 的 testScripts。Python 命令统一 python -X utf8；两项 .mjs 在 web 目录执行 node tests/android-library-wire.mjs、node tests/library.integration.mjs。

中途失败：旧 TV 断言要求打开已封闭的局域网配置入口，现分开检查代理可用与导入拒绝，未恢复进口。TV 和手机各遇到一次 D8 宿主 JVM 异常，原构建脚本限制宿主 JVM 两核及编译层级后重跑，没有改 设备目标、ABI、签名或构建标准。手机姿态用例对 CRLF 敏感，规范化读入换行后保留全部原断言；分页用例按要求补全 JDK 环境变量后重跑。

## 未验证与记录

无实体手机、平板或 ARM32 盒子结果；未在真实第三方线路播放。既有专用 ARM32 兼容测试模拟器已安装本轮隔离 TV 包，原有个人应用没有被覆盖。AL10 既有的三次 TV 崩溃在 AL11 暂未复现，根因未定，本轮不宣称已经解决。新旧轮次独立，协议夹具不作为设备运行证据。未改生产，不以历史 60/90 秒心跳数字重算新模式费用。更新 AGENTS.md、requirements.md、platform-matrix.md、acceptance-tests.md、change-log.md 与本报告。没有协议变更。

## TV 与双端接续

- 电视自动下一集：{"separateSyntheticMember": true, "completedDuringWindow": true, "nextEpisodeObserved": true, "oldBeforeNew": true, "receivedOps": [["progress.update", "ep-1", 1117387], ["progress.complete", "ep-1", 1150000], ["history.update", "ep-2", null], ["progress.update", "ep-2", 12069]], "nativeAudio": true}
- 电视真正退后台：{"revisions": [38, 39], "ops": [["progress.update", "ep-2", 26357]], "audioStopped": true}
- phoneEvent：{"episode": "ep-2", "positionMs": 353216, "revision": 30}
- phoneToTV：{"episode": "ep-2", "websiteMs": 353216, "nativeFrames": [{"seconds": 359.0, "score": 0.7341, "videoTop": 0}, {"seconds": 361.0, "score": 0.9171, "videoTop": 0}], "deltaMs": 5784, "matchesWithin25s": true}
- tvEvent：{"episode": "ep-2", "positionMs": 460161, "revision": 38, "method": "TV dedicated fast-forward keys followed by native pause"}
- tvToPhone：{"episode": "ep-2", "websiteMs": 460161, "nativeFrames": [{"seconds": 466.0, "score": 0.9344, "videoTop": 63}, {"seconds": 468.0, "score": 0.933, "videoTop": 63}], "deltaMs": 5839, "matchesWithin25s": true}
- finalPhonePause：{"episode": "ep-2", "positionMs": 460161, "revision": 38}

## 原生播放画面和片内时间码

现场截图与原始合成片中的字形逐帧对照（0.5 秒采样），不是网络上报的位置。带 HUD 遮盖的帧可能无法精确匹配，低置信度不作为接播凭据。
- 手机 60 秒／最终包 / end-unpaused：片内约 835.0 秒（匹配系数 0.932）。
- 手机 60 秒／最终包 / local-checkpoint：片内约 835.0 秒（匹配系数 0.932）。
- 手机缺省／最终包 / end-unpaused：片内约 834.0 秒（匹配系数 0.932）。
- 手机缺省／最终包 / local-checkpoint：片内约 835.0 秒（匹配系数 0.932）。
- 手机 90 秒全屏／最终包 / end-unpaused：片内约 838.0 秒（匹配系数 0.863）。
- TV 缺省／最终包 / local-checkpoint：片内约 647.0 秒（匹配系数 0.912）。
- TV 缺省／最终包 / playback：片内约 15.0 秒（匹配系数 0.904）。
- TV 60 秒／最终包 / local-checkpoint：片内约 647.0 秒（匹配系数 0.948）。
- TV 60 秒／最终包 / playback：片内约 15.0 秒（匹配系数 0.946）。
- TV 90 秒／最终包 / local-checkpoint：片内约 647.0 秒（匹配系数 0.905）。
- TV 90 秒／最终包 / playback：片内约 15.0 秒（匹配系数 0.901）。

在两个模拟器上从包管理器定位隔离安装并读取实际 APK 的 SHA-256，与待安装包一致。默认 MuMu 与专用 TV 上均仍有独立的原正式包名。

临时环境清理：{"privatePortsClosed": true, "noPersonalDataDeleted": true, "mobileOriginalPreserved": true, "temporaryTrustFilesRemoved": true, "dedicatedTvShutdownRequested": true, "tvQaRemoved": true, "defaultMuMuLeftAvailable": true, "mobileQaRemoved": true, "tvOriginalPreserved": true, "dedicatedTvDisconnected": true, "defaultMuMuStillConnected": true}
