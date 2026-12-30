from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=root/"src/main/java/com/cloud/movie"
helper=" ".join((src/"LibraryPoster.java").read_text("utf8").split()).replace("( ", "(")
library="".join((src/"ViewingLibrary.java").read_text("utf8").split())
binding=(src/"FavoritesScreen.java").read_text("utf8")
assert 'site.startsWith("ct@" + owner + "@ct_")' in helper
assert 'a.privateMode' in helper and 'accountGeneration(a)' in helper
assert 'site.equals(candidate.key)' in helper and 'a.loadDetail(requested, id' in helper
assert 'id.equals(video.id)' in helper and 'Cms.isHttp(video.poster)' in helper
assert 'active.size() >= 3' in helper and 'failed.containsKey(key)' in helper
assert 'row.optString("poster").isEmpty()' in helper
assert 'Prefs.FAVORITES, Prefs.WATCH_HISTORY' in helper
assert 'LibraryPoster.cached(raw,owner,src.label())' in library  # mapped cards still share source artwork
assert 'LibraryPoster.cached(raw,owner,label)' in library  # library-only site and media ID
assert 'return cached(prefs, owner, LibraryWire.label(site + "\\n" + id));' in helper
assert 'prefs.getString("library." + owner + "." + cacheKey(sourceLabel), "")' in helper
assert 'String key = owner + "." + cacheKey(sourceLabel);' in helper
assert helper.index('if (url == null || url.isEmpty()) return "";') < helper.index('return Cms.isHttp(url) ? url : "";')
assert 'LibraryPoster.load(a, site, id, image)' in binding
assert 'getGlobalVisibleRect(bounds)' in binding
page=(src/'MobileLibraryPage.java').read_text("utf8")
assert 'e.site, e.id, pic)' in page
print("PASS visible account-scoped artwork fallback")
