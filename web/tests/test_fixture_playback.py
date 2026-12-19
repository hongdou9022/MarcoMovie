import json, sys, tempfile, threading, unittest, subprocess
from pathlib import Path
from urllib.request import Request, urlopen
from xml.etree.ElementTree import fromstring
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'scripts'))
from fixture_server import make_media,fixture
class Playback(unittest.TestCase):
    def test_category_search_detail_episode_seek_and_decode(self):
        with tempfile.TemporaryDirectory() as d:
            media=Path(d)/'sample.mp4';make_media(media)
            with fixture(0,media) as server:
                t=threading.Thread(target=server.serve_forever,daemon=True);t.start()
                try:
                    origin='http://127.0.0.1:'+str(server.server_port)
                    def get(url):
                        with urlopen(url,timeout=5) as r:return json.load(r)
                    cfg=get(origin+'/config.json');site=cfg['sites'][0];self.assertEqual(site['key'],'ct_sample')
                    self.assertEqual(get(site['api']+'?ac=list')['class'][0]['type_id'],'7')
                    vid=get(site['api']+'?wd=CloudTV')['list'][0]['vod_id']
                    item=get(site['api']+'?ac=detail&ids='+vid)['list'][0]
                    episodes=item['vod_play_url'].split('#');self.assertEqual(len(episodes),3)
                    url=episodes[2].split('$')[1];self.assertTrue(url.endswith('episode=3'))
                    with urlopen(Request(url,headers={'Range':'bytes=0-31'}),timeout=5) as r:
                        self.assertEqual(r.status,206);self.assertEqual(len(r.read()),32)
                    dec=subprocess.run(['ffmpeg','-nostdin','-v','error','-ss','95','-i',url,'-frames:v','1','-f','framemd5','-'],capture_output=True,check=True,timeout=30)
                    self.assertRegex(dec.stdout.decode(),r'(?m)^0,.*[0-9a-f]{32}$')
                    with urlopen(origin+'/xml?ac=detail&ids=42') as r:self.assertEqual(fromstring(r.read()).findtext('list/video/id'),'42')
                    self.assertEqual(get(origin+'/empty.json')['sites'],[]);self.assertNotIn('sites',get(origin+'/invalid.json'))
                finally:server.shutdown();t.join(3)
if __name__=='__main__':unittest.main()
