package com.cloud.movie;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Playback probe for the isolated QA application. No activity, no account or source changes. */
public final class Ct38HlsProbe extends Instrumentation {
    private static final String TARGET = "local.al14.mobile";
    private static final int PORT = 18958;
    private static long now() { return SystemClock.elapsedRealtime(); }
    private final StringBuilder result = new StringBuilder();
    private String scenario = "all";
    private int rounds = 4;
    private int hintMs = 7000, firstDelayMs = 3500;
    private boolean texture, readyGate;
    private volatile Context app;
    private volatile int late;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) {
            scenario = args.getString("scenario","all");
            texture = "texture".equals(args.getString("sink","reader"));
            readyGate = "1".equals(args.getString("readyGate","0"));
            if ("resume".equals(scenario)) {
                String raw = args.getString("hintMs","7000");
                hintMs = "none".equals(raw) ? -1 : Integer.parseInt(raw);
                firstDelayMs=Math.max(0,Math.min(12000,Integer.parseInt(args.getString("firstDelayMs","3500"))));
            }
            try { rounds = Math.max(1,Math.min(20,Integer.parseInt(args.getString("rounds","4")))); }
            catch (RuntimeException ignored) {}
        }
        start();
    }

    private void record(String s) {
        result.append("CT38 ").append(s).append('\n');
    }
    private static String reason(Throwable e) {
        StringBuilder shortCause = new StringBuilder();
        for (int i=0; e!=null && i<4; i++,e=e.getCause()) {
            if (i>0) shortCause.append('/');
            shortCause.append(e.getClass().getSimpleName());
            StackTraceElement[] trace = e.getStackTrace();
            if (trace.length>0) shortCause.append('@').append(trace[0].getClassName())
                    .append('.').append(trace[0].getMethodName()).append(':').append(trace[0].getLineNumber());
        }
        return shortCause.toString();
    }

    static final class Episode {
        final String id;
        final AtomicInteger lists = new AtomicInteger(), segments = new AtomicInteger(),
                range = new AtomicInteger(), dropped = new AtomicInteger(), errors = new AtomicInteger();
        final CountDownLatch reached = new CountDownLatch(1);
        volatile long started, closed, release;
        final AtomicInteger firstReq = new AtomicInteger(), secondReq = new AtomicInteger(),
                firstCanceled = new AtomicInteger(), firstSent = new AtomicInteger();
        volatile long firstAt, secondAt, firstCancelAt, secondSentAt;
        final CountDownLatch ready = new CountDownLatch(1);
        volatile boolean gate, gateExpired, natural;
        volatile long readyAt, retryAt, peerCloseAt;
        volatile int slowMs;
        Episode(String id) { this.id = id; }
        String log() {
            return id+" playlists="+lists+" segments="+segments+" ranges="+range+
                    " waitMs="+(closed>0 ? closed-started : -1)+" peerDrop="+dropped+" serverError="+errors;
        }
    }

    static final class Origin implements AutoCloseable {
        final byte[] ts, firstTs;
        final ServerSocket server = new ServerSocket();
        final ExecutorService workers = Executors.newCachedThreadPool();
        final Map<String,Episode> entries = new ConcurrentHashMap<>();
        final Set<Socket> open = Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
        volatile boolean stopping;
        Origin(byte[] ts,byte[] firstTs) throws IOException {
            this.ts = ts;
            this.firstTs = firstTs;
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress("127.0.0.1",PORT));
            workers.execute(() -> {
                while (!stopping) {
                    try {
                        Socket peer = server.accept();
                        open.add(peer);
                        workers.execute(() -> serve(peer));
                    } catch (IOException | RejectedExecutionException ignored) { break; }
                }
            });
        }

        String register(Episode e) {
            entries.put(e.id,e);
            String url = "http://127.0.0.1:"+PORT+"/"+e.id+"/index.m3u8";
            return HlsStreamProxy.register(url,Collections.emptyMap(),false);
        }
        private static void send(OutputStream out,String mime,byte[] data,boolean head) throws IOException {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: "+mime+"\r\nContent-Length: "+data.length+
                    "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            if (!head) out.write(data);
            out.flush();
        }
        private void serve(Socket s) {
            Episode e = null;
            try (Socket close=s) {
                s.setSoTimeout(4000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.US_ASCII));
                String req = reader.readLine();
                if (req == null) return;
                String[] fields = req.split(" ");
                if (fields.length!=3 || (!fields[0].equals("GET") && !fields[0].equals("HEAD"))) return;
                String[] names = fields[1].split("/");
                if (names.length!=3 || (e=entries.get(names[1]))==null) return;
                boolean head = fields[0].equals("HEAD"), ranged = false;
                for (int i=0;i<64;i++) {
                    String line = reader.readLine();
                    if (line==null || line.isEmpty()) break;
                    if (line.regionMatches(true,0,"Range:",0,6)) ranged=true;
                }
                if (e.id.equals("resume") || e.id.equals("rebuffer")) {
                    if (names[2].equals("index.m3u8")) {
                        e.lists.incrementAndGet();
                        send(s.getOutputStream(),"application/vnd.apple.mpegurl",
                                ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n"+
                                "#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6.0,\nfirst.ts\n"+
                                "#EXT-X-DISCONTINUITY\n#EXTINF:6.0,\nsecond.ts\n#EXT-X-ENDLIST\n")
                                .getBytes(StandardCharsets.US_ASCII),head);
                    } else if (names[2].equals("first.ts") || names[2].equals("second.ts")) {
                        e.segments.incrementAndGet();
                        if (ranged) e.range.incrementAndGet();
                        if (names[2].equals("second.ts")) {
                            if (e.id.equals("rebuffer") && head) {
                                send(s.getOutputStream(),"video/mp2t",ts,true);
                                return;
                            }
                            int attempt=e.secondReq.incrementAndGet();
                            if (attempt==1) e.secondAt=now();
                            if (e.id.equals("rebuffer") && attempt==1) {
                                // A full 14 s server-side delay is deliberately longer than the
                                // expected upstream read timeout. Late natural recovery must fail.
                                s.setSoTimeout(14000);
                                boolean dropped=false;
                                try { dropped=reader.read()==-1; }
                                catch (SocketTimeoutException deadline) { e.natural=true; }
                                catch (SocketException reset) { dropped=true; }
                                if (dropped) {
                                    if (!stopping) e.peerCloseAt=now();
                                    return;
                                }
                            } else if (attempt==2) {
                                e.retryAt=now();
                            }
                            send(s.getOutputStream(),"video/mp2t",ts,head);
                            if (!head) e.secondSentAt=now();
                        } else {
                            if (e.firstReq.incrementAndGet()==1) e.firstAt=now();
                            if (e.slowMs!=0 && !head) {
                                s.setSoTimeout(e.slowMs);
                                boolean drop=false;
                                try { drop=reader.read()==-1; }
                                catch (SocketTimeoutException delayElapsed) { }
                                catch (SocketException peerClosed) { drop=true; }
                                if(drop) {
                                    if(!stopping) {
                                        e.firstCancelAt=now();
                                        e.firstCanceled.incrementAndGet();
                                    }
                                    return;
                                }
                            }
                            if (e.gate && !head) {
                                // Start instantly. Only defer the final TS packet to keep an
                                // eager prefetcher from starting segment two before STATE_READY.
                                OutputStream out=s.getOutputStream();
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: "+
                                        firstTs.length+"\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                                out.write(firstTs,0,firstTs.length-188);
                                out.flush();
                                try { e.gateExpired=!e.ready.await(2500,TimeUnit.MILLISECONDS); }
                                catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                                out.write(firstTs,firstTs.length-188,188);
                                out.flush();
                            } else {
                                send(s.getOutputStream(),"video/mp2t",firstTs,head);
                            }
                            if (!head) e.firstSent.incrementAndGet();
                        }
                    }
                    return;
                }
                boolean wrapped = e.id.equals("wrapped");
                String file = wrapped?"part.png":"part.ts";
                if ("index.m3u8".equals(names[2])) {
                    e.lists.incrementAndGet();
                    send(s.getOutputStream(),"application/vnd.apple.mpegurl",
                            ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n"+
                            "#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6.0,\n"+file+"\n#EXT-X-ENDLIST\n")
                            .getBytes(StandardCharsets.US_ASCII),head);
                } else if (file.equals(names[2])) {
                    int n = e.segments.incrementAndGet();
                    if (ranged) e.range.incrementAndGet();
                    boolean slow = e.id.startsWith("slow") || ("recover".equals(e.id) && n==1);
                    if (slow && !head) {
                        if (n==1) e.started=now();
                        e.reached.countDown();
                        // No reply. Only a peer close, reset or the local deadline can unblock us.
                        s.setSoTimeout(14000);
                        boolean dropped=false;
                        try { dropped=reader.read()==-1; }
                        catch (SocketTimeoutException deadline) { }
                        catch (SocketException reset) { dropped=true; }
                        if (!stopping && n==1 && dropped) {
                            e.closed=now();
                            e.dropped.incrementAndGet();
                        }
                    } else {
                        e.reached.countDown();
                        if (wrapped) {
                            byte[] data=new byte[ts.length+8192];
                            data[0]=(byte)0x89; data[1]='P'; data[2]='N'; data[3]='G';
                            System.arraycopy(ts,0,data,8192,ts.length);
                            send(s.getOutputStream(),"image/png",data,head);
                        } else {
                            send(s.getOutputStream(),"video/mp2t",ts,head);
                        }
                    }
                }
            } catch (IOException error) {
                if (!stopping && e!=null) e.errors.incrementAndGet();
            } finally { open.remove(s); }
        }
        @Override public void close() {
            stopping=true;
            try { server.close(); } catch(IOException ignored) {}
            for (Socket s:open) try { s.close(); } catch(IOException ignored) {}
            workers.shutdownNow();
        }
    }

    final class Playback implements AutoCloseable {
        final Episode e;
        MoviePlayer player;
        ImageReader reader;
        SurfaceTexture textureSink;
        Surface output;
        final AtomicInteger images = new AtomicInteger();
        volatile long begin,prepared=-1,first=-1,disposal=-1;
        volatile int error, position;
        volatile long imageAt=-1;
        volatile int imagePos=-1, preparedPos=-1, duration=-1;
        volatile String hintApi="unchecked", atHint="unchecked";
        void image() {
            if (images.getAndIncrement()!=0 || disposed || !e.id.equals("resume")) return;
            imageAt=now()-begin;
            try { imagePos=player.getCurrentPosition(); }
            catch (Throwable t) { failure=t; }
        }
        void setHint() throws Exception {
            if (!e.id.equals("resume")) return;
            try {
                java.lang.reflect.Method m=MoviePlayer.class.getDeclaredMethod("setHlsResumeHint",int.class);
                m.setAccessible(true);
                if (hintMs>=0) m.invoke(player,hintMs);
                hintApi=hintMs>=0?"set":"disabled";
            } catch (NoSuchMethodException oldApp) { hintApi="missing"; }
        }
        void checkHint(MoviePlayer p) throws Exception {
            if (!e.id.equals("resume")) return;
            preparedPos=p.getCurrentPosition();
            duration=p.getDuration();
            if (hintMs<0) { atHint="none"; return; }
            try {
                java.lang.reflect.Method m=MoviePlayer.class.getDeclaredMethod("atHlsResume",int.class);
                m.setAccessible(true);
                atHint=String.valueOf(m.invoke(p,hintMs));
            } catch (NoSuchMethodException oldApp) { atHint="missing"; }
        }
        volatile boolean disposed;
        volatile Throwable failure;
        Playback(Episode e) { this.e=e; }

        void begin(Origin origin) {
            final String local = origin.register(e);
            begin = now();
            runOnMainSync(() -> {
                try {
                    if (texture) {
                        textureSink=new SurfaceTexture(false);
                        textureSink.setDefaultBufferSize(320,180);
                        textureSink.setOnFrameAvailableListener(t -> image());
                        output = new Surface(textureSink);
                    } else {
                        reader=ImageReader.newInstance(320,180,ImageFormat.PRIVATE,4);
                        reader.setOnImageAvailableListener(r -> {
                            try (Image frame = r.acquireLatestImage()) {
                                if (frame!=null) image();
                            } catch (IllegalStateException closed) { }
                        },new Handler(Looper.getMainLooper()));
                        output=reader.getSurface();
                    }
                    player=new MoviePlayer(app);
                    player.setSurfaceSize(320,180);
                    player.setSurface(output);
                    player.setDataSource(app,Uri.parse(local),Collections.emptyMap());
                    player.setOnPreparedListener(p -> {
                        if (disposed) { late++; return; }
                        if (e.readyAt==0) e.readyAt=now();
                        e.ready.countDown();
                        prepared=now()-begin;
                        try { checkHint(p); p.start(); } catch(Throwable t) { failure=t; }
                    });
                    player.setOnErrorListener((p,what,extra) -> {
                        if (disposed) late++; else error=what==0?-1:what;
                        return true;
                    });
                    setHint();
                    player.prepareAsync();
                } catch (Throwable t) { failure=t; }
            });
        }

        boolean awaitVideo(long ms) {
            while (now()-begin<ms && error==0 && failure==null) {
                runOnMainSync(() -> {
                    try { first=player.getFirstFrameMs(); position=player.getCurrentPosition(); }
                    catch (Throwable t) { failure=t; }
                });
                int base = e.id.equals("resume") ? Math.max(0,preparedPos) : 0;
                if (first>=0 && prepared>=0 && images.get()>0 && (texture || position>=base+300)) return true;
                SystemClock.sleep(45);
            }
            return false;
        }

        @Override public void close() {
            runOnMainSync(() -> {
                disposed=true;
                e.release=now();
                try {
                    if (player!=null) player.release();
                } catch(Throwable t) { failure=t; }
                finally {
                    disposal=now()-e.release;
                    if (reader!=null) reader.close();
                    if (textureSink!=null) {
                        if (output!=null) output.release();
                        textureSink.release();
                    }
                }
            });
        }
        String detail() {
            return e.log()+" firstMs="+first+" preparedMs="+prepared+" frames="+images.get()+
                " positionMs="+position+" releaseMs="+disposal+" playbackError="+error+
                (failure==null?"":" failure="+reason(failure));
        }
    }

    private static long elapsed(long start,long value) {
        return value==0?-1:value-start;
    }
    private boolean resume(Origin origin) throws Exception {
        Episode e=new Episode("resume");
        e.slowMs=firstDelayMs;
        Playback p=new Playback(e);
        boolean rendered;
        try {
            p.begin(origin);
            rendered=p.awaitVideo(18000);
        } finally {
            p.close();
        }
        long deadline=now()+750;
        while(e.firstReq.get()>e.firstSent.get()+e.firstCanceled.get() && now()<deadline) SystemClock.sleep(25);
        boolean valid=hintMs>0 && hintMs<11000;
        boolean target=valid && hintMs>=6000;
        int expected=valid ? hintMs : 0;
        String fail="none";
        if(p.failure!=null) fail="exception";
        else if(p.error!=0) fail="playback";
        else if(!rendered) fail="no_frame_or_progress";
        else if(valid && !"set".equals(p.hintApi)) fail="missing_hint_api";
        else if(target && (e.secondReq.get()==0 || e.secondSentAt==0)) fail="no_target_segment";
        else if(valid && !"true".equals(p.atHint)) fail="not_at_requested_position";
        else if(!valid && "true".equals(p.atHint)) fail="invalid_hint_accepted";
        else if(p.imagePos<0 || Math.abs((long)p.imagePos-expected)>1100
                || p.preparedPos<0 || Math.abs((long)p.preparedPos-expected)>1100) fail="wrong_position";
        else if(target && (e.firstSent.get()>0 || e.firstReq.get()!=e.firstCanceled.get())) fail="stale_first_segment";
        else if(!target && e.firstSent.get()==0) fail="no_first_segment";
        record("rendered="+rendered+" "+p.detail());
        record("hintMs="+hintMs+" delayMs="+firstDelayMs+" hintApi="+p.hintApi+" atHint="+p.atHint+
            " duration="+p.duration+" preparedPos="+p.preparedPos+" firstImageMs="+p.imageAt+
            " firstImagePos="+p.imagePos+" firstRequests="+e.firstReq+" secondRequests="+e.secondReq+
            " firstSent="+e.firstSent+" firstCanceled="+e.firstCanceled+
            " firstRequestMs="+elapsed(p.begin,e.firstAt)+" firstCancelMs="+elapsed(p.begin,e.firstCancelAt)+
            " secondRequestMs="+elapsed(p.begin,e.secondAt)+" secondSentMs="+elapsed(p.begin,e.secondSentAt)+
            " reason="+fail);
        return "none".equals(fail);
    }

    private boolean rebuffer(Origin origin) {
        Episode e=new Episode("rebuffer");
        e.gate=readyGate;
        Playback p=new Playback(e);
        boolean started=false,advanced=false;
        int secondPos=-1, secondImages=0, preRetryPos=0;
        long advancedAt=0;
        try {
            p.begin(origin);
            started=p.awaitVideo(9500);
            while(started && now()-p.begin<22000 && p.error==0 && p.failure==null) {
                runOnMainSync(() -> {
                    try { p.position=p.player.getCurrentPosition(); }
                    catch(Throwable ex) { p.failure=ex; }
                });
                if (e.secondSentAt==0) preRetryPos=Math.max(preRetryPos,p.position);
                if (e.secondSentAt>0 && p.position>=6100) {
                    if (secondPos<0) {
                        secondPos=p.position;
                        secondImages=p.images.get();
                    } else if (p.position>=secondPos+300 && p.images.get()>secondImages) {
                        advanced=true;
                        advancedAt=now();
                        break;
                    }
                }
                SystemClock.sleep(45);
            }
        } finally { p.close(); }
        boolean readyFirst=e.readyAt>0 && e.secondAt>=e.readyAt;
        long closeMs=elapsed(e.secondAt,e.peerCloseAt);
        long retryMs=elapsed(e.secondAt,e.retryAt);
        String fail="none";
        if (p.failure!=null) fail="exception";
        else if (p.error!=0) fail="playback";
        else if (!started || e.firstSent.get()==0) fail="no_first_video";
        else if (e.secondAt==0) fail="no_second_request";
        else if (e.natural) fail="natural_14s_response";
        else if (closeMs<6500 || closeMs>11000 || e.peerCloseAt>=e.release) fail="no_8s_peer_cancel";
        else if (e.secondReq.get()<2 || retryMs<6500 || retryMs>=14000) fail="no_early_retry";
        else if (!advanced || preRetryPos<300) fail="no_second_progress";
        else if (readyGate && !readyFirst) fail="prefetched_before_ready";
        record("started="+started+" "+p.detail());
        record("readyFirst="+readyFirst+" gate="+readyGate+" gateExpired="+e.gateExpired+
            " readyMs="+elapsed(p.begin,e.readyAt)+" firstRequests="+e.firstReq+
            " secondRequests="+e.secondReq+" secondRequestMs="+elapsed(p.begin,e.secondAt)+
            " peerCloseAfterMs="+closeMs+" retryAfterMs="+retryMs+" natural="+e.natural+
            " secondSentMs="+elapsed(p.begin,e.secondSentAt)+" preRetryPos="+preRetryPos+
            " secondPos="+secondPos+" advancedMs="+elapsed(p.begin,advancedAt)+" reason="+fail);
        return "none".equals(fail);
    }

    private boolean play(Origin origin,String name,long limit) {
        Playback p = new Playback(new Episode(name));
        boolean ok;
        try {
            p.begin(origin);
            ok = p.awaitVideo(limit);
        } finally {
            p.close();
        }
        boolean recovered = !name.equals("recover") || (p.e.dropped.get()==1 && p.e.segments.get()>=2);
        ok &= recovered && p.failure==null && p.error==0;
        record("rendered="+ok+" "+p.detail());
        return ok;
    }
    private boolean rapid(Origin origin) throws Exception {
        List<Playback> previous=new ArrayList<>();
        boolean ok=true;
        long longestRelease=0, longestCancel=0;
        for (int i=1;i<=rounds;i++) {
            Playback p=new Playback(new Episode("slow"+i));
            previous.add(p);
            boolean seen;
            try {
                p.begin(origin);
                seen=p.failure==null && p.e.reached.await(3500,TimeUnit.MILLISECONDS);
            } finally {
                p.close();
            }
            longestRelease=Math.max(longestRelease,p.disposal);
            if (!seen || p.failure!=null || p.error!=0) {
                record("switchInterrupted "+p.detail());
                ok=false;
                break;
            }
        }
        ok &= play(origin,"fast",11000);
        long settle=now()+1400;
        int canceled=0;
        while(now()<settle) {
            canceled=0;
            for(Playback p:previous) if (p.e.closed>=p.e.release && p.e.release>0) canceled++;
            if(canceled==previous.size()) break;
            SystemClock.sleep(35);
        }
        int manifests=0, segments=0, ranged=0;
        for(Playback p:previous) {
            manifests+=p.e.lists.get();
            segments+=p.e.segments.get();
            ranged+=p.e.range.get();
            if(p.e.closed>0) longestCancel=Math.max(longestCancel,p.e.closed-p.e.release);
        }
        record("switches="+previous.size()+" requested="+rounds+" slowPlaylists="+manifests+
            " slowSegments="+segments+" slowRanges="+ranged+" canceled="+canceled+
            " maxCancelMs="+(canceled>0?longestCancel:-1)+" maxReleaseMs="+longestRelease+" late="+late);
        return ok && canceled==rounds && segments==rounds && longestCancel<=1500 && late==0;
    }

    @Override public void onStart() {
        boolean ok=false;
        try {
            app=getTargetContext();
            if (!TARGET.equals(app.getPackageName())) throw new IllegalArgumentException();
            if (!Arrays.asList("control","wrapped","switch","recover","all","resume","rebuffer").contains(scenario))
                throw new IllegalArgumentException();
            record("target="+TARGET+" scenario="+scenario+" sink="+(texture?"texture":"reader"));
            ByteArrayOutputStream content=new ByteArrayOutputStream();
            try (InputStream in=getContext().getAssets().open("test.ts")) {
                byte[] b=new byte[32768];
                int count;
                while((count=in.read(b))>0) content.write(b,0,count);
            }
            byte[] second=content.toByteArray();
            content.reset();
            if ("resume".equals(scenario) || "rebuffer".equals(scenario)) {
                try (InputStream in=getContext().getAssets().open("first.ts")) {
                    byte[] b=new byte[32768];
                    int count;
                    while((count=in.read(b))>0) content.write(b,0,count);
                }
            }
            try (Origin origin=new Origin(second,content.toByteArray());
                 LocalProxy local=new LocalProxy(null,new Cms.Config())) {
                boolean all=scenario.equals("all");
                boolean passed=true;
                if (scenario.equals("resume")) passed &= resume(origin);
                if (scenario.equals("rebuffer")) passed &= rebuffer(origin);
                if(all || scenario.equals("control")) passed &= play(origin,"control",9500);
                if(all || scenario.equals("wrapped")) passed &= play(origin,"wrapped",9500);
                if(all || scenario.equals("switch")) passed &= rapid(origin);
                if(all || scenario.equals("recover")) passed &= play(origin,"recover",18500);
                ok=passed;
            }
        } catch (Throwable cause) {
            ok=false;
            record("exception="+reason(cause));
        }
        Bundle b = new Bundle();
        b.putString("stream","\n"+result.toString()+"CT38 "+(ok?"PASS":"FAIL")+"\n");
        finish(ok?Activity.RESULT_OK:Activity.RESULT_CANCELED,b);
    }
}
