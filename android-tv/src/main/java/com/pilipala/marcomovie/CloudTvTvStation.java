package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Android TV only: secure account, conditional catalog, pairing and playback message I/O.
 * Kept out of the LAN remote and WebDAV pathways. Methods are serialized on receiver's IO executor. */
final class CloudTvTvStation {
    private static CloudTvTvStation self;
    static synchronized CloudTvTvStation of(Context context){if(self==null)self=new CloudTvTvStation(context.getApplicationContext());return self;}
    private final SharedPreferences prefs; private final Context app;
    private JSONObject session;private CloudTvSnapshot snapshot;private Cms.Config catalog;
    private volatile TvWebsiteMetadata media = TvWebsiteMetadata.LOCAL;
    TvWebsiteMetadata metadata() { return media; }
    private CloudTvTvStation(Context app){this.app=app;prefs=app.getSharedPreferences("cloudtv_tv_v2",0);
      try{String sealed=prefs.getString("session","");if(!prefs.getBoolean("signedOut",false)&&!sealed.isEmpty())session=new JSONObject(SecureStorage.decrypt(sealed));}catch(Exception ignored){prefs.edit().remove("session").apply();}
      if (session != null) try {
          media = TvWebsiteMetadata.read(session.optJSONObject("tvMedia"));
      } catch (Exception invalid) {
          session.remove("tvMedia");
          session.remove("tvMediaTag");
      }
    }

