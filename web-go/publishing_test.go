package main

import (
	"database/sql"
	"net/http"
	"strings"
	"testing"
)

func TestPublishCoalescingAndRecovery(t *testing.T) {
	s, h := accountTestSetup(t)
	login := accountTestCall(h, "POST", "/api/v2/auth/login", M{"username": "owner", "password": "password123"}, map[string]string{"Origin": "https://cloudtv.test"})
	data := accountExpect(t, login, 200)
	headers := map[string]string{"Origin": "https://cloudtv.test", "X-CSRF-Token": str(data["csrf"])}
	api := func(method, path string, body any, status int) M {
		return accountExpect(t, accountTestCall(h, method, "/api/v2/"+path, body, headers, login.cookies...), status)
	}
	const config = "me/subscription/config"
	const sites = "admin/sites"
	create := func(name string) string {
		return str(api("POST", sites, M{"site": M{"name": name, "type": 1, "api": "https://media.example.invalid/" + name}}, 200)["id"])
	}
	first := create("测试一")
	create("测试二")
	s.publishDue()
	api("GET", config, nil, 503)
	exec(s.DB, "UPDATE targets SET due_at=0")
	s.publishDue()
	if num(one(s.DB, "SELECT revision FROM snapshots")["revision"]) != 2 || len(rows(s.DB, "SELECT * FROM snapshots")) != 1 {
		t.Fatal("did not coalesce publication jobs")
	}
	initial := api("GET", config, nil, 200)
	if len(initial["sites"].([]any)) != 2 {
		t.Fatal("missing site")
	}
	exec(s.DB, "UPDATE catalog_chunks SET body='damaged'")
	if stringify(api("GET", config, nil, 200)) != stringify(initial) {
		t.Fatal("snapshot recovery changed the response")
	}
	api("DELETE", sites+"/"+first, nil, 200)
	api("GET", config, nil, 503)
	api("POST", "me/subscription/generate", M{}, 200)
	if len(api("GET", config, nil, 200)["sites"].([]any)) != 1 {
		t.Fatal("removed site still published")
	}
	create("测试三")
	api("POST", "me/subscription/generate", M{}, 200)
	create("测试四")
	s.cleanup(now() + 2*dayMS)
	kept := rows(s.DB, "SELECT revision FROM snapshots ORDER BY revision")
	if len(kept) != 2 || num(kept[0]["revision"]) != 3 || num(kept[1]["revision"]) != 4 {
		t.Fatalf("bad retention: %v", kept)
	}
}

func TestChunkReplacement(t *testing.T) {
	db := newTestServer(t).DB
	value := strings.Repeat("📺测试", 90000)
	putObject(db, "large", value)
	if getObject(db, "large") != value {
		t.Fatal("split corrupted Unicode")
	}
	exec(db, "DELETE FROM catalog_chunks WHERE part=1")
	if getObject(db, "large") != "" {
		t.Fatal("accepted incomplete object")
	}
	putObject(db, "large", "short")
	if getObject(db, "large") != "short" {
		t.Fatal("stale chunks remained")
	}
}

func TestFetchQueueRetriesAndDailyDedup(t *testing.T) {
	s := newTestServer(t)
	s.FeedTransport = feedTestTransport(func(*http.Request) (*http.Response, error) { return feedTestResponse(500, "", http.Header{}), nil })
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES('f','test',?,'','')", feedSeal(s, "https://example.invalid/feed"))
	})
	s.daily(0)
	s.daily(0)
	if len(rows(s.DB, "SELECT id FROM runs")) != 1 {
		t.Fatal("duplicate daily run")
	}
	for i := 0; i < 4; i++ {
		exec(s.DB, "UPDATE outbox SET due_at=0")
		if !s.fetchNext() || s.fetchNext() {
			t.Fatal("retry was lost or backoff ignored")
		}
	}
	r := one(s.DB, "SELECT status,attempts FROM runs")
	if r["status"] != "dead" || num(r["attempts"]) != 4 {
		t.Fatalf("unexpected terminal state: %v", r)
	}
}
