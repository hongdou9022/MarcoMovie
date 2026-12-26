package main

import (
	"database/sql"
	"net/http"
	"reflect"
	"strings"
	"testing"
)

func TestRecycleRoutesAndRelations(t *testing.T) {
	s, h := accountTestSetup(t)
	login := accountTestCall(h, "POST", "/api/v2/auth/login", M{"username": "owner", "password": "password123"}, map[string]string{"Origin": "https://cloudtv.test"})
	data := accountExpect(t, login, 200)
	headers := map[string]string{"Origin": "https://cloudtv.test", "X-CSRF-Token": str(data["csrf"])}
	api := func(method, path string, body any, status int) M {
		return accountExpect(t, accountTestCall(h, method, "/api/v2/"+path, body, headers, login.cookies...), status)
	}
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/admin/recycle-bin", nil, nil), 401)
	api("POST", "admin/users", M{"username": "viewer", "password": "password123", "role": "vip"}, 201)
	vip := accountTestLogin(t, h, "viewer", "android_phone", "phone")
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/admin/recycle-bin", nil, accountBearer(str(vip["accessToken"]))), 403)
	key := str(api("POST", "admin/custom-lines", M{"site": M{"name": "归档项", "type": 1, "api": "https://media.example.invalid/a"}, "enabled": false, "ordinal": float64(23)}, 200)["id"])
	exec(s.DB, "INSERT INTO tags VALUES('tag','组','组')")
	exec(s.DB, "INSERT INTO line_tags VALUES(?,'tag')", key)
	exec(s.DB, "INSERT INTO line_flags SELECT id,?,1 FROM users WHERE username='viewer'", key)
	exec(s.DB, "UPDATE lines SET remark='内部备注' WHERE id=?", key)
	api("DELETE", "admin/custom-lines/"+key, nil, 200)
	bin := api("GET", "admin/recycle-bin", nil, 200)["items"].([]any)
	if len(bin) != 1 {
		t.Fatalf("missing archived item: %v", bin)
	}
	r := bin[0].(M)
	if r["id"] != key || r["enabled"] != false || num(r["ordinal"]) != 23 || r["remark"] != "内部备注" || !reflect.DeepEqual(r["tags"], []any{"组"}) {
		t.Fatalf("lost metadata: %v", r)
	}
	for _, field := range []string{"payload", "api", "url", "identity"} {
		if has(r, field) {
			t.Fatal("listing disclosed playback field", field)
		}
	}
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/admin/recycle-bin/"+key+"/restore", M{}, map[string]string{"Origin": "https://cloudtv.test"}, login.cookies...), 403)
	api("POST", "admin/recycle-bin/"+key+"/restore?removedAt=0", M{}, 409)
	api("POST", "admin/recycle-bin/"+key+"/restore", M{"asCustom": "true"}, 400)
	api("POST", "admin/recycle-bin/"+key+"/restore", M{}, 200)
	if one(s.DB, "SELECT 1 FROM recycled_lines WHERE id=?", key) != nil || one(s.DB, "SELECT 1 FROM line_tags WHERE line_id=?", key) == nil || one(s.DB, "SELECT 1 FROM line_flags WHERE line_id=? AND enabled=1", key) == nil {
		t.Fatal("relations were not restored atomically")
	}
	api("DELETE", "admin/custom-lines/"+key, nil, 200)
	api("DELETE", "admin/recycle-bin/"+key+"?removedAt=0", nil, 409)
	api("DELETE", "admin/recycle-bin/"+key, nil, 200)
	api("POST", "admin/recycle-bin/"+key+"/restore", M{}, 404)
	if one(s.DB, "SELECT 1 FROM recycled_flags WHERE line_id=?", key) != nil {
		t.Fatal("purge retained private relations")
	}
}

