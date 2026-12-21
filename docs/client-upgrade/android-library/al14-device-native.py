"""AL14: local, isolated QA package only. Never log form values or handle personal apps."""
import argparse,json,time,re,os,sys,subprocess,xml.etree.ElementTree as ET
from pathlib import Path
root=Path(__file__).resolve().parents[3]
evidence=root/'docs/client-upgrade/android-library/al14-evidence'
p=argparse.ArgumentParser();p.add_argument('kind',choices=['mobile','tv']);p.add_argument('action',choices=['diagnose','login','search','play','sample']);p.add_argument('--run',default=None);p.add_argument('--fixture-site',choices=['primary','alternate']);args=p.parse_args()
if args.run and not re.fullmatch(r'(base|l2|r[123]|P[0-2][0-9]-r[123])',args.run):raise SystemExit('Invalid isolated evidence name')
dev,pkg={'mobile':('127.0.0.1:16384','local.al14.mobile'),'tv':('emulator-5580','local.al14.tv')}[args.kind]
adbpath=Path(os.environ['ANDROID_HOME'])/'platform-tools'/'adb.exe'
def adb(*a):return subprocess.check_output([str(adbpath),'-s',dev,*map(str,a)],timeout=30,stderr=subprocess.DEVNULL)
def sh(*a):return adb('shell',*a).decode('utf8','replace')
def nodes():
 for _ in range(3):
  try:
   b=adb('exec-out','uiautomator','dump','/dev/tty');return list(ET.fromstring(b[b.index(b'<?xml'):b.rindex(b'</hierarchy>')+12]).iter('node'))
  except (ValueError,ET.ParseError,subprocess.CalledProcessError,subprocess.TimeoutExpired):time.sleep(.5)
 return []
