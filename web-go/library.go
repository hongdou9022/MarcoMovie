package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"regexp"
	"strconv"
	"strings"
)

const libDay int64 = 86400000

var libBearer = regexp.MustCompile(`^Bearer [a-f0-9]{64}$`)
var libPageToken = regexp.MustCompile(`^[-_a-zA-Z0-9]+\.[-_a-zA-Z0-9]+$`)
var libDigitsOnly = regexp.MustCompile(`^[0-9]+$`)

func (s *Server) libEnabled() bool {
	return s.Env["LIBRARY_SYNC_ENABLED"] == "1" && len(s.Env["LIBRARY_PAGE_SECRET"]) >= 32
}
func (s *Server) libEligible(u string) bool {
	if s.Env["LIBRARY_IDENTITY_ENABLED"] != "1" {
		return false
	}
	for _, x := range strings.Split(s.Env["LIBRARY_IDENTITY_ACCOUNTS"], ",") {
		if strings.TrimSpace(x) == u {
			return true
		}
	}
	return false
}
func libGetState(db DBTX, u string) libState {
	r := one(db, "SELECT * FROM library_state WHERE user_id=?", u)
	s := libState{Version: 1}
	// A rolling upgrade can temporarily have 0007 without 0008.
	// Use the caller's connection so this also works inside a transaction.
	if r != nil && libHas(r, "schema_version") {
		s.Ready = true
	} else {
		s.Ready = one(db, "SELECT 1 AS ok FROM sqlite_master WHERE type='view' AND name='library_identity_assert'") != nil
	}
	if r == nil {
		return s
	}
	s.Version = num(r["schema_version"])
	if s.Version == 0 {
		s.Version = 1
	}
	s.Revision = num(r["revision"])
	s.MinRevision = num(r["min_revision"])
	s.Favorites = num(r["favorites"])
	s.Pinned = num(r["pinned"])
	s.History = num(r["history"])
	s.Progress = num(r["progress"])
	s.HistoryClear = num(r["history_clear"])
	s.ProgressClear = num(r["progress_clear"])
	s.IdentityBytes = num(r["identity_bytes"])
	return s
}
func (s *Server) libraryCapabilities(c *C) M {
	enabled := s.libEnabled()
	v := libState{Version: 1}
	if enabled {
		v = libGetState(s.DB, str(c.Actor["id"]))
	}
	on := enabled && (v.Version == 2 || v.Ready && s.libEligible(str(c.Actor["id"])))
	schemas := []int{1}
	if on {
		schemas = append(schemas, 2)
	}
	return M{"librarySync": M{"enabled": enabled && v.Version == 1, "schemaVersion": 1, "maxBatchSize": 8, "maxPageSize": 100, "progressIntervalSeconds": 90, "limits": M{"favorites": 500, "history": 200, "progress": 5000, "pinnedFavorites": 10, "sourcesPerMedia": 5}},
		"libraryIdentity": M{"enabled": on, "supportedSchemas": schemas, "accountSchema": v.Version, "mappingVersion": 1, "profileBytes": 2048, "sourceExtraBytes": 2048, "identityBytes": 8 * 1024 * 1024, "maxRanges": 32, "maxSegments": 8, "maxExceptions": 16}}
}
func (s *Server) libraryRevision(c *C) int64 {
	if !s.libEnabled() {
		return 0
	}
	return libGetState(s.DB, str(c.Actor["id"])).Revision
}
func (s *Server) libNative(c *C) {
	if !libBearer.MatchString(c.R.Header.Get("Authorization")) || str(c.Actor["device_id"]) == "" || str(c.Actor["kind"]) == "" {
		fail(403, "native_device_required")
	}
	if !s.libEnabled() {
		fail(503, "library_unavailable")
	}
}
func (s *Server) libGate(c *C, st libState, ver int64, write bool) {
	if ver == 2 && !st.Ready {
		fail(503, "library_identity_unavailable")
	}
	if ver == 1 && st.Version == 2 {
		fail(409, "schema_upgrade_required", M{"accountSchema": 2})
	}
	if ver == 2 && st.Version == 1 && !s.libEligible(str(c.Actor["id"])) {
		fail(503, "library_identity_unavailable")
	}
	if write && ver == 2 && s.Env["LIBRARY_IDENTITY_ENABLED"] == "paused" {
		fail(503, "library_identity_paused")
	}
}
func libRequested(c *C, fallback int64) int64 {
	h := c.R.Header.Get("X-Library-Schema")
	if h == "" {
		return fallback
	}
	if h != "1" && h != "2" {
		fail(400, "unsupported_schema")
	}
	n, _ := strconv.ParseInt(h, 10, 64)
	return n
}
func libLive(db DBTX, c *C) {
	r := one(db, `SELECT 1 AS live FROM sessions s JOIN users u ON u.id=s.user_id JOIN devices d ON d.id=s.device_id AND d.user_id=s.user_id WHERE s.id=? AND s.user_id=? AND s.device_id=? AND s.revoked=0 AND s.access_until>? AND u.enabled=1 AND s.version=u.session_version AND d.revoked=0`, c.Actor["session_id"], c.Actor["id"], c.Actor["device_id"], now())
	if r == nil {
		fail(401, "unauthenticated")
	}
}
func libDevice(db DBTX, c *C) (seq, accepted int64) {
	r := one(db, "SELECT seq,minute,accepted FROM library_devices WHERE user_id=? AND device_id=?", c.Actor["id"], c.Actor["device_id"])
	if r != nil {
		seq = num(r["seq"])
		if num(r["minute"]) == now()/60000 {
			accepted = num(r["accepted"])
		}
	}
	return
}
func (s *Server) libraryRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/me/capabilities", func(c *C) any {
		caps := s.libraryCapabilities(c)
		caps["version"] = 2
		caps["managedSubscription"] = true
		caps["danmu"] = false
		return caps
	})
	s.handle(m, "GET /api/v2/me/library/state", func(c *C) any {
		s.libNative(c)
		if c.R.URL.RawQuery != "" {
			fail(400, "invalid_request")
		}
		ver := libRequested(c, 1)
		var out M
		transaction(s.DB, func(tx *sql.Tx) {
			libLive(tx, c)
			st := libGetState(tx, str(c.Actor["id"]))
			s.libGate(c, st, ver, false)
			seq, _ := libDevice(tx, c)
			out = M{"schemaVersion": ver, "revision": st.Revision, "minRevision": st.MinRevision, "deviceSeq": seq, "counts": M{"favorites": st.Favorites, "pinnedFavorites": st.Pinned, "history": st.History, "progress": st.Progress}, "limits": M{"favorites": 500, "history": 200, "progress": 5000, "pinnedFavorites": 10, "sourcesPerMedia": 5}}
			if ver == 2 {
				out["accountSchema"] = st.Version
				out["identityBytes"] = st.IdentityBytes
				out["identityBytesLimit"] = 8 * 1024 * 1024
			}
		})
		return out
	})
	s.handle(m, "GET /api/v2/me/library/snapshot", func(c *C) any {
		s.libNative(c)
		q := c.R.URL.Query()
		for k, vs := range q {
			if (k != "page" && k != "limit") || len(vs) != 1 {
				fail(400, "invalid_request")
			}
		}
		limit := 50
		if q.Has("limit") {
			v := q.Get("limit")
			n, e := strconv.Atoi(v)
			if !libDigitsOnly.MatchString(v) || e != nil || n < 1 || n > 100 {
				fail(400, "invalid_request")
			}
			limit = n
		}
		if q.Has("page") && q.Get("page") == "" {
			fail(400, "invalid_request")
		}
		return s.libPage(c, "snapshot", 0, limit, q.Get("page"), nil, libRequested(c, 1))
	})
	s.handle(m, "POST /api/v2/me/library/sync", func(c *C) any {
		s.libNative(c)
		if c.R.URL.RawQuery != "" {
			fail(400, "invalid_request")
		}
		ct := strings.ToLower(strings.TrimSpace(strings.SplitN(c.R.Header.Get("Content-Type"), ";", 2)[0]))
		if ct != "application/json" {
			fail(415, "unsupported_media_type")
		}
		b := c.body()
		libValid(b)
		ver := libNum(b["schemaVersion"])
		if libRequested(c, ver) != ver {
			fail(400, "schema_mismatch")
		}
		receipt := s.libApply(c, b)
		limit := 50
		if libHas(b, "limit") {
			limit = int(libNum(b["limit"]))
		}
		return s.libPage(c, "delta", libNum(b["cursor"]), limit, libStr(b["page"]), receipt, ver)
	})
}
func libReadRows(db DBTX, u string) []*libRow {
	all := rows(db, "SELECT kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq FROM library_entities WHERE user_id=?", u)
	return libDecodeRows(all)
}
func libDecodeRows(all []M) []*libRow {
	result := make([]*libRow, 0, len(all))
	for _, m := range all {
		var body M
		if s := str(m["body"]); s != "" {
			body = libMap(parse(s))
		}
		result = append(result, &libRow{Kind: str(m["kind"]), Key: str(m["key"]), Media: str(m["media"]), Natural: str(m["natural"]), Rev: num(m["rev"]), At: num(m["at"]), Deleted: num(m["deleted"]) != 0, Body: body, Writer: str(m["writer"]), Clear: num(m["clear_rev"]), Seen: num(m["seen_seq"])})
	}
	return result
}

