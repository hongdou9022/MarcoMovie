# AL14 本地复验（不对生产执行）
以下均从 CloudTV 仓库根目录，在已有开发环境执行。不得重置真实 8787 或个人应用；测试 Worker 只绑定回环、出站默认拒绝。签名口令、证书私钥、真实凭据、目录明细不进证据包。

```powershell
git status --short --branch
Push-Location web
npm.cmd run typecheck
npm.cmd run test:integration
node tests/android-library-wire.mjs
node tests/library-identity-capacity.mjs
python -X utf8 tests/library-identity-restore.py
Pop-Location
$env:MARCOMOVIE_BUILD_TOOLS = Join-Path $env:ANDROID_HOME 'build-tools\35.0.0'
$env:MARCOMOVIE_JDK = 'C:\Program Files\Android\Android Studio\jbr'
$env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2 -XX:+UseSerialGC'
python -X utf8 scripts/build_android_mobile.py
python -X utf8 scripts/build_android_tv.py
python -X utf8 docs/client-upgrade/android-library/al14-identity-matrix.py mobile
python -X utf8 docs/client-upgrade/android-library/al14-identity-matrix.py tv
python -X utf8 scripts/check_public_content.py
python -X utf8 scripts/sync_readme_versions.py --check
python -X utf8 scripts/test_readme_sync.py
git diff --check
```
`web/tests/library-identity-capacity.mjs` 捕获本地 D1 SQL 与请求；每日场景是模型。真实 CF CPU/计费在授权前留空。物理备份单独在临时目录中造数；不要指向共享数据库。

## 自有视频与回环测试
已有 `build/al14-lab` 中的本机夹具可直接复用。首次搭建时，以下命令只在无现有文件时使用。CA 脚本会拒绝覆盖已存在的信任上下文；测试私钥不可移出本机。使用 ffmpeg 生成自有测试图和连续音频，下面是能产生同类 ≥65 分钟移动画面的样例，不是原文件哈希的复刻。
```powershell
python -X utf8 docs/client-upgrade/android-library/al14-prepare-fixture.py
ffmpeg -n -f lavfi -i testsrc2=size=320x180:rate=15 -f lavfi -i sine=frequency=440:sample_rate=44100 -t 60 -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac build/al14-lab/minute.mp4
ffmpeg -n -stream_loop 65 -i build/al14-lab/minute.mp4 -t 3900 -c copy -movflags +faststart build/al14-lab/long.mp4
python -X utf8 docs/client-upgrade/android-library/al14-package-qa.py mobile
python -X utf8 docs/client-upgrade/android-library/al14-package-qa.py tv
```
启动 `web/tests/al14-device-host.mjs` 需要从安全本机提示输入或生成仅本次的合成账户口令，放到进程变量 `AL14_SYNTHETIC_PASSWORD`，不要写入命令历史或日志。不使用真实网站口令。长播工作端口 `TEST_PORT=18950`、`TEST_MEDIA_PORT=18951`；启动后从指定测试设备分别做 `adb -s <已核实serial> reverse tcp:18940 tcp:18950` 和 `adb -s <已核实serial> reverse tcp:18951 tcp:18951`。用 `/qa/control?mode=...` 配置合成故障，数据只保存在本机，其他设备正在测试时请用不同的回环 Worker 与媒体端口。原包与隔离包的 DEX/所有 SO 应逐个相等。
```powershell
# 若需要更新，必须读回已有隔离包，验证其 SHA 匹配上次报告；不会安装到正式包名。
python -X utf8 docs/client-upgrade/android-library/al14-verify-install.py --replace-owned --prior s3 --phase l2 --kind tv --keep-qa-data
python -X utf8 docs/client-upgrade/android-library/al14-device-native.py tv login
python -X utf8 docs/client-upgrade/android-library/al14-device-native.py tv play
python -X utf8 docs/client-upgrade/android-library/al14-frames.py tv --label final --minutes 60
```
对手机换成 `mobile` 并仅使用既有默认 MuMu；TV 仅本轮既有 CloudTvPlayback30。不通过切换到用户个人包、修改 ABI、关闭 Android JIT 或清除个人资料规避失败。原生发出声音和发生画面变化都要取证；仅页面跳转或安装成功不算实播。真机未参与始终写未验证。

## AL14 隔离计量与双端复测（不操作共享站或生产）
从仓库根目录执行。先按日期及 SHA 查看 `al14-evidence/current-gates.json`。每个设备只能有一个遥控/触控所有者，不要在当前任务进行时重启设备脚本。只读索引可随时重算：

```powershell
python -X utf8 docs/client-upgrade/android-library/al14-client-settings-budget.py
python -X utf8 docs/client-upgrade/android-library/al14-update-results.py
```

在新生成的临时空库检验，以下不接收真实 D1 路径：

```powershell
python -X utf8 web/tests/library-layout-compat.py --capacity --related full
python -X utf8 web/tests/library-layout-compat.py --capacity --related media
python -X utf8 web/tests/library-identity-restore.py --fresh-db
python -X utf8 docs/client-upgrade/android-library/al14-settings-traffic.py
python -X utf8 docs/client-upgrade/android-library/al14-episode-transition.py
python -X utf8 docs/client-upgrade/android-library/al14-regression.py
```

