package com.cloud.movie.tv;

import android.app.Dialog;
import android.net.Uri;
import android.view.KeyEvent;
import android.view.View;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.extractor.ExtractorsFactory;

/** Optional per-activity instrumentation. Only the isolated TV test APK installs an observer. */
interface TvPlaybackObserver {
    void key(Dialog window, KeyEvent event);

    void more(PlaybackControls owner);

    void created(Dialog dialog);

    void beforeShow(Dialog dialog, View panel);

    void shown(Dialog dialog);

    ExtractorsFactory observeLoopback(
            MoviePlayer owner,
            Uri address,
            ExoPlayer player,
            DefaultDataSource.Factory data,
            ExtractorsFactory extractors);
}
