package main

import (
	"net/http"
	"strings"
	"testing"
)

func TestDriveQRBrowserRefreshAndSingleSave(t *testing.T) {
	s, h := accountTestSetup(t)
	phone := accountTestAddMember(t, h, "viewer", "android_phone", "phone")
	web, headers := accountTestWeb(t, h, "viewer")
	const base = "/api/v2/me/drive-settings"
	const credential = "synthetic_credential_123"
	s.DriveTransport = feedTestTransport(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/api/user/qr-code/generate":
			return feedTestResponse(200, `{"code":0,"data":{"uniID":"fixture","url":"https://yun.123pan.cn/wx-app-login.html"}}`, http.Header{}), nil
		case "/api/user/qr-code/result":
			return feedTestResponse(200, stringify(M{"code": 200, "data": M{"token": credential}}), http.Header{}), nil
		}
		t.Errorf("unexpected provider path: %s", r.URL.Path)
		return feedTestResponse(403, "", http.Header{}), nil
	})
	post := func(action string, b M) accountTestResponse {
		return accountTestCall(h, "POST", base+"/qr/"+action, b, headers, web.cookies...)
	}
	accountExpect(t, post("start", M{"drive": "uc_tv", "revision": 0, "acceptExchange": true}), 503)
	first := accountExpect(t, post("start", M{"drive": "123", "revision": 0}), 200)
	b := M{"id": first["id"]}
	web = accountTestCall(h, "POST", "/api/v2/auth/refresh", M{}, headers, web.cookies...)
	headers["X-CSRF-Token"] = str(accountExpect(t, web, 200)["csrf"])
	if poll := accountExpect(t, post("poll", b), 200); poll["status"] != "confirmed" || strings.Contains(stringify(poll), credential) {
		t.Fatal("refresh lost QR status or disclosed a credential")
	}
	if one(s.DB, "SELECT 1 FROM account_drive_settings") != nil {
		t.Fatal("provider confirmation saved a credential without explicit approval")
	}
	results := make(chan accountTestResponse, 2)
	for i := 0; i < 2; i++ {
		go func() { results <- post("save", b) }()
	}
	counts := map[int]int{}
	for i := 0; i < 2; i++ {
		r := <-results
		counts[r.status]++
		if strings.Contains(stringify(r.body), credential) {
			t.Fatal("save disclosed a credential")
		}
	}
	if counts[200] != 1 || counts[410] != 1 {
		t.Fatalf("single-use save responses: %v", counts)
	}
	device := accountExpect(t, accountTestCall(h, "GET", base+"/device", nil, accountBearer(str(phone["accessToken"]))), 200)
	if num(device["revision"]) != 1 || device["drives"].(M)["123"] != credential {
		t.Fatal("save was not applied exactly once")
	}
	second := accountExpect(t, post("start", M{"drive": "123", "revision": 1}), 200)
	s.expire(num(second["expiresAt"]))
	if one(s.DB, "SELECT 1 FROM drive_qr_sessions") != nil {
		t.Fatal("expired QR data retained")
	}
}

func TestDriveKeyErrorsDoNotWrite(t *testing.T) {
	s, h := accountTestSetup(t)
	accountTestAddMember(t, h, "viewer", "android_phone", "phone")
	web, headers := accountTestWeb(t, h, "viewer")
	for _, value := range []string{"", "malformed", s.Env["CATALOG_KEY"], s.Env["METADATA_KEY"]} {
		s.Env["DRIVE_KEY"] = value
		body := M{"revision": 0, "drives": M{"ali": "synthetic_credential_ali"}}
		accountExpect(t, accountTestCall(h, "PATCH", "/api/v2/me/drive-settings", body, headers, web.cookies...), 503)
	}
	if one(s.DB, "SELECT 1 FROM account_drive_settings") != nil {
		t.Fatal("invalid drive key allowed a partial save")
	}
}