def txt(n):return n.get('text') or n.get('content-desc') or ''
def click(n):
 x,y,z,w=map(int,re.findall(r'-?\d+',n.get('bounds')));sh('input','tap',(x+z)//2,(y+w)//2);time.sleep(.55)
def choice(ns,*s):
 for label in s:
  match=next((n for n in reversed(ns) if n.get('package')==pkg and txt(n)==label),None)
  if match is not None:click(match);return True
 return False
def key(n):sh('input','keyevent',n);time.sleep(.35)
def private_screen(ns):
 # Never dump credentials, URLs or values of editable controls, or nodes of another app.
 return [txt(n)[:43] for n in ns if n.get('package')==pkg and n.get('password')!='true' and not n.get('class','').endswith('EditText') and not re.search('://|play_test|@',txt(n)) and txt(n)][:20]
def owned(ns):
 if not any(n.get('package')==pkg for n in ns):raise ValueError('isolated package not visible')
def login():
 for step in range(22):
  ns=nodes();owned(ns)
  ed=[n for n in ns if n.get('class','').endswith('EditText') and n.get('package')==pkg]
  if len(ed)==3:
   ps=os.environ.pop('AL14_SYNTHETIC_PASSWORD');assert ps and '127.0.0.1:18940' not in ps
   click(ed[0]);sh('input','keycombination','KEYCODE_CTRL_LEFT','KEYCODE_A');sh('input','text','https://127.0.0.1:18940');key(61);sh('input','text','play_test');key(61)
   try:sh('input','text',ps)
   except Exception:raise RuntimeError('QA secret entry failed; command arguments suppressed') from None
   finally:del ps
   key(4);n2=nodes()
   if not choice(n2,'登录','登录 CloudTV'):raise ValueError('login submit absent')
   time.sleep(2.5);return
  if any('上次异常退出' in txt(n) for n in ns):
   if not choice(ns,'暂不提交','稍后处理'):key(4)
   continue
  if any('官方渠道与安全提示' in txt(n) for n in ns):
   if not choice(ns,'我知道了，开始使用','我知道了','知道了','关闭','进入应用','确认','完成'):
    sh('input','swipe',350,1070,350,410,350);time.sleep(.3)
  elif any('start the guide' in txt(n) or '按任意键进入首次引导' in txt(n) for n in ns):key(23)
  elif choice(ns,'Skip to Home','跳过，进入首页','Go to Home','进入首页','Skip','跳过','登录后获取订阅','CloudTV 账号与托管线路','云同步与隐私互联','设置'):pass
  elif step<=2 and args.kind=='tv':key(23)
  else:raise ValueError('no safe navigation action: '+str(private_screen(ns)))
 raise ValueError('QA login form not reached')
def sourceMenu(ns,target):
 label='Local alternate fixture' if target=='alternate' else 'Local playback fixture'
 items=[n for n in ns if n.get('package')==pkg and txt(n).startswith(label) and n.get('enabled')!='false']
 if not items:raise ValueError('explicit controlled source missing; never substitute another')
 click(items[0])
def controlledPlay(ns):
 if not (any(txt(n).strip().startswith('Local Test Series') for n in ns if n.get('package')==pkg) and any('Local playback fixture' in txt(n) or 'Local alternate fixture' in txt(n) for n in ns if n.get('package')==pkg)):return False
 for n in reversed(ns):
  t=txt(n).strip()
  if n.get('package')==pkg and n.get('clickable')=='true' and (t in ('继续播放','从上次位置继续','立即播放','播放此集','开始播放') or re.match(r'^(?:播放|续播|继续播放)\s*[·•]\s*第\s*\d+\s*集',t)):
   click(n);return True
 return False
def awaitCard():
 for _ in range(6):
  ns=nodes();owned(ns);card=next((n for n in ns if n.get('class','').endswith('LinearLayout') and (txt(n).startswith('Local Test Series') or 'Local playback fixture' in txt(n))),None)
  if card is not None:return card
  time.sleep(.5)
 return None
def play():
 if args.fixture_site:
  if not any(z.split()[-2:]==['tcp:18940','tcp:18970'] for z in adb('reverse','--list').decode().splitlines()):raise ValueError('explicit-source probe reserved to the isolated joint host')
 ns=nodes();owned(ns)
 for _ in range(3):
  if any('上次异常退出' in txt(n) for n in ns):
   if not choice(ns,'暂不提交','稍后处理'):key(4)
   ns=nodes();continue
  if choice(ns,'我知道了','我知道了，开始使用','关闭','完成'):ns=nodes();continue
  break
 # The deep matrix owns a previously played fixture. A retained home history card can start
 # this exact item even when search is in exact-match mode. Never use a recommendation title.
 deepPort='18980' if args.kind=='mobile' else '18982'
 deepOwned=any(z.split()[-2:]==['tcp:18940','tcp:'+deepPort]for z in adb('reverse','--list').decode().splitlines())
 if deepOwned and args.action=='play' and args.run and not args.run.startswith('P01-') and not args.fixture_site:
  def knownCard(ns):
   return next((n for n in ns if n.get('package')==pkg and (txt(n)=='Local Test Series' or txt(n).startswith('Local Test Series，')) and n.get('bounds')!='[0,0][0,0]'),None)
  cell=knownCard(ns)
  if cell is None and args.kind=='tv' and choice(ns,'历史','观看历史'):
   for _ in range(4):
    ns=nodes();owned(ns);cell=knownCard(ns)
    if cell is not None:break
    time.sleep(.5)
  if cell is not None:
   click(cell);time.sleep(1)
   for _ in range(3):
    if status()['audioStarted']:return
    detail=nodes();owned(detail)
    if any(txt(n) in ['重试','切换线路','自动换线']for n in detail if n.get('package')==pkg):return
    if controlledPlay(detail) or choice(detail,'继续播放','从上次位置继续','立即播放','播放此集','开始播放','Episode 01'):time.sleep(.8)
    else:time.sleep(.6)
   return
 if args.kind=='mobile':
  if not choice(ns,'搜索'):
   key(4);ns=nodes()
   if not choice(ns,'搜索'):raise ValueError('mobile home search absent: '+str(private_screen(ns)))
  time.sleep(.4);ns=nodes();owned(ns)
  inp=next((n for n in ns if n.get('package')==pkg and n.get('class','').endswith('EditText')),None)
  if inp is None:raise ValueError('Owned mobile search field not visible')
  click(inp);sh('input','keycombination','KEYCODE_CTRL_LEFT','KEYCODE_A');key(67)
  title='Local Test Series'+(' S01' if args.fixture_site else '')
  sh('input','text',title.replace(' ','%s'));ns=nodes()
  # Home/dock is in the same window under the search overlay: select the top owned submit button only.
  submit=next((n for n in ns if n.get('package')==pkg and txt(n)=='搜索' and n.get('class','').endswith('TextView') and n.get('clickable')=='true'),None)
  if submit is None:raise ValueError('Owned mobile query submit control absent')
  click(submit)
 else:
  if not any(n.get('package')==pkg and n.get('class','').endswith('EditText') for n in ns):
   for back in range(7):
    ns=nodes();owned(ns)
    if any('上次异常退出' in txt(n)for n in ns if n.get('package')==pkg):
     safe=next((n for n in ns if n.get('package')==pkg and txt(n) in ('暂不提交','稍后处理','稍后再说')),None)
     if safe is not None:click(safe)
     if any('上次异常退出'in txt(n)for n in nodes() if n.get('package')==pkg):key(4)
     time.sleep(.6);continue
    if choice(ns,'搜索'):break
    if any(n.get('package')==pkg and n.get('class','').endswith('EditText')for n in ns):break
    if back in (2,4) and any(n.get('package')==pkg for n in ns):key(4)
    time.sleep(.5)
   else:raise ValueError('TV home search absent')
  ns=nodes()
  if choice(ns,'字母'):key(23)
  fields=[n for n in nodes() if n.get('class','').endswith('EditText')]
  if not fields:raise ValueError('TV search field missing')
  click(fields[0]);sh('input','keyevent',123,*([67]*28));sh('input','text','Local');time.sleep(1.5)
  card=awaitCard()
  if card is None:raise ValueError('No TV result card for controlled source')
  if args.action=='search':return
  if args.fixture_site:
   # Cross-site content probe: this long touch is not remote-focus acceptance.
   x,y,z,w=map(int,re.findall(r'-?\d+',card.get('bounds')));sh('input','swipe',(x+z)//2,(y+w)//2,(x+z)//2,(y+w)//2,850);time.sleep(.5)
   sourceMenu(nodes(),args.fixture_site)
  else:click(card)
  time.sleep(1.3);key(23);time.sleep(2)
  if status()['audioStarted']:return
  opts=nodes()
  if not controlledPlay(opts) and not choice(opts,'继续播放','开始播放','立即播放','播放','Episode 01'):key(23)
  time.sleep(2);return
 for _ in range(8):
  ns=nodes();owned(ns)
  # Without a positive search count, matching text could belong to the background "continue watching" card.
  positive=any(re.search(r'共命中\s*[1-9][0-9]*\s*条',txt(n))for n in ns if n.get('package')==pkg)
  eligible=[n for n in ns if n.get('package')==pkg and txt(n)==title]
  # The same title is also a recent-query chip. A genuine result card has the title and
  # fixture-specific episode/source badge INSIDE the same owned clickable container.
  holders=[n for n in ns if n.get('package')==pkg and n.get('clickable')=='true' and any(t.get('text')==title for t in n.iter('node')) and any(t.get('text') in ('2 episodes','2 个来源','Local playback fixture','Fixture Primary','Fixture Alternate') or t.get('content-desc')=='展开全部 2 个来源' for t in n.iter('node'))]
  card=min(holders,key=lambda n:sum(1 for _ in n.iter('node'))) if positive and holders else None
  if card is not None:
   if args.action=='search':return
   if args.fixture_site:
    control=next((n for n in ns if n.get('text')=='2 个来源' or n.get('content-desc')=='展开全部 2 个来源'),None)
    if control is None:raise ValueError('managed two-origin expansion missing')
    click(control);sourceMenu(nodes(),args.fixture_site)
   else:click(card)
   break
  time.sleep(.5)
 else:raise ValueError('synthetic catalogue item absent '+str(private_screen(nodes())))
 time.sleep(1)
 ns=nodes()
 opts=[n for n in reversed(ns) if n.get('class','').endswith('Button') and any(k in txt(n) for k in ['播放','续播','继续'])]
 if controlledPlay(ns):pass
 elif opts:click(opts[0])
 else:choice(ns,'立即播放','继续播放','从头播放','播放影片','播放','正片','Episode 01','E01','01')
 for _ in range(10):
  if status()['audioStarted']:return
  time.sleep(.65)
  detail=nodes()
  if any(n.get('package')==pkg and txt(n)=='最近搜索' for n in detail):break
  if controlledPlay(detail):time.sleep(.4)
def status():
 pid=sh('pidof',pkg).strip()
 audio=bool(pid and any('/'+pid+' ' in s and 'state:started' in s for s in sh('dumpsys','audio').splitlines()))
 return {'package':pkg,'pidAlive':bool(pid),'audioStarted':audio}
def main():
 initial=nodes();owned(initial)
 if args.action=='login':login()
 if args.action in ('play','search'):play()
 result=status()
 if args.action=='search':result['controlledResultVisible']=True
 if args.fixture_site:result['explicitFixtureSelection']=args.fixture_site
 if args.action=='diagnose':print(private_screen(initial))
 if args.action!='diagnose':(evidence/(args.kind+'-native-'+args.action+('-'+args.run if args.run else '')+'.json')).write_text(json.dumps(result,indent=2),'utf8')
 print(json.dumps(result))
 if args.action=='play' and not result['audioStarted']:raise SystemExit('Actual playback not detected; not a pass')

if __name__=='__main__':
 try:main()
 except (ValueError,RuntimeError,subprocess.CalledProcessError,subprocess.TimeoutExpired) as err:
  if args.run:
   # Never save command arguments (may include synthetic password), raw node text or XML.
   safe='other driver failure'
   note=str(err) if isinstance(err,(ValueError,RuntimeError)) else type(err).__name__
   for known in ('isolated package not visible','mobile home search absent','TV home search absent','synthetic catalogue item absent','No TV result card for controlled source','Owned mobile search field not visible','Owned mobile query submit control absent','managed two-origin expansion missing','explicit controlled source missing','TV search field missing'):
    if note.startswith(known):safe=known;break
   label=evidence/(args.kind+'-native-error-'+args.action+'-'+args.run+'.json')
   if not label.exists():label.write_text(json.dumps({'action':args.action,'run':args.run,'exception':type(err).__name__,'stage':safe},indent=2),'utf8')
  raise SystemExit('Isolated native navigation did not pass; see redacted stage diagnostic')
