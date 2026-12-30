package com.cloud.movie;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Finds changed addresses for an already pinned TV. DNS-SD data is untrusted until TLS succeeds. */
final class MobileTvLanDiscovery {
    static final String TYPE = "_marco-tv-remote._tcp.";

    private MobileTvLanDiscovery() {}

    static final class Endpoint {
        final String host;
        final int port;

        Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    static boolean local(InetAddress address) {
        if (address == null
                || address.isLoopbackAddress()
                || address.isAnyLocalAddress()
                || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        return address.isSiteLocalAddress()
                || address.isLinkLocalAddress()
                || (b.length == 16 && (b[0] & 0xfe) == 0xfc);
    }

    private static String attribute(NsdServiceInfo s, String key) {
        Map<String, byte[]> attrs = s.getAttributes();
        byte[] v = attrs == null ? null : attrs.get(key);
        return v == null ? "" : new String(v, StandardCharsets.UTF_8);
    }

    static List<Endpoint> find(Context context, String id, String fingerprint) {
        List<Endpoint> result = new ArrayList<>();
        NsdManager nsd =
                (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return result;
        CountDownLatch stopped = new CountDownLatch(1);
        class Discovery implements NsdManager.DiscoveryListener {
            final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
            boolean resolving, closed;

            synchronized void next() {
                if (closed || resolving || queue.isEmpty()) return;
                NsdServiceInfo item = queue.removeFirst();
                resolving = true;
                try {
                    nsd.resolveService(
                            item,
                            new NsdManager.ResolveListener() {
                                public void onResolveFailed(NsdServiceInfo s, int error) {
                                    finish();
                                }

                                public void onServiceResolved(NsdServiceInfo s) {
                                    synchronized (Discovery.this) {
                                        if (!closed
                                                && "1".equals(attribute(s, "v"))
                                                && "marcomovie".equals(attribute(s, "app"))
                                                && id.equals(attribute(s, "deviceId"))
                                                && fingerprint.equals(attribute(s, "fp"))
                                                && local(s.getHost())
                                                && s.getPort() > 0
                                                && s.getPort() <= 65535) {
                                            Endpoint e =
                                                    new Endpoint(
                                                            s.getHost().getHostAddress(),
                                                            s.getPort());
                                            if (result.size() < 8) result.add(e);
                                        }
                                    }
                                    finish();
                                }

                                void finish() {
                                    synchronized (Discovery.this) {
                                        resolving = false;
                                        next();
                                    }
                                }
                            });
                } catch (RuntimeException e) {
                    resolving = false;
                    next();
                }
            }

            public synchronized void onServiceFound(NsdServiceInfo s) {
                if (!closed && queue.size() < 32) {
                    queue.addLast(s);
                    next();
                }
            }

            public void onServiceLost(NsdServiceInfo s) {}

            public void onDiscoveryStarted(String type) {}

            public void onDiscoveryStopped(String type) {
                stopped.countDown();
            }

            public void onStartDiscoveryFailed(String type, int error) {
                stopped.countDown();
            }

            public void onStopDiscoveryFailed(String type, int error) {
                stopped.countDown();
            }
        }
        Discovery listener = new Discovery();
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            stopped.await(4500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
        } finally {
            synchronized (listener) {
                listener.closed = true;
                listener.queue.clear();
            }
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (RuntimeException ignored) {
            }
        }
        synchronized (listener) {
            return new ArrayList<>(result);
        }
    }
}
