package main

import (
	"net/http"
	"testing"
)

func TestAdministratorAndSessionChannels(t *testing.T) {
	s, h := accountTestSetup(t)
	for _, kind := range []string{"android_phone", "android_pad", "android_tv", "windows", "ios_phone", "ios_pad"} {
		b := M{"username": "owner", "password": "password123", "clientKind": kind, "installationId": kind}
		r := accountTestCall(h, "POST", "/api/v2/auth/login", b, nil)
		out := accountExpect(t, r, 403)
		if out["error"] != "vip_required" || out["accessToken"] != nil || len(r.cookies) != 0 {
			t.Fatalf("administrator received client credentials: %v", out)
		}
	}
	if len(rows(s.DB, "SELECT id FROM devices")) != 0 {
		t.Fatal("rejected login created an administrator device")
	}
	phone := accountTestAddMember(t, h, "primary", "android_phone", "phone")
	web, headers := accountTestWeb(t, h, "primary")
	for _, ck := range web.cookies {
		if ck.Name == accessCookie {
			accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, accountBearer(ck.Value)), 401)
		} else if ck.Name == refreshCookie {
			accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", M{"refreshToken": ck.Value}, nil), 401)
		}
	}
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, nil, &http.Cookie{Name: accessCookie, Value: str(phone["accessToken"])}), 401)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", M{}, headers, &http.Cookie{Name: refreshCookie, Value: str(phone["refreshToken"])}), 401)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, nil, web.cookies...), 200)
	rotated := accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", M{"refreshToken": phone["refreshToken"]}, nil), 200)
	// A persisted device with a different owner, or a legacy admin device, is unusable.
	owner := one(s.DB, "SELECT id FROM users WHERE role='admin'")["id"]
	exec(s.DB, "UPDATE devices SET user_id=? WHERE id=?", owner, phone["deviceId"])
	for _, path := range []string{"/api/v2/me", "/api/v2/me/media-settings/device", "/api/v2/me/drive-settings/device"} {
		accountExpect(t, accountTestCall(h, "GET", path, nil, accountBearer(str(rotated["accessToken"]))), 401)
	}
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", M{"refreshToken": rotated["refreshToken"]}, nil), 401)
	exec(s.DB, "UPDATE sessions SET user_id=? WHERE device_id=?", owner, phone["deviceId"])
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, accountBearer(str(rotated["accessToken"]))), 401)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", M{"refreshToken": rotated["refreshToken"]}, nil), 401)
}

func TestSiteMetadataIgnoresLegacyMemberAndRefreshesTags(t *testing.T) {
	s, h := accountTestSetup(t)
	phone := accountTestAddMember(t, h, "primary", "android_phone", "phone")
	other := accountTestAddMember(t, h, "viewer", "android_phone", "other")
	admin, headers := accountTestWeb(t, h, "owner")
	member, memberHeaders := accountTestWeb(t, h, "primary")
	uid := phone["user"].(map[string]any)["id"]
	exec(s.DB, "INSERT INTO account_media_settings VALUES(?,1,'ignored-invalid-member-profile',1)", uid)
	const base = "/api/v2/me/media-settings"
	accountExpect(t, accountTestCall(h, "GET", base, nil, nil, member.cookies...), 403)
	accountExpect(t, accountTestCall(h, "PATCH", base, M{"revision": 1, "tmdb": M{"mode": "disabled", "apiKey": nil}}, memberHeaders, member.cookies...), 403)
	initial := accountTestCall(h, "GET", base+"/device", nil, accountBearer(str(phone["accessToken"])))
	data := accountExpect(t, initial, 200)
	if num(data["revision"]) != 0 || data["tmdb"].(map[string]any)["mode"] != "disabled" || data["ratings"].(map[string]any)["managed"] != true {
		t.Fatal(data)
	}
	const key = "0123456789abcdef"
	draft := M{"revision": 0, "tmdb": M{"mode": "enabled", "apiKey": key}}
	accountExpect(t, accountTestCall(h, "PATCH", base, draft, headers, admin.cookies...), 200)
	deviceHeaders := accountBearer(str(phone["accessToken"]))
	deviceHeaders["If-None-Match"] = "\"media-1-android_phone-1\""
	profile := accountTestCall(h, "GET", base+"/device", nil, deviceHeaders)
	device := accountExpect(t, profile, 200)
	if device["tmdb"].(map[string]any)["apiKey"] != key || profile.header.Get("ETag") == initial.header.Get("ETag") {
		t.Fatal("site profile did not replace legacy metadata cache")
	}
	deviceHeaders["If-None-Match"] = profile.header.Get("ETag")
	accountExpect(t, accountTestCall(h, "GET", base+"/device", nil, deviceHeaders), 304)
	deviceHeaders["Authorization"] = "Bearer " + str(other["accessToken"])
	otherProfile := accountTestCall(h, "GET", base+"/device", nil, deviceHeaders)
	otherData := accountExpect(t, otherProfile, 200)
	if stringify(otherData) != stringify(device) || otherProfile.header.Get("ETag") == profile.header.Get("ETag") {
		t.Fatal("site inheritance or account-bound cache failed")
	}
	if one(s.DB, "SELECT ciphertext FROM account_media_settings WHERE user_id=?", uid)["ciphertext"] != "ignored-invalid-member-profile" {
		t.Fatal("legacy member row was modified")
	}
}
