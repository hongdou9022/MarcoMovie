"""Compile and test each independent V2 history target guard. Pure host JVM, not playback or on-device deletion."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess,os,json
d=Path(__file__).resolve().parent;root=d.parents[2]
cases=['sameCut','mainNotCut','staleEpisode','wrongMedia','missingClickEpisode','historyMissingEdition','wrongMediaFromSource','missingEdit','stalePointerForHide','v2LegacyRowVerifiedBinding','suppliedAbsentMediaIsNotAuthority']
rows={}
for kind,cl,fn in [('mobile','MobileHistorySelection','sameTarget'),('tv','TvHistoryRowTarget','matchesRow')]:
 p=root/('android-'+kind);jar=p/'tests/lib/json-20240303.jar';src=p/('src/main/java/com/pilipala/marcomovie/'+cl+'.java');v=(p/'src/main/java/com/pilipala/marcomovie/ViewingLibrary.java').read_text('utf8')
 assert cl+'.'+fn+'(row,history,id,ed,action.equals("episodeClear"))' in v
 assert 'find("progress",id+"\\n"+ed+"\\n"+episode)' in v and '.put("editionId",ed).put("episodeId",episode)' in v
 assert 'row.put("cloudEdition",v.optString("editionId","main")).put("cloudMedia",media)' in v
 with TemporaryDirectory()as td:
  tmp=Path(td);j=tmp/'TargetProbe.java';j.write_text('''package com.pilipala.marcomovie; import org.json.*;class TargetProbe { public static void main(String[] a)throws Exception { for (String s:a){ JSONObject r=new JSONObject().put("cloudMedia","m1").put("cloudEdition","cut").put("cloudEpisode","e1");JSONObject h=new JSONObject().put("mediaId","m1").put("editionId","cut").put("episodeId","e1");String target="m1", ed="cut";boolean clear=true,expect=false;
 switch(s){case "sameCut":expect=true;break;case "mainNotCut":ed="main";break;case "staleEpisode":h.put("episodeId","e2");break;case "wrongMedia":h.put("mediaId","other");break;case "missingClickEpisode":r.remove("cloudEpisode");break;case "historyMissingEdition":h.remove("editionId");break;case "wrongMediaFromSource":target="other";break;case "missingEdit":ed="";break;case "stalePointerForHide":clear=false;h.put("episodeId","e2");expect=true;break;case "v2LegacyRowVerifiedBinding":r.remove("cloudMedia");expect=true;break;case "suppliedAbsentMediaIsNotAuthority":target="";break;}
 if ('''+cl+'.'+fn+'''(r,h,target,ed,clear)!=expect)throw new AssertionError(s);System.out.println(s);}}}''','utf8')
  subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',td,str(src),str(j)],check=True)
  q=subprocess.run(['java','-cp',td+os.pathsep+str(jar),'com.pilipala.marcomovie.TargetProbe',*cases],text=True,capture_output=True);assert q.returncode==0 and q.stdout.splitlines()==cases,(kind,q.stderr)
  rows[kind]=q.stdout.splitlines()
out={'basis':'both independent production guards on host JVM, plus actual queue materializer call sites; no real-site writes','perPlatform':rows};(d/'al14-evidence/history-clear-target.json').write_text(json.dumps(out,indent=2),'utf8')
print({k:len(m)for k,m in rows.items()})
