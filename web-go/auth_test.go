package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
)

type accountTestResponse struct {
	status  int
	body    M
	header  http.Header
	cookies []*http.Cookie
}

func accountTestCall(h http.Handler, method, path string, body any, headers map[string]string, cookies ...*http.Cookie) accountTestResponse {
	var buf bytes.Buffer
	if body != nil {
		check(json.NewEncoder(&buf).Encode(body))
	}
	req := httptest.NewRequest(method, "https://cloudtv.test"+path, &buf)
	req.Header.Set("Content-Type", "application/json")
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	for _, cookie := range cookies {
		req.AddCookie(cookie)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req)
	resp := w.Result()
	defer resp.Body.Close()
	result := accountTestResponse{status: resp.StatusCode, header: resp.Header, cookies: resp.Cookies()}
	_ = json.Unmarshal(w.Body.Bytes(), &result.body)
	return result
}
func accountExpect(t *testing.T, r accountTestResponse, status int) M {
	t.Helper()
	if r.status != status {
		t.Fatalf("status %d, want %d, body %v", r.status, status, r.body)
	}
	return r.body
}
func accountBearer(t string) map[string]string {
	return map[string]string{"Authorization": "Bearer " + t}
}
func accountTestSetup(t *testing.T) (*Server, http.Handler) {
	t.Helper()
	s := newTestServer(t)
	s.Env["PUBLIC_ORIGIN"] = "https://cloudtv.test"
	h := s.handler()
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/bootstrap", M{"username": "owner", "password": "password123"}, accountBearer(s.Env["BOOTSTRAP_SECRET"])), 201)
	return s, h
}
func accountTestLogin(t *testing.T, h http.Handler, name, kind, installation string) M {
	t.Helper()
	return accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/login", M{"username": name, "password": "password123", "clientKind": kind, "installationId": installation}, nil), 200)
}
func accountTestWeb(t *testing.T, h http.Handler, name string) (accountTestResponse, map[string]string) {
	t.Helper()
	r := accountTestCall(h, "POST", "/api/v2/auth/login", M{"username": name, "password": "password123"}, map[string]string{"Origin": "https://cloudtv.test"})
	b := accountExpect(t, r, 200)
	return r, map[string]string{"Origin": "https://cloudtv.test", "X-CSRF-Token": str(b["csrf"])}
}
func accountTestAddMember(t *testing.T, h http.Handler, name, kind, installation string) M {
	t.Helper()
	r, headers := accountTestWeb(t, h, "owner")
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/admin/users", M{"username": name, "password": "password123"}, headers, r.cookies...), 201)
	return accountTestLogin(t, h, name, kind, installation)
}
func TestAccountPasswordWireFormat(t *testing.T) {
	salt := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	want := "pbkdf2-sha256$100000$" + salt + "$0c6cffc62d4faaeab57b17cbd9d2984cc3ae8f069ef9bfd8d7a99994cbdbfa80"
	if got := accountPassword("correct horse", salt); got != want {
		t.Fatalf("PBKDF2 wire mismatch %s", got)
	}
}
func TestAccountBrowserCSRFAndRefresh(t *testing.T) {
	_, h := accountTestSetup(t)
	b := M{"username": "owner", "password": "password123"}
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/login", b, nil), 403)
	login := accountTestCall(h, "POST", "/api/v2/auth/login", b, map[string]string{"Origin": "https://cloudtv.test"})
	data := accountExpect(t, login, 200)
	if len(login.cookies) != 2 || str(data["csrf"]) == "" {
		t.Fatal("missing browser credentials")
	}
	var access, refresh *http.Cookie
	for _, ck := range login.cookies {
		if !ck.Secure || !ck.HttpOnly || ck.SameSite != http.SameSiteStrictMode {
			t.Fatal("insecure cookie")
		}
		if ck.Name == accessCookie {
			access = ck
		}
		if ck.Name == refreshCookie {
			refresh = ck
		}
	}
	if access == nil || refresh == nil {
		t.Fatal("missing cookie")
	}
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/logout", nil, nil, access), 403)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/logout", nil, map[string]string{"Authorization": "Basic bogus", "Origin": "https://cloudtv.test", "X-CSRF-Token": str(data["csrf"])}, access), 401)
	rotated := accountTestCall(h, "POST", "/api/v2/auth/refresh", nil, map[string]string{"Origin": "https://cloudtv.test"}, refresh)
	accountExpect(t, rotated, 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/refresh", nil, map[string]string{"Origin": "https://cloudtv.test"}, refresh), 401)
	for _, ck := range rotated.cookies {
		if ck.Name == accessCookie {
			accountExpect(t, accountTestCall(h, "GET", "/api/v2/me", nil, nil, ck), 401)
		}
	}
}
func TestAccountTVExchangeOneTime(t *testing.T) {
	_, h := accountTestSetup(t)
	phone := accountTestAddMember(t, h, "primary", "android_phone", "phone")
	ticket := accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/start", M{"installationId": "tv"}, nil), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/exchange", ticket, nil), 202)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/approve", M{"ticket": ticket["ticket"]}, accountBearer(str(phone["accessToken"]))), 200)
	const n = 6
	results := make(chan accountTestResponse, n)
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			results <- accountTestCall(h, "POST", "/api/v2/auth/tv/exchange", ticket, nil)
		}()
	}
	wg.Wait()
	close(results)
	successes := 0
	for r := range results {
		if r.status == 200 {
			successes++
			if r.body["deviceId"] == phone["deviceId"] {
				t.Fatal("device reused")
			}
		} else if r.status != 410 {
			t.Fatalf("unexpected exchange %d: %v", r.status, r.body)
		}
	}
	if successes != 1 {
		t.Fatalf("%d successful exchanges", successes)
	}
	ticket = accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/start", M{"installationId": "tv2"}, nil), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/approve", M{"ticket": ticket["ticket"]}, accountBearer(str(phone["accessToken"]))), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/logout", nil, accountBearer(str(phone["accessToken"]))), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/auth/tv/exchange", ticket, nil), 410)
}
func TestAccountSettingsAndMedia(t *testing.T) {
	s, h := accountTestSetup(t)
	phone := accountTestAddMember(t, h, "primary", "android_phone", "phone")
	auth := accountBearer(str(phone["accessToken"]))
	prefs := accountExpect(t, accountTestCall(h, "POST", "/api/v2/me/settings/bootstrap", M{"fields": M{"gestures": false}}, auth), 200)
	if num(prefs["revision"]) != 1 || prefs["fields"].(map[string]any)["gestures"] != false {
		t.Fatal(prefs)
	}
	patch := map[string]string{"Authorization": auth["Authorization"], "If-Match": "\"1\""}
	accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/settings/android_phone", M{"playbackSpeed": 1.5}, patch), 200)
	accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/settings/android_phone", M{"playbackSpeed": 2}, patch), 412)
	accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/settings/android_phone", M{"credentials": "secret"}, patch), 400)
	accountExpect(t, accountTestCall(h, "GET", "/api/v2/me/media-settings", nil, auth), 403)
	login := accountTestCall(h, "POST", "/api/v2/auth/login", M{"username": "owner", "password": "password123"}, map[string]string{"Origin": "https://cloudtv.test"})
	l := accountExpect(t, login, 200)
	web := map[string]string{"Origin": "https://cloudtv.test", "X-CSRF-Token": str(l["csrf"])}
	key := "0123456789abcdef"
	saved := accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/media-settings", M{"revision": 0, "tmdb": M{"mode": "enabled", "apiKey": key}}, web, login.cookies...), 200)
	if bytes.Contains([]byte(stringify(saved)), []byte(key)) {
		t.Fatal("key leaked to browser")
	}
	row := one(s.DB, "SELECT ciphertext FROM account_media_settings")
	if bytes.Contains([]byte(str(row["ciphertext"])), []byte(key)) {
		t.Fatal("key stored in clear")
	}
	device := accountExpect(t, accountTestCall(h, "GET", "/api/v2/me/media-settings/device", nil, auth), 200)
	if device["tmdb"].(map[string]any)["apiKey"] != key {
		t.Fatal(device)
	}
	accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/media-settings", M{"revision": 1, "tmdb": M{"mode": "enabled", "apiProxy": "https://proxy.example"}}, web, login.cookies...), 400)
}
func TestAccountLANPush(t *testing.T) {
	_, h := accountTestSetup(t)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/admin/users", M{"username": "viewer", "password": "password123"}, nil), 401)
	owner := accountTestAddMember(t, h, "primary", "android_phone", "primary-phone")
	tv := accountTestAddMember(t, h, "viewer", "android_tv", "tv")
	mobile, television := accountBearer(str(owner["accessToken"])), accountBearer(str(tv["accessToken"]))
	grant := accountExpect(t, accountTestCall(h, "POST", "/api/v2/lan-pair-tickets", M{"clientId": "client_1"}, television), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/lan-pairs", grant, mobile), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/lan-pairs", grant, mobile), 409)
	page := M{"kind": "vod", "lineId": "line1", "vodId": "123", "title": "测试"}
	push := M{"messageId": "first", "targetDeviceId": tv["deviceId"], "page": page}
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes", push, mobile), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes", push, mobile), 200)
	msg := accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes/claim", M{}, television), 200)["message"].(map[string]any)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes/first/ack", M{"lease": msg["lease"], "status": "opened"}, television), 200)
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes/first/ack", M{"lease": msg["lease"], "status": "opened"}, television), 409)
	page["url"] = "https://example.test/"
	accountExpect(t, accountTestCall(h, "POST", "/api/v2/pushes", push, mobile), 400)
}
