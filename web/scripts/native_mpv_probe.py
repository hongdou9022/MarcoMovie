"""Windows Release libmpv decodes 95s of the same synthetic third episode, with user configs disabled."""
from pathlib import Path
from fixture_server import fixture,make_media
from tempfile import TemporaryDirectory
from threading import Thread
import argparse,ctypes as c,hashlib,json,os,struct,time,uuid

def main():
    p=argparse.ArgumentParser();p.add_argument('--dll',type=Path,required=True);p.add_argument('--output',type=Path,required=True);a=p.parse_args()
    out=(a.output/uuid.uuid4().hex[:8]).resolve();out.mkdir(parents=True)
    with TemporaryDirectory() as d,os.add_dll_directory(str(a.dll.resolve().parent)):
        media=Path(d)/'movie.mp4';make_media(media)
        with fixture(0,media) as server:
            t=Thread(target=server.serve_forever,daemon=True);t.start()
            m=c.CDLL(str(a.dll.resolve()))
            def defn(name,ret,*args):
                f=getattr(m,name);f.restype=ret;f.argtypes=args;return f
            handle=c.c_void_p;st=c.c_char_p;err=defn('mpv_error_string',st,c.c_int)
            def ok(r,ctx):
                if r<0:raise RuntimeError(ctx+': '+err(r).decode(errors='replace'))
            create=defn('mpv_create',handle);destroy=defn('mpv_terminate_destroy',None,handle);opt=defn('mpv_set_option_string',c.c_int,handle,st,st);init=defn('mpv_initialize',c.c_int,handle);command=defn('mpv_command',c.c_int,handle,c.POINTER(st))
            h=create();assert h
            try:
                for k,v in {'config':'no','load-scripts':'no','audio':'no','sub':'no','hwdec':'no','start':'95','pause':'yes','vo':'null','msg-level':'all=no'}.items():ok(opt(h,k.encode(),v.encode()),k)
                ok(init(h),'init');url=f'http://127.0.0.1:{server.server_port}/media/sample.mp4?episode=3'.encode();ok(command(h,(st*3)(b'loadfile',url,None)),'loadfile')
                prop=defn('mpv_get_property',c.c_int,handle,st,c.c_int,c.c_void_p)
                dim=c.c_int64();pos=c.c_double();time_limit=time.monotonic()+25
                while time.monotonic()<time_limit:
                    if prop(h,b'width',4,c.byref(dim))==0 and dim.value>0 and prop(h,b'time-pos',5,c.byref(pos))==0 and 94<=pos.value<=96:break
                    time.sleep(.12)
                else:raise RuntimeError('native player never reported a decoded frame near 95s')
                class Data(c.Structure):_fields_=[('data',c.c_void_p),('size',c.c_size_t)]
                class Node(c.Structure):pass
                class Nodes(c.Structure):_fields_=[('num',c.c_int),('values',c.POINTER(Node)),('keys',c.POINTER(c.c_char_p))]
                class Val(c.Union):_fields_=[('s',st),('i',c.c_int64),('d',c.c_double),('nodes',c.POINTER(Nodes)),('bytes',c.POINTER(Data))]
                Node._fields_=[('v',Val),('fmt',c.c_int)]
                get=defn('mpv_command_ret',c.c_int,handle,c.POINTER(st),c.POINTER(Node));free=defn('mpv_free_node_contents',None,c.POINTER(Node));result=Node()
                ok(get(h,(st*3)(b'screenshot-raw',b'video',None),c.byref(result)),'screenshot-raw')
                try:
                    assert result.fmt==8
                    entries=result.v.nodes.contents;fields={entries.keys[i].decode():entries.values[i] for i in range(entries.num)}
                    width,height,stride=[fields[k].v.i for k in ('w','h','stride')];mode=fields['format'].v.s.decode()
                    dat=fields['data'].v.bytes.contents;assert fields['data'].fmt==9 and 0<dat.size<=128*1024*1024
                    raw=c.string_at(dat.data,dat.size);assert width>0 and height>0 and len(raw)>=stride*height and len(set(raw[:200000]))>8
                    from PIL import Image
                    decoder={'bgr0':'BGRX','bgra':'BGRA','rgb0':'RGBX','rgba':'RGBA','rgb24':'RGB','bgr24':'BGR'}[mode.lower()]
                    im=Image.frombytes('RGBA' if decoder in ('BGRA','RGBA') else 'RGB',(width,height),raw,'raw',decoder,stride,1)
                    dest=out/'frame.png';im.save(dest);print(json.dumps(dict(nativeMpv=True,episode=3,measuredSeconds=round(pos.value,3),appUI=False,width=width,height=height,frameSHA256=hashlib.sha256(dest.read_bytes()).hexdigest())))
                finally:free(c.byref(result))
            finally:destroy(h);server.shutdown();t.join(3)
if __name__=='__main__':main()
