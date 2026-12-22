package com.cloud.movie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.widget.EditText;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/**
 * Mobile-slimmed QR helper retaining pure QR bitmap rendering (used by {@link SpiderGatewayDialog})
 * and lightweight pass-through {@link EditText} wrappers for shared UI call sites.
 */
final class TvQrInputHelper {
    static final String TAG_WRAPPED_INPUT = "tv-qr-wrapped-input";
    static final String TAG_QR_BUTTON = "tv-qr-input-button";
    static final String TAG_QR_BUBBLE = "tv-qr-input-bubble";

    static final int EDGE_TOP = 0;
    static final int EDGE_BOTTOM = 1;
    static final int EDGE_LEFT = 2;

    interface FileListener {
        String onFile(String fileName, byte[] data) throws Exception;
    }

    static final class BubblePlacement {
        final int x;
        final int y;
        final int pointerEdge;
        final int pointerOffsetPx;

        BubblePlacement(int x, int y, int pointerEdge, int pointerOffsetPx) {
            this.x = x;
            this.y = y;
            this.pointerEdge = pointerEdge;
            this.pointerOffsetPx = pointerOffsetPx;
        }
    }

    private TvQrInputHelper() {}

    static void dismissActive() {}

    static BubblePlacement computeBubblePlacement(
            int anchorLeft,
            int anchorTop,
            int anchorW,
            int anchorH,
            int bubbleW,
            int bubbleH,
            int screenW,
            int screenH,
            int marginPx,
            int gapPx,
            int cornerGuardPx,
            boolean preferSide) {
        int safeW = Math.max(bubbleW + marginPx * 2, screenW);
        int safeH = Math.max(bubbleH + marginPx * 2, screenH);
        int anchorCx = anchorLeft + Math.max(1, anchorW) / 2;
        int anchorCy = anchorTop + Math.max(1, anchorH) / 2;

        if (preferSide && anchorLeft + anchorW + gapPx + bubbleW + marginPx <= safeW) {
            int x = anchorLeft + anchorW + gapPx;
            int y = clamp(anchorCy - bubbleH / 3, marginPx, safeH - marginPx - bubbleH);
            int offsetY =
                    clamp(
                            anchorCy - y,
                            cornerGuardPx,
                            Math.max(cornerGuardPx, bubbleH - cornerGuardPx));
            return new BubblePlacement(x, y, EDGE_LEFT, offsetY);
        }

        boolean fitsBelow = anchorTop + anchorH + gapPx + bubbleH + marginPx <= safeH;
        boolean fitsAbove = anchorTop - gapPx - bubbleH >= marginPx;
        int edge;
        int y;
        if (fitsBelow || !fitsAbove) {
            edge = EDGE_TOP;
            y = clamp(anchorTop + anchorH + gapPx, marginPx, safeH - marginPx - bubbleH);
        } else {
            edge = EDGE_BOTTOM;
            y = clamp(anchorTop - gapPx - bubbleH, marginPx, safeH - marginPx - bubbleH);
        }
        int desiredX = (anchorLeft + anchorW) - bubbleW + Math.min(cornerGuardPx / 2, anchorW / 2);
        int x = clamp(desiredX, marginPx, safeW - marginPx - bubbleW);
        int offsetX =
                clamp(
                        anchorCx - x,
                        cornerGuardPx,
                        Math.max(cornerGuardPx, bubbleW - cornerGuardPx));
        return new BubblePlacement(x, y, edge, offsetX);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) return min;
        return Math.max(min, Math.min(max, value));
    }

    static View wrap(MainActivity a, EditText input, String fieldLabel) {
        return input;
    }

    static View wrap(
            MainActivity a,
            EditText input,
            String fieldLabel,
            boolean multiline,
            boolean password,
            boolean numericPin,
            Runnable onSubmitted) {
        return input;
    }

    static View wrapWithFileUpload(
            MainActivity a,
            EditText input,
            String fieldLabel,
            boolean multiline,
            String fileAccept,
            String fileHint,
            FileListener fileListener,
            Runnable onFileImported) {
        return input;
    }

    static void attachToExistingPluginEditText(MainActivity a, EditText input) {}

    static void showSearchBubble(MainActivity a, View anchor, String url) {}

    static Bitmap renderQrBitmap(String content, int sizePx) throws Exception {
        int px = Math.max(96, sizePx);
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px);
        int[] pixels = new int[px * px];
        for (int y = 0; y < px; y++) {
            for (int x = 0; x < px; x++) {
                pixels[y * px + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        return Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888);
    }
}
