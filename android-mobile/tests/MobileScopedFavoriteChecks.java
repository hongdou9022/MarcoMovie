package com.cloud.movie;

import org.json.JSONObject;

public final class MobileScopedFavoriteChecks {
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static Cms.Video video(String media) {
        Cms.Video v = new Cms.Video();
        v.id = media;
        v.title = "同一剧名";
        return v;
    }

    private static JSONObject binding(String owner, int season) throws Exception {
        JSONObject scope = new JSONObject().put("kind", season > 0 ? "season" : "whole");
        if (season > 0) scope.put("season", season);
        return new JSONObject()
                .put("mediaId", owner)
                .put("scope", scope)
                .put("vodId", "same-video");
    }

    public static void main(String[] args) throws Exception {
        String library = "ct@account@ct_library-only";
        JSONObject first = binding("s1", 1), second = binding("s2", 2), plain = binding("s2", 0);
        MobileFavoriteScope.Choices choices = new MobileFavoriteScope.Choices();
        choices.include(first, first, first, true);
        choices.include(second, second, second, true);
        choices.include(second, second, plain, true);
        check(choices.scoped && choices.media.size() == 2, "same vod, different favorite owners");
        choices.include(binding("s3", 3), binding("s3", 3), first, false);
        check(choices.media.size() == 2, "unavailable source excluded");
        MobileFavoriteScope.Choices other = new MobileFavoriteScope.Choices();
        other.include(second, plain, plain, true);
        check(!other.scoped, "ordinary source unchanged");
        other.include(second, plain, second, true);
        check(other.scoped && other.media.size() == 1, "whole sibling resolves scoped owner");
        String raw = Favorites.toggle("[]", library, video("s1"));
        check(choices.selected(raw, library) && !other.selected(raw, library), "first season only");
        raw = Favorites.toggle(raw, library, video("s2"));
        check(
                Favorites.read(raw).size() == 2 && other.selected(raw, library),
                "two seasons coexist after reparse");
        raw = Favorites.toggle(raw, library, video("s1"));
        check(
                !Favorites.contains(raw, library, "s1") && choices.selected(raw, library),
                "removing first keeps second");
        check(!choices.selected(raw, "ct@other@ct_library-only"), "account isolation");
        check(!raw.contains("same-video"), "no ambiguous raw site id");
        raw = Favorites.toggle(raw, library, video("s2"));
        check(
                Favorites.read(raw).isEmpty() && !choices.selected(raw, library),
                "remove last season");
        System.out.println("MobileScopedFavoriteChecks passed: " + checks);
    }
}
