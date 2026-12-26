package main

import (
	"database/sql"
	"net/http"
	"regexp"
	"strings"
	"unicode/utf8"
)

var accountIdentifier = regexp.MustCompile("^[a-zA-Z0-9_-]{1,128}$")

func lanIdentifier(v any) string {
	s, ok := v.(string)
	if !ok || !accountIdentifier.MatchString(s) {
		fail(400, "invalid_identifier")
	}
	return s
}
func lanField(v any, max int) string {
	s, ok := v.(string)
	if !ok || len(s) == 0 || accountLength(s) > max || !utf8.ValidString(s) {
		fail(400, "invalid_page")
	}
	if strings.TrimSpace(s) == "" {
		fail(400, "invalid_page")
	}
	for _, r := range s {
		if r < 32 || r == 127 {
			fail(400, "invalid_page")
		}
	}
	return s
}
func checkedPage(v any) M {
	p, ok := v.(map[string]any)
	if !ok {
		fail(400, "invalid_page")
	}
	if p["kind"] != "vod" {
		fail(400, "invalid_page")
	}
	for k := range p {
		switch k {
		case "kind", "lineId", "vodId", "title", "groupId", "episodeId", "positionMs":
		default:
			fail(400, "invalid_page")
		}
	}
	pos := int64(0)
	if v, ok := p["positionMs"]; ok {
		pos = revision(v)
	}
	if pos > 2147483647 {
		fail(400, "invalid_page")
	}
	_, g := p["groupId"]
	_, e := p["episodeId"]
	if g != e {
		fail(400, "invalid_page")
	}
	out := M{"kind": "vod", "lineId": lanIdentifier(p["lineId"]), "vodId": lanField(p["vodId"], 512), "title": lanField(p["title"], 200), "positionMs": pos}
	if g {
		out["groupId"] = lanField(p["groupId"], 200)
		out["episodeId"] = lanField(p["episodeId"], 200)
	}
	return out
}
func (s *Server) lanPairRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/lan-pairs", func(c *C) any {
		if c.Actor["kind"] != "android_tv" {
			a := accountMobileDevice(c)
			return rows(c.DB, "SELECT p.id AS pairId,p.tv_id AS tvId FROM lan_pairs l JOIN pairs p ON p.id=l.pair_id JOIN devices d ON d.id=p.tv_id JOIN users u ON u.id=d.user_id WHERE p.mobile_id=? AND p.status='active' AND d.revoked=0 AND u.enabled=1", a["device_id"])
		}
		tv := accountDevice(c, "android_tv")["device_id"]
		return rows(c.DB, "SELECT l.client_id AS clientId,p.id AS pairId,p.mobile_id AS mobileId FROM lan_pairs l JOIN pairs p ON p.id=l.pair_id WHERE l.tv_id=? AND p.status='active'", tv)
	})
	s.handle(m, "POST /api/v2/lan-pair-tickets", func(c *C) any {
		tv := accountDevice(c, "android_tv")["device_id"]
		client := lanIdentifier(c.body(1024)["clientId"])
		code, n := token(), now()
		expires := n + 120000
		success := false
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "DELETE FROM lan_pair_tickets WHERE expires_at<=? OR (tv_id=? AND client_id=?)", n, tv, client)
			success = exec(tx, "INSERT INTO lan_pair_tickets(digest,tv_id,client_id,expires_at) SELECT ?,?,?,? WHERE (SELECT count(*) FROM lan_pair_tickets WHERE tv_id=?)<32 AND EXISTS(SELECT 1 FROM devices WHERE id=? AND revoked=0)", digest(code), tv, client, expires, tv, tv) == 1
		})
		if !success {
			fail(409, "ticket_limit")
		}
		return M{"code": code, "expiresAt": expires, "tvId": tv}
	})
	s.handle(m, "POST /api/v2/lan-pairs", func(c *C) any {
		mobile := accountMobileDevice(c)["device_id"]
		b := c.body(1024)
		tv := lanIdentifier(b["tvId"])
		code, ok := b["code"].(string)
		if !ok || !accountHex64.MatchString(code) {
			fail(400, "invalid_ticket")
		}
		hash, n := digest(code), now()
		success := false
		transaction(c.DB, func(tx *sql.Tx) {
			g := one(tx, "SELECT t.client_id FROM lan_pair_tickets t JOIN devices d ON d.id=t.tv_id JOIN users u ON u.id=d.user_id WHERE t.digest=? AND t.tv_id=? AND t.expires_at>? AND d.revoked=0 AND u.enabled=1", hash, tv, n)
			if g == nil {
				return
			}
			client := g["client_id"]
			exec(tx, "DELETE FROM pairs WHERE tv_id=? AND mobile_id!=? AND id IN(SELECT pair_id FROM lan_pairs WHERE tv_id=? AND client_id=?)", tv, mobile, tv, client)
			exec(tx, "INSERT INTO pairs(id,mobile_id,tv_id,status) VALUES(?,?,?,'active') ON CONFLICT(mobile_id,tv_id) DO UPDATE SET status='active'", id(), mobile, tv)
			p := one(tx, "SELECT id FROM pairs WHERE mobile_id=? AND tv_id=? AND status='active'", mobile, tv)
			if p == nil {
				fail(409, "ticket_unavailable")
			}
			exec(tx, "INSERT INTO lan_pairs(pair_id,tv_id,client_id) VALUES(?,?,?) ON CONFLICT(pair_id) DO UPDATE SET client_id=excluded.client_id", p["id"], tv, client)
			exec(tx, "DELETE FROM lan_pair_tickets WHERE digest=? AND tv_id=?", hash, tv)
			success = true
		})
		if !success {
			fail(409, "ticket_unavailable")
		}
		return M{"tvId": tv, "status": "active"}
	})
	s.handle(m, "DELETE /api/v2/lan-pairs/{clientId}", func(c *C) any {
		tv := accountDevice(c, "android_tv")["device_id"]
		client := lanIdentifier(c.R.PathValue("clientId"))
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "DELETE FROM lan_pair_tickets WHERE tv_id=? AND client_id=?", tv, client)
			exec(tx, "DELETE FROM pairs WHERE tv_id=? AND id IN(SELECT pair_id FROM lan_pairs WHERE tv_id=? AND client_id=?)", tv, tv, client)
		})
		return M{"ok": true}
	})
}
