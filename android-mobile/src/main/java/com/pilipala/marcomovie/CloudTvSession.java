package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.json.JSONObject;

/** Independent CloudTV native session; no WebDAV fallback, browser cookies or redirects. Call off the UI thread. */
final class CloudTvSession {
    private final SharedPreferences prefs;
    private final Context app;
    private JSONObject active;
    private static final String VAULT = "cloudtv_mobile_session";
    private static CloudTvSession singleton;
    static synchronized CloudTvSession get(Context c) {
        if (singleton == null) singleton = new CloudTvSession(c.getApplicationContext());
        return singleton;
    }
    private CloudTvSession(Context c) {
        app=c; prefs=c.getSharedPreferences(VAULT,Context.MODE_PRIVATE);
        String sealed=prefs.getString("sealed","");
        if(!sealed.isEmpty())try {active=new JSONObject(SecureStorage.decrypt(sealed));} catch(Exception ignored){prefs.edit().remove("sealed").apply();}
    }
    static String origin(String s) throws Exception {
        URI u=new URI(s.trim());
        if(!"https".equalsIgnoreCase(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null || u.getQuery()!=null || u.getFragment()!=null || !(u.getPath().isEmpty()||"/".equals(u.getPath())))throw new IOException("请输入不带路径的 HTTPS 服务地址");
        return new URI("https",null,u.getHost().toLowerCase(java.util.Locale.ROOT),u.getPort(),null,null,null).toASCIIString();
    }
    static String identity(String s) throws Exception {
        byte[] bytes=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder out=new StringBuilder();for(byte b:bytes)out.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return out.toString();
    }
    private void keep() {
        if(active==null){prefs.edit().remove("sealed").commit();return;}
        try {String ciphertext=SecureStorage.encrypt(active.toString());if(ciphertext==null||ciphertext.isEmpty())throw new IOException();prefs.edit().putString("sealed",ciphertext).commit();}
        catch(Exception unavailable){prefs.edit().remove("sealed").commit();} // session stays in memory only
    }
    synchronized String owner() throws Exception {ensure();return identity(active.getString("origin")+"\n"+active.getString("userId"));}
    synchronized String username(){return active==null?"":active.optString("username");}
    synchronized String kind() throws Exception {ensure();return active.getString("kind");}
    synchronized String service() throws Exception {ensure();return active.getString("origin");}
    private void ensure() throws IOException {if(active==null)throw new IOException("请先登录 CloudTV");}
    synchronized void login(String raw,String name,String password) throws Exception {
        if(active!=null)throw new IOException("请先退出当前账号");
        String base=origin(raw),install=prefs.getString("installation",""),kind=prefs.getString("kind","");
        if(install.isEmpty()){install=UUID.randomUUID().toString();kind=app.getResources().getConfiguration().smallestScreenWidthDp>=600?"android_pad":"android_phone";if(!prefs.edit().putString("installation",install).putString("kind",kind).commit())throw new IOException("无法登记安装实例");}
        Reply r=request(base,"/api/v2/auth/login","POST",new JSONObject().put("username",name.trim()).put("password",password).put("clientKind",kind).put("installationId",install),null,null,null);r.ok();
        JSONObject b=r.json(),user=b.getJSONObject("user");
        active=new JSONObject().put("origin",base).put("userId",user.getString("id")).put("username",user.getString("username")).put("kind",kind)
            .put("access",b.getString("accessToken")).put("refresh",b.getString("refreshToken"));keep();
    }
    synchronized void logout() {
        if(active!=null)try {call("POST","/api/v2/auth/logout",new JSONObject(),null,null);}catch(Exception ignored){}finally{active=null;CloudTvDanmu.clear();keep();}
    }
    synchronized Reply call(String method,String path,JSONObject body,String header,String value) throws Exception {
        ensure();String base=active.getString("origin");
        Reply r=request(base,path,method,body,active.getString("access"),header,value);
        if(r.status!=401 || "/api/v2/auth/logout".equals(path))return r;
        Reply refresh=request(base,"/api/v2/auth/refresh","POST",new JSONObject().put("refreshToken",active.getString("refresh")),null,null,null);
        if(refresh.status==401||refresh.status==403){active=null;CloudTvDanmu.clear();keep();throw new IOException("CloudTV 登录已失效");}
        refresh.ok();JSONObject j=refresh.json();active.put("access",j.getString("accessToken")).put("refresh",j.getString("refreshToken"));keep();
        return request(base,path,method,body,active.getString("access"),header,value);
    }
    static final class Reply {final int status;final String body,etag;long revision;Reply(int s,String b,String e){status=s;body=b;etag=e;}Reply at(long value){revision=value;return this;}
        JSONObject json() throws Exception{return new JSONObject(body);}void ok() throws IOException{if(status<200||status>=300)throw new IOException("CloudTV 请求失败（"+status+"）");}}
    private static Reply request(String base,String path,String method,JSONObject body,String auth,String header,String value) throws Exception {
        if(!path.startsWith("/api/v2/")||path.contains("..")||path.indexOf('?')>=0||path.indexOf('#')>=0)throw new IOException("无效 API");
        HttpURLConnection h=(HttpURLConnection)new URL(base+path).openConnection(Proxy.NO_PROXY);
        h.setInstanceFollowRedirects(false);h.setConnectTimeout(8000);h.setReadTimeout(12000);h.setUseCaches(false);h.setRequestMethod(method);
        if(auth!=null)h.setRequestProperty("Authorization","Bearer "+auth);
        if(header!=null && ("If-Match".equals(header)||"If-None-Match".equals(header)) && value!=null)h.setRequestProperty(header,value);
        try{
            if(body!=null){h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");try(OutputStream out=h.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}}
            int status=h.getResponseCode();if(status>=300&&status!=304)return new Reply(status,"",null);
            long rev=0;try{rev=Long.parseLong(h.getHeaderField("X-CloudTV-Revision"));}catch(Exception ignored){}if(status==304)return new Reply(status,"",h.getHeaderField("ETag")).at(rev);
            try(InputStream in=h.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;
                while((n=in.read(b))!=-1){if(out.size()+n>4*1024*1024)throw new IOException("CloudTV 响应超出限制");out.write(b,0,n);}
                return new Reply(status,new String(out.toByteArray(),StandardCharsets.UTF_8),h.getHeaderField("ETag")).at(rev);}
        }finally{h.disconnect();}
    }
}
