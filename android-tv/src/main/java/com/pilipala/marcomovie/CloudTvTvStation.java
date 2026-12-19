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
    private JSONObject session;private String tag="";private long version;private Cms.Config catalog;
    private CloudTvTvStation(Context app){this.app=app;prefs=app.getSharedPreferences("cloudtv_tv_v2",0);
      try{String sealed=prefs.getString("session","");if(!sealed.isEmpty())session=new JSONObject(SecureStorage.decrypt(sealed));}catch(Exception ignored){prefs.edit().remove("session").apply();}}
    synchronized String accountScope()throws Exception{if(session==null)throw new IOException();return sha(session.getString("url")+"\n"+session.getString("id"));}
    synchronized String name(){return session==null?"":session.optString("name");}
    private void persist(){if(session!=null)try{String enc=SecureStorage.encrypt(session.toString());if(!enc.isEmpty()){prefs.edit().putString("session",enc).commit();return;}}catch(Exception ignored){}prefs.edit().remove("session").commit();}
    static String checkedOrigin(String v)throws Exception{URI u=new URI(v.trim());
      if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||(!u.getPath().isEmpty()&&!"/".equals(u.getPath())))throw new IOException("服务地址无效");
      return new URI("https",null,u.getHost().toLowerCase(Locale.ROOT),u.getPort(),null,null,null).toASCIIString();}
    private static String sha(String value)throws Exception{StringBuilder b=new StringBuilder();for(byte x:MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))b.append(String.format(Locale.ROOT,"%02x",x&255));return b.toString();}
    synchronized void login(String url,String user,String password)throws Exception{
      if(session!=null)throw new IOException("请先退出当前账号");String base=checkedOrigin(url),install=prefs.getString("installation","");
      if(install.isEmpty()){install=UUID.randomUUID().toString();if(!prefs.edit().putString("installation",install).commit())throw new IOException("安装标识不可用");}
      R r=http(base,"auth/login","POST",new JSONObject().put("clientKind","android_tv").put("installationId",install).put("username",user.trim()).put("password",password),null,null);
      JSONObject data=r.object(),u=data.getJSONObject("user");session=new JSONObject().put("url",base).put("name",u.getString("username")).put("id",u.getString("id")).put("access",data.getString("accessToken")).put("refresh",data.getString("refreshToken"));persist();
    }
    static final class R{final int code;final String raw,etag;final long revision;R(int c,String r,String e,long v){code=c;raw=r;etag=e;revision=v;}
      void ok()throws Exception{if(code<200||code>=300)throw new IOException("CloudTV "+code);} JSONObject object()throws Exception{ok();return new JSONObject(raw);}JSONArray array()throws Exception{ok();return new JSONArray(raw);}}
    private static R http(String base,String path,String method,JSONObject data,String token,String tag)throws Exception{
      if(!path.matches("[A-Za-z0-9_/-]+")||path.startsWith("/")||path.contains("//"))throw new IOException("无效请求");
      HttpURLConnection h=(HttpURLConnection)new URL(base+"/api/v2/"+path).openConnection(Proxy.NO_PROXY);
      try{h.setConnectTimeout(7500);h.setReadTimeout(12000);h.setUseCaches(false);h.setInstanceFollowRedirects(false);h.setRequestMethod(method);
        if(token!=null)h.setRequestProperty("Authorization","Bearer "+token);if(tag!=null&&!tag.isEmpty())h.setRequestProperty("PATCH".equals(method)?"If-Match":"If-None-Match",tag);
        if(data!=null){h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");try(OutputStream o=h.getOutputStream()){o.write(data.toString().getBytes(StandardCharsets.UTF_8));}}
        int status=h.getResponseCode();if(status>=300&&status!=304)return new R(status,"","",0);
        String e=h.getHeaderField("ETag");long revision=0;try{revision=Long.parseLong(h.getHeaderField("X-CloudTV-Revision"));}catch(Exception ignored){}
        if(status==304)return new R(status,"",e,revision);try(InputStream in=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
          byte[] b=new byte[8192];int n;while((n=in.read(b))>=0){if(n+out.size()>4194304)throw new IOException("响应过大");out.write(b,0,n);}
          return new R(status,new String(out.toByteArray(),StandardCharsets.UTF_8),e,revision);}
      }finally{h.disconnect();}}
    synchronized R api(String path,String method,JSONObject body,String etag)throws Exception{if(session==null)throw new IOException("登录已失效");String b=session.getString("url");
      R r=http(b,path,method,body,session.getString("access"),etag);if(r.code!=401||"auth/logout".equals(path))return r;
      R refreshed=http(b,"auth/refresh","POST",new JSONObject().put("refreshToken",session.getString("refresh")),null,null);if(refreshed.code==401||refreshed.code==403){clear();throw new IOException("登录已失效");}
      JSONObject n=refreshed.object();session.put("access",n.getString("accessToken")).put("refresh",n.getString("refreshToken"));persist();return http(b,path,method,body,session.getString("access"),etag);}
    private AtomicFile cache()throws Exception{File dir=new File(app.getNoBackupFilesDir(),"cloudtv-tv");if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException();return new AtomicFile(new File(dir,sha(session.getString("url")+"\n"+session.getString("id"))+".json"));}
    private void apply(JSONObject saved)throws Exception{String raw=saved.getString("raw");JSONArray sites=new JSONObject(raw).getJSONArray("sites");Set<String> keys=new HashSet<>();
      for(int i=0;i<sites.length();i++){String k=sites.getJSONObject(i).getString("key");if(!k.startsWith("ct_")||!keys.add(k))throw new IOException("线路身份无效");}
      Cms.Config cfg=sites.length()==0?null:Cms.parseConfig(raw,"");catalog=cfg;if(cfg!=null){String own=accountScope();for(Cms.Site item:cfg.sites)CloudTvDanmu.remember(own,item);}version=saved.getLong("revision");tag=saved.optString("etag");}
    synchronized int sync()throws Exception{if(session==null)throw new IOException("请先登录");CloudTvDanmu.refresh(this,accountScope());AtomicFile f=cache();if(tag.isEmpty())try{apply(new JSONObject(new String(f.readFully(),StandardCharsets.UTF_8)));}catch(FileNotFoundException ignored){}
      R r=api("me/subscription/config","GET",null,tag);if(r.code==304){version=Math.max(version,r.revision);return catalog==null?0:catalog.sites.size();}
      r.ok();JSONObject n=new JSONObject().put("raw",r.raw).put("etag",r.etag==null?"":r.etag).put("revision",r.revision);apply(n);FileOutputStream out=null;
      try{out=f.startWrite();out.write(n.toString().getBytes(StandardCharsets.UTF_8));f.finishWrite(out);}catch(Exception x){if(out!=null)f.failWrite(out);throw x;}
      return catalog==null?0:catalog.sites.size();}
    synchronized java.util.List<Cms.Site> available() throws Exception {try{sync();}catch(IOException e){if(session==null||catalog==null)throw e;}return catalog==null?new ArrayList<>():new ArrayList<>(catalog.sites);}
    synchronized Cms.Site site(String line,long required)throws Exception{sync();if(catalog!=null&&version>=required)for(Cms.Site s:catalog.sites)if(s.key.equals("ct_"+line))return s;throw new IOException("线路已变化或不可用");}
    private void clear(){CloudTvDanmu.clear();try{if(session!=null){app.getSharedPreferences("cloudtv_tv_settings",0).edit().remove(accountScope()).remove(accountScope()+".remote").apply();cache().delete();}}catch(Exception ignored){}session=null;tag="";version=0;catalog=null;persist();}
    synchronized void logout(){try{if(session!=null)api("auth/logout","POST",new JSONObject(),null);}catch(Exception ignored){}finally{clear();}}
}
