package main

import (
	"database/sql"
	"encoding/hex"
	"net/http"
	"strings"
)

// This cookie contains at most four opaque selectors. Each needs both the
// current web family and CSRF. Neither /me nor /refresh accepts selectors.
const accountsCookie = "__Host-ct-accounts"

func accountSlotHash(family, key string) string {
	return "switch:" + digest(family+":"+key)
}
func accountSlots(c *C) []string {
	ck, err := c.R.Cookie(accountsCookie)
	if err != nil {
		return nil
	}
	var keys []string
	seen := make(map[string]bool)
	for i, key := range strings.Split(ck.Value, ".") {
		if i == 4 {
			break
		}
		if len(key) != 64 || seen[key] || strings.ToLower(key) != key {
			continue
		}
		if _, err := hex.DecodeString(key); err == nil {
			seen[key] = true
			keys = append(keys, key)
		}
	}
	return keys
}
func setAccountSlots(c *C, keys []string) {
	ttl := 30 * 86400
	if len(keys) == 0 {
		ttl = -1
	}
	http.SetCookie(c.W, &http.Cookie{Name: accountsCookie, Value: strings.Join(keys, "."), Path: "/", Secure: true, HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: ttl})
}

func forgetAccounts(c *C, family string) {
	if _, err := c.R.Cookie(accountsCookie); err != nil {
		return
	}
	if family != "" {
		for _, key := range accountSlots(c) {
			exec(c.DB, "UPDATE sessions SET revoked=1 WHERE device_id IS NULL AND refresh_hash=?", accountSlotHash(family, key))
		}
	}
	setAccountSlots(c, nil)
}

func switchAccount(c *C) any {
	active := c.Actor
	if active["device_id"] != nil {
		fail(403, "forbidden")
	}
	b := c.body()
	if _, exists := b["clientKind"]; exists {
		fail(400, "invalid")
	}
	var user M
	var target string
	_, direct := b["id"]
	if direct {
		if len(b) != 1 {
			fail(400, "invalid")
		}
		accountRate(c, "switch", accountIP(c), 20)
		target = textField(b["id"])
	} else {
		accountRate(c, "login", accountIP(c), 20)
		user = accountPasswordUser(c, b, true)
		target = str(user["id"])
	}
	if target == active["id"] {
		fail(400, "same_account")
	}
	rc, err := c.R.Cookie(refreshCookie)
	if err != nil || len(rc.Value) != 64 {
		fail(401, "unauthenticated")
	}
	access, refresh, csrf := token(), token(), token()
	keys := []string{token()}
	activeFamily := str(active["family"])
	transaction(c.DB, func(tx *sql.Tx) {
		n := now()
		current := one(tx, `SELECT s.* FROM sessions s JOIN users u ON u.id=s.user_id
			WHERE s.id=? AND s.revoked=0 AND s.device_id IS NULL AND s.refresh_hash=?
			AND s.access_until>? AND s.refresh_until>? AND u.enabled=1 AND s.version=u.session_version`,
			active["session_id"], digest(rc.Value), n, n)
		if current == nil {
			fail(409, "login_required")
		}
		family, until := id(), n+30*86400000
		// Only parked, unrevoked browser sessions with a matching account
		// version and a live refresh window qualify for reactivation.
		for _, key := range accountSlots(c) {
			hash := accountSlotHash(activeFamily, key)
			row := one(tx, `SELECT u.id,u.username,u.role,u.session_version,s.family,s.refresh_until
				FROM sessions s JOIN users u ON u.id=s.user_id
				WHERE s.refresh_hash=? AND s.device_id IS NULL AND s.access_until=0
				AND s.revoked=0 AND u.enabled=1 AND s.version=u.session_version AND s.refresh_until>?`, hash, n)
			if row != nil && row["id"] != target && len(keys) < 4 {
				keys = append(keys, key)
				continue
			}
			if direct && row != nil && row["id"] == target {
				user, family, until = row, str(row["family"]), num(row["refresh_until"])
			}
			exec(tx, "UPDATE sessions SET revoked=1 WHERE refresh_hash=?", hash)
		}
		if !direct {
			user = one(tx, "SELECT id,username,role,session_version FROM users WHERE id=? AND enabled=1 AND session_version=? AND password_hash=?", target, user["session_version"], user["password_hash"])
		}
		if user == nil {
			fail(409, "login_required")
		}
		for _, key := range keys[1:] {
			exec(tx, "UPDATE sessions SET refresh_hash=? WHERE refresh_hash=?", accountSlotHash(family, key), accountSlotHash(activeFamily, key))
		}
		exec(tx, "UPDATE sessions SET revoked=1 WHERE id=?", current["id"])
		// Retire the original refresh token and retain the absolute expiry.
		exec(tx, `INSERT INTO sessions VALUES(?,?,NULL,?,?,?,?,?,0,?,0)`, id(), active["id"], activeFamily, current["version"], digest(token()), accountSlotHash(family, keys[0]), digest(token()), current["refresh_until"])
		exec(tx, `INSERT INTO sessions VALUES(?,?,NULL,?,?,?,?,?,?,?,0)`, id(), target, family, user["session_version"], digest(access), digest(refresh), digest(csrf), min(n+900000, until), until)
	})
	setAccountSlots(c, keys)
	out := accountCredentials(c, access, refresh, csrf, true)
	out["user"] = M{"adminApi": "go-v1", "adminCapabilities": adminCapabilities(), "id": user["id"], "username": user["username"], "role": user["role"]}
	return out
}
