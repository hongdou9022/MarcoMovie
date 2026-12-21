"""Regenerate a redacted evidence index/summary without editing source, relaxing a gate, or rerunning tests."""
from pathlib import Path
from datetime import datetime,timezone
from collections import Counter
import argparse,re,zipfile,json,os
p=argparse.ArgumentParser();p.add_argument('--zip-name',default=None);a=p.parse_args()
d=Path(__file__).resolve().parent;ev=d/'al14-evidence';root=d.parents[2]
def read(n):
 try:return json.loads((ev/n).read_text('utf8'))
 except (OSError,ValueError):return {}
def fmt(v):return f'{v:,}' if isinstance(v,int)else '未测'
def span(k,r):
 q=read(f'frames-final-{k}-{r}.json');xs=q.get('samples',[]);checks=[bool(v.get('audio')and v.get('samePid')and v.get('resumed')and v.get('pixelDelta',0)>0)for v in xs]
 start=q.get('initial')or{};end=(xs[-1].get('serviceSharedCounts')or{})if xs else{};media=end.get('media')or{};base=start.get('media')or{}
 progress=end.get('progressSubmitted',0)-start.get('progressSubmitted',0) if xs and end else None
 backups=sum(media.get(f'backup{i}.bytes',0)-base.get(f'backup{i}.bytes',0)for i in (1,2,3))if media else None
 hour=len(xs)==61 and all(checks)
 return {'samples':len(xs),'audioAndPixels':sum(checks),'decodedHour':hour,'minutePass':hour and progress==0 and backups==0,'progressDelta':progress,'extraBackupBytes':backups}
t=datetime.now().astimezone().isoformat(timespec='seconds');assert (root/'web/migrations/0008_library_identity.sql').is_file()
fixed=read('build-terminal.json');A=fixed or read('build-retest.json');earlierRelease=read('build-retest.json');stage='r3' if fixed else 'r2';reg=read('regression.json');store=read('al14-identity-restore.json');w=read('al14-identity-capacity.json');fd=store.get('filled',{});layouts=store.get('layoutOnlyExperiments',{});candidate=layouts.get('fullMediaIndexPrototype',{});B=layouts.get('fullOwnerIndexPrototype',{});C=read('scratch-layout-worker-media.json');net=read('settings-traffic-filters.json')
ret=candidate.get('syntheticDayCheckpoints')or[];post=read('post-long-r1.json');joint=read('joint-device-r1.json');endurance=read('latest-endurance-terminal.json') or read('latest-endurance.json');fullInstall=read('device-installs-terminal.json') if fixed else read('device-installs-final.json')
retry=read('latest-endurance-terminal-mobile-retry.json');deviceSteps={**endurance.get('devices',{}),**retry.get('devices',{})}
states={};lat={}
for k in ('mobile','tv'):
 old=read('client-window-'+k+'-r1.json');latest=read('postfix-stable-'+k+'-r1.json')
 settings=lambda m:sum(v for name,v in m.items()if name.startswith('GET /api/v2/me/settings/'))
 fault=read('faults-'+k+'-r1.json');real=read('player-actions-'+k+'-r1.json');newest=span(k,stage)
 states[k]={'APK':A.get(k,{}),'installedPayloadMatchesLatest':bool(k in fullInstall and fullInstall[k].get('releaseSha256')==A.get(k,{}).get('sha256')),'settingsCandidate':earlierRelease.get(k,{}).get('sha256'),'settingsCandidateInstalled':read('device-installs-final.json').get(k,{}).get('releaseSha256')==earlierRelease.get(k,{}).get('sha256'),'oldCandidate':span(k,'r1'),'newCandidate':newest,'naturalEnd':deviceSteps.get(k,{}).get('naturalEnd'),'baselineWindowSeconds':old.get('elapsedSeconds'),'baselineSettingsGets':settings(old.get('workerRequests',{})) if old else None,'postfix180sStable':latest.get('stableFullWindow'),'postfix180sSettingsGets':latest.get('settingsGets'),'faultCases':{x['case']:x['status']for x in fault.get('rows',[])},'controls':{label:r['status'] for label,r in real.get('cases',{}).items() if 'status'in r},'postOrchestrator':post.get(k,{}).get('status')}
 for x in fault.get('rows',[]):
  b=x.get('originDelta',{});z=x.get('samples',[])
  if x.get('status')=='RECOVERY_OBSERVED' and z:
   lat.setdefault(k,[]).append({'case':x['case'],'scriptElapsedS':x.get('totalSeconds'),'note':'includes relaunch & UI path; not switch-to-picture latency'})
