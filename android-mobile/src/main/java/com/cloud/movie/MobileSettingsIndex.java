package com.cloud.movie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Searchable catalog of all mobile settings across the 4-cluster / 8-entry mobile setting
 * sub-pages, powering instant grouped keyword filtering, direct sub-page jump (including
 * auto-expanding collapsed advanced sections), and animated target row highlight flash.
 */
final class MobileSettingsIndex {
    static final int SUB_SOURCES = 1;
    static final int SUB_APPEARANCE = 2;
    static final int SUB_PLAYBACK = 3;
    static final int SUB_SUBTITLE = 4;
    static final int SUB_SERVICES = 5;
    static final int SUB_SYNC = 6;
    static final int SUB_STORAGE = 7;
    static final int SUB_ACCOUNT = 8;

    static final class Entry {
        final int subPage;
        final String key;
        final String groupName;
        final String title;
        final String keywords;
        final boolean requiresAiUnlock;
        final boolean requiresTabletOrFoldable;

        Entry(int subPage, String key, String groupName, String title, String keywords) {
            this(subPage, key, groupName, title, keywords, false, false);
        }

        Entry(
                int subPage,
                String key,
                String groupName,
                String title,
                String keywords,
                boolean requiresAiUnlock,
                boolean requiresTabletOrFoldable) {
            this.subPage = subPage;
            this.key = key;
            this.groupName = groupName;
            this.title = title;
            this.keywords = keywords;
            this.requiresAiUnlock = requiresAiUnlock;
            this.requiresTabletOrFoldable = requiresTabletOrFoldable;
        }
    }

    private static final List<Entry> ALL = new ArrayList<>();

