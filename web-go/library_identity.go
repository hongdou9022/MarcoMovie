package main

import "sort"

func (p *libPlan) owner(m, ed string, rev any) {
	r := p.by("media", m)
	if r == nil || r.Body == nil {
		p.no("media_missing", r)
	}
	if rev != nil && r.Rev != libNum(rev) && !(p.Created[m] && libNum(rev) == 0) {
		p.no("source_stale", r)
	}
	if ed != "main" {
		found := false
		for _, v := range libList(libMap(r.Body["profile"])["editions"]) {
			if libMap(v)["editionId"] == ed {
				found = true
			}
		}
		if !found {
			p.no("edition_unknown", r, true)
		}
	}
}
func (p *libPlan) room(b, scope M, skip string) {
	n := 0
	for _, r := range p.active("source") {
		if r.Key == skip {
			continue
		}
		same := true
		for _, k := range []string{"lineId", "vodId", "editionId"} {
			if r.Body[k] != b[k] {
				same = false
			}
		}
		if same {
			n++
			if libOverlap(scope, libMap(r.Body["scope"])) {
				p.no("scope_overlap", r, true)
			}
		}
	}
	if n >= 32 {
		p.quota("sourceRanges", 32, int64(n))
	}
}
func (p *libPlan) store(id, m string, b M) *libRow {
	extra := libCopy(b)
	for _, k := range []string{"sourceId", "mediaId", "lineId", "vodId", "editionId", "matchType"} {
		delete(extra, k)
	}
	if len(libJSON(extra)) > 2048 {
		p.quota("sourceExtraBytes", 2048, int64(len(libJSON(extra))))
	}
	return p.put("source", id, m, libNatural(libStr(b["lineId"]), libStr(b["vodId"]), libStr(b["editionId"]), libMap(b["scope"])), b, "", 0)
}
func (p *libPlan) clearHistory(r *libRow) {
	h := p.by("history", r.Media)
	if h != nil && h.Body != nil && h.Body["sourceId"] == r.Key {
		b := libCopy(h.Body)
		b["lineId"] = nil
		b["sourceId"] = nil
		b["sourceRevision"] = nil
		p.put("history", h.Key, h.Media, h.Natural, b, h.Writer, h.Clear)
	}
}
func (p *libPlan) changeSource(o M, obs int64, refs map[int]*libRow) {
	typ, m := libStr(o["type"]), libStr(o["mediaId"])
	if typ == "source.bind" {
		p.owner(m, libStr(o["editionId"]), o["mediaRevision"])
		nat := libNatural(libStr(o["lineId"]), libStr(o["vodId"]), libStr(o["editionId"]), libMap(o["scope"]))
		r := p.natural("source", nat)
		if p.Bound[nat] {
			fail(400, "invalid_request", M{"opIndex": p.I, "reason": "duplicate_target"})
		}
		p.Bound[nat] = true
		if !p.Lines[libStr(o["lineId"])] {
			p.no("line_unavailable", r)
		}
		if r != nil && r.Body != nil && r.Media != m {
			p.no("source_bound", r, true)
		}
		if r != nil && r.Body != nil && r.Body["status"] == "disputed" {
			p.no("source_disputed", r)
		}
		if r != nil && r.Deleted && r.Rev != libNum(o["baseRevision"]) {
			p.no("deleted", r)
		}
		p.baseline(o, r, obs, true)
		p.room(o, libMap(o["scope"]), func() string {
			if r != nil {
				return r.Key
			}
			return ""
		}())
		if r != nil && r.Body != nil {
			old := r.Body["mapping"]
			if old == nil {
				old = libIdentity()
			}
			if !libEqual(old, o["mapping"]) {
				p.no("mapping_conflict", r)
			}
		}
		id := libNewID()
		match := o["matchType"]
		if r != nil {
			id = r.Key
			if r.Body["matchType"] == "confirmed" {
				match = "confirmed"
			}
		}
		b := M{"sourceId": id, "mediaId": m, "lineId": o["lineId"], "vodId": o["vodId"], "editionId": o["editionId"], "matchType": match, "scope": o["scope"], "mapping": o["mapping"], "evidence": o["evidence"], "ruleVersion": o["ruleVersion"], "status": "active"}
		refs[p.I] = p.store(id, m, b)
		return
	}
	r := p.by("source", libStr(o["sourceId"]))
	if r == nil || r.Body == nil || r.Media != m {
		p.no("source_stale", r)
	}
	b := r.Body
	p.baseline(o, r, obs, false)
	p.owner(r.Media, libStr(b["editionId"]), o["mediaRevision"])
	if typ == "source.unbind" {
		if p.Bound[r.Natural] {
			fail(400, "invalid_operation", M{"opIndex": p.I})
		}
		p.Bound[r.Natural] = true
		p.clearHistory(r)
		p.drop(r)
		return
	}
	if typ == "source.review" {
		if o["action"] == "confirm" && (o["reasonCode"] != "manual_confirm" || libIn(b["reasonCode"], "id_conflict", "cut_conflict", "scope_conflict", "reused_id")) {
			p.no("identity_conflict", r, true)
		}
		n := libCopy(b)
		if n["scope"] == nil {
			n["scope"] = libWhole()
		}
		if n["mapping"] == nil {
			n["mapping"] = libIdentity()
		}
		if n["ruleVersion"] == nil {
			n["ruleVersion"] = 1
		}
		if n["evidence"] == nil {
			n["evidence"] = []any{"manual"}
		}
		n["status"] = "active"
		if o["action"] == "dispute" {
			n["status"] = "disputed"
		}
		n["reasonCode"] = o["reasonCode"]
		if o["action"] == "confirm" {
			n["matchType"] = "confirmed"
		}
		p.store(r.Key, r.Media, n)
		return
	}
	if b["status"] == "disputed" {
		p.no("source_disputed", r)
	}
	if typ == "source.map" {
		scope := libMap(b["scope"])
		if scope == nil {
			scope = libWhole()
		}
		if !libMapping(o["mapping"], scope) {
			fail(400, "invalid_operation", M{"opIndex": p.I})
		}
		old := b["mapping"]
		if old == nil {
			old = libIdentity()
		}
		if !libEqual(old, o["mapping"]) {
			for _, x := range p.active("progress", r.Media) {
				if x.Body["sourceId"] == r.Key {
					before, bok := libOrigin(b, libStr(x.Body["episodeId"]))
					n := libCopy(b)
					n["mapping"] = o["mapping"]
					after, aok := libOrigin(n, libStr(x.Body["episodeId"]))
					if bok != aok || before != after {
						p.no("mapping_conflict", r)
					}
				}
			}
		}
		n := libCopy(b)
		n["scope"] = scope
		n["mapping"] = o["mapping"]
		n["ruleVersion"] = o["ruleVersion"]
		n["evidence"] = o["evidence"]
		n["status"] = "active"
		p.store(r.Key, r.Media, n)
		return
	}
	parts := append([]any(nil), libList(o["parts"])...)
	prev := libMap(b["scope"])
	if prev == nil {
		prev = libWhole()
	}
	count := 0
	for _, v := range parts {
		if libMap(v)["mediaId"] == r.Media {
			count++
		}
	}
	if count != 1 || len(parts) == 1 && prev["kind"] != "whole" {
		p.no("scope_overlap", r)
	}
	for _, v := range parts {
		x := libMap(libMap(v)["scope"])
		if x["kind"] == "whole" {
			p.no("scope_overlap", r)
		}
		if prev["kind"] != "whole" {
			if prev["kind"] != x["kind"] {
				p.no("scope_overlap", r)
			}
			switch libStr(prev["kind"]) {
			case "season":
				if !libEqual(prev["season"], x["season"]) {
					p.no("scope_overlap", r)
				}
			case "absolute":
				if libNum(x["from"]) < libNum(prev["from"]) || libNum(x["to"]) > libNum(prev["to"]) {
					p.no("scope_overlap", r)
				}
			case "date":
				if libStr(x["from"]) < libStr(prev["from"]) || libStr(x["to"]) > libStr(prev["to"]) {
					p.no("scope_overlap", r)
				}
			}
		}
	}
	p.clearHistory(r)
	sort.SliceStable(parts, func(i, j int) bool {
		return libMap(parts[i])["mediaId"] == r.Media && libMap(parts[j])["mediaId"] != r.Media
	})
	for _, v := range parts {
		x := libMap(v)
		xm := libStr(x["mediaId"])
		p.owner(xm, libStr(b["editionId"]), x["mediaRevision"])
		keep := xm == r.Media
		skip := ""
		if keep {
			skip = r.Key
		}
		p.room(b, libMap(x["scope"]), skip)
		nat := libNatural(libStr(b["lineId"]), libStr(b["vodId"]), libStr(b["editionId"]), libMap(x["scope"]))
		existing := p.natural("source", nat)
		if existing != nil && existing.Key != r.Key {
			p.no("scope_overlap", existing)
		}
		id := libNewID()
		if keep {
			id = r.Key
		}
		rv := b["ruleVersion"]
		if rv == nil {
			rv = 1
		}
		p.store(id, xm, M{"sourceId": id, "mediaId": xm, "lineId": b["lineId"], "vodId": b["vodId"], "editionId": b["editionId"], "scope": x["scope"], "mapping": x["mapping"], "evidence": x["evidence"], "ruleVersion": rv, "status": "active", "matchType": x["matchType"]})
	}
}
func (p *libPlan) pointer(o M, refs map[int]*libRow, old *libRow) M {
	m, ed := libStr(o["mediaId"]), libStr(o["editionId"])
	p.owner(m, ed, nil)
	sid := libStr(o["sourceId"])
	if libHas(o, "sourceOpIndex") {
		if r := refs[int(libNum(o["sourceOpIndex"]))]; r != nil {
			sid = r.Key
		}
	}
	r := p.by("source", sid)
	if r == nil {
		has := false
		for _, x := range p.active("source", m) {
			if x.Body["editionId"] == ed {
				has = true
			}
		}
		if sid != "" || libHas(o, "sourceOpIndex") || old != nil && old.Body["sourceId"] != nil || has || o["type"] == "history.update" && o["lineId"] != nil {
			p.no("source_stale", old)
		}
		return M{}
	}
	if r.Body == nil || r.Media != m || r.Body["editionId"] != ed || libHas(o, "sourceRevision") && r.Rev != libNum(o["sourceRevision"]) {
		p.no("source_stale", r)
	}
	if r.Body["status"] == "disputed" {
		p.no("source_disputed", r)
	}
	if !p.Lines[libStr(r.Body["lineId"])] {
		p.no("line_unavailable", r)
	}
	_, ok := libOrigin(r.Body, libStr(o["episodeId"]))
	if o["type"] == "history.update" && o["lineId"] != r.Body["lineId"] || !ok {
		p.no("mapping_conflict", r, true)
	}
	return M{"sourceId": r.Key, "sourceRevision": r.Rev}
}
func (p *libPlan) merge(o M, obs int64) {
	a, b := libStr(o["mediaId"]), libStr(o["targetMediaId"])
	A, B := p.by("media", a), p.by("media", b)
	alias := p.by("alias", b)
	if B == nil || B.Body == nil || alias != nil && alias.Body != nil {
		p.no("invalid_target", B, true)
	}
	p.baseline(o, A, obs, false)
	if libNum(o["targetRevision"]) != B.Rev {
		p.no("base_mismatch", B)
	}
	n := 0
	for _, r := range p.Rows {
		if r.Media == a || r.Media == b {
			n++
			if r.Rev > obs || r.Clear > obs {
				p.no("scope_changed", A)
			}
		}
	}
	if n > 120 {
		p.no("merge_too_large", A)
	}
	if max(p.S.HistoryClear, p.S.ProgressClear) > obs {
		p.no("scope_changed", A)
	}
	x, y := A.Body, B.Body
	if x["mediaType"] != y["mediaType"] {
		p.no("incompatible_identity", A, true)
	}
	for _, k := range []string{"year", "season"} {
		if x[k] != nil && y[k] != nil && !libEqual(x[k], y[k]) {
			p.no("incompatible_identity", A, true)
		}
	}
	ids := libCopy(libMap(x["externalIds"]))
	for k, v := range libMap(y["externalIds"]) {
		if ids[k] != nil && ids[k] != v {
			p.no("incompatible_identity", A, true)
		}
		ids[k] = v
	}
	v := libCopy(y)
	for _, k := range []string{"year", "season"} {
		if v[k] == nil {
			v[k] = x[k]
		}
	}
	v["externalIds"] = ids
	p.put("media", b, b, b, v, "", max(A.Clear, B.Clear))
	for _, r := range p.active("source", a) {
		v := libCopy(r.Body)
		v["mediaId"] = b
		p.put("source", r.Key, b, r.Natural, v, "", r.Clear)
	}
	for _, r := range p.active("progress", a) {
		v := r.Body
		nat := libTuple(b, v["editionId"], v["episodeId"])
		d := p.natural("progress", nat)
		if d != nil && d.Body != nil {
			if !libEqual(d.Body["positionMs"], v["positionMs"]) || d.Body["completed"] != v["completed"] || v["durationMs"] != nil && d.Body["durationMs"] != nil && !libEqual(d.Body["durationMs"], v["durationMs"]) {
				p.no("progress_mismatch", d, true)
			}
			p.drop(r)
		} else {
			if d != nil {
				p.put("progress", d.Key, b, "retired:"+d.Key, nil, "", d.Clear)
			}
			v := libCopy(v)
			v["mediaId"] = b
			nr := p.put("progress", r.Key, b, nat, v, r.Writer, 0)
			nr.Seen = r.Seen
		}
	}
	for _, k := range []string{"favorite", "history"} {
		old, tar := p.by(k, a), p.by(k, b)
		if old != nil && old.Body != nil {
			v := old.Body
			var w M
			if tar != nil {
				w = tar.Body
			}
			p.drop(old)
			var n M
			if k == "favorite" {
				added := libNum(v["addedAt"])
				if w != nil {
					added = min(added, libNum(w["addedAt"]))
				}
				rank := v["pinnedRank"]
				if w != nil && w["pinnedRank"] != nil {
					rank = w["pinnedRank"]
				}
				n = M{"mediaId": b, "addedAt": added, "pinnedRank": rank}
			} else {
				n = libCopy(v)
				if w != nil && libNum(w["watchedAt"]) >= libNum(v["watchedAt"]) {
					n = libCopy(w)
				}
				n["mediaId"] = b
			}
			p.put(k, b, b, b, n, "", 0)
		}
	}
	p.drop(A)
	p.put("alias", a, b, a, M{"from": a, "to": b}, "", 0)
	for _, r := range p.active("alias", a) {
		p.put("alias", r.Key, b, r.Key, M{"from": r.Key, "to": b}, "", 0)
	}
	p.Aliases = append(p.Aliases, M{"from": a, "to": b})
}
