"""Desktop HTTPS fault fixture, using the edition's real session/config/parser. Android UI and Keystore are not claimed."""
from pathlib import Path
import subprocess, os, tempfile
root=Path(__file__).resolve().parents[2]; ed=root/'android-tv'; base=ed/'src/main/java/com/cloud/movie/tv';exe=lambda n:str(Path(os.environ['JAVA_HOME'])/'bin'/(n+('.exe' if os.name=='nt' else '')))
src=['TvScopedLibrary','Cms','RequestScope','ProxyAddress','CloudTvSnapshot','TvAccountOrigin','TvWebsiteMetadata','TvWebsiteDrives','TvCloudDevices','TvCloudShareResolver','TvUcTvOpenApi','CloudTvTvStation','WorkerPreferences']
with tempfile.TemporaryDirectory(prefix='cloudtv-client-https-') as wd:
 w=Path(wd); disk=w/'data';disk.mkdir()
 inputs=[]
 for name,content in {"Context.java":"package android.content;\nimport java.io.*;import java.lang.reflect.*;import java.util.*;\npublic class Context{\n public static final int MODE_PRIVATE=0;\n public final File disk;public int dp=411; public Context(File d){disk=d;}\n public Context getApplicationContext(){return this;}public File getNoBackupFilesDir(){return disk;}\n public static class Res {public int smallestScreenWidthDp;public Res getConfiguration(){return this;}}\n public Res getResources(){Res r=new Res();r.smallestScreenWidthDp=dp;return r;}\n private final Map<String,Map<String,Object>> data=new HashMap<>();\n public SharedPreferences getSharedPreferences(String name,int mode){Map<String,Object> map=data.computeIfAbsent(name,k->new HashMap<>());\n return (SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{SharedPreferences.class},(p,m,a)->{String k=m.getName();\n if(k.equals(\"edit\"))return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{SharedPreferences.Editor.class},(e,n,b)->{\n if(n.getName().equals(\"commit\"))return true;if(n.getName().equals(\"apply\"))return null;if(n.getName().equals(\"remove\"))map.remove(b[0]);else if(n.getName().equals(\"clear\"))map.clear();else if(n.getName().startsWith(\"put\"))map.put((String)b[0],b[1]);return e;});\n if(k.equals(\"getAll\"))return new HashMap<>(map);if(k.equals(\"contains\"))return map.containsKey(a[0]);if(k.startsWith(\"get\"))return map.getOrDefault(a[0],a[1]);return null;});}\n}","AtomicFile.java":"package android.util;\nimport java.io.*;import java.nio.file.*;\npublic class AtomicFile{\n final File f,tmp;public static boolean reject;\n public AtomicFile(File f){this.f=f;this.tmp=new File(f+\".new\");} public FileOutputStream startWrite()throws IOException{if(reject)throw new IOException(\"simulated write failure\");return new FileOutputStream(tmp);}\n public void finishWrite(FileOutputStream out)throws IOException{out.close();Files.move(tmp.toPath(),f.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}\n public void failWrite(FileOutputStream out)throws IOException{out.close();Files.deleteIfExists(tmp.toPath());}public void delete()throws IOException{Files.deleteIfExists(f.toPath());}\n public byte[] readFully()throws IOException{return Files.readAllBytes(f.toPath());}\n}","SecureStorage.java":"package com.cloud.movie.tv;\nimport java.util.*;import java.io.*;import java.nio.charset.StandardCharsets;import javax.crypto.*;import javax.crypto.spec.*;\n/* Android Keystore is outside this desktop test: use JVM provider only for this process. */\nclass SecureStorage{\n private static javax.crypto.SecretKey k;static synchronized javax.crypto.SecretKey key()throws Exception{if(k==null)k=KeyGenerator.getInstance(\"AES\").generateKey();return k;}\n static String encrypt(String s)throws Exception{Cipher c=Cipher.getInstance(\"AES/GCM/NoPadding\");c.init(Cipher.ENCRYPT_MODE,key());return Base64.getEncoder().encodeToString(c.getIV())+\".\"+Base64.getEncoder().encodeToString(c.doFinal(s.getBytes(StandardCharsets.UTF_8)));}\n static String decrypt(String s)throws Exception{String[] x=s.split(\"\\\\.\");Cipher c=Cipher.getInstance(\"AES/GCM/NoPadding\");c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.getDecoder().decode(x[0])));return new String(c.doFinal(Base64.getDecoder().decode(x[1])),StandardCharsets.UTF_8);}\n}\nclass CloudTvManagedSites {static void remember(String o,Cms.Site s,long g){} static String wireKey(Cms.Site s){return s.key;}}"}.items():
  f=w/name; f.write_text(content,encoding='utf-8');inputs.append(str(f))
 looper=w/'Looper.java'
 looper.write_text('package android.os; public final class Looper { public static Looper getMainLooper(){return null;} public Thread getThread(){return null;} }',encoding='utf8')
 inputs.append(str(looper))
 # The flow fixture isolates website session/catalog behavior. The viewing recorder
 # is exercised separately by the viewing-library tests and needs Android SQLite.
 recorder=w/'ViewingLibrary.java'
 recorder.write_text("package com.cloud.movie.tv; final class ViewingLibrary { static void record(MainActivity a,String owner,android.content.SharedPreferences.Editor edit,String field,org.json.JSONArray before,org.json.JSONArray after){ previous=before.length();merged=after.length(); } static int previous,merged; static int calls; static String owner; static long revision; static void onRevision(MainActivity a,String o,long r){calls++;owner=o;revision=r;} }",encoding='utf8')
 inputs.append(str(recorder))
 receiver=w/'CloudTvTvReceiver.java'
 receiver.write_text("""package com.cloud.movie.tv;
 final class CloudTvTvReceiver {
   static int expirations;
   static long signedOut;
   static void sessionExpired(CloudTvTvStation s,long epoch) {
     if(!s.name().isEmpty() || epoch!=s.generation())throw new AssertionError("unexpected owner");
     expirations++;signedOut=epoch;
   }
 }""",encoding='utf8')
 inputs.append(str(receiver))
 support=w/'LeaseSupport.java'
 support.write_text("""package com.cloud.movie.tv;
 final class NetdiskCookieSync {
   static java.util.Map<String,String> approvedCredentials(android.content.Context app,Cms.Config cfg,Cms.Site site){
     throw new AssertionError("unexpected vault access");
   }
 }
 final class LocalProxy { static String rewrite(String uri){return uri;} }
 final class AppLog { static void i(String tag,String s){} static void w(String tag,String s){} }
 """,encoding='utf8')
 inputs.append(str(support))
 extra=w/'FlowActivity.java';extra.write_text('package com.cloud.movie.tv; class MainActivity extends android.content.Context {boolean privateMode; Cms.Config config; boolean isFinishing(){return false;} boolean isDestroyed(){return false;} MainActivity(java.io.File p){super(p);}} final class Prefs {static final String WATCH_HISTORY="watch_history",FAVORITES="favorites",SELECTED_SITE="selected_site";}',encoding='utf8');inputs.append(str(extra))
 cp=os.pathsep.join(map(str,[os.environ.get('MARCOMOVIE_JSON_JAR') or ed/'tests/lib/json-20240303.jar',
                            os.environ.get('MARCOMOVIE_TV_ANDROID_JAR') or root/'tools/android-35/android.jar']))
 subprocess.run([exe('javac'),'-encoding','UTF-8','-d',str(w),'-cp',cp,*inputs,*[str(base/(f+'.java')) for f in src],*[str(root/'shared/java/com/pilipala/source'/(f+'.java')) for f in ['Json','Warehouse']], str(ed/'tests/CloudTvClientFlowChecks.java')],check=True)
 p=w/'local.p12';cert=w/'localhost.cer';trust=w/'trusted.p12'
 def key(*args):subprocess.run([exe('keytool'),*map(str,args)],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
 key('-genkeypair','-alias','loopback','-keyalg','EC','-groupname','secp256r1','-keystore',p,'-storepass','testfixture123','-dname','CN=localhost','-validity','2','-ext','SAN=dns:localhost,ip:127.0.0.1')
 key('-exportcert','-alias','loopback','-keystore',p,'-storepass','testfixture123','-file',cert)
 key('-importcert','-noprompt','-alias','loopback','-keystore',trust,'-storepass','testfixture123','-file',cert)
 for density in [720]:
  test=disk/str(density);test.mkdir()
  subprocess.run([exe('java'),'-Djavax.net.ssl.trustStore='+str(trust),'-Djavax.net.ssl.trustStorePassword=testfixture123','-cp',str(w)+os.pathsep+cp,'com.cloud.movie.tv.CloudTvClientFlowChecks',str(p),str(test),str(density)],check=True)
