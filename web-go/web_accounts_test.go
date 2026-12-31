package main

import (
	"net/http"
	"testing"
)

// Keep synthetic credentials in the in-memory test jar. Never log cookie values.
func TestBrowserSwitch(t *testing.T) {
	s, h := accountTestSetup(t)
	device := accountTestAddMember(t, h, "member", "android_phone", "phone")
	home, headers := accountTestWeb(t, h, "owner")
	a := one(s.DB, "SELECT id FROM users WHERE username='owner'")
	b := one(s.DB, "SELECT id FROM users WHERE username='member'")
	c := accountExpect(t, accountTestCall(h, "POST", "/api/v2/admin/users", M{"username": "second", "password": "password123"}, headers, home.cookies...), 201)
	jar := home.cookies
	const path = "/api/v2/auth/switch"
	post := func(target M, want int) {
		t.Helper()
		r := accountTestCall(h, "POST", path, target, headers, jar...)
		if r.status != want {
			t.Fatalf("switch status %d, expected %d", r.status, want)
		}
		if want != 200 {
			if len(r.cookies) > 0 {
				t.Fatal("failed switch changed cookies")
			}
			return
		}
		if len(r.cookies) != 3 || r.body["accessToken"] != nil || r.body["refreshToken"] != nil || str(r.body["csrf"]) == "" {
			t.Fatal("missing secure web credentials")
		}
		for _, ck := range r.cookies {
			if !ck.Secure || !ck.HttpOnly || ck.SameSite != http.SameSiteStrictMode {
				t.Fatal("insecure switch cookie")
			}
		}
		jar = r.cookies
		headers["X-CSRF-Token"] = str(r.body["csrf"])
		me := accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, nil, jar...), 200)
		u := r.body["user"].(M)
		if u["id"] != me["id"] || u["username"] != me["username"] || u["role"] != me["role"] || u["adminApi"] != "go-v1" {
			t.Fatal("incorrect web identity")
		}
	}
	accountExpect(t, accountTestCall(h, "POST", path, a, accountBearer(str(device["accessToken"]))), 403)
	accountExpect(t, accountTestCall(h, "POST", path, b, nil, jar...), 403)
	post(b, 409)
	post(M{"username": "member", "password": "wrong"}, 403)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/admin/users", nil, nil, jar...), 200)
	member := M{"username": "member", "password": "password123"}
	post(member, 200)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, nil, home.cookies...), 401)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/admin/users", nil, nil, jar...), 403)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, map[string]string{"X-CloudTV-Account": str(a["id"])}, jar...), 409)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, accountBearer(str(device["accessToken"]))), 200)
	other, hs := accountTestWeb(t, h, "member")
	accountExpect(t, accountTestCall(h, "POST", path, a, hs, other.cookies...), 409)
	for _, ck := range jar {
		if ck.Name == accountsCookie {
			other.cookies = append(other.cookies, ck)
		}
	}
	accountExpect(t, accountTestCall(h, "POST", path, a, hs, other.cookies...), 409)
	post(M{"username": "second", "password": "password123"}, 200)
	refresh := accountTestCall(h, "POST", "/api/v2/auth/refresh", nil, headers, jar...)
	accountExpect(t, refresh, 200)
	headers["X-CSRF-Token"] = str(refresh.body["csrf"])
	for _, ck := range jar {
		if ck.Name == accountsCookie {
			refresh.cookies = append(refresh.cookies, ck)
		}
	}
	jar = refresh.cookies
	post(a, 200)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/admin/users", nil, nil, jar...), 200)
	exec(s.DB, "UPDATE sessions SET refresh_until=0 WHERE user_id=? AND access_until=0", c["id"])
	post(c, 409)
	exec(s.DB, "UPDATE users SET session_version=session_version+1 WHERE id=?", b["id"])
	post(b, 409)
	post(member, 200)
	exec(s.DB, "UPDATE users SET enabled=0 WHERE id=?", b["id"])
	post(a, 401)
	exec(s.DB, "UPDATE users SET enabled=1 WHERE id=?", b["id"])
	post(a, 200)
	out := accountTestCall(h, "POST", "/api/v2/auth/logout", nil, headers, jar...)
	accountExpect(t, out, 200)
	if len(out.cookies) != 3 {
		t.Fatal("logout did not clear switch credentials")
	}
	for _, ck := range out.cookies {
		if ck.MaxAge >= 0 || ck.Value != "" {
			t.Fatal("credential retained")
		}
	}
	post(b, 401)
	if one(s.DB, "SELECT id FROM sessions WHERE access_until=0 AND device_id IS NULL AND revoked=0 AND refresh_until>?", now()) != nil {
		t.Fatal("inactive session survived logout")
	}
}
