package com.pilipala.marcomovie;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Manages the top-level TV workspace switch between **Marco** (online subscriptions / curated home)
 * and **NAS** (fnOS 飞牛影视 + Emby personal media servers), launched by double-pressing {@link
 * KeyEvent#KEYCODE_MENU} anywhere on the TV Home screen.
 */
final class TvNasWorkspace {
    static final int MODE_MARCO = 0;
    static final int MODE_NAS = 1;

    private static final String PREFS_FILE = "tv_nas_workspace";
    private static final String KEY_MODE = "workspace_mode";
    private static final String KEY_ACTIVE_NAS_KEY = "active_nas_site_key";

    private TvNasWorkspace() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    static int getMode(Context ctx) {
        if (ctx == null) return MODE_MARCO;
        int m = prefs(ctx).getInt(KEY_MODE, MODE_MARCO);
        return m == MODE_NAS ? MODE_NAS : MODE_MARCO;
    }

    static boolean isNasMode(Context ctx) {
        return getMode(ctx) == MODE_NAS;
    }

    static void setMode(Context ctx, int mode) {
        if (ctx == null) return;
        prefs(ctx).edit().putInt(KEY_MODE, mode == MODE_NAS ? MODE_NAS : MODE_MARCO).apply();
    }

    static String getActiveNasSiteKey(Context ctx) {
        if (ctx == null) return "";
        String key = prefs(ctx).getString(KEY_ACTIVE_NAS_KEY, "");
        return key == null ? "" : key.trim();
    }

    static void setActiveNasSiteKey(Context ctx, String siteKey) {
        if (ctx == null) return;
        prefs(ctx)
                .edit()
                .putString(KEY_ACTIVE_NAS_KEY, siteKey == null ? "" : siteKey.trim())
                .apply();
    }

    static List<Cms.Site> collectAllNasSites(MainActivity a) {
        List<Cms.Site> out = new ArrayList<>();
        if (a == null || a.privateMode) return out;
        out.addAll(FnosAccounts.buildSites(a));
        Set<String> localEmbyKeys = a.getSharedPreferences("emby.accounts", 0).getAll().keySet();
        List<Cms.Site> cfgSites = a.config == null ? Collections.emptyList() : a.config.sites;
        for (Cms.Site emby : TvMediaLibraryPicker.embySites(cfgSites, localEmbyKeys)) {
            if (emby != null && localEmbyKeys.contains(emby.api)) {
                out.add(emby);
            }
        }
        return out;
    }

    static Cms.Site resolveActiveNasSite(MainActivity a) {
        List<Cms.Site> all = collectAllNasSites(a);
        if (all.isEmpty()) return null;
        String wanted = getActiveNasSiteKey(a);
        if (!wanted.isEmpty()) {
            for (Cms.Site s : all) {
                if (wanted.equals(s.key)) return s;
            }
        }
        return all.get(0);
    }

    static void enterNasMode(MainActivity a, Cms.Site preferredSite) {
        if (a == null || a.isFinishing()) return;
        if (preferredSite != null && preferredSite.key != null && !preferredSite.key.isEmpty()) {
            setActiveNasSiteKey(a, preferredSite.key);
        }
        setMode(a, MODE_NAS);
        if (a.back != null) a.back.clear();
        a.open(new MainActivity.Screen(a::home), false);
    }

    static void enterMarcoMode(MainActivity a) {
        if (a == null || a.isFinishing()) return;
        setMode(a, MODE_MARCO);
        if (a.back != null) a.back.clear();
        a.open(new MainActivity.Screen(a::home), false);
    }

    /**
     * Shows the resource library chooser dialog ({@code NAS} vs {@code Marco}), triggered by
     * double-pressing MENU anywhere on Home.
     */
    static Dialog showLibraryModeChooser(final MainActivity a) {
        if (a == null || a.isFinishing()) return null;
        if (a.privateMode) {
            a.toast("隐私空间暂不支持切换 NAS 媒体库");
            return null;
        }

        final boolean currentlyNas = isNasMode(a);
        final List<Cms.Site> nasSites = collectAllNasSites(a);
        final int fnosCount = FnosAccounts.list(a).size();
        final int embyCount = Math.max(0, nasSites.size() - fnosCount);

        final Dialog dialog =
                new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        if (dialog.getWindow() != null) {
            dialog.getWindow().getDecorView().setTag("app-dialog");
        }

        FrameLayout backdrop = new FrameLayout(a);
        backdrop.setTag("app-dialog");
        backdrop.setBackgroundColor(0xb804070d);
        backdrop.setClickable(true);
        backdrop.setOnClickListener(v -> dialog.dismiss());

        LinearLayout panel = a.vertical();
        panel.setTag("nas-marco-library-chooser");
        panel.setClickable(true);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        panel.setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(20));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(22), TvGlassTier.currentTier(a)));

        TextView titleTv = a.text("资源库选择", 21f, 0xfff5f5f7);
        titleTv.setTypeface(null, Typeface.BOLD);
        panel.addView(titleTv, new LinearLayout.LayoutParams(-1, -2));

        TextView subTv =
                a.text("在首页任意位置双击菜单键，随时切换本地 NAS 媒体库（飞牛影视 / Emby）或 Marco 在线资源库", 12.5f, 0xffaeb8c7);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = a.dp(4);
        subLp.bottomMargin = a.dp(16);
        panel.addView(subTv, subLp);

        LinearLayout cardsRow = a.row();
        cardsRow.setClipChildren(false);
        cardsRow.setClipToPadding(false);
        panel.addView(cardsRow, new LinearLayout.LayoutParams(-1, -2));

        String nasSubtitle;
        if (nasSites.isEmpty()) {
            nasSubtitle = "支持飞牛影视 (fnOS) 与 Emby · 点击立即添加连接";
        } else {
            nasSubtitle =
                    "已连接 "
                            + nasSites.size()
                            + " 个服务（飞牛影视 "
                            + fnosCount
                            + " · Emby "
                            + embyCount
                            + "）";
        }
        final LinearLayout nasCard =
                buildWorkspaceCard(
                        a,
                        "NAS 媒体库",
                        nasSubtitle,
                        currentlyNas ? "当前使用" : "海报墙 · 续播同步",
                        currentlyNas,
                        "library-choice-nas");
        final LinearLayout marcoCard =
                buildWorkspaceCard(
                        a,
                        "Marco 资源库",
                        "在线订阅源 · 豆瓣推荐 · 盘搜与多仓聚合",
                        !currentlyNas ? "当前使用" : "在线影视",
                        !currentlyNas,
                        "library-choice-marco");

        LinearLayout.LayoutParams leftCardLp = new LinearLayout.LayoutParams(0, a.dp(122), 1f);
        leftCardLp.rightMargin = a.dp(14);
        cardsRow.addView(nasCard, leftCardLp);
        cardsRow.addView(marcoCard, new LinearLayout.LayoutParams(0, a.dp(122), 1f));

        nasCard.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    if (nasSites.isEmpty()) {
                        TvFnosConnectDialog.show(
                                a,
                                null,
                                saved -> {
                                    if (saved != null) {
                                        enterNasMode(a, saved.toSite());
                                    }
                                });
                    } else {
                        enterNasMode(a, resolveActiveNasSite(a));
                    }
                });

        marcoCard.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    enterMarcoMode(a);
                });

        // Quick actions row: Add fnOS / Add Emby / Close
        LinearLayout quickRow = a.row();
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickRow.setClipChildren(false);
        quickRow.setClipToPadding(false);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(-1, -2);
        qrLp.topMargin = a.dp(16);
        panel.addView(quickRow, qrLp);

        Button addFnosBtn = buildSmallPill(a, "+ 添加飞牛影视 (fnOS)", "library-add-fnos");
        addFnosBtn.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    TvFnosConnectDialog.show(
                            a,
                            null,
                            saved -> {
                                if (saved != null) {
                                    enterNasMode(a, saved.toSite());
                                }
                            });
                });
        LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        afLp.rightMargin = a.dp(10);
        quickRow.addView(addFnosBtn, afLp);

        Button addEmbyBtn = buildSmallPill(a, "+ 连接 Emby", "library-add-emby");
        addEmbyBtn.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    TvEmbyConnectDialog.show(
                            a,
                            null,
                            saved -> {
                                if (saved != null) {
                                    enterNasMode(a, saved);
                                }
                            });
                });
        LinearLayout.LayoutParams aeLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        aeLp.rightMargin = a.dp(10);
        quickRow.addView(addEmbyBtn, aeLp);

        View spacer = new View(a);
        quickRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        Button closeBtn = buildSmallPill(a, "返回", "library-choice-close");
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        quickRow.addView(closeBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));

        int dialogW = Math.min(a.dp(720), Math.round(a.windowWidth() * 0.84f));
        backdrop.addView(panel, new FrameLayout.LayoutParams(dialogW, -2, Gravity.CENTER));
        dialog.setContentView(
                backdrop,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final TvDialogFocusCoordinator.Token token =
                TvDialogFocusCoordinator.captureAndRegister(a, dialog, null, "nas-marco-chooser");
        dialog.setOnDismissListener(
                d -> TvDialogFocusCoordinator.onDismiss(a, dialog, token, false));
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            win.getDecorView().setTag("app-dialog");
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            if (a.isTvDevice()) {
                win.getDecorView().setSystemUiVisibility(5894);
            }
        }
        TvDialogFocusCoordinator.ensureDialogInitialFocus(
                dialog, currentlyNas ? marcoCard : nasCard);
        return dialog;
    }

    private static LinearLayout buildWorkspaceCard(
            MainActivity a, String title, String desc, String badge, boolean active, String tag) {
        LinearLayout card = a.vertical();
        card.setTag(tag);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(14));
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(card, false);

        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(16));
        bg.setColor(active ? 0x3a2563eb : 0x1effffff);
        bg.setStroke(Math.max(1, a.dp(1.5f)), active ? 0xaa60a5fa : 0x2cffffff);
        card.setBackground(bg);

        LinearLayout top = a.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = a.text(title, 18f, 0xfff5f5f7);
        titleTv.setTypeface(null, Typeface.BOLD);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badgeTv = a.text(badge, 11f, active ? 0xff93c5fd : 0xffcbd5e1);
        badgeTv.setPadding(a.dp(8), a.dp(3), a.dp(8), a.dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(a.dp(10));
        badgeBg.setColor(active ? 0x443b82f6 : 0x22ffffff);
        badgeTv.setBackground(badgeBg);
        top.addView(badgeTv, new LinearLayout.LayoutParams(-2, -2));
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        TextView descTv = a.text(desc, 12.5f, 0xffcbd5e1);
        descTv.setMaxLines(2);
        descTv.setEllipsize(TextUtils.TruncateAt.END);
        descTv.setLineSpacing(a.dp(2), 1.12f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = a.dp(8);
        card.addView(descTv, dlp);

        card.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        bg.setColor(TvV17Theme.FOCUS);
                        bg.setStroke(0, Color.TRANSPARENT);
                        titleTv.setTextColor(0xff0b0e14);
                        descTv.setTextColor(0xff1e293b);
                        badgeTv.setTextColor(0xff0b0e14);
                        badgeBg.setColor(0x28000000);
                        float sc = a.reduced ? 1f : 1.025f;
                        card.animate()
                                .scaleX(sc)
                                .scaleY(sc)
                                .setDuration(a.reduced ? 0 : 120)
                                .start();
                    } else {
                        bg.setColor(active ? 0x3a2563eb : 0x1effffff);
                        bg.setStroke(Math.max(1, a.dp(1.5f)), active ? 0xaa60a5fa : 0x2cffffff);
                        titleTv.setTextColor(0xfff5f5f7);
                        descTv.setTextColor(0xffcbd5e1);
                        badgeTv.setTextColor(active ? 0xff93c5fd : 0xffcbd5e1);
                        badgeBg.setColor(active ? 0x443b82f6 : 0x22ffffff);
                        card.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(a.reduced ? 0 : 120)
                                .start();
                    }
                });
        return card;
    }

    private static Button buildSmallPill(MainActivity a, String label, String tag) {
        Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(12.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(a.dp(14), 0, a.dp(14), 0);
        b.setStateListAnimator(null);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(16));
        bg.setColor(0x24ffffff);
        b.setBackground(bg);
        b.setTextColor(0xfff5f5f7);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        bg.setColor(TvV17Theme.FOCUS);
                        b.setTextColor(0xff0b0e14);
                    } else {
                        bg.setColor(0x24ffffff);
                        b.setTextColor(0xfff5f5f7);
                    }
                });
        return b;
    }
}