func TestCollectedRecycleReturn(t *testing.T) {
	s := newTestServer(t)
	exec(s.DB, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES('feed','源',?,'','')", feedSeal(s, "https://feed.example.invalid/config"))
	config := `{"sites":[{"key":"a","name":"旧名","type":1,"api":"https://media.example.invalid/a"}]}`
	s.FeedTransport = feedTestTransport(func(*http.Request) (*http.Response, error) { return feedTestResponse(200, config, http.Header{}), nil })
	refresh := func() {
		var rid string
		transaction(s.DB, func(tx *sql.Tx) { rid = feedEnqueue(tx, "feed", "manual", nil) })
		s.runFetch(rid)
	}
	refresh()
	key := str(one(s.DB, "SELECT id FROM lines")["id"])
	exec(s.DB, "UPDATE lines SET enabled=0,priority_override=23,remark='备注' WHERE id=?", key)
	config = `{"sites":[]}`
	refresh()
	if one(s.DB, "SELECT 1 FROM lines WHERE id=?", key) != nil || one(s.DB, "SELECT 1 FROM recycled_lines WHERE id=?", key) == nil {
		t.Fatal("missing source removal archive")
	}
	config = `{"sites":[{"key":"a","name":"新名","type":1,"api":"https://media.example.invalid/a"}]}`
	refresh()
	r := one(s.DB, "SELECT id,name,enabled,priority_override,remark FROM lines")
	if r["id"] != key || r["name"] != "新名" || num(r["enabled"]) != 0 || num(r["priority_override"]) != 23 || r["remark"] != "备注" {
		t.Fatalf("source return lost identity or choices: %v", r)
	}
	if one(s.DB, "SELECT 1 FROM recycled_lines WHERE id=?", key) != nil {
		t.Fatal("source return retained archive")
	}
}

func TestPlaybackDedupAndPersonalFallback(t *testing.T) {
	s := newTestServer(t)
	base := M{"name": "显示名", "type": 1, "api": "https://MEDIA.example.invalid:443/api", "ext": M{"b": []any{1, 2}, "a": "x"}, "jar": "https://example.invalid/default.jar"}
	alias := parse(stringify(base)).(M)
	alias["name"] = "别名"
	alias["jar"] = "https://example.invalid/other.jar"
	if playbackKey(base) != playbackKey(alias) {
		t.Fatal("display alias or unused CMS jar prevented deduplication")
	}
	for _, change := range []M{{"ext": M{"a": "different", "b": []any{1, 2}}}, {"playerType": 1}, {"type": 4}} {
		p := parse(stringify(base)).(M)
		for k, v := range change {
			p[k] = v
		}
		if playbackKey(base) == playbackKey(p) {
			t.Fatal("merged distinct playback settings", change)
		}
	}
	for i, key := range []string{"a", "b"} {
		exec(s.DB, "INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,'custom_lines',?,'别名',?,1,?)", key, key, stringify(base), i)
	}
	if got := parse(snapshotBody(s.DB, "")).(M)["sites"].([]any); len(got) != 1 || got[0].(M)["key"] != "ct_a" || !reflect.DeepEqual(got[0].(M)["ctAlternates"], []any{"ct_b"}) {
		t.Fatalf("incorrect snapshot dedup or alternates: %v", got)
	}
	exec(s.DB, "INSERT INTO users(id,username,password_hash,role,created_at) VALUES('viewer','viewer','fixture','vip',0)")
	exec(s.DB, "INSERT INTO line_flags VALUES('viewer','a',0)")
	got := parse(snapshotBody(s.DB, "viewer")).(M)["sites"].([]any)
	if len(got) != 1 || got[0].(M)["key"] != "ct_b" {
		t.Fatalf("personal switch was ignored by winner selection: %v", got)
	}
}

func TestNestedFeedSelection(t *testing.T) {
	s := newTestServer(t)
	secondPath, api := "child", "a"
	s.FeedTransport = feedTestTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Path == "/config" {
			return feedTestResponse(200, `{"urls":[{"url":"child?list=a"},{"url":"`+secondPath+`?list=b"}]}`, http.Header{}), nil
		}
		name, endpoint := req.URL.Query().Get("list"), "a"
		if name == "b" {
			endpoint = api
		}
		body := `{"sites":[{"name":"` + name + `","key":"one","type":1,"api":"https://media.example.invalid/` + endpoint + `"}],
 "lives":[{"name":"` + name + `","url":"https://media.example.invalid/live.m3u"}]}`
		return feedTestResponse(200, body, http.Header{}), nil
	})
	collect := func() (*feedResult, error) {
		return feedCollect(s, "https://feed.example.invalid/config", feedRules(nil, nil), false)
	}
	r, err := collect()
	if err != nil || len(r.Kept) != 2 || r.Vod.Counts["duplicate"] != 1 || r.Live.Counts["duplicate"] != 1 || r.Kept[0].Site["name"] != "a" {
		t.Fatalf("nested aliases were not deduplicated: %+v %v", r, err)
	}
	api = "b"
	if r, err = collect(); r != nil || err == nil || err.Error() != "duplicate_or_large" || feedFailure(err) != "feed_limits" {
		t.Fatalf("conflicting persistent identity: %+v %v", r, err)
	}
	secondPath = "other"
	if r, err = collect(); err != nil || len(r.Kept) != 3 || r.Kept[0].Identity == r.Kept[2].Identity {
		t.Fatalf("distinct child paths lost: %+v %v", r, err)
	}
}

