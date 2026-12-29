package com.cloud.movie.tv;

import android.app.Dialog;
import android.view.KeyEvent;

/** Includes modal windows in the TV remote's three-Back gesture. */
class TvRemoteDialog extends Dialog {
    private final MainActivity host;

    TvRemoteDialog(MainActivity host) {
        super(host);
        this.host = host;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (getWindow() != null) {
            getWindow().getDecorView().setTag(R.id.marco_owned_tv_window, Boolean.TRUE);
        }
        TvGlassTier.frostWindow(host, getWindow());
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (host.playbackObserver != null && event != null) host.playbackObserver.key(this, event);
        return host.handleQuickExit(event) || super.dispatchKeyEvent(event);
    }
}
