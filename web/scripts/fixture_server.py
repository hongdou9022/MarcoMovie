"""Loopback-only synthetic JSON/XML/TVBox service with generated, seekable MP4.
Run: python scripts/fixture_server.py (from web). No real catalogue, media, or tokens.
Do not expose outside the host. Use adb reverse only on designated QA devices.
"""
import argparse, functools, json, re, subprocess, tempfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit, parse_qs
from xml.etree.ElementTree import Element, SubElement, tostring

def encode(x): return json.dumps(x,ensure_ascii=False,separators=(',',':')).encode()
def make_media(dest):
    subprocess.run(['ffmpeg','-nostdin','-v','error','-f','lavfi','-i','testsrc2=size=240x136:rate=10',
        '-t','100','-c:v','libx264','-preset','ultrafast','-crf','32','-g','10','-pix_fmt','yuv420p',
        '-movflags','+faststart','-an',str(dest)],check=True,timeout=120)
class Handler(BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def do_HEAD(self): self.respond(False)
    def do_GET(self): self.respond(True)
    def respond(self,body):
        origin='http://127.0.0.1:'+str(self.server.server_port)
        parsed=urlsplit(self.path); p=parsed.path; q=parse_qs(parsed.query)
        sites=[dict(key='ct_sample',name='CloudTV 合成节目',type=1,api=origin+'/cms',searchable=1,quickSearch=1)]
        if p=='/media/sample.mp4':
            data=self.server.media.read_bytes(); n=len(data); low,high=0,n-1; code=200
            r=self.headers.get('Range')
            if r:
                m=re.fullmatch(r'bytes=(\d+)-(\d*)',r)
                if not m or int(m[1])>=n or (m[2] and int(m[2])<int(m[1])):
                    self.send_response(416); self.send_header('Content-Range','bytes */'+str(n));self.end_headers();return
                low=int(m[1]);high=min(int(m[2]),high) if m[2] else high;code=206
            self.send_response(code);self.send_header('Content-Type','video/mp4')
            self.send_header('Accept-Ranges','bytes')
            if code==206:self.send_header('Content-Range',f'bytes {low}-{high}/{n}')
            self.send_header('Content-Length',str(high-low+1));self.end_headers()
            if body:self.wfile.write(data[low:high+1])
            return
        if p=='/config.json':payload=dict(sites=sites,lives=[],parses=[])
        elif p=='/empty.json':payload=dict(sites=[],lives=[],parses=[])
        elif p=='/invalid.json':payload=dict(error='invalid')
        elif p=='/warehouse.json':payload={'urls':[{'name':'child','url':'config.json'}]}
        elif p=='/cases.json':
            payload=dict(sites=sites+[dict(key='ct_xml',name='XML',type=0,api=origin+'/xml'),
                dict(key='ct_type4',name='Type4',type=4,api=origin+'/type4'),
                dict(key='ct_unavailable',name='Unsupported plugin',type=3,api='csp_Synthetic',ext='./ext.json')],
                spider='./synthetic-unavailable.jar')
        elif p=='/type4' and 'play' in q:
            requested=q['play'][0]
            known=[origin+'/media/sample.mp4?episode='+str(i) for i in range(1,4)]
            if requested not in known or q.get('flag',[''])[0]!='fixture':
                self.send_error(404);return
            payload={'url':requested,'parse':0}
        elif p in ('/cms','/xml','/type4'):
            video=dict(vod_id='42',type_id='7',type_name='Synthetic',vod_name='CloudTV 測试',vod_pic='',
                vod_play_from='fixture',vod_play_url='#'.join('Episode '+str(i)+'$'+origin+'/media/sample.mp4?episode='+str(i) for i in range(1,4)))
            videos=[] if q.get('ids',['42'])[0]!='42' else [video]
            payload={'class':[dict(type_id='7',type_name='Synthetic')],'page':1,'pagecount':1,'limit':20,'total':len(videos),'list':videos}
            if p=='/xml':
                root=Element('rss',version='5.1');cl=SubElement(root,'class');SubElement(cl,'ty',id='7').text='Synthetic'
                group=SubElement(root,'list',page='1',pagecount='1',pagesize='20',recordcount=str(len(videos)))
                for v in videos:
                    elem=SubElement(group,'video')
                    for k,val in [('id','42'),('tid','7'),('type','Synthetic'),('name',v['vod_name']),('pic','')]:SubElement(elem,k).text=val
                    SubElement(SubElement(elem,'dl'),'dd',flag='fixture').text=v['vod_play_url']
                return self._send(tostring(root,encoding='utf-8',xml_declaration=True),'application/xml',body)
        else:self.send_error(404);return
        self._send(encode(payload),'application/json; charset=utf-8',body)
    def _send(self,data,mime,body):
        self.send_response(200);self.send_header('Content-Type',mime);self.send_header('Content-Length',str(len(data)));self.end_headers()
        if body:self.wfile.write(data)
def fixture(port,media):
    server=ThreadingHTTPServer(('127.0.0.1',port),Handler);server.media=media;return server
if __name__=='__main__':
    ap=argparse.ArgumentParser();ap.add_argument('--port',type=int,default=18761);args=ap.parse_args()
    with tempfile.TemporaryDirectory() as d:
        path=Path(d)/'sample.mp4';make_media(path)
        with fixture(args.port,path) as server:
            print('Fixture: http://127.0.0.1:%s/config.json'%server.server_port,flush=True)
            server.serve_forever()
