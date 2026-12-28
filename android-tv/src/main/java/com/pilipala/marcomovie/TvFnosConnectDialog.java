package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.net.URI;
import java.util.List;
import org.json.JSONObject;

/**
 * TV-friendly connection &amp; login dialog for fnOS built-in media service ({@code trim.media} /
 * 飞牛影视). Supports both direct LAN/domain URL login (default port {@code 5666}) and remote FN ID
 * OAuth via {@code 5ddd.com}.
 */
final class TvFnosConnectDialog {
    private static final String FN_CONNECT_HOST = "5ddd.com";
    private static final long FN_ID_TIMEOUT_MS = 90_000L;

    private TvFnosConnectDialog() {}

    static void show(
            final MainActivity a,
            final FnosAccounts.Account existing,
            final MainActivity.Done<FnosAccounts.Account> onConnected) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.notice("隐私空间中不可新增或修改飞牛影视媒体库");
            return;
        }

        final boolean[] busy = {false};
        final boolean[] alive = {true};
        final AppDialog[] dialogRef = {null};

        LinearLayout root = a.vertical();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(4));

        TextView subtitle =
                a.text(
                        "支持局域网/域名直连（默认端口 5666，例如 nas.local:5666 或 <NAS地址>:5666）或直接输入 FN ID 远程登录。",
                        12.5f,
                        0xffa6b3c6);
        subtitle.setLineSpacing(a.dp(3), 1.15f);
        root.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));

        final EditText addrEdit =
                makeInput(
                        a,
                        "服务器地址或 FN ID（如 nas.local:5666 / myfnid）",
                        existing != null
                                ? (!existing.fnId.isEmpty() ? existing.fnId : existing.baseUrl)
                                : "",
                        false,
                        true);
        addLabeledField(a, root, "NAS 地址 / FN ID", addrEdit);

        final EditText userEdit =
                makeInput(a, "飞牛 NAS 用户名", existing != null ? existing.username : "", false, false);
        addLabeledField(a, root, "账号", userEdit);

        final EditText passEdit =
                makeInput(a, "飞牛 NAS 密码", existing != null ? existing.password : "", true, false);
        addLabeledField(a, root, "密码", passEdit);

        final EditText nameEdit =
                makeInput(a, "可选，例如：客厅飞牛 NAS", existing != null ? existing.name : "", false, false);
        addLabeledField(a, root, "显示名称（可选）", nameEdit);

        final TextView statusTv = a.text("", 12.5f, 0xff93c5fd);
        statusTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = a.dp(10);
        root.addView(statusTv, stLp);

        LinearLayout actions = a.row();
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = a.dp(16);
        root.addView(actions, actLp);

        final Button submitBtn = makeActionBtn(a, "测试并登录", true);
        final Button deleteBtn = existing != null ? makeActionBtn(a, "删除", false) : null;
        final Button cancelBtn = makeActionBtn(a, "取消", false);

        if (deleteBtn != null) {
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-2, a.dp(40));
            dlp.rightMargin = a.dp(10);
            actions.addView(deleteBtn, dlp);
            deleteBtn.setOnClickListener(
                    v -> {
                        if (busy[0]) return;
                        FnosAccounts.remove(a, existing.id);
                        a.closeEngines();
                        a.toast("已移除飞牛影视：" + existing.displayName());
                        if (dialogRef[0] != null) dialogRef[0].dismiss();
                        notifyDone(onConnected, null);
                    });
        }

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, a.dp(40));
        slp.rightMargin = a.dp(10);
        actions.addView(submitBtn, slp);
        actions.addView(cancelBtn, new LinearLayout.LayoutParams(-2, a.dp(40)));

        cancelBtn.setOnClickListener(
                v -> {
                    if (dialogRef[0] != null) dialogRef[0].dismiss();
                });

        submitBtn.setOnClickListener(
                v -> {
                    if (busy[0] || !alive[0]) return;
                    final String rawAddr = String.valueOf(addrEdit.getText()).trim();
                    final String user = String.valueOf(userEdit.getText()).trim();
                    final String pass = String.valueOf(passEdit.getText());
                    final String displayName = String.valueOf(nameEdit.getText()).trim();

                    if (rawAddr.isEmpty()) {
                        showStatus(statusTv, "请先填写飞牛 NAS 地址（如 nas.local:5666）或 FN ID", true);
                        addrEdit.requestFocus();
                        return;
                    }
                    if (user.isEmpty() || pass.isEmpty()) {
                        showStatus(statusTv, "请填写飞牛影视账号和密码", true);
                        (user.isEmpty() ? userEdit : passEdit).requestFocus();
                        return;
                    }

                    final String detectedFnId = FnosClient.extractFnId(rawAddr);
                    if (!detectedFnId.isEmpty()) {
                        busy[0] = true;
                        submitBtn.setEnabled(false);
                        showStatus(
                                statusTv, "正在通过 FN ID (" + detectedFnId + ") 直连飞牛中继服务验证账号…", false);
                        a.worker.execute(
                                () -> {
                                    try {
                                        FnosClient.LoginSession sess =
                                                FnosClient.loginFnId(detectedFnId, user, pass);
                                        List<FnosClient.MediaDb> dbs =
                                                FnosClient.listMediaDbs(sess.baseUrl, sess.token);
                                        a.ui.post(
                                                () -> {
                                                    if (!alive[0] || a.isFinishing()) return;
                                                    FnosAccounts.Account saved =
                                                            saveAccount(
                                                                    a,
                                                                    existing,
                                                                    sess.baseUrl,
                                                                    detectedFnId,
                                                                    user,
                                                                    pass,
                                                                    sess.token,
                                                                    displayName);
                                                    busy[0] = false;
                                                    a.closeEngines();
                                                    a.toast(
                                                            "飞牛影视 FN ID 连接成功（"
                                                                    + dbs.size()
                                                                    + " 个媒体库）");
                                                    if (dialogRef[0] != null)
                                                        dialogRef[0].dismiss();
                                                    notifyDone(onConnected, saved);
                                                });
                                    } catch (final Exception err) {
                                        a.ui.post(
                                                () -> {
                                                    if (!alive[0] || a.isFinishing()) return;
                                                    busy[0] = false;
                                                    submitBtn.setEnabled(true);
                                                    String msg =
                                                            err.getMessage() == null
                                                                            || err.getMessage()
                                                                                    .trim()
                                                                                    .isEmpty()
                                                                    ? err.getClass().getSimpleName()
                                                                    : err.getMessage();
                                                    showStatus(statusTv, "FN ID 登录失败：" + msg, true);
                                                });
                                    }
                                });
                        return;
                    }

                    final String normalized = FnosClient.normalizeBaseUrl(rawAddr);
                    if (normalized.isEmpty()) {
                        showStatus(statusTv, "地址格式无效，请检查 IP/域名与端口", true);
                        addrEdit.requestFocus();
                        return;
                    }
                    busy[0] = true;
                    submitBtn.setEnabled(false);
                    showStatus(statusTv, "正在连接 " + normalized + " 并验证账号…", false);
                    a.worker.execute(
                            () -> {
                                try {
                                    FnosClient.LoginSession sess =
                                            FnosClient.loginSession(normalized, user, pass);
                                    List<FnosClient.MediaDb> dbs =
                                            FnosClient.listMediaDbs(sess.baseUrl, sess.token);
                                    a.ui.post(
                                            () -> {
                                                if (!alive[0] || a.isFinishing()) return;
                                                FnosAccounts.Account saved =
                                                        saveAccount(
                                                                a,
                                                                existing,
                                                                sess.baseUrl,
                                                                "",
                                                                user,
                                                                pass,
                                                                sess.token,
                                                                displayName);
                                                busy[0] = false;
                                                a.closeEngines();
                                                a.toast("飞牛影视连接成功（发现 " + dbs.size() + " 个媒体库）");
                                                if (dialogRef[0] != null) dialogRef[0].dismiss();
                                                notifyDone(onConnected, saved);
                                            });
                                } catch (final Exception err) {
                                    a.ui.post(
                                            () -> {
                                                if (!alive[0] || a.isFinishing()) return;
                                                busy[0] = false;
                                                submitBtn.setEnabled(true);
                                                String msg =
                                                        err.getMessage() == null
                                                                        || err.getMessage()
                                                                                .trim()
                                                                                .isEmpty()
                                                                ? err.getClass().getSimpleName()
                                                                : err.getMessage();
                                                showStatus(statusTv, "连接失败：" + msg, true);
                                            });
                                }
                            });
                });

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle(existing != null ? "编辑飞牛影视 (fnOS)" : "连接飞牛影视 (fnOS)")
                        .setView(root)
                        .create();
        dialogRef[0] = dialog;
        dialog.setOnDismissListener(d -> alive[0] = false);
        dialog.show();
        addrEdit.post(addrEdit::requestFocus);
    }

    private static void verifyAndPersist(
            MainActivity a,
            FnosAccounts.Account existing,
            String baseUrl,
            String fnId,
            String user,
            String pass,
            String token,
            String displayName,
            boolean[] busy,
            boolean[] alive,
            Button submitBtn,
            TextView statusTv,
            AppDialog[] dialogRef,
            MainActivity.Done<FnosAccounts.Account> onConnected) {
        a.worker.execute(
                () -> {
                    try {
                        List<FnosClient.MediaDb> dbs = FnosClient.listMediaDbs(baseUrl, token);
                        a.ui.post(
                                () -> {
                                    if (!alive[0] || a.isFinishing()) return;
                                    FnosAccounts.Account saved =
                                            saveAccount(
                                                    a,
                                                    existing,
                                                    baseUrl,
                                                    fnId,
                                                    user,
                                                    pass,
                                                    token,
                                                    displayName);
                                    busy[0] = false;
                                    a.closeEngines();
                                    a.toast("飞牛影视 FN ID 连接成功（" + dbs.size() + " 个媒体库）");
                                    if (dialogRef[0] != null) dialogRef[0].dismiss();
                                    notifyDone(onConnected, saved);
                                });
                    } catch (final Exception err) {
                        a.ui.post(
                                () -> {
                                    if (!alive[0] || a.isFinishing()) return;
                                    busy[0] = false;
                                    submitBtn.setEnabled(true);
                                    showStatus(
                                            statusTv,
                                            "FN ID 验证失败："
                                                    + (err.getMessage() != null
                                                            ? err.getMessage()
                                                            : err.getClass().getSimpleName()),
                                            true);
                                });
                    }
                });
    }

    private static void notifyDone(
            MainActivity.Done<FnosAccounts.Account> cb, FnosAccounts.Account saved) {
        if (cb == null) return;
        try {
            cb.accept(saved);
        } catch (Throwable ignored) {
        }
    }

    private static FnosAccounts.Account saveAccount(
            MainActivity a,
            FnosAccounts.Account existing,
            String baseUrl,
            String fnId,
            String user,
            String pass,
            String token,
            String displayName) {
        FnosAccounts.Account acct = existing != null ? existing : new FnosAccounts.Account();
        acct.baseUrl = FnosClient.normalizeBaseUrl(baseUrl);
        acct.fnId = fnId == null ? "" : fnId.trim();
        acct.username = user;
        acct.password = pass;
        acct.token = token;
        acct.name = displayName;
        return FnosAccounts.save(a, acct);
    }

    private static void addLabeledField(
            MainActivity a, LinearLayout parent, String label, EditText edit) {
        TextView lbl = a.text(label, 12.5f, 0xffd1d9e6);
        lbl.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = a.dp(10);
        lp.bottomMargin = a.dp(4);
        parent.addView(lbl, lp);
        parent.addView(TvQrInputHelper.wrap(a, edit, label), new LinearLayout.LayoutParams(-1, -2));
    }

    private static EditText makeInput(
            MainActivity a, String hint, String value, boolean password, boolean uriInput) {
        EditText et = new EditText(a);
        et.setHint(hint);
        et.setText(value == null ? "" : value);
        et.setTextColor(0xfff5f5f7);
        et.setHintTextColor(0x88aeb8c7);
        et.setTextSize(14f);
        et.setSingleLine(true);
        et.setMinimumHeight(a.dp(42));
        et.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        et.setInputType(
                password
                        ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                        : uriInput
                                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI)
                                : InputType.TYPE_CLASS_TEXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(10));
        bg.setColor(0x22ffffff);
        bg.setStroke(Math.max(1, a.dp(1)), 0x38ffffff);
        et.setBackground(bg);
        et.setOnFocusChangeListener(
                (v, focused) -> {
                    bg.setColor(focused ? 0x33ffffff : 0x22ffffff);
                    bg.setStroke(
                            focused ? Math.max(2, a.dp(2)) : Math.max(1, a.dp(1)),
                            focused ? TvV17Theme.FOCUS : 0x38ffffff);
                });
        return et;
    }

    private static Button makeActionBtn(MainActivity a, String text, boolean primary) {
        Button b = new Button(a);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(13.5f);
        b.setPadding(a.dp(18), 0, a.dp(18), 0);
        b.setStateListAnimator(null);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(18));
        bg.setColor(primary ? 0xff2563eb : 0x28ffffff);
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
                        bg.setColor(primary ? 0xff2563eb : 0x28ffffff);
                        b.setTextColor(0xfff5f5f7);
                    }
                });
        return b;
    }

    private static void showStatus(TextView tv, String msg, boolean error) {
        tv.setText(msg == null ? "" : msg);
        tv.setTextColor(error ? 0xfffca5a5 : 0xff93c5fd);
        tv.setVisibility(TextUtils.isEmpty(msg) ? View.GONE : View.VISIBLE);
    }

    // ==================== FN ID WebView OAuth (5ddd.com) ====================

    private interface FnIdCallback {
        void onSuccess(String resolvedBaseUrl, String token);

        void onError(String message);
    }

    private static void startFnIdOAuthLogin(
            final MainActivity a,
            final String fnId,
            final String username,
            final String password,
            final FnIdCallback callback) {
        final boolean[] done = {false};
        final String[] capturedBase = {""};
        final Dialog[] webDialog = {null};
        final WebView[] webViewRef = {null};
        final Runnable[] timeoutTask = {null};

        final Runnable cleanup =
                () -> {
                    if (timeoutTask[0] != null) a.ui.removeCallbacks(timeoutTask[0]);
                    if (webDialog[0] != null && webDialog[0].isShowing()) {
                        try {
                            webDialog[0].dismiss();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (webViewRef[0] != null) {
                        WebView wv = webViewRef[0];
                        webViewRef[0] = null;
                        try {
                            wv.stopLoading();
                            wv.removeJavascriptInterface("marcoFnosBridge");
                            wv.loadUrl("about:blank");
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (wv.getParent() instanceof ViewGroup) {
                                ((ViewGroup) wv.getParent()).removeView(wv);
                            }
                        } catch (Throwable ignored) {
                        }
                        try {
                            wv.destroy();
                        } catch (Throwable ignored) {
                        }
                    }
                };

        final Runnable failTimeout =
                () -> {
                    if (done[0]) return;
                    done[0] = true;
                    cleanup.run();
                    callback.onError("FN ID 连接超时，请检查 FN ID 是否正确或改用局域网 IP:5666 直连");
                };
        timeoutTask[0] = failTimeout;
        a.ui.postDelayed(failTimeout, FN_ID_TIMEOUT_MS);

        if (TvWebViewCompat.isDisabledByCrashGuard(a)) {
            done[0] = true;
            cleanup.run();
            callback.onError("系统 WebView 处于闪退保护状态，请在「设置 → 模块管理」重置后重试");
            return;
        }
        TvWebViewCompat.GuardToken wvGuard = null;
        try {
            wvGuard = TvWebViewCompat.acquireNativeGuard(a, "fnos_connect_webview");
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setCookie("https://" + FN_CONNECT_HOST, "mode=relay; path=/");
            if (Build.VERSION.SDK_INT >= 21) cm.flush();

            WebView wv = new WebView(a);
            TvWebViewCompat.applyLegacySafety(wv);
            webViewRef[0] = wv;
            WebSettings ws = wv.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setAllowFileAccess(false);
            ws.setAllowContentAccess(false);
            ws.setAllowFileAccessFromFileURLs(false);
            ws.setAllowUniversalAccessFromFileURLs(false);
            ws.setLoadWithOverviewMode(true);
            ws.setUseWideViewPort(true);

            wv.addJavascriptInterface(
                    new Object() {
                        @JavascriptInterface
                        public void onAuthCode(String code, String originUrl) {
                            a.ui.post(
                                    () -> {
                                        if (done[0]) return;
                                        String base = extractOrigin(originUrl);
                                        if (base.isEmpty() || isFnConnectOrigin(base)) {
                                            base = capturedBase[0];
                                        }
                                        if (code == null
                                                || code.trim().isEmpty()
                                                || base.isEmpty()
                                                || isFnConnectOrigin(base)) {
                                            return;
                                        }
                                        done[0] = true;
                                        cleanup.run();
                                        final String finalBase = base;
                                        final String finalCode = code.trim();
                                        a.worker.execute(
                                                () -> {
                                                    try {
                                                        String tk =
                                                                FnosClient.authWithCode(
                                                                        finalBase, finalCode);
                                                        a.ui.post(
                                                                () ->
                                                                        callback.onSuccess(
                                                                                finalBase, tk));
                                                    } catch (Exception e) {
                                                        tryDirectLoginFallback(
                                                                a, finalBase, username, password,
                                                                callback);
                                                    }
                                                });
                                    });
                        }
                    },
                    "marcoFnosBridge");

            wv.setWebViewClient(
                    new WebViewClient() {
                        @Override
                        public boolean shouldOverrideUrlLoading(WebView view, String url) {
                            return !isHttpOrHttpsUrl(url);
                        }

                        @Override
                        public boolean shouldOverrideUrlLoading(
                                WebView view, WebResourceRequest request) {
                            String url =
                                    request != null && request.getUrl() != null
                                            ? request.getUrl().toString()
                                            : null;
                            return !isHttpOrHttpsUrl(url);
                        }

                        @Override
                        public void onPageStarted(
                                WebView view, String url, android.graphics.Bitmap favicon) {
                            if (done[0] || !isHttpOrHttpsUrl(url)) return;
                            String origin = extractOrigin(url);
                            if (!origin.isEmpty() && !isFnConnectOrigin(origin)) {
                                capturedBase[0] = origin;
                                if (url.endsWith("/")
                                        || url.contains("/v/")
                                        || url.endsWith("/login")) {
                                    done[0] = true;
                                    cleanup.run();
                                    tryDirectLoginFallback(a, origin, username, password, callback);
                                    return;
                                }
                            }
                            if (url.contains("code=")) {
                                String code = extractQueryParam(url, "code");
                                String base =
                                        !origin.isEmpty() && !isFnConnectOrigin(origin)
                                                ? origin
                                                : capturedBase[0];
                                if (!code.isEmpty() && !base.isEmpty()) {
                                    done[0] = true;
                                    cleanup.run();
                                    final String finalBase = base;
                                    final String finalCode = code;
                                    a.worker.execute(
                                            () -> {
                                                try {
                                                    String tk =
                                                            FnosClient.authWithCode(
                                                                    finalBase, finalCode);
                                                    a.ui.post(
                                                            () ->
                                                                    callback.onSuccess(
                                                                            finalBase, tk));
                                                } catch (Exception e) {
                                                    tryDirectLoginFallback(
                                                            a, finalBase, username, password,
                                                            callback);
                                                }
                                            });
                                }
                            }
                        }

                        @Override
                        public void onPageFinished(WebView view, String url) {
                            if (done[0] || view == null || !isHttpOrHttpsUrl(url)) return;
                            String js =
                                    "(function(){"
                                            + "var u="
                                            + JSONObject.quote(username)
                                            + ";var p="
                                            + JSONObject.quote(password)
                                            + ";function setV(el,v){if(!el)return;var s=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;s.call(el,v);el.dispatchEvent(new Event('input',{bubbles:true}));}"
                                            + "if(location.href.indexOf('/login')>=0){setTimeout(function(){setV(document.getElementById('username'),u);setV(document.getElementById('password'),p);var b=document.querySelector('button[type=\"submit\"]');if(b)b.click();},250);}"
                                            + "if(location.href.indexOf('/signin')>=0){setTimeout(function(){var bs=document.querySelectorAll('button');for(var i=0;i<bs.length;i++){if((bs[i].innerText||'').indexOf('授权')>=0){bs[i].click();break;}}},250);}"
                                            + "if(!window.__marcoFnosHooked){window.__marcoFnosHooked=true;"
                                            + "var oOpen=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u2){this._u=u2;return oOpen.apply(this,arguments);};"
                                            + "var oSend=XMLHttpRequest.prototype.send;XMLHttpRequest.prototype.send=function(b2){var self=this;self.addEventListener('load',function(){try{if(self._u&&self._u.indexOf('authorize')>=0){var j=JSON.parse(self.responseText||'{}');var c=(j.data&&j.data.code)||j.code||'';if(c)marcoFnosBridge.onAuthCode(String(c),location.href);}}catch(e){}});return oSend.apply(this,arguments);};}"
                                            + "})();";
                            view.evaluateJavascript(js, null);
                        }
                    });

            Dialog d = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setCancelable(true);
            FrameLayout wrap = new FrameLayout(a);
            wrap.setBackgroundColor(0xd804070d);
            LinearLayout card = a.vertical();
            card.setBackground(
                    TvGlassTier.createLiquidPanel(a, a.dp(16), TvGlassTier.currentTier(a)));
            card.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(14));
            TextView tip = a.text("正在通过 FN ID (" + fnId + ") 跳转飞牛中继服务，按返回键取消…", 13f, 0xfff5f5f7);
            card.addView(tip, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, 0, 1f);
            wlp.topMargin = a.dp(10);
            card.addView(wv, wlp);
            wrap.addView(
                    card,
                    new FrameLayout.LayoutParams(
                            Math.round(a.windowWidth() * 0.78f),
                            Math.round(a.windowHeight() * 0.76f),
                            Gravity.CENTER));
            d.setContentView(
                    wrap,
                    new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
            d.setOnCancelListener(
                    di -> {
                        if (!done[0]) {
                            done[0] = true;
                            cleanup.run();
                            callback.onError("已取消 FN ID 登录");
                        }
                    });
            webDialog[0] = d;
            d.show();
            if (d.getWindow() != null) {
                d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                d.getWindow()
                        .setLayout(
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams.MATCH_PARENT);
            }
            wv.loadUrl("https://" + FN_CONNECT_HOST + "/" + fnId.trim());
        } catch (Throwable err) {
            if (TvWebViewCompat.isFatalWebViewThrowable(err)) {
                TvWebViewCompat.recordWebViewCrash(a, err.getMessage());
            }
            if (!done[0]) {
                done[0] = true;
                cleanup.run();
                callback.onError("设备 WebView 不可用，请改用局域网 IP:5666 直连");
            }
        } finally {
            if (wvGuard != null) wvGuard.close();
        }
    }

    private static void tryDirectLoginFallback(
            MainActivity a,
            String baseUrl,
            String username,
            String password,
            FnIdCallback callback) {
        a.worker.execute(
                () -> {
                    try {
                        String token = FnosClient.login(baseUrl, username, password);
                        a.ui.post(() -> callback.onSuccess(baseUrl, token));
                    } catch (Exception e) {
                        String msg =
                                e.getMessage() != null && !e.getMessage().isEmpty()
                                        ? e.getMessage()
                                        : "FN ID 登录失败，请改用局域网 IP:5666 直连";
                        a.ui.post(() -> callback.onError(msg));
                    }
                });
    }

    static boolean isHttpOrHttpsUrl(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    static boolean isFnConnectOrigin(String origin) {
        if (origin == null || origin.trim().isEmpty()) return false;
        try {
            URI u = URI.create(origin.trim());
            String host = u.getHost();
            if (host == null) return false;
            String lower = host.toLowerCase(java.util.Locale.ROOT);
            return FN_CONNECT_HOST.equals(lower) || lower.endsWith("." + FN_CONNECT_HOST);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String extractOrigin(String url) {
        if (!isHttpOrHttpsUrl(url)) return "";
        try {
            URI u = URI.create(url.trim());
            if (u.getRawUserInfo() != null) return "";
            String scheme =
                    u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return "";
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return "";
            int port = u.getPort();
            if (port > 65535) return "";
            return port > 0 ? (scheme + "://" + host + ":" + port) : (scheme + "://" + host);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String extractQueryParam(String url, String key) {
        if (url == null || key == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return "";
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }
}
