package com.cloud.movie;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/**
 * Delivers non-intrusive in-app floating banners (visible even over fullscreen or floating
 * mini-window playback) and Android system notifications when offline downloads complete or stop
 * after exhausting automatic reconnect attempts.
 *
 * <p>Tapping {@code 去查看} automatically shrinks any fullscreen video into {@link
 * MobileFloatingMiniPlayer} and opens {@code 我的 → 离线} so the user never has to interrupt active
 * playback to inspect download status.
 */
final class MobileDownloadNotifier {
    static final String EXTRA_OPEN_DOWNLOADS = "open_downloads";
    static final String BANNER_TAG = "mobile-download-status-banner";
    private static final String CHANNEL_ID = "marco_mobile_downloads";
    private static final String CHANNEL_NAME = "离线缓存状态";
    private static final long BANNER_DURATION_MS = 4600L;

    private static volatile boolean channelCreated;
    private static WeakReference<View> activeBannerRef;

    private MobileDownloadNotifier() {}

    static void install(final Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        DownloadManager.get(appCtx)
                .setEventListener(
                        new DownloadManager.EventListener() {
                            @Override
                            public void onDownloadCompleted(DownloadManager.Task task) {
                                handleOutcome(appCtx, task, true, "", 0);
                            }

                            @Override
                            public void onDownloadFailed(
                                    DownloadManager.Task task, String error, int retriesAttempted) {
                                handleOutcome(appCtx, task, false, error, retriesAttempted);
                            }
                        });
    }

