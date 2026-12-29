# CT-125 Android TV 连续播放弹幕选源

接 [CT-124](ct124.md)。基线 `75e3a5e4`，共享样本 `e1e8eae3`。TV 端的全隐藏处理见 `1db3d8f5`，跨窗复查和宿主回放见 `5888e00c`。按相反顺序回退。未改播放主控制器、焦点导航、账号协议、版本或更新通道。

## 行为

- [播放页](../../../android-tv/src/main/java/com/cloud/movie/tv/PlaybackControls.java)只为自动内置匹配接入跨窗复查。保留原首轮顺序和直链首轮比较。已绑定的手选、直链比较分支、本地文件和自配服务不参加跨窗自动切换。
- [分段缓存](../../../android-tv/src/main/java/com/cloud/movie/tv/DanmuSegmentCache.java)在现有播放时钟上识别正在播放、已加载的 30 秒窗口。位置计入用户偏移，平滑插值只用于绘制。预取完成不会提前比较，真正进入预取窗时也能收到通知。暂停、拖动、筛选变化或关闭会取消旧比较。
- [选源器](../../../android-tv/src/main/java/com/cloud/movie/tv/TvDanmuPlayback.java)保留晚到的完整匹配目录。首窗足够时立即交付。当前窗按类型和屏蔽规则过滤后，零条允许任何有内容的可信替代，1 至 29 条要求候选至少 30 条且达到当前两倍，30 条及以上不补查。只安装通过检查的一个会话及其已取到的窗口，清掉原布局，失败保留原轨。
- 先复用同集目录，每窗每种筛选最多试两个其他页面。首轮和后续共享一次补充目录预算。早期目录中断或失效时，按需重取主目录，五分钟内最多一次。按集在内存保留最近八组屏蔽规则对应的类型和窗口记录，淘汰后再次使用较早规则可能重新比较。沿用原有分段失败退避和平台限流。
- [目录匹配](../../../android-tv/src/main/java/com/cloud/movie/tv/TvDanmuMatch.java)要求原候选经完整目录确认，节目、已知年份、分集或期号、日期、分段和附文一致。排除重号、特殊剪辑、日期缺失造成的冲突和已知时长矛盾。只有正片字样、缺少可核对坐标的电影等继续用原轨。目录通常未给完整时长或剪辑时间码，同名同集且无冲突的标签仍不能证明实际音画逐秒相同。
- 三类全部关闭会阻止自动预热、匹配、取窗、拖动补取和预取，不写总开关和手选偏好。保留已挂载会话，重新开启一种显示类型后从当前位置恢复。手动搜索入口仍可用。

## 离线复测

在仓库根目录用 JDK 17、已缓存 Android 36 和依赖运行。共享表只由 [播放测试](../../../android-tv/tests/run_tv_danmu_playback_checks.py)读取。

```powershell
python -B -X utf8 android-tv/tests/run_tv_danmu_playback_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_match_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_provider_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_runtime_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct46_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct56_checks.py --frames
python -B -X utf8 android-tv/tests/run_tv_danmu_ct101_checks.py --compare-ref 1348bd7f
python -B -X utf8 android-tv/tests/run_tv_danmu_render_checks.py --compile-android
python -B -X utf8 android-tv/tests/run_danmu_checks.py
```

| 检查 | 结果 |
| --- | --- |
| 连续播放及[共享表](../../../scripts/fixtures/ct125/reselection.json) | 11 组逐一调用生产判断并跑连续窗口。只挂载一次，A 首窗 45 条，A 下一窗 2 条，B 下一窗 80 条。目录同步和慢到均只取 A0、A1、B1。29 对 30 和 57 保留，29 对 58 切换。 |
| 保护条件 | 慢请求中快进、回调到达前暂停或换集、账号代次变化、私密模式、手选、时长冲突、目录重号、屏蔽和类型变化均通过。全隐藏零自动请求，恢复测试只取当前位置一次。 |
| 真实绘制入口 | 64 MB JVM 堆下用虚拟 View 时钟驱动实际 `DanmakuView.onDraw`，收到播放窗口 0、1、3。窗口 1 已预取，暂停不触发，隐藏跳过窗口 2。CT-101 历史与当前对照均通过。 |
| 其他 | 匹配 106、目录 186、CT-46 共 149149、CT-41 共 4184、引擎 386 项均通过。TV 全量 Java 编译、两套 JSON 运行时、脚本模拟和 CT-56 回环服务与绘制队列通过。 |

宿主以假目录、内存数据和本机回环服务验证。未访问真实来源、操作账号、制作安装包或连接设备。Android 6/7 低内存真机的帧耗时、遥控焦点和真实跨平台剪辑偏移仍需设备验证。

## 同版本和时间轴补验

基线 `f82c5c7f`。在上面的播放测试中读取 [16 组共享时间轴样本](../../../scripts/fixtures/ct125/timeline.json)，将字段放进两侧的分集行。先交付 A 首窗 45 条，进入 A 的 2 条窗口后才放行完整目录，候选 B 同窗有 80 条。原逻辑在 `duration` 分别为 5400 和 5300 时仍切换，完整目录明确返回空列表时还会重搜。

- TV 内置候选分别保存目录提供的年份和时间轴字段。完整目录必须按页面、节目、明确年份、分集坐标及版本信息确认已播放的预览。删除、空列表、同页换版和重复行存在冲突时保留原轨。只有查询中断、目录未完成或已确认目录过期，才允许按原预算刷新。
- 版本、剪辑、时长、片头、偏移和时间轴标识按字段名及值核对。字段顺序可不同，单侧缺失、单位字段不同、时间数值无效均拒绝换轨。窗口回包补充的信息也要一致，后续空回包不会抹去早先证据。未提供附加属性时仍要求同节目、同年、分集或日期与分段可信。规则只约束自动内置跨窗替换。
- 16 组通过，3 组切至 B、13 组保留 A。另跑 12 个保护反例，覆盖双方缺年份、只有正片字样、同日不同期、日期单侧缺失、目录删项或否认、同页不同剪辑、时长单侧缺失和无效偏移等。首轮与手选对照、原 11 组密度样本以及上列 9 组离线检查全部通过。

本次仅比较 TV 目录和窗口实际交给 Java 层的信息。没有改动打包脚本、请求参数、存储格式及其他平台。未在真实平台核对各自能返回哪些字段，目录以外的剪辑差异仍需实片验证。
