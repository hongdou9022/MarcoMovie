"""Exercise the production mobile chunk builder; the Android network observation is recorded in AL11."""
import pathlib, subprocess, tempfile
root=pathlib.Path(__file__).resolve().parents[1]
src=(root/'src/main/java/com/pilipala/marcomovie/MoviePlayer.java').read_text('utf8')
start=src.index('private static androidx.media3.datasource.DataSpec buildChunkSpec(')
end=src.index('static long[] parseResponseContentRange', start)
method=src[start:end].replace('androidx.media3.datasource.DataSpec','Spec')
harness="""import java.util.*;
class Check {
 static class C { static final long LENGTH_UNSET=-1; }
 static final String HEADER_CHUNKED_CLIENT="X-Marco-Chunked";
 static class Spec {
   long position,length; Map<String,String> httpRequestHeaders=new LinkedHashMap<>();
   Spec buildUpon(){ Spec s=new Spec();s.httpRequestHeaders.putAll(httpRequestHeaders);return s;}
   Spec setPosition(long x){position=x;return this;} Spec setLength(long x){length=x;return this;}
   Spec setHttpRequestHeaders(Map<String,String>x){httpRequestHeaders=x;return this;} Spec build(){return this;}
 }
 METHOD
 static void check(boolean b){if(!b)throw new AssertionError("wrong single-range ownership");}
 public static void main(String[] args){
  for(long off:new long[]{0L,17L,4294967311L}){
    Spec base=new Spec();base.httpRequestHeaders.put("rAnGe","bytes=7-14");base.httpRequestHeaders.put("X-Other","keep");
    Spec out=buildChunkSpec(base,off);List<String> ranges=new ArrayList<>();
    for(Map.Entry<String,String> kv:out.httpRequestHeaders.entrySet())if(kv.getKey().equalsIgnoreCase("Range"))ranges.add(kv.getValue());
    // OkHttpDataSource adds its own Range when DataSpec.position > 0.
    if(out.position!=0)ranges.add("bytes="+out.position+"-");
    check(ranges.equals(Collections.singletonList("bytes="+off+"-")));
    check(out.position==off && out.length==-1 && "1".equals(out.httpRequestHeaders.get(HEADER_CHUNKED_CLIENT)));
    check("keep".equals(out.httpRequestHeaders.get("X-Other")) && base.httpRequestHeaders.size()==2);
  } System.out.println("PASS zero, seek, 64-bit offset and case-insensitive stale headers");
 }
}
""".replace("METHOD",method)
with tempfile.TemporaryDirectory() as d:
 p=pathlib.Path(d)/'Check.java';p.write_text(harness,'utf8')
 subprocess.run(['javac','-encoding','UTF-8','-d',d,str(p)],check=True)
 subprocess.run(['java','-cp',d,'Check'],check=True)
