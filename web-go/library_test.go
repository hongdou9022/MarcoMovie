package main

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

type libTestDevice struct{ user, device, token string }

func libTestDeviceFor(s *Server, u, kind string) libTestDevice {
	if u == "" {
		u = id()
		exec(s.DB, "INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,'vip','unused',0)", u, u)
	}
	d, t := id(), token()
	exec(s.DB, "INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,0)", d, u, id(), kind)
	exec(s.DB, "INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked) VALUES(?,?,?,?,1,?,?,?, ?,?,0)", id(), u, d, id(), digest(t), digest(token()), digest(token()), now()+libDay, now()+libDay)
	return libTestDevice{u, d, t}
}
func libTestRequest(t *testing.T, h http.Handler, d libTestDevice, method, path string, b any, ver string) (int, M) {
	t.Helper()
	var body string
	if b != nil {
		body = libJSON(b)
	}
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	if d.token != "" {
		r.Header.Set("Authorization", "Bearer "+d.token)
	}
	if b != nil {
		r.Header.Set("Content-Type", "application/json")
	}
	if ver != "" {
		r.Header.Set("X-Library-Schema", ver)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	var out M
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
		t.Fatalf("invalid response %s: %s", path, w.Body.String())
	}
	return w.Code, out
}
func libTestMedia(m string) M {
	return M{"type": "media.upsert", "baseRevision": 0, "mediaId": m, "title": "Synthetic show", "year": 2026, "mediaType": "series", "season": 1, "externalIds": M{}}
}
func libTestBatch(ver, cursor, seq int64, ops ...M) M {
	a := make([]any, len(ops))
	for i, o := range ops {
		a[i] = o
	}
	return M{"schemaVersion": ver, "cursor": cursor, "deviceSeq": seq, "batchId": id(), "operations": a}
}
func libTestExpect(t *testing.T, code int, out M, want int, reason string) {
	t.Helper()
	if code != want || reason != "" && out["error"] != reason && out["reason"] != reason {
		t.Fatalf("got %d %v; wanted %d %s", code, out, want, reason)
	}
}
func TestLibraryV1TransactionsAndPaging(t *testing.T) {
	s := newTestServer(t)
	d := libTestDeviceFor(s, "", "android_phone")
	other := libTestDeviceFor(s, d.user, "android_tv")
	h := s.handler()
	root := "/api/v2/me/library/"
	req := func(dev libTestDevice, method, path string, b any) (int, M) {
		return libTestRequest(t, h, dev, method, root+path, b, "")
	}
	code, out := req(d, "GET", "state", nil)
	libTestExpect(t, code, out, 200, "")
	if num(out["revision"]) != 0 {
		t.Fatal(out)
	}
	m := id()
	fav := M{"type": "favorite.add", "baseRevision": 0, "mediaId": m}
	batch := libTestBatch(1, 0, 1, libTestMedia(m), fav)
	code, out = req(d, "POST", "sync", batch)
	libTestExpect(t, code, out, 200, "")
	if num(out["revision"]) != 1 || len(libList(out["changes"])) != 2 {
		t.Fatal(out)
	}
	code, out = req(d, "POST", "sync", batch)
	libTestExpect(t, code, out, 200, "")
	if libMap(out["receipt"])["replayed"] != true {
		t.Fatal(out)
	}
	bad := libTestBatch(1, 1, 2, libTestMedia(id()), M{"type": "favorite.remove", "baseRevision": 0, "mediaId": m})
	code, out = req(d, "POST", "sync", bad)
	libTestExpect(t, code, out, 409, "base_mismatch")
	code, out = req(d, "GET", "state", nil)
	libTestExpect(t, code, out, 200, "")
	if num(out["deviceSeq"]) != 1 || num(out["revision"]) != 1 {
		t.Fatal(out)
	}
	code, out = req(d, "GET", "snapshot?limit=1", nil)
	libTestExpect(t, code, out, 200, "")
	page := str(out["nextPage"])
	if page == "" || out["hasMore"] != true {
		t.Fatal(out)
	}
	code, out = req(other, "GET", "snapshot?page="+page, nil)
	libTestExpect(t, code, out, 400, "invalid_page")
	code, out = req(d, "GET", "snapshot?page="+page, nil)
	libTestExpect(t, code, out, 200, "")
	if out["hasMore"] != false || num(out["nextCursor"]) != 1 {
		t.Fatal(out)
	}
	code, out = req(d, "POST", "sync", libTestBatch(1, 1, 2, M{"type": "favorite.remove", "baseRevision": 1, "mediaId": m}))
	libTestExpect(t, code, out, 200, "")
	code, out = req(d, "POST", "sync", libTestBatch(1, 1, 3, fav))
	libTestExpect(t, code, out, 409, "deleted")
	exec(s.DB, "UPDATE devices SET revoked=1 WHERE id=?", d.device)
	code, out = req(d, "GET", "state", nil)
	libTestExpect(t, code, out, 401, "unauthenticated")
}
func TestLibraryV2IdentityAndClear(t *testing.T) {
	s := newTestServer(t)
	d := libTestDeviceFor(s, "", "android_phone")
	s.Env["LIBRARY_IDENTITY_ENABLED"] = "1"
	s.Env["LIBRARY_IDENTITY_ACCOUNTS"] = d.user
	exec(s.DB, "INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES('line','sites','line','line','{}',1,0)")
	h := s.handler()
	root := "/api/v2/me/library/"
	req := func(method, path string, b any) (int, M) { return libTestRequest(t, h, d, method, root+path, b, "2") }
	m, session := id(), id()
	scope := M{"kind": "whole"}
	bind := M{"type": "source.bind", "baseRevision": 0, "mediaId": m, "mediaRevision": 0, "lineId": "line", "vodId": "vod", "editionId": "main", "matchType": "verified", "scope": scope, "mapping": libIdentity(), "evidence": []any{"verified_catalog"}, "ruleVersion": 1}
	history := M{"type": "history.update", "baseRevision": 0, "mediaId": m, "editionId": "main", "episodeId": "s01-e02", "lineId": "line", "sourceOpIndex": 1}
	tick := M{"type": "progress.update", "baseRevision": 0, "mediaId": m, "editionId": "main", "episodeId": "s01-e02", "positionMs": 1000, "durationMs": 2700000, "playSessionId": session, "sessionSeq": 1, "intent": "tick", "sourceOpIndex": 1}
	b := libTestBatch(2, 0, 1, libTestMedia(m), bind, history, tick)
	code, out := req("POST", "sync", b)
	libTestExpect(t, code, out, 200, "")
	if len(libList(out["changes"])) != 4 {
		t.Fatal(out)
	}
	code, out = req("POST", "sync", b)
	libTestExpect(t, code, out, 200, "")
	if libMap(out["receipt"])["replayed"] != true {
		t.Fatal(out)
	}
	code, out = libTestRequest(t, h, d, "GET", root+"state", nil, "1")
	libTestExpect(t, code, out, 409, "schema_upgrade_required")
	code, out = req("GET", "state", nil)
	libTestExpect(t, code, out, 200, "")
	if num(out["accountSchema"]) != 2 || num(out["identityBytes"]) == 0 {
		t.Fatal(out)
	}
	var source string
	for _, r := range libReadRows(s.DB, d.user) {
		if r.Kind == "source" && !r.Deleted {
			source = r.Key
		}
	}
	review := M{"type": "source.review", "baseRevision": 1, "mediaId": m, "sourceId": source, "action": "dispute", "reasonCode": "id_conflict"}
	code, out = req("POST", "sync", libTestBatch(2, 1, 2, review))
	libTestExpect(t, code, out, 200, "")
	tick = libCopy(tick)
	delete(tick, "sourceOpIndex")
	tick["sourceId"] = source
	tick["sourceRevision"] = 2
	tick["baseRevision"] = 1
	tick["sessionSeq"] = 2
	tick["positionMs"] = 2000
	code, out = req("POST", "sync", libTestBatch(2, 2, 3, tick))
	libTestExpect(t, code, out, 409, "source_disputed")
	code, out = req("POST", "sync", libTestBatch(2, 2, 3, M{"type": "progress.clear", "scope": "all", "baseRevision": 2}))
	libTestExpect(t, code, out, 200, "")
	code, out = req("GET", "state", nil)
	libTestExpect(t, code, out, 200, "")
	if num(libMap(out["counts"])["progress"]) != 0 {
		t.Fatal(out)
	}
}

