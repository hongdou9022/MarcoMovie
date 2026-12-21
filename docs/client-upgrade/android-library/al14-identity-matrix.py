"""AL14: execute the same metadata/episode inputs in the two separately built Android Java trees.
The JSON separates observed grouping/routing/time-policy from cross-device UI/network evidence."""
from pathlib import Path
import argparse,json,tempfile,os,subprocess
base=Path(__file__).resolve().parent;root=base.parents[2];pa=argparse.ArgumentParser();pa.add_argument('kind',choices=['mobile','tv']);kind=pa.parse_args().kind
cases=json.loads((base/'al12-samples.json').read_text('utf8')); expected=[1,2,2,2,2,2,2,2,1,1,1,1,2,1,2,1]
for i,c in enumerate(cases):c['expected']=expected[i];c['purpose']=c['discussion']['example']
cases[7]['hits'][0].update(director='甲',actor='甲演员')
cases[7]['hits'][1].update(director='甲',actor='乙,丙')
cases[7]['hits'][2].update(director='丁',actor='乙,丙')
def h(t='城 第1季',y='2025',db='',series='',director='',cast='',tag=''):
 return dict(title=t,year=y,doubanId=db,tmdbSeriesId=series,director=director,actor=cast,tag=tag)
def add(label,hits,expect,wanted='EP02',available=None):
 cases.append(dict(case=str(len(cases)+1),purpose=label,hits=hits,expected=expect,currentEpisode=wanted,line=['EP02'] if available is None else available))
add('无 ID 同年同导演电影',[h('归途',director='林'),h('归途',director='林')],1)
add('缺年同季导演两位独立主演',[h(y='',director='林',cast='齐,黄'),h(y='',director='林',cast='齐,黄')],1)
add('中英文季标签',[h('城 第2季',db='123456'),h('城 S02',db='123456')],1)
add('保留电影尾数',[h('封锁2',director='易'),h('封锁',director='易')],2)
add('国语粤语不是版本差异',[h('归途 国语',director='易'),h('归途 粤语',director='易')],1)
add('清晰度不是版本差异',[h('归途 1080p',director='易'),h('归途 4K',director='易')],1)
add('18 集重剪与 36 集原版',[h('故事 第1季',db='123456'),h('故事 第1季 重剪版',db='123456')],2)
add('连载更新不是不同版本',[h('故事 第1季 更新至20集',db='123456'),h('故事 第1季',db='123456')],1)
add('站内 ID 复用，强 ID 相斥',[h(db='123456'),h(db='234567')],2)
add('站内 ID 变化但可见资料不变',[h(db='123456'),h(db='123456')],1)
add('离线重复收藏的候选（幂等另验）',[h(db='123456'),h(db='123456')],1)
add('已看误绑，争议不应外借秒数',[h('剧 访谈',db='123456'),h('剧',db='123456')],2,'预告',[])
add('播放中下架，不凭相同序号找回',[h(db='123456')],1,'EP02',['EP01','EP03'])
add('无 ID 找回：同导演两名主演',[h(y='',director='林',cast='一,二'),h(y='',director='林',cast='一,二')],1)
add('异步结果追加保留三个来源',[h(db='123456'),h(db='123456'),h(db='123456')],1)
add('并发补 ID，发生同域矛盾',[h(series='1234',db='123456'),h(series='9999',db='123456')],2)
add('线性映射原第17集到第二季第五集',[h(db='123456')],1,'17',['17'])
add('范围外不外推',[h(db='123456')],1,'25',['25'])
add('同日上期不借下期秒值',[h(db='123456')],1,'2026-12-18上',['20261218下'])
add('12.5 与 12 不共键',[h(db='123456')],1,'12.5',['12'])
add('合集只匹配原范围',[h(db='123456')],1,'11-20',['16','11-20'])
add('裸 SP、预告和访谈不是稳定集号',[h(db='123456')],1,'预告',['预告'])
add('跨域 ID 同数不同型',[h('归途',series='1234'),dict(h('归途'),tmdbMovieId='1234')],2)
def q(v):return json.dumps(v,ensure_ascii=False)
cmds=[];fields=['title','year','doubanId','tmdbSeriesId','tmdbMovieId','director','actor','tag']
for c in cases:
 hits=','.join('v('+','.join(q(str(h.get(k,''))) for k in fields)+')' for h in c['hits']);ls=','.join(q(v) for v in c['line']);cmds.append('row('+q(c['case'])+', new Cms.Video[]{'+hits+'},'+q(c['currentEpisode'])+',new String[]{'+ls+'});')
