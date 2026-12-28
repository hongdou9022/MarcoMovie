package com.pilipala.marcomovie;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.pilipala.emby.EmbyLibrary;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * TV-dedicated unified Emby setup &amp; reconnect dialog strictly scoped to {@code android-tv}.
 *
 * <p>Defaults to a single-QR complete phone web form ({@link TvEmbyConnectServer}) with one-time
 * short-lived pairing, while providing a full TV-manual entry mode with explicit 4-way D-pad focus
 * wiring and zero per-field {@link TvQrInputHelper} buttons.
 */
final class TvEmbyConnectDialog {
    static final int ID_QR_REFRESH = 0x7f190101;
    static final int ID_QR_TO_MANUAL = 0x7f190102;
    static final int ID_QR_CANCEL = 0x7f190103;

    static final int ID_MANUAL_HTTP = 0x7f190104;
    static final int ID_MANUAL_HTTPS = 0x7f190105;
    static final int ID_MANUAL_HOST = 0x7f190106;
    static final int ID_MANUAL_PORT = 0x7f190107;
    static final int ID_MANUAL_PATH = 0x7f190108;
    static final int ID_MANUAL_USER = 0x7f190109;
    static final int ID_MANUAL_PASS = 0x7f19010a;
    static final int ID_MANUAL_NAME = 0x7f19010b;
    static final int ID_MANUAL_TO_QR = 0x7f19010c;
    static final int ID_MANUAL_SUBMIT = 0x7f19010d;
    static final int ID_MANUAL_CANCEL = 0x7f19010e;
    static final int ID_MANUAL_UA = 0x7f19010f;

    static final class FocusLinks {
        final int up;
        final int down;
        final int left;
        final int right;

        FocusLinks(int up, int down, int left, int right) {
            this.up = up;
            this.down = down;
            this.left = left;
            this.right = right;
        }
    }

    /** Pure-JVM focus graph for QR mode so automated tests can verify 100% D-pad reachability. */
    static Map<Integer, FocusLinks> qrFocusGraph() {
        Map<Integer, FocusLinks> g = new LinkedHashMap<>();
        g.put(
                ID_QR_REFRESH,
                new FocusLinks(ID_QR_REFRESH, ID_QR_REFRESH, ID_QR_REFRESH, ID_QR_TO_MANUAL));
        g.put(
                ID_QR_TO_MANUAL,
                new FocusLinks(ID_QR_TO_MANUAL, ID_QR_TO_MANUAL, ID_QR_REFRESH, ID_QR_CANCEL));
        g.put(
                ID_QR_CANCEL,
                new FocusLinks(ID_QR_CANCEL, ID_QR_CANCEL, ID_QR_TO_MANUAL, ID_QR_CANCEL));
        return Collections.unmodifiableMap(g);
    }

    /** Pure-JVM focus graph for TV manual mode so automated tests can verify 100% D-pad reachability. */
    static Map<Integer, FocusLinks> manualFocusGraph(boolean httpsActive) {
        int protoAnchor = httpsActive ? ID_MANUAL_HTTPS : ID_MANUAL_HTTP;
        Map<Integer, FocusLinks> g = new LinkedHashMap<>();
        g.put(
                ID_MANUAL_HTTP,
                new FocusLinks(ID_MANUAL_HTTP, ID_MANUAL_HOST, ID_MANUAL_HTTP, ID_MANUAL_HTTPS));
        g.put(
                ID_MANUAL_HTTPS,
                new FocusLinks(ID_MANUAL_HTTPS, ID_MANUAL_HOST, ID_MANUAL_HTTP, ID_MANUAL_HTTPS));
        g.put(
                ID_MANUAL_HOST,
                new FocusLinks(protoAnchor, ID_MANUAL_PORT, ID_MANUAL_HOST, ID_MANUAL_HOST));
        g.put(
                ID_MANUAL_PORT,
                new FocusLinks(ID_MANUAL_HOST, ID_MANUAL_USER, ID_MANUAL_PORT, ID_MANUAL_PATH));
        g.put(
                ID_MANUAL_PATH,
                new FocusLinks(ID_MANUAL_HOST, ID_MANUAL_PASS, ID_MANUAL_PORT, ID_MANUAL_PATH));
        g.put(
                ID_MANUAL_USER,
                new FocusLinks(ID_MANUAL_PORT, ID_MANUAL_NAME, ID_MANUAL_USER, ID_MANUAL_PASS));
        g.put(
                ID_MANUAL_PASS,
                new FocusLinks(ID_MANUAL_PATH, ID_MANUAL_NAME, ID_MANUAL_USER, ID_MANUAL_PASS));
        g.put(
                ID_MANUAL_NAME,
                new FocusLinks(ID_MANUAL_USER, ID_MANUAL_UA, ID_MANUAL_NAME, ID_MANUAL_NAME));
        g.put(
                ID_MANUAL_UA,
                new FocusLinks(ID_MANUAL_NAME, ID_MANUAL_SUBMIT, ID_MANUAL_UA, ID_MANUAL_UA));
        g.put(
                ID_MANUAL_TO_QR,
                new FocusLinks(ID_MANUAL_UA, ID_MANUAL_TO_QR, ID_MANUAL_TO_QR, ID_MANUAL_SUBMIT));
        g.put(
                ID_MANUAL_SUBMIT,
                new FocusLinks(ID_MANUAL_UA, ID_MANUAL_SUBMIT, ID_MANUAL_TO_QR, ID_MANUAL_CANCEL));
        g.put(
                ID_MANUAL_CANCEL,
                new FocusLinks(ID_MANUAL_UA, ID_MANUAL_CANCEL, ID_MANUAL_SUBMIT, ID_MANUAL_CANCEL));
        return Collections.unmodifiableMap(g);
    }

    static List<Integer> allQrControlIds() {
        return Arrays.asList(ID_QR_REFRESH, ID_QR_TO_MANUAL, ID_QR_CANCEL);
    }

