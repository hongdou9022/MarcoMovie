# CT-136 · Android TV 综艺期名与弹幕时钟

2026-12-29，基线 `f6635013`。承接 [CT-119～121](ct119-121.md)、[CT-123](ct123.md) 和 [CT-125 TV](ct125-tv.md)。仅改 Android TV 的弹幕自动匹配、绘制时钟和相应测试。保留选集顺序、手选优先级、预取策略、默认样式、片源、版本和发布配置。

**修复同日多期误选和弹幕时钟提前、回跳。** 第一次检查的芒果目录中两期都有副标题，分期正确。交叉复核时只保留其中一条副标题，TV 自动选中了另一期。现已在首批结果和完整目录中拒绝这种歧义。60 Hz 虚拟时钟下，以 1.5 倍播放 60 秒节目内容，基线最早有弹幕提前 786 毫秒进入画面。相同样本修复后没有提前。后段弹幕仍受到可用轨道和字宽限制。

## 同日多期交叉复核

沿用手机端 `f0fd07e4` 的输入，独立经过 TV 的 [提供器](../../../android-tv/tests/TvDanmuProviderChecks.java) 和 [匹配器](../../../android-tv/src/main/java/com/cloud/movie/tv/TvDanmuMatch.java)。对《后会友期》2026-10-22 的两条标题分别保留或省略冒号后的副标题，得到四种组合。混合标签是离线构造的复现场景。未重新访问节目来源。

- 在 `0168a832`，仅第 1 期保留副标题时，查询 `20261022`，反序目录的 `early` 和 `match` 都误选了第 2 期。仅第 2 期保留副标题时，查询 `261022` 的匹配器返回下标 0，即第 1 期。
- 现在查询只有日期或日期加上、中、下时，同日同段、季号兼容且标有期号的另一条正片也计入候选。即使副标题使其无法直接匹配，也不能凭另一条缺副标题就确定期号。四种组合下，首批与完整目录均未自动选期。单条匹配条件未放宽。
- 四种组合分别核对第 1、2 期、第三期上和下的自动命中与手选列表顺序、原名、绑定恢复。另验同日中段、加更与正片分开、跨季排除，以及其他线路唯一提示可补第 2 期。播放回归仍保护已手选来源，未改自动补查和时间轴替换条件。

## 时钟修正

- [SmoothClock](../../../android-tv/src/main/java/com/cloud/movie/tv/DanmuSegmentCache.java) 原来把上一段取整后的外推值当作下一段起点。60 Hz 下经常间隔 17 毫秒，乘 1.5 后的 25.5 毫秒每次都进到 26。即使播放器每帧都报出正确位置，误差也会累加。
- 现在每次收到正向进度都从播放器位置重新计时。晚到的进度短暂落后时，保持上次绘制位置直到赶上。同一进度下各段倍速共用 500 毫秒墙钟时间，保留小数，只在输出时取整。暂停时取实际位置，拖动仍由原有入口重置。取段和比较使用播放器位置及用户偏移。
- 交叉复核在 [真实绘制入口](../../../android-tv/tests/TvDanmuCt136Checks.java) 固定进度 10,000 毫秒，墙钟过 2 秒后切到 2 倍，再依次报 9,999、10,000、10,500 毫秒。`0168a832` 变速后继续外推，回退 1 毫秒又触发排轨重置。10,450 毫秒的弹幕进入画面两次，10,600 毫秒的弹幕也提前出现。修复后前者只出现一次且冻结位置不动，后者未出现。
- 播放器进度相对最近正向位置回退不超过 100 毫秒时，沿用排轨原有的回退容差，不重新开始插值。回退 101 毫秒立刻按新位置计时。明确拖动回退 100 毫秒仍会清空并按目标重播。另验反复变速 20 次，起点 2,500 毫秒，前 500 毫秒依次按 1 倍 200 毫秒、2 倍 200 毫秒、1 倍 100 毫秒折算，最终停在 3,200 毫秒。暂停时变速即使没有暂停绘制帧，恢复也不计入暂停时间。
- [DanmakuView](../../../android-tv/src/main/java/com/cloud/movie/tv/DanmakuView.java) 在三类全隐藏、关闭和清空旧集时重置插值。复现条件为停在 0 毫秒、间隔两秒无绘制，再从 0 毫秒恢复。用第 3 期上 434 毫秒的时间点做单条检查，旧版三种情况均提前出现，修复后均在 0 毫秒不可见、450 毫秒显示当前条目。