func TestLibraryProgressTakeoverAndConcurrentReplay(t *testing.T) {
	s := newTestServer(t)
	a := libTestDeviceFor(s, "", "android_phone")
	tv := libTestDeviceFor(s, a.user, "android_tv")
	h, root := s.handler(), "/api/v2/me/library/"
	m, sessionA, sessionB := id(), id(), id()
	tick := func(session string, rev, seq, pos int64, intent string) M {
		return M{"type": "progress.update", "baseRevision": rev, "mediaId": m, "editionId": "main", "episodeId": "s01e02",
			"positionMs": pos, "durationMs": 2700000, "playSessionId": session, "sessionSeq": seq, "intent": intent}
	}
	b := libTestBatch(1, 0, 1, libTestMedia(m), tick(sessionA, 0, 1, 1000, "tick"))
	var wg sync.WaitGroup
	type response struct {
		code int
		out  M
	}
	responses := make(chan response, 4)
	for i := 0; i < cap(responses); i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			code, out := libTestRequest(t, h, a, "POST", root+"sync", b, "")
			responses <- response{code, out}
		}()
	}
	wg.Wait()
	close(responses)
	fresh := 0
	for r := range responses {
		libTestExpect(t, r.code, r.out, 200, "")
		if libMap(r.out["receipt"])["replayed"] == false {
			fresh++
		}
	}
	if fresh != 1 {
		t.Fatalf("expected one commit, got %d", fresh)
	}
	code, out := libTestRequest(t, h, tv, "POST", root+"sync", libTestBatch(1, 1, 1, tick(sessionB, 1, 1, 1000, "takeover")), "")
	libTestExpect(t, code, out, 200, "")
	code, out = libTestRequest(t, h, a, "POST", root+"sync", libTestBatch(1, 2, 2, tick(sessionA, 1, 2, 2000, "tick")), "")
	libTestExpect(t, code, out, 409, "stale_session")
	code, out = libTestRequest(t, h, tv, "POST", root+"sync", libTestBatch(1, 2, 2, tick(sessionB, 2, 2, 500, "seek")), "")
	libTestExpect(t, code, out, 200, "")
	code, out = libTestRequest(t, h, tv, "POST", root+"sync", libTestBatch(1, 3, 3, tick(sessionB, 2, 3, 1500, "tick")), "")
	libTestExpect(t, code, out, 409, "intent_changed")
	code, out = libTestRequest(t, h, tv, "POST", root+"sync", libTestBatch(1, 3, 3, tick(sessionB, 3, 3, 100, "tick")), "")
	libTestExpect(t, code, out, 409, "position_regressed")
}

