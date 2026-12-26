package main

import (
	"database/sql"
	"net/http"
	"regexp"
)

var accountHex64 = regexp.MustCompile("^[0-9a-f]{64}$")

func tvHex(v any) string {
	s, ok := v.(string)
	if !ok || !accountHex64.MatchString(s) {
		fail(400, "invalid")
	}
	return s
}
func (s *Server) tvLoginRoutes(m *http.ServeMux) {
	s.handle(m, "POST /api/v2/auth/tv/start", func(c *C) any {
		accountRate(c, "tv-login:start", accountIP(c), 20)
		install := textField(c.body(2048)["installationId"], 128)
		ticket, secret, n := token(), token(), now()
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "DELETE FROM tv_login_tickets WHERE expires_at<=?", n)
			exec(tx, "INSERT INTO tv_login_tickets(ticket_hash,secret_hash,installation,expires_at) VALUES(?,?,?,?)", digest(ticket), digest(secret), install, n+180000)
		})
		return M{"ticket": ticket, "secret": secret, "expiresAt": n + 180000}
	})
	s.handle(m, "POST /api/v2/auth/tv/exchange", func(c *C) any {
		accountRate(c, "tv-login:exchange", accountIP(c), 600)
		b := c.body(2048)
		th, sh := digest(tvHex(b["ticket"])), digest(tvHex(b["secret"]))
		n := now()
		grant := one(c.DB, "SELECT t.user_id,t.expires_at,t.consumed_at,u.username,u.role FROM tv_login_tickets t LEFT JOIN users u ON u.id=t.user_id WHERE t.ticket_hash=? AND t.secret_hash=?", th, sh)
		if grant == nil || num(grant["expires_at"]) <= n || grant["consumed_at"] != nil {
			fail(410, "ticket_unavailable")
		}
		if grant["user_id"] == nil {
			c.reply(202, M{"status": "pending"})
			return nil
		}
		nonce, access, refresh, csrf, sid := token(), token(), token(), token(), id()
		did := ""
		success := false
		transaction(c.DB, func(tx *sql.Tx) {
			changed := exec(tx, "UPDATE tv_login_tickets AS t SET consumed_at=?,consume_nonce=? WHERE t.ticket_hash=? AND t.secret_hash=? AND t.expires_at>? AND t.consumed_at IS NULL AND EXISTS(SELECT 1 FROM users u JOIN devices d ON d.id=t.approver_device AND d.user_id=u.id JOIN sessions s ON s.user_id=u.id AND s.device_id=d.id AND s.family=t.approver_family WHERE u.id=t.user_id AND u.role='vip' AND u.enabled=1 AND u.session_version=t.user_version AND d.revoked=0 AND d.kind IN ('android_phone','android_pad','ios_phone','ios_pad') AND s.revoked=0 AND s.version=u.session_version AND s.refresh_until>?) AND NOT EXISTS(SELECT 1 FROM devices d WHERE d.user_id=t.user_id AND d.installation=t.installation AND (d.kind!='android_tv' OR d.revoked!=0))", n, nonce, th, sh, n, n)
			if changed == 0 {
				return
			}
			exec(tx, "INSERT INTO devices(id,user_id,installation,kind,last_seen) SELECT ?,user_id,installation,'android_tv',? FROM tv_login_tickets WHERE consume_nonce=? ON CONFLICT(user_id,installation) DO UPDATE SET last_seen=excluded.last_seen WHERE devices.kind='android_tv' AND devices.revoked=0", id(), n, nonce)
			r := one(tx, "SELECT d.id FROM tv_login_tickets t JOIN devices d ON d.user_id=t.user_id AND d.installation=t.installation WHERE t.consume_nonce=? AND d.kind='android_tv' AND d.revoked=0", nonce)
			if r == nil {
				fail(410, "ticket_unavailable")
			}
			did = str(r["id"])
			if exec(tx, "INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked) SELECT ?,u.id,?,?,u.session_version,?,?,?,?,?,0 FROM users u WHERE u.id=? AND u.role='vip'", sid, did, id(), digest(access), digest(refresh), digest(csrf), n+900000, n+30*86400000, grant["user_id"]) != 1 {
				fail(410, "ticket_unavailable")
			}
			success = true
		})
		if !success {
			fail(410, "ticket_unavailable")
		}
		return M{"accessToken": access, "refreshToken": refresh, "expiresIn": 900, "user": M{"id": grant["user_id"], "username": grant["username"], "role": grant["role"]}, "deviceId": did}
	})
	s.handle(m, "POST /api/v2/auth/tv/approve", func(c *C) any {
		a := accountMobileDevice(c)
		accountRate(c, "tv-login:approve", str(a["device_id"]), 60)
		th := digest(tvHex(c.body(2048)["ticket"]))
		n := now()
		count := exec(c.DB, "UPDATE tv_login_tickets AS t SET user_id=?,approver_device=?,approver_family=?,user_version=(SELECT session_version FROM users WHERE id=?) WHERE ticket_hash=? AND user_id IS NULL AND consumed_at IS NULL AND expires_at>? AND EXISTS(SELECT 1 FROM sessions s JOIN users u ON u.id=s.user_id JOIN devices d ON d.id=s.device_id AND d.user_id=u.id WHERE s.id=? AND s.user_id=? AND s.device_id=? AND s.revoked=0 AND s.version=u.session_version AND s.access_until>? AND u.role='vip' AND u.enabled=1 AND d.revoked=0 AND d.kind IN ('android_phone','android_pad','ios_phone','ios_pad'))", a["id"], a["device_id"], a["family"], a["id"], th, n, a["session_id"], a["id"], a["device_id"], n)
		if count == 0 {
			fail(410, "ticket_unavailable")
		}
		return M{"ok": true}
	})
}
