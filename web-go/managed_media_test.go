package main

import (
	"database/sql"
	"net/http"
	"strings"
	"testing"
)

func TestNestedMediaLists(t *testing.T) {
	doc, err := feedDocument(`{"lives":[],"logo":"./top","video":{"logo":"./other","lives":["./dual"]}}`)
	if err != nil || len(doc["lives"].([]any)) != 0 || doc["logo"] != "./top" {
		t.Fatal("explicit live list must override video.lives", err)
	}
	doc, err = feedDocument(`{"epg":"./guide","video":{"logo":"./img","lives":["./dual"]}}`)
	if err != nil || len(doc["lives"].([]any)) != 1 || doc["logo"] != "./img" || doc["epg"] != "./guide" {
		t.Fatal("nested live-only feed lost its defaults", err)
	}
	for _, input := range []string{`{"video":{"lives":[],"sites":"bad"}}`, `{"video":{"sites":[],"lives":"bad"}}`} {
		if _, err := feedDocument(input); err == nil {
			t.Fatal("malformed nested lists must not reconcile as an empty feed")
		}
	}
	if feedIsLive(M{"url": 1}) || feedIsLive(M{"url": "playlist", "api": "vod"}) {
		t.Fatal("a legacy live payload requires a string URL and no API")
	}
}

func TestManagedMediaTypes(t *testing.T) {
	s, h := accountTestSetup(t)
	viewer := accountTestAddMember(t, h, "viewer", "android_tv", "qa")
	login, headers := accountTestWeb(t, h, "owner")
	admin := func(method, path string, body any, status int) M {
		t.Helper()
		return accountExpect(t, accountTestCall(h, method, "/api/v2/"+path, body, headers, login.cookies...), status)
	}
	const base = "https://feed.example.invalid/"
	replays := 0
	s.FeedTransport = feedTestTransport(func(r *http.Request) (*http.Response, error) {
		switch r.URL.String() {
		case base + "directory":
			return feedTestResponse(200, `{"urls":[{"url":"./folder/child"}]}`, http.Header{}), nil
		case base + "folder/child":
			if r.Header.Get("If-None-Match") == `"nested-v1"` {
				replays++
				return feedTestResponse(304, "", http.Header{}), nil
			}
			return feedTestResponse(200, `{"video":{"logo":"./logo",
				"sites":[{"key":"same","name":"同名","type":0,"api":"./dual"}],
				"lives":[{"key":"same","name":"同名","type":0,"url":"./dual"}]}}`,
				http.Header{"Etag": []string{`"nested-v1"`}}), nil
		default:
			t.Fatal("unexpected feed request")
			return nil, nil
		}
	})
	exec(s.DB, "INSERT INTO feeds(id,name,url_cipher,allowlist,denylist,live_denylist) VALUES('f','源',?,'','同名','同名')", feedSeal(s, base+"directory"))
	pin := func(vod, live string) []M {
		t.Helper()
		var rid string
		transaction(s.DB, func(tx *sql.Tx) {
			exec(tx, "UPDATE feeds SET include_list=?,live_include_list=?,revision=revision+1 WHERE id='f'", vod, live)
			rid = feedEnqueue(tx, "f", "manual", nil)
		})
		s.runFetch(rid)
		return rows(s.DB, "SELECT id,payload FROM lines WHERE feed_id='f' ORDER BY ordinal")
	}
	first, second, both := pin("同名", ""), pin("", "同名"), pin("同名", "同名")
	if replays != 2 || len(first) != 1 || len(second) != 1 || len(both) != 2 ||
		isLivePayload(parse(first[0]["payload"].(string))) || !isLivePayload(parse(second[0]["payload"].(string))) ||
		both[0]["id"] != first[0]["id"] || both[1]["id"] != second[0]["id"] {
		t.Fatal("cached nested feed crossed pin groups or changed identity")
	}

	// Old IDs and identities carry no type information.
	old := map[string]M{
		"old-a": {"name": "FixtureAlpha", "type": 0, "url": base + "a", "logo": base + "logo"},
		"old-b": {"name": "合成直播", "type": 0, "url": base + "b", "logo": base + "logo", "ua": "Fixture/1"},
		"old-c": {"name": "合成直播", "type": 0, "api": base + "b"},
	}
	for id, p := range old {
		exec(s.DB, "INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled) VALUES(?,'subscription_lines','f',?,?,?,1)", id, id, p["name"], stringify(p))
	}
	manual := str(admin("POST", "admin/custom-lines", M{"live": M{"name": "手工", "url": base + "paired", "type": 0}}, 200)["id"])
	custom := str(admin("POST", "admin/custom-lines", M{"site": M{"name": "手工", "api": base + "paired", "type": 0}}, 200)["id"])
	admin("PATCH", "admin/custom-lines/"+manual, M{"site": old["old-c"]}, 409)
	backup := admin("GET", "admin/backup", nil, 200)
	preview := admin("POST", "admin/backup/import", M{"backup": backup, "mode": "merge"}, 200)
	if num(preview["counts"].(M)["lives"].(M)["skipped"]) != 4 || num(preview["counts"].(M)["managedLines"].(M)["skipped"]) != 2 {
		t.Fatal("backup preview crossed categories")
	}
	for _, entry := range backup["lines"].([]any) {
		if entry.(M)["id"] == "old-a" {
			entry.(M)["payload"] = M{"name": old["old-a"]["name"], "type": 0, "api": base + "a"}
		}
	}
	admin("POST", "admin/backup/import", M{"backup": backup, "mode": "update"}, 409)
	liveIDs := map[string]bool{"old-a": true, "old-b": true, str(second[0]["id"]): true, manual: true}
	for _, name := range []string{"owner", "viewer"} {
		session, headers := accountTestWeb(t, h, name)
		items := accountExpect(t, accountTestCall(h, "GET", "/api/v2/catalog", nil, headers, session.cookies...), 200)["items"].([]any)
		if len(items) != 8 {
			t.Fatal("unexpected catalog size", len(items))
		}
		for _, v := range items {
			i := v.(M)
			id := str(i["id"])
			kind := "subscription_lines"
			if id == "f" {
				kind = "feeds"
			} else if id == manual || id == custom {
				kind = "custom_lines"
			}
			if (i["live"] == true) != liveIDs[id] || i["category"] != kind || i["effective"] != true || has(i, "url") {
				t.Fatal("invalid catalog membership", id)
			}
		}
	}
	device := accountBearer(str(viewer["accessToken"]))
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/me/subscription/generate", M{}, device), 200)
	config := accountExpect(t, accountTestCall(h, "GET", "/api/v2/me/subscription/config", nil, device), 200)
	seen := map[string]M{}
	for _, kind := range []string{"sites", "lives"} {
		for _, v := range config[kind].([]any) {
			p := v.(M)
			id, ok := strings.CutPrefix(str(p["key"]), "ct_")
			if !ok || seen[id] != nil {
				t.Fatal("invalid or duplicate subscription key")
			}
			if liveIDs[id] != (kind == "lives") || has(p, "api") == has(p, "url") || has(p, "url") != liveIDs[id] || has(p, "ctAlternates") {
				t.Fatal("wrong subscription type", id)
			}
			seen[id] = p
		}
	}
	if len(seen) != 7 || seen["old-b"]["ua"] != "Fixture/1" || seen[str(first[0]["id"])]["api"] != base+"folder/dual" ||
		seen[str(second[0]["id"])]["url"] != base+"folder/dual" || seen[str(second[0]["id"])]["logo"] != base+"folder/logo" {
		t.Fatal("lost legacy or dual-purpose entries")
	}
}