func TestBackupCannotReassignRecycledFlags(t *testing.T) {
	s, h := accountTestSetup(t)
	login, headers := accountTestWeb(t, h, "owner")
	api := func(method, path string, body any, status int) M {
		t.Helper()
		return accountExpect(t, accountTestCall(h, method, "/api/v2/admin/backup"+path, body, headers, login.cookies...), status)
	}
	exec(s.DB, "INSERT INTO users(id,username,password_hash,role,created_at) VALUES('viewer','viewer','fixture','vip',0)")
	exec(s.DB, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES('feed','源',?,'','')", feedSeal(s, "https://feed.example.invalid/config"))
	exec(s.DB, `INSERT INTO lines(id,kind,feed_id,identity,name,payload)
 VALUES('line','subscription_lines','feed','root|key:a','原项','{"name":"原项","type":1,"api":"https://media.example.invalid/a"}')`)
	exec(s.DB, "INSERT INTO line_flags VALUES('viewer','line',0)")
	original := api("GET", "", nil, 200)
	transaction(s.DB, func(tx *sql.Tx) {
		archiveLines(tx, "id='line'")
		exec(tx, "DELETE FROM lines WHERE id='line'")
	})
	restore := func(backup M, status int) M {
		t.Helper()
		body := M{"mode": "merge", "backup": backup}
		body["confirm"] = api("POST", "/import", body, 200)["token"]
		return api("POST", "/import", body, status)
	}
	for field, value := range map[string]string{"identity": "root|key:b", "id": "other"} {
		copy := parse(stringify(original)).(M)
		copy["lines"].([]any)[0].(M)[field] = value
		copy["tags"] = []M{{"id": "newtag", "name": "newtag"}}
		if got := restore(copy, 409); got["error"] != "backup_changed" {
			t.Fatalf("wrong conflict for %s: %v", field, got)
		}
		if one(s.DB, "SELECT 1 FROM lines") != nil || one(s.DB, "SELECT 1 FROM tags WHERE id='newtag'") != nil ||
			one(s.DB, "SELECT 1 FROM recycled_flags WHERE line_id='line' AND user_id='viewer' AND enabled=0") == nil {
			t.Fatal("conflicting backup changed archived preferences or partially committed")
		}
	}
	restore(original, 200)
	if one(s.DB, "SELECT 1 FROM recycled_lines") != nil || one(s.DB, "SELECT 1 FROM line_flags WHERE line_id='line' AND user_id='viewer' AND enabled=0") == nil {
		t.Fatal("matching backup did not restore the original member switch")
	}
}

func TestFeedPlaybackDedupAfterFilter(t *testing.T) {
	s := newTestServer(t)
	config := `{"sites":[{"key":"blocked","name":"过滤","type":1,"api":"https://media.example.invalid/a"},{"key":"a","name":"保留","type":1,"api":"https://media.example.invalid/a"},{"key":"alias","name":"别名","type":1,"api":"https://media.example.invalid/a"}],"lives":[{"name":"甲","url":"https://media.example.invalid/a.m3u"},{"name":"乙","url":"https://media.example.invalid/a.m3u"}]}`
	s.FeedTransport = feedTestTransport(func(*http.Request) (*http.Response, error) { return feedTestResponse(200, config, http.Header{}), nil })
	r, err := feedCollect(s, "https://feed.example.invalid/config", feedRules(M{"denylist": "过滤"}, nil), false)
	if err != nil || len(r.Kept) != 2 || r.Kept[0].Site["name"] != "保留" || r.Counts["duplicate"] != 2 {
		t.Fatalf("wrong filtered selection: %+v %v", r, err)
	}
	config = strings.Replace(config, `"key":"alias"`, `"key":"a"`, 1)
	config = strings.Replace(config, `"name":"别名","type":1`, `"name":"别名","type":4`, 1)
	if _, err = feedCollect(s, "https://feed.example.invalid/config", feedRules(nil, nil), false); err == nil || err.Error() != "duplicate_key" {
		t.Fatal("conflicting explicit identity accepted", err)
	}
}
