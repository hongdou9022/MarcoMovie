package com.cloud.movie;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;

/** Only hand the current native login session to Quark, never to a browser or generic scanner. */
final class QuarkAppHandoff {
    private QuarkAppHandoff() {}

    interface Launcher {
        void launch(Intent intent);
    }

    static boolean open(NetdiskAuthService.QrSession session, Launcher launcher) {
        if (session == null
                || !NetdiskStore.DRIVE_QUARK.equals(session.driveKey)
                || session.token == null
                || session.token.isEmpty()
                || !NetdiskAuthService.quarkQrUrl("https://su.quark.cn", session.token)
                        .equals(session.qrUrl)) return false;
        // Android com.quark.browser registers qklink://www.uc.cn/b20b84fd735a8dd3f7541129bacc4e9a
        // (distinct from the iOS app key). Do not fall through to a generic browser.
        String link =
                "qklink://www.uc.cn/b20b84fd735a8dd3f7541129bacc4e9a?src_pkg=kuake&src_ch=default&action=open_url&url="
                        + NetdiskAuthService.urlEncode(session.qrUrl);
        try {
            launcher.launch(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(link))
                            .setPackage("com.quark.browser"));
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
