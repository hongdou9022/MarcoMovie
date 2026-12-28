package com.cloud.movie.tv;

import android.app.AlertDialog;
import android.content.Context;

/** Application-owned account UI. Mark only this specific native window, before it can be scanned. */
final class TvWebsiteDialog extends AlertDialog.Builder {
    TvWebsiteDialog(Context context) {
        super(context);
    }

    @Override
    public AlertDialog create() {
        AlertDialog d = super.create();
        if (d.getWindow() != null) {
            d.getWindow().getDecorView().setTag(R.id.marco_owned_tv_window, Boolean.TRUE);
        }
        return d;
    }
}