| 宿主逐帧对照 | 基线 | 修复后 |
| --- | ---: | ---: |
| 60 秒墙钟，0.5 与 1.5 倍，最大时钟提前量 | 1,200 ms | 0 ms |
| 60 秒墙钟，0.75 与 1.75 倍，最大时钟提前量 | 600 ms | 0 ms |
| 60 秒墙钟，1、1.25 与 2 倍，最大时钟提前量 | 0 ms | 0 ms |
| 1 倍，十份一分钟样本 × 两种样式，提前显示次数 / 显示总数 | 0 / 6,805 | 0 / 6,805 |
| 1.5 倍，同一组样本，提前显示次数 / 显示总数 | 6,584 / 6,809 | 0 / 6,804 |

前三行按每秒 60 个时间点给出正确播放器位置。后两行按媒体时间重放一分钟，1.5 倍只经过 40 秒墙钟。每次重放独立计数，按弹幕第一次可见与其时间戳比较。纠正时钟后 1.5 倍合计少显示 5 条，排轨竞争和最后一帧的时间边界随之改变。配置的滚动弹幕最长等待仍是 600 毫秒，额外还需等到下一帧进入视口。本组最大首次可见延迟为 1 倍 583 毫秒、1.5 倍 625 毫秒。

## 目录和节目样本

仅在宿主运行已核对摘要的 [TV 内置引擎](../../../android-tv/src/main/assets/local_danmaku/engine.js)，以 Node 承载固定脚本，按节目仅放行芒果 TV 或优酷已有的公开元数据和弹幕请求。每部只搜索一次。将实际目录与同页分钟结果交给 TV 的 `TvDanmuRuntime.Catalog`、`TvDanmuProvider` 和 `TvDanmuMatch` 回代，保留分集身份，评论用行号代替。未下载正片、音频或视频。

- 《后会友期》芒果正片与沉浸版各 20 条。按正片的日期、期号和上下回代，20/20 均指向原条目。10 月 22 日第 1、2 期及 10 月 29 日第 3 期上、下各自独立。手选第 3 期下，刷新后恢复同一绑定，首分钟仍为 168 / 163 条。
- `20261022`、`20261029`、`第3期`、`1`、`20261023(加更版)`、`20261030加更版第2期`、`20261030抢鲜版第2期` 均未自动绑定。该目录没有可确认的对应加更条目，未向正片借弹幕，无法报告独立加更的密度。选集另用 CT-119 的 53 项 CMS 样本核对详情、文字选集、侧栏、正倒序及翻页，原始期名和索引保留。
- 《嫁金钗》优酷分集 30/30 回代正确。开头和 10、20、30 分钟均用同一集同一页面。临时回放程序首次未按 TV 规则把目录的 HTTP 标识规范化为 HTTPS，导致查不到样本。对齐回放键后通过，未改变应用请求逻辑。

### 每 30 秒有效量和显示量

同一行的两个数字分别对应当前分钟的前后 30 秒，按弹幕时间戳归窗。有效量为 TV 按窗口解析且通过类型和屏蔽规则的条目数。显示量为 1 倍速下首次进入画面的不同条目数。计时单位为毫秒。

| 节目和起点 | 有效 | 默认显示 | 经典显示 | 分钟请求耗时 | 数据就绪后首条可见 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 后会友期 20261022 第 1 期 | 174 / 172 | 166 / 163 | 174 / 172 | 205 | 17 |
| 后会友期 20261022 第 2 期 | 176 / 174 | 175 / 174 | 176 / 174 | 64 | 17 |
| 后会友期 20261029 第 3 期上 | 176 / 175 | 176 / 173 | 176 / 174 | 42 | 17 |
| 后会友期 20261029 第 3 期下 | 168 / 163 | 168 / 163 | 168 / 163 | 41 | 17 |
| 嫁金钗 第 1 集 00:00 | 232 / 108 | 181 / 105 | 201 / 108 | 442 | 17 |
| 嫁金钗 第 1 集 10:00 | 240 / 215 | 173 / 166 | 204 / 193 | 374 | 17 |
| 嫁金钗 第 1 集 20:00 | 244 / 191 | 173 / 150 | 208 / 176 | 377 | 233 |
| 嫁金钗 第 1 集 30:00 | 207 / 267 | 165 / 176 | 190 / 204 | 430 | 17 |
| CT-123 实测字宽 · 后会友期第 1 期 | 174 / 172 | 166 / 163 | 174 / 172 | — | 17 |
| CT-123 实测字宽 · 嫁金钗第 1 集 | 221 / 123 | 181 / 120 | 198 / 123 | — | 17 |