gates={'lastComplete':'S1 local, not rollout','S2-S3':'partial: per-case native grouping/binding/resume/ownership incomplete','S4':'partial: every assertion in 24 cases not accepted','S5':'rollout blocked on existing-layout physical limit, migration headroom & actual cross-device event mix','S6':'not accepted; physical phone/pad/TV and trusted real provider video unavailable','siteReadOnly':read('real-service-readonly.json'),'at':t,'platforms':states,'actionTimings':lat,'joint':{'stages':list(joint.get('stages',{})),'blocker':joint.get('blocker')},'naturalEdgeRun':{k:z.get('naturalEnd')for k,z in endurance.get('devices',{}).items()},'latestRunStatus':{k:z.get('status')for k,z in endurance.get('devices',{}).items()},'capacity':{'separateDatabaseExperiment':store.get('separateDatabaseExperiment'),'oldAllocated':fd.get('allocatedBytes'),'candidateB':B.get('bytes'),'candidateC':candidate.get('bytes'),'fullCandidateWorkerSuites':{k:v.get('exit')for k,v in C.get('suites',{}).items()},'sameFileShadowLowerBound':candidate.get('sameFileShadowCopyPeakLowerBoundBytes'),'retention':ret},'settingsProjection':read('client-settings-budget.json').get('projection',{}),'hostChecks':{q:reg.get(q) for q in ('passed','failed','missing')}}
(ev/'current-gates.json').write_text(json.dumps(gates,indent=2,ensure_ascii=False),'utf8')
lines=['# CloudTV AL14 本地交付状态','',f'核对时刻：{t}。最后整阶段通过：**S1 本地**。未提交、未推送、未部署；没有把下列局部成功当成 S2～S6 验收。','', '## 完播修订：正式产物及设备证据（后续日期修订单列）','|平台|正式构建与开发签名|完播修订隔离实装|60 分钟：更早构建 / 完播修订|','|---|---|---|---|']
for k,label in [('mobile','Android 手机'),('tv','Android TV')]:
 z=states[k];artifact=z['APK'];old=z['oldCandidate'];new=z['newCandidate'];lines.append(f"|{label}|{artifact.get('version','?')}({artifact.get('versionCode','?')}), {', '.join(artifact.get('abis',[]))}, SHA256 `{artifact.get('sha256','未验')}`|{'已核对正式 DEX/SO 和隔离实装' if z['installedPayloadMatchesLatest'] else '最新包尚无实装证明'}|{old['audioAndPixels']}/61，{new['audioAndPixels']}/61 画面+音频有效样本；单片零进度上传＋零备用字节门分别 {'过' if old['minutePass'] else '未过'} / {'过' if new['minutePass'] else '未过'}|")
lines+=['','平板共用手机包，但本轮没有实体或独立平板验收。完播修订两包在 `build/al14-lab/terminal-signed/{mobile,tv}-formal.apk` 冻结；实际设备测试只对表内 SHA 有效。更新后 `dist/` 不一定是这一版。签名、ABI、CRC 与 zipalign 见 `al14-evidence/build-terminal.json`（完播修复）或 `build-retest.json`（设置修复）。TV 较早候选曾在第 16 分钟出现系统层 native crash，新的成功也不等于已证明旧故障根因。','', '## 本地计量与实际修复',f"- 主库极端文件 **{fmt(fd.get('allocatedBytes'))} B**，超 350,000,000 B 门槛；真实站库未切换。副本 B 为 {fmt(B.get('bytes'))} B；副本 C 为 {fmt(candidate.get('bytes'))} B。C 保留完整 UUID、查询始终带完整账号条件。C 的 Worker 局部/容量套件通过数 {sum(v.get('exit')==0 for v in C.get('suites',{}).values())}/6。",f"- 同文件影子表方案即使在旧表删除前、不含完整新索引时就实占至少 **{fmt(candidate.get('sameFileShadowCopyPeakLowerBoundBytes'))} B**。不能在现有库原地照搬。候选 C 的压力留存使用每日 1,640 回执和 20 墓碑、每日清理追上积压；其 7/30/90/365 合成日的实造 SQLite 页为 "+' / '.join(fmt(x['bytes'])for x in ret)+' B。不包含老系统所有元数据或 CF 真实计费。','- 正常 4h 场景模型原计 4,043 请求、160,896 读、7,133 写/日；8h 短剧 20,820 观影写。前后集全部可合批时约 18,660 属敏感性场景，并非终端事件匹配率实测。新发现的设置请求须用下列客户端实际值重新校准，旧全站请求数不能当上界。']
for k in ('mobile','tv'):
 z=states[k];rv=z['postfix180sSettingsGets'];sv=z['baselineWindowSeconds'];bv=z['baselineSettingsGets'];lines.append(f"- {k} 较早候选稳定子窗口 {sv if sv is not None else '未测'} 秒发出 {bv if bv is not None else '未测'} 次设置 GET。根因是普通偏好监听被本地播放位置更新触发；新包过滤实际可同步字段，保留初始/手动/联网/真实编辑。设置修复版 180 秒稳定音画：{'是' if z['postfix180sStable'] else '尚未证实'}，设置 GET：{rv if rv is not None else '待采样'}。")
