package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.Checkable;
import android.widget.CheckedTextView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Runtime iOS Liquid Glass theme and zero-overflow layout normalizer for third-party spider /
 * ConfigCenter dialogs (e.g. Pan.java LoginShow, QR scan dialogs, Cookie prompts, and netdisk
 * priority pickers). Styles Android host views without modifying or unwrapping any plugin binary,
 * and never mutates view tags.
 */
final class PluginDialogStyler {
    private static final class MainHolder {
        static final Handler INSTANCE = new Handler(Looper.getMainLooper());
    }

    private static Handler mainHandler() {
        return MainHolder.INSTANCE;
    }

    private static final Set<View> STYLED_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_CARD_ROOTS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_DRIVE_ROWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_BUTTON_ROWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_LIST_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_LIST_ITEMS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> AUTO_FORWARDED_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, Long> AUTO_FORWARDED_AT_MS = new WeakHashMap<>();
    private static final Set<View> CAPTURED_QR_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> COMPACTED_QR_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> SCROLL_WRAPPED_CARDS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> WIDE_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> BOUNDS_ENFORCED_CARDS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, Integer> DECOR_STRUCTURAL_HASH = new WeakHashMap<>();
    private static final Set<Object> SUPPRESSED_PLAYBACK_QR_WINDOWS =
            Collections.newSetFromMap(new WeakHashMap<Object, Boolean>());
    private static final int[] WATCH_DELAYS_MS = {
        0, 40, 100, 180, 300, 480, 750, 1100, 1600, 2200, 3000, 4200, 5600, 7500, 10000
    };
    private static final long DIRECT_DRIVE_FORWARD_TTL_MS = 10000L;
    private static final long FORWARD_DISMISS_GRACE_MS = 2800L;
    private static volatile boolean continuousMonitorScheduled;
    static final long MANAGED_PLAYBACK_POST_RETURN_GRACE_MS = 1800L;
    private static final long MANAGED_PLAYBACK_ACTIVE_CAP_MS = 30_000L;
    private static final Object MANAGED_PLAYBACK_LOCK = new Object();
    private static final List<ManagedPlaybackQrLease> MANAGED_PLAYBACK_LEASES = new ArrayList<>();
    private static int nextManagedPlaybackLeaseId = 1;

    private static final class ManagedPlaybackQrLease {
        final int id;
        final String siteKey;
        final String driveKey;
        final long startedAtMs;
        boolean active;
        boolean cancelled;
        long graceUntilMs;
        boolean suppressedQr;
        int suppressedCount;

        ManagedPlaybackQrLease(int id, String siteKey, String driveKey, long nowMs) {
            this.id = id;
            this.siteKey = siteKey == null ? "" : siteKey.trim();
            this.driveKey = driveKey == null ? "" : driveKey.trim().toLowerCase(Locale.ROOT);
            this.startedAtMs = nowMs;
            this.active = true;
            this.graceUntilMs = nowMs + MANAGED_PLAYBACK_ACTIVE_CAP_MS;
        }

        boolean isAlive(long nowMs) {
            return !cancelled && nowMs <= graceUntilMs;
        }

        boolean matchesTarget(String targetSiteKey, String targetDriveKey) {
            String ts = targetSiteKey == null ? "" : targetSiteKey.trim();
            String td =
                    targetDriveKey == null ? "" : targetDriveKey.trim().toLowerCase(Locale.ROOT);
            if (!ts.isEmpty() && !siteKey.isEmpty() && !ts.equals(siteKey)) {
                return false;
            }
            if (!td.isEmpty() && !driveKey.isEmpty() && !td.equals(driveKey)) {
                return false;
            }
            return true;
        }
    }

    private static long monotonicNowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    private static void pruneManagedPlaybackLeasesLocked(long nowMs) {
        for (int i = MANAGED_PLAYBACK_LEASES.size() - 1; i >= 0; i--) {
            if (!MANAGED_PLAYBACK_LEASES.get(i).isAlive(nowMs)) {
                MANAGED_PLAYBACK_LEASES.remove(i);
            }
        }
    }

    static int beginManagedPlaybackResolve() {
        return beginManagedPlaybackResolve("", "");
    }

