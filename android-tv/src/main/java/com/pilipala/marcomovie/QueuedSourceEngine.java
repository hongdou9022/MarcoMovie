package com.pilipala.marcomovie;

/** Keeps extension state serialized; user-selected details/playback precede queued browsing. */
final class QueuedSourceEngine implements SourceEngine {
    final SourceEngine delegate;
    final SourceGate gate = new SourceGate();

    QueuedSourceEngine(SourceEngine source) {
        delegate = source;
    }

    boolean isWedged() {
        return gate.isWedged() || delegate.isClosed();
    }

    public String home() throws Exception {
        return gate.call(true, delegate::home);
    }

    public String homeVideos() throws Exception {
        return gate.call(true, delegate::homeVideos);
    }

    public String liveContent(String url) throws Exception {
        return gate.call(true, () -> delegate.liveContent(url));
    }

    public String category(String id, int page) throws Exception {
        return gate.call(true, () -> delegate.category(id, page));
    }

    public String category(String id, int page, java.util.Map<String, String> filters)
            throws Exception {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>(filters);
        return gate.call(true, () -> delegate.category(id, page, values));
    }

    @Override
    public String categoryPrefetch(String id, int page) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.categoryPrefetch(id, page);
        return gate.call(false, () -> delegate.categoryPrefetch(id, page));
    }

    public String search(String query, int page) throws Exception {
        return gate.call(false, () -> delegate.search(query, page));
    }

    public String detail(String id) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.detail(id);
        return gate.call(true, () -> delegate.detail(id));
    }

    @Override
    public String detailPrefetch(String id) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.detailPrefetch(id);
        return gate.call(false, () -> delegate.detailPrefetch(id));
    }

    public String player(String flag, String id) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.player(flag, id);
        return gate.call(true, () -> delegate.player(flag, id));
    }

    @Override
    public String playerPrefetch(String flag, String id) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.playerPrefetch(flag, id);
        return gate.call(false, () -> delegate.playerPrefetch(flag, id));
    }

    public String action(String value) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.action(value);
        return gate.call(true, () -> delegate.action(value));
    }

    public boolean supportsCustomAction() {
        return delegate.supportsCustomAction();
    }

    public String detailAction(String id) throws Exception {
        if (!delegate.requiresExternalRuntime()) return delegate.detailAction(id);
        return gate.call(true, () -> delegate.detailAction(id));
    }

    public boolean requiresExternalRuntime() {
        return delegate.requiresExternalRuntime();
    }

    public void close() {
        // CspEngine uses TvSpiderReaper (deferred refcounted destroy) and JsEngine cancels
        // asynchronously via TvSpiderHttpGate + QuickJsDeadline. Bypassing SourceGate here ensures
        // a wedged spider never blocks single-threaded CLOSE_EXECUTOR or delays cancellation.
        if (delegate instanceof CspEngine || delegate instanceof JsEngine || gate.isWedged()) {
            try {
                delegate.close();
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            gate.call(
                    true,
                    () -> {
                        delegate.close();
                        return null;
                    });
        } catch (InterruptedException ie) {
            try {
                delegate.close();
            } catch (Throwable ignored) {
            }
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            try {
                delegate.close();
            } catch (Throwable ignoredInner) {
            }
        }
    }
}
