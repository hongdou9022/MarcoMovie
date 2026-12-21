"""Trigger the actual compiled native preference filters with stable viewing keys and portable settings."""
from pathlib import Path
import os,json,subprocess,tempfile
here=Path(__file__).resolve().parent;root=here.parents[2];res={}
for kind,call in [('mobile','MobilePortableChange.relevant(k,app,theme,danmu)'),('tv','TvFieldSignal.schedules(k,app,danmu)')]:
 with tempfile.TemporaryDirectory() as t:
  d=root/('android-'+kind);probe=Path(t)/'SettingsTriggers.java';probe.write_text('''package com.pilipala.marcomovie; class SettingsTriggers{
 static int n=0;static void test(String k,boolean app,boolean theme,boolean danmu,boolean expected){if(('''+call+''')!=expected)throw new AssertionError("wrong dispatch for "+k);n++;}
 public static void main(String[] xs){for(String k:new String[]{Prefs.WATCH_HISTORY,Prefs.FAVORITES,"library.abc.edit.progress.1","library.abc.cursor","library.abc.sample.10","library.abc.flight","unrelated","paired.tv.claim","poster.download.status"})test(k,true,false,false,false);
 for(String k:new String[]{"cloudtv.resume",Prefs.PLAYER_ENGINE,Prefs.DECODER_MODE,Prefs.PLAY_SPEED,Prefs.SKIP_INTRO,Prefs.SKIP_OUTRO,Prefs.SUBTITLE_SIZE,Prefs.DANMAKU_DEFAULT})test(k,true,false,false,true);
 for(String k:new String[]{DanmuSettingsPanel.KEY_ENABLED,DanmuSettingsPanel.KEY_OPACITY,DanmuSettingsPanel.KEY_DISPLAY_AREA,DanmuSettingsPanel.KEY_FONT_SIZE,DanmuSettingsPanel.KEY_BLOCK_RULES})test(k,false,false,true,true);
 test(Prefs.WATCH_HISTORY,false,false,true,false);test(Prefs.PLAY_SPEED,false,false,true,false);test(null,true,false,false,true);test(null,false,false,false,false);test("theme_mode",false,true,false,'''+str(kind=='mobile').lower()+''');System.out.println(n);}}
''','utf8')
  cp=os.pathsep.join([t,str(d/'build/classes'),str(Path(os.environ['ANDROID_HOME'])/'platforms/android-36/android.jar'),str(d/'tests/lib/json-20240303.jar')]);subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',t,str(probe)],check=True)
  proc=subprocess.run(['java','-cp',cp,'com.pilipala.marcomovie.SettingsTriggers'],capture_output=True,text=True);assert proc.returncode==0,(kind,proc.stderr)
  res[kind]=int(proc.stdout.strip());assert res[kind]==27
(here/'al14-evidence/settings-traffic-filters.json').write_text(json.dumps({'basis':'production key dispatch on host JVM; not a native measured HTTP rate','checks':res},indent=2),'utf8');print(res)