separate=store.get('separateDatabaseExperiment',{})
if separate:lines.append(f"- 独立新库迁移演练：{separate.get('allTables')} 表、{fmt(separate.get('physicalRowsReconciled'))} 行逐表摘要一致，新库 {fmt(separate.get('newDatabaseBytes'))} B，原库 {fmt(separate.get('oldDatabaseBytes'))} B。中断只回滚目标事务；切到新库写测试数据时原库未变。仅停写本地夹具（非空表数 {separate.get('nonemptyTables')}），未验证远端 D1 导入、在线回退和在途写。")
if fixed:
 lines.append('- 较早 TV 候选曾在自然切到下一集前上报同集两次完播，相隔 1,435 ms 的播放位置。已修复同一会话、同一来源修订、同一时长近尾回调的重复提交；换源、拖动、重播、接管沿用原流程。每端新增 11 条断言，两端生产 Java→本地 Worker/D1 与原回归均通过。')
 for k in ('mobile','tv'):
  ne=states[k].get('naturalEnd')or{};lines.append(f"- {k} 最新包自然尾端实测：完播提交 {ne.get('terminalSubmissions','待测')} 次，下一集有效进度 {'已见' if ne.get('nextEpisodeActualPositive') else '待证'}。设置修复版（非最新完播版）另做故障/跨端矩阵。")
budget=read('client-settings-budget.json')
for j,key in [('before','修复前候选'),('after','最新候选')]:
 projected=budget.get('projection',{}).get(j)
 if projected:
  lines.append(f"- {key}：按十人每天共 24 手机＋16 TV 播放小时折算，仅稳定播放期间的成功设置 GET ≈ {fmt(projected['settingsEndpointOnlyProjectedRequestsDuringPlayback'])} 次/日，约 {fmt(projected['d1RowsRead'])} 行读、{fmt(projected['d1RowsWritten'])} 行写。{'测量窗口已结束' if projected['closedWindows'] else '暂算，窗口未结束'}；此前同口径基线为 480 次。不是全站流量或 CF 账单。")
clearCheck=read('history-clear-worker.json')
if clearCheck and read('history-clear-target.json'):
 lines.append('- 原生单集进度清除原先写死 main。现在按选中主体＋版本＋规范集校验，不确定就不动；每端 11 组。在全新本地 Worker/D1 夹具只清除 82 秒的替代版，主版同集保留 37 秒，两个来源仍在，重放幂等。没有操作真实 8787 账号或宣称设备点选已经验证。')
if read('deep-cold-mobile.json'):
 lines.append('- 设置修复版首次尝试的手机 P03/P04 未到达对应媒体请求。MuMu 冷启动记录一次 native/DeadSystemException、一次首页封面加载 NullPointerException；后续发现在系统恢复后 QA 的两个本机映射均丢失，使用不覆盖既有映射的方式复原。这不是原生 404/410 恢复通过，亦不能把崩溃定因为媒体故障。TV 异常退出上报窗口选“暂不提交”，未外发。')