    static {
        add(SUB_SYNC, "ms-tv-remote", "局域网", "电视遥控器与推送", "扫码 登录 配对 电视 遥控器 远程 推送");
        add(SUB_ACCOUNT, "ms-account", "账号与设备", "账号与设备", "登录网站账号 网站线路 刷新订阅和设置 登录设备 设置冲突 退出登录");
        add(SUB_SOURCES, "ms-search-clean-title", "搜索与直播", "净化搜索结果标题", "本地 搜索 标题 净化");
        add(SUB_PLAYBACK, "ms-cloudtv-resume", "播放与手势", "自动恢复上次播放位置", "续播 进度 恢复");
        add(SUB_SERVICES, "ms-tmdb-enabled", "媒体库与刮削", "使用 TMDB 影片资料", "本机 跟随网站");
        add(SUB_SERVICES, "ms-tmdb-key", "媒体库与刮削", "TMDB 个人 API 与反代", "本机 密钥 代理");
        add(SUB_SERVICES, "ms-mdblist-key", "媒体库与刮削", "MDBList 评分 API", "本机 密钥");
        add(SUB_SERVICES, "ms-detail-ratings", "媒体库与刮削", "详情页评分铭牌", "本机 评分");
        add(SUB_SERVICES, "ms-web-metadata", "媒体库与刮削", "网站影视元数据", "TMDB MDBList 评分 网站 同步");
        add(SUB_STORAGE, "ms-watch-history", "存储与关于", "观看历史", "观看记录 续播 冲突 离线");
        add(SUB_STORAGE, "ms-clear-search", "存储与关于", "清空搜索历史", "搜索 记录 清理");
        add(SUB_STORAGE, "ms-version", "存储与关于", "当前版本号", "版本 关于");
        add(
                SUB_APPEARANCE,
                "ms-theme-mode",
                "外观与导航",
                "外观模式",
                "深色 浅色 跟随系统 日夜 夜间 日间 主题 暗黑 亮色 theme dark light");
        add(SUB_APPEARANCE, "ms-accent", "外观与导航", "主题强调色", "配色 主题色 蔚蓝 绯红 翡翠 霓紫 琥珀 石墨 强调色");
        add(SUB_APPEARANCE, "ms-ui-scale", "外观与导航", "界面整体缩放", "字号 放大 缩小 比例 dpi 缩放");
        add(SUB_APPEARANCE, "ms-reduced-motion", "外观与导航", "减弱界面动态效果", "动画 动效 精简 流畅 减弱");
        add(
                SUB_APPEARANCE,
                "ms-shell-chrome-style",
                "外观与导航",
                "首页顶栏与底部导航样式",
                "首页 顶栏 底部 底栏 导航 样式 风格 导航样式 经典悬浮 经典 悬浮 灵动胶囊 灵动 胶囊 切换 三键 旧版");
        add(
                SUB_APPEARANCE,
                "ms-home-sections",
                "外观与导航",
                "首页栏目与展示",
                "首页 专题 栏目 隐藏 显示 开关 排序 发现 模块 轮播 海报 头图 横幅 继续观看 续播 历史");
        add(SUB_APPEARANCE, "ms-poster-density", "外观与导航", "海报墙排布密度", "海报 列数 紧凑 标准 宽敞 密度 网格");
        add(SUB_APPEARANCE, "ms-card-subtitle", "外观与导航", "海报下方信息显示", "副标题 角标 海报 标题 清晰度");
        add(SUB_SOURCES, "ms-live-epg", "搜索与直播", "直播节目单 (EPG)", "epg xmltv 预告 回看 节目表 节目单");
        add(SUB_SOURCES, "ms-live-hq", "搜索与直播", "直播优先高画质与 IPv6", "ipv6 4k 高清 画质 直播");
        add(SUB_SOURCES, "ms-live-merge", "搜索与直播", "同名频道多线路合并", "同名 合并 多线路 聚合 直播");
        add(
                SUB_SOURCES,
                "ms-live-stall-timeout",
                "搜索与直播",
                "直播卡顿自动换源超时",
                "直播 卡顿 缓冲 超时 自动换源 换线 切换 线路 秒数 自定义");
        add(SUB_SOURCES, "ms-search-groups", "搜索与直播", "搜索片源分组", "搜索分组 自定义分组 多分组 指定源 组合 片源分组");
        add(SUB_SOURCES, "ms-search-sidebar", "搜索与直播", "搜索页左侧片源筛选栏", "侧边栏 顶部 搜索 平台");
        add(SUB_SOURCES, "ms-search-threads", "搜索与直播", "聚合搜索并发片源数", "并发 线程 搜索 速度");
        add(SUB_SOURCES, "ms-live-udpxy", "搜索与直播", "组播转单播 (udpxy)", "udpxy rtp 组播 单播 路由器 代理 高级 调试");
        add(SUB_SOURCES, "ms-ext-csp", "搜索与直播", "启用来源扩展", "jar csp 插件 扩展 爬虫 高级 调试");
        add(SUB_SOURCES, "ms-ext-js", "搜索与直播", "WebView JS 兼容兜底", "js webview 兜底 脚本 引擎 高级 调试");
        add(
                SUB_SOURCES,
                "ms-ext-py",
                "搜索与直播",
                "内置 Python 运行引擎",
                "python py cpython 3.11 脚本 爬虫 高级 调试");
        add(SUB_SOURCES, "ms-https-only", "搜索与直播", "仅允许 HTTPS 插件", "https 安全 插件 限制 高级 调试");
        add(SUB_PLAYBACK, "ms-zone-gestures", "播放与手势", "全屏分区手势", "左侧 中央 右侧 双击 长按 快进 后退");
        add(SUB_PLAYBACK, "ms-detail-tap", "播放与手势", "点选剧集起播方式", "内嵌 小窗 全屏 竖屏 短剧 详情页 起播");
        add(SUB_PLAYBACK, "ms-ep-clean", "播放与手势", "自动整理清晰集名", "正则 净化 原名 乱码 集名");
        add(SUB_PLAYBACK, "ms-auto-next", "播放与手势", "播完自动连播下一集", "连播 下一集 自动播放");
        add(
                SUB_PLAYBACK,
                "ms-history-cross-source",
                "播放与手势",
                "历史记录跨源合并",
                "历史 合并 跨源 换源 续播 进度 打通 统一 tmdb tmbd 豆瓣 自动续播");
        add(SUB_PLAYBACK, "ms-repeat-mode", "播放与手势", "循环播放模式", "循环 单集循环 列表循环");
        add(
                SUB_PLAYBACK,
                "ms-player-engine",
                "播放与手势",
                "默认播放内核",
                "mpv media3 exo ijk 系统 智能推荐 高画质影院 内核 播放器");
        add(SUB_PLAYBACK, "ms-auto-switch-kernel", "播放与手势", "起播失败自动切核", "切核 回退 备用 内核");
        add(SUB_PLAYBACK, "ms-decoder-mode", "播放与手势", "视频解码方式", "硬解 软解 hw sw 解码");
        add(SUB_PLAYBACK, "ms-hdr-tone", "播放与手势", "HDR 亮暗自适应 (MPV)", "hdr 色调映射 mpv libplacebo");
        add(SUB_PLAYBACK, "ms-anime4k", "播放与手势", "动漫超分增强 (Anime4K)", "anime4k 超分 动漫 mpv");
        add(SUB_PLAYBACK, "ms-letterbox", "播放与手势", "上下黑边柔光填充", "黑边 虚化 氛围 宽银幕");
        add(SUB_PLAYBACK, "ms-loudness", "播放与手势", "音量响度增益", "响度 音量 增益 人声 db");
        add(SUB_PLAYBACK, "ms-picture-effect", "播放与手势", "画面色彩风格", "画质 色彩 明亮 影院 柔和");
        add(SUB_PLAYBACK, "ms-audio-effect", "播放与手势", "音频均衡音效", "音效 均衡器 低音 人声 影院");
        add(SUB_PLAYBACK, "ms-aspect", "播放与手势", "默认画面比例", "比例 铺满 16:9 4:3 裁切");
        add(SUB_PLAYBACK, "ms-play-speed", "播放与手势", "默认播放倍速", "默认速度 倍速 1.5x 2x");
        add(SUB_PLAYBACK, "ms-buffer-sec", "播放与手势", "网络预缓冲时长", "缓冲 卡顿 秒数 内存");
        add(SUB_PLAYBACK, "ms-swipe-swap", "播放与手势", "互换左右滑动手势", "手势 左手 右手 亮度 音量 互换");
        add(SUB_PLAYBACK, "ms-src-bright", "播放与手势", "按片源记忆亮度", "亮度 记忆 屏幕");
        add(SUB_PLAYBACK, "ms-long-speed", "播放与手势", "长按加速倍速", "长按 倍速 2x 3x 4x 快进");
        add(SUB_PLAYBACK, "ms-vert-ep", "播放与手势", "上下滑动切换上下集", "双指 换集 上下滑 短剧 竖屏 防误触");
        add(
                SUB_PLAYBACK,
                "ms-corner-hud",
                "播放与手势",
                "播放状态与角落信息",
                "网速 电量 时间 播放进度 时间进度 分辨率 hud 角标 位置 偏移 拖动 角落 左上 右上 右下 左下 一键关闭 hud隐藏后 保持显示 常显 随hud 随播放控件 显示或隐藏 独立位置");
        add(
                SUB_PLAYBACK,
                "ms-artistic-watermark",
                "播放与手势",
                "播放页透明艺术字",
                "艺术字 水印 片名 logo 常显 渐隐 不显 左上角 左下角 右下角 大小 滑轨");
        add(SUB_PLAYBACK, "ms-mini-bar", "播放与手势", "隐藏按钮时保留进度线", "迷你进度条 底部 进度线");
        add(SUB_PLAYBACK, "ms-foldable-split", "播放与手势", "折叠屏半折分屏", "折叠 折叠屏 悬停 分屏 半折 控制栏 hud");
        add(
                SUB_PLAYBACK,
                "ms-btn-order",
                "播放与手势",
                "自定义 HUD 按钮",
                "按钮 排序 工具栏 自定义 添减 添加 移除 隐藏 显示 hud");
        add(SUB_PLAYBACK, "ms-skip-intro", "播放与手势", "自动跳过剧集片头", "片头 theintrodb introdb 自动跳过");
        add(SUB_PLAYBACK, "ms-manual-skip", "播放与手势", "跳过片头 / 片尾秒数", "片头 片尾 秒数 跳过");
        add(SUB_PLAYBACK, "ms-pip-bg", "播放与手势", "播放时返回桌面自动画中画", "悬浮小窗 画中画 pip home 自动 桌面");
        add(SUB_PLAYBACK, "ms-bg-audio", "播放与手势", "后台与锁屏继续听剧", "后台 锁屏 音频 听剧");
        add(SUB_PLAYBACK, "ms-tunneled", "播放与手势", "4K HDR 硬件直通", "隧道 4k hdr tunneled 直通 高级 调试");
        add(SUB_PLAYBACK, "ms-sw-audio", "播放与手势", "兼容音频软解码", "音频 软解 声音 无声 media3 高级 调试");
        add(SUB_PLAYBACK, "ms-prefer-aac", "播放与手势", "优先选择 AAC 音轨", "aac 音轨 音频 高级 调试");
        add(
                SUB_PLAYBACK,
                "ms-video-output",
                "播放与手势",
                "画面渲染输出模式",
                "输出 保真 兼容 调色 surface texture 高级 调试");
        add(SUB_PLAYBACK, "ms-hls-proxy", "播放与手势", "防盗链视频流修复", "hls m3u8 代理 伪装头 防盗链 高级 调试");
        add(SUB_PLAYBACK, "ms-hls-ad", "播放与手势", "自动跳过广告", "自动跳过广告 跳过广告 去广告 广告 过滤 hls m3u8 切片");
        add(
                SUB_SUBTITLE,
                "ms-sub-adjust",
                "字幕与弹幕",
                "字幕样式与预览调校",
                "字幕 字号 底距 缩放 拖拽 调校 颜色 描边 字重 偏移 样式 底衬");
        add(
                SUB_SUBTITLE,
                "ms-online-sub",
                "字幕与弹幕",
                "在线字幕搜刮凭据",
                "在线字幕 subhd 射手网 assrt opensubtitles token");
        add(SUB_SUBTITLE, "ms-danmaku-def", "字幕与弹幕", "播放时默认开启弹幕", "弹幕 默认 自动开启");
        add(
                SUB_SUBTITLE,
                "ms-danmu-panel",
                "字幕与弹幕",
                "弹幕样式与屏蔽设置",
                "弹幕 屏蔽词 样式 行数 字体 字体样式 粗细 字重 颜色 配色 渐变 区域 透明度 不透明度 滚动 速度 高级");
        add(SUB_SUBTITLE, "ms-danmaku-src", "字幕与弹幕", "弹幕源管理与测速", "弹弹play dandan logvar 测速 弹幕源");
        add(SUB_SERVICES, "ms-netdisk", "媒体库与刮削", "我的云盘", "夸克 阿里 百度 uc 115 网盘 扫码 账号 授权 云盘");
        add(
                SUB_SERVICES,
                "ms-media-badges",
                "媒体库与刮削",
                "媒体徽章",
                "媒体徽章 徽章包 4k hdr dolby vision atmos hevc web-dl bluray 导入 样式 预览 播放器 资源卡片");
        add(SUB_SERVICES, "ms-alist", "媒体库与刮削", "AList 网盘挂载", "alist webdav 挂载 网盘");
        add(SUB_SERVICES, "ms-emby", "媒体库与刮削", "Emby 私有媒体库", "emby 媒体库 服务器 挂载");
        add(
                SUB_SERVICES,
                "ms-bgm-trakt",
                "媒体库与刮削",
                "Bangumi / Trakt 追剧",
                "追剧 日历 bangumi trakt 豆瓣 douban cookie");
        add(SUB_SYNC, "ms-spider-gw", "局域网", "局域网爬虫网关 (Spider)", "spider 网关 局域网 共享 扩展 高级 调试");
        add(SUB_STORAGE, "ms-disk-cache", "存储与关于", "视频缓存上限", "缓存 空间 磁盘 视频 mb");
        add(
                SUB_STORAGE,
                "ms-clear-caches",
                "存储与关于",
                "清理缓存",
                "临时缓存 图片缓存 首页快照 推荐榜单 评分缓存 视频缓存 边播边存");
        add(SUB_STORAGE, "ms-updates", "存储与关于", "检查软件更新", "更新 升级 版本 android-mobile");
    }

