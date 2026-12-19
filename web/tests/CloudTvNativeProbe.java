import com.pilipala.marcomovie.Cms;
import com.pilipala.marcomovie.JsonCmsEngine;
import com.pilipala.marcomovie.HttpT4Engine;
import com.pilipala.marcomovie.SourceEngine;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Invoked twice against each project's separately compiled native classes. No mock transport. */
public final class CloudTvNativeProbe {
    private static void require(boolean ok){if(!ok)throw new AssertionError();}
    static String text(String url) throws Exception {
        try(InputStream in=new URL(url).openStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[4096];int n;while((n=in.read(b))>=0)out.write(b,0,n);return new String(out.toByteArray(),StandardCharsets.UTF_8);}
    }
    public static void main(String[] args) throws Exception{
        String base=args[0];if(!new URL(base).getHost().equals("127.0.0.1"))throw new IllegalArgumentException();
        String raw=text(base+"/config.json");Cms.Config cfg=Cms.parseConfig(raw,base+"/config.json");
        require(cfg.sites.size()==1);Cms.Site s=cfg.sites.get(0);require("ct_sample".equals(s.key));
        require(s.key.equals(Cms.parseConfig(raw,base+"/config.json").sites.get(0).key));
        JsonCmsEngine e=new JsonCmsEngine(s);require(Cms.categories(e.home()).size()==1);
        require(Cms.listing(e.category("7",1)).videos.size()==1);require(Cms.listing(e.search("CloudTV",1)).videos.size()==1);
        Cms.Video v=Cms.listing(e.detail("42")).videos.get(0);require(v.lines.size()==1 && v.lines.get(0).episodes.size()==3);
        String episode=v.lines.get(0).episodes.get(2).url;require(episode.equals(base+"/media/sample.mp4?episode=3"));
        HttpURLConnection c=(HttpURLConnection)new URL(episode).openConnection();c.setRequestProperty("Range","bytes=0-31");
        require(c.getResponseCode()==206);try(InputStream in=c.getInputStream()){require(in.read()!=-1);}finally{c.disconnect();}
        Cms.Config mixed=Cms.parseConfig(text(base+"/cases.json"),base+"/cases.json");
        int tested=0;
        for(Cms.Site entry:mixed.sites){
            if(entry.type!=0 && entry.type!=1 && entry.type!=4)continue;
            SourceEngine run=HttpT4Engine.eligible(entry)?new HttpT4Engine(entry):new JsonCmsEngine(entry);
            require(Cms.categories(run.home()).size()==1);
            require(Cms.listing(run.category("7",1)).videos.size()==1);
            require(Cms.listing(run.search("CloudTV",1)).videos.size()==1);
            Cms.Video row=Cms.listing(run.detail("42")).videos.get(0);
            require(row.lines.get(0).episodes.get(2).url.equals(episode));
            if(entry.type==4)require(new org.json.JSONObject(run.player("fixture",episode)).getString("url").equals(episode));
            tested++;
        }
        require(tested==3);
        System.out.println(episode);
    }
}