    static int beginManagedPlaybackResolve(String siteKey, String driveKey) {
        int id = beginManagedPlaybackResolveAt(siteKey, driveKey, monotonicNowMs());
        try {
            final MainActivity act = MainActivity.activeActivity;
            if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                mainHandler().post(() -> watch(act));
            }
        } catch (Throwable ignored) {
        }
        return id;
    }

    static int beginManagedPlaybackResolveAt(String siteKey, String driveKey, long nowMs) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            pruneManagedPlaybackLeasesLocked(nowMs);
            int id = nextManagedPlaybackLeaseId++;
            if (nextManagedPlaybackLeaseId <= 0) nextManagedPlaybackLeaseId = 1;
            MANAGED_PLAYBACK_LEASES.add(new ManagedPlaybackQrLease(id, siteKey, driveKey, nowMs));
            return id;
        }
    }

    static void noteSuppressedPlaybackQr() {
        noteSuppressedPlaybackQrAt("", "", monotonicNowMs());
    }

    static int noteSuppressedPlaybackQr(String siteKey, String driveKey) {
        return noteSuppressedPlaybackQrAt(siteKey, driveKey, monotonicNowMs());
    }

    static int noteSuppressedPlaybackQrAt(String siteKey, String driveKey, long nowMs) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            pruneManagedPlaybackLeasesLocked(nowMs);
            String cleanSite = siteKey == null ? "" : siteKey.trim();
            List<ManagedPlaybackQrLease> matching = new ArrayList<>();
            for (ManagedPlaybackQrLease lease : MANAGED_PLAYBACK_LEASES) {
                if (lease.matchesTarget(cleanSite, driveKey)) {
                    matching.add(lease);
                }
            }
            if (matching.isEmpty()) return 0;
            // When the caller cannot identify the originating site (real window scan passes ""),
            // attribute ONLY when there is a single unambiguous alive lease (no other concurrent
            // active request AND no prior site's post-return grace lease). If multiple leases are
            // alive, still hide the dialog visually without attributing or tainting any request.
            if (cleanSite.isEmpty() && matching.size() > 1) {
                return 0;
            }
            ManagedPlaybackQrLease chosen = null;
            for (ManagedPlaybackQrLease lease : matching) {
                if (lease.active && lease.suppressedCount == 0) {
                    chosen = lease;
                    break;
                }
            }
            if (chosen == null) {
                for (ManagedPlaybackQrLease lease : matching) {
                    if (lease.active) {
                        chosen = lease;
                        break;
                    }
                }
            }
            if (chosen == null) {
                chosen = matching.get(matching.size() - 1);
            }
            chosen.suppressedQr = true;
            chosen.suppressedCount++;
            return chosen.id;
        }
    }

    static boolean endManagedPlaybackResolve(int leaseId) {
        return endManagedPlaybackResolveAt(leaseId, monotonicNowMs(), true);
    }

    static boolean endManagedPlaybackResolveAt(
            int leaseId, long nowMs, boolean keepPostReturnGrace) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            pruneManagedPlaybackLeasesLocked(nowMs);
            for (int i = MANAGED_PLAYBACK_LEASES.size() - 1; i >= 0; i--) {
                ManagedPlaybackQrLease lease = MANAGED_PLAYBACK_LEASES.get(i);
                if (lease.id != leaseId) continue;
                boolean suppressed = lease.suppressedQr;
                lease.active = false;
                if (keepPostReturnGrace && !lease.cancelled) {
                    lease.graceUntilMs = nowMs + MANAGED_PLAYBACK_POST_RETURN_GRACE_MS;
                } else {
                    MANAGED_PLAYBACK_LEASES.remove(i);
                }
                return suppressed;
            }
            return false;
        }
    }

    static void cancelManagedPlaybackResolve(int leaseId) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            for (int i = MANAGED_PLAYBACK_LEASES.size() - 1; i >= 0; i--) {
                ManagedPlaybackQrLease lease = MANAGED_PLAYBACK_LEASES.get(i);
                if (lease.id == leaseId) {
                    lease.active = false;
                    lease.cancelled = true;
                    lease.graceUntilMs = 0L;
                    MANAGED_PLAYBACK_LEASES.remove(i);
                    return;
                }
            }
        }
    }

    static void clearManagedPlaybackGraceForExplicitLogin() {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            for (int i = MANAGED_PLAYBACK_LEASES.size() - 1; i >= 0; i--) {
                ManagedPlaybackQrLease lease = MANAGED_PLAYBACK_LEASES.get(i);
                if (!lease.active) {
                    lease.cancelled = true;
                    lease.graceUntilMs = 0L;
                    MANAGED_PLAYBACK_LEASES.remove(i);
                }
            }
        }
    }

    static int noteSuppressedPlaybackQrForWindow(
            Object windowToken, String siteKey, String driveKey, long nowMs) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            if (windowToken != null && !SUPPRESSED_PLAYBACK_QR_WINDOWS.add(windowToken)) {
                return 0;
            }
        }
        return noteSuppressedPlaybackQrAt(siteKey, driveKey, nowMs);
    }

    static void resetManagedPlaybackLeasesForTest() {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            MANAGED_PLAYBACK_LEASES.clear();
            SUPPRESSED_PLAYBACK_QR_WINDOWS.clear();
            nextManagedPlaybackLeaseId = 1;
        }
    }

    static boolean isManagedPlaybackResolveActive() {
        return isManagedPlaybackResolveActiveAt(monotonicNowMs(), "", "");
    }

    static boolean isManagedPlaybackResolveActiveFor(String siteKey, String driveKey) {
        return isManagedPlaybackResolveActiveAt(monotonicNowMs(), siteKey, driveKey);
    }

    static boolean isManagedPlaybackResolveActiveAt(long nowMs, String siteKey, String driveKey) {
        synchronized (MANAGED_PLAYBACK_LOCK) {
            pruneManagedPlaybackLeasesLocked(nowMs);
            for (ManagedPlaybackQrLease lease : MANAGED_PLAYBACK_LEASES) {
                if (lease.isAlive(nowMs) && lease.matchesTarget(siteKey, driveKey)) {
                    return true;
                }
            }
            return false;
        }
    }

    static boolean shouldSuppressUnsolicitedPlaybackPluginQrDialog(
            boolean managedPlaybackResolveActive,
            boolean accountDialogShowing,
            boolean qrBubbleActive,
            boolean qrInputActive) {
        return managedPlaybackResolveActive
                && !accountDialogShowing
                && !qrBubbleActive
                && !qrInputActive;
    }

    private static String pendingForwardDriveKey;
    private static boolean pendingForwardToggleEnable;
    private static long pendingForwardExpiresAtMs;
    private static WeakReference<View> pendingDismissIntermediateDecor;

    private PluginDialogStyler() {}

    static void armDirectDriveForward(
            final MainActivity a, final String driveKey, final boolean toggleEnableOnly) {
        clearManagedPlaybackGraceForExplicitLogin();
        if (driveKey == null || driveKey.trim().isEmpty()) {
            clearDirectDriveForward();
            return;
        }
        pendingForwardDriveKey = driveKey.trim().toLowerCase(Locale.ROOT);
        pendingForwardToggleEnable = toggleEnableOnly;
        pendingForwardExpiresAtMs = SystemClock.uptimeMillis() + DIRECT_DRIVE_FORWARD_TTL_MS;
        watch(a);
    }

    static void clearDirectDriveForward() {
        pendingForwardDriveKey = null;
        pendingForwardToggleEnable = false;
        pendingForwardExpiresAtMs = 0L;
    }

    static boolean shouldExpandToMatchParent(boolean inHScroll, boolean inHorizontalLinearLayout) {
        return !inHScroll && !inHorizontalLinearLayout;
    }

    static String detectDriveKeyFromLabel(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        String raw = text.trim();
        String upper = raw.toUpperCase(Locale.ROOT);
        if (raw.contains("夸父")
                || raw.contains("夸夸")
                || raw.contains("夸克")
                || upper.contains("QUARK")) return "quark";
        if ((raw.contains("优汐") || upper.contains("UC"))
                && (upper.contains("UCTOKEN")
                        || upper.contains("UC_TOKEN")
                        || upper.contains("UCTV")
                        || upper.contains("UC_TV")
                        || upper.contains("TV")
                        || upper.contains("TOKEN")
                        || raw.contains("双端")
                        || raw.contains("加速")
                        || raw.contains("②")
                        || raw.contains("第2次"))) return "uc_tv";
        if (raw.contains("优汐") || upper.contains("UC")) return "uc";
        if (raw.contains("嘟嘟")
                || raw.contains("摆渡")
                || raw.contains("百度")
                || upper.contains("BAIDU")) return "baidu";
        if (raw.contains("光鸭")
                || raw.contains("光雅")
                || raw.contains("派克")
                || upper.contains("PIKPAK")
                || upper.contains("GUANGYA")) return "pikpak";
        if (raw.contains("阿狸") || raw.contains("阿里") || upper.contains("ALI")) return "ali";
        if (raw.contains("115")) return "115";
        if (raw.contains("天翼") || raw.contains("天意") || raw.contains("189")) return "189";
        if (raw.contains("移动")
                || raw.contains("和彩")
                || raw.contains("逸动")
                || raw.contains("139")
                || upper.contains("YDYUN")
                || upper.contains("YUN139")) return "139";
        if (raw.contains("123")) return "123";
        if (raw.contains("迅雷")
                || raw.contains("迅蕾")
                || upper.contains("THUNDER")
                || upper.contains("XUNLEI")) return "thunder";
        if (raw.contains("哔哩") || raw.contains("B站") || upper.contains("BILI")) return "bili";
        return null;
    }

    static boolean isPluginToggleClassName(String className) {
        if (className == null || className.isEmpty()) return false;
        return className.contains("Switch")
                || className.contains("Toggle")
                || className.contains("CheckBox");
    }

    static boolean isGenericToggleLabel(String text) {
        if (text == null) return false;
        String t = text.trim();
        return "开启".equals(t)
                || "关闭".equals(t)
                || "已开启".equals(t)
                || "已关闭".equals(t)
                || "启用".equals(t)
                || "停用".equals(t)
                || "启用中".equals(t)
                || "已启用".equals(t)
                || "未启用".equals(t)
                || "已停用".equals(t)
                || "ON".equalsIgnoreCase(t)
                || "OFF".equalsIgnoreCase(t)
                || "开".equals(t)
                || "关".equals(t);
    }

    static boolean isPluginToggleWidget(View v) {
        if (v == null) return false;
        return v instanceof CompoundButton
                || v instanceof CheckedTextView
                || v instanceof Checkable
                || isPluginToggleClassName(v.getClass().getName());
    }

    static boolean isDriveStatusToggleLabel(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String t = text.trim();
        return t.contains("启用中")
                || t.contains("已启用")
                || t.contains("未启用")
                || t.contains("已停用")
                || t.contains("停用")
                || "开启".equals(t)
                || "关闭".equals(t);
    }

    static boolean isDriveLoginBadgeLabel(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String t = text.trim();
        if (t.length() > 8 || detectDriveKeyFromLabel(t) != null) return false;
        return "未登录".equals(t)
                || "已登录".equals(t)
                || "未配置".equals(t)
                || "已配置".equals(t)
                || "未绑定".equals(t)
                || "已绑定".equals(t)
                || "点击登录".equals(t)
                || "去登录".equals(t)
                || "登录".equals(t)
                || "注销".equals(t)
                || "解绑".equals(t);
    }

    static boolean isDirectDriveLoginTarget(String targetDriveKey, String buttonText) {
        if (targetDriveKey == null || targetDriveKey.trim().isEmpty()) return false;
        String detected = detectDriveKeyFromLabel(buttonText);
        return targetDriveKey.trim().equalsIgnoreCase(detected)
                && !isDriveStatusToggleLabel(buttonText);
    }

    static void watch(final MainActivity a) {
        if (a == null) return;
        for (int delay : WATCH_DELAYS_MS) {
            mainHandler()
                    .postDelayed(
                            () -> {
                                if (!a.isFinishing() && !a.isDestroyed()) {
                                    scanAndStyleWindows(a);
                                }
                            },
                            delay);
        }
        scheduleContinuousMonitor(a);
    }

    private static volatile long continuousMonitorDeadlineMs;

    private static void scheduleContinuousMonitor(final MainActivity a) {
        if (a == null) return;
        continuousMonitorDeadlineMs = SystemClock.uptimeMillis() + 65000L;
        if (continuousMonitorScheduled) return;
        continuousMonitorScheduled = true;
        final Runnable ticker =
                new Runnable() {
                    @Override
                    public void run() {
                        long now = SystemClock.uptimeMillis();
                        if (a.isFinishing() || a.isDestroyed()) {
                            continuousMonitorScheduled = false;
                            return;
                        }
                        boolean anyPlugin = scanAndStyleWindows(a);
                        if (anyPlugin) {
                            // Keep styling nested ConfigCenter dialogs for as long as a plugin
                            // dialog remains open (never expire mid-configuration after 65s).
                            continuousMonitorDeadlineMs =
                                    Math.max(continuousMonitorDeadlineMs, now + 15000L);
                        }
                        if (now > continuousMonitorDeadlineMs) {
                            continuousMonitorScheduled = false;
                            return;
                        }
                        boolean activeSearch =
                                a.searchScreen != null
                                        && (a.searchScreen.coordinator != null
                                                || a.searchScreen.retryCoordinator != null);
                        if (NetdiskQrBubble.isArmedOrShowing()) {
                            mainHandler().postDelayed(this, 180);
                        } else if (isManagedPlaybackResolveActive()) {
                            mainHandler().postDelayed(this, 120);
                        } else if (activeSearch) {
                            mainHandler().postDelayed(this, 300);
                        } else if (anyPlugin) {
                            mainHandler().postDelayed(this, 650);
                        } else {
                            continuousMonitorScheduled = false;
                        }
                    }
                };
        mainHandler().postDelayed(ticker, 500);
    }

    static boolean shouldSuppressUnsolicitedSearchPluginDialog(
            boolean searchScreenOpen,
            boolean accountDialogShowing,
            boolean qrBubbleActive,
            boolean qrInputActive) {
        return searchScreenOpen && !accountDialogShowing && !qrBubbleActive && !qrInputActive;
    }

    static boolean scanAndStyleWindows(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        try {
            if (pendingForwardDriveKey != null
                    && SystemClock.uptimeMillis() > pendingForwardExpiresAtMs) {
                clearDirectDriveForward();
            }
            View activityDecor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            List<View> views = getGlobalWindowViews();
            List<ViewGroup> pluginDecors = new ArrayList<>();
            List<ViewGroup> pluginContents = new ArrayList<>();
            for (View root : views) {
                if (root == null || root == activityDecor || !(root instanceof ViewGroup)) continue;
                if (CAPTURED_QR_DECORS.contains(root)) {
                    NetdiskQrBubble.syncCapturedWindow(a, (ViewGroup) root);
                    continue;
                }
                if (isAppOwnedWindow(root)) continue;
                Context ctx = root.getContext();
                if (!belongsToApp(ctx, a)) continue;
                ViewGroup.LayoutParams rawLp = root.getLayoutParams();
                if (rawLp instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) rawLp;
                    if (wlp.type == WindowManager.LayoutParams.TYPE_TOAST) continue;
                    if ((wlp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                }
                View content = root.findViewById(android.R.id.content);
                if (!(content instanceof ViewGroup) || ((ViewGroup) content).getChildCount() == 0) {
                    if (rawLp instanceof WindowManager.LayoutParams) {
                        int type = ((WindowManager.LayoutParams) rawLp).type;
                        boolean isSubPanel =
                                type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                                        || type
                                                == WindowManager.LayoutParams
                                                        .TYPE_APPLICATION_SUB_PANEL
                                        || type
                                                == WindowManager.LayoutParams
                                                        .TYPE_APPLICATION_ATTACHED_DIALOG
                                        || type == WindowManager.LayoutParams.TYPE_APPLICATION;
                        if (isSubPanel
                                && (containsQrImageView(a, root)
                                        || looksLikeQrDialog(root)
                                        || hasInteractiveOrTextPluginContent(root))) {
                            content = unwrapPopupContentRoot((ViewGroup) root);
                        } else {
                            continue;
                        }
                    } else {
                        continue;
                    }
                }
                pluginDecors.add((ViewGroup) root);
                pluginContents.add((ViewGroup) content);
            }

            boolean hasNonForwardedPluginDialog = NetdiskQrBubble.hasActiveCapturedWindow();
            for (ViewGroup decor : pluginDecors) {
                if (!AUTO_FORWARDED_DECORS.contains(decor)) {
                    hasNonForwardedPluginDialog = true;
                    break;
                }
            }

            boolean accountShowing = a.accountDialog != null && a.accountDialog.isShowing();
            boolean qrBubbleActive = NetdiskQrBubble.isArmedOrShowing();
            boolean qrInputActive = TvQrInputHelper.isActive();
            if (accountShowing || qrBubbleActive || qrInputActive) {
                clearManagedPlaybackGraceForExplicitLogin();
            }
            boolean suppressForSearch =
                    shouldSuppressUnsolicitedSearchPluginDialog(
                            a.searchScreen != null, accountShowing, qrBubbleActive, qrInputActive);

            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < pluginDecors.size(); i++) {
                ViewGroup decor = pluginDecors.get(i);
                ViewGroup content = pluginContents.get(i);
                if (suppressForSearch) {
                    clearDirectDriveForward();
                    decor.setAlpha(0f);
                    if (decor.isAttachedToWindow()) {
                        dismissPluginDecor(decor, content);
                    }
                    continue;
                }
                if (AUTO_FORWARDED_DECORS.contains(decor)) {
                    decor.setAlpha(0f);
                    Long forwardedAt = AUTO_FORWARDED_AT_MS.get(decor);
                    boolean graceExpired =
                            forwardedAt == null || (now - forwardedAt) >= FORWARD_DISMISS_GRACE_MS;
                    if (!hasNonForwardedPluginDialog
                            && graceExpired
                            && decor.isAttachedToWindow()) {
                        dismissPluginDecor(decor, content);
                    }
                    continue;
                }
                boolean qrCandidate = isStandaloneQrCandidate(a, content);
                // Preserve genuine small anchor dropdowns (Spinner / ListPopupWindow) without
                // skipping full ConfigCenter PopupWindows containing forms, toggles, or buttons.
                if (!qrCandidate && shouldPreserveBoundedPopup(a, decor, content)) continue;
                if (qrCandidate) {
                    clearDirectDriveForward();
                    StringBuilder qrText = new StringBuilder();
                    collectTexts(content, qrText, 0);
                    String qrDrive = detectDriveKeyFromLabel(qrText.toString());
                    boolean suppressThisPlaybackQr =
                            shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                    isManagedPlaybackResolveActiveFor(
                                            "", qrDrive == null ? "" : qrDrive),
                                    accountShowing,
                                    qrBubbleActive,
                                    qrInputActive);
                    if (suppressThisPlaybackQr) {
                        boolean firstScanForWindow;
                        synchronized (MANAGED_PLAYBACK_LOCK) {
                            firstScanForWindow = SUPPRESSED_PLAYBACK_QR_WINDOWS.add(decor);
                        }
                        if (firstScanForWindow) {
                            noteSuppressedPlaybackQr("", qrDrive == null ? "" : qrDrive);
                        }
                        decor.setAlpha(0f);
                        if (decor.isAttachedToWindow()) {
                            dismissPluginDecor(decor, content);
                        }
                        continue;
                    }
                    if (NetdiskQrBubble.tryCapturePluginQrWindow(a, decor, content)) {
                        CAPTURED_QR_DECORS.add(decor);
                        AccountPanel.setTvOverlaySuspended(a, false, decor);
                        continue;
                    }
                    if (decor.getAlpha() != 1f) decor.setAlpha(1f);
                    stylePluginDecor(a, decor, content);
                    continue;
                }
                if (tryAutoForwardDriveDialog(a, decor, content)) {
                    continue;
                }
                NetdiskQrBubble.hideLoadingPlaceholderIfNotCaptured();
                if (decor.getAlpha() != 1f) decor.setAlpha(1f);
                stylePluginDecor(a, decor, content);
            }
            return !pluginDecors.isEmpty() || NetdiskQrBubble.hasActiveCapturedWindow();
        } catch (Throwable t) {
            AppLog.w("PluginDialogStyler", "scanAndStyleWindows skipped", t);
            return false;
        }
    }

    static void releaseCapturedDecor(ViewGroup decor, ViewGroup content, boolean dismiss) {
        if (decor == null) return;
        CAPTURED_QR_DECORS.remove(decor);
        if (dismiss) {
            dismissPluginDecor(decor, content);
        }
    }

    static boolean hasVisibleNonQrPluginDialog(MainActivity a) {
        return hasVisibleNonQrPluginDialog(a, null);
    }

    static boolean hasVisibleNonQrPluginDialog(MainActivity a, View excludingDecor) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        try {
            View activityDecor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            for (View root : getGlobalWindowViews()) {
                if (root == null
                        || root == activityDecor
                        || root == excludingDecor
                        || !(root instanceof ViewGroup)) {
                    continue;
                }
                if (!root.isAttachedToWindow()) continue;
                if (root.getVisibility() != View.VISIBLE || root.getAlpha() <= 0.05f) continue;
                if (CAPTURED_QR_DECORS.contains(root) || AUTO_FORWARDED_DECORS.contains(root)) {
                    continue;
                }
                if (isAppOwnedWindow(root)) continue;
                if (!belongsToApp(root.getContext(), a)) continue;
                ViewGroup.LayoutParams rawLp = root.getLayoutParams();
                if (rawLp instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) rawLp;
                    if (wlp.type == WindowManager.LayoutParams.TYPE_TOAST) continue;
                    if ((wlp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean isLikelyQrDimensions(
            int viewW, int viewH, int intrinsicW, int intrinsicH, int minViewPx) {
        if (viewW >= minViewPx && viewH >= minViewPx) {
            float ratio = viewH > 0 ? (viewW / (float) viewH) : 1f;
            if (ratio >= 0.55f && ratio <= 1.85f) return true;
        }
        if (intrinsicW >= 120 && intrinsicH >= 120) {
            float ratio = intrinsicW / (float) intrinsicH;
            if (ratio >= 0.55f && ratio <= 1.85f) return true;
        }
        return false;
    }

    private static boolean containsListOrInput(View v, int depth) {
        if (v == null || depth > 10) return false;
        if (v instanceof ListView || v instanceof EditText) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsListOrInput(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean looksLikeQrDialog(View v) {
        if (v == null) return false;
        ImageView firstImg = findFirstContentImageView(v, 0);
        if (firstImg == null) return false;
        StringBuilder sb = new StringBuilder();
        collectTexts(v, sb, 0);
        String text = sb.toString();
        boolean hasQrHint =
                text.contains("扫码")
                        || text.contains("二维码")
                        || text.contains("扫一扫")
                        || text.contains("微信扫")
                        || text.contains("APP扫")
                        || text.contains("App扫")
                        || text.contains("手机扫");
        return hasQrHint;
    }

    static boolean mayCompactQr(
            boolean explicitScanHint, boolean armed, boolean imageSized, boolean formControls) {
        return !formControls && (explicitScanHint || (armed && imageSized));
    }

    private static boolean isStandaloneQrCandidate(MainActivity a, View content) {
        if (findFirstContentImageView(content, 0) == null) return false;
        return mayCompactQr(
                looksLikeQrDialog(content),
                NetdiskQrBubble.isArmedOrShowing(),
                containsQrImageView(a, content),
                containsQrCompetingControls(content, 0));
    }

    private static boolean containsQrCompetingControls(View v, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (depth > 18) return true; // Unknown content is never safe to prune.
        if (v instanceof EditText
                || v instanceof ListView
                || v instanceof Spinner
                || v instanceof CompoundButton
                || v instanceof SeekBar) return true;
        // Named dismissal controls may be replaced by the QR panel's Back behavior.
        if (v instanceof TextView && (v instanceof Button || v.isClickable())) {
            String label = textOf((TextView) v);
            if (!isCancelLabel(label) && !"关闭".equals(label) && !"返回".equals(label)) return true;
        } else if (v.isClickable() && !(v instanceof ViewGroup)) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsQrCompetingControls(group.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    static boolean preserveSourcePopup(String decorClass, int width, int height) {
        return decorClass != null
                && decorClass.contains("PopupWindow$")
                && width != ViewGroup.LayoutParams.MATCH_PARENT
                && height != ViewGroup.LayoutParams.MATCH_PARENT;
    }

    static boolean isConfigCenterPopupContent(
            boolean hasEditText,
            boolean hasToggle,
            int buttonCount,
            int popupWidthPx,
            int popupHeightPx,
            int screenWidthPx,
            int screenHeightPx) {
        if (hasEditText || hasToggle || buttonCount >= 2) return true;
        if (screenWidthPx > 0 && popupWidthPx >= (screenWidthPx * 48) / 100) return true;
        if (screenHeightPx > 0 && popupHeightPx >= (screenHeightPx * 48) / 100) return true;
        return false;
    }

    private static boolean shouldPreserveBoundedPopup(
            MainActivity a, ViewGroup decor, ViewGroup content) {
        ViewGroup.LayoutParams lp = decor.getLayoutParams();
        if (lp == null || !preserveSourcePopup(decor.getClass().getName(), lp.width, lp.height)) {
            return false;
        }
        // Spinner / ListPopupWindow dropdowns should remain anchored to their trigger control.
        if (containsDropDownListView(content, 0)) {
            return true;
        }
        boolean[] flags = new boolean[2]; // [0]=hasEditText, [1]=hasToggle
        int[] btnCount = new int[1];
        inspectPopupFormControls(content, flags, btnCount, 0);
        DisplayMetrics dm = a != null ? a.getResources().getDisplayMetrics() : null;
        int sw =
                a != null && a.windowWidth() > 0
                        ? a.windowWidth()
                        : (dm != null ? dm.widthPixels : 0);
        int sh =
                a != null && a.windowHeight() > 0
                        ? a.windowHeight()
                        : (dm != null ? dm.heightPixels : 0);
        int pw = Math.max(lp.width, decor.getMeasuredWidth());
        int ph = Math.max(lp.height, decor.getMeasuredHeight());
        return !isConfigCenterPopupContent(flags[0], flags[1], btnCount[0], pw, ph, sw, sh);
    }

    private static boolean containsDropDownListView(View v, int depth) {
        if (v == null || depth > 8) return false;
        String cls = v.getClass().getName();
        if (cls != null && cls.contains("DropDownListView")) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsDropDownListView(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static void inspectPopupFormControls(
            View v, boolean[] flags, int[] btnCount, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth > 14) return;
        if (v instanceof EditText) flags[0] = true;
        if (isPluginToggleWidget(v)) flags[1] = true;
        if (v instanceof Button && !isPluginToggleWidget(v)) btnCount[0]++;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                inspectPopupFormControls(vg.getChildAt(i), flags, btnCount, depth + 1);
            }
        }
    }

    private static void collectTexts(View v, StringBuilder sb, int depth) {
        if (v == null || depth > 12 || sb.length() > 600) return;
        if (v instanceof TextView) {
            String t = textOf((TextView) v);
            if (!t.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(t);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTexts(vg.getChildAt(i), sb, depth + 1);
            }
        }
    }

    static ImageView findFirstContentImageView(View v, int depth) {
        if (v == null || depth > 14) return null;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            String resName = resourceEntryName(iv);
            if (!"icon".equals(resName) && iv.getId() != android.R.id.icon) {
                return iv;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ImageView found = findFirstContentImageView(vg.getChildAt(i), depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean containsQrImageView(MainActivity a, View v) {
        if (v == null) return false;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            String resName = resourceEntryName(iv);
            if (!"icon".equals(resName) && iv.getId() != android.R.id.icon) {
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                int w = lp != null && lp.width > 0 ? lp.width : iv.getMeasuredWidth();
                int h = lp != null && lp.height > 0 ? lp.height : iv.getMeasuredHeight();
                Drawable d = iv.getDrawable();
                int iw = d != null ? d.getIntrinsicWidth() : 0;
                int ih = d != null ? d.getIntrinsicHeight() : 0;
                if (isLikelyQrDimensions(w, h, iw, ih, a.dp(100))) return true;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsQrImageView(a, vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static boolean tryAutoForwardDriveDialog(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        List<LinearLayout> driveRows = new ArrayList<>();
        collectSpiderDriveRows(content, driveRows, 0);
        if (driveRows.size() < 2) {
            return false;
        }
        // Always harvest live login & enabled statuses for Level-1 AccountPanel.
        for (LinearLayout row : driveRows) {
            harvestDriveRowStatus(a, row);
        }
        final String targetKey = pendingForwardDriveKey;
        if (targetKey == null) {
            // Retire raw spider multi-drive LoginShow panel everywhere in favor of unified cards.
            decor.setAlpha(0f);
            if (decor.isAttachedToWindow()) {
                dismissPluginDecor(decor, content);
            }
            if (a.accountDialog == null || !a.accountDialog.isShowing()) {
                mainHandler().post(() -> AccountPanel.show(a, null));
            }
            return true;
        }
        final boolean toggleOnly = pendingForwardToggleEnable;
        final View targetBtn = findDriveActionView(driveRows, targetKey, toggleOnly);
        clearDirectDriveForward();
        if (targetBtn == null) {
            decor.setAlpha(0f);
            if (decor.isAttachedToWindow()) {
                dismissPluginDecor(decor, content);
            }
            if (!toggleOnly) {
                mainHandler().post(() -> NetdiskQrBubble.fallbackActiveToLanCookieBubble(a));
            } else {
                a.toast("当前配置源暂无需单独切换该网盘开关，登录即自动全局生效");
            }
            return true;
        }
        AUTO_FORWARDED_DECORS.add(decor);
        AUTO_FORWARDED_AT_MS.put(decor, SystemClock.uptimeMillis());
        pendingDismissIntermediateDecor = new WeakReference<>(decor);
        decor.setAlpha(0f);
        if (Build.VERSION.SDK_INT >= 18) {
            decor.getViewTreeObserver()
                    .addOnWindowFocusChangeListener(
                            hasFocus -> {
                                if (hasFocus && AUTO_FORWARDED_DECORS.contains(decor)) {
                                    decor.setAlpha(0f);
                                    mainHandler().post(() -> dismissPluginDecor(decor, content));
                                }
                            });
        }
        mainHandler()
                .post(
                        () -> {
                            try {
                                if (!decor.isAttachedToWindow()) return;
                                targetBtn.performClick();
                                if (toggleOnly) {
                                    mainHandler()
                                            .postDelayed(
                                                    () -> {
                                                        try {
                                                            List<LinearLayout> refreshed =
                                                                    new ArrayList<>();
                                                            collectSpiderDriveRows(
                                                                    content, refreshed, 0);
                                                            for (LinearLayout row : refreshed) {
                                                                harvestDriveRowStatus(a, row);
                                                            }
                                                            a.toast("已切换网盘启用状态");
                                                            dismissPluginDecor(decor, content);
                                                        } catch (Throwable ignored) {
                                                        }
                                                    },
                                                    260);
                                } else {
                                    watch(a);
                                }
                            } catch (Throwable t) {
                                AUTO_FORWARDED_DECORS.remove(decor);
                                AUTO_FORWARDED_AT_MS.remove(decor);
                                decor.setAlpha(1f);
                                stylePluginDecor(a, decor, content);
                            }
                        });
        return true;
    }

    private static void collectSpiderDriveRows(View v, List<LinearLayout> out, int depth) {
        if (v == null || depth > 14) return;
        if (v instanceof LinearLayout && isSpiderDriveRow((LinearLayout) v)) {
            out.add((LinearLayout) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectSpiderDriveRows(vg.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void harvestDriveRowStatus(MainActivity a, LinearLayout row) {
        TextView accountView = null;
        TextView statusView = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            String label = textOf((TextView) child);
            if (isDriveStatusToggleLabel(label)) {
                if (statusView == null) statusView = (TextView) child;
            } else if (detectDriveKeyFromLabel(label) != null || accountView == null) {
                accountView = (TextView) child;
            }
        }
        if (accountView != null) {
            AccountPanel.recordObservedSpiderRow(
                    a, textOf(accountView), statusView == null ? "" : textOf(statusView));
        }
    }

    private static View findDriveActionView(
            List<LinearLayout> driveRows, String targetDriveKey, boolean toggleOnly) {
        for (LinearLayout row : driveRows) {
            View accountBtn = null;
            View statusBtn = null;
            boolean rowMatchesDrive = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                if (!(child instanceof TextView)) continue;
                String label = textOf((TextView) child);
                if (isDirectDriveLoginTarget(targetDriveKey, label)) {
                    rowMatchesDrive = true;
                    accountBtn = child;
                } else if (isDriveStatusToggleLabel(label)) {
                    statusBtn = child;
                }
            }
            if (rowMatchesDrive) {
                if (toggleOnly) {
                    return statusBtn != null ? statusBtn : accountBtn;
                }
                return accountBtn;
            }
        }
        return null;
    }

    private static boolean hasInteractiveOrTextPluginContent(View v) {
        if (v == null) return false;
        StringBuilder sb = new StringBuilder();
        collectTexts(v, sb, 0);
        if (sb.length() > 0) return true;
        return containsClickableOrList(v, 0);
    }

    private static boolean containsClickableOrList(View v, int depth) {
        if (v == null || depth > 10) return false;
        if (v instanceof Button || v instanceof ListView || v instanceof EditText) return true;
        if (v.hasOnClickListeners()) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsClickableOrList(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static ViewGroup unwrapPopupContentRoot(ViewGroup root) {
        ViewGroup cur = root;
        for (int i = 0; i < 4 && cur != null && cur.getChildCount() == 1; i++) {
            View only = cur.getChildAt(0);
            if (!(only instanceof ViewGroup)) break;
            if (only.getClass().getName().contains("PopupWindow$")) {
                cur = (ViewGroup) only;
            } else {
                break;
            }
        }
        return cur;
    }

    private static boolean dispatchingDismissBack;

    private static void dismissPluginDecor(ViewGroup decor, ViewGroup content) {
        if (decor == null || !decor.isAttachedToWindow()) return;
        try {
            View cancel = findDismissButton(content, 0);
            if (cancel != null && cancel.isClickable()) {
                cancel.performClick();
                return;
            }
            if (tryDismissEnclosingPopupWindow(decor)) {
                return;
            }
            KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
            KeyEvent up = new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK);
            if (dispatchingDismissBack) return;
            dispatchingDismissBack = true;
            try {
                decor.dispatchKeyEvent(down);
                decor.dispatchKeyEvent(up);
            } finally {
                dispatchingDismissBack = false;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean tryDismissEnclosingPopupWindow(ViewGroup decor) {
        if (decor == null || !decor.getClass().getName().contains("PopupWindow$")) {
            return false;
        }
        try {
            Field outerField = decor.getClass().getDeclaredField("this$0");
            outerField.setAccessible(true);
            Object popup = outerField.get(decor);
            if (popup instanceof android.widget.PopupWindow) {
                ((android.widget.PopupWindow) popup).dismiss();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static View findDismissButton(View v, int depth) {
        if (v == null || depth > 12) return null;
        if (v instanceof Button && v.isEnabled()) {
            int id = v.getId();
            String label = textOf((TextView) v);
            if (id == android.R.id.button2 || isCancelLabel(label)) {
                return v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findDismissButton(vg.getChildAt(i), depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean belongsToApp(Context ctx, MainActivity a) {
        if (ctx == null || a == null) return false;
        try {
            return a.getPackageName().equals(ctx.getPackageName());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isAppOwnedWindow(View decor) {
        Object tag = decor.getTag();
        if (Boolean.TRUE.equals(decor.getTag(R.id.marco_owned_tv_window))
                || isAppOwnedTagValue(tag)) {
            return true;
        }
        return containsAppOwnedMarker(decor, 0);
    }

    static boolean isAppOwnedTagValue(Object tag) {
        return "app-dialog".equals(tag)
                || "source-picker".equals(tag)
                || "detail-all-source-search-dialog".equals(tag)
                || "tv-live-channel-drawer".equals(tag)
                || TvAnchoredChoice.TAG_OWNED_POPUP.equals(tag)
                || "player-bubble".equals(tag)
                || "player-button-tooltip".equals(tag)
                || "mobile-drawer".equals(tag)
                || "account-panel".equals(tag)
                || "netdisk-qr-bubble".equals(tag)
                || TvQrInputHelper.TAG_QR_BUBBLE.equals(tag);
    }

    static boolean isInjectedHelperClass(String className, Object tag) {
        if (TvQrInputHelper.TAG_WRAPPED_INPUT.equals(tag)
                || TvQrInputHelper.TAG_QR_BUTTON.equals(tag)) {
            return true;
        }
        return className != null && className.startsWith("com.pilipala.marcomovie.TvQrInputHelper");
    }

    private static boolean containsAppOwnedMarker(View v, int depth) {
        if (v == null || depth > 8) return false;
        Object tag = v.getTag();
        if (isAppOwnedTagValue(tag)) {
            return true;
        }
        String className = v.getClass().getName();
        if (isInjectedHelperClass(className, tag)) {
            // Do not treat our own injected QR input button inside a plugin dialog as an app
            // window!
            return false;
        }
        if (className.startsWith("com.pilipala.")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                if (containsAppOwnedMarker(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<View> getGlobalWindowViews() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Method m =
                        Class.forName("android.view.inspector.WindowInspector")
                                .getMethod("getGlobalWindowViews");
                Object res = m.invoke(null);
                if (res instanceof List) {
                    return new ArrayList<>((List<View>) res);
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
            Object wmg = wmgClass.getMethod("getInstance").invoke(null);
            Field viewsField = wmgClass.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object raw = viewsField.get(wmg);
            if (raw instanceof List) {
                return new ArrayList<>((List<View>) raw);
            }
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    static int resolveDialogWidthPx(int winW, int marginH, int maxCap) {
        int safeWin = Math.max(240, winW);
        int bounded = safeWin - Math.max(0, marginH);
        return Math.max(200, Math.min(bounded, maxCap));
    }

    static int resolveMaxDialogHeightPx(int winH, boolean tv) {
        return Math.max(220, Math.round(Math.max(240, winH) * (tv ? 0.86f : 0.84f)));
    }

    static int resolveMaxQrSizePx(int winH, int dpMin, int dpMax, boolean tv) {
        int ratio = Math.round(Math.max(1, winH) * (tv ? 0.27f : 0.30f));
        return Math.min(dpMax, Math.max(dpMin, ratio));
    }

    static void applyHorizontalMargins(
            ViewGroup.MarginLayoutParams mlp, int left, int top, int right, int bottom) {
        if (mlp == null) return;
        zeroRelativeMargins(mlp);
        mlp.setMargins(left, top, right, bottom);
        if (Build.VERSION.SDK_INT >= 17) {
            mlp.setMarginStart(left);
            mlp.setMarginEnd(right);
        }
    }

    private static void stylePluginDecor(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        try {
            final boolean firstPass = STYLED_DECORS.add(decor);
            DisplayMetrics dm = a.getResources().getDisplayMetrics();
            int winW = a.windowWidth() > 0 ? a.windowWidth() : dm.widthPixels;
            int winH = a.windowHeight() > 0 ? a.windowHeight() : dm.heightPixels;
            final boolean tv = a.isTvDevice();
            final boolean isQrDialog = isStandaloneQrCandidate(a, content);
            final boolean wideConfigDialog =
                    tv
                            && !isQrDialog
                            && (WIDE_DECORS.contains(decor)
                                    || looksLikeWideConfigCenter(content, 0));
            if (wideConfigDialog) {
                WIDE_DECORS.add(decor);
            }
            final int structureHash = computeContentStructureHash(content, 0);
            final Integer prevStructureHash = DECOR_STRUCTURAL_HASH.put(decor, structureHash);
            final boolean structureChanged =
                    firstPass
                            || prevStructureHash == null
                            || prevStructureHash.intValue() != structureHash;
            final int maxDialogWidth =
                    isQrDialog
                            ? (tv
                                    ? resolveDialogWidthPx(winW, a.dp(120), a.dp(380))
                                    : resolveDialogWidthPx(winW, a.dp(36), a.dp(340)))
                            : (tv
                                    ? resolveDialogWidthPx(
                                            winW,
                                            a.dp(wideConfigDialog ? 72 : 88),
                                            a.dp(wideConfigDialog ? 760 : 660))
                                    : resolveDialogWidthPx(winW, a.dp(24), a.dp(408)));
            final int maxDialogHeight = resolveMaxDialogHeightPx(winH, tv);

            decor.setBackground(new ColorDrawable(Color.TRANSPARENT));
            decor.setPadding(0, 0, 0, 0);
            decor.setMinimumWidth(0);
            decor.setMinimumHeight(0);
            adjustWindowLayoutParams(a, decor, maxDialogWidth, maxDialogHeight, false);

            if (firstPass) {
                decor.addOnAttachStateChangeListener(
                        new View.OnAttachStateChangeListener() {
                            @Override
                            public void onViewAttachedToWindow(View v) {}

                            @Override
                            public void onViewDetachedFromWindow(View v) {
                                AccountPanel.setTvOverlaySuspended(a, false, v);
                                mainHandler()
                                        .post(() -> AccountPanel.setTvOverlaySuspended(a, false));
                            }
                        });
                if (Build.VERSION.SDK_INT >= 18) {
                    decor.getViewTreeObserver()
                            .addOnWindowFocusChangeListener(
                                    hasFocus -> {
                                        try {
                                            if (!hasFocus) watch(a);
                                            else if (COMPACTED_QR_DECORS.contains(decor))
                                                compactStandaloneQrDialogToSquare(
                                                        a, decor, content);
                                            else
                                                styleHierarchyPass(
                                                        a, decor, content, maxDialogWidth, winH);
                                        } catch (Throwable ignored) {
                                        }
                                    });
                }
                decor.getViewTreeObserver()
                        .addOnPreDrawListener(
                                new ViewTreeObserver.OnPreDrawListener() {
                                    private int lastMeasuredH = -1;
                                    private long lastPassUptimeMs = 0L;

                                    @Override
                                    public boolean onPreDraw() {
                                        try {
                                            if (!decor.isAttachedToWindow()) {
                                                decor.getViewTreeObserver()
                                                        .removeOnPreDrawListener(this);
                                                return true;
                                            }
                                            if (decor.getPaddingLeft() != 0
                                                    || decor.getPaddingRight() != 0) {
                                                decor.setPadding(0, 0, 0, 0);
                                            }
                                            long now = android.os.SystemClock.uptimeMillis();
                                            if (lastPassUptimeMs == 0L
                                                    || now - lastPassUptimeMs >= 240L) {
                                                lastPassUptimeMs = now;
                                                if (!COMPACTED_QR_DECORS.contains(decor)) {
                                                    refreshSpiderButtonVisualsOnly(a, content);
                                                    if (isStandaloneQrCandidate(a, content)) {
                                                        recheckAsyncQrImages(a, content, winH);
                                                        if (NetdiskQrBubble
                                                                .tryCapturePluginQrWindow(
                                                                        a, decor, content)) {
                                                            CAPTURED_QR_DECORS.add(decor);
                                                            AccountPanel.setTvOverlaySuspended(
                                                                    a, false, decor);
                                                            return true;
                                                        }
                                                        if (tv) {
                                                            compactStandaloneQrDialogToSquare(
                                                                    a, decor, content);
                                                            return true;
                                                        }
                                                    }
                                                }
                                            }
                                            if (COMPACTED_QR_DECORS.contains(decor)) {
                                                return true;
                                            }
                                            View first = content.getChildAt(0);
                                            int curH = first != null ? first.getHeight() : 0;
                                            if (curH > maxDialogHeight
                                                    || (curH > 0
                                                            && curH != lastMeasuredH
                                                            && curH > maxDialogHeight - a.dp(16))
                                                    || (first instanceof ViewGroup
                                                            && !SCROLL_WRAPPED_CARDS.contains(first)
                                                            && !BOUNDS_ENFORCED_CARDS.contains(
                                                                    first)
                                                            && !hasVisibleListOrRecycler(
                                                                    (ViewGroup) first)
                                                            && hasClippedVerticalOverflow(
                                                                    (ViewGroup) first,
                                                                    maxDialogWidth,
                                                                    maxDialogHeight))) {
                                                lastMeasuredH = curH;
                                                enforceVerticalBounds(
                                                        a,
                                                        decor,
                                                        content,
                                                        maxDialogWidth,
                                                        maxDialogHeight);
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        return true;
                                    }
                                });
            }

            if (tv && isQrDialog) {
                if (structureChanged) {
                    compactStandaloneQrDialogToSquare(a, decor, content);
                }
            } else if (structureChanged) {
                styleHierarchyPass(a, decor, content, maxDialogWidth, winH);
                enforceVerticalBounds(a, decor, content, maxDialogWidth, maxDialogHeight);
            }
            if (tv
                    && !CAPTURED_QR_DECORS.contains(decor)
                    && !AUTO_FORWARDED_DECORS.contains(decor)
                    && !NetdiskQrBubble.isBubblePopupShowing()) {
                AccountPanel.setTvOverlaySuspended(a, true);
            }
            if (tv) {
                if (firstPass) {
                    boolean isPopupDecor =
                            decor.findViewById(android.R.id.content) == null
                                    || decor.getClass().getName().contains("PopupWindow$");
                    if (isPopupDecor) {
                        decor.setFocusableInTouchMode(true);
                        decor.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (!dispatchingDismissBack
                                            && keyCode == KeyEvent.KEYCODE_BACK
                                            && event.getAction() == KeyEvent.ACTION_UP) {
                                        dismissPluginDecor(decor, content);
                                        return true;
                                    }
                                    return false;
                                });
                    }
                }
                if (structureChanged) {
                    decor.post(
                            () -> {
                                try {
                                    if (decor.isAttachedToWindow() && decor.findFocus() == null) {
                                        ensureInitialTvFocus(content);
                                    }
                                } catch (Throwable ignored) {
                                }
                            });
                }
            }
        } catch (Throwable t) {
            AppLog.w("PluginDialogStyler", "stylePluginDecor skipped", t);
        }
    }

    private static boolean ensureInitialTvFocus(View v) {
        if (ensureInitialTvFocusPrimary(v)) return true;
        return ensureInitialTvFocusFallback(v);
    }

    private static boolean ensureInitialTvFocusPrimary(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v.isFocusable()
                && v.isEnabled()
                && !(v instanceof ScrollView)
                && !(v instanceof ListView)) {
            if (v.requestFocus()) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            if (vg.getDescendantFocusability() == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                return false;
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (ensureInitialTvFocusPrimary(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static boolean ensureInitialTvFocusFallback(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof ListView && ((ListView) v).getCount() > 0 && v.isEnabled()) {
            v.setFocusable(true);
            if (v.requestFocus()) return true;
        }
        if (v instanceof ScrollView && v.isEnabled()) {
            v.setFocusable(true);
            if (v.requestFocus()) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (ensureInitialTvFocusFallback(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static int computeContentStructureHash(View v, int depth) {
        if (v == null || depth > 8) return 0;
        int h = v.getClass().getName().hashCode() * 31 + v.getVisibility();
        if (v instanceof ListView) {
            ListView lv = (ListView) v;
            h = h * 31 + lv.getCount();
            h = h * 31 + lv.getChildCount();
            return h;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int cnt = vg.getChildCount();
            h = h * 31 + cnt;
            for (int i = 0; i < cnt; i++) {
                h = h * 31 + computeContentStructureHash(vg.getChildAt(i), depth + 1);
            }
        }
        return h;
    }

    private static boolean looksLikeWideConfigCenter(View v, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth > 10) return false;
        if (isGridLayoutView(v) || v instanceof android.widget.TableLayout) return true;
        if (v instanceof LinearLayout
                && ((LinearLayout) v).getOrientation() == LinearLayout.HORIZONTAL) {
            int visChildren = 0;
            for (int i = 0; i < ((LinearLayout) v).getChildCount(); i++) {
                if (((LinearLayout) v).getChildAt(i).getVisibility() == View.VISIBLE) visChildren++;
            }
            if (visChildren >= 3) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (looksLikeWideConfigCenter(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean hasClippedVerticalOverflow(
            ViewGroup cardRoot, int maxWidth, int maxHeight) {
        if (cardRoot == null) return false;
        try {
            cardRoot.measure(
                    View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            return cardRoot.getMeasuredHeight() > maxHeight;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void adjustWindowLayoutParams(
            MainActivity a,
            ViewGroup decor,
            int targetWidth,
            int maxHeight,
            boolean forceClampHeight) {
        try {
            ViewGroup.LayoutParams raw = decor.getLayoutParams();
            if (!(raw instanceof WindowManager.LayoutParams)) return;
            WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) raw;
            boolean changed = false;
            if (a != null
                    && a.isTvDevice()
                    && (wlp.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) {
                wlp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                changed = true;
            }
            if (wlp.width != targetWidth) {
                wlp.width = targetWidth;
                changed = true;
            }
            if ((forceClampHeight && wlp.height != maxHeight)
                    || wlp.height == ViewGroup.LayoutParams.MATCH_PARENT
                    || wlp.height > maxHeight) {
                wlp.height = maxHeight;
                changed = true;
            }
            if (wlp.gravity != Gravity.CENTER
                    || wlp.x != 0
                    || wlp.y != 0
                    || wlp.horizontalMargin != 0f) {
                wlp.gravity = Gravity.CENTER;
                wlp.x = 0;
                wlp.y = 0;
                wlp.horizontalMargin = 0f;
                changed = true;
            }
            if ((wlp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) == 0
                    || wlp.dimAmount < 0.58f) {
                wlp.flags |= WindowManager.LayoutParams.FLAG_DIM_BEHIND;
                wlp.dimAmount = 0.68f;
                changed = true;
            }
            if (changed) {
                WindowManager wm = (WindowManager) a.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) wm.updateViewLayout(decor, wlp);
                decor.requestLayout();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isAncestorOrSelf(View ancestor, View target) {
        if (ancestor == null || target == null) return false;
        View cur = target;
        while (cur != null) {
            if (cur == ancestor) return true;
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return false;
    }

    private static void pruneNonQrSiblingsAndCenter(ViewGroup node, ImageView qrIv, int depth) {
        if (node == null || qrIv == null || depth > 14) return;
        node.setBackground(new ColorDrawable(Color.TRANSPARENT));
        node.setPadding(0, 0, 0, 0);
        node.setMinimumWidth(0);
        node.setMinimumHeight(0);
        if (node instanceof LinearLayout) {
            ((LinearLayout) node).setGravity(Gravity.CENTER);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            View child = node.getChildAt(i);
            if (!isAncestorOrSelf(child, qrIv)) {
                child.setVisibility(View.GONE);
                continue;
            }
            if (child == qrIv) continue;
            ViewGroup.LayoutParams clp = child.getLayoutParams();
            if (clp != null) {
                clp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                clp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                if (clp instanceof ViewGroup.MarginLayoutParams) {
                    applyHorizontalMargins((ViewGroup.MarginLayoutParams) clp, 0, 0, 0, 0);
                }
                if (clp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) clp).weight = 0f;
                    ((LinearLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                } else if (clp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                }
                child.setLayoutParams(clp);
            }
            if (child instanceof ViewGroup) {
                pruneNonQrSiblingsAndCenter((ViewGroup) child, qrIv, depth + 1);
            }
        }
    }

    private static void compactStandaloneQrDialogToSquare(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        if (a == null || decor == null || content == null || !isStandaloneQrCandidate(a, content))
            return;
        ImageView qrIv = findFirstContentImageView(content, 0);
        if (qrIv == null) return;
        COMPACTED_QR_DECORS.add(decor);

        final int squareSide = a.dp(212);
        final int pad = a.dp(8);
        final int qrBox = squareSide - pad * 2;

        clearAncestorsUpToDecor(content, decor);
        adjustWindowLayoutParams(a, decor, squareSide, squareSide, true);

        View firstChild = content.getChildAt(0);
        ViewGroup cardRoot = firstChild instanceof ViewGroup ? (ViewGroup) firstChild : content;
        pruneNonQrSiblingsAndCenter(cardRoot, qrIv, 0);

        ViewGroup.LayoutParams cardLp = cardRoot.getLayoutParams();
        if (cardLp != null) {
            cardLp.width = squareSide;
            cardLp.height = squareSide;
            if (cardLp instanceof ViewGroup.MarginLayoutParams) {
                applyHorizontalMargins((ViewGroup.MarginLayoutParams) cardLp, 0, 0, 0, 0);
            }
            if (cardLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) cardLp).gravity = Gravity.CENTER;
            }
            cardRoot.setLayoutParams(cardLp);
        }

        GradientDrawable squareBg = new GradientDrawable();
        squareBg.setColor(0xf5191d28);
        squareBg.setCornerRadius(a.dp(16));
        squareBg.setStroke(Math.max(1, a.dp(1)), 0x46ffffff);
        cardRoot.setBackground(
                TvGlassTier.createLiquidPanel(a, a.dp(16), TvGlassTier.currentTier(a)));
        cardRoot.setPadding(pad, pad, pad, pad);
        cardRoot.setMinimumWidth(0);
        cardRoot.setMinimumHeight(0);
        cardRoot.setClipToPadding(true);
        cardRoot.setClipChildren(true);
        if (Build.VERSION.SDK_INT >= 21) {
            cardRoot.setClipToOutline(true);
        }
        cardRoot.setTag("plugin-dialog-card");

        qrIv.setTranslationX(0f);
        qrIv.setTranslationY(0f);
        ViewGroup.LayoutParams qlp = qrIv.getLayoutParams();
        if (qlp == null) {
            qlp = new FrameLayout.LayoutParams(qrBox, qrBox);
        }
        qlp.width = qrBox;
        qlp.height = qrBox;
        if (qlp instanceof ViewGroup.MarginLayoutParams) {
            applyHorizontalMargins((ViewGroup.MarginLayoutParams) qlp, 0, 0, 0, 0);
        }
        if (qlp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) qlp).weight = 0f;
            ((LinearLayout.LayoutParams) qlp).gravity = Gravity.CENTER;
        } else if (qlp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) qlp).gravity = Gravity.CENTER;
        }
        qrIv.setLayoutParams(qlp);

        GradientDrawable qrPad = new GradientDrawable();
        qrPad.setShape(GradientDrawable.RECTANGLE);
        qrPad.setCornerRadius(a.dp(11));
        qrPad.setColor(Color.WHITE);
        qrIv.setBackground(qrPad);
        int innerPad = a.dp(5);
        qrIv.setPadding(innerPad, innerPad, innerPad, innerPad);
        qrIv.setScaleType(ImageView.ScaleType.FIT_CENTER);

        cardRoot.setFocusable(true);
        cardRoot.setFocusableInTouchMode(true);
        cardRoot.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (!dispatchingDismissBack
                            && (keyCode == KeyEvent.KEYCODE_BACK
                                    || keyCode == KeyEvent.KEYCODE_ESCAPE)
                            && event.getAction() == KeyEvent.ACTION_UP) {
                        dismissPluginDecor(decor, content);
                        return true;
                    }
                    return false;
                });
        cardRoot.post(cardRoot::requestFocus);
        cardRoot.requestLayout();
    }

    private static void enforceVerticalBounds(
            MainActivity a, ViewGroup decor, ViewGroup content, int maxWidth, int maxHeight) {
        View firstChild = content.getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return;
        ViewGroup cardRoot = (ViewGroup) firstChild;
        constrainListViewHeights(a, cardRoot, maxHeight);
        boolean hasVisibleList = hasVisibleListOrRecycler(cardRoot);
        if (BOUNDS_ENFORCED_CARDS.contains(cardRoot) && hasVisibleList) {
            return;
        }
        cardRoot.measure(
                View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int desiredH = Math.max(cardRoot.getMeasuredHeight(), cardRoot.getHeight());
        if (desiredH <= maxHeight && !hasVisibleList) return;
        if (desiredH <= maxHeight && hasVisibleList) {
            // ListView/RecyclerView under UNSPECIFIED only measures ~1 row; clamp window height
            // when a list lives inside a tall dialog so bottom buttons stay reachable.
            View btnPanel = findChildByResName(cardRoot, "buttonPanel", 0);
            if (btnPanel == null || btnPanel.getVisibility() != View.VISIBLE) return;
        }

        // Clamp window height and ensure the body region scrolls cleanly inside cardRoot!
        BOUNDS_ENFORCED_CARDS.add(cardRoot);
        adjustWindowLayoutParams(a, decor, maxWidth, maxHeight, true);
        ViewGroup.LayoutParams cardLp = cardRoot.getLayoutParams();
        if (cardLp != null && cardLp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            cardLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            cardRoot.setLayoutParams(cardLp);
        }
        if (SCROLL_WRAPPED_CARDS.contains(cardRoot)) return;

        View customPanel = findChildByResName(cardRoot, "customPanel", 0);
        if (customPanel instanceof ViewGroup && customPanel.getVisibility() == View.VISIBLE) {
            if (!containsScrollable((ViewGroup) customPanel)) {
                wrapChildrenInScrollView(a, (ViewGroup) customPanel);
            }
            if (customPanel.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp =
                        (LinearLayout.LayoutParams) customPanel.getLayoutParams();
                clp.height = 0;
                clp.weight = 1f;
                customPanel.setLayoutParams(clp);
            }
            SCROLL_WRAPPED_CARDS.add(cardRoot);
            return;
        }
        if (containsScrollable(cardRoot)) {
            SCROLL_WRAPPED_CARDS.add(cardRoot);
            return;
        }
        boolean isAlertParent = isAlertDialogParentPanel(cardRoot, resourceEntryName(cardRoot));
        if (isAlertParent) {
            View contentPanel = findChildByResName(cardRoot, "contentPanel", 0);
            if (contentPanel instanceof ViewGroup && contentPanel.getVisibility() == View.VISIBLE) {
                wrapChildrenInScrollView(a, (ViewGroup) contentPanel);
                if (contentPanel.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams) contentPanel.getLayoutParams();
                    clp.height = 0;
                    clp.weight = 1f;
                    contentPanel.setLayoutParams(clp);
                }
                SCROLL_WRAPPED_CARDS.add(cardRoot);
                return;
            }
        }
        if (cardRoot instanceof RelativeLayout || cardRoot instanceof FrameLayout) {
            // Preserve RelativeLayout/FrameLayout child rules intact by wrapping cardRoot's single
            // subtree inside a ScrollView rather than flattening into a vertical LinearLayout.
            wrapSingleContainerInScrollView(a, content, cardRoot);
            SCROLL_WRAPPED_CARDS.add(cardRoot);
            return;
        }
        wrapChildrenInScrollView(a, cardRoot);
        SCROLL_WRAPPED_CARDS.add(cardRoot);
    }

    private static void constrainListViewHeights(MainActivity a, ViewGroup root, int maxDialogH) {
        if (root == null) return;
        int maxListH = Math.max(a.dp(160), (maxDialogH * 62) / 100);
        constrainListViewHeightsWalk(root, maxListH, 0);
    }

    private static void constrainListViewHeightsWalk(View v, int maxListH, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth > 14) return;
        boolean isList = isListOrRecyclerView(v);
        if (isList && v.getParent() instanceof LinearLayout) {
            LinearLayout parent = (LinearLayout) v.getParent();
            if (parent.getOrientation() == LinearLayout.VERTICAL && parent.getChildCount() >= 2) {
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
                    if (llp.height > maxListH) {
                        llp.height = maxListH;
                        v.setLayoutParams(llp);
                    }
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                constrainListViewHeightsWalk(vg.getChildAt(i), maxListH, depth + 1);
            }
        }
    }

    private static boolean isListOrRecyclerView(View v) {
        if (v == null) return false;
        if (v instanceof ListView || v instanceof android.widget.GridView) return true;
        String cls = v.getClass().getName();
        return cls != null && (cls.contains("RecyclerView") || cls.contains("ExpandableListView"));
    }

    private static boolean hasVisibleListOrRecycler(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (isListOrRecyclerView(v)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (hasVisibleListOrRecycler(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    static boolean containsScrollable(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof ScrollView || isListOrRecyclerView(v)) return true;
        String cls = v.getClass().getName();
        if (cls != null && cls.contains("NestedScrollView")) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsScrollable(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void wrapSingleContainerInScrollView(
            MainActivity a, ViewGroup content, ViewGroup cardRoot) {
        if (content == null || cardRoot == null || cardRoot.getParent() != content) return;
        int idx = content.indexOfChild(cardRoot);
        if (idx < 0) return;
        Drawable bg = cardRoot.getBackground();
        int pl = cardRoot.getPaddingLeft();
        int pt = cardRoot.getPaddingTop();
        int pr = cardRoot.getPaddingRight();
        int pb = cardRoot.getPaddingBottom();
        content.removeViewAt(idx);
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        sv.setBackground(bg);
        sv.setPadding(pl, pt, pr, pb);
        sv.setClipToPadding(true);
        if (Build.VERSION.SDK_INT >= 21) sv.setClipToOutline(true);
        cardRoot.setBackgroundColor(Color.TRANSPARENT);
        cardRoot.setPadding(0, 0, 0, 0);
        sv.addView(
                cardRoot,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(
                sv,
                idx,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static View findChildByResName(View v, String name, int depth) {
        if (v == null || depth > 8) return null;
        if (name.equals(resourceEntryName(v))) return v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findChildByResName(vg.getChildAt(i), name, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void wrapChildrenInScrollView(MainActivity a, ViewGroup container) {
        if (container == null || container.getChildCount() == 0) return;
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(false);
        LinearLayout inner = new LinearLayout(a);
        inner.setOrientation(LinearLayout.VERTICAL);
        List<View> moved = new ArrayList<>();
        for (int i = 0; i < container.getChildCount(); i++) {
            moved.add(container.getChildAt(i));
        }
        container.removeAllViews();
        for (View child : moved) {
            ViewGroup.LayoutParams oldLp = child.getLayoutParams();
            LinearLayout.LayoutParams newLp =
                    oldLp instanceof LinearLayout.LayoutParams
                            ? (LinearLayout.LayoutParams) oldLp
                            : new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
            inner.addView(child, newLp);
        }
        sv.addView(
                inner,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(
                sv,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static void recheckAsyncQrImages(MainActivity a, View v, int winH) {
        if (v == null) return;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            Drawable d = iv.getDrawable();
            if (d != null && d.getIntrinsicWidth() >= 120) {
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                int maxQr =
                        resolveMaxQrSizePx(
                                winH,
                                a.dp(a.isTvDevice() ? 132 : 148),
                                a.dp(a.isTvDevice() ? 168 : 196),
                                a.isTvDevice());
                if (lp != null && (lp.width <= 0 || lp.width > maxQr || lp.height > maxQr)) {
                    styleQrOrIconImageView(a, iv, resourceEntryName(iv), winH);
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                recheckAsyncQrImages(a, vg.getChildAt(i), winH);
            }
        }
    }

    static boolean isAlertDialogParentPanel(View v, String resName) {
        if (v == null) return false;
        if ("parentPanel".equals(resName)) return true;
        String cls = v.getClass().getName();
        return cls != null && cls.contains("AlertDialogLayout");
    }

    static boolean isValidFrameworkOrAppResourceId(int id) {
        return id != View.NO_ID && (id >>> 24) != 0;
    }

    static int resolveOptionTitleMaxWidth(int maxInnerW, int minTitlePx) {
        return Math.max(minTitlePx, (Math.max(1, maxInnerW) * 48) / 100);
    }

    static boolean isLabelWithTrailingHintRow(
            int childCount,
            boolean firstIsDecorativeIconOrDot,
            boolean titleIsPlainText,
            boolean hintIsPlainText,
            boolean hintIsToggleOrBadge) {
        if (hintIsToggleOrBadge || !titleIsPlainText || !hintIsPlainText) return false;
        return (childCount == 3 && firstIsDecorativeIconOrDot) || childCount == 2;
    }

    private static void styleHierarchyPass(
            MainActivity a, ViewGroup decor, ViewGroup content, int maxDialogWidth, int winH) {
        // Strip OEM 9-patch backgrounds, inset paddings, and margins from content up to DecorView
        clearAncestorsUpToDecor(content, decor);

        View firstChild = content.getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return;
        ViewGroup cardRoot = (ViewGroup) firstChild;
        boolean tv = a.isTvDevice();
        int cardPadH = a.dp(tv ? 20 : 16);
        int cardPadTop = a.dp(16);
        int cardPadBot = a.dp(14);
        boolean isAlertParent = isAlertDialogParentPanel(cardRoot, resourceEntryName(cardRoot));

        ViewGroup.LayoutParams cardLp = cardRoot.getLayoutParams();
        if (cardLp != null) {
            boolean lpDirty = false;
            if (cardLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cardLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpDirty = true;
            }
            if (cardLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) cardLp;
                if (mlp.leftMargin != 0
                        || mlp.rightMargin != 0
                        || mlp.topMargin != 0
                        || mlp.bottomMargin != 0) {
                    mlp.setMargins(0, 0, 0, 0);
                    zeroRelativeMargins(mlp);
                    lpDirty = true;
                }
            }
            if (lpDirty) cardRoot.setLayoutParams(cardLp);
        }

        if (STYLED_CARD_ROOTS.add(cardRoot)) {
            // Match iOS 26 / CatTV frosted obsidian-crystal palette
            GradientDrawable glassCard =
                    new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[] {0xdc171c28, 0xe810141e});
            glassCard.setCornerRadius(a.dp(28));
            glassCard.setStroke(Math.max(1, a.dp(1f)), 0x62ffffff);
            cardRoot.setBackground(
                    tv
                            ? TvGlassTier.createLiquidPanel(a, a.dp(28), TvGlassTier.currentTier(a))
                            : glassCard);
            // AOSP AlertDialogLayout.tryOnMeasure() passes the raw parent widthMeasureSpec to
            // topPanel/customPanel/buttonPanel without subtracting cardRoot horizontal padding,
            // shifting every child panel right by cardPadH and clipping trailing badges. Keep
            // horizontal padding on cardRoot's direct panel children instead of AlertDialogLayout.
            cardRoot.setPadding(
                    isAlertParent ? 0 : cardPadH,
                    cardPadTop,
                    isAlertParent ? 0 : cardPadH,
                    cardPadBot);
            cardRoot.setMinimumWidth(0);
            cardRoot.setMinimumHeight(0);
            cardRoot.setClipToPadding(true);
            cardRoot.setClipChildren(true);
            if (Build.VERSION.SDK_INT >= 21) {
                cardRoot.setClipToOutline(true);
            }
            if (cardRoot.getTag() == null) {
                cardRoot.setTag("plugin-dialog-card");
            }
        } else if (isAlertParent
                && (cardRoot.getPaddingLeft() != 0 || cardRoot.getPaddingRight() != 0)) {
            cardRoot.setPadding(0, cardPadTop, 0, cardPadBot);
        }

        int alertChildPadH = isAlertParent ? cardPadH : 0;
        int maxInnerW = Math.max(a.dp(200), maxDialogWidth - cardPadH * 2);
        styleSubtree(a, cardRoot, cardRoot, maxInnerW, winH, 0, alertChildPadH);
        styleAlertButtonBar(a, cardRoot, maxInnerW);
        cardRoot.requestLayout();
    }

    private static void clearAncestorsUpToDecor(View start, View stop) {
        View cur = start;
        while (cur != null) {
            cur.setBackground(new ColorDrawable(Color.TRANSPARENT));
            if (cur.getPaddingLeft() != 0
                    || cur.getPaddingTop() != 0
                    || cur.getPaddingRight() != 0
                    || cur.getPaddingBottom() != 0) {
                cur.setPadding(0, 0, 0, 0);
            }
            ViewGroup.LayoutParams lp = cur.getLayoutParams();
            if (cur != stop && lp != null) {
                boolean changed = false;
                if (lp.width > 0) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.leftMargin != 0
                            || mlp.rightMargin != 0
                            || mlp.topMargin != 0
                            || mlp.bottomMargin != 0) {
                        mlp.setMargins(0, 0, 0, 0);
                        zeroRelativeMargins(mlp);
                        changed = true;
                    }
                }
                if (changed) cur.setLayoutParams(lp);
            }
            if (cur == stop || !(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
    }

    private static void zeroRelativeMargins(ViewGroup.MarginLayoutParams mlp) {
        if (Build.VERSION.SDK_INT >= 17) {
            mlp.setMarginStart(0);
            mlp.setMarginEnd(0);
        }
    }

    private static void styleSubtree(
            final MainActivity a,
            final View v,
            final ViewGroup cardRoot,
            final int maxInnerW,
            final int winH,
            final int depth) {
        styleSubtree(a, v, cardRoot, maxInnerW, winH, depth, 0);
    }

    private static void styleSubtree(
            final MainActivity a,
            final View v,
            final ViewGroup cardRoot,
            final int maxInnerW,
            final int winH,
            final int depth,
            final int alertChildPadH) {
        if (v == null || depth > 28) return;

        String resName = resourceEntryName(v);
        if ("titleDividerNoCustom".equals(resName)
                || "titleDivider".equals(resName)
                || "scrollIndicatorUp".equals(resName)
                || "scrollIndicatorDown".equals(resName)
                || "textSpacerNoButtons".equals(resName)
                || "textSpacerNoTitle".equals(resName)) {
            v.setVisibility(View.GONE);
            return;
        }

        if (v != cardRoot && TvQrInputHelper.TAG_WRAPPED_INPUT.equals(v.getTag())) {
            // Preserve our own wrapped QR input row intact
            return;
        }

        boolean inHScroll = isInsideHorizontalScrollView(v);
        boolean inHorizontalRow =
                v.getParent() instanceof LinearLayout
                        && ((LinearLayout) v.getParent()).getOrientation()
                                == LinearLayout.HORIZONTAL;
        boolean inRelativeRow = v.getParent() instanceof RelativeLayout;
        boolean inGridCell = isGridLayoutView(v.getParent());
        boolean inTableRow = v.getParent() instanceof android.widget.TableRow;

        // Clamp oversized fixed widths/heights & excessive horizontal margins on ANY view
        if (v != cardRoot && !inHScroll) {
            suppressDecorativeOvalIfNeeded(a, v);
            if (v.getVisibility() == View.GONE) {
                return;
            }
            clampOversizedBounds(
                    a,
                    v,
                    maxInnerW,
                    winH,
                    inHorizontalRow || inRelativeRow || inGridCell || inTableRow);
        }

        // Detect Pan.java LoginShow row: Horizontal LinearLayout containing account + status toggle
        if (v instanceof LinearLayout
                && !(v instanceof android.widget.TableRow)
                && isSpiderDriveRow((LinearLayout) v)) {
            styleSpiderDriveRow(a, (LinearLayout) v);
            return;
        }

        // Detect generic horizontal button row inside spider custom layouts (including cardRoot)
        if (v instanceof LinearLayout
                && !(v instanceof android.widget.TableRow)
                && !"buttonPanel".equals(resName)
                && !inHScroll
                && isPluginHorizontalButtonBar((LinearLayout) v)) {
            stylePluginHorizontalButtonBar(a, (LinearLayout) v, maxInnerW);
            return;
        }

        // Detect any other horizontal LinearLayout and constrain child widths so nothing overflows
        if (v instanceof LinearLayout
                && !(v instanceof android.widget.TableRow)
                && !"buttonPanel".equals(resName)
                && ((LinearLayout) v).getOrientation() == LinearLayout.HORIZONTAL
                && ((LinearLayout) v).getChildCount() >= 1
                && !inHScroll) {
            normalizeHorizontalOverflowRow(a, (LinearLayout) v, maxInnerW);
        }

        if (isGridLayoutView(v)) {
            normalizeGridLayout(a, (ViewGroup) v, maxInnerW);
        }

        if (v instanceof android.widget.TableLayout) {
            android.widget.TableLayout tl = (android.widget.TableLayout) v;
            tl.setShrinkAllColumns(true);
            tl.setStretchAllColumns(true);
        }

        // Normalize all intermediate ViewGroups so hardcoded widths (e.g. 500dp) or OEM AlertDialog
        // 24dp panel paddings never push child buttons past cardRoot's right edge
        if (v != cardRoot
                && v instanceof ViewGroup
                && shouldExpandToMatchParent(
                        inHScroll, inHorizontalRow || inRelativeRow || inGridCell || inTableRow)) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null) {
                boolean changed = false;
                boolean shouldFillWidth =
                        lp.width > 0
                                || v instanceof ScrollView
                                || v instanceof FrameLayout
                                || v instanceof ListView
                                || v instanceof android.widget.TableLayout
                                || (v instanceof LinearLayout
                                        && ((LinearLayout) v).getOrientation()
                                                == LinearLayout.VERTICAL)
                                || isFrameworkPanelName(resName);
                if (shouldFillWidth && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.leftMargin != 0 || mlp.rightMargin != 0) {
                        mlp.leftMargin = 0;
                        mlp.rightMargin = 0;
                        zeroRelativeMargins(mlp);
                        changed = true;
                    }
                }
                if (changed) v.setLayoutParams(lp);
            }
            v.setMinimumWidth(0);
            if (isFrameworkPanelName(resName)) {
                v.setMinimumHeight(0);
            }
            if (!(v instanceof ListView)) {
                boolean isDirectAlertChild =
                        alertChildPadH > 0 && depth == 1 && v.getParent() == cardRoot;
                boolean isClickableHorizontalRow =
                        v instanceof LinearLayout
                                && ((LinearLayout) v).getOrientation() == LinearLayout.HORIZONTAL
                                && (v.hasOnClickListeners() || v.isClickable());
                if (v.getBackground() != null
                        && !(v.getBackground() instanceof StyledSpiderStateBg)
                        && !(v.getBackground() instanceof StyledSpiderButtonBg)) {
                    v.setBackgroundColor(Color.TRANSPARENT);
                }
                if (isDirectAlertChild) {
                    int topP = Math.min(v.getPaddingTop(), a.dp(4));
                    int botP = Math.min(v.getPaddingBottom(), a.dp(4));
                    if (v.getPaddingLeft() != alertChildPadH
                            || v.getPaddingRight() != alertChildPadH
                            || v.getPaddingTop() != topP
                            || v.getPaddingBottom() != botP) {
                        v.setPadding(alertChildPadH, topP, alertChildPadH, botP);
                    }
                } else if (!isClickableHorizontalRow
                        && (v.getPaddingLeft() != 0 || v.getPaddingRight() != 0)) {
                    int topP = Math.min(v.getPaddingTop(), a.dp(4));
                    int botP = Math.min(v.getPaddingBottom(), a.dp(4));
                    v.setPadding(0, topP, 0, botP);
                }
                if (v instanceof ScrollView) {
                    ((ScrollView) v).setVerticalScrollBarEnabled(false);
                }
            }
        }

        if (v instanceof ListView) {
            styleListView(a, (ListView) v, maxInnerW);
            return;
        }

        if (v instanceof ImageView) {
            styleQrOrIconImageView(a, (ImageView) v, resName, winH);
            return;
        }

        if (v instanceof EditText) {
            int beforeCount =
                    v.getParent() instanceof ViewGroup
                            ? ((ViewGroup) v.getParent()).getChildCount()
                            : -1;
            styleEditText(
                    a,
                    (EditText) v,
                    inHScroll,
                    inHorizontalRow || inRelativeRow || inGridCell || inTableRow);
            if (v.getParent() instanceof LinearLayout
                    && ((LinearLayout) v.getParent()).getOrientation() == LinearLayout.HORIZONTAL
                    && ((LinearLayout) v.getParent()).getChildCount() != beforeCount
                    && !inHScroll) {
                normalizeHorizontalOverflowRow(a, (LinearLayout) v.getParent(), maxInnerW);
            }
            return;
        }

        if (isPluginToggleWidget(v)) {
            styleCompoundToggle(a, v);
            return;
        }

        if (v instanceof Button) {
            styleGenericPluginButton(
                    a,
                    (Button) v,
                    inHScroll,
                    inHorizontalRow || inRelativeRow || inGridCell || inTableRow,
                    maxInnerW);
            capTextViewMaxWidth((Button) v, maxInnerW);
            return;
        }

        if (v instanceof TextView) {
            stylePluginTextView(
                    a,
                    (TextView) v,
                    resName,
                    inHScroll,
                    inHorizontalRow || inRelativeRow || inGridCell || inTableRow,
                    maxInnerW);
            capTextViewMaxWidth((TextView) v, maxInnerW);
            return;
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            if (vg instanceof RelativeLayout && vg.getChildCount() >= 2) {
                normalizeRelativeOverflowRow(a, (RelativeLayout) vg, maxInnerW);
            }
            int childMaxInnerW = maxInnerW;
            if (isGridLayoutView(vg)) {
                int cols = resolveGridColumnCount(vg);
                if (cols > 1) {
                    childMaxInnerW = Math.max(a.dp(72), (maxInnerW - a.dp(8) * (cols - 1)) / cols);
                }
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleSubtree(
                        a,
                        vg.getChildAt(i),
                        cardRoot,
                        childMaxInnerW,
                        winH,
                        depth + 1,
                        alertChildPadH);
            }
            if (a.isTvDevice()
                    && vg != cardRoot
                    && !(vg instanceof ScrollView)
                    && (vg.hasOnClickListeners()
                            || (vg.isClickable() && !hasFocusableDescendant(vg)))
                    && !hasFocusableDescendant(vg)) {
                vg.setFocusable(true);
                vg.setFocusableInTouchMode(false);
                if (!(vg.getBackground() instanceof StyledSpiderStateBg)
                        && !(vg.getBackground() instanceof StyledSpiderButtonBg)) {
                    vg.setBackground(
                            buildStatefulPill(
                                    a,
                                    "vg:" + System.identityHashCode(vg),
                                    a.dp(12),
                                    0x14ffffff,
                                    0x20ffffff,
                                    0.7f,
                                    0x36ffffff,
                                    0xffffffff));
                }
            }
        }
    }

    private static boolean hasFocusableDescendant(ViewGroup vg) {
        if (vg == null || vg.getDescendantFocusability() == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            return false;
        }
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c.isFocusable() && c.isClickable()) return true;
            if (c instanceof ViewGroup && hasFocusableDescendant((ViewGroup) c)) return true;
        }
        return false;
    }

    private static boolean isInsideHorizontalScrollView(View v) {
        android.view.ViewParent p = v != null ? v.getParent() : null;
        int hops = 0;
        while (p instanceof View && hops++ < 10) {
            if (p instanceof HorizontalScrollView) return true;
            p = p.getParent();
        }
        return false;
    }

    static boolean isGridLayoutView(Object obj) {
        if (obj == null) return false;
        if (obj instanceof android.widget.GridLayout) return true;
        String cls = obj.getClass().getName();
        return cls != null && cls.endsWith("GridLayout");
    }

    private static int resolveGridColumnCount(ViewGroup grid) {
        if (grid instanceof android.widget.GridLayout) {
            return Math.max(1, ((android.widget.GridLayout) grid).getColumnCount());
        }
        try {
            Method m = grid.getClass().getMethod("getColumnCount");
            Object res = m.invoke(grid);
            if (res instanceof Integer) return Math.max(1, (Integer) res);
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static void normalizeGridLayout(MainActivity a, ViewGroup grid, int maxInnerW) {
        if (grid == null) return;
        grid.setMinimumWidth(0);
        grid.setClipChildren(true);
        grid.setClipToPadding(true);
        int cols = resolveGridColumnCount(grid);
        int availW =
                Math.max(a.dp(160), maxInnerW - grid.getPaddingLeft() - grid.getPaddingRight());
        int gap = a.dp(8);
        int cellW = Math.max(a.dp(64), (availW - gap * Math.max(0, cols - 1)) / Math.max(1, cols));
        for (int i = 0; i < grid.getChildCount(); i++) {
            View c = grid.getChildAt(i);
            if (c.getVisibility() == View.GONE) continue;
            c.setMinimumWidth(0);
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (lp != null) {
                boolean dirty = false;
                if (lp.width == ViewGroup.LayoutParams.MATCH_PARENT || lp.width > cellW) {
                    lp.width = cellW;
                    dirty = true;
                }
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    int lm = Math.max(0, Math.min(mlp.leftMargin, a.dp(4)));
                    int rm = Math.max(0, Math.min(mlp.rightMargin, a.dp(4)));
                    if (lm != mlp.leftMargin || rm != mlp.rightMargin) {
                        applyHorizontalMargins(
                                mlp,
                                lm,
                                Math.max(0, mlp.topMargin),
                                rm,
                                Math.max(0, mlp.bottomMargin));
                        dirty = true;
                    }
                }
                if (dirty) c.setLayoutParams(lp);
            }
            if (c instanceof TextView) {
                capTextViewMaxWidth((TextView) c, cellW);
            }
        }
    }

    private static void capTextViewMaxWidth(TextView tv, int capPx) {
        if (tv == null || capPx <= 0) return;
        int cur = tv.getMaxWidth();
        tv.setMaxWidth(cur > 0 ? Math.min(cur, capPx) : capPx);
    }

    private static void normalizeRelativeOverflowRow(
            MainActivity a, RelativeLayout row, int maxInnerW) {
        row.setMinimumWidth(0);
        row.setClipChildren(true);
        row.setClipToPadding(true);
        ViewGroup.LayoutParams rowLp = row.getLayoutParams();
        if (rowLp != null) {
            boolean nestedHorizontal =
                    row.getParent() instanceof HorizontalScrollView
                            || row.getParent() instanceof RelativeLayout
                            || (row.getParent() instanceof LinearLayout
                                    && ((LinearLayout) row.getParent()).getOrientation()
                                            == LinearLayout.HORIZONTAL);
            if (!nestedHorizontal && rowLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                rowLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                row.setLayoutParams(rowLp);
            } else if (nestedHorizontal && rowLp.width > maxInnerW) {
                rowLp.width = maxInnerW;
                row.setLayoutParams(rowLp);
            }
        }
        if (row.getPaddingLeft() > a.dp(16) || row.getPaddingRight() > a.dp(16)) {
            row.setPadding(
                    Math.min(row.getPaddingLeft(), a.dp(12)),
                    row.getPaddingTop(),
                    Math.min(row.getPaddingRight(), a.dp(12)),
                    row.getPaddingBottom());
        }
        int capM = a.dp(10);
        int rightReserved = 0;
        View rightAnchor = null;
        int childCount = row.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View c = row.getChildAt(i);
            c.setMinimumWidth(0);
            if (Math.abs(c.getTranslationX()) > a.dp(4)) c.setTranslationX(0f);
            if (Math.abs(c.getTranslationY()) > a.dp(4)) c.setTranslationY(0f);
            if (c.getVisibility() == View.GONE) continue;
            if (c.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) c.getLayoutParams();
                int lm = Math.max(0, Math.min(rlp.leftMargin, capM));
                int rm = Math.max(0, Math.min(rlp.rightMargin, capM));
                int tm = Math.max(0, rlp.topMargin);
                int bm = Math.max(0, rlp.bottomMargin);
                if (lm != rlp.leftMargin
                        || rm != rlp.rightMargin
                        || tm != rlp.topMargin
                        || bm != rlp.bottomMargin) {
                    applyHorizontalMargins(rlp, lm, tm, rm, bm);
                    c.setLayoutParams(rlp);
                }
                int[] rules = rlp.getRules();
                boolean alignedRight =
                        rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0
                                || (Build.VERSION.SDK_INT >= 17
                                        && rules[RelativeLayout.ALIGN_PARENT_END] != 0)
                                || (childCount == 2
                                        && i == 1
                                        && (isPluginToggleWidget(c) || c instanceof Button));
                if (alignedRight) {
                    if (rlp.width == ViewGroup.LayoutParams.MATCH_PARENT
                            || rlp.width > maxInnerW / 2) {
                        rlp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        c.setLayoutParams(rlp);
                    }
                    if (isPluginToggleWidget(c) && rightAnchor == null) {
                        rightAnchor = c;
                    } else if (rightAnchor == null) {
                        rightAnchor = c;
                    }
                    int estW = c.getMeasuredWidth() > 0 ? c.getMeasuredWidth() : rlp.width;
                    if (estW <= 0) estW = isPluginToggleWidget(c) ? a.dp(84) : a.dp(96);
                    estW = Math.min(estW, maxInnerW / 2);
                    rightReserved = Math.max(rightReserved, estW + a.dp(10) + rm);
                }
            }
        }
        int leftBudget = Math.max(a.dp(88), maxInnerW - rightReserved);
        if (rightAnchor != null && rightAnchor.getId() == View.NO_ID) {
            rightAnchor.setId(View.generateViewId());
        }
        for (int i = 0; i < childCount; i++) {
            View c = row.getChildAt(i);
            if (c == rightAnchor || c.getVisibility() == View.GONE) continue;
            if (c.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) c.getLayoutParams();
                int[] rules = rlp.getRules();
                boolean alignedRight =
                        rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0
                                || (Build.VERSION.SDK_INT >= 17
                                        && rules[RelativeLayout.ALIGN_PARENT_END] != 0);
                boolean positionedVertically =
                        rules[RelativeLayout.BELOW] != 0 || rules[RelativeLayout.ABOVE] != 0;
                if (!alignedRight && !positionedVertically) {
                    if (rightAnchor != null
                            && rules[RelativeLayout.LEFT_OF] == 0
                            && (Build.VERSION.SDK_INT < 17
                                    || rules[RelativeLayout.START_OF] == 0)) {
                        rlp.addRule(RelativeLayout.LEFT_OF, rightAnchor.getId());
                    }
                    if (rlp.width > leftBudget) {
                        rlp.width = leftBudget;
                    }
                    c.setLayoutParams(rlp);
                }
            }
            if (c instanceof TextView) {
                capTextViewMaxWidth((TextView) c, leftBudget);
            }
        }
    }

    private static void clampOversizedBounds(
            MainActivity a, View v, int maxInnerW, int winH, boolean inHorizontalRow) {
        if (Math.abs(v.getTranslationX()) > a.dp(4)) {
            v.setTranslationX(0f);
        }
        if (Math.abs(v.getTranslationY()) > a.dp(4)) {
            v.setTranslationY(0f);
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return;
        boolean changed = false;
        int maxChildH = Math.max(a.dp(180), Math.round(winH * 0.68f));
        if (lp.width > maxInnerW) {
            lp.width = inHorizontalRow ? maxInnerW : ViewGroup.LayoutParams.MATCH_PARENT;
            changed = true;
        }
        if (lp.height > maxChildH && !(v instanceof ScrollView) && !(v instanceof ListView)) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            changed = true;
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            int capM = a.dp(10);
            int leftM = Math.max(0, Math.min(mlp.leftMargin, capM));
            int rightM = Math.max(0, Math.min(mlp.rightMargin, capM));
            int topM = Math.max(0, mlp.topMargin);
            int botM = Math.max(0, mlp.bottomMargin);
            if (leftM != mlp.leftMargin
                    || rightM != mlp.rightMargin
                    || topM != mlp.topMargin
                    || botM != mlp.bottomMargin) {
                applyHorizontalMargins(mlp, leftM, topM, rightM, botM);
                changed = true;
            }
        }
        if (changed) {
            v.setLayoutParams(lp);
        }
    }

    private static boolean isFrameworkPanelName(String resName) {
        return "parentPanel".equals(resName)
                || "topPanel".equals(resName)
                || "title_template".equals(resName)
                || "contentPanel".equals(resName)
                || "scrollView".equals(resName)
                || "customPanel".equals(resName)
                || "custom".equals(resName)
                || "buttonPanel".equals(resName);
    }

    private static boolean isSpiderDriveRow(LinearLayout row) {
        if (row.getOrientation() != LinearLayout.HORIZONTAL) return false;
        int count = row.getChildCount();
        if (count < 2 || count > 4) return false;
        boolean hasDriveLabel = false;
        boolean hasStatusOrButton = false;
        for (int i = 0; i < count; i++) {
            View child = row.getChildAt(i);
            if (isPluginToggleWidget(child)) {
                return false;
            }
            if (child instanceof TextView) {
                String t = textOf((TextView) child);
                if (!isDriveLoginBadgeLabel(t)
                        && (detectDriveKeyFromLabel(t) != null || t.contains("登录"))) {
                    hasDriveLabel = true;
                }
                if (isDriveStatusToggleLabel(t)
                        || isDriveLoginBadgeLabel(t)
                        || child instanceof Button) {
                    hasStatusOrButton = true;
                }
            } else if (!(child instanceof ImageView) && child.getClass() != View.class) {
                return false;
            }
        }
        return hasDriveLabel && hasStatusOrButton;
    }

    static boolean shouldPreserveFixedRowChildWidth(
            boolean isImageView,
            boolean isButtonOrInput,
            boolean isTextView,
            boolean isViewGroup,
            int lpWidthPx,
            int maxFixedBadgePx) {
        if (isImageView) return true;
        // Never stretch plain decorative Views (e.g. colored vertical accent bars, dividers,
        // spinners) to 50% width inside horizontal header rows!
        if (!isTextView && !isViewGroup) return true;
        if (!isButtonOrInput && lpWidthPx > 0 && lpWidthPx <= maxFixedBadgePx) return true;
        return false;
    }

    static boolean shouldPreserveRowWidgetWidth(View c, int lpWidthPx, int maxFixedBadgePx) {
        if (c == null) return false;
        if (isPluginToggleWidget(c)) return true;
        if (c instanceof TextView && !(c instanceof EditText)) {
            String t = textOf((TextView) c);
            if (isGenericToggleLabel(t)
                    || isDriveStatusToggleLabel(t)
                    || isDriveLoginBadgeLabel(t)) {
                return true;
            }
        }
        boolean isBtnOrInput =
                (c instanceof Button && !isPluginToggleWidget(c)) || c instanceof EditText;
        return shouldPreserveFixedRowChildWidth(
                c instanceof ImageView,
                isBtnOrInput,
                c instanceof TextView,
                c instanceof ViewGroup,
                lpWidthPx,
                maxFixedBadgePx);
    }

    private static void normalizeHorizontalOverflowRow(
            MainActivity a, LinearLayout row, int maxInnerW) {
        row.setMinimumWidth(0);
        row.setWeightSum(-1f);
        row.setClipChildren(true);
        row.setClipToPadding(true);
        boolean isClickableOptionRow = row.hasOnClickListeners() || row.isClickable();
        if (isClickableOptionRow) {
            int padH = Math.max(a.dp(14), Math.min(row.getPaddingLeft(), a.dp(16)));
            int padV = Math.max(a.dp(10), Math.min(row.getPaddingTop(), a.dp(12)));
            row.setPadding(padH, padV, padH, padV);
            row.setGravity(Gravity.CENTER_VERTICAL);
        } else if (row.getPaddingLeft() > a.dp(14) || row.getPaddingRight() > a.dp(14)) {
            row.setPadding(
                    Math.min(row.getPaddingLeft(), a.dp(12)),
                    row.getPaddingTop(),
                    Math.min(row.getPaddingRight(), a.dp(12)),
                    row.getPaddingBottom());
        }
        boolean nestedInConstrainedParent =
                isInsideHorizontalScrollView(row)
                        || row.getParent() instanceof RelativeLayout
                        || isGridLayoutView(row.getParent())
                        || (row.getParent() instanceof LinearLayout
                                && ((LinearLayout) row.getParent()).getOrientation()
                                        == LinearLayout.HORIZONTAL);
        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        boolean rowCanUseWeights = !nestedInConstrainedParent;
        if (rawLp != null) {
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW;
            }
            if (rawLp.width == ViewGroup.LayoutParams.MATCH_PARENT || rawLp.width > 0) {
                rowCanUseWeights = !isInsideHorizontalScrollView(row);
            } else {
                rowCanUseWeights = false;
            }
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
                applyHorizontalMargins(
                        mlp, 0, Math.max(0, mlp.topMargin), 0, Math.max(0, mlp.bottomMargin));
            }
            row.setLayoutParams(rawLp);
        }
        List<View> visible = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c.getVisibility() != View.GONE) visible.add(c);
        }
        if (visible.isEmpty()) return;
        if (visible.size() == 1) {
            View only = visible.get(0);
            only.setMinimumWidth(0);
            if (only.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) only.getLayoutParams();
                if (isPluginToggleWidget(only)) {
                    clp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    clp.weight = 0f;
                    applyHorizontalMargins(
                            clp, 0, Math.max(0, clp.topMargin), 0, Math.max(0, clp.bottomMargin));
                    only.setLayoutParams(clp);
                } else if (clp.width > maxInnerW || (only instanceof ViewGroup && clp.width > 0)) {
                    if (rowCanUseWeights) {
                        clp.width = 0;
                        clp.weight = 1f;
                    } else {
                        clp.width = Math.min(maxInnerW, Math.max(a.dp(64), clp.width));
                        clp.weight = 0f;
                    }
                    applyHorizontalMargins(
                            clp, 0, Math.max(0, clp.topMargin), 0, Math.max(0, clp.bottomMargin));
                    only.setLayoutParams(clp);
                }
            }
            return;
        }
        int gap = a.dp(8);
        int maxFixedBadgePx = a.dp(64);
        // Recognize uniform option rows: [optional dot/icon, primary label TextView, trailing
        // hint TextView] (e.g. "● APP跳转登录   已安装APP时使用", "● 扫码登录   无APP或跨设备扫码登录",
        // "● 手动输入Cookie   粘贴或扫码填入") so every row aligns consistently regardless of title length.
        boolean leadingDecorative =
                visible.size() == 3
                        && !(visible.get(0) instanceof TextView)
                        && !(visible.get(0) instanceof ViewGroup)
                        && !isPluginToggleWidget(visible.get(0));
        View optTitle =
                visible.size() == 3
                        ? visible.get(1)
                        : (visible.size() == 2 ? visible.get(0) : null);
        View optHint =
                visible.size() == 3
                        ? visible.get(2)
                        : (visible.size() == 2 ? visible.get(1) : null);
        boolean optTitlePlainText =
                optTitle instanceof TextView
                        && !(optTitle instanceof EditText)
                        && !(optTitle instanceof Button)
                        && !isPluginToggleWidget(optTitle);
        boolean optHintPlainText =
                optHint instanceof TextView
                        && !(optHint instanceof EditText)
                        && !(optHint instanceof Button)
                        && !isPluginToggleWidget(optHint);
        String optHintLabel = optHintPlainText ? textOf((TextView) optHint) : "";
        boolean optHintIsBadgeOrToggle =
                optHintPlainText
                        && (isGenericToggleLabel(optHintLabel)
                                || isDriveStatusToggleLabel(optHintLabel)
                                || isDriveLoginBadgeLabel(optHintLabel));
        boolean isOptionLabelHintRow =
                (isClickableOptionRow || leadingDecorative)
                        && isLabelWithTrailingHintRow(
                                visible.size(),
                                leadingDecorative,
                                optTitlePlainText,
                                optHintPlainText,
                                optHintIsBadgeOrToggle);
        if (isOptionLabelHintRow) {
            int titleIdx = leadingDecorative ? 1 : 0;
            int hintIdx = titleIdx + 1;
            int rowContentW =
                    Math.max(a.dp(160), maxInnerW - row.getPaddingLeft() - row.getPaddingRight());
            int titleMaxW = resolveOptionTitleMaxWidth(rowContentW, a.dp(120));
            for (int i = 0; i < visible.size(); i++) {
                View c = visible.get(i);
                c.setMinimumWidth(0);
                if (Math.abs(c.getTranslationX()) > a.dp(4)) c.setTranslationX(0f);
                if (Math.abs(c.getTranslationY()) > a.dp(4)) c.setTranslationY(0f);
                if (c.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) c.getLayoutParams();
                    clp.gravity = Gravity.CENTER_VERTICAL;
                    if (i < titleIdx) {
                        clp.weight = 0f;
                        applyHorizontalMargins(
                                clp,
                                0,
                                Math.max(0, clp.topMargin),
                                a.dp(10),
                                Math.max(0, clp.bottomMargin));
                    } else if (i == titleIdx) {
                        TextView tv = (TextView) c;
                        tv.setMinWidth(0);
                        tv.setSingleLine(true);
                        tv.setEllipsize(TextUtils.TruncateAt.END);
                        tv.setMaxWidth(titleMaxW);
                        tv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                        clp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        clp.weight = 0f;
                        applyHorizontalMargins(
                                clp,
                                0,
                                Math.max(0, clp.topMargin),
                                a.dp(12),
                                Math.max(0, clp.bottomMargin));
                    } else if (i == hintIdx) {
                        TextView tv = (TextView) c;
                        tv.setMinWidth(0);
                        tv.setSingleLine(true);
                        tv.setEllipsize(TextUtils.TruncateAt.END);
                        tv.setMaxWidth(rowContentW);
                        tv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                        clp.width = 0;
                        clp.weight = 1f;
                        applyHorizontalMargins(
                                clp,
                                0,
                                Math.max(0, clp.topMargin),
                                0,
                                Math.max(0, clp.bottomMargin));
                    }
                    c.setLayoutParams(clp);
                }
            }
            return;
        }
        boolean isTwoColWithTrailingControl =
                rowCanUseWeights
                        && visible.size() == 2
                        && (visible.get(0) instanceof TextView
                                || visible.get(0) instanceof ViewGroup)
                        && !(visible.get(0) instanceof EditText)
                        && !(visible.get(0) instanceof Button)
                        && (isPluginToggleWidget(visible.get(1))
                                || (visible.get(1) instanceof TextView
                                        && !(visible.get(1) instanceof EditText)
                                        && !(visible.get(1) instanceof Button)
                                        && (isGenericToggleLabel(textOf((TextView) visible.get(1)))
                                                || isDriveStatusToggleLabel(
                                                        textOf((TextView) visible.get(1)))
                                                || isDriveLoginBadgeLabel(
                                                        textOf((TextView) visible.get(1)))
                                                || (!visible.get(1).isClickable()
                                                        && visible.get(1).getLayoutParams() != null
                                                        && visible.get(1).getLayoutParams().width
                                                                == ViewGroup.LayoutParams
                                                                        .WRAP_CONTENT))));
        int estFixedSum = Math.max(0, visible.size() - 1) * gap;
        for (View c : visible) {
            if (c instanceof TextView) {
                TextView tvc = (TextView) c;
                estFixedSum +=
                        (int) Math.ceil(tvc.getPaint().measureText(textOf(tvc)))
                                + Math.min(c.getPaddingLeft(), a.dp(12))
                                + Math.min(c.getPaddingRight(), a.dp(12))
                                + a.dp(8);
            } else if (c.getLayoutParams() != null && c.getLayoutParams().width > 0) {
                estFixedSum += Math.min(c.getLayoutParams().width, maxInnerW / 2);
            } else {
                estFixedSum += a.dp(48);
            }
        }
        int usableRowW =
                Math.max(a.dp(120), maxInnerW - row.getPaddingLeft() - row.getPaddingRight());
        boolean fixedChildrenOverflow = estFixedSum > usableRowW;
        for (int i = 0; i < visible.size(); i++) {
            View c = visible.get(i);
            c.setMinimumWidth(0);
            if (Math.abs(c.getTranslationX()) > a.dp(4)) c.setTranslationX(0f);
            if (Math.abs(c.getTranslationY()) > a.dp(4)) c.setTranslationY(0f);
            boolean isToggle = isPluginToggleWidget(c);
            boolean isBtnOrInput = (c instanceof Button && !isToggle) || c instanceof EditText;
            boolean isShortLabel =
                    c instanceof TextView
                            && !isToggle
                            && !isBtnOrInput
                            && textOf((TextView) c).length() <= 6
                            && c.getLayoutParams() != null
                            && c.getLayoutParams().width == ViewGroup.LayoutParams.WRAP_CONTENT;
            if (c instanceof TextView && !isToggle) {
                ((TextView) c).setMinWidth(0);
                if (c.getPaddingLeft() > a.dp(18) || c.getPaddingRight() > a.dp(18)) {
                    c.setPadding(
                            Math.min(c.getPaddingLeft(), a.dp(12)),
                            c.getPaddingTop(),
                            Math.min(c.getPaddingRight(), a.dp(12)),
                            c.getPaddingBottom());
                }
                if (isBtnOrInput || isShortLabel) {
                    ((TextView) c).setSingleLine(true);
                    ((TextView) c).setEllipsize(TextUtils.TruncateAt.END);
                }
                ((TextView) c).setMaxWidth(maxInnerW);
            }
            if (c.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) c.getLayoutParams();
                if (!(c instanceof TextView)
                        && !isToggle
                        && !(c instanceof ViewGroup)
                        && !(c instanceof ImageView)
                        && c.getBackground() == null
                        && (clp.width > a.dp(24) || clp.weight > 0f)) {
                    clp.width = 0;
                    clp.weight = 1f;
                    applyHorizontalMargins(
                            clp,
                            0,
                            Math.max(0, clp.topMargin),
                            i < visible.size() - 1 ? gap : 0,
                            Math.max(0, clp.bottomMargin));
                    c.setLayoutParams(clp);
                    continue;
                }
                if (isTwoColWithTrailingControl) {
                    if (i == 0) {
                        clp.width = 0;
                        clp.weight = 1f;
                    } else {
                        clp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        clp.weight = 0f;
                        if (c instanceof TextView) {
                            TextView badge = (TextView) c;
                            badge.setSingleLine(true);
                            badge.setEllipsize(TextUtils.TruncateAt.END);
                            badge.setMaxWidth(Math.max(a.dp(72), (maxInnerW * 42) / 100));
                        }
                    }
                    applyHorizontalMargins(
                            clp,
                            0,
                            Math.max(0, clp.topMargin),
                            i < visible.size() - 1 ? gap : 0,
                            Math.max(0, clp.bottomMargin));
                    c.setLayoutParams(clp);
                    continue;
                }
                boolean keepFixed =
                        (!fixedChildrenOverflow && isShortLabel)
                                || (!fixedChildrenOverflow
                                        && shouldPreserveRowWidgetWidth(
                                                c, clp.width, maxFixedBadgePx))
                                || isToggle;
                if (keepFixed || !rowCanUseWeights) {
                    clp.weight = 0f;
                    int slotCap =
                            fixedChildrenOverflow
                                    ? Math.max(
                                            a.dp(48),
                                            (usableRowW - gap * Math.max(0, visible.size() - 1))
                                                    / Math.max(1, visible.size()))
                                    : (maxInnerW / 2);
                    if (clp.width > slotCap) {
                        clp.width = slotCap;
                    }
                    if (c instanceof TextView && !isToggle) {
                        capTextViewMaxWidth((TextView) c, slotCap);
                    }
                } else {
                    clp.width = 0;
                    clp.weight = 1f;
                }
                applyHorizontalMargins(
                        clp,
                        0,
                        Math.max(0, clp.topMargin),
                        i < visible.size() - 1 ? gap : 0,
                        Math.max(0, clp.bottomMargin));
                c.setLayoutParams(clp);
            }
        }
    }

    private static boolean isPluginHorizontalButtonBar(LinearLayout row) {
        if (row.getOrientation() != LinearLayout.HORIZONTAL) return false;
        int n = row.getChildCount();
        if (n == 0 || n > 12) return false;
        int btnCount = 0;
        int clickableTextCount = 0;
        for (int i = 0; i < n; i++) {
            View c = row.getChildAt(i);
            int id = c.getId();
            if (id == android.R.id.button1
                    || id == android.R.id.button2
                    || id == android.R.id.button3) {
                return false;
            }
            if (isPluginToggleWidget(c)) {
                return false;
            }
            if (c instanceof Button) {
                btnCount++;
            } else if (c instanceof TextView
                    && !(c instanceof EditText)
                    && c.getVisibility() == View.VISIBLE
                    && (c.hasOnClickListeners() || c.isClickable())) {
                clickableTextCount++;
            } else if (c.getVisibility() == View.VISIBLE
                    && (c instanceof TextView
                            || c instanceof ViewGroup
                            || c instanceof ImageView
                            || c instanceof EditText)) {
                return false;
            }
        }
        return btnCount >= 1 || clickableTextCount >= 2;
    }

    private static void refreshHorizontalButtonBarVisualsOnly(MainActivity a, LinearLayout row) {
        List<TextView> buttons = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            boolean isActionPill =
                    c instanceof Button
                            || (c instanceof TextView
                                    && !(c instanceof EditText)
                                    && (c.hasOnClickListeners() || c.isClickable()));
            if (isActionPill && !isPluginToggleWidget(c) && c.getVisibility() != View.GONE) {
                buttons.add((TextView) c);
            }
        }
        for (int i = 0; i < buttons.size(); i++) {
            TextView b = buttons.get(i);
            ensureTvFocusableControl(a, b);
            applyIosActionCapsuleStyle(
                    a, b, buttons.size() > 1 && i == 0 && !isCancelLabel(textOf(b)));
        }
    }

    private static void stylePluginHorizontalButtonBar(
            MainActivity a, LinearLayout row, int maxInnerW) {
        boolean firstRowPass = STYLED_BUTTON_ROWS.add(row);
        if (!firstRowPass) {
            refreshHorizontalButtonBarVisualsOnly(a, row);
            return;
        }
        row.setBackgroundColor(Color.TRANSPARENT);
        row.setMinimumWidth(0);
        row.setWeightSum(-1f);
        row.setPadding(0, a.dp(6), 0, a.dp(2));
        boolean nestedInConstrainedParent =
                isInsideHorizontalScrollView(row)
                        || row.getParent() instanceof RelativeLayout
                        || isGridLayoutView(row.getParent())
                        || (row.getParent() instanceof LinearLayout
                                && ((LinearLayout) row.getParent()).getOrientation()
                                        == LinearLayout.HORIZONTAL);
        boolean rowCanUseWeights = !nestedInConstrainedParent;
        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        if (rawLp != null) {
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW;
            }
            if (rawLp.width == ViewGroup.LayoutParams.MATCH_PARENT || rawLp.width > 0) {
                rowCanUseWeights = !isInsideHorizontalScrollView(row);
            } else {
                rowCanUseWeights = false;
            }
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                applyHorizontalMargins((ViewGroup.MarginLayoutParams) rawLp, 0, 0, 0, 0);
            }
            row.setLayoutParams(rawLp);
        }

        List<TextView> buttons = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            boolean isActionPill =
                    c instanceof Button
                            || (c instanceof TextView
                                    && !(c instanceof EditText)
                                    && (c.hasOnClickListeners() || c.isClickable()));
            if (isActionPill && !isPluginToggleWidget(c) && c.getVisibility() != View.GONE) {
                buttons.add((TextView) c);
            } else if (!isPluginToggleWidget(c) && !isActionPill) {
                // Collapse fixed-width spacers that push trailing buttons off screen
                ViewGroup.LayoutParams slp = c.getLayoutParams();
                if (slp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lslp = (LinearLayout.LayoutParams) slp;
                    lslp.width = 0;
                    lslp.weight = 0f;
                    applyHorizontalMargins(lslp, 0, 0, 0, 0);
                    c.setLayoutParams(lslp);
                    c.setVisibility(View.GONE);
                }
            }
        }

        int btnH = a.dp(a.isTvDevice() ? 40 : 38);
        int gap = a.dp(a.isTvDevice() ? 10 : 8);
        int estTotalW = Math.max(0, buttons.size() - 1) * gap;
        for (TextView b : buttons) {
            estTotalW +=
                    Math.max(
                            a.dp(72),
                            (int) Math.ceil(b.getPaint().measureText(textOf(b))) + a.dp(24));
        }
        boolean tooWideForSingleRow =
                !nestedInConstrainedParent
                        && buttons.size() > 1
                        && (buttons.size() > 4
                                || (buttons.size() >= 3 && estTotalW > maxInnerW + a.dp(24)));

        if (buttons.size() == 1) {
            TextView only = buttons.get(0);
            row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            only.setMinWidth(0);
            only.setMinimumWidth(0);
            only.setMaxWidth(maxInnerW);
            only.setMinHeight(a.dp(36));
            only.setMinimumHeight(a.dp(36));
            if (only.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) only.getLayoutParams();
                blp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                blp.height = a.dp(36);
                blp.weight = 0f;
                applyHorizontalMargins(blp, 0, 0, 0, 0);
                only.setLayoutParams(blp);
            }
            only.setPadding(a.dp(18), 0, a.dp(18), 0);
            ensureTvFocusableControl(a, only);
            applyIosActionCapsuleStyle(a, only, false);
        } else if (tooWideForSingleRow) {
            // Too many or too wide buttons for a single horizontal row on TV: stack cleanly!
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            int vGap = a.dp(6);
            for (int i = 0; i < buttons.size(); i++) {
                TextView b = buttons.get(i);
                b.setMinWidth(0);
                b.setMinimumWidth(0);
                b.setMaxWidth(maxInnerW);
                b.setMinHeight(btnH);
                b.setMinimumHeight(btnH);
                if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    blp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    blp.height = btnH;
                    blp.weight = 0f;
                    applyHorizontalMargins(blp, 0, 0, 0, i < buttons.size() - 1 ? vGap : 0);
                    b.setLayoutParams(blp);
                }
                b.setPadding(a.dp(12), 0, a.dp(12), 0);
                ensureTvFocusableControl(a, b);
                applyIosActionCapsuleStyle(a, b, i == 0 && !isCancelLabel(textOf(b)));
            }
        } else if (buttons.size() > 1) {
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (rowCanUseWeights) {
                row.setWeightSum((float) buttons.size());
            }
            int perBtnCap =
                    Math.max(
                            a.dp(56),
                            (maxInnerW - gap * Math.max(0, buttons.size() - 1))
                                    / Math.max(1, buttons.size()));
            for (int i = 0; i < buttons.size(); i++) {
                TextView b = buttons.get(i);
                b.setMinWidth(0);
                b.setMinimumWidth(0);
                b.setMaxWidth(perBtnCap);
                b.setMinHeight(btnH);
                b.setMinimumHeight(btnH);
                if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    if (rowCanUseWeights) {
                        blp.width = 0;
                        blp.weight = 1f;
                    } else {
                        blp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        blp.weight = 0f;
                    }
                    blp.height = btnH;
                    applyHorizontalMargins(blp, 0, 0, i < buttons.size() - 1 ? gap : 0, 0);
                    b.setLayoutParams(blp);
                }
                b.setPadding(a.dp(10), 0, a.dp(10), 0);
                ensureTvFocusableControl(a, b);
                applyIosActionCapsuleStyle(a, b, i == 0 && !isCancelLabel(textOf(b)));
            }
        }
    }

    private static void ensureTvFocusableControl(MainActivity a, View v) {
        if (a == null || v == null || !a.isTvDevice()) return;
        if (v.isEnabled() && v.getVisibility() == View.VISIBLE) {
            v.setFocusable(true);
            v.setFocusableInTouchMode(false);
        }
    }

    private static boolean isCancelLabel(String text) {
        return text.contains("取消") || text.contains("关闭") || text.contains("返回");
    }

    private static void styleSpiderDriveRow(MainActivity a, LinearLayout row) {
        TextView accountBtn = null;
        TextView statusBtn = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) {
                if (!(child instanceof ImageView)) {
                    child.setVisibility(View.GONE);
                    ViewGroup.LayoutParams slp = child.getLayoutParams();
                    if (slp instanceof LinearLayout.LayoutParams) {
                        LinearLayout.LayoutParams lslp = (LinearLayout.LayoutParams) slp;
                        lslp.width = 0;
                        lslp.weight = 0f;
                        child.setLayoutParams(lslp);
                    }
                }
                continue;
            }
            String label = textOf((TextView) child);
            if (isDriveStatusToggleLabel(label) || isDriveLoginBadgeLabel(label)) {
                if (statusBtn == null) statusBtn = (TextView) child;
            } else if (detectDriveKeyFromLabel(label) != null || accountBtn == null) {
                accountBtn = (TextView) child;
            }
        }
        if (accountBtn == null) return;
        String accountLabel = textOf(accountBtn);
        String statusLabel = statusBtn == null ? "" : textOf(statusBtn);
        AccountPanel.recordObservedSpiderRow(a, accountLabel, statusLabel);

        boolean loggedIn =
                accountLabel.contains("已登录")
                        || accountLabel.contains("已绑定")
                        || accountLabel.contains("已配置")
                        || statusLabel.contains("已登录")
                        || statusLabel.contains("已绑定")
                        || statusLabel.contains("已配置");
        boolean enabled = statusLabel.contains("启用中") || statusLabel.contains("已启用");
        boolean rowClickableOnly =
                a.isTvDevice()
                        && (row.hasOnClickListeners() || row.isClickable())
                        && !accountBtn.hasOnClickListeners()
                        && (statusBtn == null || !statusBtn.hasOnClickListeners());

        boolean firstPass = STYLED_DRIVE_ROWS.add(row);
        String rowStateKey =
                (rowClickableOnly ? "rowfocus:" : "row:") + accountLabel + "|" + statusLabel;
        Drawable existingRowBg = row.getBackground();
        if (!hasAppliedKey(existingRowBg, rowStateKey)) {
            if (rowClickableOnly) {
                row.setBackground(
                        buildStatefulPill(
                                a,
                                rowStateKey,
                                a.dp(16),
                                loggedIn ? 0xcc202d26 : 0xc4262832,
                                loggedIn ? 0x6030d158 : 0x26ffffff,
                                0.8f,
                                loggedIn ? 0xe0283d32 : 0xe0353a4a,
                                0xffffffff));
            } else {
                // Match iOS _buildDriveTile obsidian-slate gradient (#2E2E36 -> #1E1E24)
                StyledSpiderButtonBg rowCard =
                        new StyledSpiderButtonBg(
                                rowStateKey,
                                GradientDrawable.Orientation.TOP_BOTTOM,
                                new int[] {0xc42e2e36, 0xc41e1e24});
                rowCard.setCornerRadius(a.dp(16));
                rowCard.setStroke(
                        Math.max(1, a.dp(0.8f)),
                        (loggedIn && enabled) ? 0x7a30d158 : (loggedIn ? 0x4830d158 : 0x24ffffff));
                row.setBackground(rowCard);
            }
        }

        if (firstPass) {
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumWidth(0);
            row.setWeightSum(-1f);
            boolean tv = a.isTvDevice();
            row.setPadding(a.dp(12), a.dp(8), a.dp(10), a.dp(8));

            ViewGroup.LayoutParams rawLp = row.getLayoutParams();
            if (rawLp != null) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                    applyHorizontalMargins((ViewGroup.MarginLayoutParams) rawLp, 0, 0, 0, a.dp(9));
                }
                row.setLayoutParams(rawLp);
            }

            accountBtn.setMinWidth(0);
            accountBtn.setMinimumWidth(0);
            accountBtn.setMinHeight(0);
            accountBtn.setMinimumHeight(0);
            if (Math.abs(accountBtn.getTranslationX()) > a.dp(4)) accountBtn.setTranslationX(0f);
            if (accountBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams leftLp =
                        (LinearLayout.LayoutParams) accountBtn.getLayoutParams();
                leftLp.width = 0;
                leftLp.weight = 1f;
                leftLp.height = a.dp(tv ? 42 : 38);
                applyHorizontalMargins(leftLp, 0, 0, statusBtn != null ? a.dp(10) : 0, 0);
                accountBtn.setLayoutParams(leftLp);
            }
            accountBtn.setPadding(a.dp(12), 0, a.dp(10), 0);

            if (statusBtn != null) {
                statusBtn.setMinWidth(0);
                statusBtn.setMinimumWidth(0);
                statusBtn.setMinHeight(0);
                statusBtn.setMinimumHeight(0);
                if (Math.abs(statusBtn.getTranslationX()) > a.dp(4)) statusBtn.setTranslationX(0f);
                if (statusBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams rightLp =
                            (LinearLayout.LayoutParams) statusBtn.getLayoutParams();
                    rightLp.width = a.dp(tv ? 88 : 74);
                    rightLp.weight = 0f;
                    rightLp.height = a.dp(tv ? 34 : 32);
                    applyHorizontalMargins(rightLp, 0, 0, 0, 0);
                    statusBtn.setLayoutParams(rightLp);
                }
                statusBtn.setPadding(a.dp(8), 0, a.dp(8), 0);
            }

            if (tv) {
                if (rowClickableOnly) {
                    row.setFocusable(true);
                    row.setFocusableInTouchMode(false);
                    row.setClickable(true);
                    row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                } else {
                    if (accountBtn.hasOnClickListeners()
                            || accountBtn.isClickable()
                            || accountBtn instanceof Button) {
                        accountBtn.setFocusable(true);
                        accountBtn.setFocusableInTouchMode(false);
                    }
                    if (statusBtn != null) {
                        if (statusBtn.hasOnClickListeners()
                                || statusBtn.isClickable()
                                || statusBtn instanceof Button) {
                            statusBtn.setFocusable(true);
                            statusBtn.setFocusableInTouchMode(false);
                            if (!accountBtn.hasOnClickListeners()
                                    && isDriveLoginBadgeLabel(statusLabel)) {
                                final TextView targetStatus = statusBtn;
                                accountBtn.setClickable(true);
                                accountBtn.setFocusable(true);
                                accountBtn.setFocusableInTouchMode(false);
                                accountBtn.setOnClickListener(v -> targetStatus.performClick());
                            }
                        }
                    }
                }
            }
        }

        if (rowClickableOnly) {
            applySpiderDriveAccountButton(a, accountBtn, false);
        } else {
            applySpiderDriveAccountButton(a, accountBtn, true);
        }
        if (statusBtn != null) applySpiderDriveStatusPill(a, statusBtn);
    }

    private static void refreshSpiderButtonVisualsOnly(MainActivity a, ViewGroup root) {
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof LinearLayout && isSpiderDriveRow((LinearLayout) child)) {
                styleSpiderDriveRow(a, (LinearLayout) child);
            } else if (child instanceof LinearLayout && STYLED_BUTTON_ROWS.contains(child)) {
                refreshHorizontalButtonBarVisualsOnly(a, (LinearLayout) child);
            } else if (child instanceof ListView) {
                ListView lv = (ListView) child;
                int maxW = lv.getWidth() > a.dp(160) ? lv.getWidth() : a.dp(620);
                for (int j = 0; j < lv.getChildCount(); j++) {
                    View item = lv.getChildAt(j);
                    if (item != null && !STYLED_LIST_ITEMS.contains(item)) {
                        styleListItem(a, item, maxW);
                    }
                }
            } else if (isPluginToggleWidget(child)) {
                styleCompoundToggle(a, child);
            } else if (child instanceof Button) {
                Button btn = (Button) child;
                int id = btn.getId();
                if (id != android.R.id.button1
                        && id != android.R.id.button2
                        && id != android.R.id.button3) {
                    applyIosActionCapsuleStyle(a, btn, false);
                }
            } else if (child instanceof ViewGroup) {
                refreshSpiderButtonVisualsOnly(a, (ViewGroup) child);
            }
        }
    }

    private static void refreshSpiderButtonStates(MainActivity a, ViewGroup root) {
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof LinearLayout && isSpiderDriveRow((LinearLayout) child)) {
                styleSpiderDriveRow(a, (LinearLayout) child);
            } else if (child instanceof LinearLayout && STYLED_BUTTON_ROWS.contains(child)) {
                int maxW = child.getWidth() > a.dp(160) ? child.getWidth() : a.dp(620);
                stylePluginHorizontalButtonBar(a, (LinearLayout) child, maxW);
            } else if (child instanceof ListView) {
                ListView lv = (ListView) child;
                int maxW = lv.getWidth() > a.dp(160) ? lv.getWidth() : a.dp(620);
                for (int j = 0; j < lv.getChildCount(); j++) {
                    styleListItem(a, lv.getChildAt(j), maxW);
                }
            } else if (isPluginToggleWidget(child)) {
                styleCompoundToggle(a, child);
            } else if (child instanceof Button) {
                Button btn = (Button) child;
                int id = btn.getId();
                if (id != android.R.id.button1
                        && id != android.R.id.button2
                        && id != android.R.id.button3) {
                    applyIosActionCapsuleStyle(a, btn, false);
                }
            } else if (child instanceof ViewGroup) {
                refreshSpiderButtonStates(a, (ViewGroup) child);
            }
        }
    }

    static final class TvToggleCapsuleDrawable extends Drawable {
        private final MainActivity activity;
        private final WeakReference<View> ownerRef;
        private final boolean hasTextLabel;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF trackRect = new RectF();

        TvToggleCapsuleDrawable(MainActivity a, View owner, boolean hasTextLabel) {
            this.activity = a;
            this.ownerRef = new WeakReference<>(owner);
            this.hasTextLabel = hasTextLabel;
            strokePaint.setStyle(Paint.Style.STROKE);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        private float dpPx(float dp) {
            if (activity != null) return Math.max(1f, activity.dp(dp));
            return Math.max(1f, dp);
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            invalidateSelf();
            return true;
        }

        boolean isStateChecked() {
            int[] st = getState();
            if (st != null) {
                for (int s : st) {
                    if (s == android.R.attr.state_checked) return true;
                }
            }
            View v = ownerRef.get();
            if (v instanceof Checkable) {
                return ((Checkable) v).isChecked();
            }
            if (v instanceof TextView) {
                String t = textOf((TextView) v);
                if ("开启".equals(t)
                        || "已开启".equals(t)
                        || "启用".equals(t)
                        || "启用中".equals(t)
                        || "已启用".equals(t)
                        || "ON".equalsIgnoreCase(t)
                        || "开".equals(t)) {
                    return true;
                }
            }
            return false;
        }

        boolean isStateFocused() {
            int[] st = getState();
            if (st != null) {
                for (int s : st) {
                    if (s == android.R.attr.state_focused || s == android.R.attr.state_pressed) {
                        return true;
                    }
                }
            }
            View v = ownerRef.get();
            return v != null && (v.isFocused() || v.isPressed());
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            boolean checked = isStateChecked();
            boolean focused = isStateFocused();
            float strokeW = dpPx(focused ? 2f : 0.8f);

            if (hasTextLabel) {
                float outerR = dpPx(12f);
                rect.set(
                        b.left + strokeW * 0.5f,
                        b.top + strokeW * 0.5f,
                        b.right - strokeW * 0.5f,
                        b.bottom - strokeW * 0.5f);
                fillPaint.setColor(focused ? 0x36ffffff : 0x18ffffff);
                canvas.drawRoundRect(rect, outerR, outerR, fillPaint);
                strokePaint.setStrokeWidth(strokeW);
                strokePaint.setColor(focused ? 0xffffffff : 0x28ffffff);
                canvas.drawRoundRect(rect, outerR, outerR, strokePaint);

                float pillW = Math.min(dpPx(74f), Math.max(dpPx(54f), b.width() * 0.28f));
                float pillH = Math.min(dpPx(28f), Math.max(dpPx(20f), b.height() - dpPx(12f)));
                float px = b.right - dpPx(10f) - pillW;
                float py = b.top + (b.height() - pillH) * 0.5f;
                trackRect.set(px, py, px + pillW, py + pillH);
                drawPillTrack(canvas, trackRect, checked, false);
            } else {
                rect.set(
                        b.left + strokeW * 0.5f,
                        b.top + strokeW * 0.5f,
                        b.right - strokeW * 0.5f,
                        b.bottom - strokeW * 0.5f);
                drawPillTrack(canvas, rect, checked, focused);
            }
        }

        private void drawPillTrack(
                Canvas canvas, RectF box, boolean checked, boolean drawFocusStroke) {
            float w = box.width();
            float h = box.height();
            float r = h * 0.5f;
            int bg;
            int strokeCol;
            if (checked) {
                bg = drawFocusStroke ? 0xe622c55e : 0x3330d158;
                strokeCol = drawFocusStroke ? 0xffffffff : 0x7330d158;
            } else {
                bg = drawFocusStroke ? 0xd04f5564 : 0xa63a3a42;
                strokeCol = drawFocusStroke ? 0xffffffff : 0x38ffffff;
            }
            fillPaint.setColor(bg);
            canvas.drawRoundRect(box, r, r, fillPaint);

            strokePaint.setStrokeWidth(dpPx(drawFocusStroke ? 2f : 0.8f));
            strokePaint.setColor(strokeCol);
            canvas.drawRoundRect(box, r, r, strokePaint);

            float thumbR = Math.max(dpPx(6f), h * 0.34f);
            float pad = Math.max(dpPx(4f), (h - thumbR * 2f) * 0.5f);
            float cx = checked ? (box.right - pad - thumbR) : (box.left + pad + thumbR);
            float cy = box.centerY();
            thumbPaint.setColor(0xffffffff);
            canvas.drawCircle(cx, cy, thumbR, thumbPaint);

            textPaint.setTextSize(Math.max(dpPx(10f), Math.min(dpPx(12.5f), h * 0.40f)));
            textPaint.setColor(checked ? (drawFocusStroke ? 0xffffffff : 0xff4ade80) : 0xffeef2f7);
            String label = checked ? "开启" : "关闭";
            float textCenterX =
                    checked
                            ? ((box.left + (cx - thumbR)) * 0.5f)
                            : (((cx + thumbR) + box.right) * 0.5f);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textY = cy - (fm.ascent + fm.descent) * 0.5f;
            if (w >= dpPx(44f)) {
                canvas.drawText(label, textCenterX, textY, textPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    static void styleCompoundToggle(MainActivity a, View v) {
        if (a == null || v == null) return;
        if (v instanceof CompoundButton) {
            CompoundButton cb = (CompoundButton) v;
            String label = textOf(cb);
            boolean hasLabel = !label.isEmpty() && !isGenericToggleLabel(label);
            cb.setButtonDrawable(new ColorDrawable(Color.TRANSPARENT));
            if (cb instanceof Switch) {
                Switch sw = (Switch) cb;
                GradientDrawable empty = new GradientDrawable();
                empty.setColor(Color.TRANSPARENT);
                empty.setSize(0, 0);
                sw.setThumbDrawable(empty);
                sw.setTrackDrawable(empty);
                sw.setShowText(false);
            }
            if (!hasLabel) {
                int pillW = a.dp(76);
                int pillH = a.dp(32);
                cb.setTextColor(Color.TRANSPARENT);
                cb.setMinWidth(pillW);
                cb.setMinimumWidth(pillW);
                cb.setMinHeight(pillH);
                cb.setMinimumHeight(pillH);
                cb.setPadding(0, 0, 0, 0);
                ViewGroup.LayoutParams lp = cb.getLayoutParams();
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    lp.height = pillH;
                    if (lp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) lp).weight = 0f;
                        ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
                    }
                    cb.setLayoutParams(lp);
                }
            } else {
                cb.setTextColor(0xfff5f5f7);
                cb.setTextSize(13.5f);
                cb.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                cb.setPadding(a.dp(14), a.dp(8), a.dp(92), a.dp(8));
                cb.setMinHeight(a.dp(42));
                cb.setMinimumHeight(a.dp(42));
            }
            if (!(cb.getBackground() instanceof TvToggleCapsuleDrawable)) {
                cb.setBackground(new TvToggleCapsuleDrawable(a, cb, hasLabel));
            }
            UiCompat.setDefaultFocusHighlightEnabled(cb, false);
            if (Build.VERSION.SDK_INT >= 21) {
                cb.setStateListAnimator(null);
                cb.setElevation(0f);
            }
            cb.setFocusable(true);
            cb.setFocusableInTouchMode(false);
            return;
        }
        if (v instanceof CheckedTextView) {
            CheckedTextView ctv = (CheckedTextView) v;
            ctv.setCheckMarkDrawable(new ColorDrawable(Color.TRANSPARENT));
            ctv.setTextColor(0xfff5f5f7);
            ctv.setTextSize(13.5f);
            ctv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ctv.setPadding(a.dp(14), a.dp(8), a.dp(92), a.dp(8));
            ctv.setMinHeight(a.dp(42));
            ctv.setMinimumHeight(a.dp(42));
            if (!(ctv.getBackground() instanceof TvToggleCapsuleDrawable)) {
                ctv.setBackground(new TvToggleCapsuleDrawable(a, ctv, true));
            }
            UiCompat.setDefaultFocusHighlightEnabled(ctv, false);
            ctv.setFocusable(true);
            ctv.setFocusableInTouchMode(false);
            return;
        }
        if (isPluginToggleClassName(v.getClass().getName())) {
            boolean hasLabel = false;
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                String label = textOf(tv);
                hasLabel = !label.isEmpty() && !isGenericToggleLabel(label);
                if (!hasLabel) {
                    int pillW = a.dp(76);
                    int pillH = a.dp(32);
                    tv.setTextColor(Color.TRANSPARENT);
                    tv.setMinWidth(pillW);
                    tv.setMinimumWidth(pillW);
                    tv.setMinHeight(pillH);
                    tv.setMinimumHeight(pillH);
                    tv.setPadding(0, 0, 0, 0);
                    ViewGroup.LayoutParams lp = tv.getLayoutParams();
                    if (lp != null) {
                        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        lp.height = pillH;
                        if (lp instanceof LinearLayout.LayoutParams) {
                            ((LinearLayout.LayoutParams) lp).weight = 0f;
                            ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_VERTICAL;
                        }
                        tv.setLayoutParams(lp);
                    }
                } else {
                    tv.setTextColor(0xfff5f5f7);
                    tv.setTextSize(13.5f);
                    tv.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    tv.setPadding(a.dp(14), a.dp(8), a.dp(92), a.dp(8));
                    tv.setMinHeight(a.dp(42));
                    tv.setMinimumHeight(a.dp(42));
                }
            }
            if (!(v.getBackground() instanceof TvToggleCapsuleDrawable)) {
                v.setBackground(new TvToggleCapsuleDrawable(a, v, hasLabel));
            }
            UiCompat.setDefaultFocusHighlightEnabled(v, false);
            if (Build.VERSION.SDK_INT >= 21) {
                v.setStateListAnimator(null);
                v.setElevation(0f);
            }
            v.setFocusable(true);
            v.setFocusableInTouchMode(false);
        }
    }

    static boolean isOvalDrawable(Drawable d) {
        if (d == null) return false;
        if (d instanceof ShapeDrawable) {
            return ((ShapeDrawable) d).getShape() instanceof OvalShape;
        }
        if (d instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) d;
            if (Build.VERSION.SDK_INT >= 24) {
                try {
                    return gd.getShape() == GradientDrawable.OVAL;
                } catch (Throwable ignored) {
                }
            }
            try {
                Field stateField = GradientDrawable.class.getDeclaredField("mGradientState");
                stateField.setAccessible(true);
                Object gs = stateField.get(gd);
                if (gs != null) {
                    Field shapeField = gs.getClass().getDeclaredField("mShape");
                    shapeField.setAccessible(true);
                    Object shape = shapeField.get(gs);
                    if (shape instanceof Integer) {
                        return ((Integer) shape) == GradientDrawable.OVAL;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    static void suppressDecorativeOvalIfNeeded(MainActivity a, View v) {
        if (a == null || v == null) return;
        if (v instanceof Button
                || v instanceof CompoundButton
                || v instanceof EditText
                || v instanceof ViewGroup) {
            return;
        }
        if (v instanceof ImageView && ((ImageView) v).getDrawable() != null) {
            return;
        }
        if (v instanceof TextView && !textOf((TextView) v).isEmpty()) return;
        if (v.isClickable() || v.hasOnClickListeners() || v.isFocusable()) return;
        if (!isOvalDrawable(v.getBackground())) return;

        ViewGroup.LayoutParams lp = v.getLayoutParams();
        int w = lp != null && lp.width > 0 ? lp.width : v.getWidth();
        int h = lp != null && lp.height > 0 ? lp.height : v.getHeight();
        boolean largeOval = w >= a.dp(20) || h >= a.dp(20);
        boolean offsetOval =
                Math.abs(v.getTranslationX()) > 0.5f || Math.abs(v.getTranslationY()) > 0.5f;
        boolean negMargin = false;
        boolean bottomRightGravity = false;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            negMargin =
                    mlp.leftMargin < 0
                            || mlp.rightMargin < 0
                            || mlp.topMargin < 0
                            || mlp.bottomMargin < 0;
        }
        if (lp instanceof FrameLayout.LayoutParams) {
            int g = ((FrameLayout.LayoutParams) lp).gravity;
            boolean bottom = (g & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM;
            boolean right =
                    (g & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT
                            || (Build.VERSION.SDK_INT >= 17
                                    && (g & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END);
            bottomRightGravity = bottom && right;
        }
        if (largeOval || offsetOval || negMargin || bottomRightGravity) {
            v.setVisibility(View.GONE);
            if (lp != null) {
                lp.width = 0;
                lp.height = 0;
                v.setLayoutParams(lp);
            }
        }
    }

    private static final class StyledSpiderButtonBg extends GradientDrawable {
        final String appliedKey;

        StyledSpiderButtonBg(String appliedKey) {
            this.appliedKey = appliedKey;
        }

        StyledSpiderButtonBg(String appliedKey, Orientation orientation, int[] colors) {
            super(orientation, colors);
            this.appliedKey = appliedKey;
        }
    }

    private static final class StyledSpiderStateBg extends StateListDrawable {
        final String appliedKey;

        StyledSpiderStateBg(String appliedKey, Drawable normal, Drawable focused) {
            this.appliedKey = appliedKey;
            addState(new int[] {android.R.attr.state_focused}, focused);
            addState(new int[] {android.R.attr.state_pressed}, focused);
            addState(new int[] {}, normal);
        }
    }

    private static Drawable buildStatefulPill(
            MainActivity a,
            String stateKey,
            int radiusPx,
            int normalFill,
            int normalStroke,
            float normalStrokeDp,
            int focusFill,
            int focusStroke) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setCornerRadius(radiusPx);
        normal.setColor(normalFill);
        if (normalStroke != 0) normal.setStroke(Math.max(1, a.dp(normalStrokeDp)), normalStroke);

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setCornerRadius(radiusPx);
        focused.setColor(focusFill);
        focused.setStroke(Math.max(2, a.dp(2f)), focusStroke);

        return new StyledSpiderStateBg(stateKey, normal, focused);
    }

    private static boolean hasAppliedKey(Drawable existing, String stateKey) {
        if (existing instanceof StyledSpiderStateBg) {
            return stateKey.equals(((StyledSpiderStateBg) existing).appliedKey);
        }
        return existing instanceof StyledSpiderButtonBg
                && stateKey.equals(((StyledSpiderButtonBg) existing).appliedKey);
    }

    private static void applySpiderDriveAccountButton(
            MainActivity a, TextView btn, boolean statefulBg) {
        String label = textOf(btn);
        String stateKey = (statefulBg ? "acct:" : "acct-plain:") + label;
        if (hasAppliedKey(btn.getBackground(), stateKey)) {
            return;
        }
        boolean loggedIn = label.contains("已登录") || label.contains("已绑定") || label.contains("已配置");

        btn.setAllCaps(false);
        btn.setIncludeFontPadding(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextSize(13.5f);
        btn.setTextColor(loggedIn ? 0xffffffff : 0xe6f5f5f7);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        if (Build.VERSION.SDK_INT >= 21) {
            btn.setStateListAnimator(null);
            btn.setElevation(0f);
        }
        if (statefulBg) {
            Drawable bg =
                    buildStatefulPill(
                            a,
                            stateKey,
                            a.dp(11),
                            loggedIn ? 0x1c30d158 : 0x10ffffff,
                            loggedIn ? 0x4230d158 : 0x16ffffff,
                            0.6f,
                            loggedIn ? 0x4230d158 : 0x36ffffff,
                            0xffffffff);
            btn.setBackground(bg);
        } else {
            btn.setBackground(new StyledSpiderButtonBg(stateKey));
            btn.setBackgroundColor(Color.TRANSPARENT);
        }
    }

    private static void applySpiderDriveStatusPill(MainActivity a, TextView btn) {
        String label = textOf(btn);
        String stateKey = "pill:" + label;
        if (hasAppliedKey(btn.getBackground(), stateKey)) {
            return;
        }
        boolean enabled =
                label.contains("启用中")
                        || label.contains("已启用")
                        || label.contains("已登录")
                        || label.contains("已绑定")
                        || label.contains("已配置");

        Drawable bg =
                buildStatefulPill(
                        a,
                        stateKey,
                        a.dp(999),
                        enabled ? 0x3330d158 : 0xa63a3a42,
                        enabled ? 0x7330d158 : 0x24ffffff,
                        0.6f,
                        enabled ? 0x6630d158 : 0xd04f5564,
                        0xffffffff);

        btn.setAllCaps(false);
        btn.setIncludeFontPadding(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextSize(a.isTvDevice() ? 12.5f : 11.8f);
        btn.setTextColor(enabled ? 0xff4ade80 : 0xd9f5f5f7);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        if (Build.VERSION.SDK_INT >= 21) {
            btn.setStateListAnimator(null);
            btn.setElevation(0f);
        }
        btn.setBackground(bg);
    }

    private static void applyIosActionCapsuleStyle(
            MainActivity a, TextView btn, boolean highlightPrimary) {
        String label = textOf(btn);
        String stateKey = (highlightPrimary ? "pri:" : "sec:") + label;
        if (hasAppliedKey(btn.getBackground(), stateKey)) {
            return;
        }

        boolean toggleOn =
                "开启".equals(label)
                        || "已开启".equals(label)
                        || "启用".equals(label)
                        || "ON".equalsIgnoreCase(label);
        boolean toggleOff =
                "已关闭".equals(label)
                        || "未启用".equals(label)
                        || "已停用".equals(label)
                        || "停用".equals(label)
                        || "OFF".equalsIgnoreCase(label);
        boolean positive =
                label.contains("已登录") || label.contains("启用中") || label.contains("已启用") || toggleOn;
        boolean cancel = isCancelLabel(label) || toggleOff;

        int fill;
        int stroke;
        int focusFill;
        int textCol;
        if (highlightPrimary && !cancel && !toggleOn) {
            fill = 0xfff5f5f7;
            stroke = 0x00000000;
            focusFill = 0xffffffff;
            textCol = 0xff111114;
        } else if (positive) {
            fill = 0x3330d158;
            stroke = 0x7330d158;
            focusFill = 0x6630d158;
            textCol = 0xff4ade80;
        } else if (cancel) {
            fill = 0x8c3a3a42;
            stroke = 0x26ffffff;
            focusFill = 0xcc505664;
            textCol = 0xe6f5f5f7;
        } else {
            fill = 0x280a84ff;
            stroke = 0x660a84ff;
            focusFill = 0x5c0a84ff;
            textCol = 0xff82c4ff;
        }

        Drawable bg =
                buildStatefulPill(
                        a,
                        stateKey,
                        a.dp(999),
                        fill,
                        stroke,
                        0.8f,
                        focusFill,
                        highlightPrimary && !cancel ? 0xff0a84ff : 0xffffffff);

        btn.setAllCaps(false);
        btn.setIncludeFontPadding(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextSize(13f);
        btn.setTextColor(textCol);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        if (Build.VERSION.SDK_INT >= 21) {
            btn.setStateListAnimator(null);
            btn.setElevation(0f);
        }
        btn.setBackground(bg);
    }

    private static void styleGenericPluginButton(
            MainActivity a, Button btn, boolean inHScroll, boolean inHorizontalRow, int maxInnerW) {
        if (isPluginToggleWidget(btn)) {
            styleCompoundToggle(a, btn);
            return;
        }
        int id = btn.getId();
        if (id == android.R.id.button1
                || id == android.R.id.button2
                || id == android.R.id.button3) {
            return;
        }
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(a.dp(38));
        btn.setMinimumHeight(a.dp(38));
        ensureTvFocusableControl(a, btn);
        if (shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            ViewGroup.LayoutParams lp = btn.getLayoutParams();
            if (lp != null) {
                if (isCancelLabel(textOf(btn)) && a.isTvDevice()) {
                    lp.width = Math.min(a.dp(180), maxInnerW);
                    if (lp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_HORIZONTAL;
                    }
                    btn.setLayoutParams(lp);
                } else if (lp.width > 0) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    btn.setLayoutParams(lp);
                }
            }
        }
        btn.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        applyIosActionCapsuleStyle(a, btn, false);
    }

    static int compactAlertActionWidth(int available, int count, int gap, int measuredSlot) {
        if (count <= 0 || available <= 0) return 0;
        long need = (long) count * measuredSlot + (long) (count - 1) * gap;
        return need <= available ? Math.max(1, measuredSlot) : 0;
    }

    private static void styleAlertButtonBar(MainActivity a, ViewGroup cardRoot, int innerWidth) {
        int[] ids = {android.R.id.button3, android.R.id.button2, android.R.id.button1};
        List<Button> visibleBtns = new ArrayList<>();
        ViewGroup bar = null;
        for (int id : ids) {
            View found = cardRoot.findViewById(id);
            if (!(found instanceof Button) || found.getVisibility() != View.VISIBLE) continue;
            Button b = (Button) found;
            visibleBtns.add(b);
            if (bar == null && b.getParent() instanceof ViewGroup) {
                bar = (ViewGroup) b.getParent();
            }
        }
        if (visibleBtns.isEmpty()) return;
        if (bar != null) {
            boolean directAlertChild =
                    bar.getParent() == cardRoot
                            && isAlertDialogParentPanel(cardRoot, resourceEntryName(cardRoot));
            int padH = directAlertChild ? a.dp(a.isTvDevice() ? 20 : 16) : 0;
            bar.setPadding(padH, a.dp(8), padH, 0);
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setMinimumWidth(0);
            ViewGroup.LayoutParams plp = bar.getLayoutParams();
            if (plp != null && plp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                plp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                bar.setLayoutParams(plp);
            }
            if (bar instanceof LinearLayout) {
                ((LinearLayout) bar).setWeightSum(-1f);
            }
            boolean multi = visibleBtns.size() >= 2;
            boolean tvHideSpacers = multi || a.isTvDevice();
            try {
                Method disableStack = bar.getClass().getMethod("setAllowStacking", boolean.class);
                disableStack.invoke(bar, Boolean.FALSE);
            } catch (Throwable ignored) {
            }
            for (int i = 0; i < bar.getChildCount(); i++) {
                View sibling = bar.getChildAt(i);
                if (!(sibling instanceof Button)
                        && sibling.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams slp =
                            (LinearLayout.LayoutParams) sibling.getLayoutParams();
                    slp.width = 0;
                    slp.weight = tvHideSpacers ? 0f : 1f;
                    sibling.setLayoutParams(slp);
                    if (tvHideSpacers) sibling.setVisibility(View.GONE);
                }
            }
        }
        boolean multi = visibleBtns.size() >= 2;
        int gap = a.dp(8);
        boolean tv = a.isTvDevice();
        int slotWidth = 0;
        boolean tvLinearBar = tv && bar instanceof LinearLayout;
        if (tvLinearBar) {
            int measured = a.dp(96);
            for (Button button : visibleBtns) {
                button.setTextSize(13f);
                button.setTypeface(null, Typeface.BOLD);
                measured =
                        Math.max(
                                measured,
                                (int) Math.ceil(button.getPaint().measureText(textOf(button)))
                                        + a.dp(26));
            }
            // Do not let one long translated label make every button span the panel.
            slotWidth =
                    compactAlertActionWidth(
                            innerWidth, visibleBtns.size(), gap, Math.min(measured, a.dp(180)));
            LinearLayout linear = (LinearLayout) bar;
            linear.setOrientation(
                    slotWidth > 0 && measured <= a.dp(180)
                            ? LinearLayout.HORIZONTAL
                            : LinearLayout.VERTICAL);
            linear.setGravity(Gravity.CENTER);
        }
        boolean verticalBar =
                bar instanceof LinearLayout
                        && ((LinearLayout) bar).getOrientation() == LinearLayout.VERTICAL;
        for (int i = 0; i < visibleBtns.size(); i++) {
            Button b = visibleBtns.get(i);
            int id = b.getId();
            boolean primary = (id == android.R.id.button1);
            Drawable pill =
                    buildStatefulPill(
                            a,
                            "alert:" + id,
                            a.dp(999),
                            primary ? 0xff0a84ff : 0x8c3a3a42,
                            primary ? 0 : 0x26ffffff,
                            0.8f,
                            primary ? 0xff309cff : 0xcc505664,
                            0xffffffff);
            b.setAllCaps(false);
            b.setIncludeFontPadding(false);
            b.setSingleLine(!tv);
            b.setEllipsize(tv ? null : TextUtils.TruncateAt.END);
            if (tv) b.setMaxLines(Integer.MAX_VALUE);
            b.setTypeface(null, Typeface.BOLD);
            b.setTextSize(13f);
            b.setTextColor(primary ? Color.WHITE : 0xe6f5f5f7);
            b.setMinHeight(a.dp(38));
            b.setMinimumHeight(a.dp(38));
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(a.dp(multi ? 10 : 18), a.dp(6), a.dp(multi ? 10 : 18), a.dp(6));
            ensureTvFocusableControl(a, b);
            UiCompat.setDefaultFocusHighlightEnabled(b, false);
            if (Build.VERSION.SDK_INT >= 21) {
                b.setStateListAnimator(null);
                b.setElevation(0f);
            }
            b.setBackground(pill);
            ViewGroup.LayoutParams lp = b.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) lp;
                if (tvLinearBar) {
                    blp.width =
                            verticalBar ? Math.max(1, Math.min(innerWidth, a.dp(256))) : slotWidth;
                    blp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    blp.weight = 0f;
                    blp.gravity = Gravity.CENTER;
                    applyHorizontalMargins(
                            blp,
                            !verticalBar && i > 0 ? gap : 0,
                            verticalBar && i > 0 ? gap : a.dp(2),
                            0,
                            0);
                } else if (verticalBar) {
                    blp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    blp.weight = 0f;
                    applyHorizontalMargins(blp, 0, i == 0 ? a.dp(2) : gap, 0, 0);
                } else if (multi) {
                    blp.width = 0;
                    blp.weight = 1f;
                    applyHorizontalMargins(blp, i == 0 ? 0 : gap, a.dp(2), 0, 0);
                } else {
                    applyHorizontalMargins(blp, a.dp(8), a.dp(2), 0, 0);
                }
                b.setLayoutParams(blp);
            } else if (lp instanceof ViewGroup.MarginLayoutParams) {
                applyHorizontalMargins((ViewGroup.MarginLayoutParams) lp, a.dp(8), a.dp(2), 0, 0);
                b.setLayoutParams(lp);
            }
        }
    }

    private static void stylePluginTextView(
            MainActivity a,
            TextView tv,
            String resName,
            boolean inHScroll,
            boolean inHorizontalRow,
            int maxInnerW) {
        if (shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            ViewGroup.LayoutParams lp = tv.getLayoutParams();
            if (lp != null && lp.width > 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                tv.setLayoutParams(lp);
            }
        }
        boolean isAlertTitle = "alertTitle".equals(resName) || tv.getId() == android.R.id.title;
        if (isAlertTitle) {
            tv.setTextSize(15f);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(0xfff5f5f7);
            tv.setSingleLine(false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setLineSpacing(a.dp(2), 1f);
            tv.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(10));
            return;
        }
        if (!(tv instanceof Button)
                && !tv.hasOnClickListeners()
                && !tv.isClickable()
                && isLightOpaqueBackground(tv.getBackground())) {
            tv.setBackgroundColor(Color.TRANSPARENT);
        }
        int curColor = tv.getCurrentTextColor();
        if (isDarkOrLowContrastTextOnDarkGlass(curColor)) {
            tv.setTextColor(0xe6f5f5f7);
        } else if (tv.getId() == android.R.id.message) {
            tv.setTextColor(0xd9ebebf5);
            tv.setTextSize(13.5f);
            tv.setLineSpacing(a.dp(3), 1f);
        }
        if (a.isTvDevice() && (tv.hasOnClickListeners() || tv.isClickable())) {
            String label = textOf(tv);
            tv.setFocusable(true);
            tv.setFocusableInTouchMode(false);
            tv.setClickable(true);
            tv.setMinHeight(a.dp(38));
            tv.setMinimumHeight(a.dp(38));
            tv.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
            if (!inHScroll
                    && !inHorizontalRow
                    && (isCancelLabel(label) || "确定".equals(label) || "完成".equals(label))) {
                ViewGroup.LayoutParams lp = tv.getLayoutParams();
                if (lp != null) {
                    lp.width = Math.min(a.dp(180), maxInnerW);
                    if (lp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_HORIZONTAL;
                    }
                    tv.setLayoutParams(lp);
                }
            }
            applyIosActionCapsuleStyle(a, tv, "确定".equals(label));
        }
    }

    private static void styleEditText(
            MainActivity a, EditText input, boolean inHScroll, boolean inHorizontalRow) {
        if (shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            ViewGroup.LayoutParams lp = input.getLayoutParams();
            if (lp != null && lp.width > 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                input.setLayoutParams(lp);
            }
        }
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(a.dp(14));
        gd.setColor(0x992c2c34);
        gd.setStroke(Math.max(1, a.dp(0.8f)), 0x36ffffff);
        input.setBackground(gd);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0x73ebebf5);
        input.setTextSize(14f);
        input.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        if (a.isTvDevice() && !inHScroll) {
            TvQrInputHelper.attachToExistingPluginEditText(a, input);
        }
    }

    private static void styleQrOrIconImageView(
            MainActivity a, ImageView iv, String resName, int winH) {
        if ("icon".equals(resName) || iv.getId() == android.R.id.icon) {
            if (iv.getDrawable() == null) iv.setVisibility(View.GONE);
            return;
        }
        ViewGroup.LayoutParams lp = iv.getLayoutParams();
        int w = lp != null && lp.width > 0 ? lp.width : iv.getMeasuredWidth();
        int h = lp != null && lp.height > 0 ? lp.height : iv.getMeasuredHeight();
        Drawable d = iv.getDrawable();
        int iw = d != null ? d.getIntrinsicWidth() : 0;
        int ih = d != null ? d.getIntrinsicHeight() : 0;
        boolean likelyQr = isLikelyQrDimensions(w, h, iw, ih, a.dp(100));
        if (likelyQr) {
            boolean tv = a.isTvDevice();
            int maxQr = resolveMaxQrSizePx(winH, a.dp(tv ? 132 : 148), a.dp(tv ? 168 : 196), tv);
            if (lp != null) {
                lp.width = maxQr;
                lp.height = maxQr;
                if (lp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) lp).gravity = Gravity.CENTER_HORIZONTAL;
                    ((LinearLayout.LayoutParams) lp).topMargin = a.dp(tv ? 6 : 10);
                    ((LinearLayout.LayoutParams) lp).bottomMargin = a.dp(tv ? 6 : 10);
                } else if (lp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) lp).gravity = Gravity.CENTER_HORIZONTAL;
                }
                iv.setLayoutParams(lp);
            }
            GradientDrawable qrPad = new GradientDrawable();
            qrPad.setShape(GradientDrawable.RECTANGLE);
            qrPad.setCornerRadius(a.dp(16));
            qrPad.setColor(Color.WHITE);
            iv.setBackground(qrPad);
            iv.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        } else if (a.isTvDevice() && (iv.hasOnClickListeners() || iv.isClickable())) {
            ensureTvFocusableControl(a, iv);
            if (!(iv.getBackground() instanceof StyledSpiderStateBg)) {
                iv.setBackground(
                        buildStatefulPill(
                                a,
                                "iv:" + System.identityHashCode(iv),
                                a.dp(10),
                                0x18ffffff,
                                0x26ffffff,
                                0.8f,
                                0x44ffffff,
                                0xffffffff));
            }
        }
    }

    private static void styleListView(final MainActivity a, ListView lv, int maxInnerW) {
        if (STYLED_LIST_VIEWS.add(lv)) {
            lv.setBackgroundColor(Color.TRANSPARENT);
            lv.setCacheColorHint(Color.TRANSPARENT);
            lv.setDivider(new ColorDrawable(0x18ffffff));
            lv.setDividerHeight(1);
            lv.setSelector(
                    buildStatefulPill(
                            a,
                            "lv-sel:" + System.identityHashCode(lv),
                            a.dp(12),
                            0x00000000,
                            0x00000000,
                            1.2f,
                            0x2effffff,
                            0xffffffff));
        }
        int rowMaxW = lv.getWidth() > a.dp(120) ? lv.getWidth() : maxInnerW;
        for (int i = 0; i < lv.getChildCount(); i++) {
            styleListItem(a, lv.getChildAt(i), rowMaxW);
        }
    }

    private static void styleListItem(MainActivity a, View child, int maxInnerW) {
        if (child == null) return;
        boolean inHorizontalRow =
                (child.getParent() instanceof LinearLayout
                                && ((LinearLayout) child.getParent()).getOrientation()
                                        == LinearLayout.HORIZONTAL)
                        || child.getParent() instanceof RelativeLayout;
        suppressDecorativeOvalIfNeeded(a, child);
        if (child.getVisibility() == View.GONE) return;
        if (!(child instanceof EditText)
                && !(child instanceof Button)
                && !isPluginToggleWidget(child)
                && isLightOpaqueBackground(child.getBackground())) {
            child.setBackgroundColor(Color.TRANSPARENT);
        }
        clampOversizedBounds(a, child, maxInnerW, a.windowHeight(), inHorizontalRow);
        if (child instanceof LinearLayout && isSpiderDriveRow((LinearLayout) child)) {
            styleSpiderDriveRow(a, (LinearLayout) child);
            return;
        }
        if (child instanceof LinearLayout
                && ((LinearLayout) child).getOrientation() == LinearLayout.HORIZONTAL
                && ((LinearLayout) child).getChildCount() >= 1) {
            normalizeHorizontalOverflowRow(a, (LinearLayout) child, maxInnerW);
        }
        if (child instanceof RelativeLayout && ((RelativeLayout) child).getChildCount() >= 2) {
            normalizeRelativeOverflowRow(a, (RelativeLayout) child, maxInnerW);
        }
        if (child instanceof EditText) {
            styleEditText(a, (EditText) child, false, inHorizontalRow);
            return;
        }
        if (isPluginToggleWidget(child)) {
            styleCompoundToggle(a, child);
            return;
        }
        if (child instanceof Button) {
            styleGenericPluginButton(a, (Button) child, false, inHorizontalRow, maxInnerW);
            capTextViewMaxWidth((Button) child, maxInnerW);
            return;
        }
        if (child instanceof TextView) {
            TextView tv = (TextView) child;
            if (isLightOpaqueBackground(tv.getBackground())) {
                tv.setBackgroundColor(Color.TRANSPARENT);
            }
            if (!STYLED_LIST_ITEMS.add(child)) {
                if (isDarkOrLowContrastTextOnDarkGlass(tv.getCurrentTextColor())) {
                    tv.setTextColor(0xfff5f5f7);
                }
                return;
            }
            tv.setTextColor(0xfff5f5f7);
            tv.setTextSize(14.5f);
            tv.setMinHeight(a.dp(46));
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        } else if (child instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) child;
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleListItem(a, vg.getChildAt(i), maxInnerW);
            }
        }
    }

    static boolean isDarkOrLowContrastTextOnDarkGlass(int color) {
        int alpha = Color.alpha(color);
        if (alpha <= 80) return false;
        double luma =
                0.299d * Color.red(color)
                        + 0.587d * Color.green(color)
                        + 0.114d * Color.blue(color);
        return luma < 142.0d;
    }

    static boolean isLightOpaqueBackground(Drawable bg) {
        if (bg == null || bg instanceof StyledSpiderStateBg) return false;
        if (bg instanceof ColorDrawable) {
            return isLightOpaqueColor(((ColorDrawable) bg).getColor());
        }
        if (bg instanceof GradientDrawable) {
            Integer extracted = extractGradientSolidColor((GradientDrawable) bg);
            if (extracted != null) {
                return isLightOpaqueColor(extracted.intValue());
            }
        }
        return false;
    }

    private static boolean isLightOpaqueColor(int argb) {
        int alpha = Color.alpha(argb);
        if (alpha < 140) return false;
        double luma =
                0.299d * Color.red(argb) + 0.587d * Color.green(argb) + 0.114d * Color.blue(argb);
        return luma >= 165.0d;
    }

    private static Integer extractGradientSolidColor(GradientDrawable gd) {
        try {
            java.lang.reflect.Method getColors = GradientDrawable.class.getMethod("getColors");
            Object arr = getColors.invoke(gd);
            if (arr instanceof int[] && ((int[]) arr).length > 0) {
                int[] colors = (int[]) arr;
                for (int c : colors) {
                    if (!isLightOpaqueColor(c)) {
                        return null;
                    }
                }
                return Integer.valueOf(colors[0]);
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method getColor = GradientDrawable.class.getMethod("getColor");
            Object csl = getColor.invoke(gd);
            if (csl != null) {
                java.lang.reflect.Method defColor = csl.getClass().getMethod("getDefaultColor");
                Object c = defColor.invoke(csl);
                if (c instanceof Integer) return (Integer) c;
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Field f = GradientDrawable.class.getDeclaredField("color");
            f.setAccessible(true);
            Object v = f.get(gd);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String textOf(TextView tv) {
        return tv == null || tv.getText() == null ? "" : tv.getText().toString().trim();
    }

    private static String resourceEntryName(View v) {
        int id = v.getId();
        if (!isValidFrameworkOrAppResourceId(id)) return "";
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
