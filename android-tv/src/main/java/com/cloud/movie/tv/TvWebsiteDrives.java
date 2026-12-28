package com.cloud.movie.tv;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Credentials never enter the local vault. A grant names one actual website site and one drive. */
final class TvWebsiteDrives {
    static final TvWebsiteDrives EMPTY = new TvWebsiteDrives(-1, Collections.emptyMap());
    private static final Map<String, String> PAN_FIELDS = new LinkedHashMap<>();

    static {
        PAN_FIELDS.put("quark", "quark");
        PAN_FIELDS.put("uc", "uc");
        PAN_FIELDS.put("baidu", "baidu");
        PAN_FIELDS.put("ali", "ali");
        PAN_FIELDS.put("115", "115");
        PAN_FIELDS.put("189", "tianyi");
        PAN_FIELDS.put("139", "yd");
        PAN_FIELDS.put("123", "p123");
        PAN_FIELDS.put("thunder", "xunlei");
        PAN_FIELDS.put("pikpak", "pikpak");
    }

    final long revision;
    private final Map<String, String> values;
    private final Map<String, Cms.Site> grants = new HashMap<>();
    private long grantGeneration;

    synchronized long grantGeneration() {
        return grantGeneration;
    }

    private final LinkedHashMap<String, Ticket> tickets = new LinkedHashMap<>();

    private static final class Ticket {
        final long issued = System.nanoTime();
        final Cms.Site site;
        final String drive;
        final int port;

        Ticket(Cms.Site site, String drive, int port) {
            this.site = site;
            this.drive = drive;
            this.port = port;
        }
    }

    private TvWebsiteDrives(long revision, Map<String, String> values) {
        this.revision = revision;
        this.values = values;
    }

    static TvWebsiteDrives read(JSONObject data) throws Exception {
        Object rev = data.opt("revision");
        if (!Integer.valueOf(1).equals(data.opt("schemaVersion"))
                || (!(rev instanceof Integer) && !(rev instanceof Long))
                || ((Number) rev).longValue() < 0) throw invalid();
        JSONObject drives = data.optJSONObject("drives");
        if (drives == null) throw invalid();
        Map<String, String> filtered = new LinkedHashMap<>();
        for (Iterator<String> keys = drives.keys(); keys.hasNext(); ) {
            String drive = keys.next();
            if (!PAN_FIELDS.containsKey(drive) && !"uc_tv".equals(drive)) continue;
            Object input = drives.opt(drive);
            if (!(input instanceof String)) throw invalid();
            String value = (String) input;
            if (value.trim().isEmpty() || value.length() > 65536) throw invalid();
            for (int i = 0; i < value.length(); i++)
                if (Character.isISOControl(value.charAt(i))) throw invalid();
            filtered.put(drive, value.trim());
        }
        return new TvWebsiteDrives(
                ((Number) rev).longValue(), Collections.unmodifiableMap(filtered));
    }

    private static IOException invalid() {
        return new IOException("网站网盘配置无效");
    }

    boolean has(String drive) {
        return values.containsKey(drive);
    }

    int size() {
        return values.size();
    }

    boolean sameAs(TvWebsiteDrives next) {
        return revision == next.revision && values.equals(next.values);
    }

    String direct(String drive) {
        return "quark".equals(drive) || "uc".equals(drive) || "uc_tv".equals(drive)
                ? values.get(drive)
                : null;
    }

    synchronized void switchTo(Cms.Site selected) {
        grantGeneration++;
        for (Iterator<Cms.Site> it = grants.values().iterator(); it.hasNext(); )
            if (it.next() != selected) it.remove();
        tickets.clear();
    }

    synchronized void revokeAll() {
        grantGeneration++;
        grants.clear();
        tickets.clear();
    }

    synchronized void grant(String drive, Cms.Site site) {
        if (!has(drive) || !PAN_FIELDS.containsKey(drive)) return;
        grantGeneration++;
        if (site == null) grants.remove(drive);
        else grants.put(drive, site);
        for (Iterator<Ticket> it = tickets.values().iterator(); it.hasNext(); )
            if (drive.equals(it.next().drive)) it.remove();
    }

    synchronized Cms.Site selected(String drive) {
        return grants.get(drive);
    }

    // A managed drive shadows the local vault. Native share playback is available
    // for Quark and ordinary UC only. Other providers require a per-site grant.
    synchronized void updatePlaybackDrives(Set<String> available, Cms.Site current) {
        available.remove("uc_tv");
        for (String drive : values.keySet()) {
            available.remove(drive);
            if (current != null
                    && !"uc_tv".equals(drive)
                    && ("uc".equals(drive)
                            || "quark".equals(drive)
                            || grants.get(drive) == current)) {
                available.add(drive);
            }
        }
    }

    synchronized boolean granted(Cms.Site site) {
        for (Cms.Site target : grants.values()) if (target == site) return true;
        return false;
    }

    // Only opaque, single-use loopback URLs go into the selected Pan spider's in-memory ext.
    synchronized JSONObject panExt(Cms.Site site, int port) throws Exception {
        if (site == null || port < 1 || port > 65535) return null;
        JSONObject ext = new JSONObject();
        for (Map.Entry<String, Cms.Site> entry : grants.entrySet()) {
            if (site != entry.getValue()) continue;
            String drive = entry.getKey();
            issue(ext, PAN_FIELDS.get(drive), drive, site, port);
            if ("123".equals(drive)) issue(ext, "123", drive, site, port);
        }
        return ext.length() == 0 ? null : ext;
    }

    private void issue(JSONObject ext, String field, String drive, Cms.Site site, int port)
            throws Exception {
        while (tickets.size() >= 64) tickets.remove(tickets.keySet().iterator().next());
        String token = UUID.randomUUID().toString();
        tickets.put(token, new Ticket(site, drive, port));
        ext.put(field, "http://127.0.0.1:" + port + "/website-drive?grant=" + token);
    }

    interface CurrentSite {
        boolean active(Cms.Site site);
    }

    String consume(String token, int port, CurrentSite current) {
        Ticket ticket;
        synchronized (this) {
            ticket = tickets.remove(token);
        }
        if (ticket == null
                || ticket.port != port
                || System.nanoTime() - ticket.issued > TimeUnit.SECONDS.toNanos(60)
                || !current.active(ticket.site)) return null;
        synchronized (this) {
            return grants.get(ticket.drive) == ticket.site ? values.get(ticket.drive) : null;
        }
    }
}