    static String formatTaskDisplayLabel(String rawTitle, String rawEpisode) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        String ep = rawEpisode == null ? "" : rawEpisode.trim();
        if (title.isEmpty()) return ep.isEmpty() ? "离线视频" : ep;
        if (ep.isEmpty() || title.equals(ep) || "正片".equals(ep)) return title;
        return title + " · " + ep;
    }

    private static void handleOutcome(
            final Context appCtx,
            final DownloadManager.Task task,
            final boolean success,
            final String error,
            final int retriesAttempted) {
        if (task == null) return;
        final String label = formatTaskDisplayLabel(task.title, task.episode);
        final String titleText = success ? ("缓存完成：《" + label + "》") : ("缓存失败：《" + label + "》");
        final String subText =
                success
                        ? "已保存至本地离线片库，可随时离线观看"
                        : (error != null && !error.isEmpty()
                                ? error
                                : (retriesAttempted > 0
                                        ? ("自动重连 " + retriesAttempted + " 次仍失败，已停止下载")
                                        : "下载中断，请检查网络后重试"));

        postSystemNotification(appCtx, task.id, success, titleText, subText);

        final MainActivity act = MainActivity.activeActivity;
        if (act != null && !act.isFinishing() && !act.isTvDevice()) {
            act.ui.post(
                    () -> {
                        if (act.isFinishing()
                                || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())
                                || !act.foreground
                                || act.privateMode
                                || act.switchingPrivacy
                                || (Build.VERSION.SDK_INT >= 24
                                        && act.isInPictureInPictureMode())) {
                            return;
                        }
                        showInAppBanner(act, success, titleText, subText);
                    });
        }
    }

    private static void showInAppBanner(
            final MainActivity act,
            final boolean success,
            final String titleText,
            final String subText) {
        Window win = act.getWindow();
        if (win == null || !(win.getDecorView() instanceof ViewGroup)) return;
        final ViewGroup decor = (ViewGroup) win.getDecorView();

        dismissActiveBanner();

        final MobileTheme.Palette p = MobileTheme.of(act);
        final LinearLayout card = act.row();
        card.setTag(BANNER_TAG);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(act.dp(13), act.dp(10), act.dp(11), act.dp(10));
        int fill = p.isDark ? 0xF2161A24 : 0xF5FFFFFF;
        GradientDrawable bg = act.bg(fill, 18);
        int borderTint =
                MobileTheme.withAlpha(success ? p.success : p.danger, p.isDark ? 0x72 : 0x55);
        bg.setStroke(Math.max(1, act.dp(1f)), borderTint);
        card.setBackground(bg);
        UiCompat.setElevation(card, act.dp(56f));

        int iconId = success ? MobileIcons.IC_CHECK : MobileIcons.IC_INFO;
        int iconTint = success ? p.success : p.danger;
        FrameLayout badge = MobileIcons.badge(act, iconId, iconTint, 32, 16);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(act.dp(32), act.dp(32));
        bLp.rightMargin = act.dp(10);
        card.addView(badge, bLp);

        LinearLayout textCol = act.vertical();
        TextView head = act.text(titleText, 13f, p.textPrimary);
        head.setTypeface(null, Typeface.BOLD);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(head);

        TextView sub = act.text(subText, 11.5f, success ? p.textSecondary : p.danger);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, act.dp(1.5f), 0, 0);
        textCol.addView(sub);
        card.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView viewBtn = act.text("去查看", 12f, p.accentOnFill);
        viewBtn.setTag("download-banner-view-btn");
        viewBtn.setTypeface(null, Typeface.BOLD);
        viewBtn.setGravity(Gravity.CENTER);
        viewBtn.setPadding(act.dp(12), act.dp(6), act.dp(12), act.dp(6));
        viewBtn.setBackground(MobileTheme.accentPillBg(act, 999));
        MobileMotion.bindPress(viewBtn, 0.93f);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(-2, -2);
        vLp.leftMargin = act.dp(9);
        card.addView(viewBtn, vLp);

        final Runnable dismissTask =
                () -> {
                    if (card.getParent() instanceof ViewGroup) {
                        if (!MobileMotion.isReduced(act) && card.isAttachedToWindow()) {
                            card.animate()
                                    .alpha(0f)
                                    .translationY(-act.dp(20))
                                    .setDuration(160L)
                                    .withEndAction(
                                            () -> {
                                                if (card.getParent() instanceof ViewGroup) {
                                                    ((ViewGroup) card.getParent()).removeView(card);
                                                }
                                            })
                                    .start();
                        } else {
                            ((ViewGroup) card.getParent()).removeView(card);
                        }
                    }
                };

        viewBtn.setOnClickListener(
                v -> {
                    act.ui.removeCallbacks(dismissTask);
                    if (card.getParent() instanceof ViewGroup) {
                        ((ViewGroup) card.getParent()).removeView(card);
                    }
                    act.navigateToOfflineDownloads();
                });
        card.setOnClickListener(
                v -> {
                    act.ui.removeCallbacks(dismissTask);
                    dismissTask.run();
                });

        int winW = Math.max(act.dp(280), act.windowWidth());
        int bannerW = Math.min(act.dp(420), winW - act.dp(24));
        FrameLayout.LayoutParams lp =
                new FrameLayout.LayoutParams(bannerW, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Math.max(act.dp(14), act.statusBarHeight() + act.dp(10));
        decor.addView(card, lp);
        activeBannerRef = new WeakReference<View>(card);

        if (!MobileMotion.isReduced(act)) {
            card.setAlpha(0f);
            card.setTranslationY(-act.dp(22));
            card.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(200L)
                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                    .start();
        }
        act.ui.postDelayed(dismissTask, BANNER_DURATION_MS);
    }

    static void dismissActiveBanner() {
        View prev = activeBannerRef != null ? activeBannerRef.get() : null;
        activeBannerRef = null;
        if (prev != null && prev.getParent() instanceof ViewGroup) {
            prev.animate().cancel();
            ((ViewGroup) prev.getParent()).removeView(prev);
        }
    }

    private static void postSystemNotification(
            Context appCtx, String taskId, boolean success, String title, String content) {
        if (appCtx == null || PrivacySpace.active) return;
        MainActivity act = MainActivity.activeActivity;
        if (act != null && (act.privateMode || act.switchingPrivacy)) return;
        try {
            NotificationManager nm =
                    (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26 && !channelCreated) {
                NotificationChannel ch =
                        new NotificationChannel(
                                CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("影片离线缓存完成与下载中断提醒");
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
                channelCreated = true;
            }
            Intent launch = new Intent(appCtx, MainActivity.class);
            launch.setFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            launch.putExtra(EXTRA_OPEN_DOWNLOADS, true);
            int piFlags =
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            int notifId = 41000 + ((taskId == null ? 0 : (taskId.hashCode() & 0x7FFF)));
            PendingIntent pi = PendingIntent.getActivity(appCtx, notifId, launch, piFlags);

            Notification.Builder builder =
                    Build.VERSION.SDK_INT >= 26
                            ? new Notification.Builder(appCtx, CHANNEL_ID)
                            : new Notification.Builder(appCtx);
            builder.setSmallIcon(R.drawable.logo_mark)
                    .setContentTitle(title)
                    .setContentText(content)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true);
            if (Build.VERSION.SDK_INT >= 16) {
                builder.setStyle(new Notification.BigTextStyle().bigText(content));
            }
            nm.notify(notifId, builder.build());
        } catch (Throwable ignored) {
            // System notification is strictly best-effort across Android API 23-35 & OEM ROMs.
        }
    }
}