目录分别用时 780、600 毫秒。分钟请求为目录已有时单次脚本调用的墙钟耗时，包含平台需要的元数据步骤。表末列从加载完成的分钟起点按媒体时间计，20 分钟样本首条时间戳本身就在 220 毫秒。目录、网络和绘制分开测量，不能相加作为 TV 实播首条耗时。

[离线样本](../../../android-tv/tests/fixtures/ct136-tv.json) 共 3,772 行，全部为滚动弹幕。前八份只留相对毫秒和估算字宽，ASCII 可打印字符记半个字宽，其余码点记一个字宽。后两份取自历史 `New/build/ct122/ct123/shapes/tv-节目名.txt`，第三列为经典样式实测像素宽，第二列为默认实测宽。两轮分开计数。没有用户标识、评论正文、地址或凭证。

[回放](../../../android-tv/tests/TvDanmuCt136Checks.java) 通过真实 TV 目录、匹配、解析、分段缓存和 `DanmakuView.onDraw`，固定 1920 × 1080、密度 1.75、60 Hz、三类全开、无屏蔽词、偏移 0。默认和经典均使用生产配置。测试以虚拟时钟、画布、字宽和内存中独立的页面标识替代设备与网络。各分钟冷启动，前后相邻分钟设为空，排除前一分钟尾部干扰。峰值 61 条，未超过 TV 的 64 条预算。《嫁金钗》后段有效量充足，缩小字号和增加行数后确有更多条目可入轨，保留用户的样式选择。

## 预取、恢复和回归

- 40 次回放均在 18 秒时预取下一窗，30 秒切入时直接使用同一份分钟响应，48 秒预取后一分的首窗。冷跳到后段先取当前窗，再补上个窗口的尾部。十份样本分别在默认 1 倍下全隐藏并跳到未缓存位置，零追加请求。回到本分第 19 秒恢复滚动，再快进到第 37 秒，均有可见条目，保留会话且没有重复取数。
- 真实选源器配受控目录的 CT-125 / 132 检查覆盖 11 组密度、16 组时间轴、手选保护、慢回包切集和当前窗比较优先。180 毫秒连续拖动只取最终目标窗 10，再补 9。暂停绘制队列只有一个待执行回调。
- JDK 17、Android 36，按 TV 清单校验并复用 43 项 Java 依赖，另核对 JSON 库和 Android 编译库摘要。TV Java 编译通过，保留既有 Kotlin 注解枚举缺失警告。弹幕引擎 413 项、匹配 116 项、提供器 262 项、CT-46 149,149 项、CT-41 4,184 项、两套 JSON 运行时及脚本模拟、CT-56、CT-101 和 TV 选集检查通过。以 `0168a832` 再对照，40 次普通回放的两种倍速显示总量仍为 6,805 和 6,804，均无提前。
- 单独执行引擎 `--render-only` 的 120 帧零分配检查有波动。JDK 17 限 2 个处理器，各自启动 5 个独立 JVM 串行复测，`f6635013` 有 3 次、`0168a832` 和本次修复各 1 次报 144 字节，其余为 0。该段只测缓存取窗、快照和排轨，未调用 `SmoothClock`。完整引擎回归为 0 字节。未查明波动根因，保留原零分配断言。

在仓库根目录运行。以下使用本地依赖，节目回放无需联网。

```powershell
python -B -X utf8 android-tv/tests/run_tv_danmu_ct101_checks.py --clock-ref f6635013
python -B -X utf8 android-tv/tests/run_tv_danmu_ct101_checks.py --clock-ref 0168a832
python -B -X utf8 android-tv/tests/run_danmu_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_playback_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_match_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_provider_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_runtime_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct46_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_render_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct56_checks.py --frames
python -B -X utf8 android-tv/tests/run_tv_episode_metadata_checks.py
```