    static List<Integer> allManualControlIds() {
        return Arrays.asList(
                ID_MANUAL_HTTP,
                ID_MANUAL_HTTPS,
                ID_MANUAL_HOST,
                ID_MANUAL_PORT,
                ID_MANUAL_PATH,
                ID_MANUAL_USER,
                ID_MANUAL_PASS,
                ID_MANUAL_NAME,
                ID_MANUAL_UA,
                ID_MANUAL_TO_QR,
                ID_MANUAL_SUBMIT,
                ID_MANUAL_CANCEL);
    }

    static int initialQrFocusId() {
        return ID_QR_TO_MANUAL;
    }

    static int initialManualFocusId(TvEmbyConnectServer.Prefill prefill) {
        if (prefill != null
                && prefill.reconnectMode
                && !prefill.host.isEmpty()
                && !prefill.username.isEmpty()) {
            return ID_MANUAL_PASS;
        }
        return ID_MANUAL_HOST;
    }

    static String resolveDisplayName(
            String requestedDisplayName, String existingSiteName, String username) {
        String req = requestedDisplayName == null ? "" : requestedDisplayName.trim();
        if (!req.isEmpty()) return req;
        String exist = existingSiteName == null ? "" : existingSiteName.trim();
        if (!exist.isEmpty()) return exist;
        String user = username == null ? "" : username.trim();
        return user.isEmpty() ? "Emby 媒体库" : "Emby · " + user;
    }

    private interface ConnectVerifier {
        TvEmbyConnectServer.ConnectResult verify(TvEmbyConnectServer.FormSubmission sub);
    }

    private TvEmbyConnectDialog() {}

