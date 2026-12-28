package com.cloud.movie;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

/** CT-47 checks for complete XMLTV responses and explicit retry after background failures. */
public final class MobileLiveEpgIntegrityChecks {
    private static int checks;
    private static final long NOW = LiveEpgService.parseXmltvTime("20261119191500 +0800");
    private static final String PROGRAM =
            "<programme start=\"20261119190000 +0800\" stop=\"20261119193000 +0800\" channel=\"c1\">"
                    + "<title>新闻联播</title></programme>";

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void rejected(Action action, String label) throws Exception {
        try {
            action.run();
        } catch (IOException expected) {
            check(true, label);
            return;
        }
        throw new AssertionError(label);
    }

    private static LiveEpgService.Guide parse(String xml) throws IOException {
        return LiveEpgService.parseXmltv(xml.getBytes(StandardCharsets.UTF_8), NOW);
    }

    public static void main(String[] args) throws Exception {
        rejected(
                () -> parse("<html><body>upstream error</body></html>"),
                "HTML is a failure, not an empty guide");
        rejected(
                () -> parse("<tv>" + PROGRAM), "closed programmes in truncated XMLTV are rejected");
        rejected(
                () -> parse("<tv>" + PROGRAM + "<channel id=\"c2\""),
                "truncated channel tail is rejected");
        rejected(
                () -> parse("<tv>" + PROGRAM.replace("</title>", "") + "</tv>"),
                "mismatched inner tags are rejected");
        rejected(() -> parse(""), "empty response is not a successful empty guide");
        rejected(() -> parse("<tv></tv><tv></tv>"), "multiple XML roots are rejected");
        rejected(() -> parse("<error>offline</error>"), "non-XMLTV root is rejected");
        check(parse("<tv/>").isEmpty(), "self-closing empty XMLTV remains valid");
        check(
                parse("<?xml version=\"1.0\"?><tv></tv>").isEmpty(),
                "complete empty XMLTV remains valid");
        String complete =
                "<?xml version=\"1.0\"?><tv><channel id=\"c1\"><display-name>CCTV-1</display-name></channel>"
                        + PROGRAM
                        + "</tv>";
        check(
                parse(complete).currentProgram("", "", "CCTV-1", NOW) != null,
                "complete guide preserves channel aliases");
        check(
                parse("<tv><!--" + PROGRAM + "--></tv>").isEmpty(),
                "commented programmes do not become schedules");
        LiveEpgService.Guide cdata =
                parse("<tv>" + PROGRAM.replace("新闻联播", "<![CDATA[新闻<&>联播]]>") + "</tv>");
        check(
                "新闻<&>联播".equals(cdata.currentProgram("c1", "", "", NOW).title),
                "CDATA text remains literal");
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(complete.getBytes(StandardCharsets.UTF_8));
        }
        check(
                !LiveEpgService.parseXmltv(compressed.toByteArray(), NOW).isEmpty(),
                "complete gzip XMLTV is accepted");
        byte[] shortGzip = Arrays.copyOf(compressed.toByteArray(), compressed.size() - 5);
        rejected(
                () -> LiveEpgService.parseXmltv(shortGzip, NOW),
                "truncated gzip trailer is rejected");
        byte[] oversized = new byte[20 * 1024 * 1024 + 1];
        Arrays.fill(oversized, (byte) ' ');
        byte[] prefix = complete.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(prefix, 0, oversized, 0, prefix.length);
        rejected(
                () -> LiveEpgService.parseXmltv(oversized, NOW),
                "oversized XML is rejected without using its complete prefix");

        String[] aliases = {"十", "十一", "十二", "十三", "十四", "十五", "十六", "十七"};
        for (int i = 0; i < aliases.length; i++) {
            String id = Integer.toString(i + 10);
            LiveCatalog.Channel channel =
                    LiveCatalog.parse(
                                    "#EXTM3U\n#EXTINF:-1 tvg-id=\""
                                            + id
                                            + "\",CCTV-"
                                            + id
                                            + "\nshow.ts",
                                    args[0],
                                    java.util.Collections.emptyMap())
                            .groups
                            .get(0)
                            .channels
                            .get(0);
            LiveEpgService.Guide guide =
                    parse(
                            "<tv><channel id=\""
                                    + id
                                    + "\"><display-name>中央"
                                    + aliases[i]
                                    + "套</display-name></channel>"
                                    + PROGRAM.replace("c1", id)
                                    + "</tv>");
            check(
                    guide.currentProgram(channel.id, "", channel.name, NOW) != null
                            && guide.currentProgram("", "", channel.name, NOW) != null,
                    "Chinese double-digit alias maps with or without tvg-id for " + channel.name);
            check(
                    guide.currentProgram(channel.id, "", "CCTV-1", NOW) == null
                            && guide.currentProgram(channel.id, "", "CCTV-" + (i + 11), NOW)
                                    == null,
                    "conflicting duplicate ID cannot leak " + channel.name + " to another station");
        }
        String base = args[0];
        check(
                parse("<!DOCTYPE tv SYSTEM \"" + base + "dtd\"><tv/>").isEmpty(),
                "standard external XMLTV DTD declaration requires no network request");
        check(
                parse(
                                "<!DOCTYPE tv [<!ENTITY remote SYSTEM \""
                                        + base
                                        + "entity\">]><tv>"
                                        + PROGRAM.replace("新闻联播", "&remote;")
                                        + "</tv>")
                        .isEmpty(),
                "external entity content is not loaded into programme titles");
        LiveEpgService.clearCache();
        String recover = base + "recover";
        rejected(
                () -> LiveEpgService.loadWithCooldown(recover, NOW),
                "HTTP 200 malformed XMLTV fails background load");
        check(
                LiveEpgService.peekCached(recover, NOW) == null,
                "failed response does not create a success cache entry");
        check(
                LiveEpgService.isRecentlyFailed(recover, NOW + 1),
                "background failure has bounded cooldown");
        rejected(
                () -> LiveEpgService.loadWithCooldown(recover, NOW + 1),
                "background refresh honors cooldown");
        check(
                !LiveEpgService.load(recover, NOW + 2).isEmpty(),
                "explicit retry recovers immediately after network restoration");
        check(
                !LiveEpgService.isRecentlyFailed(recover, NOW + 3),
                "successful retry removes failure cooldown");
        String expired = base + "expired";
        LiveEpgService.Guide original = LiveEpgService.load(expired, NOW);
        long later = NOW + 31L * 60L * 1000L;
        rejected(
                () -> LiveEpgService.load(expired, later),
                "malformed refresh does not publish a partial schedule");
        check(
                LiveEpgService.peekCached(expired, NOW) == original,
                "failed refresh preserves the previous complete cache object");
        check(
                !LiveEpgService.load(expired, later + 1).isEmpty(),
                "expired guide recovers on the next explicit retry");
        rejected(
                () -> LiveEpgService.load(base + "short", NOW),
                "short Content-Length response is rejected even with complete XML body");
        check(
                LiveEpgService.peekCached(base + "short", NOW) == null,
                "transport truncation is never cached as success");
        rejected(
                () -> LiveEpgService.load(base + "partial", NOW),
                "206 cannot publish a partial guide");
        rejected(
                () -> LiveEpgService.load(base + "range", NOW),
                "ranged 200 cannot publish a partial guide");
        System.out.println("Mobile EPG integrity checks: " + checks);
    }
}