// Load the same working set needed by the planner. Ordinary playback updates
// touch one episode and its owner, even when the account has 5,000 episodes.
// Broad clears and merges may require additional rows.
func libPlanRows(db DBTX, u string, b M, st libState) []*libRow {
	ops := libList(b["operations"])
	ids, sources, naturals, strong := []string{}, []string{}, []string{}, []string{}
	all, allProgress := false, false
	for _, v := range ops {
		o := libMap(v)
		typ := libStr(o["type"])
		if m := libStr(o["mediaId"]); m != "" {
			ids = append(ids, m)
		}
		if m := libStr(o["targetMediaId"]); m != "" {
			ids = append(ids, m)
		}
		for _, x := range libList(o["parts"]) {
			ids = append(ids, libStr(libMap(x)["mediaId"]))
		}
		if x := libStr(o["sourceId"]); x != "" {
			sources = append(sources, x)
		}
		if typ == "source.bind" {
			naturals = append(naturals, libNatural(libStr(o["lineId"]), libStr(o["vodId"]), libStr(o["editionId"]), libMap(o["scope"])))
		}
		if strings.HasPrefix(typ, "progress.") && libHas(o, "episodeId") {
			naturals = append(naturals, libTuple(o["mediaId"], o["editionId"], o["episodeId"]))
		}
		if typ == "media.upsert" {
			for _, x := range libMap(o["externalIds"]) {
				strong = append(strong, libStr(x))
			}
		}
		if typ == "history.clear" || typ == "progress.clear" && o["scope"] == "all" {
			all = true
		}
		if typ == "source.map" || typ == "media.upsert" && libHas(libMap(o["profile"]), "editions") || typ == "progress.clear" && o["scope"] == "media" || typ == "history.remove" && o["clearProgress"] == true {
			allProgress = true
		}
		if typ == "media.merge" {
			all = true
		}
	}
	if all {
		return libReadRows(db, u)
	}
	const cols = "kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq"
	found := map[string]*libRow{}
	add := func(rs []M) {
		for _, r := range libDecodeRows(rs) {
			found[libRowKey(r.Kind, r.Key)] = r
		}
	}
	query := func(where string, args ...any) {
		add(rows(db, "SELECT "+cols+" FROM library_entities WHERE user_id=? AND ("+where+")", append([]any{u}, args...)...))
	}
	idJSON := libJSON(ids)
	query("(kind IN ('media','alias','favorite','history') AND key IN (SELECT value FROM json_each(?))) OR (kind='source' AND deleted=0 AND media IN (SELECT value FROM json_each(?)))", idJSON, idJSON)
	if len(sources) > 0 {
		query("kind='source' AND key IN (SELECT value FROM json_each(?))", libJSON(sources))
	}
	if len(naturals) > 0 {
		query("natural IN (SELECT value FROM json_each(?)) AND kind IN ('source','progress')", libJSON(naturals))
	}
	for _, v := range ops {
		if libMap(v)["type"] == "favorite.pin" {
			query("kind='favorite' AND deleted=0 AND json_extract(body,'$.pinnedRank') IS NOT NULL")
			break
		}
	}
	if allProgress {
		query("kind='progress' AND media IN (SELECT value FROM json_each(?))", idJSON)
	}
	// A v2 season edit can complete an identity without resending the prior IDs.
	if libNum(b["schemaVersion"]) == 2 {
		for _, op := range ops {
			o := libMap(op)
			if o["type"] != "media.upsert" || o["season"] == nil || libNum(o["baseRevision"]) == 0 {
				continue
			}
			if prior := found[libRowKey("media", libStr(o["mediaId"]))]; prior != nil {
				for k, x := range libMap(prior.Body["externalIds"]) {
					if libMap(o["externalIds"])[k] == nil {
						strong = append(strong, libStr(x))
					}
				}
			}
		}
	}
	if len(strong) > 0 {
		query("kind='media' AND deleted=0 AND (json_extract(body,'$.externalIds.tmdb') IN (SELECT value FROM json_each(?)) OR json_extract(body,'$.externalIds.imdb') IN (SELECT value FROM json_each(?)) OR json_extract(body,'$.externalIds.douban') IN (SELECT value FROM json_each(?)))", libJSON(strong), libJSON(strong), libJSON(strong))
	}
	for _, v := range ops {
		o := libMap(v)
		typ := libStr(o["type"])
		var anchor M
		if typ == "source.bind" {
			anchor = o
		}
		if typ == "source.split" {
			if r := found[libRowKey("source", libStr(o["sourceId"]))]; r != nil {
				anchor = r.Body
			}
		}
		if anchor != nil {
			query("kind='source' AND deleted=0 AND json_extract(body,'$.lineId')=? AND json_extract(body,'$.vodId')=? AND json_extract(body,'$.editionId')=?", anchor["lineId"], anchor["vodId"], anchor["editionId"])
		}
	}
	if st.History+int64(len(ops)) > 200 {
		add(rows(db, "SELECT "+cols+" FROM library_entities WHERE user_id=? AND kind='history' AND deleted=0 ORDER BY at,key LIMIT 16", u))
	}
	if st.Progress+int64(len(ops)) > 5000 {
		candidates := rows(db, `SELECT p.* FROM library_entities p LEFT JOIN library_entities h ON h.user_id=p.user_id AND h.kind='history' AND h.key=p.media AND h.deleted=0 LEFT JOIN library_entities f ON f.user_id=p.user_id AND f.kind='favorite' AND f.key=p.media AND f.deleted=0 WHERE p.user_id=? AND p.kind='progress' AND p.deleted=0 AND (h.key IS NULL OR json_extract(h.body,'$.editionId')<>json_extract(p.body,'$.editionId') OR json_extract(h.body,'$.episodeId')<>json_extract(p.body,'$.episodeId')) AND (json_extract(p.body,'$.completed')=1 OR (h.key IS NULL AND f.key IS NULL AND p.at<=?)) ORDER BY json_extract(p.body,'$.completed') DESC,p.at,p.key LIMIT 24`, u, now()-libDay)
		add(candidates)
		owners := []string{}
		for _, r := range candidates {
			owners = append(owners, str(r["media"]))
		}
		if len(owners) > 0 {
			query("kind IN ('favorite','history') AND key IN (SELECT value FROM json_each(?))", libJSON(owners))
		}
	}
	result := make([]*libRow, 0, len(found))
	for _, r := range found {
		result = append(result, r)
	}
	return result
}
func libLines(db DBTX, u string, ids []string) map[string]bool {
	if len(ids) == 0 {
		return map[string]bool{}
	}
	rs := rows(db, `SELECT l.id FROM lines l LEFT JOIN feeds f ON f.id=l.feed_id LEFT JOIN line_flags lf ON lf.line_id=l.id AND lf.user_id=? LEFT JOIN feed_flags ff ON ff.feed_id=f.id AND ff.user_id=? WHERE l.id IN (SELECT value FROM json_each(?)) AND COALESCE(lf.enabled,l.enabled)=1 AND (l.feed_id IS NULL OR COALESCE(ff.enabled,f.enabled)=1)`, u, u, libJSON(ids))
	m := map[string]bool{}
	for _, r := range rs {
		m[str(r["id"])] = true
	}
	return m
}
func (s *Server) libApply(c *C, b M) M {
	ops := libList(b["operations"])
	if len(ops) == 0 {
		return nil
	}
	u, d := str(c.Actor["id"]), str(c.Actor["device_id"])
	ver, seq, cursor := libNum(b["schemaVersion"]), libNum(b["deviceSeq"]), libNum(b["cursor"])
	hash := digest(libJSON(M{"schemaVersion": b["schemaVersion"], "cursor": b["cursor"], "batchId": b["batchId"], "deviceSeq": b["deviceSeq"], "operations": b["operations"]}))
	var receipt M
	transaction(s.DB, func(tx *sql.Tx) {
		libLive(tx, c)
		st := libGetState(tx, u)
		s.libGate(c, st, ver, true)
		rec := one(tx, "SELECT * FROM library_operations WHERE user_id=? AND device_id=? AND batch_id=? AND expires>?", u, d, b["batchId"], now())
		if rec != nil {
			if str(rec["digest"]) != hash || num(rec["seq"]) != seq {
				fail(409, "batch_reused")
			}
			receipt = M{"batchId": b["batchId"], "deviceSeq": seq, "appliedRevision": num(rec["revision"]), "replayed": true, "mediaAliases": parse(str(rec["aliases"]))}
			return
		}
		high, accepted := libDevice(tx, c)
		if accepted >= 120 {
			c.W.Header().Set("Retry-After", strconv.FormatInt(60-(now()/1000)%60, 10))
			fail(429, "rate_limited")
		}
		if seq <= high {
			fail(409, "sequence_replayed", M{"deviceSeq": high})
		}
		if seq != high+1 {
			fail(409, "sequence_gap", M{"deviceSeq": high})
		}
		if cursor < st.MinRevision {
			fail(409, "snapshot_required")
		}
		if cursor > st.Revision {
			fail(409, "cursor_ahead")
		}
		exec(tx, "INSERT OR IGNORE INTO library_state(user_id) VALUES(?)", u)
		selected := libPlanRows(tx, u, b, st)
		lineIDs := []string{}
		for _, r := range selected {
			if r.Kind == "source" && r.Body != nil {
				lineIDs = append(lineIDs, libStr(r.Body["lineId"]))
			}
		}
		for _, v := range ops {
			o := libMap(v)
			if o["type"] == "source.bind" {
				lineIDs = append(lineIDs, libStr(o["lineId"]))
			}
		}
		lines := libLines(tx, u, lineIDs)
		p := libNewPlan(st, selected, d, now(), lines)
		if ver == 2 {
			for i, v := range ops {
				o := libMap(v)
				typ, sid := libStr(o["type"]), libStr(o["sourceId"])
				linked := strings.HasPrefix(typ, "progress.") || typ == "history.update" || typ == "source.map" || typ == "source.split" || typ == "source.review" && o["action"] == "confirm"
				if !linked || sid == "" {
					continue
				}
				r := p.by("source", sid)
				if r != nil && r.Body != nil && !lines[libStr(r.Body["lineId"])] {
					fail(409, "conflict", M{"reason": "line_unavailable", "opIndex": i, "currentRevision": r.Rev})
				}
			}
		}
		p.run(b)
		if ver == 2 && st.Version == 1 {
			p.S.Revision = p.Rev
		}
		for key, n := range p.Sequences {
			exec(tx, "UPDATE library_entities SET seen_seq=? WHERE user_id=? AND kind='progress' AND key=?", n, u, key)
		}
		// Tombstones first free unique natural keys and favorite ranks for their replacements.
		for _, deleted := range []bool{true, false} {
			for _, r := range p.Changed {
				if r.Deleted != deleted {
					continue
				}
				var body, writer any
				if r.Body != nil {
					body = libJSON(r.Body)
				}
				if r.Writer != "" {
					writer = r.Writer
				}
				exec(tx, `INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(user_id,kind,key) DO UPDATE SET media=excluded.media,natural=excluded.natural,rev=excluded.rev,at=excluded.at,deleted=excluded.deleted,body=excluded.body,writer=excluded.writer,clear_rev=excluded.clear_rev,seen_seq=excluded.seen_seq`,
					u, r.Kind, r.Key, r.Media, r.Natural, r.Rev, r.At, func() int {
						if r.Deleted {
							return 1
						}
						return 0
					}(), body, writer, r.Clear, r.Seen)
			}
		}
		if len(p.Orphans) > 0 {
			// Inspect the final database state, including episodes outside the planner's working set.
			exec(tx, `INSERT OR IGNORE INTO library_orphans(user_id,media)
				SELECT ?,c.key FROM json_each(?) c WHERE NOT EXISTS (
				 SELECT 1 FROM library_entities e INDEXED BY library_by_media
				 WHERE e.user_id=? AND e.media=c.key AND e.kind IN ('favorite','history','progress') AND e.deleted=0)`,
				u, libJSON(p.Orphans), u)
		}
		exec(tx, `UPDATE library_state SET revision=?,min_revision=?,favorites=?,pinned=?,history=?,progress=?,history_clear=?,progress_clear=? WHERE user_id=?`,
			p.S.Revision, p.S.MinRevision, p.S.Favorites, p.S.Pinned, p.S.History, p.S.Progress, p.S.HistoryClear, p.S.ProgressClear, u)
		if ver == 2 && st.Version == 1 {
			exec(tx, "UPDATE library_state SET schema_version=2 WHERE user_id=?", u)
		}
		if ver == 2 && num(one(tx, "SELECT identity_bytes FROM library_state WHERE user_id=?", u)["identity_bytes"]) > 8*1024*1024 {
			fail(409, "quota_exceeded", M{"resource": "identityBytes", "limit": 8 * 1024 * 1024})
		}
		exec(tx, `INSERT INTO library_devices(user_id,device_id,seq,last_batch_id,last_digest,last_applied_revision,minute,accepted) VALUES(?,?,?,?,?,?,?,1) ON CONFLICT(user_id,device_id) DO UPDATE SET seq=excluded.seq,last_batch_id=excluded.last_batch_id,last_digest=excluded.last_digest,last_applied_revision=excluded.last_applied_revision,accepted=CASE WHEN minute=excluded.minute THEN accepted+1 ELSE 1 END,minute=excluded.minute`,
			u, d, seq, b["batchId"], hash, p.S.Revision, now()/60000)
		exec(tx, "INSERT INTO library_operations VALUES(?,?,?,?,?,?,?,?)", u, d, b["batchId"], seq, hash, p.S.Revision, libJSON(p.Aliases), p.Now+7*libDay)
		receipt = M{"batchId": b["batchId"], "deviceSeq": seq, "appliedRevision": p.S.Revision, "replayed": false, "mediaAliases": p.Aliases}
	})
	return receipt
}

