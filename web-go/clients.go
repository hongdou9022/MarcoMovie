package main

import (
	"database/sql"
	"math"
	"net/http"
	"regexp"
	"strconv"
	"strings"
)

type accountField struct {
	kind       string
	def        any
	min, max   float64
	choices    []string
	mobile, tv bool
}

var accountFields = map[string]accountField{
	"playbackSpeed":     {kind: "number", def: 1, min: .25, max: 4},
	"resume":            {kind: "boolean", def: true},
	"skipIntroSeconds":  {kind: "integer", def: 0, min: 0, max: 3600},
	"skipOutroSeconds":  {kind: "integer", def: 0, min: 0, max: 3600},
	"subtitleScale":     {kind: "number", def: 1, min: .5, max: 3},
	"danmuEnabled":      {kind: "boolean", def: true},
	"danmuSize":         {kind: "number", def: 1, min: .5, max: 3},
	"danmuOpacity":      {kind: "number", def: .8, min: 0, max: 1},
	"danmuArea":         {kind: "number", def: .75, min: .1, max: 1},
	"danmuBlockedWords": {kind: "array", def: []any{}},
	"theme":             {kind: "string", def: "system", choices: []string{"system", "light", "dark"}},
	"videoEngine":       {kind: "string", def: "auto", choices: []string{"auto", "native", "mpv", "exo", "ijk", "mdk", "avplayer", "range_proxy", "media_kit"}},
	"hardwareDecode":    {kind: "boolean", def: true},
	"HDR":               {kind: "string", def: "auto", choices: []string{"auto", "sdr", "hdr"}},
	"remoteNavigation":  {kind: "string", def: "auto", choices: []string{"auto", "dpad"}, tv: true},
	"gestures":          {kind: "boolean", def: true, mobile: true},
}

func accountFieldOK(f accountField, kind string) bool {
	return (!f.mobile || accountMobile(kind)) && (!f.tv || kind == "android_tv")
}
func accountPrefs(v any, kind string) M {
	m, ok := v.(map[string]any)
	if !ok {
		fail(400, "invalid_settings")
	}
	for k, x := range m {
		f, ok := accountFields[k]
		if !ok || !accountFieldOK(f, kind) {
			fail(400, "unknown_setting")
		}
		switch f.kind {
		case "number", "integer":
			n, ok := x.(float64)
			if !ok || math.IsNaN(n) || math.IsInf(n, 0) || n < f.min || n > f.max || (f.kind == "integer" && n != math.Trunc(n)) {
				fail(400, "invalid_setting")
			}
		case "boolean":
			if _, ok := x.(bool); !ok {
				fail(400, "invalid_setting")
			}
		case "string":
			t, ok := x.(string)
			if !ok {
				fail(400, "invalid_setting")
			}
			if len(f.choices) > 0 {
				found := false
				for _, c := range f.choices {
					if c == t {
						found = true
					}
				}
				if !found {
					fail(400, "invalid_setting")
				}
			}
		case "array":
			xs, ok := x.([]any)
			if !ok || len(xs) > 100 {
				fail(400, "invalid_setting")
			}
			for _, v := range xs {
				s, ok := v.(string)
				if !ok || accountLength(s) > 80 {
					fail(400, "invalid_setting")
				}
			}
		}
	}
	return m
}

var accountETag = regexp.MustCompile("^\"[0-9]+\"$")
var accountScheduleSite = regexp.MustCompile("^ct_[A-Za-z0-9_-]{1,100}$")
var accountScheduleVod = regexp.MustCompile("^[A-Za-z0-9._-]{1,128}$")
var accountYear = regexp.MustCompile("^[0-9]{4}$")
var accountPushID = regexp.MustCompile("^[\\p{L}\\p{N}_ .()-]+$")

