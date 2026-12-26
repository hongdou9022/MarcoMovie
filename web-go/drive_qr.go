package main

import (
	"encoding/json"
	"net/http"
	"regexp"
)

type driveQRState struct {
	Token   string            `json:"token"`
	Extra   string            `json:"extra,omitempty"`
	Cookies map[string]string `json:"cookies,omitempty"`
}
type driveQRStart struct {
	State     driveQRState
	QR, Image string
}
type driveQRGrant struct {
	Code     string `json:"code"`
	DeviceID string `json:"deviceId"`
}
type driveQRPoll struct {
	Status     string        `json:"status"`
	Credential string        `json:"credential,omitempty"`
	UcTV       *driveQRGrant `json:"ucTv,omitempty"`
}

func driveQRContext(row M, confirmed bool) string {
	return stringify([]any{"drive-qr-v1", row["user_id"], row["family"], row["id"], row["drive"], row["expires_at"], confirmed})
}
func driveQRRemove(c *C, ids []any) {
	exec(c.DB, "DELETE FROM drive_qr_sessions WHERE user_id=? AND family=? AND id=?", ids...)
}
func driveQRIdentity(row M) []any { return []any{row["user_id"], row["family"], row["id"]} }
func driveQRLookup(c *C) []any {
	u := driveBrowserOwner(c)
	b := c.body(256)
	if len(b) != 1 || !regexp.MustCompile(`^[a-f0-9]{64}$`).MatchString(str(b["id"])) {
		fail(400, "qr_invalid")
	}
	return []any{u, c.Actor["family"], b["id"]}
}

