// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.view.KeyEvent;

/** Read-only tour content and timing. No routes, editable fields, or external endpoints. */
final class TvSetupGuide {
    static final long IDLE_ADVANCE_MS = 1_840L;
    static final long DEMO_STEP_MS = 450L;

    enum Page {
        SUBSCRIPTION(
                "网站订阅",
                "登录大会员账号",
                "登录后自动获取网站线路。管理员请在网页上登录。",
                new String[] {"打开「设置 → 账号与设备」", "手动登录，或用已登录的手机扫码", "手机上选「账号与设备 → 扫码登录电视」"},
                "SUBSCRIPTIONS",
                "VIP sign-in",
                "Sign in to load your website catalog. Admins sign in on the web.",
                new String[] {
                    "Open Settings → Account & Devices",
                    "Sign in on TV or scan with a signed-in phone",
                    "On your phone, use Account & Devices → Scan to sign in"
                }),
        EMBY(
                "个人媒体库",
                "连接 Emby",
                "在电视上浏览自己的 Emby 媒体库。",
                new String[] {
                    "打开「设置 → 媒体库与刮削 → 片库视图」", "选择「媒体库 → 连接 Emby（扫码 / 手动配置）」", "用同网手机扫码，或选「改为电视手动填写」"
                },
                "YOUR MEDIA LIBRARY",
                "Connect Emby",
                "Browse your own Emby library on TV.",
                new String[] {
                    "Settings → Media & Metadata → Library View",
                    "Choose Media Library → Connect Emby",
                    "Scan on the same Wi-Fi or enter details on TV"
                }),
        LIVE(
                "电视频道",
                "观看直播",
                "直播频道随网站订阅更新。",
                new String[] {"打开「设置 → 账号与设备」", "登录后选择「刷新订阅和设置」", "回到首页，打开「直播」选择频道"},
                "LIVE CHANNELS",
                "Watch live TV",
                "Your website subscription supplies the channels.",
                new String[] {
                    "Open Settings → Account & Devices",
                    "Sign in and select Refresh subscription and settings",
                    "Go Home and choose a channel in Live"
                }),
        NETDISK(
                "网盘与账号",
                "配置网盘",
                "优先使用网站授权。未配置的网盘可在本机授权。",
                new String[] {
                    "打开「设置 → 媒体库与刮削」", "在「网盘与账号」查看或授权网盘", "使用 AList 时，选「挂载 AList 网盘 / 媒体库」"
                },
                "CLOUD DRIVES",
                "Cloud drives",
                "Website settings take priority. Sign in here for other drives.",
                new String[] {
                    "Open Settings → Media & Metadata",
                    "View or link drives in Drives & Accounts",
                    "For AList, choose Mount AList Drive / Library"
                }),
        WEBSITE_SYNC(
                "观看历史",
                "跨设备续播",
                "网站可同步同一大会员账号的收藏、历史与播放进度。",
                new String[] {"打开「设置 → 账号与设备」", "在各设备登录同一网站账号", "在「我的 → 观看历史」选择影片续播"},
                "WATCH HISTORY",
                "Continue watching",
                "Your website can sync favorites, history and progress.",
                new String[] {
                    "Open Settings → Account & Devices",
                    "Use the same VIP account on the same website",
                    "Pick a title in My → Watch History to resume"
                });

        private final String eyebrowZh;
        private final String titleZh;
        private final String summaryZh;
        private final String[] stepsZh;
        private final String eyebrowEn;
        private final String titleEn;
        private final String summaryEn;
        private final String[] stepsEn;

        Page(
                String eyebrowZh,
                String titleZh,
                String summaryZh,
                String[] stepsZh,
                String eyebrowEn,
                String titleEn,
                String summaryEn,
                String[] stepsEn) {
            this.eyebrowZh = eyebrowZh;
            this.titleZh = titleZh;
            this.summaryZh = summaryZh;
            this.stepsZh = stepsZh;
            this.eyebrowEn = eyebrowEn;
            this.titleEn = titleEn;
            this.summaryEn = summaryEn;
            this.stepsEn = stepsEn;
        }

        String eyebrow(boolean zh) {
            return zh ? eyebrowZh : eyebrowEn;
        }

        String title(boolean zh) {
            return zh ? titleZh : titleEn;
        }

        String summary(boolean zh) {
            return zh ? summaryZh : summaryEn;
        }

        String stepText(boolean zh, int i) {
            return (zh ? stepsZh : stepsEn)[i];
        }

        int stepCount() {
            return stepsZh.length;
        }
    }

