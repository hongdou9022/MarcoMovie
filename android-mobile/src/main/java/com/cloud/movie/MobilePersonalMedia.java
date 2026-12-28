package com.cloud.movie;

/** Local account libraries open without importing or altering the website catalogue. */
final class MobilePersonalMedia {
    static Cms.Site site(Cms.Config cfg) throws java.io.IOException {
        if (cfg == null || cfg.sites.size() != 1) throw new java.io.IOException("个人媒体库配置无效");
        Cms.Site site = cfg.sites.get(0);
        if (site.api == null
                || !(site.api.startsWith("emby://account/")
                        || site.api.startsWith("alist://mount/")))
            throw new java.io.IOException("不是已连接的个人媒体库");
        return site;
    }
}
