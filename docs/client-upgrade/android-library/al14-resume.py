"""Refresh local handoff and show the single next reproducible action; no device, account, or source mutation."""
import json,subprocess,sys
from pathlib import Path
d=Path(__file__).resolve().parent;root=d.parents[2];ev=d/'al14-evidence'
def get(n):
 try:return json.loads((ev/n).read_text('utf8'))
 except (OSError,ValueError):return {}
for name in ('al14-client-settings-budget.py','al14-update-results.py'):subprocess.run([sys.executable,'-X','utf8',str(d/name)],cwd=root,check=True)
Build=get('build-date.json');long=get('latest-endurance-terminal.json').get('devices',{});tv=long.get('tv',{});rows=get('frames-final-tv-r3.json').get('samples',[])
print('最后整阶段：S1 本地 Web 验收。S2/S3/S4/S5/S6 仍未整阶段通过；无生产变更。')
print('日期修订正式签名：', {k:v.get('sha256')for k,v in Build.items()} or '未获完整双包签名证据。')
print('完播候选 ARM32 现况：',tv.get('status'), '有效音频/变化画面/同进程样本：',sum(bool(z.get('audio')and z.get('samePid')and z.get('resumed')and z.get('pixelDelta',0)>0) for z in rows),'/',len(rows),'；自然完播：',tv.get('naturalEnd',{}).get('passed','仍待采样'))
r=get('regression.json');print('宿主套件',r.get('passed'),'过',r.get('failed'),'败；失败：',[v['name']for v in r.get('rows',[])if v.get('code') not in [0,None]])
print('手机默认 MuMu 最新失败记录：',get('latest-endurance-terminal-mobile-retry.json').get('devices',{}).get('mobile',{}).get('reason','待采样'), '；不重复清装或重启个人模拟器。')
if not Build and get('date-host-blocker.json'):
 print('手机日期版已独立验签：',get('build-date-mobile.json').get('mobile',{}).get('sha256','未获独立签名证据'))
 print('外部阻塞：两套现有 JDK 21、Build Tools 35/36 的 TV 构建均发生宿主原生退出。当前 TV dist 仍是较早候选。停止循环重试。下一条仅在稳定 Windows 构建环境：python -X utf8 scripts/build_android_tv.py；仅在新 TV 自身构建成功后才运行 al14-build-evidence.py --label date。')
elif not Build:print('下一步：先核对现存构建流程和 build/al14-lab/build-date-{mobile,tv}-ms21.log；不重复启动。程序返回且双包成功后运行：python -X utf8 docs/client-upgrade/android-library/al14-build-evidence.py --label date')
elif tv.get('status')=='native 60-minute measurement underway' or tv.get('status')=='complete native interval' and 'naturalEnd'not in tv:print('下一步：不占用设备。在终端 TV 观测返回后，再运行本命令，检查 61 条音画、进度提交/备用字节及自然结尾，不能由包签名代替。')
else:print('下一步：先在稳定、未被占用的已有隔离设备按 al14-reproduce.md 重做跨端来源与 24 项故障；只读真实 8787，不运行不明插件。')