    private static final Page[] PAGES = Page.values();
    static final int COUNT = PAGES.length;

    private TvSetupGuide() {}

    static Page page(int position) {
        return PAGES[Math.max(0, Math.min(COUNT - 1, position))];
    }

    static int nextManual(int current, int direction) {
        int candidate = current + Integer.signum(direction);
        if (candidate < 0) return COUNT - 1;
        if (candidate >= COUNT) return 0;
        return candidate;
    }

    static int demoStep(long elapsedMs, int total) {
        return (int) Math.min(total - 1L, Math.max(0L, elapsedMs) / DEMO_STEP_MS);
    }

    /**
     * Activity-level gate. A welcome press belongs to the welcome even after the guide owns
     * focus. Match Android's physical press identity, not a time delay that also eats a new tap.
     */
    static final class WelcomeKeys {
        enum Decision {
            PASS,
            CONSUME,
            OPEN_GUIDE
        }

        private int keyCode = KeyEvent.KEYCODE_UNKNOWN;
        private int deviceId;
        private long downTime;

        Decision dispatch(
                boolean showing, int code, int action, int repeat, int device, long down) {
            if (keyCode == code
                    && keyCode != KeyEvent.KEYCODE_UNKNOWN
                    && deviceId == device
                    && downTime == down) {
                if (action == KeyEvent.ACTION_UP) keyCode = KeyEvent.KEYCODE_UNKNOWN;
                return Decision.CONSUME;
            }
            if (!showing || !isAppKey(code)) return Decision.PASS;
            // Do not accept stale key-up, synthetic multiple, or a key held through launch.
            if (action != KeyEvent.ACTION_DOWN || repeat != 0) return Decision.CONSUME;
            keyCode = code;
            deviceId = device;
            downTime = down;
            return Decision.OPEN_GUIDE;
        }

        static boolean isAppKey(int code) {
            switch (code) {
                // OS / firmware controls should pass through if this window receives them at all.
                case KeyEvent.KEYCODE_UNKNOWN:
                case KeyEvent.KEYCODE_HOME:
                case KeyEvent.KEYCODE_APP_SWITCH:
                case KeyEvent.KEYCODE_RECENT_APPS:
                case KeyEvent.KEYCODE_ALL_APPS:
                case KeyEvent.KEYCODE_POWER:
                case KeyEvent.KEYCODE_TV_POWER:
                case KeyEvent.KEYCODE_STB_POWER:
                case KeyEvent.KEYCODE_AVR_POWER:
                case KeyEvent.KEYCODE_VOLUME_UP:
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                case KeyEvent.KEYCODE_VOLUME_MUTE:
                case KeyEvent.KEYCODE_MUTE:
                case KeyEvent.KEYCODE_TV_INPUT:
                case KeyEvent.KEYCODE_STB_INPUT:
                case KeyEvent.KEYCODE_AVR_INPUT:
                case KeyEvent.KEYCODE_TV_INPUT_HDMI_1:
                case KeyEvent.KEYCODE_TV_INPUT_HDMI_2:
                case KeyEvent.KEYCODE_TV_INPUT_HDMI_3:
                case KeyEvent.KEYCODE_TV_INPUT_HDMI_4:
                case KeyEvent.KEYCODE_TV_INPUT_COMPOSITE_1:
                case KeyEvent.KEYCODE_TV_INPUT_COMPOSITE_2:
                case KeyEvent.KEYCODE_TV_INPUT_COMPONENT_1:
                case KeyEvent.KEYCODE_TV_INPUT_COMPONENT_2:
                case KeyEvent.KEYCODE_TV_INPUT_VGA_1:
                case KeyEvent.KEYCODE_SETTINGS:
                case KeyEvent.KEYCODE_NOTIFICATION:
                case KeyEvent.KEYCODE_WINDOW:
                case KeyEvent.KEYCODE_ASSIST:
                case KeyEvent.KEYCODE_VOICE_ASSIST:
                case KeyEvent.KEYCODE_SLEEP:
                case KeyEvent.KEYCODE_WAKEUP:
                case KeyEvent.KEYCODE_SOFT_SLEEP:
                case KeyEvent.KEYCODE_BRIGHTNESS_UP:
                case KeyEvent.KEYCODE_BRIGHTNESS_DOWN:
                    return false;
                default:
                    return true;
            }
        }
    }

    static boolean canAdvance(
            int position,
            boolean tookControl,
            boolean reduceMotion,
            boolean accessibility,
            boolean present) {
        return !tookControl
                && !reduceMotion
                && !accessibility
                && present
                && position >= 0
                && position < COUNT;
    }
}