    private MobileSettingsIndex() {}

    private static void add(int sub, String key, String grp, String title, String kw) {
        ALL.add(new Entry(sub, key, grp, title, kw, false, false));
    }

    private static void addAiOnly(int sub, String key, String grp, String title, String kw) {
        ALL.add(new Entry(sub, key, grp, title, kw, true, false));
    }

    private static void addTabletOnly(int sub, String key, String grp, String title, String kw) {
        ALL.add(new Entry(sub, key, grp, title, kw, false, true));
    }

    static List<Entry> all() {
        return Collections.unmodifiableList(ALL);
    }

    /** Pure-JVM invariant helper ensuring every indexed setting key is globally unique. */
    static boolean hasUniqueKeys() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Entry e : ALL) {
            if (e == null || e.key == null || e.key.isEmpty() || !seen.add(e.key)) {
                return false;
            }
        }
        return true;
    }

    static List<Entry> search(String rawQuery) {
        return search(rawQuery, true, true);
    }

    /** Context-aware settings search for the current device form factor. */
    static List<Entry> search(String rawQuery, boolean aiUnlocked, boolean isTabletOrFoldable) {
        List<Entry> hits = new ArrayList<>();
        if (rawQuery == null) return hits;
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return hits;
        for (Entry e : ALL) {
            if (e.requiresAiUnlock && !aiUnlocked) continue;
            if (e.requiresTabletOrFoldable && !isTabletOrFoldable) continue;
            if (e.title.toLowerCase(Locale.ROOT).contains(q)
                    || e.groupName.toLowerCase(Locale.ROOT).contains(q)
                    || e.keywords.toLowerCase(Locale.ROOT).contains(q)) {
                hits.add(e);
            }
        }
        return hits;
    }
}
