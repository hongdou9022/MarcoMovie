# CT-135　TV 首播、区间恢复与换线取流

2026-12-29，基线 `f6635013`，仅 Android TV。**在本机回环复现了一条可导致 `Invalid NAL length` 的错位读取路径。[CT-115 新装首播](ct111-116.md#android-tv-60)当次缺少响应和输入记录，原因仍未确定。** 本次正常样本在三个独立宿主 JVM 各首读、重读一次，6 次均完成解析。未运行 Android 系统、解码或长播。

## 出错时读到了什么

[专项测试](../../../android-tv/tests/TvFirstPlayChecks.java)复用 [CT-127](ct127-tv.md#最初提交的宿主回归) 的 473 字节合成 MP4。以真实 HTTP 套接字取代内存响应，使用项目固定的 Media3 1.10.0 `OkHttpDataSource`、TV `MoviePlayer.ChunkedProxyDataSource`、`DefaultExtractorInput` 和 `Mp4Extractor`。每个 JVM 先走两次正常输入，再注入错误。以下偏移均从零算起。

| 服务器行为 | 基线 | 修复后 |
| --- | --- | --- |
| 请求 `bytes=0-`，206 返回 0–464，随后 `bytes=465-` 返回 465–472 | 正常 | 每次恰好两个请求，解析到 473 |
| 第二个 206 缺少 `Content-Range`，只这一次改发同文件 362–369 的 8 字节，首字节为 FF | 错位数据交给提取器，读 4 字节后 `pos=peek=469`，抛出 `Invalid NAL length` | 拒收第二次响应。在 465 重开，三次请求依次为 `0-`、`465-`、`465-`，完整解析 |
| 仍发送上述坏数据，但声明区间和长度完全正确 | 损坏样本应失败 | 两次请求，仍在 469 抛出同一解析异常，未重试或跳过该 NAL |

宿主直接检查异常的 `dataType=MEDIA`、`contentIsMalformed=true` 和错误常量 3001。映射见 [Media3 的异常处理](https://github.com/androidx/media/blob/1.10.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/ExoPlayerImplInternal.java#L847-L853)。没有启动完整 ExoPlayer 或捕获设备的 3001 回调。正常负载是提取器夹具，无法证明硬件能解码。

## 输入和恢复边界

- **Range。** 原来无效的 206 可能被当成普通响应，后续请求也会覆盖已知总长。按 RFC 9110 §14.4 检查单区间格式、重复头、首尾、总长和已声明的正文长度。总长可从 `*` 变为已知。回环文件仍支持向下对齐的区间，按差值跳过前缀。200 整体回退由 [OkHttpDataSource](https://github.com/androidx/media/blob/1.10.0/libraries/datasource_okhttp/src/main/java/androidx/media3/datasource/okhttp/OkHttpDataSource.java#L298-L319) 跳过一次。首读越界 `0-7/7` 共两次请求，后段总长 473 变 472 时共五次请求后失败，沿用原重试上限。
- **限定长度与退出。** 只请求 465–472，错位、重复范围、仅覆盖前四字节和声明八字节但分块传输只给四字节均失败，每例一个请求。请求超过实际尾部可读取剩余字节，正好位于尾部的 416 仍可结束。另复现 200 整体回退在跳过时遇到 EOF，已经开始的传输缺少结束通知。按 [DataSource.open 契约](https://github.com/androidx/media/blob/1.10.0/libraries/datasource/src/main/java/androidx/media3/datasource/DataSource.java#L43-L60) 在打开失败后也关闭内层数据源，重用时没有遗留传输。
- **缓存中断。** 本机显式注册合成源，依次经过 TV 数据源、`LocalProxy` 和 `MediaDiskCache`。524,317 字节文件在上游写出 262,181 字节后断开。基线和修复后均从首个不完整块补取，上游只收到 `0-16777215` 和 `262144-`。这是上游块边界，不能据此推算播放器已读位置。逐字节核对输出、三个落盘块和新缓存实例重读，后两次重读没有上游请求。
- **错误回填。** 基线会把带局部范围头的 200 写成完整小文件。已有首块时，缺失范围、改变总长、区间与长度冲突、416 回退再次给无范围的 206、200 总长变化均能进入输出。现阻止错误正文和缓存写入。另测分块传输在声明的 17 字节之后多发 8,175 个零，缓存只交付区间内字节，从 262,161 继续取，重读与原片一致。并行读和夸克预读也检查区间。
- **换线与切集。** 同一 URL 通过 `X-Line` 选择两个等长输入，原缓存只按 URL 取键，B 读到 A。现用 URL 和实际转发的请求头计算摘要，头名忽略大小写，排除代理自己管理的 Host、Range、Accept-Encoding。A → B → A 只回源两次，三次内容对应正确。旧的 URL 单键块不再命中，留给原容量管理淘汰。换头可能减少复用，URL 和有效头完全相同的上游原地换片仍无法仅靠此键识别。
- **过期分片。** 三次注册的清单都让首段编号为 1，分别实际收到 403、404 和新片字节。前两次从异常取回请求地址校验归属。模拟活跃时长 59,999 毫秒不续，60,000 毫秒允许一次，关闭或切换后旧地址无权续。没有给清单和普通分片增加 Range 或额外重试。控制器异步重解析另由已有回归检查，未实际运行站点解析器。

## 复验

Windows、JDK 17.0.21、Java 8 目标，Android 类由宿主替身提供，SDK 字段为 23。以指定工作树为当前目录，逐项执行。[独立入口](../../../android-tv/tests/run_tv_first_play_checks.py)会生成样片、独立临时缓存和三个 JVM。输出中的 `Invalid NAL length` 来自保留的损坏对照，三次均应出现 `PASS CT-135`。

```powershell
. ../.android-env/Activate.ps1
python -B -X utf8 android-tv/tests/run_tv_first_play_checks.py
python -B -X utf8 android-tv/tests/run_tv_playback_diagnostics_checks.py --host-only
python -B -X utf8 android-tv/tests/run_tv_segment_renewal_checks.py
python -B -X utf8 android-tv/tests/run_al11_single_range_checks.py
python -B -X utf8 android-tv/tests/run_tv_preview_range_checks.py
python -B -X utf8 android-tv/tests/run_script_proxy_checks.py
python -B -X utf8 android-tv/tests/run_local_proxy_checks.py
python -B -X utf8 android-tv/tests/run_hq_upgrade_checks.py
```

末两项使用 `android-tv/build/generated` 中的资源类。没有现成构建时，本次使用 TV 测试工具 `android_compile_support.generate_r_java` 扫描 TV 与共享 Java 源码生成宿主用的 `R.java`。临时目录限定在本树 `android-tv/build`，串行运行。保留 Kotlin 注解、弃用和未检查操作的编译提示。脚本代理精简类路径初次编译缺少 `KMappedMarker`，改用 OkHttp 的按名多值接口后复测，无需新增依赖。

CT-127 宿主 195 项及 API 23 回调依赖扫描 1,814 类、分片续期 94 项、单 Range、预览区间、脚本代理 56 项、本地代理 93 项和高清缓存 120 项通过。没有改 UI、声音、会话恢复门槛、版本或签名。未制包、安装或接入外部线路。

## 仍待联调

沿用[设备采样方法](ct127-tv.md#如何判读一次运行)，Android 6.0 新装、同片重播、切集换线及分片过期均需保留当次请求区间、返回区间、传输量和提取器位置。按准备代次、请求号和异常身份关联，避免用后来补发的成功请求替代当次证据。两小时音画、退出释放、续播由主会话另验。家庭电视仍按[现行清单](待验证.md#play)回填。