func TestLibraryV2SplitAndDateScope(t *testing.T) {
	s := newTestServer(t)
	d := libTestDeviceFor(s, "", "android_phone")
	s.Env["LIBRARY_IDENTITY_ENABLED"] = "1"
	s.Env["LIBRARY_IDENTITY_ACCOUNTS"] = d.user
	exec(s.DB, "INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES('line','sites','line','line','{}',1,0)")
	h, root := s.handler(), "/api/v2/me/library/"
	send := func(b M) (int, M) { return libTestRequest(t, h, d, "POST", root+"sync", b, "2") }
	a, b := id(), id()
	bind := M{"type": "source.bind", "baseRevision": 0, "mediaId": a, "mediaRevision": 0, "lineId": "line", "vodId": "vod",
		"editionId": "main", "matchType": "confirmed", "scope": libWhole(), "mapping": libIdentity(), "evidence": []any{"manual"}, "ruleVersion": 1}
	code, out := send(libTestBatch(2, 0, 1, libTestMedia(a), bind, M{"type": "favorite.add", "mediaId": a, "baseRevision": 0}))
	libTestExpect(t, code, out, 200, "")
	var source string
	for _, r := range libReadRows(s.DB, d.user) {
		if r.Kind == "source" {
			source = r.Key
		}
	}
	code, out = send(libTestBatch(2, 1, 2, libTestMedia(b), M{"type": "favorite.add", "mediaId": b, "baseRevision": 0}))
	libTestExpect(t, code, out, 200, "")
	parts := []any{
		M{"mediaId": a, "mediaRevision": 1, "scope": M{"kind": "date", "from": "20260101", "to": "20260630"}, "mapping": libIdentity(), "matchType": "confirmed", "evidence": []any{"manual"}},
		M{"mediaId": b, "mediaRevision": 2, "scope": M{"kind": "date", "from": "20260701", "to": "20261231"}, "mapping": M{"formatVersion": 1, "mode": "identity", "segments": []any{}, "exceptions": []any{M{"from": "20260701-a", "to": "special"}}}, "matchType": "confirmed", "evidence": []any{"manual"}},
	}
	split := M{"type": "source.split", "mediaId": a, "sourceId": source, "baseRevision": 1, "parts": parts}
	code, out = send(libTestBatch(2, 2, 3, split))
	libTestExpect(t, code, out, 200, "")
	var second string
	for _, r := range libReadRows(s.DB, d.user) {
		if r.Kind == "source" && r.Media == b && !r.Deleted {
			second = r.Key
		}
	}
	if second == "" {
		t.Fatal("split missing second source")
	}
	tick := M{"type": "progress.update", "baseRevision": 0, "mediaId": b, "editionId": "main", "episodeId": "d20260702-b", "positionMs": 1000,
		"durationMs": 2700000, "playSessionId": id(), "sessionSeq": 1, "intent": "tick", "sourceId": second, "sourceRevision": 3}
	code, out = send(libTestBatch(2, 3, 4, tick))
	libTestExpect(t, code, out, 200, "")
	tick = libCopy(tick)
	tick["episodeId"] = "d20260630"
	tick["playSessionId"] = id()
	code, out = send(libTestBatch(2, 4, 5, tick))
	libTestExpect(t, code, out, 409, "mapping_conflict")
}