    boolean refreshArtwork(long expected) throws Exception {
        String cached;
        synchronized (this) {
            assertGeneration(expected);
            cached = session.optString("tvMediaTag","");
        }
        R response = api(expected,"me/media-settings/device","GET",null,cached);
        if (response.code == 304 && (cached.isEmpty() || !cached.equals(response.etag)))
            response = api(expected,"me/media-settings/device","GET",null,null);
        synchronized (this) {
            assertGeneration(expected);
            if (response.code == 304 && !cached.isEmpty() && cached.equals(response.etag)) return false;
            if (response.code == 403 || response.code == 404) {
                if (media == TvWebsiteMetadata.LOCAL) return false;
                session.remove("tvMedia");
                session.remove("tvMediaTag");
                media = TvWebsiteMetadata.LOCAL;
            } else {
                if (response.code != 200) throw new IOException("网站影片资料设置暂不可用");
                JSONObject profile = response.object();
                TvWebsiteMetadata changed = TvWebsiteMetadata.read(profile);
                session.put("tvMedia",profile).put("tvMediaTag",response.etag);
                media = changed;
            }
            persist();
            return true;
        }
    }
    synchronized String accountScope()throws Exception{if(session==null)throw new IOException();return sha(session.getString("url")+"\n"+session.getString("id"));}
    synchronized boolean persisted(){return !prefs.getString("session","").isEmpty()&&!prefs.getBoolean("signedOut",false);}
    synchronized String service() throws Exception {assertGeneration(epoch);return session.getString("url");}
    synchronized String name(){return session==null?"":session.optString("name");}
    private void persist(){if(session!=null)try{String enc=SecureStorage.encrypt(session.toString());if(!enc.isEmpty()){prefs.edit().putString("session",enc).remove("signedOut").commit();return;}}catch(Exception ignored){}prefs.edit().remove("session").commit();}
    static String checkedOrigin(String value)throws Exception{return TvAccountOrigin.parse(value);}
    private static String sha(String value)throws Exception{StringBuilder b=new StringBuilder();for(byte x:MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))b.append(String.format(Locale.ROOT,"%02x",x&255));return b.toString();}
    private final Object loginLock=new Object();
    private final java.util.Set<HttpURLConnection> requests=java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<HttpURLConnection,Boolean>());
    private void cancelRequests(){for(HttpURLConnection connection:requests)try{connection.disconnect();}catch(RuntimeException ignored){}}
    void login(String url,String user,String password)throws Exception{
      synchronized(loginLock){long started;synchronized(this){started=epoch;if(session!=null)throw new IOException("请先退出当前账号");}String base=checkedOrigin(url),install=prefs.getString("installation","");
      if(install.isEmpty()){install=UUID.randomUUID().toString();if(!prefs.edit().putString("installation",install).commit())throw new IOException("安装标识不可用");}
      R r=http(base,"auth/login","POST",new JSONObject().put("clientKind","android_tv").put("installationId",install).put("username",user.trim()).put("password",password),null,null);
      if(r.code==401)throw new IOException("账号或密码错误，或账号不可用");if(r.code==403)throw new IOException("此设备已被撤销或类型不匹配");JSONObject data=r.object(),u=data.getJSONObject("user");JSONObject next=new JSONObject().put("url",base).put("name",u.getString("username")).put("id",u.getString("id")).put("deviceId",required(data,"deviceId")).put("access",required(data,"accessToken")).put("refresh",required(data,"refreshToken"));synchronized(this){if(epoch!=started||session!=null)throw new IOException("登录已取消，请重试");session=next;++epoch;persist();}}
    }
    static final class R{final int code;final String raw,etag;final long revision;R(int c,String r,String e,long v){code=c;raw=r;etag=e;revision=v;}
      void ok()throws Exception{if(code<200||code>=300)throw new IOException("CloudTV "+code);} JSONObject object()throws Exception{ok();return new JSONObject(raw);}JSONArray array()throws Exception{ok();return new JSONArray(raw);}}
    static long retryAt(java.net.HttpURLConnection c){long now=System.currentTimeMillis();String v=c.getHeaderField("Retry-After");if(v==null)return now+30000;
        try{long sec=Long.parseLong(v.trim());return sec<0?now+30000:now+Math.min(sec,(Long.MAX_VALUE-now)/1000L)*1000L;}catch(Exception date){return Math.max(now+1000L,c.getHeaderFieldDate("Retry-After",now+30000L));}}
    private static String libraryFailure(HttpURLConnection h){
        try(InputStream in=h.getErrorStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(in==null)return "";
            byte[] buf=new byte[2048];int n;
            while((n=in.read(buf))!=-1){if(out.size()+n>65536)return "";out.write(buf,0,n);}
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }catch(Exception ignored){return "";}
    }
    static String publicError(java.net.HttpURLConnection c){try(java.io.InputStream in=c.getErrorStream()){if(in==null)return "";byte[] b=new byte[4096];int n=0;
        while(n<b.length){int r=in.read(b,n,b.length-n);if(r<=0)break;n+=r;}String e=new JSONObject(new String(b,0,n,java.nio.charset.StandardCharsets.UTF_8)).optString("error");
        return "pending".equals(e)?"pending":"";}catch(Exception ignored){return "";}}
    private R http(String base,String path,String method,JSONObject data,String token,String tag)throws Exception{return http(base,path,method,data,token,tag,1);}
    private R http(String base,String path,String method,JSONObject data,String token,String tag,int librarySchema)throws Exception{
      if((!path.matches("[A-Za-z0-9_/-]+")&&!path.matches("me/library/snapshot[?]limit=100(&page=[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+)?"))||path.startsWith("/")||path.contains("//"))throw new IOException("无效请求");
      HttpURLConnection h=(HttpURLConnection)new URL(base+"/api/v2/"+path).openConnection(Proxy.NO_PROXY);requests.add(h);
      try{h.setConnectTimeout(7500);h.setReadTimeout(12000);h.setUseCaches(false);h.setInstanceFollowRedirects(false);h.setRequestMethod(method);
        if(librarySchema==2 && path.startsWith("me/library/"))h.setRequestProperty("X-Library-Schema","2");
        if(token!=null)h.setRequestProperty("Authorization","Bearer "+token);if(tag!=null&&!tag.isEmpty())h.setRequestProperty("PATCH".equals(method)?"If-Match":"If-None-Match",tag);
        if(data!=null){h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");try(OutputStream o=h.getOutputStream()){o.write(data.toString().getBytes(StandardCharsets.UTF_8));}}
        int status=h.getResponseCode();if(status==429)return new R(status,"","",retryAt(h));if(status>=300&&status!=304)return new R(status,status==503?publicError(h):status==409&&path.startsWith("me/library/")?libraryFailure(h):"","",0);
        String e=h.getHeaderField("ETag");long revision=0;try{revision=Long.parseLong(h.getHeaderField("X-CloudTV-Revision"));}catch(Exception ignored){}
        if(status==304)return new R(status,"",e,revision);try(InputStream in=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
          byte[] b=new byte[8192];int n;while((n=in.read(b))>=0){if(n+out.size()>4194304)throw new IOException("响应过大");out.write(b,0,n);}
          return new R(status,new String(out.toByteArray(),StandardCharsets.UTF_8),e,revision);}
      }finally{requests.remove(h);h.disconnect();}}
    private volatile long epoch;
    long generation(){return epoch;}
    synchronized void assertGeneration(long g)throws IOException{if(session==null||g!=epoch)throw new IOException("账号已切换或登录已失效");}
    private final Object tokenRotation=new Object();
    R api(String path,String method,JSONObject body,String etag)throws Exception{return api(generation(),path,method,body,etag);}
    R api(long expected,String path,String method,JSONObject body,String etag)throws Exception{return api(expected,path,method,body,etag,1);}
    R api(long expected,String path,String method,JSONObject body,String etag,int librarySchema)throws Exception{
      final String origin,access;final long g;
      synchronized(this){g=expected;assertGeneration(g);origin=session.getString("url");access=session.getString("access");}
      R r=http(origin,path,method,body,access,etag,librarySchema);assertGeneration(g);
      if(r.code!=401||"auth/logout".equals(path))return r;
      String fresh;
      synchronized(tokenRotation){
        String refresh;synchronized(this){assertGeneration(g);refresh=access.equals(session.getString("access"))?session.getString("refresh"):null;}
        if(refresh!=null){
          R n=http(origin,"auth/refresh","POST",new JSONObject().put("refreshToken",refresh),null,null);
          synchronized(this){assertGeneration(g);if(n.code==401||n.code==403){clear();throw new IOException("登录已失效");}
            JSONObject j=n.object();String at=required(j,"accessToken"),rt=required(j,"refreshToken");session.put("access",at).put("refresh",rt);persist();}}
        synchronized(this){assertGeneration(g);fresh=session.getString("access");}
      }
      r=http(origin,path,method,body,fresh,etag,librarySchema);
      synchronized(this){assertGeneration(g);if(r.code==401){clear();throw new IOException("登录已失效");}}return r;
    }
    private static String required(JSONObject j,String key)throws Exception{String v=j.getString(key);if(v.trim().isEmpty())throw new IOException("账号响应无效");return v;}
    synchronized String deviceId()throws Exception{assertGeneration(epoch);return session.optString("deviceId","");}
    void verifyIdentity()throws Exception{verifyIdentity(null);}
    void verifyIdentity(MainActivity a)throws Exception{long gen=generation();JSONObject j=api("me","GET",null,null).object();
      synchronized(this){assertGeneration(gen);String id=required(j,"deviceId");if(!session.getString("id").equals(j.getString("id"))||!"android_tv".equals(j.optString("kind"))||(!deviceId().isEmpty()&&!deviceId().equals(id))){clear();throw new IOException("设备身份已改变");}
        if(deviceId().isEmpty()){session.put("deviceId",id);persist();}
        Object value=j.opt("libraryRevision");
        if(a!=null&&!a.privateMode&&!a.isFinishing()&&!a.isDestroyed()&&value instanceof Number){
          long revision=((Number)value).longValue();
          if(revision>=0&&revision<=9007199254740991L)ViewingLibrary.onRevision(a,accountScope(),revision);
        }
      }}
    JSONArray devices()throws Exception{return devices(null);}
    JSONArray devices(MainActivity a)throws Exception{verifyIdentity(a);return api("me/devices","GET",null,null).array();}
    void revoke(String id,long gen)throws Exception{assertGeneration(gen);if(!id.matches("[A-Za-z0-9_-]{1,128}"))throw new IOException("无效设备");String mine=deviceId();if(mine.isEmpty())throw new IOException("请先核验本机身份");
      api(gen,"me/devices/"+id,"DELETE",null,null).ok();synchronized(this){assertGeneration(gen);if(mine.equals(id))clear();}}
    private AtomicFile cache()throws Exception{File dir=new File(app.getNoBackupFilesDir(),"cloudtv-tv");if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException();return new AtomicFile(new File(dir,sha(session.getString("url")+"\n"+session.getString("id"))+".json"));}
    private void install(CloudTvSnapshot next, Cms.Config config) throws Exception {
        String owner = accountScope();
        if (config != null) {
            for (Cms.Site site : config.sites) CloudTvManagedSites.remember(owner, site,generation());
        }
        catalog = config;
        snapshot = next;
    }

    private static Cms.Config parseCatalog(CloudTvSnapshot value) throws Exception {
        if (value.empty()) return null;
        if (value.count > 0) return Cms.parseConfig(value.raw, "");
        // Only the live picker needs this payload. Never offer a placeholder as a VOD site.
        Cms.Config playlists = new Cms.Config();
        playlists.raw = value.raw;
        playlists.spider = "";
        return playlists;
    }
    synchronized long catalogTime() { return snapshot == null ? 0 : snapshot.savedAt; }
    synchronized String catalogSummary() {
        return snapshot == null ? "此账号暂无启用线路" : snapshot.summary();
    }

    private final Object publishLock=new Object();
    synchronized Cms.Config cachedConfig() throws Exception {
        if(session==null||prefs.getBoolean("denied."+accountScope(),false))return null;
        if(snapshot==null){try{CloudTvSnapshot saved=new CloudTvSnapshot(new JSONObject(new String(cache().readFully(),StandardCharsets.UTF_8)));
            install(saved,parseCatalog(saved));}catch(Exception missingOrInvalid){return null;}}
        return catalog;
    }
    synchronized String cacheLabel(){return snapshot==null?"":(snapshot.empty()?"此账号暂无已启用线路 · ":"")+snapshot.cacheLabel();}
    int sync()throws Exception{return sync(generation());}
    private int sync(long g)throws Exception{
        synchronized(publishLock){
            assertGeneration(g);String scope=accountScope();CloudTvSnapshot previous;
            synchronized(this){cachedConfig();previous=snapshot;if(prefs.getLong("retry."+scope,0)>System.currentTimeMillis())throw new IOException("网站限制请求频率，请稍后重试");}
            R r=api(g,"me/subscription/config","GET",null,previous==null?null:previous.etag);
            if(r.code==304&&(previous==null||!previous.etag.equals(r.etag)||r.revision<=0))r=api(g,"me/subscription/config","GET",null,null);
            synchronized(this){assertGeneration(g);
              if(r.code==429){prefs.edit().putLong("retry."+scope,r.revision).apply();throw new IOException("网站限制请求频率，请稍后重试");}
              if(r.code==403){snapshot=null;catalog=null;if(!prefs.edit().putBoolean("denied."+scope,true).commit())cache().delete();throw new CloudTvSnapshot.AccessDenied();}
              CloudTvSnapshot next=CloudTvSnapshot.receive(previous,r.code,r.raw,r.etag,r.revision);
              if(next==previous)return next.count;
              Cms.Config parsed=parseCatalog(next);AtomicFile file=cache();FileOutputStream out=null;
              try{out=file.startWrite();out.write(next.encode());file.finishWrite(out);}catch(Exception failure){if(out!=null)file.failWrite(out);throw failure;}
              if(!prefs.edit().remove("denied."+scope).commit())throw new IOException("无法恢复订阅访问");
              install(next,parsed);return next.count;
            }
        }
    }
    static final class Library {
        final List<Cms.Site> sites;
        final String suffix;

        Library(Cms.Config config, String suffix) {
            this.sites = config == null ? new ArrayList<>() : new ArrayList<>(config.sites);
            this.suffix = suffix;
        }
    }

    Library available() throws Exception {
        long g=generation();try {
            sync(g);
            synchronized(this){assertGeneration(g);return new Library(catalog, "");}
        } catch (CloudTvSnapshot.AccessDenied denied) {
            throw denied;
        } catch (Exception offline) {
            synchronized(this){assertGeneration(g);if (snapshot == null) throw offline;
            return new Library(catalog, " · " + snapshot.cacheLabel());}
        }
    }
    Cms.Site site(String line,long required)throws Exception{return site(line,required,generation());}
    Cms.Site site(String line,long required,long gen)throws Exception{sync(gen);assertGeneration(gen);if(catalog!=null&&snapshot.revision>=required)for(Cms.Site s:catalog.sites)if(CloudTvManagedSites.wireKey(s).equals("ct_"+line))return s;throw new IOException("线路已变化或不可用");}
    private void clear(){++epoch;media=TvWebsiteMetadata.LOCAL;cancelRequests();prefs.edit().remove("session").putBoolean("signedOut",true).commit();try{if(session!=null){app.getSharedPreferences("cloudtv_tv_settings",0).edit().remove(accountScope()).remove(accountScope()+".remote").apply();cache().delete();}}catch(Exception ignored){}session=null;snapshot=null;catalog=null;persist();}
    void logout(){JSONObject former;synchronized(this){former=session;clear();}if(former!=null)try{http(former.getString("url"),"auth/logout","POST",new JSONObject(),former.getString("access"),null);}catch(Exception offline){/* already signed out locally */}}
}