**仍需实片和设备验证。** 本轮未操作设备、模拟器或账号，没有安装包和真机帧耗时。节目时间戳能验证 TV 绘制相对播放器位置的偏移。片头、广告、不同剪辑及对白偏移仍需同线路同一版正片核对，旧电视的低内存长播和实际遥控响应另验。

## 续查 · 同行滚动弹幕的 24 像素净距

基线 `c67e86ca`。TV [排轨引擎](../../../android-tv/src/main/java/com/cloud/movie/tv/DanmuSegmentCache.java)原先把前条离屏时刻再延后 `24 / 前条速度` 毫秒，要求后条头部晚于这个时间到达左边界。后条更快时，这相当于要求前条离屏瞬间仍有 `24 × 后条速度 / 前条速度` 像素，超过规定的净距。现在保留入口检查，并按前条实际离屏时刻检查后条左边缘是否仍在 24 像素以右，等于 24 也允许。同一行两条文字匀速移动，净距最小值必在共同可见区间的一个端点。排轨、画面位置和钉住避让都先把字宽转为双精度再加画宽，避免抹去临界字宽的差异。

[引擎测试](../../../android-tv/tests/DanmuEngineChecks.java)先换回旧引擎复现失败。画宽 1920，前后条各宽 80、1360，均横移 8200 毫秒，后条晚 3459、3460、3461 毫秒进入，离屏净距依次为 23.6、24、24.4 像素。旧版在置顶占住另一行时拒绝了 3460 毫秒的后条。修复后置顶和置底均只拒绝第一种情况，钉住仍在第 4000 毫秒结束。整秒候补在 3459 毫秒仍被阻挡，3460 毫秒可进入，等待 600 毫秒可入，601 毫秒丢弃。

按 40、80、240.25、480.5、900、1360 像素六种字宽，前后条各选 6560 或 8200 毫秒，逐毫秒遍历后条进入时差，直至前条离屏。独立按两个矩形的端点坐标用整数计算净距，不用浮点容差。

| 画宽 | 总对数 | 满足净距 | 旧版误拒 | 修复后误拒 | 不安全放行（旧 / 新） |
|---|---:|---:|---:|---:|---:|
| 1280 | 1,062,864 | 673,196 | 2,253 | 0 | 0 / 0 |
| 1920 | 1,062,864 | 753,709 | 1,301 | 0 | 0 / 0 |
| 3840 | 1,062,864 | 860,567 | 513 | 0 | 0 / 0 |
| 合计 | 3,188,592 | 2,287,472 | 4,067 | 0 | 0 / 0 |

沿用上文十份样本、两种样式和两档播放倍速的 40 次离线回放。默认 1 倍、1.5 倍分别从 3277、3277 到 3279、3278，经典从 3528、3527 到 3529、3528。四组各多显示一至两条，均来自《嫁金钗》第 1 集第 10、30 分钟的估算字宽样本，实测字宽样本总量不变。各组均无提前，最高同时可见 61 条，最迟首次可见 625 毫秒，含一帧采样。保留行数、64 条预算、字幕与控件避让和原有时限。未接设备，真机效果待测。

TV Java 编译及完整引擎 429 项、CT-41 4184 项、CT-46 149149 项、CT-101 钉住争用与 216 种样式均通过。完整引擎 120 帧分配为 0。单跑 `--render-only` 仍有前述波动，串行另起 JVM 各 5 次，旧版 3 次、本次 5 次触发原 144 字节断言。临时测试副本分别在取窗、填充快照和排轨前后读取主线程分配量，两版复现的 144 字节均落在 `fillVisibleWindowSnapshot` 调用区间，`LayoutEngine.step` 区间均为 0。未确定分配来源。保持断言不变，另用 `-Xbatch` 单跑绘制 289 项通过。

```powershell
$env:JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -XX:-UsePerfData'
python -B -X utf8 android-tv/tests/run_danmu_checks.py --clearance-only
python -B -X utf8 android-tv/tests/run_danmu_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct101_checks.py --clock-ref c67e86ca
python -B -X utf8 android-tv/tests/run_tv_danmu_render_checks.py
python -B -X utf8 android-tv/tests/run_tv_danmu_ct46_checks.py
```

## 120 帧零分配检查复核

