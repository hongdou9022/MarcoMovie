"""AL14-S3: compare date-scoped wire coordinates to independently normalized Android episode titles."""
import argparse,json,os,subprocess,tempfile
from pathlib import Path
d=Path(__file__).resolve().parent;root=d.parents[2];p=argparse.ArgumentParser();p.add_argument('--label',choices=['before','after'],required=True);args=p.parse_args()
cases=[
 ('up','2026年12月18日上','explicit','s02-e008'),
 ('down','2026年12月18日下','explicit','s02-e009'),
 ('direct','20261218-a','explicit','s02-e008'),
 ('raw','20261218','explicit','episode-8'),
 ('unknown','2026年12月19日下','explicit',''),
 ('outside','2027年01月01日上','explicit',''),
 ('leapInvalid','20260230','date',''),
 ('leapValid','20260228','date','d20260228'),
 ('held','2026年12月18日上','disputed',''),
 ('wholeLegacy','2026年12月18日上','whole','same-old-key')]
out={}
for kind,cls,key,fn in [('mobile','MobileEpisodeScope','coordinate','target'),('tv','TvSourceEdition','sourceKey','resolve')]:
 platform=root/('android-'+kind);src=platform/('src/main/java/com/pilipala/marcomovie/'+cls+'.java');jar=platform/'tests/lib/json-20240303.jar'
 with tempfile.TemporaryDirectory()as td:
  j=Path(td)/'DateWire.java'
  j.write_text('''package com.pilipala.marcomovie; import org.json.*;
class DateWire {public static void main(String[] v)throws Exception {
 JSONArray exc=new JSONArray().put(new JSONObject().put("from","20261218-a").put("to","s02-e008")).put(new JSONObject().put("from","20261218-b").put("to","s02-e009")).put(new JSONObject().put("from","20261218").put("to","episode-8"));
 for(int i=0;i<v.length;i+=3){
 String label=v[i+1],mode=v[i+2]; JSONObject m=new JSONObject().put("formatVersion",1).put("mode",mode.equals("whole")?"identity":mode).put("segments",new JSONArray()).put("exceptions",mode.equals("whole")?new JSONArray().put(new JSONObject().put("from","d20261218-a").put("to","same-old-key")):exc);
 JSONObject scope=mode.equals("whole")?new JSONObject().put("kind","whole"):new JSONObject().put("kind","date").put("from","20260101").put("to","20261231");
 JSONObject src=new JSONObject().put("scope",scope).put("mapping",m).put("status",mode.equals("disputed")?"disputed":"active");
 String raw='''+cls+'.'+key+'''(new JSONObject().put("episode",label));String res='''+cls+'.'+fn+'''(src,raw,raw);
 System.out.println(new JSONArray().put(v[i]).put(raw).put(res));}}}''','utf8')
  subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',td,str(src),str(j)],check=True)
  q=subprocess.check_output(['java','-Dfile.encoding=UTF-8','-cp',td+os.pathsep+str(jar),'com.pilipala.marcomovie.DateWire',*[a for c in cases for a in c[:3]]],text=True,encoding='utf8')
  raw=[json.loads(z)for z in q.splitlines()];assert len(raw)==len(cases)
  out[kind]=[{'case':v[0],'coordinate':v[1],'actual':v[2],'expected':c[3],'passed':v[2]==c[3]}for c,v in zip(cases,raw)]
dest=d/f'al14-evidence/date-wire-{args.label}.json'
if args.label=='before' and dest.is_file():raise SystemExit('Do not overwrite before-fix evidence')
dest.write_text(json.dumps({'basis':'independent Android real Java coordinate/projector; date wire keys as in Worker v2; synthetic titles, no real device playback', 'platforms':out},indent=2),'utf8')
bad={k:[z['case']for z in v if not z['passed']]for k,v in out.items()};print(bad)
if any(bad.values()):raise SystemExit(1)
