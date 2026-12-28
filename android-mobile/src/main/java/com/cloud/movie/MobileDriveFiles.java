package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** The Mine shortcut is a file picker. Account setup stays in Settings. */
final class MobileDriveFiles
        implements View.OnAttachStateChangeListener,
                SharedPreferences.OnSharedPreferenceChangeListener {
    interface Header {
        void render(Runnable browse);
    }

    /** Keep identifiers and display labels only, never mount credentials or drive tokens. */
    static final class Entry {
        final String provider, mountId, title;

        Entry(String provider, String mountId, String title) {
            this.provider = provider;
            this.mountId = mountId;
            this.title = title;
        }

        void open(MainActivity a) {
            if (mountId != null) AlistAccounts.openSavedMount(a, mountId);
            else PersonalNetdiskBrowser.openConfiguredFiles(a, provider);
        }
    }

    static List<Entry> entries(
            NetdiskStore.KeyValueStore store, List<AlistEngine.MountConfig> mounts) {
        List<Entry> result = new ArrayList<>();
        // Only personal-library credentials can list folders. Plugin grants and UC TV alone cannot.
        for (String key : NetdiskStore.getOrder(store)) {
            if (NetdiskStore.DEFAULT_ORDER.contains(key) && NetdiskStore.isLoggedIn(store, key)) {
                result.add(new Entry(key, null, NetdiskStore.displayName(key)));
            }
        }
        for (AlistEngine.MountConfig mount : mounts) {
            result.add(new Entry(null, mount.id, "AList · " + mount.name));
        }
        return result;
    }

    private final MainActivity a;
    private final View page;
    private final Header header;
    private final SharedPreferences mounts;
    private final Runnable changed;
    private final Runnable update = this::refresh;
    private int request, published;
    private List<Entry> rows = new ArrayList<>();
    private MobileWebsiteDialog picker;
    private long generation;
    private long revision;

    static void bind(MainActivity a, View page, Header header) {
        MobileDriveFiles binding = new MobileDriveFiles(a, page, header);
        page.addOnAttachStateChangeListener(binding);
        header.render(null);
        if (UiCompat.isAttached(page)) binding.onViewAttachedToWindow(page);
    }

    private MobileDriveFiles(MainActivity a, View page, Header header) {
        this.a = a;
        this.page = page;
        this.header = header;
        mounts = a.getSharedPreferences(AlistAccounts.PREFS_FILE, Context.MODE_PRIVATE);
        changed = () -> a.ui.post(update);
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        NetdiskStore.addListener(changed);
        mounts.registerOnSharedPreferenceChangeListener(this);
        refresh();
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        request++;
        NetdiskStore.removeListener(changed);
        mounts.unregisterOnSharedPreferenceChangeListener(this);
        a.ui.removeCallbacks(update);
        dismiss();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (key == null || AlistAccounts.KEY_MOUNTS.equals(key)) changed.run();
    }

    private void dismiss() {
        if (picker != null) picker.dismiss();
        picker = null;
    }

    private boolean current() {
        return UiCompat.isAttached(page)
                && !a.isFinishing()
                && !a.isDestroyed()
                && !a.privateMode
                && !a.switchingPrivacy
                && generation == CloudTvSession.get(a).generation()
                && revision == NetdiskStore.revision();
    }

    private void refresh() {
        a.ui.removeCallbacks(update);
        dismiss();
        int ticket = ++request;
        if (!UiCompat.isAttached(page) || a.isFinishing() || a.isDestroyed()) return;
        generation = CloudTvSession.get(a).generation();
        revision = NetdiskStore.revision();
        if (!current()) {
            publish(new ArrayList<>());
            return;
        }
        // Vault reads can decrypt cold credentials. Never do this in a tab swipe/layout callback.
        a.worker.execute(
                () -> {
                    List<Entry> next =
                            entries(NetdiskStore.personalStore(a), AlistAccounts.list(a));
                    a.ui.post(
                            () -> {
                                if (ticket == request && current()) publish(next);
                            });
                });
    }

    private void publish(List<Entry> next) {
        published = request;
        boolean changedVisibility = rows.isEmpty() != next.isEmpty();
        rows = next;
        if (changedVisibility) header.render(next.isEmpty() ? null : this::show);
    }

    private void show() {
        if (published != request
                || !current()
                || rows.isEmpty()
                || MobileRootShell.activeTab != MobileRootShell.TAB_LIBRARY) return;
        if (picker != null && picker.isShowing()) return;
        List<Entry> visible = rows;
        int ticket = request;
        String[] labels = new String[visible.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = visible.get(i).title;
        picker =
                new MobileWebsiteDialog(a)
                        .setTitle("我的云盘")
                        .setItems(
                                labels,
                                (dialog, which) -> {
                                    if (ticket == request
                                            && current()
                                            && visible == rows
                                            && MobileRootShell.activeTab
                                                    == MobileRootShell.TAB_LIBRARY) {
                                        visible.get(which).open(a);
                                    }
                                })
                        .show();
    }
}
