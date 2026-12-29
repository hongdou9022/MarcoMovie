# CT-129 Android 手机和平板播放器交接

基线 `4c02b0c4`。生产改动限于 `MobileInlinePlayer`、`PlaybackController` 和新增的 `MobileRecoveryTarget`。未修改弹幕、同步、共享测试脚本、版本或更新渠道。

## 进度保存

回归先行提交为 `27072a28`。在小窗交出播放器时，若解码器已播放到 71,200 毫秒，最近一次定时采样还停在 70,250 毫秒，原代码会先保存 71,200，再在清理界面时保存 70,250。两次位置差超过强制保存的去重阈值，旧采样可能覆盖新进度。

唯一有意改变行为的提交为 `c525c510`。小窗先从仍归自己所有的播放器保存一次，交出后只清理界面。无法复用播放器时由正常退出路径保存。重复退出已关闭的小窗不会重新提交旧采样。回归断言写入序列只含 71,200。

## 重构范围

| 提交 | 保留的约束 |
| --- | --- |
| `df529711` | 小窗按关闭状态、加载序号和播放器实例核对回调。全屏区分页面会话、当前播放器和延迟重试。换掉待接管对象时沿用已有清理方法，保留接收方仍使用的租约。 |
| `faf3c60f` | 五处全屏重试在排队时记录选中线路与剧集，执行前复核页面代次、会话和选择。提前结束后的续连仍等 450 毫秒，连接波动后仍等 500 毫秒。内核回退仍先尝试原地替换。启动要求播放器页面存在，重试仍允许页面暂时为空。 |
| `859df988` | 小窗和全屏共用卡顿与错误后的候选筛选，沿用原排序和同集匹配。卡顿时小窗按原选集排序，全屏按解析结果排序。已尝试、匹配不唯一或无权自动切换的线路均跳过。只有实际选定后才记录换线。 |

小窗快速切集仍等 800 毫秒并校验账户、页面、解析序号和选择。暂停、拖动、前后台、卡顿预算与直播专用重试沿用原策略。

## 本机验证

在独立工作树加载 JDK 17，使用已缓存的 Android 和 Java 依赖。下列检查通过。

- `python android-mobile/tests/run_mobile_player_handoff_checks.py` 执行 84 项断言，涵盖播放中和暂停时往返、转交后迟到的完成回调、相同播放器再次绑定、切集、退出、重试、画中画、释放、租约及进度写入。
- 用 `android_compile_support.compile_real_android_sources` 编译真实移动端 Java 源码和相关共享源码。运行 `MobilePlaybackPolicyChecks`、`MobilePlaybackBugfixChecks`（134 项）、`Batch1MobileChecks`（27 项）。涵盖原选集和解析结果标签不同、继承已尝试线路及不提前写入换线记录。编译仍提示缺少 Kotlin 枚举注解、弃用 API 和未检查操作。
- `run_mobile_history_startup_checks.py` 的 218 项历史启动检查及 CT-44 回调、CT-53 查找、CT-61 续期回归通过。`run_mobile_flight_episode_checks.py` 通过 56 项，`run_mobile_vod_recovery_checks.py` 通过 25 项及切集时序检查。
- 同目录的 `run_inline_detail_refresh_checks.py`、`run_inline_library_seek_checks.py`、`run_playback_line_selection_checks.py`、`run_mobile_route_io_checks.py` 通过。`python scripts/test_cloudtv_player_lifecycle.py mobile` 通过，256 次切换退出后无待处理切换，256 次前后台切换后无停止期间的刷新。

交接夹具直接提取生产方法与监听器片段并编译，使用内存中的消息队列、页面、解码器、解析和历史写入替身。断言覆盖进度提交决策及传入值，不验证真实存储落盘。未制包，未连接设备、个人服务或原站。真实画中画切换、屏幕旋转、解码器与渲染表面的衔接仍需设备验证。