lines+=['- 真实 8787 登录、能力、下发目录、退出均返回 200；20/20 为带明文 HTTP 插件地址的类型 3。未运行不明插件；真实供应方端到端播放与实体设备仍未验。',f"- 宿主重点套件 {reg.get('passed','?')} 通过、{reg.get('failed','?')} 失败、缺失 {reg.get('missing','?')}；包含每端 39 身份、21 被动策略、12 合批、27 设置监听用例。JVM 不能证明设备同步所有者。",'','## 故障逐项','|项|手机|TV|','|---|---|---|']
desc={'P01':'本机 60 分钟','P02':'解析失败','P03':'404','P04':'地址过期','P05':'短卡','P06':'持续卡顿','P07':'多次短卡','P08':'断网','P09':'暂停十分钟','P10':'连续拖动','P11':'解码异常','P12':'三条备用耗尽','P13':'缺集','P14':'异版','P15':'切集抢占','P16':'主源自愈','P17':'预取后退出','P18':'技术切换无重复写','P19':'TV 遥控切源','P20':'内嵌全屏','P21':'请求合并','P22':'限流','P23':'计费网','P24':'人工抢占'}
for key in desc:
 values=[]
 for k in ('mobile','tv'):
  s=states[k];v=s['controls'].get(key,s['faultCases'].get(key,'未逐项实证'))
  if key=='P01':v='最新包完整 61/61' if s['newCandidate']['minutePass'] else '最新包尚未过 60 分钟门'
  if (key,k) in [('P19','mobile'),('P20','tv')]:v='不适用'
  values.append(v)
 lines.append('|'+key+' '+desc[key]+'|'+'|'.join(values)+'|')
lines+=['','RECOVERY_OBSERVED 等只表示记录到源端请求、音频及变化帧，切换耗时、出错前后云位置、焦点、请求合并仍看各行 JSON，不能自动算整项通过。','', '## 未完成的开发与外部验证分别列示','- 开发仍有缺项：原生来源范围分拆/分集映射编辑的全入口、跨模块同请求合并、按站冷却、P2/P3 及片尾候选的取消和计费网络预算尚未全部联通。不要把这些写成只缺一台真机。','- 本地验收仍有缺项：39 组两端四维（候选成员、规范集、实际续播位置、云端进度所有者）没有逐例打通；24 项故障需要达到表中各自断言。配置/签名/HTTP 源端故障通过不等于播放器通过。','- 外部验证：实际可核验提供方、实体手机/平板/ARM32 TV、真实 CF 计费/在途写切换不具备。未经额外授权不做生产操作。','','## 下一步','从仓库根目录只读核对 `docs/client-upgrade/android-library/al14-evidence/current-gates.json`。本机任务正在运行时不要重复启动。更新本页：`python -X utf8 docs/client-upgrade/android-library/al14-update-results.py`。复跑见 `al14-reproduce.md`；总报告见 `al14-execution-report.md`。']
dateProof=read('build-date.json');dates=read('date-wire-after.json')
if dates:
 part=read('build-date-mobile.json');host=read('date-host-blocker.json')
 lines+=['','## 日期分集追加修订','两端同样出现四个反例：日期范围的“上/下/无分段”未命中网站例外，以及无效日期能通过范围比较。修复后两端分别 10/10 实际 JVM 投影通过。whole 的旧键完全保留。当前 60 分钟证据只对应上表完播候选，不得归给这一修订。']
 if read('date-crosswire-worker.json'):lines+=['双向本地 Worker/D1 实证：手机上集 41 秒、TV 下集 93 秒；两端回读分别归属正确且重放幂等（非模拟器播放证据）。']
 if read('date-build-attempts.json'):lines+=['正式构建历史未删除：首轮 AAPT2 中间包 CRC 错（原 Python/native 内嵌 ZIP 自身检验正常），再次两端宿主 JBR 21.0.8 原生退出。已用现有另一发行版 JDK 21 单核重新运行两套原脚本；只有通过独立验签、ABI、CRC 与 zipalign 后才列新版 SHA。']
 if read('device-terminal-exits.json'):lines+=['完播候选 ARM32 的 0～10 分钟 11 次音画采样有效。第 11 分钟 ADB 命令返回错误；独立检查时应用仍前台且进程在。未达到 60 分钟、未观察到自然片尾，不等于播放器崩溃。']
 if part and not dateProof:lines+=['**当前 dist/ 手机包**：0.7.35(135)，签名 v1/v2/v3、ABI、zipalign 和 CRC 已再验；SHA256 `'+part['mobile']['sha256']+'`。没有把旧包的设备观测移给它。']
 if host:lines+=['**当前 dist/ TV 包仍为旧候选**，不是日期修订。TV 构建分别在宿主 JBR/JDK 原生进程、AAPT2 35 与 Build Tools 36 D8 进程异常退出；已有 JVM/Worker 日期用例不代表新 TV 包。停止反复重装和建包，详见 date-host-blocker.json。']
 if dateProof:
  lines+=['新的正式包（dist/）另行验签，尚未设备验收：'+ '；'.join(k+' '+rs['sha256'] for k,rs in dateProof.items())+'。上表两个较早包已冻结，仅作设备证据对照。']
 if retry.get('devices',{}).get('mobile',{}).get('status')=='not passed':
  lines+=['手机 R3 第一次点击“最近搜索”中的同名词而非受控影片卡片；选择夹具已修正。第二次在隔离包登录之前发生 native 进程退出，已停手机重复安装，以保护既有模拟器的个人应用。TV 的长播独立运行。']
 if reg.get('failed'):lines+=['保留旧回归实际失败。其中旧首页检查仍要求“多仓”入口，不得为使其通过而恢复已禁止的导入入口；详情备选收集器的旧测试期望收集时即排除本站，而当前在实际发出备用请求前另行排除；未声明这两条通过。']
