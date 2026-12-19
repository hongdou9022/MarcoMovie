"""Run the genuine desktop CMS stack against the same authorized loopback fixture as Android.
FFmpeg frame decoding is checked separately from any in-app renderer or native device sign-off."""
from pathlib import Path
from threading import Thread
from tempfile import TemporaryDirectory
import os, subprocess, argparse, shutil
from fixture_server import make_media,fixture

def main():
    p=argparse.ArgumentParser()
    p.add_argument('--project',type=Path,default=Path(__file__).resolve().parents[2]/'flutter')
    p.add_argument('--sdk',type=Path)
    a=p.parse_args()
    with TemporaryDirectory() as tmp:
        media=Path(tmp)/'fixture.mp4';make_media(media)
        with fixture(0,media) as server:
            thread=Thread(target=server.serve_forever,daemon=True);thread.start()
            try:
                env=dict(os.environ,CI='true',FLUTTER_SUPPRESS_ANALYTICS='true',CLOUDTV_LOOPBACK_FIXTURE=f'http://127.0.0.1:{server.server_port}/config.json')
                if a.sdk:
                    sdk=a.sdk.resolve();env['FLUTTER_ROOT']=str(sdk)
                    runner=[str(sdk/'bin/cache/dart-sdk/bin'/('dart.exe' if os.name=='nt' else 'dart')),str(sdk/'bin/cache/flutter_tools.snapshot')]
                else:runner=[shutil.which('flutter') or 'flutter']
                subprocess.run([*runner,'--no-version-check','test','--no-pub','--reporter','expanded','test/cloudtv_contract_test.dart','test/cloudtv_fixture_media_test.dart'],env=env,cwd=a.project.resolve(),check=True,timeout=240)
            finally:
                server.shutdown();thread.join(timeout=2)

if __name__=='__main__':main()
