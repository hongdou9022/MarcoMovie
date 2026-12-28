// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.view.KeyEvent;

/** Read-only tour content and timing. No routes, editable fields, or external endpoints. */
final class TvSetupGuide {
    static final long IDLE_ADVANCE_MS = 1_840L;
    static final long DEMO_STEP_MS = 450L;

    enum Page {
        SUBSCRIPTION(
                "订阅源",
                "导入订阅源",
                "用自己的订阅链接或本地配置，应用不内置片源。",
                new String[] {"我的 → 系统设置 → 片源与直播", "选择「导入订阅」，打开手机扫码配置", "手机与电视同 Wi-Fi，再扫描实际二维码"},
                "SUBSCRIPTIONS",
                "Import a subscription",
                "Use your own subscription or configuration. No sources are included.",
                new String[] {
                    "My → Settings → Sources & Live",
                    "Open Import Subscription",
                    "Join the same Wi-Fi and scan the TV’s real code"
                }),
        EMBY(
                "个人媒体库",
                "连接 Emby",
                "让你已有的 Emby 媒体库出现在电视上。",
                new String[] {
                    "设置 → 片源与直播 → 片库视图", "选择「媒体库」→「连接 Emby（在此电视登录）」", "回到该页面后用自己的服务器信息登录"
                },
                "YOUR MEDIA LIBRARY",
                "Connect Emby",
                "Bring an existing Emby server’s library to your TV.",
                new String[] {
                    "Settings → Sources & Live → Library View",
                    "Media Libraries → Connect Emby",
                    "Use your own server details there"
                }),
        LIVE(
                "电视频道",
                "添加直播源",
                "用你有权使用的 M3U、TXT 或 JSON 频道列表。",
                new String[] {"打开「直播」，选择右上角「更多」", "选择「导入直播源」", "添加列表后，回直播页选择频道"},
                "LIVE CHANNELS",
                "Add live channels",
                "Use an M3U, TXT or JSON channel list you have permission to watch.",
                new String[] {
                    "Live → More", "Open Import Live Source", "Add a list, then choose a channel"
                }),
        NETDISK(
                "网盘与账号",
                "配置网盘",
                "登录入口由订阅源提供；已有 AList 则可单独挂载。",
                new String[] {
                    "设置 → 片源与直播 → 网盘与账号", "若订阅提供登录入口，选择对应网盘", "已有 AList：选择「挂载 AList 网盘 / 媒体库」"
                },
                "CLOUD DRIVES",
                "Set up a cloud drive",
                "Sign-in options depend on your subscription. AList is a separate mount.",
                new String[] {
                    "Settings → Sources & Live → Cloud Drives & Accounts",
                    "Choose a provider if your subscription supports it",
                    "For AList, use Mount AList Drive"
                }),
        WEBDAV(
                "多端同步",
                "配置 WebDAV",
                "同步进度与收藏，也可选择同步公开订阅源。",
                new String[] {"设置 → 数据与同步", "打开「多端网络同步」", "配置自己的 WebDAV，再选择保存并同步"},
                "SYNC YOUR DEVICES",
                "Set up WebDAV",
                "Sync progress and favorites across devices. Public subscription sync is optional.",
                new String[] {
                    "Settings → Data & Sync",
                    "Open Multi-device Sync",
                    "Configure your own WebDAV, then save and sync"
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
