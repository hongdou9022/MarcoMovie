# CT-126　Android 解析池及时移除已取消的排队请求

2026-12-29，基线 `75e3a5e4`。快速切集或换源时，即使解析线程全忙，成功取消的等待任务也应在 `cancel` 返回前出队。其他请求保持原顺序，最近一次有效请求只执行一次。

## 饱和回归

各端测试从自己的 `PlaybackController` 取出 `PLAYER_RESOLVE` 声明和线程池工厂，与生产 `RequestScope` 一起编译。在所有线程等待放行时，连续提交并取消 128 次，每次取消返回后读队列，再加入最新请求。表中两个队列长度均在放行前读取，执行次数在放行并等待线程池结束后统计。

| 工程与本地提交 | 占满线程 | 基线队列，取消后 / 加最新 | 修复后队列，取消后 / 加最新 | 旧 / 最新执行次数，前后相同 |
| --- | ---: | ---: | ---: | ---: |
| [手机和平板](../../../android-mobile/src/main/java/com/cloud/movie/RequestScope.java#L154) `567b0a0e` | 8 | 128 / 129 | 0 / 1 | 0 / 1 |
| [TV](../../../android-tv/src/main/java/com/cloud/movie/tv/RequestScope.java#L148) `e866a1f1` | 6 | 128 / 129 | 0 / 1 | 0 / 1 |

两个专项在基线均因队列残留失败。修复后各重复 10 轮通过，每次取消后残留峰值均为 0。旧回调在基线上也没有执行。此项解决短时积压，未据此判断内存泄漏或实机卡顿原因。

## 取消与执行的边界

- 两端各自把同一个 `FutureTask` 交给 `execute` 并返回给调用者。只有成功取消且仍持有线程池引用时，才调用一次 `ThreadPoolExecutor.remove(this)`。生产池使用 `LinkedBlockingQueue`，查找单项最坏仍随队长线性增长。没有新增全队列 `purge`。
- 任务用 `volatile` 字段保存线程池引用，进入 `run` 就清空，执行中取消无需查队列。工作线程刚取走任务时，即使移除返回失败，已取消的 `FutureTask` 仍会跳过业务。继续在中断前发布取消状态，保留连接异步关闭、监听器和 `cancel(false)` 的收尾行为。没有改动原生播放器交接。
- 普通 `ExecutorService` 继续使用原有取消语义。自定义队列不支持移除或执行器另包一层任务时，业务仍可取消，无法保证包装对象立即出队。修改适用于各自工程所有经 `RequestScope.submit` 提交的任务，未调整线程数、超时或播放策略。

## 本机复验

在工作树根目录使用 PowerShell 和 JDK 17.0.21.1。两个专项只用宿主 JVM，解析器回归使用本地夹具。

```powershell
. ../.android-env/Activate.ps1
python -X utf8 android-mobile/tests/run_mobile_request_scope_checks.py
python -X utf8 android-mobile/tests/run_scheduling_checks.py
python -X utf8 android-mobile/tests/run_global_search_checks.py
python -X utf8 android-mobile/tests/run_mobile_resolver_checks.py
python -X utf8 android-mobile/tests/run_mobile_flight_episode_checks.py

python -X utf8 android-tv/tests/run_tv_request_scope_checks.py
python -X utf8 android-tv/tests/run_scheduling_checks.py
python -X utf8 android-tv/tests/run_global_search_checks.py
python -X utf8 android-tv/tests/run_tv_resolver_checks.py
python -X utf8 android-tv/tests/run_tv_artwork_loader_checks.py
```

- 两端专项均覆盖重复取消、执行中取消、有效邻项、任务异常、普通单线程执行器及线程复用。手机和平板另测不支持移除的队列和不中断收尾。TV 另测出队至运行之间的取消、清除中断标志后的取消可见性和有效任务顺序。
- 手机和平板通过调度 28 项、搜索与拼音 39 项、搜索回退 15 项、解析器 32 项、请求合并与小窗 56 项。TV 通过调度 28 项、搜索与拼音 35 项、搜索回退 15 项、单次连接超时对照、解析器 30 项和海报加载 9 个场景。
- 另用临时 JDK 夹具在 8 / 6 线程固定池各跑 32 轮。每轮混排 128 项旧请求与 17 项有效请求，4 个线程分别遍历并重复取消旧请求。每轮成功取消 128 次，队列按原序只留 17 项，放行后旧请求执行 0 次，有效请求执行 17 次。忙线程全部经 `cancel(false)` 后完成收尾，关池后提交仍抛出拒绝异常。

## 旧系统验证范围

本机 SDK 的 `android-35/data/api-versions.xml` 显示 `ThreadPoolExecutor.remove(Runnable)` 和 `Executors.callable(Runnable, T)` 自 API 1 提供。以 SDK 35 的 `android.jar` 和 Build Tools 35.0.0 的 `core-lambda-stubs.jar` 为引导类路径，分别按 Java 8 编译两个工程的 `RequestScope.java`，使用 D8 `--release` 分别指定 `--min-api 23`、`--min-api 24`，四组均生成 DEX。

仅做宿主行为、接口可用性和独立类转码检查。未构建或安装整包，未运行模拟器、Android 6.0 / 7.0 设备或真实片源，旧电视连续切集、换源的实际延迟和原生释放仍需设备验证。
