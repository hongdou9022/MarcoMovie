// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.view.KeyEvent;

/** Read-only tour content and timing. No routes, editable fields, or external endpoints. */
final class TvSetupGuide {
    static final long IDLE_ADVANCE_MS = 1_840L;
    static final long DEMO_STEP_MS = 450L;

    enum Page {
        SUBSCRIPTION(
                "网站订阅", "登录大会员账号", "管理员请登录网页端。电视端使用大会员账号获取订阅线路。",
                new String[] {"打开「设置 → 账号与设备」", "用已登录的手机扫码，或手动登录", "选择网站线路，返回首页浏览"},
                "SUBSCRIPTIONS", "Sign in with a VIP account", "Use a VIP account on TV. Admins sign in on the website.",
                new String[] {"Settings → Account & Devices", "Scan with your signed-in phone or sign in manually", "Choose a catalog and return Home"}),
        EMBY(
                "个人媒体库",
                "连接 Emby",
                "让你已有的 Emby 媒体库出现在电视上。",
                new String[] {
                    "设置 → 媒体库与刮削 → 片库视图", "选择「媒体库」→「连接 Emby（在此电视登录）」", "回到该页面后用自己的服务器信息登录"
                },
                "YOUR MEDIA LIBRARY",
                "Connect Emby",
                "Bring an existing Emby server’s library to your TV.",
                new String[] {
                    "Settings → Media & Metadata → Library View",
                    "Media Libraries → Connect Emby",
                    "Use your own server details there"
                }),
        LIVE(
                "电视频道", "观看直播", "直播频道随网站订阅更新。",
                new String[] {"登录大会员账号", "在「账号与设备」刷新订阅", "打开「直播」选择可用频道"},
                "LIVE CHANNELS", "Watch live TV", "Channels come from your website subscription.",
                new String[] {"Sign in with a VIP account", "Refresh your subscription in Account & Devices", "Open Live and choose a channel"}),
        NETDISK(
                "网盘与账号",
                "配置网盘",
                "登录入口由订阅源提供；已有 AList 则可单独挂载。",
                new String[] {
                    "设置 → 媒体库与刮削 → 网盘与账号", "若订阅提供登录入口，选择对应网盘", "已有 AList：选择「挂载 AList 网盘 / 媒体库」"
                },
                "CLOUD DRIVES",
                "Set up a cloud drive",
                "Sign-in options depend on your subscription. AList is a separate mount.",
                new String[] {
                    "Settings → Media & Metadata → Cloud Drives & Accounts",
                    "Choose a provider if your subscription supports it",
                    "For AList, use Mount AList Drive"
                }),
        WEBDAV(
                "观看历史", "跨设备续播", "登录同一大会员账号后，可同步收藏、历史与播放进度。",
                new String[] {"打开「设置 → 账号与设备」", "使用与手机相同的账号登录", "打开「我的 → 观看历史」继续播放"},
                "WATCH HISTORY", "Continue watching", "Your website account keeps favorites, history and progress in sync.",
                new String[] {"Settings → Account & Devices", "Sign in with the same account as on your phone", "Open My → Watch History to resume"});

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
        enum Decision { PASS, CONSUME, OPEN_GUIDE }

        private int keyCode = KeyEvent.KEYCODE_UNKNOWN;
        private int deviceId;
        private long downTime;

        Decision dispatch(
                boolean showing, int code, int action, int repeat, int device, long down) {
            if (keyCode == code && keyCode != KeyEvent.KEYCODE_UNKNOWN
                    && deviceId == device && downTime == down) {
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
