"""Run pure policy fixtures and guard the recommendation-only Android UI entry points."""
from pathlib import Path
import subprocess
import tempfile
from android_compile_support import resolve_jdk_bin, SUFFIX

root = Path(__file__).resolve().parents[1]
src = root / "src/main/java/com/cloud/movie/tv"
jdk = resolve_jdk_bin()
with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp) / "PolicyChecks.java"
    path.write_text("""
package com.cloud.movie.tv;
class PolicyChecks {
  static void expect(boolean v) { if(!v) throw new AssertionError(); }
  public static void main(String[] args) {
    String plot = "两代家人共同经营一家社区餐厅并学习如何理解彼此";
    expect(TvHomeRecommendationPolicy.matchesCategory(1, "电影"));
    expect(!TvHomeRecommendationPolicy.matchesCategory(1, "剧集"));
    expect(TvHomeRecommendationPolicy.matchesCategory(2, "电视剧"));
    expect(TvHomeRecommendationPolicy.matchesCategory(3, "综艺"));
    expect(TvHomeRecommendationPolicy.matchesCategory(4, "动漫"));
    expect(!TvHomeRecommendationPolicy.matchesCategory(3, null));
    expect(TvHomeRecommendationPolicy.matchesCategory(0, null));
    expect(TvHomeRecommendationPolicy.assess("邻居", "家庭 / 喜剧", plot).name().equals("ELIGIBLE"));
    expect(TvHomeRecommendationPolicy.assess("街巷", "家庭", plot+"后来发生暴力袭击").name().equals("RISK"));
    expect(TvHomeRecommendationPolicy.assess("街巷", "Family / War", plot).name().equals("RISK"));
    expect(TvHomeRecommendationPolicy.assess("Gory evening", "Comedy", plot).name().equals("RISK"));
    expect(TvHomeRecommendationPolicy.assess("邻居", null, plot).name().equals("INSUFFICIENT_METADATA"));
    expect(TvHomeRecommendationPolicy.assess("邻居", "家庭", "").name().equals("INSUFFICIENT_METADATA"));
    expect(TvHomeRecommendationPolicy.assess("邻居", "剧情", plot).name().equals("INSUFFICIENT_METADATA"));
  }
}
""", encoding="utf-8")
    subprocess.run([str(jdk / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "TvHomeRecommendationPolicy.java"), str(path)], check=True)
    subprocess.run([str(jdk / ("java" + SUFFIX)), "-cp", tmp,
                    "com.cloud.movie.tv.PolicyChecks"], check=True)
home = (src / "HomeScreen.java").read_text()
settings = (src / "SettingsScreen.java").read_text()
for needle in ("recommendationHero(catalog, heroCategory)",
               "selectCuratedShelf(\n                        catalog.hotMovies,\n                        TvHomeRecommendationPolicy.MOVIE,\n                        greenHomeRecommendations())",
               "selectCuratedShelf(\n                        catalog.hotAnime,\n                        TvHomeRecommendationPolicy.ANIME,\n                        greenHomeRecommendations())",
               "selectCuratedShelf(\n                        catalog.hotVariety,\n                        TvHomeRecommendationPolicy.VARIETY,\n                        greenHomeRecommendations())",
               "selectCuratedDramas(catalog, greenHomeRecommendations())",
               "selectCuratedRecentHistory(",
               "greenMode && !eligibleHomeRecommendation(item)",
               "getBoolean(TvHomeRecommendationPolicy.GREEN_KEY, false)"):
    assert needle in home, needle
assert '"沉浸推荐类别"' in settings and '"首页绿色模式"' in settings
appearance = home.split("Map<String, Object> appearance() {", 1)[1].split("boolean resume()", 1)[0]
assert "TvHomeRecommendationPolicy.CATEGORY_KEY" in appearance
assert "values.put(TvHomeRecommendationPolicy.GREEN_KEY, greenHomeRecommendations())" in appearance
assert "!appearance().equals(retainedAppearance)" in home
print("PASS: 14 JVM policy fixtures and home recommendation UI wiring guards")
