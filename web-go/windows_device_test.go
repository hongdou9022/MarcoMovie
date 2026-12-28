package main

import "testing"

// Exercise the same production routes as the Windows client, using only
// the fixture's HTTPS requests, generated sessions and per-test SQLite file.
func TestWindowsManagedEndpoints(t *testing.T) {
	_, h := accountTestSetup(t)
	pc := accountTestAddMember(t, h, "primary", "windows", "desktop")
	phone := accountTestLogin(t, h, "primary", "android_phone", "phone")
	other := accountTestAddMember(t, h, "viewer", "windows", "laptop")
	ios := accountTestAddMember(t, h, "tablet", "ios_pad", "tablet")
	admin, adminHeaders := accountTestWeb(t, h, "owner")
	member, memberHeaders := accountTestWeb(t, h, "primary")
	auth := func(device M) map[string]string { return accountBearer(str(device["accessToken"])) }
	const media = "/api/v2/me/media-settings"
	const drives = "/api/v2/me/drive-settings"
	const schedule = "/api/v2/me/series-schedule"
	const key = "0123456789abcdef"
	const drive = "ct52-fixture-local-drive"
	accountExpect(t, accountTestCall(h, "PATCH", media, M{"revision": 0, "tmdb": M{"mode": "enabled", "apiKey": key}}, adminHeaders, admin.cookies...), 200)
	accountExpect(t, accountTestCall(h, "PATCH", drives, M{"revision": 0, "drives": M{"ali": drive}}, memberHeaders, member.cookies...), 200)

	for _, path := range []string{media + "/device", drives + "/device", schedule} {
		t.Run(path, func(t *testing.T) {
			r := accountTestCall(h, "GET", path, nil, auth(pc))
			body := accountExpect(t, r, 200)
			switch path {
			case media + "/device":
				if body["tmdb"].(map[string]any)["apiKey"] != key {
					t.Fatal("site profile missing")
				}
			case drives + "/device":
				if body["drives"].(map[string]any)["ali"] != drive {
					t.Fatal("member drive missing")
				}
				view := accountExpect(t, accountTestCall(h, "GET", path, nil, auth(other)), 200)
				if len(view["drives"].(map[string]any)) != 0 {
					t.Fatal("drive returned for different member")
				}
			}
			tag := r.header.Get("ETag")
			if tag == "" {
				t.Fatal("missing ETag")
			}
			cached := auth(pc)
			cached["If-None-Match"] = tag
			accountExpect(t, accountTestCall(h, "GET", path, nil, cached), 304)
			accountExpect(t, accountTestCall(h, "GET", path, nil, auth(ios)), 200)
			accountExpect(t, accountTestCall(h, "GET", path, nil, nil, member.cookies...), 403)
			accountExpect(t, accountTestCall(h, "GET", path, nil, nil), 401)
		})
	}
	t.Run("schedule edits", func(t *testing.T) {
		b := M{"items": []M{{"title": "合成剧", "days": 5}}}
		headers := auth(pc)
		headers["If-Match"] = "\"0\""
		accountExpect(t, accountTestCall(h, "PATCH", schedule, b, headers), 200)
		accountExpect(t, accountTestCall(h, "PATCH", schedule, b, headers), 412)
		accountExpect(t, accountTestCall(h, "PATCH", schedule, b, auth(ios)), 428)
		view := accountExpect(t, accountTestCall(h, "GET", schedule, nil, auth(phone)), 200)
		if num(view["revision"]) != 1 || stringify(view["items"]) != stringify(b["items"]) {
			t.Fatal("phone did not read desktop schedule")
		}
		empty := accountExpect(t, accountTestCall(h, "GET", schedule, nil, auth(other)), 200)
		if num(empty["revision"]) != 0 || len(empty["items"].([]any)) != 0 {
			t.Fatal("another member received the schedule")
		}
	})
	for _, path := range []string{media, drives} {
		accountExpect(t, accountTestCall(h, "GET", path, nil, auth(pc)), 403)
		accountExpect(t, accountTestCall(h, "PATCH", path, M{}, auth(pc)), 403)
	}
}