// Adapter failures never expose upstream response text, request URLs or parser errors.
func driveQRTry(fn func()) (ok bool) {
	defer func() {
		if recover() != nil {
			ok = false
		}
	}()
	fn()
	return true
}
func (s *Server) driveQrRoutes(m *http.ServeMux) {
	base := "/api/v2/me/drive-settings/qr"
	s.handle(m, "POST "+base+"/start", func(c *C) any {
		u := driveBrowserOwner(c)
		b := c.body(512)
		drive := str(b["drive"])
		tv := drive == "uc_tv"
		size := 2
		if tv {
			size = 3
		}
		valid := drive == "quark" || drive == "uc" || drive == "baidu" || drive == "ali" || drive == "115" || drive == "123" || tv
		if !valid || len(b) != size || (tv && b["acceptExchange"] != true) {
			fail(400, "qr_invalid")
		}
		if tv && (c.Env["UC_TV_CLIENT_ID"] == "" || c.Env["UC_TV_SIGN_KEY"] == "") {
			fail(503, "qr_unconfigured")
		}
		rev := revision(b["revision"])
		profile := driveRow(c, u)
		if num(profile["revision"]) != rev {
			fail(409, "conflict")
		}
		p := map[string]string{}
		driveOpen(c, u, profile, &p)
		accountRate(c, "drive-qr", u, 20)
		row := M{"user_id": u, "family": c.Actor["family"], "id": token(), "drive": drive, "revision": rev, "expires_at": now() + 180000}
		ids := driveQRIdentity(row)
		exec(c.DB, "INSERT INTO drive_qr_sessions(user_id,family,id,drive,revision,expires_at,next_poll,status,ciphertext) VALUES(?,?,?,?,?,?,0,'starting','') ON CONFLICT(user_id,family) DO UPDATE SET id=excluded.id,drive=excluded.drive,revision=excluded.revision,expires_at=excluded.expires_at,next_poll=0,status='starting',ciphertext=''", u, row["family"], row["id"], drive, rev, row["expires_at"])
		var start driveQRStart
		if !driveQRTry(func() {
			start = driveProviderStart(c, drive)
			if (tv && start.Image == "") || (!tv && (start.QR == "" || len(start.QR) > 2048)) {
				panic("qr_response")
			}
		}) {
			driveQRRemove(c, ids)
			fail(502, "qr_unavailable")
		}
		sealed := driveSeal(c, driveQRContext(row, false), rev, start.State)
		if exec(c.DB, "UPDATE drive_qr_sessions SET status='waiting',ciphertext=? WHERE user_id=? AND family=? AND id=? AND expires_at>?", sealed, u, row["family"], row["id"], now()) != 1 {
			fail(410, "qr_expired")
		}
		out := M{"id": row["id"], "expiresAt": row["expires_at"]}
		if tv {
			out["qrImage"] = start.Image
		} else {
			out["qr"] = start.QR
		}
		return out
	})
	s.handle(m, "POST "+base+"/poll", func(c *C) any {
		ids := driveQRLookup(c)
		at := now()
		row := one(c.DB, "SELECT * FROM drive_qr_sessions WHERE user_id=? AND family=? AND id=?", ids...)
		if row == nil || num(row["expires_at"]) <= at {
			if row != nil {
				driveQRRemove(c, ids)
			}
			return M{"status": "expired"}
		}
		if row["status"] == "confirmed" {
			return M{"status": "confirmed"}
		}
		if row["status"] == "starting" || num(row["next_poll"]) > at {
			return M{"status": "waiting"}
		}
		var state driveQRState
		driveOpen(c, driveQRContext(row, false), row, &state)
		lease := at + 60000
		locked := exec(c.DB, "UPDATE drive_qr_sessions SET next_poll=? WHERE user_id=? AND family=? AND id=? AND status IN ('waiting','scanned') AND next_poll<=? AND expires_at>?", lease, ids[0], ids[1], ids[2], at, at)
		if locked != 1 {
			fail(429, "qr_busy")
		}
		var result driveQRPoll
		if !driveQRTry(func() {
			result = driveProviderPoll(c, str(row["drive"]), state)
			if result.Status == "confirmed" {
				if (result.UcTV != nil) != (row["drive"] == "uc_tv") {
					panic("qr_response")
				}
				if result.UcTV == nil {
					result.Credential = driveCredential(str(row["drive"]), result.Credential)
				}
			}
		}) {
			driveQRRemove(c, ids)
			fail(502, "qr_unavailable")
		}
		if result.Status == "cancelled" || result.Status == "expired" || now() >= num(row["expires_at"]) {
			driveQRRemove(c, ids)
			if result.Status != "cancelled" {
				result.Status = "expired"
			}
			return M{"status": result.Status}
		}
		status := result.Status
		if row["status"] == "scanned" && status != "confirmed" {
			status = "scanned"
		}
		sealed := str(row["ciphertext"])
		if status == "confirmed" {
			sealed = driveSeal(c, driveQRContext(row, true), num(row["revision"]), result)
		}
		changed := exec(c.DB, "UPDATE drive_qr_sessions SET status=?,ciphertext=?,next_poll=? WHERE user_id=? AND family=? AND id=? AND next_poll=? AND expires_at>?", status, sealed, at+2000, ids[0], ids[1], ids[2], lease, now())
		if changed != 1 {
			status = "expired"
		}
		return M{"status": status}
	})
	s.handle(m, "POST "+base+"/cancel", func(c *C) any { driveQRRemove(c, driveQRLookup(c)); return M{"status": "cancelled"} })
	s.handle(m, "POST "+base+"/save", func(c *C) any {
		ids := driveQRLookup(c)
		row := one(c.DB, "DELETE FROM drive_qr_sessions WHERE user_id=? AND family=? AND id=? AND status='confirmed' AND expires_at>? RETURNING *", ids[0], ids[1], ids[2], now())
		if row == nil {
			fail(410, "qr_expired")
		}
		var grant driveQRPoll
		driveOpen(c, driveQRContext(row, true), row, &grant)
		value := grant.Credential
		if row["drive"] == "uc_tv" {
			if num(driveRow(c, str(ids[0]))["revision"]) != num(row["revision"]) {
				fail(409, "conflict")
			}
			if !driveQRTry(func() {
				if grant.UcTV == nil {
					panic("qr_grant")
				}
				value = driveCredential("uc_tv", driveUcTVExchange(c, *grant.UcTV))
			}) {
				fail(502, "qr_exchange_failed")
			}
		}
		return saveDrives(c, str(ids[0]), M{"revision": float64(num(row["revision"])), "drives": M{str(row["drive"]): value}})
	})
}

func driveQRFields(v any) M {
	m, ok := v.(map[string]any)
	if !ok || m == nil {
		panic("qr_response")
	}
	return m
}
func driveQRParse(s, callback string) M {
	if callback != "" { // JSONP is parsed as text; scripts are never evaluated.
		s = trimQR(s)
		if len(s) > 0 && s[0] != '{' {
			s = trimQRSuffix(s, ";")
			prefix := callback + "("
			if len(s) <= len(prefix) || s[:len(prefix)] != prefix || s[len(s)-1] != ')' {
				panic("qr_response")
			}
			s = s[len(prefix) : len(s)-1]
		}
	}
	var v M
	if json.Unmarshal([]byte(s), &v) != nil || v == nil {
		panic("qr_response")
	}
	return v
}
