package com.cloud.movie;

import android.view.View;
import android.view.ViewTreeObserver;

/** A window layout listener whose lifetime is bounded by the current player layer. */
final class PlaybackLayoutObserver implements View.OnAttachStateChangeListener {
    private final View layer;
    private final ViewTreeObserver.OnGlobalLayoutListener callback;
    private ViewTreeObserver registered;

    PlaybackLayoutObserver(View layer, ViewTreeObserver.OnGlobalLayoutListener callback) {
        this.layer = layer;
        this.callback = callback;
        layer.addOnAttachStateChangeListener(this);
        if (layer.isAttachedToWindow()) onViewAttachedToWindow(layer);
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        // A pre-attach observer is merged into the window and invalidated. Bind only after
        // attachment and keep the actual window observer, even if the layer is reparented.
        unregister();
        registered = view.getViewTreeObserver();
        registered.addOnGlobalLayoutListener(callback);
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        unregister();
    }

    private void unregister() {
        if (registered != null && registered.isAlive()) {
            registered.removeOnGlobalLayoutListener(callback);
        }
        registered = null;
    }

    void close() {
        layer.removeOnAttachStateChangeListener(this);
        unregister();
    }
}
