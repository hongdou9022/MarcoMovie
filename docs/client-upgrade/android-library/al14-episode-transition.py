"""Executes actual independent gate classes; distinct from the Worker ten-account combined-write route and physical UI."""
import os,json,tempfile,subprocess,sys
from pathlib import Path
base=Path(__file__).resolve().parent;root=base.parents[2];report={}
cases=['accepted','previewZero','otherEpisode','noSource','otherMedia','otherEdition','olderSource','seek','sameEpisode','missingHistory','notComplete','wrongStart']
for kind,api,cl in [('mobile','MobileEpisodeBatch.transition','MobileEpisodeBatch'),('tv','TvActualTransition.accepts','TvActualTransition')]:
 with tempfile.TemporaryDirectory() as tmp:
  p=Path(tmp)/'TransitionProbe.java';jar=root/f'android-{kind}/tests/lib/json-20240303.jar';src=root/f'android-{kind}/src/main/java/com/pilipala/marcomovie/{cl}.java'
  p.write_text('''package com.pilipala.marcomovie; import org.json.*;
class TransitionProbe{
 static JSONObject op(String t,String e)throws Exception{return new JSONObject().put("type",t).put("episodeId",e).put("editionId","main").put("mediaId","title-1").put("sourceId","original").put("sourceRevision",3);}
 public static void main(String[] args)throws Exception{for(String key:args){JSONObject c=op("progress.complete","ep1"),h=op("history.update","ep2"),s=op("progress.update","ep2").put("intent","tick").put("positionMs",1000);
 switch(key){case "previewZero":s.put("positionMs",0);break;case "otherEpisode":h.put("episodeId","preview");break;case "noSource":s.remove("sourceId");break;case "otherMedia":c.put("mediaId","separate");break;case "otherEdition":h.put("editionId","cut");break;case "olderSource":s.put("sourceRevision",2);break;case "seek":s.put("intent","seek");break;case "sameEpisode":c.put("episodeId","ep2");break;case "missingHistory":h.remove("type");break;case "notComplete":c.put("type","progress.update");break;case "wrongStart":s.put("type","progress.restart");break;}
 if(('''+api+'''(c,h,s))!=(key.equals("accepted")))throw new AssertionError(key);System.out.println(key);}}
}''','utf8')
  subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',tmp,str(src),str(p)],check=True)
  q=subprocess.run(['java','-cp',os.pathsep.join([tmp,str(jar)]),'com.pilipala.marcomovie.TransitionProbe',*cases],capture_output=True,text=True)
  report[kind]={'cases':q.stdout.splitlines(),'exit':q.returncode}
  assert q.returncode==0 and q.stdout.splitlines()==cases,(kind,q.stderr)
(base/'al14-evidence/episode-transition-gate.json').write_text(json.dumps({'scope':'production serialization eligibility on host JVM, not Android end-to-end','suites':report},indent=2),'utf8')
print({k:len(v['cases']) for k,v in report.items()})
