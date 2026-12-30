"""CT-105. Run both More menu bindings with the real TV favorite writer and scoped selection."""
from run_tv_favorite_lock_checks import SRC, TESTS, run, section


def read(name):
    return (SRC / (name + ".java")).read_text("utf8")


def extend(source):
    controls = read("PlaybackControls")
    sheet = read("TvPlayerMoreSheet")
    bubble = read("PlayerBubble")
    more = section(controls, "    void more(int initialFocusActionIndex)", "    void moreLiveSettings(")
    assert more.index("isTvLivePlayback") < more.index('if ("live".equals(site.key))') < more.index("TvPlayerFavorite.create")
    assert 'TvPlayerToolbarOrder.KEY_MORE, ICON_MORE, this::more' in controls
    assert 'add(row, "更多", "more", this::more)' in controls
    assert 'else if (isLive() || isCast() || !isTvDevice() || current.directWatch) leavePlayback();' in " ".join(read("MainActivity").split())
    for screen, call in [("FavoritesScreen", "a.paragraph"), ("TvV17MineScreen", "renderEmptyBanner")]:
        assert call + '("点播时，打开「更多 → 剧集与时间」，选择「加入收藏」。")' in read(screen)
    favorites = " ".join(read("FavoritesScreen").split()).replace("{ ", "{")
    assert "确认打开影片，长按确认或按菜单键管理" in favorites and "打开详情" not in favorites
    assert 'new String[] {"打开影片", ViewingLibrary.pinned' in favorites
    assert "if (n == 0) open(e);" in favorites and "a.openListing(selected, e.video());" in favorites

    # Exercise the actual episode rows through Restart, with the original counters,
    # callback dispatch and initial focus. Omit unrelated A/V settings and native views.
    menu = (section(more, "        TvPlayerFavorite favorite =", "            final int tvSkipIdx")
            + section(more, "            List<TvPlayerMoreSheet.Section> tvSections", "        final int skipIdx")
            + more[more.index("        int safeFocus ="):])
    tv = section(sheet, "final class TvPlayerMoreSheet", "    static TvRemoteDialog show(")
    tv += """
    static TextView[] labels(Item item) {
        TextView titleTv=new TextView();
        TextView subTv=new TextView();
    """ + section(sheet, "        titleTv.setText(item.title);\n        if (item.keep", "        titleTv.setTextColor") + """
    """ + section(sheet, "            subTv.setText(item.subtitle);\n            if (item.keep", "            subTv.setTextColor") + """
        return new TextView[]{titleTv,subTv};
    }
    static void keys(Dialog dialog) {
    """ + section(sheet, "        dialog.setOnKeyListener(", "        dialog.setOnDismissListener(") + """
    }
    static void click(Item item, Dialog dialog) {
        boolean[] dismissingForAction = {false};
    """ + section(sheet, "                    if (!item.keepOpenOnClick)", "                });") + "\n    }\n}"
    rows = section(bubble, "    interface IntAction", "    /**")
    host = """
    static class Screen { boolean player=true; }
    Screen current=new Screen();
    Object miniDetails;
    PlaybackControls playbackControls;
    Cms.Line activeLine=new Cms.Line();
    Cms.Episode activeEpisode=new Cms.Episode();
    int playbackSessionId, playbackResolveSerial;
    boolean miniMode, tv=true, available=true, following, prepared, playing;
    Player player, playingBookmark;
    int resumeAt;
    boolean isTvDevice(){return tv;}
    boolean isLive(){return "live".equals(site.key);}
    boolean isCast(){return "cast".equals(site.key);}
    """
    source = (source.replace("Object current = new Object(), miniDetails;", host)
              .replace("a.current = new Object()", "a.current = new MainActivity.Screen()")
              .replace("boolean available(Cms.Site s) { return true; }", "boolean available(Cms.Site s) { return available; }")
              .replace("class Cms {", """class Cms {
                  static class Line { List<Episode> episodes = new ArrayList<>(); }
                  static class Episode { String name; }
              """))
    probe = (TESTS / "TvPlayerFavoriteProbe.java.in").read_text("utf8")
    return (source + "\n" + tv + "\nclass PlayerBubble {\n" + rows + "}\n"
            + read("TvPlayerFavorite").split("import java.io.IOException;")[1]
            + probe.replace("// MENU", menu), "TvPlayerFavoriteProbe")


if __name__ == "__main__":
    run(False, extend)
