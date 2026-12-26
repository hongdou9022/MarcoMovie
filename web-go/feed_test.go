package main

import (
	"database/sql"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
)

type feedTestTransport func(*http.Request) (*http.Response, error)

func (f feedTestTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func feedTestResponse(status int, body string, h http.Header) *http.Response {
	return &http.Response{StatusCode: status, Header: h, Body: io.NopCloser(strings.NewReader(body))}
}
func TestFeedDocumentAndURL(t *testing.T) {
	if feedValidURL("file:///etc/passwd") {
		t.Fatal("accepted a local file URL")
	}
	for _, host := range []string{"example.invalid:8443", "2130706433", "[::1]:8000", "仓库.example.invalid"} {
		s := "https://" + host + "/测试"
		if !feedValidURL(s) {
			t.Errorf("invalid URL %s", s)
		}
	}
	for _, host := range []string{"localhost", "service.internal", "user:pass@example.invalid", "example.invalid:65536", "example.invalid/#frag"} {
		s := "https://" + host + "/"
		if feedValidURL(s) {
			t.Errorf("accepted URL %s", s)
		}
	}
	for _, s := range []string{"127.0.0.1", "10.0.0.1", "169.254.169.254", "::1", "fc00::1", "100.64.0.1", "2001:db8::1"} {
		if feedPublicIP(net.ParseIP(s)) {
			t.Errorf("accepted address %s", s)
		}
	}
	if !feedPublicIP(net.ParseIP("8.8.8.8")) {
		t.Fatal("public address rejected")
	}
	doc, e := feedDocument("\ufeff// top\n{\"sites\":[{\"name\":\"A // /*,}\",\"api\":\"https://example.invalid/a\",},],}")
	if e != nil || len(doc["sites"].([]any)) != 1 {
		t.Fatal(doc, e)
	}
	for _, s := range []string{"<html>{\"sites\":[]}</html>", "{\"sites\":[,]}", "{\"sites\":[],,\"urls\":[]}", "{\"sites\":[ /*", "{}", "{\"sites\":\"bad\"}"} {
		if _, e := feedDocument(s); e == nil {
			t.Errorf("accepted %s", s)
		}
	}
	if feedNorm("４Ｋ") != "4k" {
		t.Fatal("NFKC mismatch")
	}
	pins := []string{"综合，直播", "电影、4K", "mixed,name", "live\\list"}
	if got := feedPinNames(feedPinText(pins)); strings.Join(got, "|") != strings.Join(pins, "|") {
		t.Fatal(got)
	}
}
func TestFeedCollectAndReconcile(t *testing.T) {
	s := newTestServer(t)
	body := "{\"sites\":[{\"key\":\"a\",\"name\":\"电影４Ｋ\",\"type\":1,\"api\":\"https://media.example.invalid/a\"},{\"key\":\"b\",\"name\":\"禁用\",\"type\":1,\"api\":\"https://media.example.invalid/b\"},{\"key\":\"private\",\"name\":\"Private\",\"type\":1,\"api\":\"https://media.example.invalid/p\",\"header\":{\"Authorization\":\"secret\"}}],\"lives\":[{\"name\":\"新闻\",\"url\":\"https://media.example.invalid/live.m3u\"}]}"
	hits, cached := 0, 0
	s.FeedTransport = feedTestTransport(func(r *http.Request) (*http.Response, error) {
		hits++
		if r.Header.Get("If-None-Match") == "\"v1\"" {
			cached++
			return feedTestResponse(304, "", http.Header{"Etag": []string{"\"v1\""}}), nil
		}
		return feedTestResponse(200, body, http.Header{"Etag": []string{"\"v1\""}}), nil
	})
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES(?,?,?,?,?)", "f", "Feed", feedSeal(s, "https://feeds.example.invalid/config"), "4k", "禁")
	})
	var rid string
	transaction(s.DB, func(tx *sql.Tx) { rid = feedEnqueue(tx, "f", "manual", nil) })
	s.runFetch(rid)
	first := one(s.DB, "SELECT id FROM lines WHERE feed_id=? AND identity=?", "f", "root|key:a")
	if first == nil {
		t.Fatal("missing selected VOD")
	}
	if num(one(s.DB, "SELECT count(*) AS n FROM lines WHERE feed_id='f'")["n"]) != 2 {
		t.Fatal("unexpected catalog")
	}
	transaction(s.DB, func(tx *sql.Tx) { rid = feedEnqueue(tx, "f", "manual", nil) })
	s.runFetch(rid)
	if hits < 2 || cached < 1 {
		t.Fatal("conditional replay not used", hits, cached)
	}
	if one(s.DB, "SELECT id FROM lines WHERE feed_id=? AND identity=?", "f", "root|key:a")["id"] != first["id"] {
		t.Fatal("line identity changed")
	}
	run := one(s.DB, "SELECT status,counts FROM runs WHERE id=?", rid)
	if run["status"] != "success" {
		t.Fatal(run)
	}
}
func TestBackupRoundTrip(t *testing.T) {
	a, b := newTestServer(t), newTestServer(t)
	exec(a.DB, "INSERT INTO tags(id,name,normalized) VALUES('t','电影','电影')")
	exec(a.DB, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES(?,?,?,?,?)", "f", "Source", feedSeal(a, "https://feeds.example.invalid/config"), "", "")
	exec(a.DB, "INSERT INTO feed_tags VALUES('f','t')")
	exec(a.DB, "INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal) VALUES('l','subscription_lines','f','root|key:a','A',?,1,0)", "{\"name\":\"A\",\"type\":1,\"api\":\"https://media.example.invalid/a\"}")
	var data M
	transaction(a.DB, func(tx *sql.Tx) { data, _ = backupSnapshot(a, tx) })
	data["format"] = "cloudtv.catalog"
	data["version"] = 1
	data["exportedAt"] = "2026-12-26T00:00:00Z"
	validated := backupValidate(parse(stringify(data)).(M))
	transaction(b.DB, func(tx *sql.Tx) {
		current, _ := backupSnapshot(b, tx)
		p := backupPlan(current, validated, "merge")
		backupWrite(b, tx, "tester", p["changes"].(M))
	})
	if one(b.DB, "SELECT id FROM lines WHERE id='l'") == nil || one(b.DB, "SELECT tag_id FROM feed_tags WHERE feed_id='f'") == nil {
		t.Fatal("backup not restored")
	}
	if feedOpen(b, str(one(b.DB, "SELECT url_cipher FROM feeds WHERE id='f'")["url_cipher"])) != "https://feeds.example.invalid/config" {
		t.Fatal("ciphertext mismatch")
	}
}

func TestFeedPrivateNetworkAndStaleRun(t *testing.T) {
	s := newTestServer(t)
	if _, err := feedCollect(s, "http://127.0.0.1:12345/feed", feedRules(nil, nil), false); err == nil || err.Error() != "unapproved_feed" {
		t.Fatal("private network was not rejected", err)
	}
	exec(s.DB, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist) VALUES(?,?,?,?,?)", "f", "Source", feedSeal(s, "https://feeds.example.invalid/config"), "", "")
	exec(s.DB, "INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled) VALUES('l','subscription_lines','f','root|key:a','A','{}',1)")
	var rid string
	transaction(s.DB, func(tx *sql.Tx) { rid = feedEnqueue(tx, "f", "manual", nil) })
	s.FeedTransport = feedTestTransport(func(r *http.Request) (*http.Response, error) {
		exec(s.DB, "UPDATE feeds SET revision=revision+1 WHERE id='f'")
		return feedTestResponse(200, `{"sites":[]}`, http.Header{}), nil
	})
	s.runFetch(rid)
	if r := one(s.DB, "SELECT status FROM runs WHERE id=?", rid); r["status"] != "stale" {
		t.Fatal("outdated run not rejected", r)
	}
	if one(s.DB, "SELECT id FROM lines WHERE id='l'") == nil {
		t.Fatal("outdated run removed a line")
	}
}
