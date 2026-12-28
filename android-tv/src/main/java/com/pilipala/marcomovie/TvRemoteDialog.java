package com.pilipala.marcomovie;

import android.app.Dialog;
import android.view.KeyEvent;

/** Includes modal windows in the TV remote's three-Back gesture. */
class TvRemoteDialog extends Dialog {
    private final MainActivity host;

    TvRemoteDialog(MainActivity host) {
        super(host);
        this.host = host;
    }

    protected boolean shouldFrostWindow() {
        return true;
    }

    protected float frostedWindowCornerRadiusPx() {
        return host != null ? host.dp(24) : 0f;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (getWindow() != null) {
            getWindow().getDecorView().setTag(R.id.marco_owned_tv_window, Boolean.TRUE);
        }
        if (shouldFrostWindow()) {
            if (TvDialogFocusCoordinator.peekTopShowingDialog(host, this) == null) {
                TvIosFrostedGlassDrawable.invalidateSnapshot();
            }
            TvGlassTier.frostWindow(host, getWindow(), frostedWindowCornerRadiusPx(), true);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return host.handleQuickExit(event) || super.dispatchKeyEvent(event);
    }
}