    static void show(
            MainActivity a, Cms.Site existingSite, MainActivity.Done<Cms.Site> onConnected) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.notice("隐私空间中不可新增或修改 Emby 媒体库");
            return;
        }

        final SharedPreferences prefs = a.getSharedPreferences("emby.accounts", 0);
        String savedSessionRaw = "";
        if (existingSite != null
                && existingSite.api != null
                && existingSite.api.startsWith(EmbyLibrary.PREFIX)) {
            savedSessionRaw = prefs.getString(existingSite.api, "");
        }
        final TvEmbyConnectServer.Prefill initialPrefill =
                existingSite != null
                        ? TvEmbyConnectServer.Prefill.fromExisting(
                                existingSite.name, savedSessionRaw)
                        : TvEmbyConnectServer.Prefill.empty();

        final boolean[] alive = {true};
        final boolean[] useHttps = {initialPrefill.useHttps};
        final boolean[] busy = {false};
        final TvEmbyConnectServer[] serverRef = {null};
        final Runnable[] ttlExpiryTask = {null};
        final AppDialog[] dialogRef = {null};

        final LinearLayout root = a.vertical();
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // =========================================================================
        // 1. QR COMPLETE-CONFIGURATION PANE (Default highlighted entry)
        // =========================================================================
        final LinearLayout qrPane = a.vertical();
        qrPane.setClipChildren(false);
        qrPane.setClipToPadding(false);

        LinearLayout qrSplit = a.row();
        qrSplit.setClipChildren(false);
        qrSplit.setClipToPadding(false);
        qrSplit.setGravity(Gravity.CENTER_VERTICAL);

        // Left: QR Card
        LinearLayout qrLeft = a.vertical();
        qrLeft.setGravity(Gravity.CENTER_HORIZONTAL);
        final int qrSize = a.dp(176);
        final ImageView qrImage = new ImageView(a);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable qrFrame = new GradientDrawable();
        qrFrame.setColor(Color.WHITE);
        qrFrame.setCornerRadius(a.dp(14));
        qrImage.setBackground(qrFrame);
        qrImage.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
        qrLeft.addView(qrImage, new LinearLayout.LayoutParams(qrSize, qrSize));

        final TextView qrUrlView = a.text("", 11.5f, 0xff9ecbff);
        qrUrlView.setGravity(Gravity.CENTER);
        qrUrlView.setSingleLine(true);
        qrUrlView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(a.dp(208), -2);
        urlLp.topMargin = a.dp(8);
        qrLeft.addView(qrUrlView, urlLp);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(-2, -2);
        leftLp.rightMargin = a.dp(20);
        qrSplit.addView(qrLeft, leftLp);

        // Right: Steps + Live Status
        LinearLayout qrRight = a.vertical();
        qrRight.setClipChildren(false);
        qrRight.setClipToPadding(false);

        TextView qrHeadline =
                a.text(
                        initialPrefill.reconnectMode
                                ? "手机扫码一次重新连接「"
                                        + resolveDisplayName("", initialPrefill.displayName, "")
                                        + "」"
                                : "手机扫码，一页完成全部 Emby 配置",
                        15.5f,
                        Color.WHITE);
        qrHeadline.setTypeface(null, Typeface.BOLD);
        qrRight.addView(qrHeadline);
        a.gap(qrRight, 8);

        TextView qrSteps =
                a.text(
                        "1. 手机与电视连接同一 Wi-Fi，扫码打开完整配置页\n"
                                + "2. 一页填完协议、地址、端口、路径、账号和密码（支持直接粘贴完整网址）\n"
                                + "3. 提交后电视自动验证并保存；若密码或地址有误，手机页保留已填内容可直接修正重试",
                        12.5f,
                        0xffcfd6e4);
        qrSteps.setLineSpacing(0f, 1.3f);
        qrRight.addView(qrSteps);
        a.gap(qrRight, 10);

        TextView qrSecBadge = a.text("短时一次性配对（5 分钟有效 · 密码不写入二维码、网址或日志）", 11.5f, 0xff8fa3bf);
        qrRight.addView(qrSecBadge);
        a.gap(qrRight, 10);

        final TextView qrStatus = a.text("等待手机扫码打开配置页…", 13f, 0xff9ad0ff);
        qrStatus.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        qrStatus.setBackground(
                TvV17Surface.rounded(0x1f0a84ff, a.dp(10), 0x440a84ff, Math.max(1, a.dp(1))));
        qrRight.addView(qrStatus, new LinearLayout.LayoutParams(-1, -2));

        qrSplit.addView(qrRight, new LinearLayout.LayoutParams(0, -2, 1f));
        qrPane.addView(qrSplit, new LinearLayout.LayoutParams(-1, -2));
        a.gap(qrPane, 16);

        // QR Mode Bottom Action Row (explicit 4-way focus)
        LinearLayout qrActions = a.row();
        qrActions.setClipChildren(false);
        qrActions.setClipToPadding(false);
        qrActions.setGravity(Gravity.CENTER_VERTICAL);

        final Button qrRefreshBtn = buildTvButton(a, "刷新二维码", false, "emby-qr-refresh");
        qrRefreshBtn.setId(ID_QR_REFRESH);
        final Button qrToManualBtn = buildTvButton(a, "改为电视手动填写", true, "emby-qr-manual");
        qrToManualBtn.setId(ID_QR_TO_MANUAL);
        final Button qrCancelBtn = buildTvButton(a, "取消", false, "emby-qr-cancel");
        qrCancelBtn.setId(ID_QR_CANCEL);

        LinearLayout.LayoutParams actLp1 = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        actLp1.rightMargin = a.dp(10);
        LinearLayout.LayoutParams actLp2 = new LinearLayout.LayoutParams(0, a.dp(42), 1.35f);
        actLp2.rightMargin = a.dp(10);
        LinearLayout.LayoutParams actLp3 = new LinearLayout.LayoutParams(0, a.dp(42), 0.85f);
        qrActions.addView(qrRefreshBtn, actLp1);
        qrActions.addView(qrToManualBtn, actLp2);
        qrActions.addView(qrCancelBtn, actLp3);
        qrPane.addView(qrActions, new LinearLayout.LayoutParams(-1, -2));

        // =========================================================================
        // 2. TV MANUAL CONFIGURATION PANE (NO per-field TvQrInputHelper buttons!)
        // =========================================================================
        final LinearLayout manualPane = a.vertical();
        manualPane.setClipChildren(false);
        manualPane.setClipToPadding(false);
        manualPane.setVisibility(View.GONE);

        TextView manualSub =
                a.text("使用遥控器方向键切换字段，按确认键调出输入法。支持直接粘贴完整服务器网址，连接失败时保留已填内容。", 12f, 0xffb8c2d4);
        manualPane.addView(manualSub);
        a.gap(manualPane, 10);

        // Row 0: Protocol toggle
        LinearLayout protoRow = a.row();
        protoRow.setClipChildren(false);
        protoRow.setClipToPadding(false);
        final Button httpBtn = buildProtocolPill(a, "HTTP（默认端口 8096）", "emby-proto-http");
        httpBtn.setId(ID_MANUAL_HTTP);
        final Button httpsBtn = buildProtocolPill(a, "HTTPS（默认端口 443）", "emby-proto-https");
        httpsBtn.setId(ID_MANUAL_HTTPS);
        LinearLayout.LayoutParams pLp1 = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        pLp1.rightMargin = a.dp(10);
        protoRow.addView(httpBtn, pLp1);
        protoRow.addView(httpsBtn, new LinearLayout.LayoutParams(0, a.dp(38), 1f));
        manualPane.addView(protoRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(manualPane, 10);

        // Row 1: Server host / full URL
        final TvEmbyEditText hostInput =
                buildManualField(
                        a,
                        "服务器地址（域名、IP 或完整网址，如 emby.example）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        EditorInfo.IME_ACTION_NEXT,
                        "emby-field-host");
        hostInput.setId(ID_MANUAL_HOST);
        hostInput.setText(initialPrefill.host);
        manualPane.addView(hostInput, new LinearLayout.LayoutParams(-1, a.dp(42)));
        a.gap(manualPane, 8);

        // Row 2: Port | Path (2 columns)
        LinearLayout row2 = a.row();
        row2.setClipChildren(false);
        row2.setClipToPadding(false);
        final TvEmbyEditText portInput =
                buildManualField(
                        a,
                        initialPrefill.useHttps ? "端口（选填，默认 443）" : "端口（选填，默认 8096）",
                        InputType.TYPE_CLASS_NUMBER,
                        EditorInfo.IME_ACTION_NEXT,
                        "emby-field-port");
        portInput.setId(ID_MANUAL_PORT);
        portInput.setText(initialPrefill.port);
        final TvEmbyEditText pathInput =
                buildManualField(
                        a,
                        "路径前缀（选填，如 emby）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        EditorInfo.IME_ACTION_NEXT,
                        "emby-field-path");
        pathInput.setId(ID_MANUAL_PATH);
        pathInput.setText(initialPrefill.path);
        LinearLayout.LayoutParams colLeftLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        colLeftLp.rightMargin = a.dp(10);
        row2.addView(portInput, colLeftLp);
        row2.addView(pathInput, new LinearLayout.LayoutParams(0, a.dp(42), 1f));
        manualPane.addView(row2, new LinearLayout.LayoutParams(-1, -2));
        a.gap(manualPane, 8);

        // Row 3: Username | Password (2 columns)
        LinearLayout row3 = a.row();
        row3.setClipChildren(false);
        row3.setClipToPadding(false);
        final TvEmbyEditText userInput =
                buildManualField(
                        a,
                        "用户名",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                        EditorInfo.IME_ACTION_NEXT,
                        "emby-field-user");
        userInput.setId(ID_MANUAL_USER);
        userInput.setText(initialPrefill.username);
        final TvEmbyEditText passInput =
                buildManualField(
                        a,
                        "密码（如无密码可留空）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                        EditorInfo.IME_ACTION_DONE,
                        "emby-field-pass");
        passInput.setId(ID_MANUAL_PASS);
        LinearLayout.LayoutParams colLeftLp2 = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        colLeftLp2.rightMargin = a.dp(10);
        row3.addView(userInput, colLeftLp2);
        row3.addView(passInput, new LinearLayout.LayoutParams(0, a.dp(42), 1f));
        manualPane.addView(row3, new LinearLayout.LayoutParams(-1, -2));
        a.gap(manualPane, 8);

        // Row 4: Display Name (optional)
        final TvEmbyEditText nameInput =
                buildManualField(
                        a,
                        "媒体库显示名称（选填，留空自动命名）",
                        InputType.TYPE_CLASS_TEXT,
                        EditorInfo.IME_ACTION_NEXT,
                        "emby-field-name");
        nameInput.setId(ID_MANUAL_NAME);
        nameInput.setText(initialPrefill.displayName);
        manualPane.addView(nameInput, new LinearLayout.LayoutParams(-1, a.dp(42)));
        a.gap(manualPane, 8);

        // Row 4b: Custom User-Agent (optional, for UA-whitelisted Emby servers #318)
        final TvEmbyEditText uaInput =
                buildManualField(
                        a,
                        "自定义 User-Agent（选填，如 SenPlayer/5.6.0 或 Infuse-Direct/8.0）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        EditorInfo.IME_ACTION_DONE,
                        "emby-field-ua");
        uaInput.setId(ID_MANUAL_UA);
        uaInput.setText(initialPrefill.userAgent);
        manualPane.addView(uaInput, new LinearLayout.LayoutParams(-1, a.dp(42)));
        a.gap(manualPane, 8);

        final TextView manualStatus = a.text("", 12.5f, 0xffff9b95);
        manualStatus.setVisibility(View.GONE);
        manualPane.addView(manualStatus, new LinearLayout.LayoutParams(-1, -2));
        a.gap(manualPane, 10);

        // Row 5: Manual Actions (explicit 4-way focus)
        LinearLayout manualActions = a.row();
        manualActions.setClipChildren(false);
        manualActions.setClipToPadding(false);
        manualActions.setGravity(Gravity.CENTER_VERTICAL);

        final Button manualToQrBtn = buildTvButton(a, "返回扫码配置", false, "emby-manual-qr");
        manualToQrBtn.setId(ID_MANUAL_TO_QR);
        final Button manualSubmitBtn = buildTvButton(a, "连接并保存", true, "emby-manual-submit");
        manualSubmitBtn.setId(ID_MANUAL_SUBMIT);
        final Button manualCancelBtn = buildTvButton(a, "取消", false, "emby-manual-cancel");
        manualCancelBtn.setId(ID_MANUAL_CANCEL);

        LinearLayout.LayoutParams mActLp1 = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        mActLp1.rightMargin = a.dp(10);
        LinearLayout.LayoutParams mActLp2 = new LinearLayout.LayoutParams(0, a.dp(42), 1.35f);
        mActLp2.rightMargin = a.dp(10);
        LinearLayout.LayoutParams mActLp3 = new LinearLayout.LayoutParams(0, a.dp(42), 0.85f);
        manualActions.addView(manualToQrBtn, mActLp1);
        manualActions.addView(manualSubmitBtn, mActLp2);
        manualActions.addView(manualCancelBtn, mActLp3);
        manualPane.addView(manualActions, new LinearLayout.LayoutParams(-1, -2));

        root.addView(qrPane, new LinearLayout.LayoutParams(-1, -2));
        root.addView(manualPane, new LinearLayout.LayoutParams(-1, -2));

        // =========================================================================
        // 3. FOCUS WIRING & PROTOCOL STATE SYNC
        // =========================================================================
        final Map<Integer, View> qrViews = new LinkedHashMap<>();
        qrViews.put(ID_QR_REFRESH, qrRefreshBtn);
        qrViews.put(ID_QR_TO_MANUAL, qrToManualBtn);
        qrViews.put(ID_QR_CANCEL, qrCancelBtn);
        applyFocusGraph(qrViews, qrFocusGraph());

        final Map<Integer, View> manualViews = new LinkedHashMap<>();
        manualViews.put(ID_MANUAL_HTTP, httpBtn);
        manualViews.put(ID_MANUAL_HTTPS, httpsBtn);
        manualViews.put(ID_MANUAL_HOST, hostInput);
        manualViews.put(ID_MANUAL_PORT, portInput);
        manualViews.put(ID_MANUAL_PATH, pathInput);
        manualViews.put(ID_MANUAL_USER, userInput);
        manualViews.put(ID_MANUAL_PASS, passInput);
        manualViews.put(ID_MANUAL_NAME, nameInput);
        manualViews.put(ID_MANUAL_UA, uaInput);
        manualViews.put(ID_MANUAL_TO_QR, manualToQrBtn);
        manualViews.put(ID_MANUAL_SUBMIT, manualSubmitBtn);
        manualViews.put(ID_MANUAL_CANCEL, manualCancelBtn);

        final Runnable syncProtoUi =
                () -> {
                    styleProtocolPill(a, httpBtn, !useHttps[0], httpBtn.hasFocus());
                    styleProtocolPill(a, httpsBtn, useHttps[0], httpsBtn.hasFocus());
                    portInput.setHint(useHttps[0] ? "端口（选填，默认 443）" : "端口（选填，默认 8096）");
                    applyFocusGraph(manualViews, manualFocusGraph(useHttps[0]));
                };
        httpBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    styleProtocolPill(a, httpBtn, !useHttps[0], focused);
                    if (focused) keepVisible(v);
                });
        httpsBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    styleProtocolPill(a, httpsBtn, useHttps[0], focused);
                    if (focused) keepVisible(v);
                });
        httpBtn.setOnClickListener(
                v -> {
                    useHttps[0] = false;
                    syncProtoUi.run();
                });
        httpsBtn.setOnClickListener(
                v -> {
                    useHttps[0] = true;
                    syncProtoUi.run();
                });
        syncProtoUi.run();

        // Auto-split pasted full server URL in manual host field
        final Runnable trySplitManualHost =
                () -> {
                    TvEmbyConnectServer.ParsedAddress parsed =
                            TvEmbyConnectServer.parseServerInput(
                                    hostInput.getText().toString(), useHttps[0]);
                    if (parsed == null) return;
                    useHttps[0] = parsed.useHttps;
                    hostInput.setText(parsed.host);
                    hostInput.setSelection(parsed.host.length());
                    if (!parsed.port.isEmpty()) portInput.setText(parsed.port);
                    if (!parsed.path.isEmpty()) pathInput.setText(parsed.path);
                    syncProtoUi.run();
                };
        hostInput.onFocusLostHook = trySplitManualHost;

        // Wire effortless left/right grid jumps on 2-column fields when not actively typing in IME
        portInput.rightJumpTarget = pathInput;
        pathInput.leftJumpTarget = portInput;
        userInput.rightJumpTarget = passInput;
        passInput.leftJumpTarget = userInput;

        // =========================================================================
        // 4. SHARED VERIFY & PERSIST LOGIC (Preserves existing accounts/favorites/history)
        // =========================================================================
        final ConnectVerifier verifyAndSaveBlocking =
                sub -> {
                    String rawHost = sub.host;
                    if (rawHost.isEmpty()) {
                        return TvEmbyConnectServer.ConnectResult.failure("请输入 Emby 服务器地址");
                    }
                    if (sub.username.isEmpty()) {
                        return TvEmbyConnectServer.ConnectResult.failure("请输入 Emby 用户名");
                    }
                    String device = prefs.getString("device", "");
                    if (device == null || device.trim().isEmpty()) {
                        device = UUID.randomUUID().toString();
                        prefs.edit().putString("device", device).apply();
                    }
                    String accessToken = "";
                    try {
                        String address =
                                EmbyLibrary.composeServerAddress(
                                        sub.useHttps, rawHost, sub.port, sub.path);
                        JSONObject session =
                                EmbyEngine.loginWithOptionalUserAgent(
                                        address, sub.username, sub.password, device, sub.userAgent);
                        accessToken = session.optString("token", "");
                        // Store non-secret username & custom UA for future reconnect prefill; NEVER
                        // password.
                        session.put("username", sub.username);
                        if (!sub.userAgent.isEmpty()) {
                            session.put("userAgent", sub.userAgent);
                        }
                        String key = EmbyLibrary.accountKey(session);
                        String api = EmbyLibrary.PREFIX + key;
                        String finalName =
                                resolveDisplayName(
                                        sub.displayName, initialPrefill.displayName, sub.username);
                        JSONObject siteJson =
                                new JSONObject()
                                        .put("key", "emby_" + key)
                                        .put("name", finalName)
                                        .put("type", 1)
                                        .put("api", api);

                        CountDownLatch uiLatch = new CountDownLatch(1);
                        AtomicReference<String> uiErr = new AtomicReference<>(null);
                        AtomicReference<Cms.Site> savedSiteRef = new AtomicReference<>(null);
                        a.ui.post(
                                () -> {
                                    try {
                                        if (!alive[0] || a.isFinishing()) {
                                            uiErr.set("电视配置页面已关闭");
                                            return;
                                        }
                                        prefs.edit().putString(api, session.toString()).apply();
                                        Cms.Config parsedCfg =
                                                Cms.parseConfig(
                                                        new JSONObject()
                                                                .put(
                                                                        "sites",
                                                                        new JSONArray()
                                                                                .put(siteJson))
                                                                .toString(),
                                                        "");
                                        SourceController.mergeOrSaveConfig(a, parsedCfg, "", true);
                                        Cms.Site resolved = null;
                                        if (a.config != null && a.config.sites != null) {
                                            for (Cms.Site s : a.config.sites) {
                                                if (s != null && api.equals(s.api)) {
                                                    resolved = s;
                                                    break;
                                                }
                                            }
                                        }
                                        if (resolved == null && !parsedCfg.sites.isEmpty()) {
                                            resolved = parsedCfg.sites.get(0);
                                        }
                                        savedSiteRef.set(resolved);
                                        passInput.setText("");
                                        if (dialogRef[0] != null) dialogRef[0].dismiss();
                                        a.notice("已连接 Emby：" + finalName);
                                        if (onConnected != null && resolved != null) {
                                            try {
                                                onConnected.accept(resolved);
                                            } catch (Throwable ignoredCb) {
                                            }
                                        }
                                    } catch (Throwable ex) {
                                        uiErr.set(
                                                TvEmbyConnectServer.sanitizeSecret(
                                                        ex.getMessage() == null
                                                                ? "保存 Emby 配置失败"
                                                                : ex.getMessage(),
                                                        sub.password,
                                                        session.optString("token", "")));
                                    } finally {
                                        uiLatch.countDown();
                                    }
                                });
                        if (!uiLatch.await(12, TimeUnit.SECONDS)) {
                            return TvEmbyConnectServer.ConnectResult.failure("电视保存响应超时，请重试");
                        }
                        String saveError = uiErr.get();
                        if (saveError != null) {
                            return TvEmbyConnectServer.ConnectResult.failure(saveError);
                        }
                        return TvEmbyConnectServer.ConnectResult.success(finalName, "已连接并保存");
                    } catch (Throwable ex) {
                        String rawMsg =
                                ex.getMessage() != null && !ex.getMessage().trim().isEmpty()
                                        ? ex.getMessage().trim()
                                        : "连接 Emby 服务器失败，请检查地址与网络";
                        String safeMsg =
                                TvEmbyConnectServer.sanitizeSecret(
                                        rawMsg, sub.password, accessToken);
                        return TvEmbyConnectServer.ConnectResult.failure(safeMsg);
                    }
                };

        // =========================================================================
        // 5. EPHEMERAL QR SERVER START / REFRESH / SHUTDOWN
        // =========================================================================
        final Runnable stopQrServer =
                () -> {
                    if (ttlExpiryTask[0] != null) {
                        a.ui.removeCallbacks(ttlExpiryTask[0]);
                        ttlExpiryTask[0] = null;
                    }
                    if (serverRef[0] != null) {
                        try {
                            serverRef[0].close();
                        } catch (Throwable ignoredClose) {
                        }
                        serverRef[0] = null;
                    }
                };

        final Runnable startQrServer =
                () -> {
                    stopQrServer.run();
                    String lanIp = "";
                    try {
                        lanIp = PhoneConfigDialog.lanAddress();
                    } catch (Exception ignoredLan) {
                    }
                    if (lanIp == null || lanIp.trim().isEmpty()) {
                        qrImage.setImageBitmap(null);
                        qrUrlView.setText("未检测到局域网 IP");
                        setQrStatus(qrStatus, "未检测到局域网 Wi-Fi，请切换「改为电视手动填写」完成登录。", true, a);
                        return;
                    }
                    // Carry any non-secret fields currently in the manual form into the phone
                    // prefill
                    TvEmbyConnectServer.Prefill livePrefill =
                            new TvEmbyConnectServer.Prefill(
                                    initialPrefill.reconnectMode,
                                    nameInput.getText().toString(),
                                    useHttps[0],
                                    hostInput.getText().toString(),
                                    portInput.getText().toString(),
                                    pathInput.getText().toString(),
                                    userInput.getText().toString(),
                                    uaInput.getText().toString());
                    try {
                        TvEmbyConnectServer srv =
                                new TvEmbyConnectServer(
                                        lanIp,
                                        livePrefill,
                                        new TvEmbyConnectServer.Delegate() {
                                            @Override
                                            public void onPhonePaired() {
                                                a.ui.post(
                                                        () -> {
                                                            if (!alive[0]) return;
                                                            setQrStatus(
                                                                    qrStatus,
                                                                    "手机已扫码进入配置页，等待提交服务器与账号信息…",
                                                                    false,
                                                                    a);
                                                        });
                                            }

                                            @Override
                                            public void onVerificationStarted(
                                                    TvEmbyConnectServer.FormSubmission preview) {
                                                a.ui.post(
                                                        () -> {
                                                            if (!alive[0]) return;
                                                            // Mirror non-secret fields to manual
                                                            // draft in case user switches back
                                                            if (!preview.host.isEmpty()) {
                                                                useHttps[0] = preview.useHttps;
                                                                hostInput.setText(preview.host);
                                                                portInput.setText(preview.port);
                                                                pathInput.setText(preview.path);
                                                                userInput.setText(preview.username);
                                                                if (!preview.displayName
                                                                        .isEmpty()) {
                                                                    nameInput.setText(
                                                                            preview.displayName);
                                                                }
                                                                uaInput.setText(preview.userAgent);
                                                                syncProtoUi.run();
                                                            }
                                                            setQrStatus(
                                                                    qrStatus,
                                                                    "正在验证 Emby 连接（"
                                                                            + preview.host
                                                                            + "），请稍候…",
                                                                    false,
                                                                    a);
                                                        });
                                            }

                                            @Override
                                            public TvEmbyConnectServer.ConnectResult verifyAndSave(
                                                    TvEmbyConnectServer.FormSubmission sub) {
                                                TvEmbyConnectServer.ConnectResult res =
                                                        verifyAndSaveBlocking.verify(sub);
                                                if (!res.ok) {
                                                    a.ui.post(
                                                            () -> {
                                                                if (!alive[0]) return;
                                                                setQrStatus(
                                                                        qrStatus,
                                                                        "连接失败："
                                                                                + res.message
                                                                                + "（手机页已保留内容，可直接修正重试）",
                                                                        true,
                                                                        a);
                                                            });
                                                }
                                                return res;
                                            }
                                        });
                        serverRef[0] = srv;
                        String url = srv.url();
                        qrUrlView.setText(url);
                        Bitmap bmp = TvQrInputHelper.renderQrBitmap(url, qrSize);
                        qrImage.setImageBitmap(bmp);
                        setQrStatus(qrStatus, "等待手机扫码打开配置页…", false, a);
                        Runnable expire =
                                () -> {
                                    if (!alive[0]) return;
                                    stopQrServer.run();
                                    setQrStatus(qrStatus, "当前一次性二维码已过期，请点击「刷新二维码」重新生成。", true, a);
                                };
                        ttlExpiryTask[0] = expire;
                        a.ui.postDelayed(expire, TvEmbyConnectServer.DEFAULT_TTL_MS);
                    } catch (Exception ex) {
                        qrImage.setImageBitmap(null);
                        qrUrlView.setText("无法启动本地配对服务");
                        setQrStatus(qrStatus, "本地扫码服务启动失败，请使用「改为电视手动填写」。", true, a);
                    }
                };

        // =========================================================================
        // 6. MODE SWITCHING & BUTTON ACTIONS
        // =========================================================================
        final Runnable showManualMode =
                () -> {
                    stopQrServer.run();
                    qrPane.setVisibility(View.GONE);
                    manualPane.setVisibility(View.VISIBLE);
                    int targetId = initialManualFocusId(initialPrefill);
                    View target = manualViews.get(targetId);
                    if (target != null) {
                        target.post(
                                () -> {
                                    if (alive[0]) target.requestFocus();
                                });
                    }
                };

        final Runnable showQrMode =
                () -> {
                    hideIme(a, manualPane);
                    manualPane.setVisibility(View.GONE);
                    qrPane.setVisibility(View.VISIBLE);
                    startQrServer.run();
                    qrToManualBtn.post(
                            () -> {
                                if (alive[0]) qrToManualBtn.requestFocus();
                            });
                };

        qrRefreshBtn.setOnClickListener(v -> startQrServer.run());
        qrToManualBtn.setOnClickListener(v -> showManualMode.run());
        qrCancelBtn.setOnClickListener(
                v -> {
                    if (dialogRef[0] != null) dialogRef[0].dismiss();
                });

        manualToQrBtn.setOnClickListener(v -> showQrMode.run());
        manualCancelBtn.setOnClickListener(
                v -> {
                    if (dialogRef[0] != null) dialogRef[0].dismiss();
                });

        manualSubmitBtn.setOnClickListener(
                v -> {
                    if (busy[0]) return;
                    trySplitManualHost.run();
                    String h = hostInput.getText().toString().trim();
                    String u = userInput.getText().toString().trim();
                    if (h.isEmpty()) {
                        showManualStatus(manualStatus, "请输入 Emby 服务器地址", true);
                        hostInput.requestFocus();
                        return;
                    }
                    if (u.isEmpty()) {
                        showManualStatus(manualStatus, "请输入 Emby 用户名", true);
                        userInput.requestFocus();
                        return;
                    }
                    hideIme(a, manualPane);
                    final TvEmbyConnectServer.FormSubmission sub =
                            new TvEmbyConnectServer.FormSubmission(
                                    nameInput.getText().toString(),
                                    useHttps[0],
                                    h,
                                    portInput.getText().toString(),
                                    pathInput.getText().toString(),
                                    u,
                                    passInput.getText().toString(),
                                    uaInput.getText().toString());
                    busy[0] = true;
                    manualSubmitBtn.setEnabled(false);
                    manualSubmitBtn.setText("正在连接…");
                    showManualStatus(manualStatus, "正在验证 Emby 服务器连接…", false);
                    new Thread(
                                    () -> {
                                        TvEmbyConnectServer.ConnectResult res =
                                                verifyAndSaveBlocking.verify(sub);
                                        if (!res.ok) {
                                            a.ui.post(
                                                    () -> {
                                                        busy[0] = false;
                                                        if (!alive[0]) return;
                                                        manualSubmitBtn.setEnabled(true);
                                                        manualSubmitBtn.setText("连接并保存");
                                                        showManualStatus(
                                                                manualStatus, res.message, true);
                                                        manualSubmitBtn.requestFocus();
                                                    });
                                        }
                                    },
                                    "tv-emby-manual-login")
                            .start();
                });

        // =========================================================================
        // 7. BUILD & SHOW DIALOG
        // =========================================================================
        String dialogTitle = initialPrefill.reconnectMode ? "重新连接 Emby" : "连接 Emby";
        AppDialog dlg =
                new AppDialog.Builder(a).setTitle(dialogTitle).setWide(true).setView(root).create();
        dialogRef[0] = dlg;
        dlg.setOnDismissListener(
                d -> {
                    alive[0] = false;
                    stopQrServer.run();
                    passInput.setText("");
                    if (a.getWindow() != null) {
                        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                });
        if (a.getWindow() != null) {
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        startQrServer.run();
        dlg.show();
        qrToManualBtn.post(
                () -> {
                    if (alive[0] && qrPane.getVisibility() == View.VISIBLE) {
                        qrToManualBtn.requestFocus();
                    }
                });
    }

    private static void applyFocusGraph(Map<Integer, View> views, Map<Integer, FocusLinks> graph) {
        for (Map.Entry<Integer, FocusLinks> entry : graph.entrySet()) {
            View v = views.get(entry.getKey());
            if (v == null) continue;
            FocusLinks links = entry.getValue();
            v.setNextFocusUpId(links.up);
            v.setNextFocusDownId(links.down);
            v.setNextFocusLeftId(links.left);
            v.setNextFocusRightId(links.right);
        }
    }

    private static void setQrStatus(TextView view, String text, boolean error, MainActivity a) {
        view.setText(text);
        if (error) {
            view.setTextColor(0xffffb3ae);
            view.setBackground(
                    TvV17Surface.rounded(0x28ff453a, a.dp(10), 0x66ff453a, Math.max(1, a.dp(1))));
        } else {
            view.setTextColor(0xff9ad0ff);
            view.setBackground(
                    TvV17Surface.rounded(0x1f0a84ff, a.dp(10), 0x440a84ff, Math.max(1, a.dp(1))));
        }
    }

    private static void showManualStatus(TextView view, String text, boolean error) {
        view.setVisibility(View.VISIBLE);
        view.setText(text);
        view.setTextColor(error ? 0xffff9b95 : 0xff9ad0ff);
    }

    private static Button buildTvButton(MainActivity a, String text, boolean primary, String tag) {
        final Button b = new Button(a);
        b.setTag(tag);
        b.setTag(AppDialog.TAG_BUTTON_OPT_OUT, Boolean.TRUE);
        b.setText(text);
        b.setAllCaps(false);
        b.setIncludeFontPadding(false);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(13.5f);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(a.dp(14), 0, a.dp(14), 0);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setStateListAnimator(null);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        styleActionButton(a, b, primary, false);
        b.setOnFocusChangeListener(
                (v, focused) -> {
                    styleActionButton(a, b, primary, focused);
                    if (focused) keepVisible(v);
                });
        return b;
    }

    private static void styleActionButton(
            MainActivity a, Button b, boolean primary, boolean focused) {
        if (focused) FocusMotion.unclipAncestors(b);
        if (focused) {
            b.setTextColor(0xff0b0e14);
            b.setBackground(
                    TvV17Surface.rounded(
                            TvV17Theme.FOCUS, a.dp(12), Color.WHITE, Math.max(2, a.dp(2))));
            b.setScaleX(1.03f);
            b.setScaleY(1.03f);
        } else {
            b.setTextColor(primary ? Color.WHITE : 0xebf5f5f7);
            b.setBackground(
                    TvV17Surface.rounded(
                            primary ? 0xff0a84ff : 0x24ffffff,
                            a.dp(12),
                            primary ? 0x55ffffff : 0x33ffffff,
                            Math.max(1, a.dp(1))));
            b.setScaleX(1.0f);
            b.setScaleY(1.0f);
        }
    }

    private static Button buildProtocolPill(MainActivity a, String text, String tag) {
        final Button b = new Button(a);
        b.setTag(tag);
        b.setTag(AppDialog.TAG_BUTTON_OPT_OUT, Boolean.TRUE);
        b.setText(text);
        b.setAllCaps(false);
        b.setIncludeFontPadding(false);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextSize(13f);
        b.setSingleLine(true);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setStateListAnimator(null);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        return b;
    }

    private static void styleProtocolPill(
            MainActivity a, Button b, boolean active, boolean focused) {
        if (focused) FocusMotion.unclipAncestors(b);
        if (active && focused) {
            b.setTextColor(Color.WHITE);
            b.setBackground(
                    TvV17Surface.rounded(
                            0xff0a84ff, a.dp(12), Color.WHITE, Math.max(2, a.dp(2.5f))));
            b.setScaleX(1.03f);
            b.setScaleY(1.03f);
        } else if (active) {
            b.setTextColor(Color.WHITE);
            b.setBackground(
                    TvV17Surface.rounded(0xff0a84ff, a.dp(12), 0x55ffffff, Math.max(1, a.dp(1))));
            b.setScaleX(1.0f);
            b.setScaleY(1.0f);
        } else if (focused) {
            b.setTextColor(0xff0b0e14);
            b.setBackground(
                    TvV17Surface.rounded(
                            TvV17Theme.FOCUS, a.dp(12), Color.WHITE, Math.max(2, a.dp(2))));
            b.setScaleX(1.03f);
            b.setScaleY(1.03f);
        } else {
            b.setTextColor(0xdcf5f5f7);
            b.setBackground(
                    TvV17Surface.rounded(0x1fffffff, a.dp(12), 0x33ffffff, Math.max(1, a.dp(1))));
            b.setScaleX(1.0f);
            b.setScaleY(1.0f);
        }
    }

    private static TvEmbyEditText buildManualField(
            MainActivity a, String hint, int inputType, int imeAction, String tag) {
        final TvEmbyEditText field = new TvEmbyEditText(a);
        field.setTag(tag);
        // Opt out of AppDialog's automatic EditText pass so this dialog owns focus, IME restore,
        // and explicit zero-QR styling cleanly.
        field.setTag(AppDialog.TAG_EDIT_STYLED, Boolean.TRUE);
        field.setSingleLine(true);
        field.setInputType(inputType);
        field.setImeOptions(imeAction | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setHint(hint);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(0x8aebebf5);
        field.setTextSize(13.5f);
        field.setPadding(a.dp(13), 0, a.dp(13), 0);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setLongClickable(false);
        field.setTextIsSelectable(false);
        UiCompat.setDefaultFocusHighlightEnabled(field, false);
        UiCompat.setShowSoftInputOnFocus(field, false);
        styleField(a, field, false);

        field.setOnClickListener(
                v -> {
                    field.imeEditing = true;
                    UiCompat.setShowSoftInputOnFocus(field, true);
                    field.requestFocus();
                    try {
                        InputMethodManager imm =
                                (InputMethodManager)
                                        a.getSystemService(MainActivity.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
                    } catch (Throwable ignored) {
                    }
                });
        field.setOnEditorActionListener(
                (v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_DONE
                            || actionId == EditorInfo.IME_ACTION_NEXT
                            || actionId == EditorInfo.IME_ACTION_GO) {
                        field.imeEditing = false;
                        UiCompat.setShowSoftInputOnFocus(field, false);
                        hideIme(a, field);
                        if (field.onFocusLostHook != null) field.onFocusLostHook.run();
                        field.post(field::requestFocus);
                        return true;
                    }
                    return false;
                });
        field.setOnFocusChangeListener(
                (v, focused) -> {
                    if (!focused) {
                        field.imeEditing = false;
                        UiCompat.setShowSoftInputOnFocus(field, false);
                        if (field.onFocusLostHook != null) field.onFocusLostHook.run();
                    } else {
                        keepVisible(v);
                    }
                    styleField(a, field, focused);
                });
        return field;
    }

    private static void styleField(MainActivity a, EditText field, boolean focused) {
        field.setBackground(
                TvV17Surface.rounded(
                        focused ? 0xff2f384b : 0xff212633,
                        a.dp(11),
                        focused ? Color.WHITE : 0x36ffffff,
                        Math.max(1, a.dp(focused ? 2f : 1f))));
    }

    private static void keepVisible(View v) {
        v.post(
                () -> {
                    if (v.getWidth() > 0 && v.getHeight() > 0) {
                        v.requestRectangleOnScreen(
                                new Rect(0, 0, v.getWidth(), v.getHeight()), false);
                    }
                });
    }

    private static void hideIme(MainActivity a, View anchor) {
        try {
            InputMethodManager imm =
                    (InputMethodManager) a.getSystemService(MainActivity.INPUT_METHOD_SERVICE);
            if (imm != null && anchor != null && anchor.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * TV-remote-friendly {@link EditText} that restores visible focus onto itself when the soft
     * keyboard is dismissed via Back, and allows direct 1-click Left/Right grid jumps between paired
     * fields when the user is navigating (not actively editing with IME).
     */
    private static final class TvEmbyEditText extends EditText {
        boolean imeEditing;
        View leftJumpTarget;
        View rightJumpTarget;
        Runnable onFocusLostHook;

        TvEmbyEditText(MainActivity context) {
            super(context);
        }

        @Override
        public boolean onKeyPreIme(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_BACK
                    && imeEditing
                    && event.getAction() == KeyEvent.ACTION_UP) {
                imeEditing = false;
                UiCompat.setShowSoftInputOnFocus(this, false);
                try {
                    InputMethodManager imm =
                            (InputMethodManager)
                                    getContext()
                                            .getSystemService(MainActivity.INPUT_METHOD_SERVICE);
                    if (imm != null && getWindowToken() != null) {
                        imm.hideSoftInputFromWindow(getWindowToken(), 0);
                    }
                } catch (Throwable ignored) {
                }
                post(this::requestFocus);
                return true;
            }
            return super.onKeyPreIme(keyCode, event);
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (!imeEditing) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && rightJumpTarget != null) {
                    rightJumpTarget.requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && leftJumpTarget != null) {
                    leftJumpTarget.requestFocus();
                    return true;
                }
            }
            return super.onKeyDown(keyCode, event);
        }
    }
}