在 `ce1e04c1` 上复现并定位了前述 144 字节。Temurin 17.0.21.1+2、Windows 64 位、2 个可用处理器。HotSpot 在测试主线程把 `DanmuSegmentCache.prefixSlot` 提交给 C2 编译时，发生一次性分配。旧预热在 10 个时间点上循环 400 帧，提交编译的时机有时落入接下来测量的 120 帧。

- 用单独的诊断 JVM 关闭 TLAB，开启 JFR 的 `jdk.ObjectAllocationOutsideTLAB` 和调用栈记录。失败样本中，`fillVisibleWindowSnapshot` 调用的 `prefixSlot` 方法入口出现两个 24 字节的 `String` 和 40、56 字节的两个 `byte[]`，共 144 字节。栈顶为 JIT 编译帧，字节码位置为 -1。行号落在方法首行，不能据此把分配归到字符串哈希计算。
- 最小对照只反复调用同一个静态方法，复用一个 ID、一个空表和一个空列表。另起 5 个 JVM，调用序号从 1 开始。每次单笔 144 字节出现的序号依次是 9728、8305、9728、10752、9728，与对应编译日志里该方法进入高层编译队列的 `count` 逐一相等。此对照不执行缓存取段、列表扩容或排轨。
- 只调整[测试预热](../../../android-tv/tests/DanmuEngineChecks.java)。每轮重置排轨器，先走 4084 毫秒的起始帧，再走 4100 至 6004 毫秒、间隔 16 毫秒的 120 帧，均相对第 180 窗起点。固定预热 16 轮后独立重置并测量一轮。修正后的 JFR 对照在预热中看到相同四次分配。正式计量仍覆盖全部 120 帧的进度更新、可见快照和排轨，沿用 `deltaBytes == 0L`，不重试，不扣除任何字节。
- 用相同的生产类，交替串行启动两版各 16 个 JVM，参数为 `-XX:ActiveProcessorCount=2 -XX:-UsePerfData` 和 `--render-only`。旧版 6 次为 0、10 次为 144 字节。修正后 16 次均为 0。未切换编译策略。另在临时测试副本的第 61 帧将 `new byte[128]` 写入静态 `volatile` 字段，两次都报 144 字节失败。只在最后一帧写入 `new byte[1]` 时报 24 字节失败。故障注入和诊断参数均未写入测试入口。
- 原运行器 `--render-only` 289 项及 `--clearance-only` 通过。本次仅验宿主离线绘制，未执行带回环 HTTP 的整套测试，未访问设备。该结果只说明当前 JVM 的测量行为。

### 独立核对编译入队时机

在仓库根目录使用 JDK 17。以下最小复现只在测试构建目录生成临时类和日志。逐次分配可能也包含方法句柄初始化的其他开销。用 144 字节所在的调用序号对照 `prefixSlot` 的 `task_queued`，不同 JVM 的序号可能变化。

```powershell
python -B -X utf8 android-tv/tests/run_danmu_checks.py --render-only
$out = 'android-tv/build/danmu-check'
@'
import com.cloud.movie.tv.DanmuSegmentCache;
import java.lang.invoke.*;
import java.util.*;
public class SlotAlloc {
    public static void main(String[] args) throws Throwable {
        var mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        var slot = MethodHandles.privateLookupIn(DanmuSegmentCache.class, MethodHandles.lookup())
                .findStatic(DanmuSegmentCache.class, "prefixSlot",
                        MethodType.methodType(int.class, short[].class, List.class, String.class));
        short[] table = new short[4096];
        List<?> rows = new ArrayList<>();
        String id = "single";
        long[] bytes = new long[75000];
        int sum = 0;
        for (int i = 0; i < bytes.length; i++) {
            long start = mx.getThreadAllocatedBytes(tid);
            sum += (int) slot.invokeExact(table, rows, id);
            bytes[i] = mx.getThreadAllocatedBytes(tid) - start;
        }
        System.out.println("sum=" + sum);
        for (int i = 0; i < bytes.length; i++)
            if (bytes[i] != 0) System.out.println("call=" + (i + 1) + " bytes=" + bytes[i]);
    }
}
'@ | Set-Content -Encoding ascii -LiteralPath "$out/SlotAlloc.java"
javac -cp $out -d $out "$out/SlotAlloc.java"
java -XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation "-XX:LogFile=$out/slot.xml" -cp $out SlotAlloc
Select-String -LiteralPath "$out/slot.xml" -Pattern 'task_queued.*prefixSlot'
```
