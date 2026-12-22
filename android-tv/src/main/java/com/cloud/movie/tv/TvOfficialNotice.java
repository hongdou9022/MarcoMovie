package com.cloud.movie.tv;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Android TV post-update / first-launch official channel, anti-scam & voluntary support notice,
 * plus Settings / Update Center author contact, community group, and voluntary donation widgets.
 *
 * <p>Persists per-version display state in the device-local {@link OnboardingScreen#PREFS_FILE}
 * preferences file so {@link Prefs#KEYS} (strictly 46 backup keys) remains untouched.
 */
final class TvOfficialNotice {
    static final String KEY_FIRST_LAUNCH_NOTICE_SEEN_V1 = "tv_official_notice_seen_v1";
    static final String KEY_NOTICE_SEEN_VERSION_CODE = "tv_official_notice_seen_version_code";

    static final String AUTHOR_SOCIAL_NAME = "PILIPALA来信";
    static final String AUTHOR_SOCIAL_PLATFORMS = "小红书 · B站 · 抖音 · 公众号 · 视频号";
    static final String OFFICIAL_SITE_DISPLAY = "marcotv.wlj9919.top";
    static final String OFFICIAL_SITE_URL = "https://marcotv.wlj9919.top";
    static final String OFFICIAL_GROUP_URL = "https://marcotv.wlj9919.top/movie/#group";
    static final String OFFICIAL_DONATE_DISPLAY = "marcotv.wlj9919.top/movie/#donate";
    static final String OFFICIAL_DONATE_URL = "https://marcotv.wlj9919.top/movie/#donate";

    static final String SECURITY_REMINDER =
            "Marco Movie 永久免费开源，从未授权任何第三方收费售卖、代装或会员解锁；若您曾付费购买，请及时向购买平台申请退款。"
                    + "官网 "
                    + OFFICIAL_SITE_DISPLAY
                    + " 为唯一官方发布与更新渠道，下载和升级请认准官网，切勿安装不明修改包。";

    static final String NOTICE_DONATE_TITLE = "如果 Marco 陪你度过了轻松的客厅时光";

    static final String NOTICE_DONATE_BODY =
            "Marco 由独立开发者在业余时间持续打磨，国内镜像加速、服务器与多端适配都需要长期投入。"
                    + "软件全部功能始终免费、无广告无限制；若您觉得好用，欢迎量力而行请作者喝杯咖啡——"
                    + "哪怕一份小小的心意，也是支撑它走得更远的温暖动力。不捐赠同样完整使用，感谢相遇。";

    static final String DONATE_SECTION_BODY =
            "从深夜逐帧排查大屏播放体验，到自费维护国内镜像加速与多端更新，Marco 始终坚持免费开源、无广告、无任何功能门槛。"
                    + "如果它恰好成了客厅里顺手的小工具，欢迎随心请作者喝杯咖啡，让这份热爱能稳稳走得更久。捐赠全凭自愿，不捐赠一样完整享用。";

    static final String DONATE_ROW_TAG = "settings-donate-support";
    static final String DONATE_SECTION_TITLE = "支持 Marco 长久同行 · 自愿赞助捐赠";
    static final String DONATE_SECTION_PROMISE = "赞助完全自愿，不影响任何功能。";
    static final String DONATE_RECIPIENT_NOTICE = "赞助前请核对收款人姓名：xx阳。";
    static final String OFFICIAL_DOWNLOAD_NOTICE = "请从官方渠道下载，谨防上当受骗。官网：" + OFFICIAL_SITE_DISPLAY;
    static final String DONATE_SCAN_HINT = "请用微信或支付宝扫描对应二维码。";

    static final String SETTINGS_ROW_TAG = "settings-contact-author";
    static final String SETTINGS_ROW_TITLE = "联系反馈作者与官方交流群";
    static final String SETTINGS_ROW_DETAIL =
            "各社媒同名：" + AUTHOR_SOCIAL_NAME + "（小红书/B站/抖音/公众号/视频号）· 官网交流群 " + OFFICIAL_SITE_DISPLAY;

    private TvOfficialNotice() {}

    /**
     * Pure-JVM state controller showing the notice once on fresh install and once after every
     * version update.
     */
    static final class Controller {
        private Controller() {}

        static boolean shouldShowOnLaunch(OnboardingScreen.Store store, int installedVersionCode) {
            if (store == null || installedVersionCode <= 0) return false;
            return store.getInt(KEY_NOTICE_SEEN_VERSION_CODE, 0) != installedVersionCode;
        }

        static void markSeen(OnboardingScreen.Store store, int installedVersionCode) {
            if (store == null) return;
            if (installedVersionCode > 0) {
                store.putInt(KEY_NOTICE_SEEN_VERSION_CODE, installedVersionCode);
            }
            store.putBoolean(KEY_FIRST_LAUNCH_NOTICE_SEEN_V1, true);
        }

        static void resetForTest(OnboardingScreen.Store store) {
            if (store == null) return;
            store.putInt(KEY_NOTICE_SEEN_VERSION_CODE, 0);
            store.putBoolean(KEY_FIRST_LAUNCH_NOTICE_SEEN_V1, false);
        }
    }

    static boolean shouldShowOnLaunch(Context context) {
        if (context == null) return false;
        int code = UpdateManager.installedCode(context);
        if (code == Integer.MAX_VALUE) code = 1;
        return Controller.shouldShowOnLaunch(new OnboardingScreen.SharedPrefsStore(context), code);
    }

    static void markSeen(Context context) {
        if (context == null) return;
        int code = UpdateManager.installedCode(context);
        if (code == Integer.MAX_VALUE) code = 1;
        Controller.markSeen(new OnboardingScreen.SharedPrefsStore(context), code);
    }

    /** Shows the post-install / post-update official notice dialog once per app versionCode. */
    static AppDialog showFirstLaunchDialog(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed() || !a.isTvDevice()) return null;
        if (a.activeOnboarding != null) return null;

        LinearLayout content = buildPostUpdateNoticeBody(a);
        String ver = UpdateManager.installedVersion(a);
        String dlgTitle =
                (ver != null && !ver.trim().isEmpty())
                        ? "欢迎使用 Marco Movie " + ver.trim()
                        : "Marco Movie 官方提示";

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle(dlgTitle)
                        .setWide(true)
                        .setReadingView(content)
                        .setPositiveButton("我知道了", (d, w) -> markSeen(a))
                        .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                        .create();
        dialog.setOnDismissListener(
                d -> {
                    markSeen(a);
                    if (a.current != null) {
                        a.restore(a.current);
                    }
                });
        dialog.show();

        Button okBtn = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (okBtn != null) okBtn.requestFocus();
        return dialog;
    }

    /** Shows the author social handles, official site, and scannable community group QR dialog. */
    static AppDialog showContactAndGroupDialog(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;

        final boolean[] showingGroupQr = new boolean[] {true};
        final ImageView[] qrViewRef = new ImageView[1];
        final TextView[] qrTitleRef = new TextView[1];
        final TextView[] qrUrlRef = new TextView[1];
        final int qrSize = resolveQrSizePx(a);

        LinearLayout content =
                buildContactBody(a, qrSize, showingGroupQr[0], qrViewRef, qrTitleRef, qrUrlRef);

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle(SETTINGS_ROW_TITLE)
                        .setWide(true)
                        .setView(content)
                        .setNeutralButton("切换官网二维码", null)
                        .setPositiveButton("关闭", null)
                        .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                        .create();
        dialog.show();

        final Button toggleBtn = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
        if (toggleBtn != null) {
            toggleBtn.setOnClickListener(
                    v -> {
                        showingGroupQr[0] = !showingGroupQr[0];
                        boolean showGroup = showingGroupQr[0];
                        String nextUrl = showGroup ? OFFICIAL_GROUP_URL : OFFICIAL_SITE_URL;
                        Bitmap nextBmp = CrashReportDialog.renderQrBitmap(nextUrl, qrSize);
                        if (qrViewRef[0] != null && nextBmp != null) {
                            qrViewRef[0].setImageBitmap(nextBmp);
                            qrViewRef[0].setContentDescription(
                                    showGroup ? "官网交流群二维码" : "Marco 官网二维码");
                        }
                        if (qrTitleRef[0] != null) {
                            qrTitleRef[0].setText(showGroup ? "手机扫码进入官网交流群" : "手机扫码访问 Marco 官网");
                        }
                        if (qrUrlRef[0] != null) {
                            qrUrlRef[0].setText(nextUrl);
                        }
                        toggleBtn.setText(showGroup ? "切换官网二维码" : "切换交流群二维码");
                    });
        }
        Button closeBtn = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (closeBtn != null) closeBtn.requestFocus();
        return dialog;
    }

    /** Both entries push a real page, allowing the host to restore the originating row on Back. */
    static void openDonatePage(MainActivity a) {
        if (!a.isTvDevice() || a.isFinishing() || a.isDestroyed()) return;
        a.open(new MainActivity.Screen(() -> showDonatePage(a)), true);
    }

    private static void showDonatePage(MainActivity a) {
        a.renderPage("", "");
        LinearLayout page = a.body;
        page.setTag("tv-donate-page");
        if (a.scroll instanceof TvScrollView) ((TvScrollView) a.scroll).readingMode = true;
        TextView back = pageAction(a, "‹  返回", "tv-donate-back", a::onBackPressed);
        page.addView(back, new LinearLayout.LayoutParams(-2, -2));
        a.tvInitialFocus = back;
        a.gap(page, 12);

        TextView title = addCenteredLine(a, page, "赞助支持", 30, MainActivity.WHITE);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        title.setTypeface(null, Typeface.BOLD);
        a.gap(page, 5);
        addCenteredLine(a, page, DONATE_SECTION_TITLE, 15, 0xffaebacb);
        a.gap(page, 18);

        // One reading column across the full page. Only the two payment codes are side by side.
        FrameLayout centered =
                new FrameLayout(a) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        ViewGroup.LayoutParams child = getChildAt(0).getLayoutParams();
                        child.width = Math.min(MeasureSpec.getSize(widthSpec), a.dp(640));
                        super.onMeasure(widthSpec, heightSpec);
                    }
                };
        page.addView(centered, new LinearLayout.LayoutParams(-1, -2));
        centered.addView(
                buildDonateContent(a, "tv-donate-page-body", "tv-donate-qr", 200, false, false),
                new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    }

    static TextView pageAction(MainActivity a, String label, String tag, Runnable action) {
        TextView view = a.text(label, 15, MainActivity.WHITE);
        view.setTag(tag);
        view.setId(View.generateViewId());
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(a.dp(44));
        view.setPadding(a.dp(16), a.dp(7), a.dp(16), a.dp(7));
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOnClickListener(v -> action.run());
        UiCompat.setDefaultFocusHighlightEnabled(view, false);
        view.setBackground(a.bg(0x28ffffff, 12));
        view.setOnFocusChangeListener(
                (v, focused) ->
                        FocusMotion.style(
                                a,
                                view,
                                focused,
                                0x28ffffff,
                                0xfff5f5f7,
                                12,
                                MainActivity.WHITE,
                                0xff101013,
                                true,
                                1.02f));
        a.pressFeedback(view);
        return view;
    }

    private static LinearLayout buildDonateContent(
            MainActivity a,
            String contentTag,
            String qrTag,
            int maxSideDp,
            boolean showTitle,
            boolean updateNotice) {
        LinearLayout content = a.vertical();
        content.setTag(contentTag);
        if (showTitle) {
            TextView title =
                    a.text(
                            updateNotice ? NOTICE_DONATE_TITLE : DONATE_SECTION_TITLE,
                            16,
                            0xfff8fafc);
            title.setTypeface(null, Typeface.BOLD);
            content.addView(title, new LinearLayout.LayoutParams(-1, -2));
            a.gap(content, 10);
        }
        if (!updateNotice) addDonateCopy(a, content, DONATE_SECTION_BODY);
        addCenteredLine(a, content, DONATE_RECIPIENT_NOTICE, 14, 0xffffdc9f)
                .setTypeface(null, Typeface.BOLD);
        a.gap(content, 7);
        LinearLayout pair = a.row();
        pair.setTag(qrTag);
        pair.setGravity(Gravity.CENTER);
        pair.setBaselineAligned(false);
        int gap = a.dp(14);
        int side =
                Math.max(a.dp(96), Math.min(a.dp(maxSideDp), Math.round(a.windowHeight() * 0.30f)));
        LinearLayout envelope =
                new LinearLayout(a) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        int available = MeasureSpec.getSize(widthSpec);
                        pair.getLayoutParams().width = Math.min(available, side * 2 + gap);
                        super.onMeasure(widthSpec, heightSpec);
                    }
                };
        envelope.setOrientation(LinearLayout.VERTICAL);
        envelope.setGravity(Gravity.CENTER_HORIZONTAL);
        envelope.addView(pair, new LinearLayout.LayoutParams(-1, -2));
        content.addView(envelope, new LinearLayout.LayoutParams(-1, -2));
        addPaymentQr(a, pair, qrTag + "-wechat", "微信", R.drawable.official_donate_wechat, side, 0);
        addPaymentQr(
                a, pair, qrTag + "-alipay", "支付宝", R.drawable.official_donate_alipay, side, gap);
        a.gap(content, 6);
        addCenteredLine(a, content, DONATE_SCAN_HINT + DONATE_SECTION_PROMISE, 12, 0xffc7d0de);
        a.gap(content, 4);
        addCenteredLine(a, content, OFFICIAL_DOWNLOAD_NOTICE, 12, 0xffe2e8f0);
        if (updateNotice) {
            a.gap(content, 10);
            addDonateCopy(a, content, NOTICE_DONATE_BODY);
        }
        return content;
    }

    private static void addDonateCopy(MainActivity a, LinearLayout content, String copy) {
        TextView body = a.text(copy, 13, 0xffd5dee9);
        body.setTag("tv-donate-original-copy");
        body.setLineSpacing(a.dp(2), 1.13f);
        content.addView(body, new LinearLayout.LayoutParams(-1, -2));
        a.gap(content, 10);
    }

    private static void addPaymentQr(
            MainActivity a,
            LinearLayout pair,
            String tag,
            String label,
            int drawable,
            int side,
            int startMargin) {
        LinearLayout tile = a.vertical();
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, -2, 1f);
        slot.setMarginStart(startMargin);
        pair.addView(tile, slot);
        ImageView code =
                new ImageView(a) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        int size = Math.min(side, MeasureSpec.getSize(widthSpec));
                        setMeasuredDimension(size, size);
                    }
                };
        code.setTag(tag);
        code.setContentDescription(label + "赞助收款二维码");
        code.setScaleType(ImageView.ScaleType.FIT_CENTER);
        code.setImageResource(drawable);
        tile.addView(code, new LinearLayout.LayoutParams(-2, -2));
        a.gap(tile, 4);
        addCenteredLine(a, tile, label, 13, 0xfff8fafc).setTypeface(null, Typeface.BOLD);
    }

    private static TextView addCenteredLine(
            MainActivity a, LinearLayout parent, String copy, float sp, int color) {
        TextView line = a.text(copy, sp, color);
        line.setGravity(Gravity.CENTER);
        parent.addView(line, new LinearLayout.LayoutParams(-1, -2));
        return line;
    }

    private static int resolveQrSizePx(MainActivity a) {
        int winH = a.windowHeight();
        int maxByH = Math.round(winH * 0.27f);
        return Math.max(a.dp(118), Math.min(a.dp(156), maxByH));
    }

    private static LinearLayout buildPostUpdateNoticeBody(MainActivity a) {
        LinearLayout outer = a.vertical();
        outer.setTag("tv-first-launch-notice-body");
        TextView reminder =
                addCenteredLine(a, outer, "Marco Movie 免费开源，不收取安装费或解锁费。", 13, 0xffe2e8f0);
        reminder.setTypeface(null, Typeface.BOLD);
        a.gap(outer, 12);
        outer.addView(
                buildDonateContent(
                        a, "tv-first-launch-donate", "tv-first-launch-donate-qr", 150, true, true),
                new LinearLayout.LayoutParams(-1, -2));
        return outer;
    }

    private static LinearLayout buildContactBody(
            MainActivity a,
            int qrSize,
            boolean showGroup,
            ImageView[] qrViewRef,
            TextView[] qrTitleRef,
            TextView[] qrUrlRef) {
        LinearLayout outer = a.vertical();
        outer.setTag("tv-contact-author-body");

        LinearLayout split = a.row();
        split.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = a.vertical();
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1f);
        leftLp.rightMargin = a.dp(18);

        LinearLayout warnBox = a.vertical();
        warnBox.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setColor(0x28ffb340);
        warnBg.setCornerRadius(a.dp(12));
        warnBg.setStroke(Math.max(1, a.dp(1)), 0x66ffb340);
        warnBox.setBackground(warnBg);
        TextView warnTitle = a.text("安全下载提醒 · 官网为唯一更新渠道", 12.5f, 0xffffd17a);
        warnTitle.setTypeface(null, Typeface.BOLD);
        warnBox.addView(warnTitle);
        TextView warnText = a.text(SECURITY_REMINDER, 12.5f, 0xfff8fafc);
        warnText.setLineSpacing(a.dp(2.5f), 1f);
        warnText.setPadding(0, a.dp(3), 0, 0);
        warnBox.addView(warnText);
        left.addView(warnBox, new LinearLayout.LayoutParams(-1, -2));
        a.gap(left, 9);

        left.addView(
                buildInfoCard(
                        a,
                        "作者各社媒账号（全平台同名）",
                        AUTHOR_SOCIAL_NAME,
                        AUTHOR_SOCIAL_PLATFORMS,
                        0xff7cc4ff),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(left, 8);

        left.addView(
                buildInfoCard(
                        a, "Marco 唯一官网", OFFICIAL_SITE_DISPLAY, OFFICIAL_SITE_URL, 0xff6ee7b7),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(left, 8);

        left.addView(
                buildInfoCard(
                        a, "官网交流群链接", OFFICIAL_GROUP_URL, "打开或扫码进入官网交流群页面，获取最新官方交流群入口", 0xffc4b5fd),
                new LinearLayout.LayoutParams(-1, -2));

        split.addView(left, leftLp);
        split.addView(
                buildQrPanel(
                        a,
                        qrSize,
                        showGroup ? OFFICIAL_GROUP_URL : OFFICIAL_SITE_URL,
                        showGroup ? "手机扫码进入官网交流群" : "手机扫码访问 Marco 官网",
                        "tv-contact-qr",
                        qrViewRef,
                        qrTitleRef,
                        qrUrlRef),
                new LinearLayout.LayoutParams(-2, -2));
        outer.addView(split, new LinearLayout.LayoutParams(-1, -2));
        return outer;
    }

    private static LinearLayout buildQrPanel(
            MainActivity a,
            int qrSize,
            String qrUrl,
            String qrCaption,
            String qrTag,
            ImageView[] qrViewRef,
            TextView[] qrTitleRef,
            TextView[] qrUrlRef) {
        LinearLayout right = a.vertical();
        right.setGravity(Gravity.CENTER_HORIZONTAL);
        right.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(10));
        GradientDrawable rightBg = new GradientDrawable();
        rightBg.setColor(0x22ffffff);
        rightBg.setCornerRadius(a.dp(16));
        rightBg.setStroke(Math.max(1, a.dp(1)), 0x2cffffff);
        right.setBackground(rightBg);

        FrameLayout qrFrame = new FrameLayout(a);
        qrFrame.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
        GradientDrawable whiteFrame = new GradientDrawable();
        whiteFrame.setColor(Color.WHITE);
        whiteFrame.setCornerRadius(a.dp(10));
        qrFrame.setBackground(whiteFrame);

        ImageView qrImage = new ImageView(a);
        qrImage.setTag(qrTag);
        qrImage.setContentDescription(qrCaption);
        Bitmap qrBmp = CrashReportDialog.renderQrBitmap(qrUrl, qrSize);
        if (qrBmp != null) {
            qrImage.setImageBitmap(qrBmp);
        }
        qrFrame.addView(qrImage, new FrameLayout.LayoutParams(qrSize, qrSize));
        right.addView(qrFrame, new LinearLayout.LayoutParams(-2, -2));

        TextView capTv = a.text(qrCaption, 12.5f, MainActivity.WHITE);
        capTv.setTypeface(null, Typeface.BOLD);
        capTv.setGravity(Gravity.CENTER);
        capTv.setPadding(0, a.dp(8), 0, 0);
        right.addView(capTv, new LinearLayout.LayoutParams(-2, -2));

        TextView urlTv = a.text(qrUrl, 10.5f, 0xb8cbd5e1);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setSingleLine(true);
        urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        urlTv.setMaxWidth(qrSize + a.dp(24));
        urlTv.setPadding(0, a.dp(3), 0, 0);
        right.addView(urlTv, new LinearLayout.LayoutParams(-2, -2));

        if (qrViewRef != null) qrViewRef[0] = qrImage;
        if (qrTitleRef != null) qrTitleRef[0] = capTv;
        if (qrUrlRef != null) qrUrlRef[0] = urlTv;
        return right;
    }

    private static LinearLayout buildInfoCard(
            MainActivity a, String label, String primary, String secondary, int accentColor) {
        LinearLayout card = a.vertical();
        card.setPadding(a.dp(13), a.dp(8), a.dp(13), a.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x1effffff);
        bg.setCornerRadius(a.dp(12));
        bg.setStroke(Math.max(1, a.dp(1)), 0x22ffffff);
        card.setBackground(bg);

        TextView labelTv = a.text(label, 11f, 0xb0cbd5e1);
        card.addView(labelTv);

        TextView primaryTv = a.text(primary, 14.5f, accentColor);
        primaryTv.setTypeface(null, Typeface.BOLD);
        primaryTv.setPadding(0, a.dp(2), 0, 0);
        card.addView(primaryTv);

        if (secondary != null && !secondary.isEmpty()) {
            TextView secTv = a.text(secondary, 11.5f, 0xd8e2e8f0);
            secTv.setLineSpacing(a.dp(2f), 1f);
            secTv.setPadding(0, a.dp(2), 0, 0);
            card.addView(secTv);
        }
        return card;
    }
}