func accountPushIdent(v any) string {
	s, ok := v.(string)
	if !ok || len(s) == 0 || accountLength(s) > 128 || !accountPushID.MatchString(s) {
		fail(400, "invalid_identifier")
	}
	return s
}
func accountMatch(c *C) int64 {
	h := c.R.Header.Get("If-Match")
	if !accountETag.MatchString(h) {
		fail(428, "if_match_required")
	}
	n, e := strconv.ParseInt(h[1:len(h)-1], 10, 64)
	if e != nil || n > 9007199254740991 {
		fail(400, "invalid")
	}
	return n
}
func accountTag(c *C, tag string) bool {
	c.W.Header().Set("ETag", tag)
	if c.R.Header.Get("If-None-Match") == tag {
		c.W.WriteHeader(http.StatusNotModified)
		return true
	}
	return false
}
func accountRevTag(n any) string { return "\"" + strconv.FormatInt(num(n), 10) + "\"" }
func accountPrefResponse(r M) M {
	r["fields"] = parse(str(r["fields"]))
	return r
}
func accountSchedule(v any) []any {
	xs, ok := v.([]any)
	if !ok || len(xs) > 200 {
		fail(400, "invalid_schedule")
	}
	seen := map[string]bool{}
	for _, x := range xs {
		item, ok := x.(map[string]any)
		if !ok {
			fail(400, "invalid_schedule")
		}
		for k := range item {
			switch k {
			case "title", "days", "site", "vod", "year":
			default:
				fail(400, "invalid_schedule")
			}
		}
		title, ok := item["title"].(string)
		if !ok || title == "" || strings.TrimSpace(title) != title || accountLength(title) > 100 || strings.Contains(title, "://") || seen[title] {
			fail(400, "invalid_schedule")
		}
		for _, r := range title {
			if r < 32 || r == 127 {
				fail(400, "invalid_schedule")
			}
		}
		seen[title] = true
		days, ok := item["days"].(float64)
		if !ok || math.Trunc(days) != days || days < 0 || days > 127 {
			fail(400, "invalid_schedule")
		}
		if y, ok := item["year"]; ok {
			s, ok := y.(string)
			if !ok || !accountYear.MatchString(s) {
				fail(400, "invalid_schedule")
			}
		}
		_, site := item["site"]
		_, vod := item["vod"]
		if site || vod {
			s, ok := item["site"].(string)
			z, ok2 := item["vod"].(string)
			if !ok || !ok2 || !accountScheduleSite.MatchString(s) || !accountScheduleVod.MatchString(z) {
				fail(400, "invalid_schedule")
			}
		}
	}
	return xs
}
func (s *Server) clientRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/me/series-schedule", func(c *C) any {
		a := accountDevice(c, "android_phone", "android_pad", "android_tv", "windows", "ios_phone", "ios_pad")
		r := one(c.DB, "SELECT revision,fields FROM client_settings WHERE user_id=? AND kind='series_schedule'", a["id"])
		rev := int64(0)
		var items any = []any{}
		if r != nil {
			rev = num(r["revision"])
			items = parse(str(r["fields"]))
		}
		if accountTag(c, accountRevTag(rev)) {
			return nil
		}
		return M{"revision": rev, "items": items}
	})
	s.handle(m, "PATCH /api/v2/me/series-schedule", func(c *C) any {
		a := accountDevice(c, "android_phone", "android_pad", "android_tv", "windows", "ios_phone", "ios_pad")
		expected := accountMatch(c)
		b := c.body(196608)
		if len(b) != 1 {
			fail(400, "invalid_schedule")
		}
		items := accountSchedule(b["items"])
		var r M
		if expected == 0 {
			r = one(c.DB, "INSERT OR IGNORE INTO client_settings(user_id,kind,schema_version,revision,updated_at,fields) VALUES(?,'series_schedule',1,1,?,?) RETURNING revision", a["id"], now(), stringify(items))
		} else {
			r = one(c.DB, "UPDATE client_settings SET fields=?,revision=revision+1,updated_at=? WHERE user_id=? AND kind='series_schedule' AND revision=? RETURNING revision", stringify(items), now(), a["id"], expected)
		}
		if r == nil {
			fail(412, "precondition")
		}
		c.W.Header().Set("ETag", accountRevTag(r["revision"]))
		return M{"revision": r["revision"], "items": items}
	})
	s.handle(m, "POST /api/v2/me/settings/bootstrap", func(c *C) any {
		a := accountDevice(c)
		kind := str(a["kind"])
		b := c.body()
		v := any(b)
		if f, ok := b["fields"]; ok && f != nil {
			v = f
		}
		prefs := accountPrefs(v, kind)
		data, specific := M{}, M{}
		for k, f := range accountFields {
			if !accountFieldOK(f, kind) {
				continue
			}
			data[k] = f.def
			if f.mobile || f.tv || k == "videoEngine" || k == "hardwareDecode" || k == "HDR" {
				specific[k] = f.def
				if x, ok := prefs[k]; ok {
					specific[k] = x
				}
			}
		}
		for k, x := range prefs {
			data[k] = x
		}
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "INSERT OR IGNORE INTO settings_roots VALUES(?,?)", a["id"], kind)
			exec(tx, "INSERT OR IGNORE INTO client_settings(user_id,kind,schema_version,revision,source_kind,source_revision,updated_at,fields) SELECT ?,?,1,1,CASE WHEN r.kind!=? THEN r.kind END,CASE WHEN r.kind!=? THEN s.revision END,?,CASE WHEN s.fields IS NULL THEN ? ELSE json_patch(json_remove(s.fields,'$.videoEngine','$.hardwareDecode','$.HDR','$.remoteNavigation','$.gestures'),?) END FROM settings_roots r LEFT JOIN client_settings s ON s.user_id=r.user_id AND s.kind=r.kind WHERE r.user_id=?", a["id"], kind, kind, kind, now(), stringify(data), stringify(specific), a["id"])
		})
		r := one(c.DB, "SELECT * FROM client_settings WHERE user_id=? AND kind=?", a["id"], kind)
		return accountPrefResponse(r)
	})
	s.handle(m, "GET /api/v2/me/settings/{kind}", func(c *C) any {
		a := c.Actor
		kind := c.R.PathValue("kind")
		if a["kind"] != nil && a["kind"] != kind {
			fail(403, "wrong_device")
		}
		r := one(c.DB, "SELECT kind,schema_version,revision,source_kind,source_revision,updated_at,fields FROM client_settings WHERE user_id=? AND kind=?", a["id"], kind)
		if r == nil {
			fail(404, "not_found")
		}
		c.W.Header().Set("ETag", accountRevTag(r["revision"]))
		if a["kind"] == nil {
			delete(r, "fields")
			return r
		}
		return accountPrefResponse(r)
	})
	s.handle(m, "PATCH /api/v2/me/settings/{kind}", func(c *C) any {
		a := accountDevice(c)
		kind := str(a["kind"])
		if c.R.PathValue("kind") != kind {
			fail(403, "wrong_device")
		}
		expected := accountMatch(c)
		b := c.body()
		v := any(b)
		if f, ok := b["fields"]; ok && f != nil {
			v = f
		}
		patch := accountPrefs(v, kind)
		r := one(c.DB, "UPDATE client_settings SET fields=json_patch(fields,?),revision=revision+1,updated_at=? WHERE user_id=? AND kind=? AND revision=? RETURNING kind,schema_version,revision,updated_at,fields", stringify(patch), now(), a["id"], kind, expected)
		if r == nil {
			fail(412, "precondition")
		}
		c.W.Header().Set("ETag", accountRevTag(r["revision"]))
		return accountPrefResponse(r)
	})
	s.handle(m, "POST /api/v2/pair-tickets", func(c *C) any {
		a := accountDevice(c, "android_tv")
		code := strings.ToUpper(token()[:12])
		n := now()
		until := n + 120000
		transaction(c.DB, func(tx *sql.Tx) {
			exec(tx, "DELETE FROM pair_tickets WHERE tv_id=? OR expires_at<=?", a["device_id"], n)
			exec(tx, "INSERT INTO pair_tickets(digest,tv_id,expires_at) VALUES(?,?,?)", digest(code), a["device_id"], until)
		})
		return M{"code": code, "expiresAt": until}
	})
	s.handle(m, "POST /api/v2/pairs", func(c *C) any {
		a := accountMobileDevice(c)
		code := strings.ToUpper(textField(c.body()["code"], 12))
		h := digest(code)
		n := now()
		pid := id()
		var out M
		transaction(c.DB, func(tx *sql.Tx) {
			if exec(tx, "UPDATE pair_tickets SET claimed_id=? WHERE digest=? AND claimed_id IS NULL AND expires_at>? AND EXISTS(SELECT 1 FROM devices d WHERE d.id=tv_id AND d.user_id=? AND d.revoked=0)", a["device_id"], h, n, a["id"]) == 0 {
				fail(409, "ticket_unavailable")
			}
			exec(tx, "INSERT INTO pairs(id,mobile_id,tv_id,status) SELECT ?,?,tv_id,'pending' FROM pair_tickets WHERE digest=? AND claimed_id=? AND expires_at>? ON CONFLICT(mobile_id,tv_id) DO NOTHING", pid, a["device_id"], h, a["device_id"], n)
			out = one(tx, "SELECT p.id,p.status FROM pairs p JOIN pair_tickets t ON t.tv_id=p.tv_id WHERE t.digest=? AND p.mobile_id=?", h, a["device_id"])
		})
		return out
	})
	s.handle(m, "GET /api/v2/pairs", func(c *C) any {
		a := accountDevice(c)
		return rows(c.DB, "SELECT p.id,p.status,p.mobile_id,p.tv_id FROM pairs p WHERE (p.mobile_id=? OR p.tv_id=?) AND (p.status='active' OR EXISTS(SELECT 1 FROM pair_tickets t WHERE t.tv_id=p.tv_id AND t.claimed_id=p.mobile_id AND t.expires_at>?))", a["device_id"], a["device_id"], now())
	})
	s.handle(m, "POST /api/v2/pairs/{id}/confirm", func(c *C) any {
		a := accountDevice(c, "android_tv")
		b := c.body()
		accept, ok := b["accept"].(bool)
		if !ok {
			fail(400, "invalid")
		}
		status := "rejected"
		if accept {
			status = "active"
		}
		pid := c.R.PathValue("id")
		var changed int64
		transaction(c.DB, func(tx *sql.Tx) {
			changed = exec(tx, "UPDATE pairs SET status=? WHERE id=? AND tv_id=? AND status='pending' AND EXISTS(SELECT 1 FROM pair_tickets t WHERE t.tv_id=pairs.tv_id AND t.claimed_id=pairs.mobile_id AND t.expires_at>?)", status, pid, a["device_id"], now())
			if changed == 0 {
				return
			}
			exec(tx, "DELETE FROM pair_tickets WHERE tv_id=? AND claimed_id=(SELECT mobile_id FROM pairs WHERE id=? AND tv_id=? AND status IN('active','rejected'))", a["device_id"], pid, a["device_id"])
			exec(tx, "DELETE FROM pairs WHERE id=? AND tv_id=? AND status='rejected'", pid, a["device_id"])
		})
		if changed == 0 {
			fail(409, "expired_or_missing")
		}
		return M{"accepted": accept}
	})
	s.handle(m, "DELETE /api/v2/pairs/{id}", func(c *C) any {
		a := accountDevice(c)
		if exec(c.DB, "DELETE FROM pairs WHERE id=? AND (tv_id=? OR mobile_id=?)", c.R.PathValue("id"), a["device_id"], a["device_id"]) == 0 {
			fail(404, "not_found")
		}
		return M{"ok": true}
	})
	s.pushRoutes(m)
}
func (s *Server) expire(ms int64) {
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, "UPDATE pushes SET status='expired',payload=NULL,lease_hash=NULL,lease_until=NULL,finished_at=? WHERE status IN('queued','claimed') AND expires_at<=?", ms, ms)
		exec(tx, "DELETE FROM pushes WHERE finished_at<?", ms-86400000)
		exec(tx, "DELETE FROM pair_tickets WHERE expires_at<=?", ms)
		exec(tx, "DELETE FROM sessions WHERE refresh_until<=?", ms)
		exec(tx, "DELETE FROM auth_attempts WHERE bucket<?", ms/60000-5)
		exec(tx, "DELETE FROM tv_login_tickets WHERE expires_at<=?", ms)
		exec(tx, "DELETE FROM drive_qr_sessions WHERE expires_at<=?", ms)
		exec(tx, "DELETE FROM lan_pair_tickets WHERE expires_at<=?", ms)
	})
}
func (s *Server) pushRoutes(m *http.ServeMux) {
	s.handle(m, "POST /api/v2/pushes", func(c *C) any {
		a := accountMobileDevice(c)
		b := c.body()
		_, page := b["page"]
		allowed := []string{"messageId", "targetDeviceId", "publishedRevision", "lineId", "vodId", "groupId", "episodeId", "positionMs"}
		if page {
			allowed = []string{"messageId", "targetDeviceId", "page"}
		}
		if len(b) != len(allowed) {
			fail(400, "invalid_push")
		}
		for k := range b {
			ok := false
			for _, a := range allowed {
				if k == a {
					ok = true
					break
				}
			}
			if !ok {
				fail(400, "invalid_push")
			}
		}
		msg, tv := accountPushIdent(b["messageId"]), accountPushIdent(b["targetDeviceId"])
		if page && !accountIdentifier.MatchString(msg) {
			fail(400, "invalid_identifier")
		}
		payload := M{}
		if page {
			payload["page"] = checkedPage(b["page"])
		} else {
			for _, k := range []string{"lineId", "vodId", "groupId", "episodeId"} {
				payload[k] = accountPushIdent(b[k])
			}
			payload["positionMs"] = revision(b["positionMs"])
			payload["publishedRevision"] = revision(b["publishedRevision"])
		}
		var result M
		transaction(c.DB, func(tx *sql.Tx) {
			p := one(tx, "SELECT p.id,d.user_id AS owner FROM pairs p JOIN devices d ON d.id=p.tv_id JOIN users u ON u.id=d.user_id WHERE p.mobile_id=? AND p.tv_id=? AND p.status='active' AND d.revoked=0 AND u.enabled=1", a["device_id"], tv)
			if p == nil || (!page && p["owner"] != a["id"]) {
				fail(403, "unpaired")
			}
			if page && one(tx, "SELECT 1 FROM lan_pairs WHERE pair_id=?", p["id"]) == nil {
				fail(403, "lan_pair_required")
			}
			n := now()
			ttl := int64(300000)
			if page {
				ttl = 86400000
			}
			data := stringify(payload)
			exec(tx, "INSERT INTO pushes(id,pair_id,status,payload,created_at,expires_at) SELECT ?,p.id,'queued',?,?,? FROM pairs p WHERE p.id=? AND p.status='active' AND (SELECT COUNT(*) FROM pushes WHERE pair_id=p.id AND expires_at>? AND status IN('queued','claimed'))<20 ON CONFLICT(id) DO NOTHING", msg, data, n, n+ttl, p["id"], n)
			result = one(tx, "SELECT status,payload FROM pushes WHERE id=? AND pair_id=?", msg, p["id"])
			if result == nil {
				fail(409, "capacity_or_conflict")
			}
			if result["payload"] != nil && result["payload"] != data {
				fail(409, "message_id_reused")
			}
		})
		return M{"messageId": msg, "status": result["status"]}
	})
	s.handle(m, "POST /api/v2/pushes/claim", func(c *C) any {
		a := accountDevice(c, "android_tv")
		lease, n := token(), now()
		s.expire(n)
		r := one(c.DB, "UPDATE pushes SET status='claimed',lease_hash=?,lease_until=? WHERE id=(SELECT m.id FROM pushes m JOIN pairs p ON p.id=m.pair_id WHERE p.tv_id=? AND p.status='active' AND m.expires_at>? AND (m.status='queued' OR(m.status='claimed' AND m.lease_until<=?)) ORDER BY json_type(m.payload,'$.page') IS NOT NULL DESC,m.created_at,m.id LIMIT 1) RETURNING id,payload,expires_at", digest(lease), n+30000, a["device_id"], n, n)
		var msg any
		if r != nil {
			p, ok := parse(str(r["payload"])).(map[string]any)
			if !ok {
				fail(500, "internal")
			}
			p["messageId"] = r["id"]
			p["expiresAt"] = r["expires_at"]
			p["lease"] = lease
			msg = p
		}
		return M{"message": msg}
	})
	for _, action := range []string{"ack", "release", "renew"} {
		act := action
		s.handle(m, "POST /api/v2/pushes/{id}/"+act, func(c *C) any {
			a := accountDevice(c, "android_tv")
			b := c.body()
			lease := digest(textField(b["lease"], 64))
			n := now()
			status := "claimed"
			var hash, until, finished any
			terminal := 0
			switch act {
			case "ack":
				status = str(b["status"])
				switch status {
				case "played", "opened", "rejected", "failed":
				default:
					fail(400, "invalid_status")
				}
				terminal = 1
				finished = n
			case "release":
				status = "queued"
			case "renew":
				hash = lease
				until = n + 30000
			}
			count := exec(c.DB, "UPDATE pushes SET status=?,lease_hash=?,lease_until=?,payload=CASE WHEN ? THEN NULL ELSE payload END,finished_at=? WHERE id=? AND pair_id IN(SELECT id FROM pairs WHERE tv_id=? AND status='active') AND status='claimed' AND lease_hash=? AND lease_until>? AND expires_at>?", status, hash, until, terminal, finished, c.R.PathValue("id"), a["device_id"], lease, n, n)
			if count == 0 {
				fail(409, "stale_lease")
			}
			return M{"status": status}
		})
	}
	s.handle(m, "GET /api/v2/pushes/{id}", func(c *C) any {
		a := accountDevice(c)
		s.expire(now())
		r := one(c.DB, "SELECT m.id,m.status,m.finished_at FROM pushes m JOIN pairs p ON p.id=m.pair_id WHERE m.id=? AND(p.mobile_id=? OR p.tv_id=?)", c.R.PathValue("id"), a["device_id"], a["device_id"])
		if r == nil {
			fail(404, "not_found")
		}
		return r
	})
}
