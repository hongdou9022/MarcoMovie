package main

import "testing"

func TestIOSMemberDeviceSettingsAndSchedule(t *testing.T) {
	_, h := accountTestSetup(t)
	phone := accountTestAddMember(t, h, "primary", "ios_phone", "phone")
	pad := accountTestLogin(t, h, "primary", "ios_pad", "pad")
	other := accountTestAddMember(t, h, "viewer", "ios_pad", "other")
	win := accountTestLogin(t, h, "viewer", "windows", "windows")
	const media = "/api/v2/me/media-settings"
	const drives = "/api/v2/me/drive-settings"
	const schedule = "/api/v2/me/series-schedule"
	const key = "0123456789abcdef"
	const cookie = "__pus=synthetic_credential_123"
	admin, ah := accountTestWeb(t, h, "owner")
	member, mh := accountTestWeb(t, h, "primary")
	accountExpect(t, accountTestCall(h, "PATCH", media, M{"revision": 0, "tmdb": M{"mode": "enabled", "apiKey": key}}, ah, admin.cookies...), 200)
	accountExpect(t, accountTestCall(h, "PATCH", drives, M{"revision": 0, "drives": M{"quark": cookie}}, mh, member.cookies...), 200)
	for _, path := range []string{media + "/device", drives + "/device", schedule} {
		accountExpect(t, accountTestCall(h, "GET", path, nil, accountBearer(str(win["accessToken"]))), 403)
		accountExpect(t, accountTestCall(h, "GET", path, nil, nil, member.cookies...), 403)
	}
	for _, login := range []M{phone, pad, other} {
		auth := accountBearer(str(login["accessToken"]))
		for _, path := range []string{media, drives} {
			accountExpect(t, accountTestCall(h, "GET", path, nil, auth), 403)
			res := accountTestCall(h, "GET", path+"/device", nil, auth)
			data := accountExpect(t, res, 200)
			if path == media {
				if data["tmdb"].(map[string]any)["apiKey"] != key || data["ratings"] == nil {
					t.Fatal("missing site metadata")
				}
			} else {
				value := data["drives"].(map[string]any)["quark"]
				if login["deviceId"] == other["deviceId"] && value != nil || login["deviceId"] != other["deviceId"] && value != cookie {
					t.Fatal("incorrect drive owner")
				}
			}
			auth["If-None-Match"] = res.header.Get("ETag")
			accountExpect(t, accountTestCall(h, "GET", path+"/device", nil, auth), 304)
			delete(auth, "If-None-Match")
		}
	}
	item := M{"items": []any{M{"title": "Fixture", "days": 65}}}
	for i, login := range []M{phone, pad} {
		auth := accountBearer(str(login["accessToken"]))
		record := accountExpect(t, accountTestCall(h, "GET", schedule, nil, auth), 200)
		if num(record["revision"]) != int64(i) || len(record["items"].([]any)) != i {
			t.Fatal("schedule was not shared between iPhone and iPad")
		}
		auth["If-Match"] = accountRevTag(i)
		accountExpect(t, accountTestCall(h, "PATCH", schedule, item, auth), 200)
		accountExpect(t, accountTestCall(h, "PATCH", schedule, item, auth), 412)
	}
	if num(accountExpect(t, accountTestCall(h, "GET", schedule, nil, accountBearer(str(other["accessToken"]))), 200)["revision"]) != 0 {
		t.Fatal("incorrect schedule owner")
	}
	for _, login := range []M{phone, pad} {
		auth := accountBearer(str(login["accessToken"]))
		settings := accountTestCall(h, "GET", drives+"/device", nil, auth)
		accountExpect(t, settings, 200)
		accountExpect(t, accountTestCall(h, "DELETE", "/api/v2/me/devices/"+str(login["deviceId"]), M{}, mh, member.cookies...), 200)
		auth["If-None-Match"] = settings.header.Get("ETag")
		for _, path := range []string{media + "/device", drives + "/device", schedule} {
			accountExpect(t, accountTestCall(h, "GET", path, nil, auth), 401)
		}
		auth["If-Match"] = accountRevTag(2)
		accountExpect(t, accountTestCall(h, "PATCH", schedule, item, auth), 401)
	}
}
