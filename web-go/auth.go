package main

import (
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"net"
	"net/http"
	"strings"
	"unicode/utf16"

	"golang.org/x/crypto/pbkdf2"
)

const accessCookie = "__Host-ct-session"
const refreshCookie = "__Host-ct-refresh"

func accountLength(s string) int { return len(utf16.Encode([]rune(s))) }
func accountPassword(raw, salt string) string {
	key := pbkdf2.Key([]byte(raw), []byte(salt), 100000, 32, sha256.New)
	return "pbkdf2-sha256$100000$" + salt + "$" + hex.EncodeToString(key)
}
func accountNewPassword(v any) string {
	p, ok := v.(string)
	if !ok || accountLength(p) < 7 || accountLength(p) > 256 {
		fail(400, "password_policy")
	}
	return accountPassword(p, token())
}
func accountRate(c *C, op, subject string, max int64) {
	key := digest(op + ":" + subject)
	bucket := now() / 60000
	r := one(c.DB, "INSERT INTO auth_attempts(subject,bucket,n) VALUES(?,?,1) ON CONFLICT(subject) DO UPDATE SET n=CASE WHEN bucket=excluded.bucket THEN n+1 ELSE 1 END,bucket=excluded.bucket RETURNING n", key, bucket)
	if num(r["n"]) > max {
		fail(429, "rate_limited")
	}
}
func accountIP(c *C) string {
	h, _, err := net.SplitHostPort(c.R.RemoteAddr)
	if err == nil {
		return h
	}
	return c.R.RemoteAddr
}
func accountOrigin(c *C) bool {
	return c.R.Header.Get("Origin") != "" && c.R.Header.Get("Origin") == c.Origin
}
func accountCredentials(c *C, access, refresh, csrf string, web bool) M {
	if !web {
		return M{"accessToken": access, "refreshToken": refresh, "expiresIn": 900}
	}
	for _, p := range []struct {
		name, value string
		age         int
	}{{accessCookie, access, 900}, {refreshCookie, refresh, 30 * 86400}} {
		http.SetCookie(c.W, &http.Cookie{Name: p.name, Value: p.value, Path: "/", Secure: true, HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: p.age})
	}
	return M{"csrf": csrf, "expiresIn": 900}
}

// session authenticates both native bearer tokens and the browser's secure cookies.
func session(c *C) M {
	bearer := c.R.Header.Get("Authorization")
	t := ""
	if bearer != "" {
		if !strings.HasPrefix(bearer, "Bearer ") {
			fail(401, "unauthenticated")
		}
		t = strings.TrimPrefix(bearer, "Bearer ")
	} else if ck, e := c.R.Cookie(accessCookie); e == nil {
		t = ck.Value
	}
	if len(t) != 64 {
		fail(401, "unauthenticated")
	}
	u := one(c.DB, "SELECT u.id,u.username,u.role,u.mode_revision,s.id AS session_id,s.csrf_hash,s.family,s.device_id,d.kind FROM sessions s JOIN users u ON s.user_id=u.id LEFT JOIN devices d ON d.id=s.device_id WHERE s.access_hash=? AND s.revoked=0 AND u.enabled=1 AND s.version=u.session_version AND s.access_until>? AND (s.device_id IS NULL OR (u.role='vip' AND d.user_id=s.user_id AND d.revoked=0))", digest(t), now())
	if u == nil || (u["device_id"] != nil) != (bearer != "") {
		fail(401, "unauthenticated")
	}
	if owner := c.R.Header.Get("X-CloudTV-Account"); bearer == "" && owner != "" && owner != u["id"] {
		fail(409, "account_changed")
	}
	if bearer == "" && c.R.Method != "GET" && c.R.Method != "HEAD" {
		if !accountOrigin(c) || !constant(digest(c.R.Header.Get("X-CSRF-Token")), str(u["csrf_hash"])) {
			fail(403, "csrf")
		}
	}
	return u
}
func accountPasswordUser(c *C, b M, switching bool) M {
	bad := func() {
		if switching {
			fail(403, "bad_credentials")
		}
		fail(401, "unauthenticated")
	}
	name := textField(b["username"], 80)
	raw, ok := b["password"].(string)
	if !ok || accountLength(raw) > 256 {
		bad()
	}
	u := one(c.DB, "SELECT * FROM users WHERE username=?", name)
	expected := "pbkdf2-sha256$100000$" + strings.Repeat("0", 64) + "$" + strings.Repeat("0", 64)
	if u != nil {
		expected = str(u["password_hash"])
	}
	parts := strings.Split(expected, "$")
	if len(parts) != 4 {
		bad()
	}
	if !constant(accountPassword(raw, parts[2]), expected) || u == nil || num(u["enabled"]) == 0 {
		bad()
	}
	return u
}

