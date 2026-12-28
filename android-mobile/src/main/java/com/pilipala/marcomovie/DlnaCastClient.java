package com.pilipala.marcomovie;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Pure-Java LAN UPnP / DLNA MediaRenderer discovery &amp; selectable cast client.
 *
 * <p>Enables iQIYI/Youku/Tencent-style selectable casting from the TV Cast screen and TV Player:
 * discovers LAN DLNA MediaRenderer devices via SSDP M-SEARCH, validates XXE-safe {@code device.xml}
 * descriptors on LAN hosts, and dispatches SOAP {@code AVTransport} / {@code RenderingControl}
 * actions ({@code SetAVTransportURI}, {@code Play}, {@code Pause}, {@code Seek}, {@code Stop}).
 */
final class DlnaCastClient {
    static final String SSDP_ADDR = "239.255.255.250";
    static final int SSDP_PORT = 1900;
    static final String ST_RENDERER_1 = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final String ST_RENDERER_2 = "urn:schemas-upnp-org:device:MediaRenderer:2";
    static final String ST_AV_TRANSPORT_1 = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String ST_AV_TRANSPORT_2 = "urn:schemas-upnp-org:service:AVTransport:2";
    static final String ST_RENDERING_1 = "urn:schemas-upnp-org:service:RenderingControl:1";

    static final class Device {
        final String udn;
        final String friendlyName;
        final String manufacturer;
        final String hostIp;
        final String locationUrl;
        final String avTransportControlUrl;
        final String avTransportServiceType;
        final String renderingControlUrl;

        Device(
                String udn,
                String friendlyName,
                String manufacturer,
                String hostIp,
                String locationUrl,
                String avTransportControlUrl,
                String avTransportServiceType,
                String renderingControlUrl) {
            this.udn = udn == null ? "" : udn.trim();
            this.friendlyName =
                    friendlyName == null || friendlyName.trim().isEmpty()
                            ? ("DLNA 设备 (" + (hostIp == null ? "局域网" : hostIp) + ")")
                            : friendlyName.trim();
            this.manufacturer = manufacturer == null ? "" : manufacturer.trim();
            this.hostIp = hostIp == null ? "" : hostIp.trim();
            this.locationUrl = locationUrl == null ? "" : locationUrl.trim();
            this.avTransportControlUrl =
                    avTransportControlUrl == null ? "" : avTransportControlUrl.trim();
            this.avTransportServiceType = sanitizeServiceType(avTransportServiceType);
            this.renderingControlUrl =
                    renderingControlUrl == null ? "" : renderingControlUrl.trim();
        }
    }

    private DlnaCastClient() {}