type libPageData struct {
	U   string `json:"u"`
	D   string `json:"d"`
	S   int64  `json:"s"`
	M   string `json:"m"`
	C   int64  `json:"c"`
	H   int64  `json:"h"`
	R   int64  `json:"r"`
	K   string `json:"k"`
	ID  string `json:"id"`
	Exp int64  `json:"exp"`
}

func (s *Server) libSeal(p libPageData) string {
	b := []byte(libJSON(p))
	h := hmac.New(sha256.New, []byte(s.Env["LIBRARY_PAGE_SECRET"]))
	h.Write(b)
	return base64.RawURLEncoding.EncodeToString(b) + "." + base64.RawURLEncoding.EncodeToString(h.Sum(nil))
}
func (s *Server) libOpen(c *C, t, m string, cursor, ver int64) libPageData {
	var p libPageData
	if len(t) > 2048 || !libPageToken.MatchString(t) {
		fail(400, "invalid_page")
	}
	parts := strings.Split(t, ".")
	b, e := base64.RawURLEncoding.DecodeString(parts[0])
	sig, f := base64.RawURLEncoding.DecodeString(parts[1])
	h := hmac.New(sha256.New, []byte(s.Env["LIBRARY_PAGE_SECRET"]))
	h.Write(b)
	if e != nil || f != nil || !hmac.Equal(sig, h.Sum(nil)) || json.Unmarshal(b, &p) != nil || p.S != ver || p.U != str(c.Actor["id"]) || p.D != str(c.Actor["device_id"]) || p.M != m || p.C != cursor {
		fail(400, "invalid_page")
	}
	if p.Exp <= now() {
		fail(409, "page_expired")
	}
	return p
}
func (s *Server) libPage(c *C, m string, cursor int64, limit int, token string, receipt M, ver int64) M {
	var p libPageData
	if token != "" {
		p = s.libOpen(c, token, m, cursor, ver)
	}
	var out M
	u := str(c.Actor["id"])
	transaction(s.DB, func(tx *sql.Tx) {
		libLive(tx, c)
		st := libGetState(tx, u)
		s.libGate(c, st, ver, false)
		high := st.Revision
		if token != "" {
			high = p.H
		}
		floor := high
		if m == "delta" {
			floor = cursor
		}
		if floor < st.MinRevision {
			d := M{}
			if receipt != nil {
				d["receipt"] = receipt
			}
			fail(409, "snapshot_required", d)
		}
		if cursor > st.Revision {
			fail(409, "cursor_ahead")
		}
		q := "SELECT kind,key,rev,deleted,body FROM library_entities WHERE user_id=? AND "
		args := []any{u}
		if token != "" {
			q += "(rev,kind,key)>(?,?,?) AND rev<=?"
			args = append(args, p.R, p.K, p.ID, high)
		} else {
			q += "rev>? AND rev<=?"
			args = append(args, cursor, high)
		}
		if m == "snapshot" {
			q += " AND deleted=0"
		}
		q += " ORDER BY rev,kind,key LIMIT ?"
		args = append(args, limit+1)
		rs := rows(tx, q, args...)
		items := []M{}
		size := 0
		for i, r := range rs {
			if i >= limit {
				break
			}
			var body any
			if raw := str(r["body"]); raw != "" {
				body = parse(raw)
			}
			item := M{"kind": r["kind"], "key": r["key"], "revision": r["rev"], "deleted": num(r["deleted"]) != 0, "value": body}
			size += len(libJSON(item))
			if size > 250000 && len(items) > 0 {
				break
			}
			items = append(items, item)
		}
		more := len(rs) > len(items)
		var next any
		var nextCursor any = high
		if more {
			last := items[len(items)-1]
			exp := now() + 1800000
			if token != "" {
				exp = p.Exp
			}
			next = s.libSeal(libPageData{U: u, D: str(c.Actor["device_id"]), S: ver, M: m, C: cursor, H: high, R: num(last["revision"]), K: str(last["kind"]), ID: str(last["key"]), Exp: exp})
			nextCursor = nil
		}
		out = M{"schemaVersion": ver, "revision": high, "nextCursor": nextCursor, "hasMore": more, "nextPage": next, "receipt": receipt, "changes": items}
	})
	return out
}
func (s *Server) maintainLibrary(ms int64) {
	if !s.libEnabled() {
		return
	}
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, `DELETE FROM library_operations WHERE (user_id,device_id,batch_id) IN (SELECT user_id,device_id,batch_id FROM library_operations WHERE expires<=? ORDER BY expires LIMIT 100)`, ms)
		oldest := one(tx, "SELECT user_id FROM library_entities WHERE deleted=1 AND at<=? ORDER BY at LIMIT 1", ms-90*libDay)
		if oldest != nil {
			u := oldest["user_id"]
			sel := `SELECT kind,key,rev FROM library_entities WHERE user_id=? AND deleted=1 AND at<=? ORDER BY at,kind,key LIMIT 100`
			exec(tx, "UPDATE library_state SET min_revision=max(min_revision,COALESCE((SELECT max(rev) FROM ("+sel+")),min_revision)) WHERE user_id=?", u, ms-90*libDay, u)
			exec(tx, "DELETE FROM library_entities WHERE user_id=? AND (kind,key) IN (SELECT kind,key FROM ("+sel+"))", u, u, ms-90*libDay)
		}
		orphan := one(tx, "SELECT user_id,media FROM library_orphans LIMIT 1")
		if orphan == nil {
			return
		}
		u, m := orphan["user_id"], orphan["media"]
		exists := one(tx, "SELECT 1 FROM library_entities WHERE user_id=? AND media=? AND kind IN ('favorite','history','progress') AND deleted=0 LIMIT 1", u, m)
		if exists == nil {
			targets := rows(tx, "SELECT kind,key FROM library_entities WHERE user_id=? AND media=? AND deleted=0 AND kind IN ('media','source','alias') ORDER BY kind,key LIMIT 100", u, m)
			if len(targets) > 0 {
				exec(tx, "UPDATE library_state SET revision=revision+1 WHERE user_id=?", u)
				for _, r := range targets {
					exec(tx, "UPDATE library_entities SET rev=(SELECT revision FROM library_state WHERE user_id=?),at=?,deleted=1,body=NULL,writer=NULL WHERE user_id=? AND kind=? AND key=?", u, ms, u, r["kind"], r["key"])
				}
			}
		}
		remain := one(tx, "SELECT 1 FROM library_entities WHERE user_id=? AND media=? AND deleted=0 AND kind IN ('media','source','alias') LIMIT 1", u, m)
		if exists != nil || remain == nil {
			exec(tx, "DELETE FROM library_orphans WHERE user_id=? AND media=?", u, m)
		}
	})
}
