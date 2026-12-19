"""Exercise both independent production Android parser/source engines over real loopback HTTP."""
from pathlib import Path
import json, os, subprocess, tempfile, threading, sys, shutil
from fixture_server import fixture, make_media
ROOT=Path(__file__).resolve().parents[2]
def main():
    with tempfile.TemporaryDirectory(prefix='cloudtv_native_') as d:
        temp=Path(d);media=temp/'sample.mp4';make_media(media)
        with fixture(0,media) as server:
            t=threading.Thread(target=server.serve_forever,daemon=True);t.start()
            try:
                base='http://127.0.0.1:'+str(server.server_port)
                for kind in ('android-mobile','android-tv'):
                    folder=ROOT/kind
                    env=os.environ.copy()
                    env.setdefault('JAVA_HOME',str(Path(shutil.which('javac')).resolve().parent.parent))
                    subprocess.run([sys.executable,str(folder/'tests/run_direct_cms_import_checks.py')],env=env,check=True,stdout=subprocess.DEVNULL)
                    cp=os.pathsep.join(map(str,(folder/'build/direct-cms-import-checks',folder/'tests/lib/json-20240303.jar')))
                    subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',d,str(folder/'src/main/java/com/pilipala/marcomovie/HttpT4Engine.java'),str(ROOT/'web/tests/CloudTvNativeProbe.java')],check=True)
                    ep=subprocess.check_output(['java','-cp',d+os.pathsep+cp,'CloudTvNativeProbe',base],text=True).strip()
                    assert ep==base+'/media/sample.mp4?episode=3'
                    out=subprocess.check_output(['ffmpeg','-v','error','-nostdin','-ss','95','-i',ep,'-frames:v','1','-f','framemd5','-'],timeout=20)
                    assert any(x.startswith(b'0,') for x in out.splitlines())
                    print(kind,'real parser + JSON CMS/XML CMS/type-4 HTTP home/category/search/detail/episode 3; stable key; desktop FFmpeg decoded frame at 95s')
            finally:server.shutdown();t.join(3)
if __name__=='__main__':main()