func TestLibraryLegacy0007AndIdentityRollout(t *testing.T) {
	db, err := sql.Open("sqlite", ":memory:")
	if err != nil {
		t.Fatal(err)
	}
	db.SetMaxOpenConns(1)
	defer db.Close()
	files, err := filepath.Glob("../web/migrations/[0-9][0-9][0-9][0-9]_*.sql")
	if err != nil {
		t.Fatal(err)
	}
	migrate := func(i int) {
		t.Helper()
		b, e := os.ReadFile(files[i])
		if e != nil {
			t.Fatal(e)
		}
		exec(db, string(b))
	}
	if len(files) < 8 {
		t.Fatal("missing migrations")
	}
	for i := 0; i < 7; i++ {
		migrate(i)
	}
	s := &Server{DB: db, Env: map[string]string{"LIBRARY_SYNC_ENABLED": "1", "LIBRARY_PAGE_SECRET": token(), "LIBRARY_IDENTITY_ENABLED": "1"}}
	d := libTestDeviceFor(s, "", "android_phone")
	other := libTestDeviceFor(s, "", "android_tv")
	s.Env["LIBRARY_IDENTITY_ACCOUNTS"] = d.user
	h := s.handler()
	root := "/api/v2/me/library/"
	request := func(dev libTestDevice, method, path string, body any, ver string) (int, M) {
		return libTestRequest(t, h, dev, method, path, body, ver)
	}
	code, out := request(d, "GET", "/api/v2/me/capabilities", nil, "")
	libTestExpect(t, code, out, 200, "")
	if libMap(out["libraryIdentity"])["enabled"] != false {
		t.Fatal(out)
	}
	m := id()
	b := libTestBatch(1, 0, 1, libTestMedia(m), M{"type": "favorite.add", "baseRevision": 0, "mediaId": m})
	code, out = request(d, "POST", root+"sync", b, "")
	libTestExpect(t, code, out, 200, "")
	code, out = request(d, "GET", root+"state", nil, "2")
	libTestExpect(t, code, out, 503, "library_identity_unavailable")
	migrate(7)
	code, out = request(d, "GET", root+"state", nil, "2")
	libTestExpect(t, code, out, 200, "")
	if num(out["accountSchema"]) != 1 {
		t.Fatal("read promoted account", out)
	}
	promote := libTestBatch(2, 1, 2, M{"type": "favorite.remove", "baseRevision": 1, "mediaId": m})
	code, out = request(d, "POST", root+"sync", promote, "2")
	libTestExpect(t, code, out, 200, "")
	s.Env["LIBRARY_IDENTITY_ENABLED"] = "paused"
	s.Env["LIBRARY_IDENTITY_ACCOUNTS"] = ""
	code, out = request(d, "GET", root+"snapshot", nil, "2")
	libTestExpect(t, code, out, 200, "")
	code, out = request(d, "GET", root+"state", nil, "1")
	libTestExpect(t, code, out, 409, "schema_upgrade_required")
	code, out = request(other, "GET", root+"state", nil, "2")
	libTestExpect(t, code, out, 503, "library_identity_unavailable")
	code, out = request(other, "GET", root+"state", nil, "1")
	libTestExpect(t, code, out, 200, "")
	pending := libTestBatch(2, 2, 3, M{"type": "favorite.add", "baseRevision": 2, "mediaId": m})
	code, out = request(d, "POST", root+"sync", pending, "2")
	libTestExpect(t, code, out, 503, "library_identity_paused")
	code, out = request(d, "GET", root+"state", nil, "2")
	libTestExpect(t, code, out, 200, "")
	if num(out["deviceSeq"]) != 2 {
		t.Fatal("paused write consumed sequence", out)
	}
	s.Env["LIBRARY_IDENTITY_ENABLED"] = "0"
	code, out = request(d, "POST", root+"sync", promote, "2")
	libTestExpect(t, code, out, 200, "")
	if libMap(out["receipt"])["replayed"] != true {
		t.Fatal(out)
	}
	code, out = request(d, "POST", root+"sync", pending, "2")
	libTestExpect(t, code, out, 200, "")
}