func (s *Server) accountRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/bootstrap/status", func(c *C) any {
		r := one(c.DB, "SELECT EXISTS(SELECT 1 FROM bootstrap) OR EXISTS(SELECT 1 FROM users WHERE role='admin') AS initialized")
		return M{"initialized": num(r["initialized"]) != 0}
	})
	s.handle(m, "POST /api/v2/bootstrap", func(c *C) any {
		accountRate(c, "bootstrap", accountIP(c), 20)
		secret := c.Env["BOOTSTRAP_SECRET"]
		if len(secret) < 32 {
			fail(503, "bootstrap_not_configured")
		}
		if !constant(c.R.Header.Get("Authorization"), "Bearer "+secret) {
			fail(403, "forbidden")
		}
		b := c.body()
		uid := id()
		name := textField(b["username"], 80)
		hash := accountNewPassword(b["password"])
		transaction(c.DB, func(tx *sql.Tx) {
			r := one(tx, "SELECT EXISTS(SELECT 1 FROM bootstrap) OR EXISTS(SELECT 1 FROM users WHERE role='admin') AS initialized")
			if num(r["initialized"]) != 0 {
				fail(409, "already_initialized")
			}
			exec(tx, "INSERT INTO bootstrap(singleton,mode) VALUES(1,'manual')")
			exec(tx, "INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,'admin',?,?)", uid, name, hash, now())
			audit(tx, uid, "bootstrap", uid)
		})
		c.reply(201, M{"id": uid})
		return nil
	})
	s.handle(m, "POST /api/v2/auth/login", func(c *C) any {
		accountRate(c, "login", accountIP(c), 20)
		b := c.body()
		_, native := b["clientKind"]
		if !native && !accountOrigin(c) {
			fail(403, "csrf")
		}
		u := accountPasswordUser(c, b, false)
		var did any
		a, r, csrf := token(), token(), token()
		transaction(c.DB, func(tx *sql.Tx) {
			// Recheck the account version and password while writing the session.
			live := one(tx, "SELECT id FROM users WHERE id=? AND enabled=1 AND session_version=? AND password_hash=?", u["id"], u["session_version"], u["password_hash"])
			if live == nil {
				fail(401, "unauthenticated")
			}
			if native {
				if u["role"] != "vip" {
					fail(403, "vip_required")
				}
				kind := str(b["clientKind"])
				if !accountKind(kind) {
					fail(400, "invalid_kind")
				}
				install := textField(b["installationId"], 128)
				exec(tx, "INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,?) ON CONFLICT(user_id,installation) DO UPDATE SET last_seen=excluded.last_seen WHERE kind=excluded.kind AND revoked=0", id(), u["id"], install, kind, now())
				dev := one(tx, "SELECT id,kind,revoked FROM devices WHERE user_id=? AND installation=?", u["id"], install)
				if dev == nil || num(dev["revoked"]) != 0 || str(dev["kind"]) != kind {
					fail(403, "device_unavailable")
				}
				did = dev["id"]
			}
			exec(tx, "INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked) VALUES(?,?,?,?,?,?,?,?,?,?,0)", id(), u["id"], did, id(), u["session_version"], digest(a), digest(r), digest(csrf), now()+900000, now()+30*86400000)
		})
		if !native {
			forgetAccounts(c, "")
		}
		out := accountCredentials(c, a, r, csrf, !native)
		out["user"] = M{"adminApi": "go-v1", "adminCapabilities": adminCapabilities(), "id": u["id"], "username": u["username"], "role": u["role"]}
		out["deviceId"] = did
		return out
	})
	s.handle(m, "POST /api/v2/auth/switch", switchAccount)
	s.handle(m, "POST /api/v2/auth/refresh", func(c *C) any {
		accountRate(c, "refresh", accountIP(c), 20)
		browser := false
		t := ""
		if ck, e := c.R.Cookie(refreshCookie); e == nil {
			browser = true
			t = ck.Value
		} else {
			t = str(c.body()["refreshToken"])
		}
		if browser && !accountOrigin(c) {
			fail(403, "csrf")
		}
		if len(t) != 64 {
			fail(401, "unauthenticated")
		}
		v := one(c.DB, "SELECT s.*,u.enabled,u.role,u.session_version,d.revoked AS device_revoked,d.user_id AS device_owner FROM sessions s JOIN users u ON u.id=s.user_id LEFT JOIN devices d ON d.id=s.device_id WHERE refresh_hash=?", digest(t))
		if v == nil || (v["device_id"] == nil) != browser || (v["device_id"] != nil && (v["role"] != "vip" || v["device_owner"] != v["user_id"])) {
			fail(401, "unauthenticated")
		}
		if owner := c.R.Header.Get("X-CloudTV-Account"); browser && owner != "" && owner != v["user_id"] {
			fail(409, "account_changed")
		}
		if num(v["revoked"]) != 0 {
			exec(c.DB, "UPDATE sessions SET revoked=1 WHERE family=?", v["family"])
			fail(401, "refresh_reused")
		}
		if num(v["enabled"]) == 0 || num(v["device_revoked"]) != 0 || num(v["version"]) != num(v["session_version"]) || num(v["refresh_until"]) <= now() {
			fail(401, "expired")
		}
		a, r, csrf := token(), token(), token()
		reused := false
		transaction(c.DB, func(tx *sql.Tx) {
			n := exec(tx, "INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked) SELECT ?,user_id,device_id,family,version,?,?,?,?,refresh_until,0 FROM sessions WHERE id=? AND revoked=0 AND EXISTS(SELECT 1 FROM users u WHERE u.id=sessions.user_id AND u.enabled=1 AND u.session_version=sessions.version AND (sessions.device_id IS NULL OR u.role='vip')) AND (device_id IS NULL OR EXISTS(SELECT 1 FROM devices d WHERE d.id=sessions.device_id AND d.user_id=sessions.user_id AND d.revoked=0))", id(), digest(a), digest(r), digest(csrf), now()+900000, v["id"])
			if n == 0 {
				exec(tx, "UPDATE sessions SET revoked=1 WHERE family=?", v["family"])
				reused = true
				return
			}
			exec(tx, "UPDATE sessions SET revoked=1 WHERE id=?", v["id"])
		})
		if reused {
			fail(401, "refresh_reused")
		}
		return accountCredentials(c, a, r, csrf, browser)
	})
	s.handle(m, "GET /api/v2/me", func(c *C) any {
		a := c.Actor
		out := M{"adminApi": "go-v1", "adminCapabilities": adminCapabilities(), "id": a["id"], "username": a["username"], "role": a["role"], "kind": a["kind"], "deviceId": a["device_id"], "modeRevision": a["mode_revision"]}
		if a["device_id"] != nil && a["kind"] != nil {
			out["libraryRevision"] = s.libraryRevision(c)
		}
		return out
	})
	s.handle(m, "POST /api/v2/auth/logout", func(c *C) any {
		exec(c.DB, "UPDATE sessions SET revoked=1 WHERE family=?", c.Actor["family"])
		if c.Actor["device_id"] == nil {
			forgetAccounts(c, str(c.Actor["family"]))
		}
		for _, name := range []string{accessCookie, refreshCookie} {
			http.SetCookie(c.W, &http.Cookie{Name: name, Value: "", Path: "/", Secure: true, HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: -1})
		}
		return M{"ok": true}
	})
	s.handle(m, "POST /api/v2/me/password", func(c *C) any {
		b := c.body()
		uid := c.Actor["id"]
		u := one(c.DB, "SELECT password_hash FROM users WHERE id=?", uid)
		raw, ok := b["currentPassword"].(string)
		hash := ""
		if u != nil {
			hash = str(u["password_hash"])
		}
		parts := strings.Split(hash, "$")
		if !ok || accountLength(raw) > 256 || len(parts) != 4 || !constant(accountPassword(raw, parts[2]), hash) {
			fail(403, "invalid_credentials")
		}
		next := accountNewPassword(b["newPassword"])
		transaction(c.DB, func(tx *sql.Tx) {
			if exec(tx, "UPDATE users SET password_hash=?,session_version=session_version+1 WHERE id=? AND password_hash=?", next, uid, hash) == 0 {
				fail(409, "conflict")
			}
			exec(tx, "DELETE FROM feed_tokens WHERE user_id=?", uid)
			audit(tx, str(uid), "password_changed", str(uid))
		})
		if c.Actor["device_id"] == nil {
			forgetAccounts(c, str(c.Actor["family"]))
		}
		return M{"requiresLogin": true}
	})
	s.handle(m, "GET /api/v2/admin/users", func(c *C) any {
		c.admin()
		return rows(c.DB, "SELECT id,username,role,enabled FROM users ORDER BY username")
	})
	s.handle(m, "POST /api/v2/admin/users", func(c *C) any {
		c.admin()
		b := c.body()
		if b["role"] != nil && b["role"] != "vip" {
			fail(400, "invalid_role")
		}
		hash := accountNewPassword(b["password"])
		uid := id()
		name := textField(b["username"], 80)
		enabled := 1
		if v, ok := b["enabled"]; ok {
			enabled = flag(v)
		}
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "INSERT INTO users(id,username,role,enabled,password_hash,created_at) VALUES(?,?,'vip',?,?,?)", uid, name, enabled, hash, now())
			audit(tx, str(c.Actor["id"]), "create_user", uid)
		})
		c.reply(201, M{"id": uid})
		return nil
	})
	s.handle(m, "PATCH /api/v2/admin/users/{id}", func(c *C) any {
		c.admin()
		uid := c.R.PathValue("id")
		b := c.body()
		if _, ok := b["role"]; ok {
			fail(400, "invalid_role")
		}
		if _, ok := b["password"]; ok {
			fail(400, "use_password_reset")
		}
		if _, ok := b["newPassword"]; ok {
			fail(400, "use_password_reset")
		}
		old := one(c.DB, "SELECT role FROM users WHERE id=?", uid)
		if old == nil {
			fail(404, "not_found")
		}
		if old["role"] != "vip" {
			fail(403, "admin_immutable")
		}
		v, ok := b["enabled"]
		if !ok {
			fail(400, "invalid_enabled")
		}
		en := flag(v)
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "UPDATE users SET enabled=?,session_version=session_version+1,mode_revision=mode_revision+1 WHERE id=? AND role='vip'", en, uid)
			exec(tx, "DELETE FROM feed_tokens WHERE user_id=?", uid)
			audit(tx, str(c.Actor["id"]), "update_user", uid)
		})
		return M{"ok": true}
	})
	s.handle(m, "POST /api/v2/admin/users/{id}/password", func(c *C) any {
		c.admin()
		uid := c.R.PathValue("id")
		target := one(c.DB, "SELECT role FROM users WHERE id=?", uid)
		if target == nil {
			fail(404, "not_found")
		}
		if target["role"] != "vip" || uid == c.Actor["id"] {
			fail(403, "admin_immutable")
		}
		hash := accountNewPassword(c.body()["newPassword"])
		transaction(c.DB, func(tx *sql.Tx) {
			if exec(tx, "UPDATE users SET password_hash=?,session_version=session_version+1 WHERE id=? AND role='vip'", hash, uid) == 0 {
				fail(404, "not_found")
			}
			exec(tx, "UPDATE sessions SET revoked=1 WHERE user_id=?", uid)
			audit(tx, str(c.Actor["id"]), "reset_member_password", uid)
		})
		return M{"ok": true}
	})
	s.handle(m, "DELETE /api/v2/admin/users/{id}", func(c *C) any {
		c.admin()
		uid := c.R.PathValue("id")
		target := one(c.DB, "SELECT role FROM users WHERE id=?", uid)
		if target == nil {
			fail(404, "not_found")
		}
		if target["role"] != "vip" {
			fail(403, "admin_immutable")
		}
		transaction(c.DB, func(tx *sql.Tx) {
			if exec(tx, "DELETE FROM users WHERE id=? AND role='vip'", uid) == 0 {
				fail(404, "not_found")
			}
			audit(tx, str(c.Actor["id"]), "delete_user", uid)
		})
		return M{"ok": true}
	})
	s.handle(m, "GET /api/v2/me/devices", func(c *C) any {
		return rows(c.DB, "SELECT id,kind,last_seen,revoked FROM devices WHERE user_id=?", c.Actor["id"])
	})
	s.handle(m, "DELETE /api/v2/me/devices/{id}", func(c *C) any {
		did := c.R.PathValue("id")
		uid := c.Actor["id"]
		transaction(c.DB, func(tx *sql.Tx) {
			if one(tx, "SELECT id FROM devices WHERE id=? AND user_id=?", did, uid) == nil {
				fail(404, "not_found")
			}
			exec(tx, "UPDATE devices SET revoked=1 WHERE id=? AND user_id=?", did, uid)
			exec(tx, "UPDATE sessions SET revoked=1 WHERE user_id=? AND device_id=?", uid, did)
			exec(tx, "DELETE FROM pairs WHERE mobile_id=? OR tv_id=?", did, did)
			exec(tx, "DELETE FROM pair_tickets WHERE tv_id=? OR claimed_id=?", did, did)
			audit(tx, str(uid), "revoke_device", did)
		})
		return M{"ok": true}
	})
	s.tvLoginRoutes(m)
	s.clientRoutes(m)
	s.lanPairRoutes(m)
	s.mediaSettingsRoutes(m)
	s.driveSettingsRoutes(m)
	s.driveQrRoutes(m)
}
func adminCapabilities() M {
	return M{"clientUpdates": true, "recycleBin": true, "driveSettings": true, "driveQr": true, "sharedMetadata": true, "adminWebOnly": true}
}
func accountKind(k string) bool {
	switch k {
	case "android_phone", "android_pad", "android_tv", "windows", "ios_phone", "ios_pad":
		return true
	}
	return false
}
func accountMobile(k string) bool {
	switch k {
	case "android_phone", "android_pad", "ios_phone", "ios_pad":
		return true
	}
	return false
}
func accountDevice(c *C, kinds ...string) M {
	a := c.Actor
	if a["role"] != "vip" {
		fail(403, "vip_required")
	}
	if a["device_id"] == nil || str(a["kind"]) == "" {
		fail(403, "wrong_device")
	}
	if len(kinds) > 0 {
		for _, k := range kinds {
			if a["kind"] == k {
				return a
			}
		}
		fail(403, "wrong_device")
	}
	return a
}
func accountMobileDevice(c *C) M {
	a := accountDevice(c)
	if !accountMobile(str(a["kind"])) {
		fail(403, "wrong_device")
	}
	return a
}