    /**
     * Strictly validates a UPnP serviceType URN from untrusted device.xml to prevent XML attribute
     * injection in SOAP envelopes and CRLF header injection in SOAPACTION.
     */
    static String sanitizeServiceType(String raw) {
        if (raw == null) return ST_AV_TRANSPORT_1;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128) return ST_AV_TRANSPORT_1;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean ok =
                    (c >= 'A' && c <= 'Z')
                            || (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == ':'
                            || c == '-'
                            || c == '_'
                            || c == '.';
            if (!ok) return ST_AV_TRANSPORT_1;
        }
        if (!trimmed.regionMatches(true, 0, "urn:", 0, 4)) {
            return ST_AV_TRANSPORT_1;
        }
        return trimmed;
    }

    /** Extracts unique valid LAN HTTP LOCATION URLs from raw SSDP response/NOTIFY datagrams. */
    static List<String> parseSsdpLocations(List<String> rawResponses) {
        List<String> out = new ArrayList<>();
        if (rawResponses == null || rawResponses.isEmpty()) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (String resp : rawResponses) {
            if (resp == null || resp.isEmpty()) continue;
            String foundLocation = "";
            boolean isByebye = false;
            for (String line : resp.split("\r?\n")) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if ("nts".equals(key) && val.toLowerCase(Locale.ROOT).contains("ssdp:byebye")) {
                    isByebye = true;
                    break;
                }
                if ("location".equals(key) && foundLocation.isEmpty()) {
                    foundLocation = val;
                }
            }
            if (!isByebye
                    && !foundLocation.isEmpty()
                    && isSafeLanHttpUrl(foundLocation)
                    && seen.add(foundLocation)) {
                out.add(foundLocation);
            }
        }
        return out;
    }

    static int[] parseIpv4Literal(String host) {
        if (host == null || host.isEmpty()) return null;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null; // block octal ambiguity
            int v = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                v = v * 10 + (c - '0');
            }
            if (v < 0 || v > 255) return null;
            out[i] = v;
        }
        return out;
    }

    /**
     * Returns true only for RFC 1918 private LAN (10/8, 172.16/12, 192.168/16) and RFC 6598
     * hotspot/CGNAT LAN (100.64/10) IPv4 addresses. Explicitly excludes loopback (127/8),
     * unspecified (0/8), and link-local cloud metadata (169.254/16).
     */
    static boolean isPrivateLanIpv4Octets(int b0, int b1) {
        if (b0 == 10) return true;
        if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
        if (b0 == 192 && b1 == 168) return true;
        return b0 == 100 && b1 >= 64 && b1 <= 127;
    }

    static boolean isPrivateLanIpv4Address(InetAddress addr) {
        if (!(addr instanceof Inet4Address)) return false;
        if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress()) {
            return false;
        }
        byte[] raw = addr.getAddress();
        if (raw == null || raw.length != 4) return false;
        return isPrivateLanIpv4Octets(raw[0] & 0xff, raw[1] & 0xff);
    }

    static boolean isSafeLanHttpUrl(String raw) {
        if (raw == null) return false;
        String url = raw.trim();
        if (url.isEmpty() || url.length() > 2048) return false;
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if (scheme == null) return false;
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
            if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty()) return false;
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) return false;
            // Require a literal private LAN IPv4 address (no DNS lookups -> prevents DNS rebinding
            // SSRF, 169.254.169.254 metadata access, and discovery stalls from rogue hostnames).
            int[] octets = parseIpv4Literal(host.trim());
            if (octets == null) return false;
            return isPrivateLanIpv4Octets(octets[0], octets[1]);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static DocumentBuilder newSafeXmlBuilder() throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        try {
            dbf.setXIncludeAware(false);
        } catch (Throwable ignored) {
        }
        try {
            dbf.setExpandEntityReferences(false);
        } catch (Throwable ignored) {
        }
        try {
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Throwable ignored) {
        }
        String[] disable = {
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd"
        };
        for (String feat : disable) {
            try {
                dbf.setFeature(feat, false);
            } catch (Throwable ignored) {
            }
        }
        return dbf.newDocumentBuilder();
    }

    private static String localName(Node n) {
        if (n == null) return "";
        String ln = n.getLocalName();
        if (ln != null && !ln.isEmpty()) return ln;
        String raw = n.getNodeName();
        if (raw == null) return "";
        int colon = raw.indexOf(':');
        return colon >= 0 ? raw.substring(colon + 1) : raw;
    }

    private static String firstChildText(Element parent, String tag) {
        if (parent == null || tag == null) return "";
        NodeList kids = parent.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && tag.equalsIgnoreCase(localName(n))) {
                String txt = n.getTextContent();
                return txt == null ? "" : txt.trim();
            }
        }
        return "";
    }

    /**
     * Parses an XXE-checked UPnP {@code device.xml} document and extracts an AVTransport-capable
     * DLNA MediaRenderer target. Returns {@code null} if malformed, unsafe, or lacking AVTransport.
     */
    static Device parseDeviceDescriptionXml(String locationUrl, String xml) {
        if (!isSafeLanHttpUrl(locationUrl) || xml == null) return null;
        String cleanXml = xml;
        if (!cleanXml.isEmpty() && cleanXml.charAt(0) == '\uFEFF') {
            cleanXml = cleanXml.substring(1);
        }
        cleanXml = cleanXml.trim();
        if (cleanXml.isEmpty()) return null;
        if (cleanXml.indexOf('\0') >= 0) return null;
        String upper = cleanXml.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) return null;
        try {
            Document doc =
                    newSafeXmlBuilder()
                            .parse(
                                    new ByteArrayInputStream(
                                            cleanXml.getBytes(StandardCharsets.UTF_8)));
            Element root = doc.getDocumentElement();
            if (root == null) return null;

            URI locUri = new URI(locationUrl);
            String urlBase = firstChildText(root, "URLBase");
            URI baseUri = locUri;
            if (isSafeLanHttpUrl(urlBase)) {
                URI candidateBase = new URI(urlBase);
                if (locUri.getHost() != null
                        && locUri.getHost().equalsIgnoreCase(candidateBase.getHost())) {
                    baseUri = candidateBase;
                }
            }
            String hostIp = baseUri.getHost() == null ? "" : baseUri.getHost();

            NodeList devices = doc.getElementsByTagName("*");
            Element bestDevice = null;
            for (int i = 0; i < devices.getLength(); i++) {
                Node n = devices.item(i);
                if (n.getNodeType() == Node.ELEMENT_NODE
                        && "device".equalsIgnoreCase(localName(n))) {
                    bestDevice = (Element) n;
                    String dt = firstChildText(bestDevice, "deviceType");
                    if (dt.toLowerCase(Locale.ROOT).contains("mediarenderer")) break;
                }
            }
            if (bestDevice == null) return null;

            String udn = firstChildText(bestDevice, "UDN");
            String friendlyName = firstChildText(bestDevice, "friendlyName");
            String manufacturer = firstChildText(bestDevice, "manufacturer");
            String avControlUrl = "";
            String avServiceType = ST_AV_TRANSPORT_1;
            String rcControlUrl = "";

            NodeList all = doc.getElementsByTagName("*");
            for (int i = 0; i < all.getLength(); i++) {
                Node n = all.item(i);
                if (n.getNodeType() != Node.ELEMENT_NODE
                        || !"service".equalsIgnoreCase(localName(n))) {
                    continue;
                }
                Element svc = (Element) n;
                String svcType = firstChildText(svc, "serviceType");
                String ctrl = firstChildText(svc, "controlURL");
                if (ctrl.isEmpty()) continue;
                String resolved = resolveControlUrl(baseUri, ctrl);
                if (resolved.isEmpty()) continue;
                String lowType = svcType.toLowerCase(Locale.ROOT);
                if (lowType.contains("avtransport") && avControlUrl.isEmpty()) {
                    avControlUrl = resolved;
                    avServiceType = svcType;
                } else if (lowType.contains("renderingcontrol") && rcControlUrl.isEmpty()) {
                    rcControlUrl = resolved;
                }
            }
            if (avControlUrl.isEmpty()) return null;
            return new Device(
                    udn,
                    friendlyName,
                    manufacturer,
                    hostIp,
                    locationUrl,
                    avControlUrl,
                    avServiceType,
                    rcControlUrl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String resolveControlUrl(URI baseUri, String rawControlUrl) {
        if (baseUri == null || rawControlUrl == null) return "";
        try {
            String ctrl = rawControlUrl.trim();
            if (ctrl.isEmpty()) return "";
            // Java's URI.resolve("AVTransport/control") against a pathless authority like
            // "http://10.0.2.2:49152" produces "http://10.0.2.2:49152AVTransport/control".
            // Normalize pathless base URIs and non-absolute relative control paths safely.
            boolean hasScheme = ctrl.contains("://");
            if (!hasScheme && !ctrl.startsWith("/")) {
                String basePath = baseUri.getRawPath();
                if (basePath == null || basePath.isEmpty()) {
                    ctrl = "/" + ctrl;
                }
            }
            URI resolved = baseUri.resolve(ctrl);
            String str = resolved.toString();
            if (!isSafeLanHttpUrl(str)) return "";
            // Prevent cross-host redirection inside a rogue device.xml
            if (baseUri.getHost() != null
                    && !baseUri.getHost().equalsIgnoreCase(resolved.getHost())) {
                return "";
            }
            return str;
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String escapeXml(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    static String buildDidlMetadata(String mediaUrl, String title) {
        String safeTitle =
                title == null || title.trim().isEmpty() ? "Marco Movie 投屏视频" : title.trim();
        String safeUrl = mediaUrl == null ? "" : mediaUrl.trim();
        String ext = LanCastMediaRelay.inferExtensionSuffix(safeUrl, "");
        String protoMime = "video/*";
        if (".m3u8".equals(ext)) protoMime = "application/vnd.apple.mpegurl";
        else if (".mp4".equals(ext)) protoMime = "video/mp4";
        else if (".mkv".equals(ext)) protoMime = "video/x-matroska";
        else if (".ts".equals(ext) || ".m2ts".equals(ext)) protoMime = "video/mp2t";
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>"
                + escapeXml(safeTitle)
                + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"http-get:*:"
                + protoMime
                + ":*\">"
                + escapeXml(safeUrl)
                + "</res>"
                + "</item></DIDL-Lite>";
    }

    static String buildSoapEnvelope(String serviceType, String action, Map<String, String> args) {
        String ns = sanitizeServiceType(serviceType);
        String safeAction = action == null ? "" : action.replaceAll("[^A-Za-z0-9_]", "");
        StringBuilder sb = new StringBuilder(384);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
        sb.append(
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                        + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">");
        sb.append("<s:Body><u:")
                .append(safeAction)
                .append(" xmlns:u=\"")
                .append(escapeXml(ns))
                .append("\">");
        if (args != null) {
            for (Map.Entry<String, String> e : args.entrySet()) {
                String k = e.getKey() == null ? "" : e.getKey().replaceAll("[^A-Za-z0-9_]", "");
                if (k.isEmpty()) continue;
                sb.append('<')
                        .append(k)
                        .append('>')
                        .append(escapeXml(e.getValue()))
                        .append("</")
                        .append(k)
                        .append('>');
            }
        }
        sb.append("</u:").append(safeAction).append("></s:Body></s:Envelope>");
        return sb.toString();
    }

    static final class SoapFaultException extends IOException {
        final int httpCode;
        final String upnpErrorCode;
        final String upnpErrorDesc;

        SoapFaultException(int httpCode, String upnpErrorCode, String upnpErrorDesc) {
            super(formatMessage(httpCode, upnpErrorCode, upnpErrorDesc));
            this.httpCode = httpCode;
            this.upnpErrorCode = upnpErrorCode == null ? "" : upnpErrorCode.trim();
            this.upnpErrorDesc = upnpErrorDesc == null ? "" : upnpErrorDesc.trim();
        }

        private static String formatMessage(int httpCode, String code, String desc) {
            String c = code == null ? "" : code.trim();
            String d = desc == null ? "" : desc.trim();
            if (!c.isEmpty() && !d.isEmpty()) {
                return "设备返回 HTTP " + httpCode + " (UPnP " + c + ": " + d + ")";
            }
            if (!c.isEmpty()) {
                return "设备返回 HTTP " + httpCode + " (UPnP " + c + ")";
            }
            return "设备返回 HTTP " + httpCode;
        }
    }

    static SoapFaultException parseSoapFault(int httpCode, String errorBody) {
        String upnpCode = "";
        String upnpDesc = "";
        if (errorBody != null && !errorBody.trim().isEmpty()) {
            upnpCode = extractXmlTagText(errorBody, "errorCode");
            upnpDesc = extractXmlTagText(errorBody, "errorDescription");
            if (upnpDesc.isEmpty()) {
                upnpDesc = extractXmlTagText(errorBody, "faultstring");
            }
        }
        return new SoapFaultException(httpCode, upnpCode, upnpDesc);
    }

    static String extractXmlTagText(String xml, String tagName) {
        if (xml == null || xml.isEmpty() || tagName == null || tagName.isEmpty()) return "";
        try {
            java.util.regex.Pattern p =
                    java.util.regex.Pattern.compile(
                            "<(?:[A-Za-z0-9_.-]+:)?"
                                    + java.util.regex.Pattern.quote(tagName)
                                    + "(?:\\s[^>]*)?>([^<]*)</(?:[A-Za-z0-9_.-]+:)?"
                                    + java.util.regex.Pattern.quote(tagName)
                                    + ">",
                            java.util.regex.Pattern.CASE_INSENSITIVE);
            java.util.regex.Matcher m = p.matcher(xml);
            if (m.find()) {
                return m.group(1) == null ? "" : m.group(1).trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static boolean shouldRetryWithEmptyMetadata(Throwable err) {
        if (err instanceof SoapFaultException) {
            SoapFaultException sf = (SoapFaultException) err;
            // 714 Illegal MIME-type, 402 Invalid Args, 501 Action Failed, 704/716/500 XML quirks
            return sf.httpCode == 500
                    || sf.httpCode == 400
                    || "714".equals(sf.upnpErrorCode)
                    || "402".equals(sf.upnpErrorCode)
                    || "501".equals(sf.upnpErrorCode);
        }
        return false;
    }

    static boolean isAlreadyPlayingPlayFault(Throwable err) {
        if (err instanceof SoapFaultException) {
            SoapFaultException sf = (SoapFaultException) err;
            if ("701".equals(sf.upnpErrorCode)) return true;
            String low = sf.upnpErrorDesc.toLowerCase(Locale.ROOT);
            return low.contains("transition not available") || low.contains("already playing");
        }
        return false;
    }

    static String extractTransportStateFromXml(String responseXml) {
        return extractXmlTagText(responseXml, "CurrentTransportState").toUpperCase(Locale.ROOT);
    }

    private static byte[] buildSsdpSearchBytes(String st) {
        String msg =
                "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: "
                        + SSDP_ADDR
                        + ":"
                        + SSDP_PORT
                        + "\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 2\r\n"
                        + "ST: "
                        + st
                        + "\r\n"
                        + "USER-AGENT: Android/12 UPnP/1.0 MarcoMovie/1.0\r\n\r\n";
        return msg.getBytes(StandardCharsets.UTF_8);
    }

    static List<Device> discoverDevices(int timeoutMs, String excludeUuid) {
        return discoverDevices(null, timeoutMs, excludeUuid);
    }

    static List<Device> discoverDevices(Context context, int timeoutMs, String excludeUuid) {
        int clampedTimeout = Math.max(800, Math.min(4500, timeoutMs));
        Set<String> discoveredLocations = new LinkedHashSet<>();
        String[] targets = {ST_RENDERER_1, ST_RENDERER_2, ST_AV_TRANSPORT_1, "ssdp:all"};
        WifiManager.MulticastLock mcastLock = null;
        if (context != null) {
            try {
                WifiManager wm =
                        (WifiManager)
                                context.getApplicationContext()
                                        .getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    mcastLock = wm.createMulticastLock("marcomovie-dlna-discover");
                    mcastLock.setReferenceCounted(false);
                    mcastLock.acquire();
                }
            } catch (Throwable ignored) {
                mcastLock = null;
            }
        }
        List<DatagramSocket> probeSockets = new ArrayList<>();
        MulticastSocket passiveNotifySocket = null;
        try {
            InetAddress group = InetAddress.getByName(SSDP_ADDR);
            List<NetworkInterface> lanNifs = activeLanInterfaces();
            // Keep one bound MulticastSocket OPEN per LAN NIC so unicast replies returning to
            // each socket's ephemeral source UDP port are actually received instead of dropped.
            for (NetworkInterface nif : lanNifs) {
                MulticastSocket ms = null;
                try {
                    ms = new MulticastSocket(null);
                    ms.setReuseAddress(true);
                    InetAddress nicIpv4 = firstSiteLocalIpv4(nif);
                    if (nicIpv4 != null) {
                        ms.bind(new InetSocketAddress(nicIpv4, 0));
                    } else {
                        ms.bind(new InetSocketAddress(0));
                    }
                    ms.setNetworkInterface(nif);
                    ms.setTimeToLive(4);
                    ms.setSoTimeout(90);
                    probeSockets.add(ms);
                    ms = null;
                } catch (Throwable ignored) {
                    if (ms != null) {
                        try {
                            ms.close();
                        } catch (Throwable ignored2) {
                        }
                    }
                }
            }
            if (probeSockets.isEmpty()) {
                DatagramSocket fallback = new DatagramSocket(null);
                fallback.setReuseAddress(true);
                fallback.bind(new InetSocketAddress(0));
                fallback.setSoTimeout(120);
                probeSockets.add(fallback);
            }
            // Best-effort passive SSDP multicast listener across active LAN NICs for NOTIFY.
            if (!lanNifs.isEmpty()) {
                MulticastSocket ps = null;
                try {
                    ps = new MulticastSocket(null);
                    ps.setReuseAddress(true);
                    ps.bind(new InetSocketAddress(SSDP_PORT));
                    try {
                        ps.setLoopbackMode(true);
                    } catch (Throwable ignored) {
                    }
                    int joined = 0;
                    for (int ni = 0; ni < lanNifs.size() && ni < 4; ni++) {
                        try {
                            ps.joinGroup(new InetSocketAddress(group, SSDP_PORT), lanNifs.get(ni));
                            joined++;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (joined > 0) {
                        ps.setSoTimeout(50);
                        passiveNotifySocket = ps;
                        ps = null;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (ps != null) {
                        try {
                            ps.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            // Burst 1 immediately across all open LAN sockets
            sendSsdpBurst(probeSockets, targets, group);
            long burst2At = System.currentTimeMillis() + 300L;
            boolean sentBurst2 = false;
            long deadline = System.currentTimeMillis() + clampedTimeout;
            byte[] buf = new byte[4096];
            while (System.currentTimeMillis() < deadline && discoveredLocations.size() < 64) {
                if (!sentBurst2 && System.currentTimeMillis() >= burst2At) {
                    sentBurst2 = true;
                    sendSsdpBurst(probeSockets, targets, group);
                }
                for (DatagramSocket sock : probeSockets) {
                    if (System.currentTimeMillis() >= deadline
                            || discoveredLocations.size() >= 64) {
                        break;
                    }
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        sock.receive(pkt);
                        collectSsdpPacketLocations(
                                new String(
                                        pkt.getData(),
                                        pkt.getOffset(),
                                        pkt.getLength(),
                                        StandardCharsets.UTF_8),
                                discoveredLocations);
                    } catch (SocketTimeoutException ignored) {
                    } catch (Throwable ignored) {
                    }
                }
                if (passiveNotifySocket != null
                        && System.currentTimeMillis() < deadline
                        && discoveredLocations.size() < 64) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        passiveNotifySocket.receive(pkt);
                        collectSsdpPacketLocations(
                                new String(
                                        pkt.getData(),
                                        pkt.getOffset(),
                                        pkt.getLength(),
                                        StandardCharsets.UTF_8),
                                discoveredLocations);
                    } catch (SocketTimeoutException ignored) {
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            for (DatagramSocket sock : probeSockets) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
            if (passiveNotifySocket != null) {
                try {
                    passiveNotifySocket.close();
                } catch (Throwable ignored) {
                }
            }
            if (mcastLock != null) {
                try {
                    if (mcastLock.isHeld()) mcastLock.release();
                } catch (Throwable ignored) {
                }
            }
        }

        List<String> locations = new ArrayList<>(discoveredLocations);
        List<Device> devices = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        String cleanExclude =
                excludeUuid == null
                        ? ""
                        : CastService.normalizeUuid(excludeUuid).toLowerCase(Locale.ROOT);
        if (!locations.isEmpty()) {
            int threads = Math.min(6, locations.size());
            ExecutorService fetchPool =
                    Executors.newFixedThreadPool(
                            threads,
                            r -> {
                                Thread t = new Thread(r, "dlna-desc-fetch");
                                t.setDaemon(true);
                                return t;
                            });
            try {
                List<Future<Device>> futures = new ArrayList<>(locations.size());
                for (final String loc : locations) {
                    futures.add(
                            fetchPool.submit(
                                    new Callable<Device>() {
                                        @Override
                                        public Device call() {
                                            String xml = fetchSmallXml(loc, 2000);
                                            if (xml == null || xml.isEmpty()) return null;
                                            return parseDeviceDescriptionXml(loc, xml);
                                        }
                                    }));
                }
                long fetchDeadline = System.currentTimeMillis() + 3600L;
                for (Future<Device> fut : futures) {
                    try {
                        long remaining = fetchDeadline - System.currentTimeMillis();
                        if (remaining <= 0L) break;
                        Device dev = fut.get(remaining, TimeUnit.MILLISECONDS);
                        if (dev == null) continue;
                        String normUdn =
                                dev.udn.isEmpty()
                                        ? ""
                                        : CastService.normalizeUuid(dev.udn)
                                                .toLowerCase(Locale.ROOT);
                        if (!cleanExclude.isEmpty() && cleanExclude.equals(normUdn)) {
                            // Do not show this device's own local receiver in its outbound picker
                            continue;
                        }
                        String dedupKey = !normUdn.isEmpty() ? normUdn : dev.avTransportControlUrl;
                        if (seenKeys.add(dedupKey)) {
                            devices.add(dev);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } finally {
                fetchPool.shutdownNow();
            }
        }
        Collections.sort(devices, (x, y) -> x.friendlyName.compareToIgnoreCase(y.friendlyName));
        return devices;
    }

    private static void collectSsdpPacketLocations(String packet, Set<String> out) {
        if (packet == null || packet.isEmpty() || out == null) return;
        // Ignore our own echoed M-SEARCH discovery probes
        if (packet.regionMatches(true, 0, "M-SEARCH ", 0, 9)) return;
        List<String> locs = parseSsdpLocations(Collections.singletonList(packet));
        for (String loc : locs) {
            if (out.size() >= 64) break;
            out.add(loc);
        }
    }

    private static void sendSsdpBurst(
            List<DatagramSocket> sockets, String[] targets, InetAddress group) {
        for (DatagramSocket sock : sockets) {
            for (String st : targets) {
                try {
                    byte[] bytes = buildSsdpSearchBytes(st);
                    sock.send(new DatagramPacket(bytes, bytes.length, group, SSDP_PORT));
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static InetAddress firstSiteLocalIpv4(NetworkInterface nif) {
        if (nif == null) return null;
        try {
            for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                if (isPrivateLanIpv4Address(addr)) {
                    return addr;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String fetchSmallXml(String urlStr, int timeoutMs) {
        String current = urlStr;
        String initialHost = "";
        for (int hop = 0; hop <= 3; hop++) {
            if (!isSafeLanHttpUrl(current)) return null;
            HttpURLConnection conn = null;
            try {
                URL parsed = new URL(current);
                if (hop == 0) {
                    initialHost = parsed.getHost() == null ? "" : parsed.getHost();
                } else if (!initialHost.equalsIgnoreCase(parsed.getHost())) {
                    return null;
                }
                // Always bypass system HTTP proxy / VPN proxy for direct LAN UPnP fetches.
                conn = (HttpURLConnection) parsed.openConnection(Proxy.NO_PROXY);
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "MarcoMovie-DLNA/1.0");
                conn.setRequestProperty("Connection", "close");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    URL nextUrl = new URL(parsed, loc.trim());
                    if (!initialHost.equalsIgnoreCase(nextUrl.getHost())) return null;
                    current = nextUrl.toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (out.size() + n > 256 * 1024) return null;
                        out.write(buf, 0, n);
                    }
                    return new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            } catch (Throwable ignored) {
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    static void castUrl(Device device, String mediaUrl, String title) throws IOException {
        castUrlInternal(device, mediaUrl, title, false);
    }

    static void castUrlForTest(Device device, String mediaUrl, String title) throws IOException {
        castUrlInternal(device, mediaUrl, title, true);
    }

    private static void castUrlInternal(
            Device device, String mediaUrl, String title, boolean allowLoopbackForTest)
            throws IOException {
        if (device == null || device.avTransportControlUrl.isEmpty()) {
            throw new IOException("投屏设备控制地址不可用");
        }
        String valid = CastService.validateCastMediaUrl(mediaUrl);
        if (valid.isEmpty()) {
            throw new IOException("当前视频地址暂不支持局域网设备直接拉流");
        }
        // 1. Best-effort Stop first: many TVs reject SetAVTransportURI with UPnP 701 while
        //    already playing or paused from a previous cast session.
        try {
            Map<String, String> stopArgs = new LinkedHashMap<>();
            stopArgs.put("InstanceID", "0");
            postSoapWithResponse(
                    device.avTransportControlUrl,
                    device.avTransportServiceType,
                    "Stop",
                    stopArgs,
                    2500,
                    allowLoopbackForTest);
        } catch (Throwable ignored) {
        }

        // 2. SetAVTransportURI with DIDL-Lite metadata; fall back to empty metadata if strict
        //    DMR rejects protocolInfo/MIME or XML namespaces (HTTP 500 / UPnP 714 / 402).
        Map<String, String> setArgs = new LinkedHashMap<>();
        setArgs.put("InstanceID", "0");
        setArgs.put("CurrentURI", valid);
        setArgs.put("CurrentURIMetaData", buildDidlMetadata(valid, title));
        try {
            postSoapWithResponse(
                    device.avTransportControlUrl,
                    device.avTransportServiceType,
                    "SetAVTransportURI",
                    setArgs,
                    10_000,
                    allowLoopbackForTest);
        } catch (IOException firstErr) {
            if (!shouldRetryWithEmptyMetadata(firstErr)) {
                throw firstErr;
            }
            Map<String, String> bareArgs = new LinkedHashMap<>();
            bareArgs.put("InstanceID", "0");
            bareArgs.put("CurrentURI", valid);
            bareArgs.put("CurrentURIMetaData", "");
            postSoapWithResponse(
                    device.avTransportControlUrl,
                    device.avTransportServiceType,
                    "SetAVTransportURI",
                    bareArgs,
                    10_000,
                    allowLoopbackForTest);
        }

        // 3. Issue Play, tolerating TVs/boxes that auto-start immediately on SetAVTransportURI
        //    and return UPnP 701 ("Transition not available") or already report PLAYING.
        try {
            Thread.sleep(150L);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        Map<String, String> playArgs = new LinkedHashMap<>();
        playArgs.put("InstanceID", "0");
        playArgs.put("Speed", "1");
        try {
            postSoapWithResponse(
                    device.avTransportControlUrl,
                    device.avTransportServiceType,
                    "Play",
                    playArgs,
                    6000,
                    allowLoopbackForTest);
        } catch (IOException playErr) {
            // Query GetTransportInfo to distinguish TVs that auto-started on SetAVTransportURI
            // (PLAYING/TRANSITIONING) from TVs whose direct-URL load failed
            // (STOPPED/NO_MEDIA_PRESENT).
            String state = queryTransportState(device, allowLoopbackForTest);
            if ("PLAYING".equals(state) || "TRANSITIONING".equals(state)) {
                return;
            }
            if (state.isEmpty() && isAlreadyPlayingPlayFault(playErr)) {
                return;
            }
            throw playErr;
        }
    }

    static boolean shouldAutoFallbackToRelay(Throwable err) {
        if (err == null) return false;
        if (err instanceof SoapFaultException) return true;
        if (err instanceof ConnectException
                || err instanceof NoRouteToHostException
                || err instanceof UnknownHostException) {
            return false;
        }
        if (err instanceof SocketTimeoutException) {
            String msg = err.getMessage() == null ? "" : err.getMessage().toLowerCase(Locale.ROOT);
            // If TCP connect itself timed out, the TV is offline/firewalled; relaying won't help.
            if (msg.contains("connect") || msg.contains("failed to connect")) return false;
        }
        return err instanceof IOException;
    }

    private static String queryTransportState(Device device, boolean allowLoopbackForTest) {
        if (device == null || device.avTransportControlUrl.isEmpty()) return "";
        try {
            Map<String, String> args = new LinkedHashMap<>();
            args.put("InstanceID", "0");
            String resp =
                    postSoapWithResponse(
                            device.avTransportControlUrl,
                            device.avTransportServiceType,
                            "GetTransportInfo",
                            args,
                            2500,
                            allowLoopbackForTest);
            return extractTransportStateFromXml(resp);
        } catch (Throwable ignored) {
            return "";
        }
    }

    static void sendTransportAction(Device device, String action, Map<String, String> extraArgs)
            throws IOException {
        if (device == null || device.avTransportControlUrl.isEmpty()) {
            throw new IOException("投屏设备未连接");
        }
        Map<String, String> args = new LinkedHashMap<>();
        args.put("InstanceID", "0");
        if (extraArgs != null) args.putAll(extraArgs);
        postSoap(device.avTransportControlUrl, device.avTransportServiceType, action, args);
    }

    static void postSoap(
            String controlUrl, String serviceType, String action, Map<String, String> args)
            throws IOException {
        postSoapWithResponse(controlUrl, serviceType, action, args, 5000, false);
    }

    static String postSoapWithResponse(
            String controlUrl,
            String serviceType,
            String action,
            Map<String, String> args,
            int readTimeoutMs)
            throws IOException {
        return postSoapWithResponse(controlUrl, serviceType, action, args, readTimeoutMs, false);
    }

    private static String postSoapWithResponse(
            String controlUrl,
            String serviceType,
            String action,
            Map<String, String> args,
            int readTimeoutMs,
            boolean allowLoopbackForTest)
            throws IOException {
        if (!isSafeLanHttpUrl(controlUrl)
                && !(allowLoopbackForTest
                        && controlUrl != null
                        && controlUrl.startsWith("http://127.0.0.1:"))) {
            throw new IOException("非局域网投屏控制地址已拦截");
        }
        String safeServiceType = sanitizeServiceType(serviceType);
        String safeAction = action == null ? "" : action.replaceAll("[^A-Za-z0-9_]", "");
        String body = buildSoapEnvelope(safeServiceType, safeAction, args);
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            // Always bypass system/Wi-Fi HTTP proxy for direct LAN SOAP control calls.
            conn = (HttpURLConnection) new URL(controlUrl).openConnection(Proxy.NO_PROXY);
            conn.setRequestMethod("POST");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(Math.max(2000, readTimeoutMs));
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(payload.length);
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            conn.setRequestProperty("SOAPACTION", "\"" + safeServiceType + "#" + safeAction + "\"");
            conn.setRequestProperty("User-Agent", "MarcoMovie-DLNA/1.0");
            conn.setRequestProperty("Connection", "close");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
                out.flush();
            }
            int code = conn.getResponseCode();
            InputStream respStream =
                    (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = "";
            if (respStream != null) {
                try (InputStream in = respStream;
                        ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) != -1 && bos.size() < 65536) {
                        bos.write(buf, 0, n);
                    }
                    respText = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                } catch (Throwable ignored) {
                }
            }
            if (code < 200 || code >= 300) {
                throw parseSoapFault(code, respText);
            }
            return respText;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Pure-JVM helper resolving a castable remote HTTP(S) URL for external LAN DLNA renderers:
     * accepts direct URLs immediately, unwraps local {@link HlsStreamProxy} or {@link
     * MediaDiskCache} loopback URLs back to their upstream HTTP(S) origins, and falls back to the
     * episode's raw HTTP(S) URL when available.
     */
    static String resolveCastableMediaUrl(String playUrl, String fallbackRawUrl) {
        String valid = CastService.validateCastMediaUrl(playUrl);
        if (!valid.isEmpty()) return valid;
        String unwrappedHls = HlsStreamProxy.originalUrlForLocalUrl(playUrl);
        valid = CastService.validateCastMediaUrl(unwrappedHls);
        if (!valid.isEmpty()) return valid;
        String unwrappedCache = MediaDiskCache.originalUrlForLocalUrl(playUrl);
        valid = CastService.validateCastMediaUrl(unwrappedCache);
        if (!valid.isEmpty()) return valid;
        return CastService.validateCastMediaUrl(fallbackRawUrl);
    }

    static final class CastTarget {
        final String url;
        final boolean relayed;
        final String errorMessage;

        CastTarget(String url, boolean relayed, String errorMessage) {
            this.url = url == null ? "" : url;
            this.relayed = relayed;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }
    }

    /** Returns the device's primary LAN IPv4 address (preferring Wi-Fi / Ethernet). */
    static String findLocalLanIpv4() {
        return findLocalLanIpv4ForTarget("");
    }

    /**
     * Picks the best local LAN IPv4 address to advertise to a target TV: prefers an interface
     * whose IPv4 subnet matches {@code targetHostIp} (handling dual-NIC Wi-Fi + Hotspot setups),
     * then falls back to the highest-priority RFC 1918 / RFC 6598 (100.64/10) LAN interface while
     * excluding cellular and VPN interfaces (rmnet, tun, wg, v4-*, dummy).
     */
    static String findLocalLanIpv4ForTarget(String targetHostIp) {
        int[] targetOctets = parseIpv4Literal(targetHostIp == null ? "" : targetHostIp.trim());
        int targetInt =
                targetOctets == null
                        ? 0
                        : ((targetOctets[0] << 24)
                                | (targetOctets[1] << 16)
                                | (targetOctets[2] << 8)
                                | targetOctets[3]);
        String bestIp = "";
        int bestScore = 0;
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (isExcludedNonLanInterfaceName(name)) continue;
                int baseScore =
                        (name.startsWith("wlan") || name.startsWith("eth"))
                                ? 3
                                : ((name.startsWith("swlan")
                                                || name.startsWith("ap")
                                                || name.startsWith("en"))
                                        ? 2
                                        : 1);
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia == null) continue;
                    InetAddress addr = ia.getAddress();
                    if (!isPrivateLanIpv4Address(addr)) continue;
                    String ip = addr.getHostAddress();
                    if (targetOctets != null) {
                        byte[] raw = addr.getAddress();
                        int localInt =
                                ((raw[0] & 0xff) << 24)
                                        | ((raw[1] & 0xff) << 16)
                                        | ((raw[2] & 0xff) << 8)
                                        | (raw[3] & 0xff);
                        int prefix = ia.getNetworkPrefixLength();
                        if (prefix >= 8 && prefix <= 30) {
                            int mask = 0xffffffff << (32 - prefix);
                            if ((localInt & mask) == (targetInt & mask)) {
                                return ip;
                            }
                        }
                    }
                    if (baseScore > bestScore) {
                        bestScore = baseScore;
                        bestIp = ip;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return bestIp;
    }

    static boolean isExcludedNonLanInterfaceName(String lowerName) {
        if (lowerName == null || lowerName.isEmpty()) return true;
        return lowerName.startsWith("rmnet")
                || lowerName.startsWith("r_rmnet")
                || lowerName.startsWith("ccmni")
                || lowerName.startsWith("tun")
                || lowerName.startsWith("utun")
                || lowerName.startsWith("ppp")
                || lowerName.startsWith("wg")
                || lowerName.startsWith("ipsec")
                || lowerName.startsWith("dummy")
                || lowerName.startsWith("v4-")
                || lowerName.equals("lo");
    }

    static final class CastSourceSpec {
        final String playUrl;
        final String fallbackRawUrl;
        final Map<String, String> headers;
        final String declaredMime;
        final String mediaTitle;

        CastSourceSpec(
                String playUrl,
                String fallbackRawUrl,
                Map<String, String> headers,
                String declaredMime,
                String mediaTitle) {
            this.playUrl = playUrl == null ? "" : playUrl.trim();
            this.fallbackRawUrl = fallbackRawUrl == null ? "" : fallbackRawUrl.trim();
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.declaredMime = declaredMime == null ? "" : declaredMime.trim();
            this.mediaTitle = mediaTitle == null ? "" : mediaTitle.trim();
        }
    }

    static CastTarget prepareCastTarget(
            String playUrl,
            String fallbackRawUrl,
            Map<String, String> headers,
            String declaredMime,
            String lanIp,
            LanCastMediaRelay relayOverride) {
        return prepareCastTarget(
                playUrl, fallbackRawUrl, headers, declaredMime, lanIp, relayOverride, false);
    }

    /**
     * Resolves an outbound DLNA cast target: strips inline headers first, uses a direct public
     * HTTP(S) URL when no custom headers, loopback proxy, or compatibility relay is needed, and
     * otherwise publishes the stream through {@link LanCastMediaRelay} so local proxies ({@code
     * 127.0.0.1}), header-protected sources, legacy-TV HTTPS streams, and local files can all cast
     * to TVs/boxes on the same Wi-Fi.
     */
    static CastTarget prepareCastTarget(
            String playUrl,
            String fallbackRawUrl,
            Map<String, String> headers,
            String declaredMime,
            String lanIp,
            LanCastMediaRelay relayOverride,
            boolean forceRelay) {
        Map<String, String> effectiveHeaders = new LinkedHashMap<>();
        if (headers != null) effectiveHeaders.putAll(headers);

        String strippedPlay =
                playUrl == null
                        ? ""
                        : MediaOptions.stripInlineHeaders(playUrl.trim(), effectiveHeaders);
        Map<String, String> fallbackInlineHeaders = new LinkedHashMap<>();
        String strippedRaw =
                fallbackRawUrl == null
                        ? ""
                        : MediaOptions.stripInlineHeaders(
                                fallbackRawUrl.trim(), fallbackInlineHeaders);
        String normalizedPlay = strippedPlay.isEmpty() ? "" : LocalProxy.rewrite(strippedPlay);
        String normalizedRaw = strippedRaw.isEmpty() ? "" : LocalProxy.rewrite(strippedRaw);
        if (normalizedPlay.isEmpty() && !fallbackInlineHeaders.isEmpty()) {
            Cms.mergeHeaders(effectiveHeaders, fallbackInlineHeaders);
        }

        Map<String, String> hlsHeaders = HlsStreamProxy.headersForLocalUrl(normalizedPlay);
        if (hlsHeaders != null && !hlsHeaders.isEmpty()) {
            for (Map.Entry<String, String> e : hlsHeaders.entrySet()) {
                if (!effectiveHeaders.containsKey(e.getKey())) {
                    effectiveHeaders.put(e.getKey(), e.getValue());
                }
            }
        }
        Map<String, String> diskCacheHeaders = MediaDiskCache.headersForLocalUrl(normalizedPlay);
        if (diskCacheHeaders != null && !diskCacheHeaders.isEmpty()) {
            for (Map.Entry<String, String> e : diskCacheHeaders.entrySet()) {
                if (!effectiveHeaders.containsKey(e.getKey())) {
                    effectiveHeaders.put(e.getKey(), e.getValue());
                }
            }
        }

        String direct = resolveCastableMediaUrl(normalizedPlay, normalizedRaw);
        if (!forceRelay
                && !direct.isEmpty()
                && !LanCastMediaRelay.requiresHeaderRelay(effectiveHeaders)) {
            return new CastTarget(direct, false, "");
        }

        String relayTarget = "";
        if (!normalizedPlay.isEmpty()
                && (Cms.isHttp(normalizedPlay)
                        || LanCastMediaRelay.isLocalFileUrl(normalizedPlay))) {
            relayTarget = normalizedPlay;
        } else if (!normalizedRaw.isEmpty()
                && (Cms.isHttp(normalizedRaw) || LanCastMediaRelay.isLocalFileUrl(normalizedRaw))) {
            relayTarget = normalizedRaw;
        } else if (!direct.isEmpty()) {
            relayTarget = direct;
        }

        if (relayTarget.isEmpty()) {
            return new CastTarget("", false, "当前播放流暂不支持投屏");
        }
        String cleanLanIp = lanIp == null ? "" : lanIp.trim();
        if (cleanLanIp.isEmpty()
                || "127.0.0.1".equals(cleanLanIp)
                || "localhost".equalsIgnoreCase(cleanLanIp)) {
            return new CastTarget("", false, "未检测到局域网 Wi-Fi，请连接与电视同一 Wi-Fi 后再投屏");
        }
        try {
            LanCastMediaRelay relay =
                    relayOverride != null ? relayOverride : LanCastMediaRelay.shared();
            String relayedUrl =
                    relay.publish(cleanLanIp, relayTarget, effectiveHeaders, declaredMime);
            return new CastTarget(relayedUrl, true, "");
        } catch (Throwable err) {
            return new CastTarget(
                    "",
                    false,
                    "启动局域网投屏中继失败：" + (err.getMessage() == null ? "未知错误" : err.getMessage()));
        }
    }

    static void showCastDevicePicker(
            final MainActivity a, final CastSourceSpec spec, final Runnable onCastStarted) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间已隔离局域网投屏，退出后即可使用");
            return;
        }
        if (spec == null) {
            showCastDevicePicker(a, "", "", onCastStarted);
            return;
        }
        if (!a.isTvDevice()) {
            showMobileCastDevicePicker(a, "", spec.mediaTitle, spec, onCastStarted);
            return;
        }
        a.worker.execute(
                () -> {
                    final CastTarget target =
                            prepareCastTarget(
                                    spec.playUrl,
                                    spec.fallbackRawUrl,
                                    spec.headers,
                                    spec.declaredMime,
                                    findLocalLanIpv4(),
                                    null,
                                    false);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()) return;
                                if (target.url.isEmpty()) {
                                    a.toast(target.errorMessage);
                                    return;
                                }
                                showCastDevicePicker(a, target.url, spec.mediaTitle, onCastStarted);
                            });
                });
    }

    /**
     * Opens an iQIYI/Youku/Tencent-style selectable DLNA cast device picker dialog during playback
     * or from the Cast hub. Uses a Day/Night {@link MobileBottomSheet} on phones/tablets.
     */
    static void showCastDevicePicker(
            final MainActivity a,
            final String mediaUrl,
            final String mediaTitle,
            final Runnable onCastStarted) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间已隔离局域网投屏，退出后即可使用");
            return;
        }
        if (!a.isTvDevice()) {
            showMobileCastDevicePicker(a, mediaUrl, mediaTitle, null, onCastStarted);
            return;
        }
        final LinearLayout box = a.vertical();
        box.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final TextView status = a.text("正在搜索同一局域网内可投屏设备（电视 / 投影仪 / 盒子）…", 13.5f, 0xff9ec5ff);
        status.setLineSpacing(a.dp(3), 1f);
        box.addView(status, new LinearLayout.LayoutParams(-1, -2));
        a.gap(box, 10);

        final LinearLayout listHost = a.vertical();
        box.addView(listHost, new LinearLayout.LayoutParams(-1, -2));

        final AppDialog[] dlgRef = new AppDialog[1];
        final Runnable[] scanRef = new Runnable[1];
        final AtomicInteger scanGen = new AtomicInteger(0);
        final AtomicBoolean castInFlight = new AtomicBoolean(false);
        final AtomicBoolean pickerClosed = new AtomicBoolean(false);
        final Button rescanBtn =
                a.button(
                        "重新搜索设备",
                        "dlna-rescan",
                        () -> {
                            if (castInFlight.get()) return;
                            if (scanRef[0] != null) scanRef[0].run();
                        });
        LinearLayout.LayoutParams rescanLp = new LinearLayout.LayoutParams(-2, a.dp(40));
        rescanLp.topMargin = a.dp(8);
        box.addView(rescanBtn, rescanLp);
        final String selfUuid =
                a.castService != null
                        ? a.castService.deviceUuid
                        : a.prefs.getString(Prefs.CAST_DEVICE_UUID, "");

        scanRef[0] =
                () -> {
                    if (castInFlight.get() || pickerClosed.get()) return;
                    final int myGen = scanGen.incrementAndGet();
                    status.setText("正在搜索局域网内的可投屏设备…");
                    status.setTextColor(0xff9ec5ff);
                    listHost.removeAllViews();
                    a.worker.execute(
                            () -> {
                                final List<Device> found = discoverDevices(a, 2800, selfUuid);
                                a.ui.post(
                                        () -> {
                                            if (myGen != scanGen.get()
                                                    || pickerClosed.get()
                                                    || castInFlight.get()
                                                    || a.isFinishing()
                                                    || a.isDestroyed()
                                                    || dlgRef[0] == null
                                                    || !dlgRef[0].isShowing()) {
                                                return;
                                            }
                                            listHost.removeAllViews();
                                            if (found.isEmpty()) {
                                                status.setText(
                                                        "未发现其他局域网 DLNA 投屏设备。\n请确认目标电视 / 投影仪与本机在同一 Wi-Fi 并已开启投屏接收，然后点击「重新搜索」。");
                                                status.setTextColor(0xffffc46b);
                                                return;
                                            }
                                            status.setText(
                                                    "找到 " + found.size() + " 台可投屏设备，点击即可投屏播放：");
                                            status.setTextColor(0xff7ee7c6);
                                            for (int i = 0; i < found.size(); i++) {
                                                final Device dev = found.get(i);
                                                String label =
                                                        dev.friendlyName
                                                                + (dev.hostIp.isEmpty()
                                                                        ? ""
                                                                        : "   ("
                                                                                + dev.hostIp
                                                                                + ")");
                                                Runnable onPickDevice =
                                                        () -> {
                                                            if (mediaUrl == null
                                                                    || mediaUrl.trim().isEmpty()) {
                                                                a.toast(
                                                                        "已选中投屏设备："
                                                                                + dev.friendlyName
                                                                                + "，播放影片时点「投屏」即可直接推送");
                                                                if (dlgRef[0] != null) {
                                                                    dlgRef[0].dismiss();
                                                                }
                                                                return;
                                                            }
                                                            if (!castInFlight.compareAndSet(
                                                                    false, true)) {
                                                                return;
                                                            }
                                                            status.setText(
                                                                    "正在向「"
                                                                            + dev.friendlyName
                                                                            + "」发起投屏…");
                                                            status.setTextColor(0xff9ec5ff);
                                                            a.worker.execute(
                                                                    () -> {
                                                                        try {
                                                                            castUrl(
                                                                                    dev,
                                                                                    mediaUrl,
                                                                                    mediaTitle);
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        castInFlight
                                                                                                .set(
                                                                                                        false);
                                                                                        if (pickerClosed
                                                                                                        .get()
                                                                                                || a
                                                                                                        .isFinishing()
                                                                                                || a
                                                                                                        .isDestroyed()
                                                                                                || a.privateMode) {
                                                                                            return;
                                                                                        }
                                                                                        if (dlgRef[
                                                                                                        0]
                                                                                                != null) {
                                                                                            dlgRef[
                                                                                                    0]
                                                                                                    .dismiss();
                                                                                        }
                                                                                        if (onCastStarted
                                                                                                != null) {
                                                                                            onCastStarted
                                                                                                    .run();
                                                                                        }
                                                                                        showActiveRemoteDialog(
                                                                                                a,
                                                                                                dev,
                                                                                                mediaUrl,
                                                                                                mediaTitle);
                                                                                    });
                                                                        } catch (Throwable err) {
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        castInFlight
                                                                                                .set(
                                                                                                        false);
                                                                                        if (pickerClosed
                                                                                                        .get()
                                                                                                || a
                                                                                                        .isFinishing()
                                                                                                || a
                                                                                                        .isDestroyed()) {
                                                                                            return;
                                                                                        }
                                                                                        status
                                                                                                .setText(
                                                                                                        "投屏失败："
                                                                                                                + (err
                                                                                                                                        .getMessage()
                                                                                                                                != null
                                                                                                                        ? err
                                                                                                                                .getMessage()
                                                                                                                        : "设备无响应"));
                                                                                        status
                                                                                                .setTextColor(
                                                                                                        0xffff8b7b);
                                                                                    });
                                                                        }
                                                                    });
                                                        };
                                                LinearLayout devRow = a.row();
                                                devRow.setTag("dlna-target:" + i);
                                                devRow.setGravity(
                                                        Gravity.START | Gravity.CENTER_VERTICAL);
                                                devRow.setPadding(
                                                        a.dp(14), a.dp(11), a.dp(14), a.dp(11));
                                                devRow.setBackground(a.bg(0xff1e2430, 12));
                                                MobileIcons.IconView castIc =
                                                        MobileIcons.create(
                                                                a,
                                                                MobileIcons.IC_CAST,
                                                                18f,
                                                                0xff7ee7c6);
                                                LinearLayout.LayoutParams ilp =
                                                        new LinearLayout.LayoutParams(
                                                                a.dp(18), a.dp(18));
                                                ilp.rightMargin = a.dp(10);
                                                devRow.addView(castIc, ilp);
                                                TextView nameTv =
                                                        a.text(label, 14f, MainActivity.WHITE);
                                                nameTv.setSingleLine(true);
                                                nameTv.setEllipsize(
                                                        android.text.TextUtils.TruncateAt.END);
                                                devRow.addView(
                                                        nameTv,
                                                        new LinearLayout.LayoutParams(0, -2, 1f));
                                                MobileDetailScreen.bindTouchFeedback(devRow);
                                                devRow.setOnClickListener(v -> onPickDevice.run());
                                                LinearLayout.LayoutParams lp =
                                                        new LinearLayout.LayoutParams(-1, -2);
                                                lp.bottomMargin = a.dp(8);
                                                listHost.addView(devRow, lp);
                                            }
                                            if (listHost.getChildCount() > 0) {
                                                listHost.getChildAt(0).requestFocus();
                                            }
                                        });
                            });
                };

        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("选择投屏设备")
                        .setWide(true)
                        .setView(box)
                        .setNegativeButton("关闭", null);
        AppDialog dlg = b.create();
        dlgRef[0] = dlg;
        dlg.setOnDismissListener(d -> pickerClosed.set(true));
        dlg.show();
        scanRef[0].run();
    }

    private static void showActiveRemoteDialog(
            final MainActivity a,
            final Device dev,
            final String mediaUrl,
            final String mediaTitle) {
        if (a == null || a.isFinishing()) return;
        LinearLayout panel = a.vertical();
        panel.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        TextView head =
                a.text("正在投屏至：" + dev.friendlyName + " (" + dev.hostIp + ")", 15, 0xff7ee7c6);
        head.setTypeface(null, Typeface.BOLD);
        panel.addView(head);
        if (mediaTitle != null && !mediaTitle.trim().isEmpty()) {
            a.gap(panel, 4);
            panel.addView(a.text("当前影片：" + mediaTitle.trim(), 13, 0xffd0d7e6));
        }
        a.gap(panel, 12);

        final TextView feedback = a.text("已连接，可使用遥控器控制播放状态", 12.5f, MainActivity.MUTED);
        panel.addView(feedback);
        a.gap(panel, 12);

        LinearLayout row = a.row();
        final AppDialog[] remoteRef = new AppDialog[1];
        Runnable sendPause =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        sendTransportAction(dev, "Pause", null);
                                        a.ui.post(() -> feedback.setText("已发送：暂停播放"));
                                    } catch (Throwable e) {
                                        a.ui.post(() -> feedback.setText("暂停指令发送失败"));
                                    }
                                });
        Runnable sendPlay =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        Map<String, String> args = new LinkedHashMap<>();
                                        args.put("Speed", "1");
                                        sendTransportAction(dev, "Play", args);
                                        a.ui.post(() -> feedback.setText("已发送：继续播放"));
                                    } catch (Throwable e) {
                                        a.ui.post(() -> feedback.setText("继续播放指令发送失败"));
                                    }
                                });
        Runnable sendStop =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        sendTransportAction(dev, "Stop", null);
                                    } catch (Throwable ignored) {
                                    }
                                    final String stoppedCloudLease =
                                            LanCastMediaRelay.activeCloudLeaseId();
                                    LanCastMediaRelay.revokeActive();
                                    a.ui.post(
                                            () -> {
                                                cleanupOrphanedLeasesAfterCastStop(
                                                        a, stoppedCloudLease);
                                                a.toast("已退出投屏");
                                                if (remoteRef[0] != null) remoteRef[0].dismiss();
                                            });
                                });

        Button pauseBtn = a.button("暂停", "dlna-remote-pause", sendPause);
        Button playBtn = a.button("继续播放", "dlna-remote-play", sendPlay);
        Button switchBtn =
                a.button(
                        "切换设备",
                        "dlna-remote-switch",
                        () -> {
                            if (remoteRef[0] != null) remoteRef[0].dismiss();
                            showCastDevicePicker(a, mediaUrl, mediaTitle, null);
                        });
        Button stopBtn = a.button("退出投屏", "dlna-remote-stop", sendStop);
        Button[] btns = {pauseBtn, playBtn, switchBtn, stopBtn};
        for (int i = 0; i < btns.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
            if (i > 0) lp.leftMargin = a.dp(8);
            row.addView(btns[i], lp);
        }
        panel.addView(row, new LinearLayout.LayoutParams(-1, -2));

        AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("投屏遥控")
                        .setWide(true)
                        .setView(panel)
                        .setNegativeButton("隐藏面板", null)
                        .create();
        remoteRef[0] = dlg;
        dlg.show();
        pauseBtn.requestFocus();
    }

    private static void showMobileCastDevicePicker(
            final MainActivity a,
            final String mediaUrl,
            final String mediaTitle,
            final CastSourceSpec sourceSpec,
            final Runnable onCastStarted) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final LinearLayout body = a.vertical();
        body.setTag("mobile-dlna-picker");

        if (mediaTitle != null && !mediaTitle.trim().isEmpty()) {
            TextView mediaBanner = a.text("当前播放：" + mediaTitle.trim(), 12.5f, p.textSecondary);
            mediaBanner.setSingleLine(true);
            mediaBanner.setEllipsize(TextUtils.TruncateAt.END);
            mediaBanner.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
            mediaBanner.setBackground(MobileTheme.subtleBg(a, 12));
            LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(-1, -2);
            mbLp.bottomMargin = a.dp(10);
            body.addView(mediaBanner, mbLp);
        }

        final AtomicBoolean forceRelayMode = new AtomicBoolean(false);
        if (sourceSpec != null
                || (mediaUrl != null
                        && !mediaUrl.trim().isEmpty()
                        && !LanCastMediaRelay.isRelayUrl(mediaUrl))) {
            LinearLayout relayRow = a.row();
            relayRow.setTag("dlna-relay-toggle");
            relayRow.setGravity(Gravity.CENTER_VERTICAL);
            relayRow.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
            relayRow.setBackground(MobileTheme.subtleBg(a, 12));
            LinearLayout relayCopy = a.vertical();
            TextView relayTitle = a.text("兼容中继模式", 13f, p.textPrimary);
            relayTitle.setTypeface(null, Typeface.BOLD);
            relayCopy.addView(relayTitle);
            TextView relaySub = a.text("老电视 / HTTPS 黑屏或投屏失败时，改由手机局域网中继推送", 11.5f, p.textTertiary);
            relaySub.setPadding(0, a.dp(2), 0, 0);
            relayCopy.addView(relaySub);
            relayRow.addView(relayCopy, new LinearLayout.LayoutParams(0, -2, 1f));
            final TextView relayBadge = a.text("自动", 11.5f, p.textSecondary);
            relayBadge.setTypeface(null, Typeface.BOLD);
            relayBadge.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
            relayBadge.setBackground(MobileTheme.cardBg(a, 999));
            LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(-2, -2);
            rbLp.leftMargin = a.dp(8);
            relayRow.addView(relayBadge, rbLp);
            MobileMotion.bindPress(relayRow, 0.98f);
            relayRow.setOnClickListener(
                    v -> {
                        boolean next = !forceRelayMode.get();
                        forceRelayMode.set(next);
                        relayBadge.setText(next ? "已开启" : "自动");
                        relayBadge.setTextColor(next ? p.accent : p.textSecondary);
                        relayBadge.setBackground(
                                next
                                        ? a.bg(
                                                MobileTheme.withAlpha(
                                                        p.accent, p.isDark ? 0x33 : 0x1E),
                                                999)
                                        : MobileTheme.cardBg(a, 999));
                    });
            LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(-1, -2);
            rrLp.bottomMargin = a.dp(10);
            body.addView(relayRow, rrLp);
        }

        LinearLayout statusBar = a.row();
        statusBar.setGravity(Gravity.CENTER_VERTICAL);
        statusBar.setPadding(a.dp(2), 0, a.dp(2), a.dp(10));

        final BrandLogoLoaderView spinner = new BrandLogoLoaderView(a);
        spinner.setReducedMotion(MobileMotion.isReduced(a));
        spinner.setActive(true);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
        spLp.rightMargin = a.dp(8);
        statusBar.addView(spinner, spLp);

        final TextView status = a.text("正在搜索同一局域网内的电视 / 盒子 / 投影仪…", 13f, p.textSecondary);
        status.setLineSpacing(a.dp(2), 1f);
        statusBar.addView(status, new LinearLayout.LayoutParams(0, -2, 1f));

        final Runnable[] scanRef = new Runnable[1];
        final AtomicInteger scanGen = new AtomicInteger(0);
        final AtomicBoolean castInFlight = new AtomicBoolean(false);
        final AtomicBoolean pickerClosed = new AtomicBoolean(false);
        LinearLayout rescanPill = a.row();
        rescanPill.setTag("dlna-rescan");
        rescanPill.setGravity(Gravity.CENTER_VERTICAL);
        rescanPill.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
        rescanPill.setBackground(MobileTheme.subtleBg(a, 999));
        MobileIcons.IconView refreshIc =
                MobileIcons.create(a, MobileIcons.IC_REFRESH, 13f, p.accent);
        LinearLayout.LayoutParams riLp = new LinearLayout.LayoutParams(a.dp(13), a.dp(13));
        riLp.rightMargin = a.dp(4);
        rescanPill.addView(refreshIc, riLp);
        TextView refreshTxt = a.text("重新搜索", 12f, p.accent);
        refreshTxt.setTypeface(null, Typeface.BOLD);
        rescanPill.addView(refreshTxt);
        MobileMotion.bindPress(rescanPill, 0.94f);
        rescanPill.setOnClickListener(
                v -> {
                    if (castInFlight.get()) return;
                    if (scanRef[0] != null) scanRef[0].run();
                });
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(-2, -2);
        rpLp.leftMargin = a.dp(8);
        statusBar.addView(rescanPill, rpLp);
        body.addView(statusBar, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout listHost = a.vertical();
        body.addView(listHost, new LinearLayout.LayoutParams(-1, -2));

        final Dialog[] dlgRef = new Dialog[1];
        final String selfUuid =
                a.castService != null
                        ? a.castService.deviceUuid
                        : a.prefs.getString(Prefs.CAST_DEVICE_UUID, "");

        scanRef[0] =
                () -> {
                    if (castInFlight.get() || pickerClosed.get()) return;
                    final int myGen = scanGen.incrementAndGet();
                    spinner.setVisibility(View.VISIBLE);
                    spinner.setActive(true);
                    status.setText("正在搜索同一局域网内的可投屏设备…");
                    status.setTextColor(p.textSecondary);
                    listHost.removeAllViews();
                    a.worker.execute(
                            () -> {
                                final List<Device> found = discoverDevices(a, 2800, selfUuid);
                                a.ui.post(
                                        () -> {
                                            if (myGen != scanGen.get()
                                                    || pickerClosed.get()
                                                    || castInFlight.get()
                                                    || a.isFinishing()
                                                    || a.isDestroyed()
                                                    || dlgRef[0] == null
                                                    || !dlgRef[0].isShowing()) {
                                                return;
                                            }
                                            spinner.setActive(false);
                                            spinner.setVisibility(View.GONE);
                                            listHost.removeAllViews();
                                            if (found.isEmpty()) {
                                                status.setText("未发现同一局域网内的 DLNA 投屏设备");
                                                status.setTextColor(p.warning);
                                                TextView hint =
                                                        a.text(
                                                                "请确认目标电视 / 盒子 / 投影仪与本机连接同一 Wi-Fi，并已开启无线投屏或 DLNA 接收功能，然后点击右上角「重新搜索」。",
                                                                12.5f,
                                                                p.textTertiary);
                                                hint.setLineSpacing(a.dp(3), 1f);
                                                hint.setPadding(
                                                        a.dp(14), a.dp(12), a.dp(14), a.dp(12));
                                                hint.setBackground(MobileTheme.subtleBg(a, 14));
                                                listHost.addView(
                                                        hint,
                                                        new LinearLayout.LayoutParams(-1, -2));
                                                return;
                                            }
                                            status.setText("发现 " + found.size() + " 台设备，轻触立即投屏");
                                            status.setTextColor(p.success);
                                            for (int i = 0; i < found.size(); i++) {
                                                final Device dev = found.get(i);
                                                LinearLayout row = a.row();
                                                row.setTag("dlna-target:" + i);
                                                row.setGravity(Gravity.CENTER_VERTICAL);
                                                row.setPadding(
                                                        a.dp(12), a.dp(11), a.dp(12), a.dp(11));
                                                row.setBackground(MobileTheme.cardBg(a, 14));

                                                FrameLayout icBadge = new FrameLayout(a);
                                                icBadge.setBackground(
                                                        a.bg(
                                                                MobileTheme.withAlpha(
                                                                        p.accent,
                                                                        p.isDark ? 0x2E : 0x1A),
                                                                10));
                                                MobileIcons.IconView castIc =
                                                        MobileIcons.create(
                                                                a,
                                                                MobileIcons.IC_CAST,
                                                                17f,
                                                                p.accent);
                                                icBadge.addView(
                                                        castIc,
                                                        new FrameLayout.LayoutParams(
                                                                a.dp(17),
                                                                a.dp(17),
                                                                Gravity.CENTER));
                                                LinearLayout.LayoutParams icLp =
                                                        new LinearLayout.LayoutParams(
                                                                a.dp(36), a.dp(36));
                                                icLp.rightMargin = a.dp(12);
                                                row.addView(icBadge, icLp);

                                                LinearLayout copy = a.vertical();
                                                TextView nameTv =
                                                        a.text(
                                                                dev.friendlyName,
                                                                14.5f,
                                                                p.textPrimary);
                                                nameTv.setTypeface(null, Typeface.BOLD);
                                                nameTv.setSingleLine(true);
                                                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                                                copy.addView(nameTv);
                                                if (!dev.hostIp.isEmpty()) {
                                                    TextView ipTv =
                                                            a.text(
                                                                    dev.hostIp,
                                                                    11.5f,
                                                                    p.textTertiary);
                                                    ipTv.setPadding(0, a.dp(2), 0, 0);
                                                    copy.addView(ipTv);
                                                }
                                                row.addView(
                                                        copy,
                                                        new LinearLayout.LayoutParams(0, -2, 1f));

                                                MobileIcons.IconView chev =
                                                        MobileIcons.create(
                                                                a,
                                                                MobileIcons.IC_CHEVRON_RIGHT,
                                                                14f,
                                                                p.textTertiary);
                                                row.addView(
                                                        chev,
                                                        new LinearLayout.LayoutParams(
                                                                a.dp(14), a.dp(14)));

                                                MobileMotion.bindPress(row, 0.97f);
                                                row.setOnClickListener(
                                                        v -> {
                                                            boolean hasMedia =
                                                                    sourceSpec != null
                                                                            || (mediaUrl != null
                                                                                    && !mediaUrl.trim()
                                                                                            .isEmpty());
                                                            if (!hasMedia) {
                                                                a.toast(
                                                                        "已选中设备："
                                                                                + dev.friendlyName
                                                                                + "，播放影片时点「投屏」即可推送");
                                                                if (dlgRef[0] != null) {
                                                                    dlgRef[0].dismiss();
                                                                }
                                                                return;
                                                            }
                                                            if (!castInFlight.compareAndSet(
                                                                    false, true)) {
                                                                return;
                                                            }
                                                            final boolean wantRelay =
                                                                    forceRelayMode.get();
                                                            spinner.setVisibility(View.VISIBLE);
                                                            spinner.setActive(true);
                                                            status.setText(
                                                                    "正在向「"
                                                                            + dev.friendlyName
                                                                            + "」发起投屏…");
                                                            status.setTextColor(p.accent);
                                                            a.worker.execute(
                                                                    () -> {
                                                                        boolean publishedNewRelay =
                                                                                false;
                                                                        try {
                                                                            String lanIp =
                                                                                    findLocalLanIpv4ForTarget(
                                                                                            dev.hostIp);
                                                                            CastTarget
                                                                                    resolvedTarget;
                                                                            if (sourceSpec
                                                                                    != null) {
                                                                                resolvedTarget =
                                                                                        prepareCastTarget(
                                                                                                sourceSpec
                                                                                                        .playUrl,
                                                                                                sourceSpec
                                                                                                        .fallbackRawUrl,
                                                                                                sourceSpec
                                                                                                        .headers,
                                                                                                sourceSpec
                                                                                                        .declaredMime,
                                                                                                lanIp,
                                                                                                null,
                                                                                                wantRelay);
                                                                                publishedNewRelay =
                                                                                        resolvedTarget
                                                                                                .relayed;
                                                                            } else if (wantRelay
                                                                                    && !LanCastMediaRelay
                                                                                            .isRelayUrl(
                                                                                                    mediaUrl)) {
                                                                                resolvedTarget =
                                                                                        prepareCastTarget(
                                                                                                mediaUrl,
                                                                                                "",
                                                                                                Collections
                                                                                                        .emptyMap(),
                                                                                                "",
                                                                                                lanIp,
                                                                                                null,
                                                                                                true);
                                                                                publishedNewRelay =
                                                                                        resolvedTarget
                                                                                                .relayed;
                                                                            } else {
                                                                                resolvedTarget =
                                                                                        new CastTarget(
                                                                                                mediaUrl,
                                                                                                LanCastMediaRelay
                                                                                                        .isRelayUrl(
                                                                                                                mediaUrl),
                                                                                                "");
                                                                            }
                                                                            if (resolvedTarget.url
                                                                                    .isEmpty()) {
                                                                                throw new IOException(
                                                                                        resolvedTarget
                                                                                                        .errorMessage
                                                                                                        .isEmpty()
                                                                                                ? "当前播放流暂不支持投屏"
                                                                                                : resolvedTarget
                                                                                                        .errorMessage);
                                                                            }
                                                                            String castFinalUrl =
                                                                                    resolvedTarget
                                                                                            .url;
                                                                            try {
                                                                                castUrl(
                                                                                        dev,
                                                                                        castFinalUrl,
                                                                                        mediaTitle);
                                                                            } catch (
                                                                                    IOException
                                                                                            directErr) {
                                                                                // Automatic
                                                                                // fallback: only
                                                                                // when TV was
                                                                                // reachable and
                                                                                // rejected direct
                                                                                // remote URL (not
                                                                                // offline/unreachable).
                                                                                if (!resolvedTarget
                                                                                                .relayed
                                                                                        && !lanIp
                                                                                                .isEmpty()
                                                                                        && shouldAutoFallbackToRelay(
                                                                                                directErr)) {
                                                                                    CastTarget
                                                                                            relayedFallback =
                                                                                                    sourceSpec
                                                                                                                    != null
                                                                                                            ? prepareCastTarget(
                                                                                                                    sourceSpec
                                                                                                                            .playUrl,
                                                                                                                    sourceSpec
                                                                                                                            .fallbackRawUrl,
                                                                                                                    sourceSpec
                                                                                                                            .headers,
                                                                                                                    sourceSpec
                                                                                                                            .declaredMime,
                                                                                                                    lanIp,
                                                                                                                    null,
                                                                                                                    true)
                                                                                                            : prepareCastTarget(
                                                                                                                    castFinalUrl,
                                                                                                                    "",
                                                                                                                    Collections
                                                                                                                            .emptyMap(),
                                                                                                                    "",
                                                                                                                    lanIp,
                                                                                                                    null,
                                                                                                                    true);
                                                                                    if (!relayedFallback
                                                                                            .url
                                                                                            .isEmpty()) {
                                                                                        publishedNewRelay =
                                                                                                true;
                                                                                        castFinalUrl =
                                                                                                relayedFallback
                                                                                                        .url;
                                                                                        castUrl(
                                                                                                dev,
                                                                                                castFinalUrl,
                                                                                                mediaTitle);
                                                                                    } else {
                                                                                        throw directErr;
                                                                                    }
                                                                                } else {
                                                                                    throw directErr;
                                                                                }
                                                                            }
                                                                            if (pickerClosed.get()
                                                                                    || a.privateMode) {
                                                                                if (publishedNewRelay) {
                                                                                    LanCastMediaRelay
                                                                                            .revokeActive();
                                                                                }
                                                                                castInFlight.set(
                                                                                        false);
                                                                                return;
                                                                            }
                                                                            final String
                                                                                    deliveredUrl =
                                                                                            castFinalUrl;
                                                                            final boolean
                                                                                    didPublishRelay =
                                                                                            publishedNewRelay;
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        castInFlight
                                                                                                .set(
                                                                                                        false);
                                                                                        if (pickerClosed
                                                                                                        .get()
                                                                                                || a
                                                                                                        .isFinishing()
                                                                                                || a
                                                                                                        .isDestroyed()
                                                                                                || a.privateMode) {
                                                                                            if (didPublishRelay) {
                                                                                                LanCastMediaRelay
                                                                                                        .revokeActive();
                                                                                            }
                                                                                            return;
                                                                                        }
                                                                                        if (dlgRef[
                                                                                                        0]
                                                                                                != null) {
                                                                                            dlgRef[
                                                                                                    0]
                                                                                                    .dismiss();
                                                                                        }
                                                                                        if (onCastStarted
                                                                                                != null) {
                                                                                            onCastStarted
                                                                                                    .run();
                                                                                        }
                                                                                        showMobileActiveRemoteSheet(
                                                                                                a,
                                                                                                dev,
                                                                                                deliveredUrl,
                                                                                                mediaTitle,
                                                                                                sourceSpec);
                                                                                    });
                                                                        } catch (Throwable err) {
                                                                            if (publishedNewRelay) {
                                                                                LanCastMediaRelay
                                                                                        .revokeActive();
                                                                            }
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        castInFlight
                                                                                                .set(
                                                                                                        false);
                                                                                        if (pickerClosed
                                                                                                        .get()
                                                                                                || a
                                                                                                        .isFinishing()
                                                                                                || a
                                                                                                        .isDestroyed()) {
                                                                                            return;
                                                                                        }
                                                                                        spinner
                                                                                                .setActive(
                                                                                                        false);
                                                                                        spinner
                                                                                                .setVisibility(
                                                                                                        View
                                                                                                                .GONE);
                                                                                        status
                                                                                                .setText(
                                                                                                        "投屏失败："
                                                                                                                + (err
                                                                                                                                        .getMessage()
                                                                                                                                != null
                                                                                                                        ? err
                                                                                                                                .getMessage()
                                                                                                                        : "设备无响应"));
                                                                                        status
                                                                                                .setTextColor(
                                                                                                        p.danger);
                                                                                    });
                                                                        }
                                                                    });
                                                        });
                                                LinearLayout.LayoutParams rLp =
                                                        new LinearLayout.LayoutParams(-1, -2);
                                                rLp.bottomMargin = a.dp(8);
                                                listHost.addView(row, rLp);
                                            }
                                        });
                            });
                };

        dlgRef[0] =
                MobileBottomSheet.show(a, "投屏到设备", "选择同一 Wi-Fi 下的电视或投屏盒子", null, null, body, true);
        if (dlgRef[0] != null) {
            dlgRef[0].setOnDismissListener(d -> pickerClosed.set(true));
        }
        scanRef[0].run();
    }

    private static void showMobileActiveRemoteSheet(
            final MainActivity a,
            final Device dev,
            final String mediaUrl,
            final String mediaTitle,
            final CastSourceSpec sourceSpec) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout body = a.vertical();
        body.setTag("mobile-dlna-remote");

        LinearLayout card = a.vertical();
        card.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        card.setBackground(MobileTheme.cardBg(a, 16));

        LinearLayout headRow = a.row();
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(a);
        dot.setBackground(a.bg(p.success, 999));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(a.dp(8), a.dp(8));
        dLp.rightMargin = a.dp(8);
        headRow.addView(dot, dLp);
        TextView head =
                a.text(
                        dev.friendlyName + (dev.hostIp.isEmpty() ? "" : " · " + dev.hostIp),
                        14.5f,
                        p.textPrimary);
        head.setTypeface(null, Typeface.BOLD);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        headRow.addView(head, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(headRow, new LinearLayout.LayoutParams(-1, -2));

        if (mediaTitle != null && !mediaTitle.trim().isEmpty()) {
            TextView titleTv = a.text("正在投屏：" + mediaTitle.trim(), 12.5f, p.textSecondary);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setPadding(0, a.dp(6), 0, 0);
            card.addView(titleTv);
        }

        final TextView feedback =
                a.text(
                        LanCastMediaRelay.isRelayUrl(mediaUrl)
                                ? "已连接（手机局域网中继投屏中，请保持 App 在前台或后台运行）"
                                : "已连接，可远程控制大屏播放状态",
                        12f,
                        p.textTertiary);
        feedback.setPadding(0, a.dp(4), 0, 0);
        card.addView(feedback);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
        cLp.bottomMargin = a.dp(14);
        body.addView(card, cLp);

        final Dialog[] remoteRef = new Dialog[1];
        LinearLayout btnRow = a.row();
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        Runnable sendPause =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        sendTransportAction(dev, "Pause", null);
                                        a.ui.post(() -> feedback.setText("已发送：暂停播放"));
                                    } catch (Throwable e) {
                                        a.ui.post(() -> feedback.setText("暂停指令发送失败"));
                                    }
                                });
        Runnable sendPlay =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        Map<String, String> args = new LinkedHashMap<>();
                                        args.put("Speed", "1");
                                        sendTransportAction(dev, "Play", args);
                                        a.ui.post(() -> feedback.setText("已发送：继续播放"));
                                    } catch (Throwable e) {
                                        a.ui.post(() -> feedback.setText("继续播放指令发送失败"));
                                    }
                                });
        Runnable sendSwitch =
                () -> {
                    if (remoteRef[0] != null) remoteRef[0].dismiss();
                    if (sourceSpec != null) {
                        showCastDevicePicker(a, sourceSpec, null);
                    } else {
                        showCastDevicePicker(a, mediaUrl, mediaTitle, null);
                    }
                };
        Runnable sendStop =
                () ->
                        a.worker.execute(
                                () -> {
                                    try {
                                        sendTransportAction(dev, "Stop", null);
                                    } catch (Throwable ignored) {
                                    }
                                    final String stoppedCloudLease =
                                            LanCastMediaRelay.activeCloudLeaseId();
                                    LanCastMediaRelay.revokeActive();
                                    a.ui.post(
                                            () -> {
                                                cleanupOrphanedLeasesAfterCastStop(
                                                        a, stoppedCloudLease);
                                                a.toast("已退出投屏");
                                                if (remoteRef[0] != null) remoteRef[0].dismiss();
                                            });
                                });

        int[] icons = {
            MobileIcons.IC_PAUSE,
            MobileIcons.IC_PLAY,
            MobileIcons.IC_SWITCH_SOURCE,
            MobileIcons.IC_CLOSE
        };
        String[] labels = {"暂停", "继续", "换设备", "退出"};
        String[] tags = {
            "dlna-remote-pause", "dlna-remote-play", "dlna-remote-switch", "dlna-remote-stop"
        };
        Runnable[] actions = {sendPause, sendPlay, sendSwitch, sendStop};
        for (int i = 0; i < icons.length; i++) {
            final Runnable act = actions[i];
            boolean danger = i == 3;
            LinearLayout cell = a.vertical();
            cell.setTag(tags[i]);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(a.dp(6), a.dp(12), a.dp(6), a.dp(12));
            cell.setBackground(
                    danger
                            ? a.bg(MobileTheme.withAlpha(p.danger, p.isDark ? 0x2E : 0x18), 14)
                            : MobileTheme.subtleBg(a, 14));
            MobileIcons.IconView ic =
                    MobileIcons.create(a, icons[i], 18f, danger ? p.danger : p.textPrimary);
            cell.addView(ic, new LinearLayout.LayoutParams(a.dp(18), a.dp(18)));
            TextView lbl = a.text(labels[i], 12f, danger ? p.danger : p.textPrimary);
            lbl.setTypeface(null, Typeface.BOLD);
            lbl.setPadding(0, a.dp(6), 0, 0);
            cell.addView(lbl);
            MobileMotion.bindPress(cell, 0.94f);
            cell.setOnClickListener(v -> act.run());
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) cellLp.leftMargin = a.dp(8);
            btnRow.addView(cell, cellLp);
        }
        body.addView(btnRow, new LinearLayout.LayoutParams(-1, -2));

        remoteRef[0] = MobileBottomSheet.show(a, "投屏遥控", null, null, null, body, false);
    }

    private static void cleanupOrphanedLeasesAfterCastStop(
            MainActivity a, String stoppedCloudLease) {
        if (a == null) return;
        try {
            BlurayIsoProxy.releaseInactiveLeases(a);
        } catch (Throwable ignored) {
        }
        if (stoppedCloudLease == null || stoppedCloudLease.trim().isEmpty()) return;
        final String targetLease = stoppedCloudLease.trim();
        try {
            Set<String> activeLocalCloudLeases = new LinkedHashSet<>();
            if (a.activeEpisode != null && a.activeEpisode.media != null) {
                String id = a.activeEpisode.media.optString("_cloudLeaseId", "").trim();
                if (!id.isEmpty()) activeLocalCloudLeases.add(id);
            }
            if (a.inlineReturnLeaseId != null && !a.inlineReturnLeaseId.trim().isEmpty()) {
                activeLocalCloudLeases.add(a.inlineReturnLeaseId.trim());
            }
            if (a.inlinePlayer != null) {
                String inlineCloud = a.inlinePlayer.activeCloudLeaseId();
                if (!inlineCloud.isEmpty()) activeLocalCloudLeases.add(inlineCloud);
            }
            if (a.pendingLiveHandoff != null
                    && a.pendingLiveHandoff.cloudLeaseId != null
                    && !a.pendingLiveHandoff.cloudLeaseId.trim().isEmpty()) {
                activeLocalCloudLeases.add(a.pendingLiveHandoff.cloudLeaseId.trim());
            }
            if (a.fullscreenInlineReturn != null
                    && a.fullscreenInlineReturn.resolved != null
                    && a.fullscreenInlineReturn.resolved.media != null) {
                String id =
                        a.fullscreenInlineReturn
                                .resolved
                                .media
                                .optString("_cloudLeaseId", "")
                                .trim();
                if (!id.isEmpty()) activeLocalCloudLeases.add(id);
            }
            String miniCloud = MobileFloatingMiniPlayer.activeCloudLeaseId(a);
            if (miniCloud != null && !miniCloud.trim().isEmpty()) {
                activeLocalCloudLeases.add(miniCloud.trim());
            }
            if (!activeLocalCloudLeases.contains(targetLease)) {
                a.worker.execute(() -> PersonalNetdiskBrowser.releaseLeaseById(targetLease));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Returns active LAN IPv4 network interfaces ordered with Wi-Fi / Ethernet first, excluding
     * cellular ({@code rmnet*}/{@code ccmni*}) and VPN ({@code tun*}/{@code wg*}/{@code ppp*})
     * interfaces so SSDP M-SEARCH probes never route out of the wrong interface.
     */
    static List<NetworkInterface> activeLanInterfaces() {
        List<NetworkInterface> primary = new ArrayList<>();
        List<NetworkInterface> secondary = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || !nif.supportsMulticast()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (isExcludedNonLanInterfaceName(name)) {
                    continue;
                }
                boolean hasLanIpv4 = false;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (isPrivateLanIpv4Address(addr)) {
                        hasLanIpv4 = true;
                        break;
                    }
                }
                if (!hasLanIpv4) continue;
                if (name.startsWith("wlan") || name.startsWith("eth")) {
                    primary.add(nif);
                } else {
                    secondary.add(nif);
                }
            }
        } catch (Throwable ignored) {
        }
        primary.addAll(secondary);
        return primary;
    }
}