(d/'al14-delivery-status.md').write_text('\n'.join(lines)+'\n','utf8')
if a.zip_name:
 assert re.fullmatch(r'CloudTV-AL14-[A-Za-z0-9-]+\.zip',a.zip_name);zpath=root/'dist'/a.zip_name
 if zpath.exists():raise SystemExit('Refusing to replace an existing shared bundle')
 docs=['al14-resume.py','al14-delivery-status.md','al14-execution-report.md','al14-web-verification.md','al14-reproduce.md'];jsonNames=['current-gates.json','al14-identity-boundaries.json','al14-identity-capacity.json','al14-identity-integration.json','al14-identity-restore.json','al14-identity-rollout.json','real-service-readonly.json','build-transition.json','build-retest.json','build-terminal.json','build-terminal-pre-identity-clear.json','date-host-blocker.json','build-date-mobile.json','device-terminal-exits.json','date-build-attempts.json','date-wire-before.json','date-wire-after.json','date-crosswire-worker.json','build-date.json','latest-endurance-terminal-mobile-retry.json','device-installs-terminal-retry.json','history-clear-worker.json','history-clear-target.json','device-installs-terminal.json','latest-endurance-terminal.json','completion-edge.json','device-installs-l2.json','device-installs-final.json','device-installs-joint.json','device-installs-endurance.json','matrix-mobile.json','matrix-tv.json','regression.json','passive-policy.json','settings-traffic-filters.json','deep-cold-mobile.json','deep-mobile-reverse-restoration.json','stage-ledger.json','client-settings-budget.json','episode-transition-gate.json','scratch-layout-worker.json','scratch-layout-worker-media.json','fault-origin-check.json','tv-native-exit.json','mobile-cold-start-observation.json','frames-s4-tv.json','post-long-r1.json','joint-device-r1.json','latest-endurance.json']
 for k in ('mobile','tv'):jsonNames += [f'frames-final-{k}-{j}.json' for j in ('r1','r2','r3')]+[f'{x}-{k}-r1.json'for x in ('client-window','postfix-stable','faults','player-actions')]
 files=[d/name for name in docs]+[ev/name for name in jsonNames if (ev/name).is_file()]
 with zipfile.ZipFile(zpath,'x',compression=zipfile.ZIP_DEFLATED)as z:
  for f in files:
   body=f.read_bytes();assert not re.search(rb'-----BEGIN (?:RSA |EC )?PRIVATE KEY|Bearer [A-Za-z0-9_=-]{12,}|eyJ[a-zA-Z0-9_-]{12,}\.[a-zA-Z0-9_-]{10,}\.',body),f.name;z.writestr(f.relative_to(d).as_posix(),body)
 with zipfile.ZipFile(zpath)as z:assert z.testzip()is None
 print(zpath.name,zpath.stat().st_size,len(files))
print(t,{k:(v['oldCandidate']['samples'],v['newCandidate']['samples'])for k,v in states.items()})
