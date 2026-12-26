package com.cloud.movie;
import android.content.Context;import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.util.*;import java.util.concurrent.*;import java.security.KeyStore;import javax.net.ssl.*;import com.sun.net.httpserver.*;import org.json.*;
/** Real production session and snapshot I/O over localhost HTTPS. No Android UI, Worker or device Keystore claim. */
public class CloudTvClientFlowChecks {
 static int passed,rotations,retries,configRequests,meRequests;static volatile String who="",kind="",token="",mode="";static final CountDownLatch entered=new CountDownLatch(1),resume=new CountDownLatch(1);
 static final String good="{\"sites\":[{\"key\":\"ct_A\",\"name\":\"A\",\"type\":1,\"api\":\"https://media.example.invalid/cms\"}]}";
 static void check(boolean yes,String what){if(!yes)throw new AssertionError(what);passed++;}
 static void handler(HttpExchange e)throws IOException{int code=200;String result="{}";try{
  String p=e.getRequestURI().getPath().replace("/api/v2/","");String input=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);JSONObject body=input.isEmpty()?new JSONObject():new JSONObject(input);
  if(p.equals("auth/login")){if(!"qa-example".equals(body.optString("password")))code=401;else{who=body.getString("username");kind=body.getString("clientKind");token=UUID.randomUUID().toString();result=new JSONObject().put("accessToken",token).put("refreshToken",UUID.randomUUID().toString()).put("deviceId","dev-a").put("user",new JSONObject().put("id",who).put("username",who)).toString();}}
  else if(p.equals("auth/refresh")){rotations++;if(mode.equals("revoked"))code=401;else if(mode.equals("refresh-fault"))code=503;else{token=UUID.randomUUID().toString();result=new JSONObject().put("accessToken",token).put("refreshToken",UUID.randomUUID().toString()).toString();}}
  else if(!("Bearer "+token).equals(e.getRequestHeaders().getFirst("Authorization")))code=401;
  else if(p.equals("me")){meRequests++;result=new JSONObject().put("id",who).put("kind",kind).put("deviceId","dev-a").put("libraryRevision",17).toString();}
  else if(p.equals("me/devices"))result="[{\"id\":\"dev-a\"},{\"id\":\"dev-b\"}]";
  else if(p.equals("me/media-settings/device")){
    String key="fixture-key-for-profile-123";
    if(mode.equals("503"))code=503;
    else if(mode.equals("forbid-profile"))code=403;
    else if(mode.equals("not-modified")&&"\"v7\"".equals(e.getRequestHeaders().getFirst("If-None-Match")))code=304;
    else {
      JSONObject tmdb=new JSONObject().put("mode","enabled").put("language","zh-TW").put("apiKey",key)
        .put("apiProxy",mode.equals("bad-profile")?"http://bad.invalid":"https://media.example.invalid/3")
        .put("imageProxy","https://images.example.invalid/t/p");
      if(mode.equals("disabled"))tmdb=new JSONObject().put("mode","disabled");
      JSONObject media=new JSONObject().put("schemaVersion",1).put("revision",7).put("tmdb",tmdb);
      media.put("mdblist",new JSONObject().put("mode","enabled").put("apiKey","mdblist-example"))
        .put("ratings",new JSONObject().put("managed",true).put("douban",true).put("tmdb",true).put("mdblist",true).put("rotten",false));
      result=media.toString();
    }
    e.getResponseHeaders().set("ETag","\"v7\"");
  }
  else if(p.equals("me/subscription/config")){
    if(mode.equals("delayed")){entered.countDown();resume.await(5,TimeUnit.SECONDS);}configRequests++;String tag=e.getRequestHeaders().getFirst("If-None-Match");String etag="\"v1\"";long rev=1;
    if(mode.equals("pending")){code=503;result="{\"error\":\"pending\"}";}else if(mode.equals("rate")){code=429;e.getResponseHeaders().set("Retry-After","1");}else if(mode.equals("403"))code=403;else if(mode.equals("503"))code=503;else if(mode.equals("bad")){result="[bad";etag="\"bad\"";rev++;}
    else if(mode.equals("live")){result="{\"sites\":[],\"lives\":[{\"key\":\"ct_cast\",\"name\":\"Live\",\"url\":\"https://media.example.invalid/tv.m3u\"}]}";etag="\"live\"";rev=2;}
    else if(mode.equals("empty")){result="{\"sites\":[]}";etag="\"empty\"";rev=3;}
    else if(mode.equals("unmatched")&&tag!=null){code=304;etag="\"other\"";}else if(mode.equals("304")&&tag!=null)code=304;else{result=good;if(mode.equals("unmatched")&&tag==null)retries++;}
    e.getResponseHeaders().set("ETag",etag);e.getResponseHeaders().set("X-CloudTV-Revision",""+rev);
  }
 }catch(Exception fail){code=500;} byte[] bytes=result.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(code,code==304?-1:bytes.length);if(code!=304)e.getResponseBody().write(bytes);e.close();}
 static void reset()throws Exception{java.lang.reflect.Field f=CloudTvSession.class.getDeclaredField("singleton");f.setAccessible(true);f.set(null,null);}
 static CloudTvSession get(Context c){return CloudTvSession.get(c);}
 static int disk(Context c)throws Exception{CloudTvManagedCatalog.Snapshot v=new CloudTvManagedCatalog(c).current();return v==null?0:v.count;}
 static int available(Context c)throws Exception{return new CloudTvManagedCatalog(c).available().count;}
 public static void main(String[] args)throws Exception{
 char[] pass="testfixture123".toCharArray();KeyStore ks=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(args[0]))){ks.load(in,pass);}KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(ks,pass);
 SSLContext tls=SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);HttpsServer server=HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
 server.setExecutor(Executors.newCachedThreadPool(r->{Thread t=new Thread(r);t.setDaemon(true);return t;}));server.setHttpsConfigurator(new HttpsConfigurator(tls));server.createContext("/",CloudTvClientFlowChecks::handler);server.start();
 try{MainActivity c=new MainActivity(new File(args[1]));c.dp=Integer.parseInt(args[2]);String u="https://localhost:"+server.getAddress().getPort();CloudTvSession s=get(c);
 try{s.login(u,"A","wrong");throw new AssertionError("wrong password");}catch(IOException ex){check(s.username().isEmpty(),"wrong credentials do not authenticate");}
 s.login(u,"A","qa-example");check((c.dp>=600?"android_pad":"android_phone").equals(kind),"immutable kind");int beforeMe=meRequests;s.verifyIdentity(c);check(meRequests==beforeMe+1&&ViewingLibrary.calls==1&&ViewingLibrary.revision==17&&ViewingLibrary.owner.equals(s.owner()),"existing me response forwards scoped library revision once");c.privateMode=true;s.verifyIdentity(c);c.privateMode=false;check(ViewingLibrary.calls==1,"private mode suppresses library revision");check(s.devices().length()==2,"device list through real HTTP");
 check(s.syncMetadata(s.generation())&&s.metadata().revision==7&&s.metadata().tmdbKey.startsWith("fixture-"),"authenticated account-only metadata");
 check(s.metadata().language.equals("zh-TW")&&s.metadata().apiProxy.equals("https://media.example.invalid/3"),"proxy and language");
 check(s.metadata().ratings&&!s.metadata().rotten&&s.metadata().listKey.equals("mdblist-example"),"MDBList and independent display flags");
 mode="not-modified";check(!s.syncMetadata(s.generation()),"conditional account metadata");
 reset();s=get(c);check(s.metadata().tmdbKey.startsWith("fixture-"),"metadata restored with own sealed session");
 mode="bad-profile";try{s.syncMetadata(s.generation());throw new AssertionError("invalid HTTP proxy");}catch(IOException ok){check(s.metadata().revision==7,"invalid profile rejected atomically");}
 mode="503";try{s.syncMetadata(s.generation());throw new AssertionError("no metadata");}catch(IOException ok){check(s.metadata().tmdbKey.startsWith("fixture-"),"offline profile kept");}
 mode="disabled";check(s.syncMetadata(s.generation())&&s.metadata().tmdbKey.isEmpty(),"disable clears remote key");
 mode="forbid-profile";check(s.syncMetadata(s.generation())&&s.metadata().revision<0,"denied resource drops profile");
 mode="";check(s.syncMetadata(s.generation()),"profile refreshed");
 mode="pending";try{available(c);throw new AssertionError("pending mistaken for empty");}catch(CloudTvSnapshot.Unavailable e){check(e.getMessage().contains("等待发布"),"no-cache pending distinguished");}mode="";check(available(c)==1,"nonempty publication");check(disk(c)==1,"saved snapshot");mode="rate";check(available(c)==1,"429 retains cached catalog");int limited=configRequests;check(available(c)==1&&configRequests==limited,"retry-after suppresses early request");Thread.sleep(1100);mode="304";check(available(c)==1,"conditional 304");
 mode="unmatched";check(available(c)==1&&retries==1,"bad 304 retried unconditionally");
 mode="bad";check(available(c)==1,"invalid JSON cannot replace valid snapshot");mode="503";check(available(c)==1,"server failure keeps usable snapshot");
 reset();s=get(c);check(!s.username().isEmpty()&&disk(c)==1,"cold session/cache object reconstruction");mode="503";check(available(c)==1,"offline cold fallback");
 mode="live";check(available(c)==0,"live only excludes placeholder from VOD");
 Cms.Config liveOnly=new CloudTvManagedCatalog(c).current().config;
 check(liveOnly!=null&&liveOnly.sites.isEmpty()&&liveOnly.raw.contains("tv.m3u"),"live-only playlist reaches native catalog");
 reset();s=get(c);mode="503";check(available(c)==0&&new CloudTvManagedCatalog(c).current().config.raw.contains("tv.m3u"),"cold offline live cache");
 mode="empty";check(available(c)==0&&new CloudTvManagedCatalog(c).current().config==null,"removing last playlist clears catalog");
 mode="";check(available(c)==1,"normal VOD after live only");
 mode="empty";android.util.AtomicFile.reject=true;try{check(available(c)==1,"write fault retains prior publication");}finally{android.util.AtomicFile.reject=false;}
 check(available(c)==0,"published empty is valid");mode="";check(available(c)==1,"new publication after empty");
 mode="403";try{available(c);throw new AssertionError("403 exposed fallback");}catch(CloudTvSnapshot.AccessDenied ok){check(disk(c)==0,"403 locks resource");}
 reset();s=get(c);check(disk(c)==0,"recreated process cannot revive locked cache");mode="503";try{available(c);throw new AssertionError("locked old cache");}catch(IOException ok){check(true,"locked while offline");}
 mode="";check(available(c)==1,"reauthorized config");token="changed-on-server";final CloudTvSession concurrent=s;java.util.concurrent.ExecutorService io=Executors.newFixedThreadPool(2);
 try{Future<Boolean> first=io.submit(()->{concurrent.verifyIdentity();return true;});Future<Boolean> second=io.submit(()->{concurrent.verifyIdentity();return true;});
 check(first.get(10,TimeUnit.SECONDS)&&second.get(10,TimeUnit.SECONDS)&&rotations==1,"concurrent 401 rotates once");}finally{io.shutdownNow();}
 long old=s.generation();String oldOwner=s.owner();android.content.SharedPreferences raw=c.getSharedPreferences("library",0);android.content.SharedPreferences aView=MobileScopedLibrary.wrap(c,raw);
 String ka="ct@"+oldOwner+"@ct_A";String list=new JSONArray().put(new JSONObject().put("site",ka)).put(new JSONObject().put("site","local_drive")).toString();
 aView.edit().putString(Prefs.FAVORITES,list).commit();check(new JSONArray(aView.getString(Prefs.FAVORITES,"[]")).length()==2,"own favorite and local row visible");
 check(oldOwner==s.owner(),"playback reuses the login scope");
 JSONArray many=new JSONArray();
 for(int n=0;n<200;n++)many.put(new JSONObject().put("site",ka).put("episode","第"+n+"集").put("id","id"+n));
 many.put(new JSONObject().put("site","ct@hidden@ct_B"));
 raw.edit().putString(Prefs.WATCH_HISTORY,many.toString()).apply();
 String visible=aView.getString(Prefs.WATCH_HISTORY,"[]");
 check(new JSONArray(visible).length()==200&&!visible.contains("hidden"),"filter a mixed history");
 for(int n=0;n<200;n++)check(aView.getString(Prefs.WATCH_HISTORY,"[]")==visible,"unchanged playback history reuses projection");
 c.privateMode=true;check(aView.getString(Prefs.WATCH_HISTORY,"[]").equals("[]"),"private mode bypasses previous projection");c.privateMode=false;
 aView.edit().putString(Prefs.WATCH_HISTORY,list).apply();
 check(ViewingLibrary.previous==201&&ViewingLibrary.merged==3,"pass original and merged arrays to recorder");
 check(aView.getString(Prefs.WATCH_HISTORY,"[]").equals(list)&&raw.getString(Prefs.WATCH_HISTORY,"[]").contains("hidden"),"new projection preserves hidden row");
 raw.edit().putString(Prefs.WATCH_HISTORY,"[]").apply();
 check("[]".equals(aView.getString(Prefs.WATCH_HISTORY,"[]")),"background replacement invalidates projection");
 mode="delayed";Thread late=new Thread(()->{try{available(c);throw new AssertionError("stale catalog accepted");}catch(Exception expected){}});final java.util.concurrent.atomic.AtomicBoolean staleError=new java.util.concurrent.atomic.AtomicBoolean();late.setUncaughtExceptionHandler((th,ex)->staleError.set(true));late.start();check(entered.await(5,TimeUnit.SECONDS),"A request reached transport");s.logout();mode="";resume.countDown();late.join(12000);check(!late.isAlive()&&!staleError.get(),"late A request cannot publish or return a cached catalog");check(s.username().isEmpty(),"local logout");s.login(u,"B","qa-example");check(s.metadata().revision<0&&s.metadata().tmdbKey.isEmpty(),"no metadata on account switch");check(!oldOwner.equals(s.owner())&&disk(c)==0,"no cache inherited");android.content.SharedPreferences bView=MobileScopedLibrary.wrap(c,raw);check(!bView.getString(Prefs.FAVORITES,"[]").contains(ka),"other account history/favorites hidden");check(!aView.getString(Prefs.FAVORITES,"[]").contains(ka),"stale activity cannot read old favorites");
 bView.edit().putString(Prefs.FAVORITES,new JSONArray().put(new JSONObject().put("site","ct@"+s.owner()+"@ct_A")).put(new JSONObject().put("site","local_drive")).toString()).apply();
 check(raw.getString(Prefs.FAVORITES,"[]").contains(ka),"foreign writes preserve original owner's data");
 try{s.assertGeneration(old);throw new AssertionError("stale epoch");}catch(IOException ok){check(true,"old scope invalidated");}
 s.logout();s.login(u,"A","qa-example");try{s.assertGeneration(old);throw new AssertionError("A-B-A");}catch(IOException ok){check(true,"A-B-A stale rejected");}check(disk(c)==0,"logged-out publication not resurrected");check(MobileScopedLibrary.wrap(c,raw).getString(Prefs.FAVORITES,"[]").contains(ka),"returning owner retains own favorites");
 check(available(c)==1,"new valid snapshot");mode="refresh-fault";token="expired";check(available(c)==1&&!s.username().isEmpty(),"transient refresh preserves login and catalog");
 mode="revoked";try{available(c);throw new AssertionError("revocation");}catch(IOException ok){check(s.username().isEmpty(),"revoked refresh signs out");}
 mode="";s.login(u,"A","qa-example");s.revoke("dev-a",s.generation());check(s.username().isEmpty(),"confirmed own device revoke signs out");
 System.out.println("PASS "+passed+" production HTTPS session/cache flow checks · "+(c.dp>=600?"android_pad":"android_phone"));
 }finally{server.stop(0);}
 }
}
