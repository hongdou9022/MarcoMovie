package com.cloud.movie;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Isolated cache; never writes personal config.json, WebDAV or a shareable subscription URL. */
final class CloudTvManagedCatalog {
    private final CloudTvSession session;
    private final Context app;

    CloudTvManagedCatalog(Context a) {
        app = a.getApplicationContext();
        session = CloudTvSession.get(a);
    }

    private AtomicFile cache(String owner) throws Exception {
        if (!owner.matches("[a-f0-9]{64}")) throw new IOException("无效账号");
        File dir = new File(app.getNoBackupFilesDir(), "cloudtv/catalog");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
            throw new IOException("缓存目录不可用");
        return new AtomicFile(new File(dir, owner + ".json"));
    }

    static final class Snapshot {
        final String owner, raw;
        final int count;
        final long revision;
        final CloudTvSnapshot data;
        final Cms.Config config;
        boolean fromCache;

        Snapshot(String owner, CloudTvSnapshot data) throws Exception {
            this.owner = owner;
            this.data = data;
            raw = data.raw;
            revision = data.revision;
            count = data.count;
            if (count > 0) config = Cms.parseConfig(data.playableRaw, "");
            else if (data.liveCount > 0) {
                // The legacy parser creates a synthetic VOD plugin for a live-only file.
                config = new Cms.Config();
                config.raw = raw;
                config.spider = "";
            } else config = null;
        }
    }

    Snapshot current() throws Exception {
        String owner = session.owner();
        if (access().getBoolean(owner, false)) return null;
        AtomicFile file = cache(owner);
        try {
            JSONObject saved = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            return new Snapshot(owner, new CloudTvSnapshot(saved));
        } catch (Exception invalidCache) {
            // A missing or unreadable local copy must not prevent a full download.
            return null;
        }
    }

    private static final Object PUBLISH = new Object();

    private android.content.SharedPreferences access() {
        return app.getSharedPreferences("cloudtv_catalog_access", 0);
    }

    private static boolean mismatched(CloudTvSession.Reply reply, Snapshot old) {
        return reply.status == 304
                && (old == null || !old.data.etag.equals(reply.etag) || reply.revision <= 0);
    }

    Snapshot available() throws Exception {
        long gen = session.generation();
        try {
            return sync(gen);
        } catch (CloudTvSnapshot.AccessDenied denied) {
            throw denied;
        } catch (IllegalStateException guard) {
            throw guard;
        } catch (Exception failure) {
            session.assertGeneration(gen);
            Snapshot saved = current();
            session.assertGeneration(gen);
            if (saved == null) throw failure;
            saved.fromCache = true;
            return saved;
        }
    }

    Snapshot sync() throws Exception {
        return sync(session.generation());
    }

    private Snapshot sync(long gen) throws Exception {
        synchronized (PUBLISH) {
            session.assertGeneration(gen);
            String owner = session.owner();
            Snapshot old = current();
            if (access().getLong("retry." + owner, 0) > System.currentTimeMillis())
                throw new IOException("网站限制请求频率，请稍后重试");
            CloudTvSession.Reply reply =
                    session.call(
                            gen,
                            "GET",
                            "/api/v2/me/subscription/config",
                            null,
                            "If-None-Match",
                            old == null ? null : old.data.etag);
            if (mismatched(reply, old))
                reply =
                        session.call(
                                gen, "GET", "/api/v2/me/subscription/config", null, null, null);
            synchronized (session) {
                session.assertGeneration(gen);
                if (reply.status == 429) {
                    access().edit().putLong("retry." + owner, reply.revision).apply();
                    throw new IOException("网站限制请求频率，请稍后重试");
                }
                if (reply.status == 403) {
                    if (!WorkerPreferences.persist(access().edit().putBoolean(owner, true)))
                        cache(owner).delete();
                    throw new CloudTvSnapshot.AccessDenied();
                }
                CloudTvSnapshot data =
                        CloudTvSnapshot.receive(
                                old == null ? null : old.data,
                                reply.status,
                                reply.body,
                                reply.etag,
                                reply.revision);
                if (old != null && old.data == data) return old;
                Snapshot next = new Snapshot(owner, data);
                AtomicFile file = cache(owner);
                FileOutputStream out = null;
                try {
                    out = file.startWrite();
                    out.write(data.encode());
                    file.finishWrite(out);
                } catch (Exception e) {
                    if (out != null) file.failWrite(out);
                    throw e;
                }
                if (!WorkerPreferences.persist(access().edit().remove(owner)))
                    throw new IOException("无法恢复订阅访问");
                return next;
            }
        }
    }

    void clear(String owner) throws Exception {
        cache(owner).delete();
    }
}
