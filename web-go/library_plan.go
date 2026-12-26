package main

import (
	"crypto/rand"
	"fmt"
	"sort"
	"strings"
)

type libPlan struct {
	Prev, S                          libState
	Rev, Now                         int64
	Device                           string
	Lines                            map[string]bool
	Rows, Natural, Changed           map[string]*libRow
	Created, Touched, Bound, Orphans map[string]bool
	Sequences                        map[string]int64
	Aliases                          []M
	I                                int
	Force                            bool
}

func libRowKey(k, key string) string { return k + ":" + key }
func libNatKey(k, n string) string   { return k + ":" + n }
func libCopy(m M) M {
	n := M{}
	for k, v := range m {
		n[k] = v
	}
	return n
}
func libNewID() string {
	var b [16]byte
	_, err := rand.Read(b[:])
	if err != nil {
		panic(err)
	}
	b[6] = (b[6] & 15) | 64
	b[8] = (b[8] & 63) | 128
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:])
}
func libNewPlan(s libState, rows []*libRow, device string, at int64, lines map[string]bool) *libPlan {
	p := &libPlan{Prev: s, S: s, Rev: s.Revision + 1, Now: at, Device: device, Lines: lines, Rows: map[string]*libRow{}, Natural: map[string]*libRow{}, Changed: map[string]*libRow{}, Created: map[string]bool{}, Touched: map[string]bool{}, Bound: map[string]bool{}, Orphans: map[string]bool{}, Sequences: map[string]int64{}, Aliases: []M{}}
	for _, r := range rows {
		p.Rows[libRowKey(r.Kind, r.Key)] = r
		p.Natural[libNatKey(r.Kind, r.Natural)] = r
	}
	return p
}
func (p *libPlan) by(k, key string) *libRow    { return p.Rows[libRowKey(k, key)] }
func (p *libPlan) natural(k, n string) *libRow { return p.Natural[libNatKey(k, n)] }
func (p *libPlan) active(k string, media ...string) []*libRow {
	out := []*libRow{}
	for _, r := range p.Rows {
		if r.Kind == k && !r.Deleted && (len(media) == 0 || r.Media == media[0]) {
			out = append(out, r)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Key < out[j].Key })
	return out
}
func (p *libPlan) no(reason string, r *libRow, identity ...bool) {
	code := "conflict"
	if len(identity) > 0 && identity[0] {
		code = "identity_conflict"
	}
	details := M{"opIndex": p.I, "reason": reason, "kind": "media", "currentRevision": int64(0)}
	if r != nil {
		details["kind"] = r.Kind
		details["currentRevision"] = r.Rev
		details["current"] = r.Body
	}
	fail(409, code, details)
}
func (p *libPlan) quota(resource string, limit, count int64) {
	fail(409, "quota_exceeded", M{"opIndex": p.I, "resource": resource, "limit": limit, "count": count})
}
func (p *libPlan) put(k, key, media, nat string, body M, writer string, clear int64) *libRow {
	old := p.by(k, key)
	if old != nil && libEqual(old.Body, body) && old.Clear == clear && old.Media == media && old.Natural == nat && old.Writer == writer {
		return old
	}
	if old == nil && body == nil {
		return nil
	}
	r := &libRow{Kind: k, Key: key, Media: media, Natural: nat, Rev: p.Rev, At: p.Now, Deleted: body == nil, Body: body, Writer: writer, Clear: clear}
	was := int64(0)
	if old != nil && !old.Deleted {
		was = 1
	}
	is := int64(0)
	if body != nil {
		is = 1
	}
	if k == "favorite" {
		p.S.Favorites += is - was
		wp, ip := int64(0), int64(0)
		if old != nil && old.Body["pinnedRank"] != nil {
			wp = 1
		}
		if body["pinnedRank"] != nil {
			ip = 1
		}
		p.S.Pinned += ip - wp
	}
	if k == "history" {
		p.S.History += is - was
	}
	if k == "progress" {
		p.S.Progress += is - was
	}
	if old != nil {
		delete(p.Natural, libNatKey(k, old.Natural))
	}
	id := libRowKey(k, key)
	p.Rows[id] = r
	p.Natural[libNatKey(k, nat)] = r
	p.Changed[id] = r
	if body == nil && (k == "progress" || k == "history" || k == "favorite") {
		p.Orphans[media] = true
	}
	return r
}
func (p *libPlan) drop(r *libRow) {
	if r != nil && !r.Deleted {
		p.put(r.Kind, r.Key, r.Media, r.Natural, nil, "", r.Clear)
	}
}
func (p *libPlan) baseline(o M, r *libRow, obs int64, creation bool) {
	base := libNum(o["baseRevision"])
	if r == nil {
		if base != 0 {
			p.no("base_mismatch", nil)
		}
		return
	}
	if r.Deleted && creation {
		if base == r.Rev || base == 0 && obs >= r.Rev {
			return
		}
		p.no("deleted", r)
	}
	if base != r.Rev {
		reason := "base_mismatch"
		if r.Deleted {
			reason = "deleted"
		}
		p.no(reason, r)
	}
}
func (p *libPlan) clear(k, media string) {
	p.Force = true
	if k == "history" {
		for _, r := range p.active("history") {
			p.drop(r)
		}
		p.S.HistoryClear = p.Rev
	} else if media == "" {
		for _, r := range p.active("progress") {
			p.drop(r)
		}
		p.S.ProgressClear = p.Rev
	} else {
		for _, r := range p.active("progress", media) {
			p.drop(r)
		}
		r := p.by("media", media)
		if r != nil && r.Body != nil {
			p.put("media", media, media, media, r.Body, "", p.Rev)
		}
	}
}
func (p *libPlan) run(b M) {
	v2 := libNum(b["schemaVersion"]) == 2
	refs := map[int]*libRow{}
	for i, v := range libList(b["operations"]) {
		p.I = i
		o := libMap(v)
		obs := libNum(b["cursor"])
		if libHas(o, "observedRevision") {
			obs = libNum(o["observedRevision"])
		}
		if obs < p.S.MinRevision {
			p.no("baseline_expired", nil)
		}
		m, t := libStr(o["mediaId"]), libStr(o["type"])
		media, alias, fav, h := p.by("media", m), p.by("alias", m), p.by("favorite", m), p.by("history", m)
		if alias != nil && alias.Body != nil {
			p.no("merged", alias, true)
		}
		if m != "" && t != "media.upsert" && (media == nil || media.Body == nil) {
			p.no("media_missing", media)
		}
		if t == "media.upsert" {
			p.upsertMedia(o, media, obs, v2)
			continue
		}
		if t == "media.merge" {
			p.merge(o, obs)
			continue
		}
		if v2 && strings.HasPrefix(t, "source.") {
			p.changeSource(o, obs, refs)
			continue
		}
		switch t {
		case "source.bind":
			nat := libTuple(o["lineId"], o["vodId"], o["editionId"])
			r := p.natural("source", nat)
			if p.Bound[nat] {
				fail(400, "invalid_request", M{"opIndex": i, "reason": "duplicate_target"})
			}
			p.Bound[nat] = true
			if r != nil && r.Body != nil && r.Media != m {
				p.no("source_bound", r, true)
			}
			if r != nil && r.Body != nil && r.Body["matchType"] == o["matchType"] {
				continue
			}
			p.baseline(o, r, obs, true)
			if !p.Lines[libStr(o["lineId"])] {
				p.no("line_unavailable", r)
			}
			sid := libNewID()
			if r != nil {
				sid = r.Key
			}
			body := M{"sourceId": sid, "mediaId": m, "lineId": o["lineId"], "vodId": o["vodId"], "editionId": o["editionId"], "matchType": o["matchType"]}
			p.put("source", sid, m, nat, body, "", 0)
		case "source.unbind":
			r := p.by("source", libStr(o["sourceId"]))
			if r != nil {
				if p.Bound[r.Natural] {
					fail(400, "invalid_request", M{"opIndex": i, "reason": "duplicate_target"})
				}
				p.Bound[r.Natural] = true
				if r.Media != m {
					p.no("source_mismatch", nil)
				}
				if r.Deleted {
					continue
				}
			}
			p.baseline(o, r, obs, false)
			p.drop(r)
		case "favorite.add":
			if fav != nil && fav.Body != nil {
				continue
			}
			p.baseline(o, fav, obs, true)
			p.put("favorite", m, m, m, M{"mediaId": m, "addedAt": p.Now, "pinnedRank": nil}, "", 0)
		case "favorite.remove":
			if fav != nil && fav.Deleted {
				continue
			}
			p.baseline(o, fav, obs, false)
			p.drop(fav)
		case "favorite.pin":
			if fav == nil || fav.Body == nil {
				p.no("missing", fav)
			}
			if libEqual(fav.Body["pinnedRank"], o["pinnedRank"]) {
				continue
			}
			p.baseline(o, fav, obs, false)
			if o["pinnedRank"] != nil {
				for _, r := range p.active("favorite") {
					if r.Key != m && libEqual(r.Body["pinnedRank"], o["pinnedRank"]) {
						p.no("rank_taken", fav)
					}
				}
			}
			b := libCopy(fav.Body)
			b["pinnedRank"] = o["pinnedRank"]
			p.put("favorite", m, m, m, b, "", 0)
		case "history.update":
			ptr := M{}
			if v2 {
				ptr = p.pointer(o, refs, h)
			}
			if obs < p.S.HistoryClear {
				p.no("cleared", h)
			}
			p.baseline(o, h, obs, true)
			if o["lineId"] != nil {
				ok := false
				for _, r := range p.active("source", m) {
					if r.Body["lineId"] == o["lineId"] && r.Body["editionId"] == o["editionId"] {
						ok = true
					}
				}
				if !ok {
					p.no("unbound_line", h)
				}
			}
			body := M{"mediaId": m, "editionId": o["editionId"], "episodeId": o["episodeId"], "lineId": o["lineId"], "watchedAt": p.Now, "hidden": false}
			for k, v := range ptr {
				body[k] = v
			}
			p.put("history", m, m, m, body, "", 0)
			p.Touched[libRowKey("history", m)] = true
		case "history.hide":
			if h == nil || h.Body == nil {
				p.no("missing", h)
			}
			if h.Body["hidden"] == true {
				continue
			}
			p.baseline(o, h, obs, false)
			b := libCopy(h.Body)
			b["hidden"] = true
			p.put("history", m, m, m, b, "", 0)
		case "history.remove":
			if h == nil || !h.Deleted {
				p.baseline(o, h, obs, false)
				p.drop(h)
			}
			if o["clearProgress"] == true {
				if obs != p.Prev.Revision {
					p.no("scope_changed", nil)
				}
				p.clear("progress", m)
			}
		case "history.clear":
			if libNum(o["baseRevision"]) != p.Prev.Revision {
				p.no("scope_changed", nil)
			}
			p.clear("history", "")
			if o["clearProgress"] == true {
				p.clear("progress", "")
			}
		default:
			if t == "progress.clear" && o["scope"] != "episode" {
				if libNum(o["baseRevision"]) != p.Prev.Revision {
					p.no("scope_changed", nil)
				}
				p.clear("progress", m)
				continue
			}
			nat := libTuple(m, o["editionId"], o["episodeId"])
			r := p.natural("progress", nat)
			if t == "progress.clear" {
				if r != nil && r.Body != nil {
					p.baseline(o, r, obs, false)
					p.drop(r)
				} else if r == nil {
					p.baseline(o, r, obs, false)
					p.Force = true
					p.put("media", m, m, m, media.Body, "", p.Rev)
				}
				continue
			}
			if obs < max(media.Clear, p.S.ProgressClear) {
				p.no("cleared", r)
			}
			ptr := M{}
			if v2 {
				ptr = p.pointer(o, refs, r)
			}
			p.play(o, r, nat, obs, ptr)
			if n := p.natural("progress", nat); n != nil {
				p.Touched[libRowKey("progress", n.Key)] = true
			}
		}
	}
	for m := range p.Created {
		if len(p.active("favorite", m))+len(p.active("history", m))+len(p.active("progress", m)) == 0 {
			p.no("unreferenced_media", p.by("media", m))
		}
	}
	if p.S.Favorites > 500 {
		p.quota("favorites", 500, p.Prev.Favorites)
	}
	if p.S.Pinned > 10 {
		p.quota("pinnedFavorites", 10, p.Prev.Pinned)
	}
	for _, r := range p.Changed {
		if r.Kind == "source" && len(p.active("source", r.Media)) > 5 {
			p.quota("sourcesPerMedia", 5, int64(len(p.active("source", r.Media))-1))
		}
	}
	oldest := func(a, b *libRow) bool {
		if a.At != b.At {
			return a.At < b.At
		}
		return a.Key < b.Key
	}
	for p.S.History > 200 {
		c := []*libRow{}
		for _, r := range p.active("history") {
			if !p.Touched[libRowKey(r.Kind, r.Key)] {
				c = append(c, r)
			}
		}
		sort.Slice(c, func(i, j int) bool { return oldest(c[i], c[j]) })
		if len(c) == 0 {
			p.quota("history", 200, p.Prev.History)
		}
		p.drop(c[0])
	}
	for p.S.Progress > 5000 {
		c := []*libRow{}
		for _, r := range p.active("progress") {
			v := r.Body
			h, f := p.by("history", r.Media), p.by("favorite", r.Media)
			same := h != nil && h.Body != nil && h.Body["editionId"] == v["editionId"] && h.Body["episodeId"] == v["episodeId"]
			complete := v["completed"] == true
			noH := h == nil || h.Body == nil
			noF := f == nil || f.Body == nil
			if !p.Touched[libRowKey(r.Kind, r.Key)] && !same && (complete || noF && noH && p.Now-r.At >= 86400000) {
				c = append(c, r)
			}
		}
		sort.Slice(c, func(i, j int) bool {
			a, b := c[i].Body["completed"] == true, c[j].Body["completed"] == true
			if a != b {
				return a
			}
			return oldest(c[i], c[j])
		})
		if len(c) == 0 {
			p.quota("progress", 5000, p.Prev.Progress)
		}
		p.drop(c[0])
	}
	if len(p.Changed) > 0 || p.Force {
		p.S.Revision = p.Rev
	}
}
func (p *libPlan) upsertMedia(o M, r *libRow, obs int64, v2 bool) {
	m := libStr(o["mediaId"])
	v := M{"mediaId": m, "title": strings.TrimSpace(libStr(o["title"])), "year": o["year"], "mediaType": o["mediaType"], "season": o["season"], "externalIds": o["externalIds"]}
	if v2 {
		prev := M{}
		if r != nil && r.Body != nil {
			prev = r.Body
		}
		for _, k := range []string{"year", "season"} {
			if v[k] == nil {
				v[k] = prev[k]
			}
		}
		ids := libCopy(libMap(prev["externalIds"]))
		for k, x := range libMap(o["externalIds"]) {
			ids[k] = x
		}
		v["externalIds"] = ids
		if prev["profile"] != nil || o["profile"] != nil {
			profile := libCopy(libMap(prev["profile"]))
			for k, x := range libMap(o["profile"]) {
				if x != nil {
					profile[k] = x
				}
			}
			if libMap(libMap(prev["profile"])["idProvenance"]) != nil || libMap(libMap(o["profile"])["idProvenance"]) != nil {
				prov := libCopy(libMap(libMap(prev["profile"])["idProvenance"]))
				for k, x := range libMap(libMap(o["profile"])["idProvenance"]) {
					prov[k] = x
				}
				profile["idProvenance"] = prov
			}
			if len(libJSON(profile)) > 2048 {
				p.quota("profileBytes", 2048, int64(len(libJSON(profile))))
			}
			for _, old := range libList(libMap(prev["profile"])["editions"]) {
				e := libMap(old)["editionId"]
				found := false
				for _, n := range libList(profile["editions"]) {
					if libMap(n)["editionId"] == e {
						found = true
					}
				}
				if !found {
					for _, rr := range p.Rows {
						if rr.Media == m && rr.Body != nil && rr.Body["editionId"] == e {
							p.no("edition_in_use", r)
						}
					}
				}
			}
			v["profile"] = profile
		}
		if o["category"] != nil {
			v["category"] = o["category"]
		} else if prev["category"] != nil {
			v["category"] = prev["category"]
		}
		prov := libMap(libMap(v["profile"])["idProvenance"])
		for k := range ids {
			if libMap(prev["externalIds"])[k] == nil && prov[k] == nil {
				p.no("id_provenance_missing", r, true)
			}
		}
		for k := range prov {
			if ids[k] == nil {
				p.no("id_provenance_missing", r, true)
			}
		}
		extra := M{}
		for _, k := range []string{"category", "profile"} {
			if v[k] != nil {
				extra[k] = v[k]
			}
		}
		if len(libJSON(extra)) > 2048 {
			p.quota("profileBytes", 2048, int64(len(libJSON(extra))))
		}
	}
	for _, other := range p.active("media") {
		if other.Key == m || other.Body["mediaType"] != v["mediaType"] || !libEqual(other.Body["season"], v["season"]) {
			continue
		}
		for k, x := range libMap(v["externalIds"]) {
			if libMap(other.Body["externalIds"])[k] == x {
				p.no("identity_already_bound", other, true)
			}
		}
	}
	if r != nil && r.Body != nil && libEqual(v, r.Body) {
		return
	}
	p.baseline(o, r, obs, true)
	if r != nil && r.Body != nil {
		old := r.Body
		if old["mediaType"] != v["mediaType"] {
			p.no("incompatible_identity", r, true)
		}
		for _, k := range []string{"year", "season"} {
			if old[k] != nil && !libEqual(old[k], v[k]) {
				p.no("incompatible_identity", r, true)
			}
		}
		for k, x := range libMap(old["externalIds"]) {
			if libMap(v["externalIds"])[k] != x {
				p.no("incompatible_identity", r, true)
			}
		}
	} else {
		p.Created[m] = true
	}
	clear := int64(0)
	if r != nil {
		clear = r.Clear
	}
	p.put("media", m, m, m, v, "", clear)
}
func (p *libPlan) play(o M, r *libRow, nat string, obs int64, ptr M) {
	var v M
	if r != nil {
		v = r.Body
	}
	typ := libStr(o["type"])
	mode := strings.TrimPrefix(typ, "progress.")
	if mode == "update" {
		mode = libStr(o["intent"])
	}
	swap := mode == "takeover" || mode == "restart"
	if o["durationMs"] == nil && v["durationMs"] != nil && libNum(o["positionMs"]) > libNum(v["durationMs"]) {
		p.no("duration_mismatch", r, true)
	}
	if v != nil && o["durationMs"] != nil && v["durationMs"] != nil {
		a, b := libNum(o["durationMs"]), libNum(v["durationMs"])
		delta := a - b
		if delta < 0 {
			delta = -delta
		}
		if delta > max(int64(120000), int64(float64(min(a, b))*.05)) {
			p.no("duration_mismatch", r, true)
		}
	}
	if v == nil {
		p.baseline(o, r, obs, true)
		if mode != "tick" && mode != "complete" {
			p.no("initial_intent", r)
		}
	} else if swap {
		p.baseline(o, r, obs, false)
		if o["playSessionId"] == v["playSessionId"] || libNum(o["sessionSeq"]) != 1 {
			p.no("stale_session", r)
		}
		if mode == "takeover" && !libEqual(o["positionMs"], v["positionMs"]) {
			p.no("takeover_position", r)
		}
		if mode == "restart" && libNum(o["positionMs"]) != 0 {
			p.no("restart_position", r)
		}
	} else {
		if o["playSessionId"] != v["playSessionId"] || r.Writer != p.Device || libNum(o["sessionSeq"]) <= max(libNum(v["sessionSeq"]), r.Seen) {
			p.no("stale_session", r)
		}
		if mode == "tick" {
			if libNum(o["baseRevision"]) < libNum(v["intentRevision"]) || libNum(o["baseRevision"]) > r.Rev {
				p.no("intent_changed", r)
			}
			if libNum(o["positionMs"]) < libNum(v["positionMs"]) {
				p.no("position_regressed", r)
			}
			if v["completed"] == true {
				p.no("completed", r)
			}
			if libEqual(o["positionMs"], v["positionMs"]) && (ptr["sourceId"] == nil || ptr["sourceId"] == v["sourceId"] && libEqual(ptr["sourceRevision"], v["sourceRevision"])) && (o["durationMs"] == nil || libEqual(o["durationMs"], v["durationMs"])) {
				p.Sequences[r.Key] = libNum(o["sessionSeq"])
				return
			}
		} else {
			p.baseline(o, r, obs, false)
			if v["completed"] == true && mode != "complete" {
				p.no("completed", r)
			}
		}
	}
	pid := libNewID()
	if r != nil {
		pid = r.Key
	}
	duration := o["durationMs"]
	if duration == nil {
		duration = v["durationMs"]
	}
	intent := p.Rev
	if v != nil && mode == "tick" {
		intent = libNum(v["intentRevision"])
	}
	body := M{"progressId": pid, "mediaId": o["mediaId"], "editionId": o["editionId"], "episodeId": o["episodeId"], "positionMs": o["positionMs"], "durationMs": duration, "completed": mode == "complete" || mode == "takeover" && v["completed"] == true, "playSessionId": o["playSessionId"], "sessionSeq": o["sessionSeq"], "intentRevision": intent}
	for k, x := range ptr {
		body[k] = x
	}
	p.put("progress", pid, libStr(o["mediaId"]), nat, body, p.Device, 0)
}