func TestLibraryProgressQuotaEvictionAndWorkingSet(t *testing.T) {
	s := newTestServer(t)
	d := libTestDeviceFor(s, "", "android_phone")
	m, sessionID := id(), id()
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, "INSERT INTO library_state(user_id,revision,progress) VALUES(?,1,5000)", d.user)
		media := M{"mediaId": m, "title": "Seed", "year": nil, "mediaType": "series", "season": nil, "externalIds": M{}}
		exec(tx, "INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body) VALUES(?,'media',?,?,?,1,0,0,?)",
			d.user, m, m, m, libJSON(media))
		seed := make([]M, 5000)
		for i := range seed {
			key, episode := id(), fmt.Sprintf("e%d", i)
			body := M{"progressId": key, "mediaId": m, "editionId": "main", "episodeId": episode, "positionMs": 1000,
				"durationMs": 2700000, "completed": true, "playSessionId": sessionID, "sessionSeq": 1, "intentRevision": 1}
			seed[i] = M{"key": key, "natural": libTuple(m, "main", episode), "body": body, "at": i}
		}
		exec(tx, `INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer)
			SELECT ?,'progress',json_extract(value,'$.key'),?,json_extract(value,'$.natural'),1,json_extract(value,'$.at'),0,json_extract(value,'$.body'),? FROM json_each(?)`,
			d.user, m, d.device, libJSON(seed))
	})
	tick := M{"type": "progress.update", "baseRevision": 0, "mediaId": m, "editionId": "main", "episodeId": "bonus", "positionMs": 1000,
		"durationMs": 2700000, "playSessionId": id(), "sessionSeq": 1, "intent": "tick"}
	b := libTestBatch(1, 1, 1, tick)
	selected := libPlanRows(s.DB, d.user, b, libGetState(s.DB, d.user))
	if len(selected) > 50 {
		t.Fatalf("unexpected full-account read: %d", len(selected))
	}
	code, out := libTestRequest(t, s.handler(), d, "POST", "/api/v2/me/library/sync", b, "")
	libTestExpect(t, code, out, 200, "")
	deleted := 0
	for _, v := range libList(out["changes"]) {
		r := libMap(v)
		if r["kind"] == "progress" && r["deleted"] == true {
			deleted++
		}
	}
	if deleted != 1 {
		t.Fatal("expected one eviction", out)
	}
	if num(one(s.DB, "SELECT progress FROM library_state WHERE user_id=?", d.user)["progress"]) != 5000 {
		t.Fatal("progress count changed")
	}
}
