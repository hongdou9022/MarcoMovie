# CT-30、CT-32 电视端弹幕、遥控回拖与播放稳定性

MuMu #3 的专用 QA 包 `local.al14.tv`，使用已有的王二小、菜妮丝线路。截图与脱敏记录在本机 `build/ct28/tvqa/`，按构建轮次区分。测试只用了现有账号的搜索、播放、续播和来源选择，没有修改网站配置或个人网盘。结束时恢复荐片与智能聚合，停留在首页。

## 《嫁金钗》第一集

下饭秒播，蓝光 4K 推荐线路，H.265、25 fps，时长 48:09。原开关关闭时，早期包点「重试本集弹幕」遇到直链空结果后没有继续匹配。修复后仅本集保留重试意图，界面显示「01 · 优酷 · 已加载」。00:48、01:13、01:35 及回拖到 00:44 都能看到多行弹幕。见 `tv2-retry-start.png`、`tv2-retry-status.png`、`tv2-danmu-source.png`、`tv2-danmu-left.png`。没有修改全局开关或手动绑定来源。截图只证明显示及恢复，未测量与旧版或 PandaTV 同一时窗的弹幕总数或首条耗时。

- 自动匹配以当前 30 秒窗口为准。达到 30 条即返回。预览稀疏时继续比较精确匹配，已有预览计入最多 3 个候选，完整目录读取失败仍可用预览。
- 插件直链不足 30 条时继续显示，内置候选至少 4 条且不少于直链的两倍才替换。保留本地、手选和自定义服务的优先级。切集、离开和取消后拒绝旧回调。
- 优酷分段请求修正编码后的 VID。跳转或重建落在窗口开头时，先取当前窗口，再按最长 12 秒显示时长补前窗尾部。

## 遥控回拖与资源释放

奶酪的《归途2026》第 1、2 集均实际播放，dyttm3u8、1080P、H.264。第 1 集从 02:14 连按 6 次左键到 00:45，约 2 秒后显示 00:46，稍后退出重进续到 00:53。再次连按 6 次左键，在 01:33 立即退出，重进仍续到 01:33。见 `tv-nailao-before-six.png`、`tv-nailao-six.png`、`tv-nailao-after-six.png`、`tv-nailao-resume.png`、`tv-nailao-pending-end.png`、`tv-nailao-pending-resume.png`、`tv-nailao-episode2.png`。

每次有效回拖保留本机写入，目标位置和操作类型随异步存储任务传递，支持归零。相同进程和播放代次的未发送遥控进度在最后一次操作后等待 1.25 秒，后续操作覆盖待发位置。已发事件、其他节目、单次手动定位、暂停退出和接管分别处理。主机测试覆盖 6 次写入、1 条最终待发进度与旧回执，未统计真实服务器写入次数。切线或终止失败时先解绑旧播放器，取消缓冲定时器与弹幕请求，保留当前集的重试入口。

## 线路与直播

| 场景 | 实测 | 证据 |
| --- | --- | --- |
| 荐片 | 《多喜一家人》第 1 集 VIP 线路 1080P H.264 出画，未验证原生 P2P 路径 | `tv-jianpian-playing.png` |
| 文采 | 选无表情的「文采｜秒播」，片库提示片源返回网页，无法读取影片数据，没有可进入的详情。王二小的「文才」是另一站 | `tv3-wencai-site.png` |
| Kimentanm | 4 组 122 台。CCTV1 媒体连接失败，选下一台后 CCTV2 1080P 出画 | `tv3-live.png`、`tv3-kim-cctv1.png`、`tv3-kim-cctv2.png` |
| 综合直播、智能聚合 | 单选综合直播返回列表不完整，诊断为读取提前结束（EOFException）。智能聚合可列出 122 台 | `tv3-zonghe-end.png`、`tv3-live-auto-end.png` |

## 两端 Guard 初始化

电视端曾在「最近搜索 → 嫁金钗」退出。系统记录进程 2536，状态 11。ART 报 `CallObjectMethodV` 的对象为空。线程 2921 在下饭 `WexAiJuXiaFanGuard` 构造中调用 `DexNative.getSpider`，同一线程转储里 2923 正在执行 `BaseSpiderGuard.init → JPJ.init`。见 `tv-native-summary.json`。两站初始化确有重叠，线程转储不能单独证明原生异常的根因。

两端按实际 `BaseSpiderGuard` 基类对象串行处理授权复核、凭证恢复、构造与初始化，实例锁仍负责各站日常调用。不同类加载器的独立基类和普通站点可以并行。等待受搜索预算和取消状态约束，异常退出释放锁。

新包在 #3 两次仅重启 QA 进程，分别为 16368、17815。两次均从最近搜索进入《嫁金钗》，完成 23 个来源，15 命中、2 超时、3 失败，返回 16 项。首条下饭秒播均进入第 1 集 4K 实播，进程号保持不变，未见 JNI 致命错误、未捕获异常或致命信号。见 `tv4-1-*.png`、`tv4-2-*.png`、`tv4-end-home.png`。这是两次未复现的结果，第三方插件的其他原生故障仍可能导致进程退出。

## 复验

从 New 仓库根目录运行。原 Guard 导入测试依赖各端已生成的 `build/classes.jar`，应避开正在打包的时段。并发测试只需要 JDK 和 Python，直接编译两端的 `CspGuardInit` 与 `RequestScope`。

```powershell
. ../.android-env/Activate.ps1
foreach ($suite in 'danmu','tv_danmu_provider','tv_danmu_match','tv_danmu_runtime','tv_danmu_playback','event_only_progress','event_only_outbox','tv_opening_batch','seek','tv_playback_multisource','compat','tv_playback_and_ratings','tv_stability','guard_init','guard') {
    python -X utf8 "android-tv/tests/run_${suite}_checks.py"
    if ($LASTEXITCODE) { throw $suite }
}
python -X utf8 android-mobile/tests/run_guard_checks.py
```

以上脚本通过。电视稳定性 154 项、兼容性 93 项、播放与评分 49 项、手势 39 项。弹幕引擎 364 项、提供方 64 项、匹配 89 项，运行时及实际候选选择测试均通过。两端原 Guard 导入测试各 170 项通过。并发测试两端通过，覆盖同基类站点重叠、隔离加载器、普通站点、搜索过期、取消、异常释放及重试。
