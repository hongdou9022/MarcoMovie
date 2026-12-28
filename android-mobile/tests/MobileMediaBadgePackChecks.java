package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class MobileMediaBadgePackChecks {
    // Valid 1x1 transparent PNG
    private static final String TINY_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";
    private static final byte[] TINY_PNG = MobileMediaBadgePacks.decodeBase64(TINY_PNG_B64);

    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readUtf8(Path root, String rel) throws IOException {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        f.delete();
    }

    private static byte[] buildZip(Object... nameAndBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (int i = 0; i < nameAndBytes.length; i += 2) {
                String entryName = (String) nameAndBytes[i];
                byte[] content = (byte[]) nameAndBytes[i + 1];
                zos.putNextEntry(new ZipEntry(entryName));
                zos.write(content);
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        Path root = args.length > 0 ? Paths.get(args[0]) : Paths.get(".").toAbsolutePath();

        // 1. Built-in packs & Prefs invariants
        List<MobileMediaBadgePacks.BuiltinPackMeta> builtins =
                MobileMediaBadgePacks.listBuiltinPacks();
        check(
                builtins.size() == 5
                        && MobileMediaBadgePacks.DEFAULT_PACK_ID.equals(builtins.get(0).id)
                        && MobileMediaBadgePacks.PACK_MONO_PURE.equals(builtins.get(0).id)
                        && MobileMediaBadgePacks.PACK_CINEMA_PRISM.equals(builtins.get(1).id)
                        && MobileMediaBadgePacks.PACK_IMAX_CELLULOID.equals(builtins.get(2).id)
                        && MobileMediaBadgePacks.PACK_AURORA_GLASS.equals(builtins.get(3).id)
                        && MobileMediaBadgePacks.PACK_TITANIUM_BLADE.equals(builtins.get(4).id)
                        && MobileMediaBadgePacks.PACK_CINEMA_PRISM.equals(
                                MobileMediaBadgePacks.normalizeBuiltinPackId(
                                        "builtin:cinema_obsidian"))
                        && MobileMediaBadgePacks.builtinCatalog().size() == 46
                        && MobileMediaBadgePacks.builtinGroupCount() == 8,
                "5 built-in badge styles with MarcoMovie Mono-160 default, 4 vector styles, legacy alias migration, and 46 badges across 8 groups");

        // 1b. Bundled MarcoMovie-Mono-160 PNG assets & manifest integrity
        Path assetsRoot = root.resolve("android-mobile/src/main/assets");
        Path monoManifestFile =
                assetsRoot.resolve(
                        MobileMediaBadgePacks.BUNDLED_MONO_ASSET_ROOT + "/manifest.json");
        check(
                Files.isRegularFile(monoManifestFile),
                "Bundled mono_160 manifest.json exists in assets");
        String monoManifestText =
                new String(Files.readAllBytes(monoManifestFile), StandardCharsets.UTF_8);
        MobileMediaBadgePacks.ParsedManifest bundledManifest =
                MobileMediaBadgePacks.parseJsonManifest(monoManifestText, "", "");
        boolean all46PngsValid = bundledManifest.items.size() == 46;
        for (MobileMediaBadgePacks.BadgeSpec spec : MobileMediaBadgePacks.builtinCatalog()) {
            String rel = MobileMediaBadgePacks.bundledMonoAssetPath(spec.id);
            Path pngPath = rel == null ? null : assetsRoot.resolve(rel);
            if (pngPath == null || !Files.isRegularFile(pngPath)) {
                all46PngsValid = false;
                break;
            }
            byte[] header = Files.readAllBytes(pngPath);
            if (header.length < 24
                    || (header[0] & 0xFF) != 0x89
                    || header[1] != 'P'
                    || header[2] != 'N'
                    || header[3] != 'G') {
                all46PngsValid = false;
                break;
            }
        }
        check(
                all46PngsValid && bundledManifest.groupCount() == 8,
                "All 46 bundled MarcoMovie-Mono-160 PNG assets exist, carry valid PNG headers, and map 1-to-1 to builtinCatalog");

        Set<String> mobileKeys = new HashSet<>(Arrays.asList(Prefs.MOBILE_KEYS));
        check(
                Prefs.KEYS.length == 46
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_ENABLED)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_HIDE_PARTIAL)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_SHOW_IN_PLAYER)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_FOLLOW_PLAYER_CONTROLS)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_SHOW_IN_CARDS)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_ACTIVE_PACK)
                        && mobileKeys.contains(Prefs.MEDIA_BADGE_IMPORTED_PACKS),
                "Prefs.KEYS remains 46 while all 7 MEDIA_BADGE_* keys live in Prefs.MOBILE_KEYS");

        // 2. Alias normalization & canonical mapping
        check(
                "res_4k".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("4K Ultra HD"))
                        && "res_4k"
                                .equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("2160p.png"))
                        && "res_1080p"
                                .equals(
                                        MobileMediaBadgePacks.resolveCanonicalBadgeId(
                                                "1080_Full_HD.webp"))
                        && "src_webdl"
                                .equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("WEB-DL"))
                        && "src_bluray"
                                .equals(
                                        MobileMediaBadgePacks.resolveCanonicalBadgeId(
                                                "Blu-ray.png"))
                        && "dr_dv"
                                .equals(
                                        MobileMediaBadgePacks.resolveCanonicalBadgeId(
                                                "Dolby_Vision"))
                        && "dr_hdr10plus"
                                .equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("HDR10+"))
                        && "dr_hdr10".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("HDR10"))
                        && "dr_sdr".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("SDR"))
                        && "vid_hevc".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("H.265"))
                        && "aud_atmos"
                                .equals(
                                        MobileMediaBadgePacks.resolveCanonicalBadgeId(
                                                "Dolby-Atmos.png"))
                        && "aud_truehd"
                                .equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("TrueHD"))
                        && "aud_flac".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("FLAC"))
                        && "ctr_mkv".equals(MobileMediaBadgePacks.resolveCanonicalBadgeId("MKV")),
                "Canonical badge alias resolver maps filenames, symbols, and studio labels accurately");

        // 3. Rich extraction + combo expansion + partial hide filter
        List<MediaBadges.Badge> extracted =
                MobileMediaBadgePacks.expandComboBadges(
                        MobileMediaBadgePacks.extractRichBadges(
                                "Movie.2025.2160p.NF.WEB-DL.DV.H.265.Atmos.2.0.mkv"));
        Set<String> allIds = new HashSet<>();
        for (MediaBadges.Badge b : extracted) allIds.add(b.id);
        check(
                allIds.contains("res_4k")
                        && allIds.contains("src_webdl")
                        && allIds.contains("dr_dv")
                        && allIds.contains("vid_hevc")
                        && allIds.contains("aud_atmos")
                        && allIds.contains("ctr_mkv")
                        && allIds.contains("plt_nf"),
                "extractRichBadges + expandComboBadges capture 4K, WEB-DL, DV, HEVC, Atmos, MKV, NF");

        List<MediaBadges.Badge> filtered = MobileMediaBadgePacks.filterBadges(extracted, true);
        Set<String> keptIds = new HashSet<>();
        for (MediaBadges.Badge b : filtered) keptIds.add(b.id);
        check(
                keptIds.contains("res_4k")
                        && keptIds.contains("dr_dv")
                        && keptIds.contains("aud_atmos")
                        && !keptIds.contains("ctr_mkv")
                        && !keptIds.contains("plt_nf")
                        && !keptIds.contains("ch_2_0"),
                "Partial badge hide suppresses secondary container/platform/stereo badges while keeping flagship specs");

        // 4. JSON manifest parsing (structured, grouped, and flat map)
        String structuredJson =
                "{\"name\":\"Cinema Studio\",\"baseUrl\":\"https://127.0.0.1/assets/\",\"badges\":["
                        + "{\"id\":\"4k\",\"group\":\"Resolution\",\"icon\":\"4k.png\"},"
                        + "{\"key\":\"Dolby Vision\",\"group\":\"HDR\",\"url\":\"dv.webp\"},"
                        + "{\"name\":\"Atmos\",\"group\":\"Audio\",\"src\":\"data:image/png;base64,"
                        + TINY_PNG_B64
                        + "\"}"
                        + "]}";
        MobileMediaBadgePacks.ParsedManifest m1 =
                MobileMediaBadgePacks.parseJsonManifest(
                        structuredJson, "https://127.0.0.1/pack.json", "");
        check(
                "Cinema Studio".equals(m1.name)
                        && m1.items.size() == 3
                        && m1.groupCount() == 3
                        && "res_4k".equals(m1.items.get(0).key)
                        && "https://127.0.0.1/assets/4k.png".equals(m1.items.get(0).sourceRef)
                        && "dr_dv".equals(m1.items.get(1).key),
                "parseJsonManifest parses structured badges[] with relative baseUrl resolution");

        String groupedJson =
                "{\"title\":\"Grouped Pack\",\"groups\":{\"Resolution\":{\"4k\":\"data:image/png;base64,"
                        + TINY_PNG_B64
                        + "\"},\"Container\":[{\"id\":\"mkv\",\"url\":\"data:image/png;base64,"
                        + TINY_PNG_B64
                        + "\"}]}}";
        MobileMediaBadgePacks.ParsedManifest m2 =
                MobileMediaBadgePacks.parseJsonManifest(groupedJson, "", "");
        check(
                "Grouped Pack".equals(m2.name) && m2.items.size() == 2 && m2.groupCount() == 2,
                "parseJsonManifest parses grouped object/array manifests");

        // 5. HTML gallery web page parsing
        String sampleHtml =
                "<html><head><title>Studio Badge Showcase</title></head><body>"
                        + "<h3>Resolution (2)</h3>"
                        + "<img src=\"/img/4k.png\" alt=\"4K Ultra HD\" data-badge=\"4k\"/>"
                        + "<img src=\"data:image/png;base64,"
                        + TINY_PNG_B64
                        + "\" alt=\"1080p\"/>"
                        + "<h3>Audio</h3>"
                        + "<img src=\"img/truehd.png\" title=\"TrueHD\"/>"
                        + "</body></html>";
        MobileMediaBadgePacks.ParsedManifest htmlManifest =
                MobileMediaBadgePacks.parseHtmlGallery(
                        sampleHtml, "http://127.0.0.1:9999/public/demo");
        check(
                "Studio Badge Showcase".equals(htmlManifest.name)
                        && htmlManifest.items.size() == 3
                        && htmlManifest.groupCount() == 2
                        && "res_4k".equals(htmlManifest.items.get(0).key)
                        && "http://127.0.0.1:9999/img/4k.png"
                                .equals(htmlManifest.items.get(0).sourceRef)
                        && "aud_truehd".equals(htmlManifest.items.get(2).key),
                "parseHtmlGallery extracts section groups, relative URLs, and inline data URIs from web badge galleries");

        // 6. ZIP archive import + ZIP slip guard
        File tempRoot = Files.createTempDirectory("badge-pack-checks").toFile();
        try {
            byte[] goodZip =
                    buildZip(
                            "StudioPack/Resolution/4K.png",
                            TINY_PNG,
                            "StudioPack/Dynamic Range/HDR10.png",
                            TINY_PNG,
                            "StudioPack/Audio/Dolby_Atmos.png",
                            TINY_PNG,
                            "StudioPack/Container/MKV.png",
                            TINY_PNG);
            MobileMediaBadgePacks.ImportedPack zipPack =
                    MobileMediaBadgePacks.importFromZipBytes(
                            goodZip, tempRoot, "zip_test", "Zip Studio Pack", "");
            File indexFile = new File(new File(tempRoot, zipPack.localDirName), "pack-index.json");
            String indexJson =
                    new String(Files.readAllBytes(indexFile.toPath()), StandardCharsets.UTF_8);
            check(
                    "Zip Studio Pack".equals(zipPack.name)
                            && zipPack.badgeCount == 4
                            && zipPack.groupCount == 4
                            && indexFile.isFile()
                            && indexJson.contains("res_4k")
                            && indexJson.contains("aud_atmos"),
                    "importFromZipBytes unpacks folder-grouped ZIP archives and builds pack-index.json");

            byte[] slipZip = buildZip("../../escaped.png", TINY_PNG);
            boolean rejectedSlip = false;
            try {
                MobileMediaBadgePacks.importFromZipBytes(slipZip, tempRoot, "zip_slip", "Evil", "");
            } catch (IOException expected) {
                rejectedSlip = true;
            }
            check(rejectedSlip, "importFromZipBytes rejects ZIP-slip path traversal");

            // 7. End-to-end loopback HTTP tests (JSON URL, HTML web gallery, ZIP URL, and Update)
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            int port = server.getAddress().getPort();
            String base = "http://127.0.0.1:" + port;
            server.createContext(
                    "/icons/4k.png",
                    ex -> {
                        ex.getResponseHeaders().add("Content-Type", "image/png");
                        ex.sendResponseHeaders(200, TINY_PNG.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(TINY_PNG);
                        }
                    });
            server.createContext(
                    "/icons/hdr10.png",
                    ex -> {
                        ex.getResponseHeaders().add("Content-Type", "image/png");
                        ex.sendResponseHeaders(200, TINY_PNG.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(TINY_PNG);
                        }
                    });
            server.createContext(
                    "/pack.json",
                    ex -> {
                        byte[] body =
                                ("{\"name\":\"Loopback JSON Pack\",\"badges\":["
                                                + "{\"id\":\"4k\",\"group\":\"Resolution\",\"url\":\"/icons/4k.png\"},"
                                                + "{\"id\":\"hdr10\",\"group\":\"HDR\",\"url\":\"/icons/hdr10.png\"}"
                                                + "]}")
                                        .getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().add("Content-Type", "application/json");
                        ex.sendResponseHeaders(200, body.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            server.createContext(
                    "/public/ENKTO_DEMO",
                    ex -> {
                        byte[] body =
                                ("<html><head><title>ENKTO_DEMO</title></head><body>"
                                                + "<h2>Resolution</h2>"
                                                + "<img src=\"/icons/4k.png\" alt=\"4K\"/>"
                                                + "<h2>Dynamic Range</h2>"
                                                + "<img src=\"/icons/hdr10.png\" alt=\"HDR10\"/>"
                                                + "</body></html>")
                                        .getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                        ex.sendResponseHeaders(200, body.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    });
            server.createContext(
                    "/studio.zip",
                    ex -> {
                        ex.getResponseHeaders().add("Content-Type", "application/zip");
                        ex.sendResponseHeaders(200, goodZip.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(goodZip);
                        }
                    });
            server.start();
            try {
                MobileMediaBadgePacks.ImportedPack jsonImported =
                        MobileMediaBadgePacks.importFromUrl(base + "/pack.json", tempRoot, null);
                check(
                        "Loopback JSON Pack".equals(jsonImported.name)
                                && jsonImported.badgeCount == 2
                                && jsonImported.groupCount == 2
                                && new File(
                                                tempRoot,
                                                jsonImported.localDirName + "/icons/res_4k.png")
                                        .isFile(),
                        "importFromUrl downloads & caches JSON manifest badge packs locally");

                MobileMediaBadgePacks.ImportedPack webImported =
                        MobileMediaBadgePacks.importFromUrl(
                                base + "/public/ENKTO_DEMO", tempRoot, null);
                MobileMediaBadgePacks.ImportedPack webUpdated =
                        MobileMediaBadgePacks.importFromUrl(
                                base + "/public/ENKTO_DEMO", tempRoot, webImported.id);
                check(
                        "ENKTO_DEMO".equals(webImported.name)
                                && webImported.badgeCount == 2
                                && webImported.groupCount == 2
                                && webUpdated.id.equals(webImported.id),
                        "importFromUrl imports static HTML badge websites and supports in-place pack update");

                MobileMediaBadgePacks.ImportedPack remoteZip =
                        MobileMediaBadgePacks.importFromUrl(base + "/studio.zip", tempRoot, null);
                check(
                        remoteZip.badgeCount == 4 && remoteZip.groupCount == 4,
                        "importFromUrl downloads & unpacks remote ZIP badge archives");

                boolean rejectedFileScheme = false;
                try {
                    MobileMediaBadgePacks.importFromUrl("file:///etc/passwd", tempRoot, null);
                } catch (IOException expected) {
                    rejectedFileScheme = true;
                }
                check(rejectedFileScheme, "importFromUrl rejects non-HTTP(S) schemes cleanly");
            } finally {
                server.stop(0);
            }
        } finally {
            deleteTree(tempRoot);
        }

        // 8. Static wiring checks
        String settingsSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileSettingsScreen.java");
        String detailSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileDetailScreen.java");
        String chromeSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/PlayerChrome.java");
        String mainSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                MobileSettingsIndex.search("媒体徽章").stream()
                                .anyMatch(e -> "ms-media-badges".equals(e.key))
                        && settingsSrc.contains("mediaBadgesRow(")
                        && detailSrc.contains("MobileMediaBadgePacks.showInCards(")
                        && chromeSrc.contains("MobileMediaBadgePacks.showInPlayer(")
                        && chromeSrc.contains("MobileMediaBadgePacks.followPlayerControls(")
                        && chromeSrc.contains("MobileMediaBadgePacks.createBadgePlaque(")
                        && mainSrc.contains("REQ_PICK_BADGE_PACK")
                        && mainSrc.contains("pickBadgePackFile("),
                "Media badges settings, detail cards, player HUD follow-controls, and SAF picker are wired cleanly");

        System.out.println("MobileMediaBadgePackChecks OK (" + passed + " checks passed)");
    }
}
