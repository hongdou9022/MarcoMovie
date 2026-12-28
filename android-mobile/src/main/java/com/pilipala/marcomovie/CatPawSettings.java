package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.catpaw.CatPawHost;

/** Explicit local settings entry; the source owns its login and configuration UI. */
final class CatPawSettings {
    static boolean available(MainActivity a) {
        if (a.config == null) return false;
        for (Cms.Site site : a.config.sites) if (site.api.startsWith("catpaw://")) return true;
        return false;
    }

    static void choose(MainActivity a) {
        java.util.LinkedHashMap<String, Cms.Site> bundles = new java.util.LinkedHashMap<>();
        if (a.config == null) return;
        for (Cms.Site site : a.config.sites)
            if (site.api.startsWith("catpaw://"))
                bundles.put(android.net.Uri.parse(site.api).getHost(), site);
        java.util.ArrayList<Cms.Site> sites = new java.util.ArrayList<>(bundles.values());
        if (sites.isEmpty()) return;
        if (sites.size() == 1) {
            open(a, sites.get(0));
            return;
        }
        String[] names = new String[sites.size()];
        for (int i = 0; i < names.length; i++) names[i] = sites.get(i).name;
        if (!a.isTvDevice()) {
            MobileBottomSheet.showPicker(
                    a,
                    "选择 CatPaw 订阅",
                    "打开订阅内置网页配置面板",
                    names,
                    -1,
                    index -> open(a, sites.get(index)));
            return;
        }
        new AppDialog.Builder(a)
                .setTitle("选择 CatPaw 订阅")
                .wrapChoices()
                .setItems(names, (dialog, index) -> open(a, sites.get(index)))
                .show();
    }

    static void open(MainActivity a, Cms.Site site) {
        final boolean tv = a.isTvDevice();
        if (tv) {
            a.notice("正在打开 CatPaw 本机配置");
        } else {
            a.toast("正在打开 CatPaw 配置…");
        }
        a.worker.execute(
                () -> {
                    try {
                        String address = new CatPawHost(a).settings(site.api);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed()) return;
                                    Dialog dialog = new Dialog(a);
                                    if (!tv) {
                                        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
                                    }
                                    if (dialog.getWindow() != null) {
                                        dialog.getWindow()
                                                .getDecorView()
                                                .setTag(
                                                        tv
                                                                ? "app-dialog"
                                                                : MobileBottomSheet.DRAWER_TAG);
                                    }
                                    LinearLayout page = a.vertical();
                                    if (tv) {
                                        page.setBackgroundColor(MainActivity.DARK);
                                        page.addView(
                                                a.navButton(
                                                        "返回 · CatPaw 配置",
                                                        "catpaw-settings-back",
                                                        dialog::dismiss));
                                    } else {
                                        MobileTheme.Palette p = MobileTheme.of(a);
                                        page.setBackgroundColor(p.bgCanvas);
                                        LinearLayout bar = a.row();
                                        bar.setGravity(Gravity.CENTER_VERTICAL);
                                        bar.setBackgroundColor(p.bgCard);
                                        bar.setPadding(
                                                a.dp(14),
                                                a.statusBarHeight() + a.dp(10),
                                                a.dp(14),
                                                a.dp(12));
                                        FrameLayout backBtn = new FrameLayout(a);
                                        backBtn.setTag("catpaw-settings-back");
                                        backBtn.setBackground(MobileTheme.subtleBg(a, 999));
                                        MobileIcons.IconView backIc =
                                                MobileIcons.create(
                                                        a, MobileIcons.IC_BACK, 18f, p.textPrimary);
                                        backIc.setStrokeWidthUnits(2.2f);
                                        backBtn.addView(
                                                backIc,
                                                new FrameLayout.LayoutParams(
                                                        a.dp(18), a.dp(18), Gravity.CENTER));
                                        MobileMotion.bindPress(backBtn, 0.90f);
                                        backBtn.setOnClickListener(v -> dialog.dismiss());
                                        LinearLayout.LayoutParams bLp =
                                                new LinearLayout.LayoutParams(a.dp(36), a.dp(36));
                                        bLp.rightMargin = a.dp(12);
                                        bar.addView(backBtn, bLp);

                                        TextView titleTv =
                                                a.text(
                                                        "CatPaw 配置 · " + site.name,
                                                        16f,
                                                        p.textPrimary);
                                        titleTv.setTypeface(null, Typeface.BOLD);
                                        titleTv.setSingleLine(true);
                                        titleTv.setEllipsize(TextUtils.TruncateAt.END);
                                        bar.addView(
                                                titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

                                        TextView doneBtn = a.text("完成", 14f, p.accent);
                                        doneBtn.setTypeface(null, Typeface.BOLD);
                                        doneBtn.setPadding(a.dp(10), a.dp(6), a.dp(6), a.dp(6));
                                        MobileMotion.bindPress(doneBtn, 0.92f);
                                        doneBtn.setOnClickListener(v -> dialog.dismiss());
                                        bar.addView(doneBtn);
                                        page.addView(bar, new LinearLayout.LayoutParams(-1, -2));

                                        android.view.View sep = new android.view.View(a);
                                        sep.setBackgroundColor(p.hairline);
                                        page.addView(
                                                sep,
                                                new LinearLayout.LayoutParams(
                                                        -1, MobileTheme.hairlinePx(a)));
                                    }
                                    final WebView web;
                                    try {
                                        web = new WebView(a);
                                        web.getSettings().setJavaScriptEnabled(true);
                                        web.getSettings().setDomStorageEnabled(true);
                                        web.getSettings().setAllowFileAccess(false);
                                        web.getSettings().setAllowContentAccess(false);
                                        web.setWebViewClient(createWebViewClient(dialog));
                                    } catch (Throwable unavailable) {
                                        AppLog.w(
                                                "CatPawSettings",
                                                "System WebView unavailable",
                                                unavailable);
                                        a.notice("当前系统缺少 WebView 组件，无法打开本机网页配置");
                                        return;
                                    }
                                    page.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
                                    dialog.setContentView(page);
                                    dialog.setOnDismissListener(
                                            d -> {
                                                try {
                                                    web.stopLoading();
                                                    web.loadUrl("about:blank");
                                                    if (web.getParent() instanceof ViewGroup) {
                                                        ((ViewGroup) web.getParent())
                                                                .removeView(web);
                                                    }
                                                    web.destroy();
                                                } catch (Throwable ignored) {
                                                }
                                            });
                                    dialog.show();
                                    if (dialog.getWindow() != null) {
                                        dialog.getWindow()
                                                .setLayout(
                                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                                        ViewGroup.LayoutParams.MATCH_PARENT);
                                    }
                                    web.loadUrl(address);
                                });
                    } catch (Exception failure) {
                        a.ui.post(() -> a.notice("无法打开本机配置，请确认 CatPaw 订阅已成功导入"));
                    }
                });
    }

    private static WebViewClient createWebViewClient(Dialog dialog) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Api26CatPawClient(dialog);
        }
        return new BaseCatPawClient();
    }

    private static class BaseCatPawClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            String scheme = android.net.Uri.parse(url).getScheme();
            return !"https".equals(scheme) && !"http".equals(scheme);
        }
    }

    private static final class Api26CatPawClient extends BaseCatPawClient {
        private final Dialog dialog;

        Api26CatPawClient(Dialog dialog) {
            this.dialog = dialog;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            try {
                if (dialog != null && dialog.isShowing()) {
                    dialog.dismiss();
                }
            } catch (Throwable ignored) {
            }
            return true;
        }
    }
}
