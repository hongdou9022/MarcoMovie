"""Execute bounded, expiry and isolation behaviour for definitive public artwork failures."""
from pathlib import Path
import subprocess,tempfile
src=Path(__file__).resolve().parents[1]/'src/main/java/com/pilipala/marcomovie'
with tempfile.TemporaryDirectory() as t:
    p=Path(t)/'Test.java';p.write_text('''package com.pilipala.marcomovie;
class Test {
  static void ok(boolean x){if(!x) throw new AssertionError();}
  public static void main(String[] args){
    PosterFailureCooldown c=new PosterFailureCooldown();
    ok(PosterFailureCooldown.permanentMiss(404)&&PosterFailureCooldown.permanentMiss(410));
    for(int s:new int[]{200,401,403,408,429,500,503}) ok(!PosterFailureCooldown.permanentMiss(s));
    c.failed("generation1/url",100);ok(c.cooling("generation1/url",101));
    ok(!c.cooling("generation2/url",101)&&!c.cooling("generation1/newurl",101));
    ok(c.cooling("generation1/url",120099)&&!c.cooling("generation1/url",120100));
    c.failed(null,1);ok(!c.cooling(null,2));c.failed("old",4);ok(!c.cooling("old",2));
    for(int i=0;i<257;i++)c.failed("key"+i,10);ok(!c.cooling("key0",11)&&c.cooling("key256",11));
  }
}''','utf8')
    subprocess.run(['javac','-encoding','UTF-8','-d',t,str(src/'PosterFailureCooldown.java'),str(p)],check=True)
    subprocess.run(['java','-cp',t,'com.pilipala.marcomovie.Test'],check=True)
app=(src/'ImageLoader.java').read_text('utf8')
assert 'source.headers.isEmpty()' in app and 'if (!a.privateMode' in app
assert 'missingAgents == userAgents.length' in app
print('PASS public-only missing artwork, scope, response classes, cap and expiry')