设备驱动：`al14-fault-origin-check.py` 只检验本地故障源的媒体响应，不代表原生播放器通过。早期隔离包实播后，`al14-post-long-run.py` 按前一版自有包 SHA 更新两个隔离包，执行 180 秒设置请求观测、播放器故障和操作。`al14-joint-device.py` 在独立的新库测试同账号双端；`al14-latest-endurance.py` 只在两端前置设备任务都结束后回到独占的 Worker，记录最新正式载荷 60 分钟的音频、变化像素、前台进程、设置 GET 和备用字节。每个脚本都区分未通过/未完成；不要人为改写已有 JSON 让下一门运行。首轮使用 `--run r1` 的后置任务及对应的 joint、endurance 输出文件不得覆盖重跑，应另用隔离工作副本及新的测试文件名。仅复制报告和脱敏 JSON，不共享临时账户、CA/签名密钥、订阅链接、日志原件或媒体。



## 完播边界修复版
在 web/ 运行 `node tests/android-library-wire.mjs`；覆盖两个独立 Java 客户端到真实本地 Worker/D1。完播新版的正式原包验签：`python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label terminal`（根目录）。已有深度故障/联调包固定在各自 SHA，一小时及后续自然切集使用 `al14-latest-endurance.py --candidate terminal --wait-minutes 100`，忽略已标记 superseded 的旧排队文件；启动前确保没有仍在运行的 coordinator，测试标签不可覆盖。阶段状态只读 `latest-endurance-terminal.json`，采样为 `frames-final-{mobile,tv}-r3.json`。两个端点自然切集的实际 Worker 事件、上集完播次数、下集真实进度均保留在 naturalEnd。


### AL14 / 精确清除选中的版本与单集
根目录运行 `python -X utf8 docs/client-upgrade/android-library/al14-history-clear.py`；从 web/ 运行 `node tests/library-edition-clear.mjs`。

### AL14-S3 / 日期范围例外和旧回归分账
原两端各 4 个实测反例，修复后各 10/10 宿主 JVM；另保留原 39 身份输入。命令：python -X utf8 docs/client-upgrade/android-library/al14-date-wire.py --label after。详见 al14-evidence/date-wire-{before,after}.json。未在实体手机、平板、TV 或可信供应方实播日期例外。 既有 47 项运行 al14-regression.py；原回归保留不删除。两套原签名路径 dist/ 在新版构建后会更新，原完播门包已冻结，不能把旧 60 分钟套给新版本。

双向实证（非设备实播）：手机和 TV 生产 Java 的日期映射结果被直接送进独立本地 Worker/D1。手机上集 41 秒，TV 能读回同一集；TV 下集 93 秒，手机回读仍是两条独立进度，同主体/版本/来源，重放幂等。命令：从 web/ 运行 node tests/library-date-crosswire.mjs。

### AL14 统一恢复入口/当前环境
最后整阶段 S1 本地通过。日期例外修复后有独立 JVM 及 Worker/D1 双向回读；S2/S3 四维与完整纠错编辑、S4 逐项、S5/S6 均未整阶段放行。旧回归 45/47。较早候选的设备实测只按 SHA 引用。原生手机重试在进入登录前进程退出，不继续反复清装；ARM32 TV 长播由原测试继续。日期修订的 AAPT CRC 异常以及 JBR 21.0.8 的两端实际退出已留证，另一套已安装 JDK 21 的原脚本结果单独核验。**下一条命令（仓库根目录）：** `python -X utf8 docs/client-upgrade/android-library/al14-resume.py`。该命令只刷新报告，不占用设备、不部署。

04:07 设备门已提前返回，毋须等到原定时间：ARM32 旧候选 0～10 分钟 11 个有效音画点，约 660 秒的设备采样命令失败，应用后查仍前台，不能定性为崩溃或整小时通过。MuMu 同名卡选择夹具修正后，隔离包登录前原生退出，停止循环清装。 最后完整通过 S1 本地。读取各包和未决门槛：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`。

### AL14 日期阶段／实物与阻塞
本轮最终断点（非最终验收）：日期版手机 0.7.35(135) 正式脚本及独立 v1/v2/v3、CRC、zipalign、双 ABI 核验均过，SHA 607cb8d5b6a080c23d4701ed01a21fa1a47d82ff4f021f60d87b0e225d0d1e2f。TV 日期版未产出：在 JBR 21 和 Microsoft JDK 21、BT35/36 上见宿主进程原生异常，最后为 D8 的 JVM 原生访问异常。现存 dist/ TV 是较早 0.7.26(138) 候选 2ac0aadc66e8bcfb8e1bc04f3b21861c7994880e349d8731dec5cba35d20b82d，不是日期版。没有降低校验或安装到个人应用。 最后整阶段 S1 本地；S2/S3 功能与四维归属、S4 恢复、S5 灰度预算、S6 均未完成。不能把宿主不稳解释成业务崩溃。恢复入口：`python -X utf8 docs/client-upgrade/android-library/al14-resume.py`；在稳定构建环境下一条实际开发命令：`python -X utf8 scripts/build_android_tv.py`。