cls='MobileTransferClock' if kind=='mobile' else 'TvHandoffClock';norm='MobileEpisodeScope.nice' if kind=='mobile' else 'TvSourceEdition.canonical';resolve='MobileEpisodeScope.target' if kind=='mobile' else 'TvSourceEdition.resolve'
scope=dict(scope={'kind':'absolute','from':13,'to':24},mapping={'formatVersion':1,'mode':'linear','segments':[{'from':13,'to':24,'season':2,'first':1}],'exceptions':[]})
gsource='''package com.pilipala.marcomovie;
import java.util.*;import org.json.*;
class AL14Matrix {
 static Cms.Video v(String t,String year,String db,String series,String film,String dir,String act,String tag){Cms.Video v=new Cms.Video();v.title=t;v.year=year;v.doubanId=db;v.tmdbSeriesId=series;v.tmdbMovieId=film;v.director=dir;v.actor=act;v.tag=tag;return v;}
 static String coord(String s){return NORM(s,PlaybackLineSelection.episodeKey(s));}
 static void row(String id,Cms.Video[] hs,String old,String[] names)throws Exception{
  List<Cms.Video> src=Arrays.asList(hs);JSONArray groups=new JSONArray();for(List<Cms.Video> g:SearchResultIdentity.group(src,x->x)){JSONArray members=new JSONArray();for(Cms.Video v:g)members.put(src.indexOf(v));groups.put(members);}
  String key=coord(old);int unique=0;for(String n:names)if(!key.isEmpty()&&key.equals(coord(n)))unique++;
  JSONObject s=new JSONObject(SCOPE);String target=RES(s,old,key);
  JSONObject metrics=new JSONObject().put("sameSourceMs",CLOCK.start(50000,-1,false,false,-1)).put("confirmedHopMs",CLOCK.start(50000,-1,true,false,-1)).put("unconfirmedObservationCandidateMs",CLOCK.start(50000,-1,true,true,-1)).put("stableOnImmediateRepeatMs",CLOCK.start(47000,50000,true,false,-1)).put("manualRewindMs",CLOCK.start(50000,-1,true,false,4000)).put("over10pcDurationAccepted",CLOCK.comparable(100000,111000,true));
  System.out.println(new JSONObject().put("id",id).put("groups",groups).put("episodeKey",key).put("matches",unique).put("linearTarget",target).put("clockPolicy",metrics));
 }
 public static void main(String[] argv)throws Exception{CALLS}
}'''.replace('NORM',norm).replace('CLOCK',cls).replace('RES(',resolve+'(').replace('SCOPE',q(json.dumps(scope))).replace('CALLS','\n'.join(cmds))
with tempfile.TemporaryDirectory() as t:
 f=Path(t)/'AL14Matrix.java';f.write_text(gsource,'utf8');d=root/('android-'+kind)
 cp=os.pathsep.join([t,str(d/'build/classes'),str(d/'tests/lib/json-20240303.jar')])
 subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',t,str(f)],check=True)
 raw=subprocess.check_output(['java','-Dfile.encoding=UTF-8','-cp',cp,'com.pilipala.marcomovie.AL14Matrix'],encoding='utf8')
rows=[json.loads(v) for v in raw.splitlines()];assert len(rows)==len(cases);fails=[]
for c,a in zip(cases,rows):
 gs=a['groups'];ids=sorted(i for g in gs for i in g);a.update(purpose=c['purpose'],expectedGroupCount=c['expected'],sourceLost=ids!=list(range(len(c['hits']))),unknownEpisode=a['episodeKey']=='',bindingWrite='search does not emit a write; per-case network receipts not observed',actualDeviceResumeMs=None,progressOwnerFromDevice=None)
 checks={'groupCount':len(gs)==c['expected'],'allSourcesReachableInModel':not a['sourceLost'],'clock':a['clockPolicy']=={'sameSourceMs':50000,'confirmedHopMs':47000,'unconfirmedObservationCandidateMs':45000,'stableOnImmediateRepeatMs':47000,'manualRewindMs':4000,'over10pcDurationAccepted':False}}
 if c['case'] in ['11','16','34','35','36','38']:checks['edge']=a['matches']==({'11':2,'16':0,'34':1,'35':0,'36':0,'38':0}[c['case']])
 if c['case'] in ['33','34']:checks['scope']=a['linearTarget']==('s02-e005' if c['case']=='33' else '')
 a['checks']=checks
 if not all(checks.values()):fails.append(a['id'])
out={'type':'actual local JVM execution of compiled independent client functions, not UI/device, cloud writes, or receipt integration','cases':len(rows),'failedCases':fails,'rows':rows}
(base/'al14-evidence'/('matrix-'+kind+'.json')).write_text(json.dumps(out,ensure_ascii=False,indent=1),'utf8')
print(kind,len(rows),'failed',fails);raise SystemExit(bool(fails))
