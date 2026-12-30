from pathlib import Path
root=Path(__file__).resolve().parents[1]
src=root/"src/main/java/com/cloud/movie/tv"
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
assert 'LibraryPoster.cached(raw,owner,src.label())' in library
assert 'LibraryPoster.cached(raw,owner,label)' in library
assert 'String sourceLabel = LibraryWire.label(site + "\\n" + id);' in helper
assert 'String key = cacheKey(owner, sourceLabel);' in helper
assert 'LibraryPoster.load(a, site, id, image)' in binding
assert 'getGlobalVisibleRect(bounds)' in binding
page=(src/'TvV17MineScreen.java').read_text("utf8")
assert 'entry.id, art)' in page
print("PASS visible account-scoped artwork fallback")

catalog=(src/"CatalogScreen.java").read_text("utf8")
assert 'queueVisiblePoster(h, seq, "")' in catalog
assert 'holder.bindSeq == seq && holder.bound == bound' in catalog
assert 'queueDeferredPoster(holder, seq, resolved, null)' in catalog
assert 'ready.valid()' in helper
print("PASS TV recycled history card artwork fallback")
