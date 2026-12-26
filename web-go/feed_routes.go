package main

import (
	"database/sql"
	"net/http"
	"time"
)

const feedEligible = "(f.enabled=1 OR EXISTS(SELECT 1 FROM feed_flags ff JOIN users u ON ff.user_id=u.id WHERE ff.feed_id=f.id AND ff.enabled=1 AND u.enabled=1 AND u.role='vip'))"

func feedBusinessDay(ms int64) string {
	return time.UnixMilli(ms).UTC().Add(8 * time.Hour).Format("2006-01-02")
}
func feedEnqueue(db DBTX, fid, kind string, day any) string {
	rid := id()
	n := exec(db, "INSERT OR IGNORE INTO runs(id,feed_id,kind,day,generation,config_revision,status) SELECT ?,f.id,?,?,f.generation+1,f.revision,'pending' FROM feeds f WHERE f.id=?"+func() string {
		if kind == "daily" {
			return " AND " + feedEligible
		}
		return ""
	}(), rid, kind, day, fid)
	if n == 0 && day != nil {
		r := one(db, "SELECT id FROM runs WHERE feed_id=? AND kind=? AND day=?", fid, kind, day)
		return str(r["id"])
	}
	if n == 0 {
		return ""
	}
	exec(db, "UPDATE feeds SET generation=(SELECT generation FROM runs WHERE id=?) WHERE id=? AND generation<(SELECT generation FROM runs WHERE id=?)", rid, fid, rid)
	exec(db, "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT 'fetch:'||id,'fetch',id,config_revision,? FROM runs WHERE id=?", now(), rid)
	return rid
}
func (s *Server) daily(ms int64) {
	day := feedBusinessDay(ms)
	transaction(s.DB, func(tx *sql.Tx) {
		feeds := rows(tx, "SELECT f.id FROM feeds f WHERE "+feedEligible)
		for _, f := range feeds {
			feedEnqueue(tx, str(f["id"]), "daily", day)
		}
	})
}
func feedFailure(e error) string {
	switch e.Error() {
	case "duplicate_or_large":
		return "feed_limits"
	case "feed_timeout", "feed_unreachable", "feed_html", "feed_limits", "unapproved_feed", "duplicate_key", "invalid_config":
		return e.Error()
	}
	return "feed_refresh_failed"
}
func (s *Server) runFetch(rid string) {
	r := one(s.DB, "SELECT r.*,f.url_cipher,f.allowlist,f.denylist,f.include_list,f.live_allowlist,f.live_denylist,f.live_include_list,f.revision AS live_revision,f.generation AS live_generation FROM runs r JOIN feeds f ON f.id=r.feed_id WHERE r.id=?", rid)
	if r == nil || str(r["status"]) == "success" || str(r["status"]) == "stale" {
		return
	}
	if num(r["generation"]) != num(r["live_generation"]) || num(r["config_revision"]) != num(r["live_revision"]) {
		exec(s.DB, "UPDATE runs SET status='stale' WHERE id=?", rid)
		return
	}
	exec(s.DB, "UPDATE runs SET started_at=COALESCE(started_at,?),attempts=attempts+1 WHERE id=?", now(), rid)
	p, e := feedCollect(s, feedOpen(s, str(r["url_cipher"])), feedRules(nil, r), true)
	if e != nil {
		exec(s.DB, "UPDATE runs SET status='retry',error=? WHERE id=? AND status!='success'", feedFailure(e), rid)
		panic(e)
	}
	transaction(s.DB, func(tx *sql.Tx) {
		live := one(tx, "SELECT r.status,r.config_revision,r.generation,f.revision,f.generation AS live_generation FROM runs r JOIN feeds f ON f.id=r.feed_id WHERE r.id=?", rid)
		if live == nil || str(live["status"]) == "success" || str(live["status"]) == "stale" {
			return
		}
		if num(live["config_revision"]) != num(live["revision"]) || num(live["generation"]) != num(live["live_generation"]) {
			exec(tx, "UPDATE runs SET status='stale' WHERE id=?", rid)
			return
		}
		fid := str(r["feed_id"])
		old := rows(tx, "SELECT id,identity,payload,ordinal FROM lines WHERE feed_id=?", fid)
		was := map[string]M{}
		for _, o := range old {
			was[str(o["identity"])] = o
		}
		matched := map[string]bool{}
		added, changed, removed := 0, 0, 0
		for i, line := range p.Kept {
			matched[line.Identity] = true
			prev := was[line.Identity]
			payload := stringify(line.Site)
			if prev == nil {
				lid := id()
				added++
				enabled, priority, remark := any(1), any(nil), any("")
				if recycled := one(tx, "SELECT id,enabled,priority_override,remark FROM recycled_lines WHERE feed_id=? AND identity=?", fid, line.Identity); recycled != nil {
					lid = str(recycled["id"])
					enabled, priority, remark = recycled["enabled"], recycled["priority_override"], recycled["remark"]
				}
				exec(tx, "INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark) VALUES(?,'subscription_lines',?,?,?,?,?,?,?,?)", lid, fid, line.Identity, str(line.Site["name"]), payload, enabled, i, priority, remark)
				exec(tx, "INSERT OR IGNORE INTO line_flags SELECT user_id,?,? FROM category_defaults WHERE category='subscription_lines' AND follow=0", lid, enabled)
			} else if str(prev["payload"]) != payload || num(prev["ordinal"]) != int64(i) {
				changed++
				exec(tx, "UPDATE lines SET name=?,payload=?,ordinal=? WHERE id=?", str(line.Site["name"]), payload, i, str(prev["id"]))
			}
		}
		for _, o := range old {
			if !matched[str(o["identity"])] {
				removed++
				archiveLines(tx, "id=?", str(o["id"]))
				exec(tx, "DELETE FROM lines WHERE id=?", str(o["id"]))
			}
		}
		counts := M{}
		for k, v := range p.Counts {
			counts[k] = v
		}
		counts["vod"] = p.Vod.Counts
		counts["live"] = p.Live.Counts
		counts["before"] = len(old)
		counts["after"] = len(p.Kept)
		counts["added"] = added
		counts["changed"] = changed
		counts["removed"] = removed
		exec(tx, "UPDATE runs SET status='success',error=NULL,counts=? WHERE id=?", stringify(counts), rid)
		if added+changed+removed > 0 {
			dirtyAll(tx, removed > 0)
		}
	})
}
func feedIds(v any, max int, allowEmpty bool) []string {
	a, ok := v.([]any)
	if !ok || len(a) > max || (!allowEmpty && len(a) == 0) {
		fail(400, "invalid")
	}
	out := []string{}
	seen := map[string]bool{}
	for _, x := range a {
		n := textField(x)
		if seen[n] {
			fail(400, "invalid")
		}
		seen[n] = true
		out = append(out, n)
	}
	return out
}
func (s *Server) feedRoutes(m *http.ServeMux) {
	h := func(path string, fn func(*C) any) { s.handle(m, path, fn) }
	h("GET /api/v2/admin/feeds", func(c *C) any {
		c.admin()
		return rows(s.DB, "SELECT id,name,allowlist,denylist,include_list AS includeList,live_allowlist AS liveAllowlist,live_denylist AS liveDenylist,live_include_list AS liveIncludeList,enabled,revision,generation,ordinal FROM feeds ORDER BY ordinal,id")
	})
	h("GET /api/v2/admin/feeds/{id}", func(c *C) any {
		c.admin()
		f := one(s.DB, "SELECT * FROM feeds WHERE id=?", c.R.PathValue("id"))
		if f == nil {
			fail(404, "not_found")
		}
		out := feedRules(nil, f)
		out["id"] = f["id"]
		out["name"] = f["name"]
		out["enabled"] = f["enabled"]
		out["url"] = feedOpen(s, str(f["url_cipher"]))
		return out
	})
	save := func(c *C, newFeed bool) any {
		c.admin()
		b := c.body()
		fid := c.R.PathValue("id")
		var old M
		if newFeed {
			fid = id()
		} else {
			old = one(s.DB, "SELECT * FROM feeds WHERE id=?", fid)
			if old == nil {
				fail(404, "not_found")
			}
		}
		raw := str(b["url"])
		if _, ok := b["url"]; !ok && old != nil {
			raw = feedOpen(s, str(old["url_cipher"]))
		}
		if !feedValidURL(raw) {
			fail(400, "unapproved_feed")
		}
		name := str(b["name"])
		if _, ok := b["name"]; !ok && old != nil {
			name = str(old["name"])
		}
		name = textField(name)
		rules := feedRules(b, old)
		enabled := int64(1)
		if old != nil {
			enabled = num(old["enabled"])
		}
		if v, ok := b["enabled"]; ok {
			enabled = int64(flag(v))
		}
		cipher := feedSeal(s, raw)
		var rid string
		transaction(s.DB, func(tx *sql.Tx) {
			args := []any{name, cipher, rules["allowlist"], rules["denylist"], rules["includeList"], rules["liveAllowlist"], rules["liveDenylist"], rules["liveIncludeList"], enabled, fid}
			if newFeed {
				exec(tx, "INSERT INTO feeds(name,url_cipher,allowlist,denylist,include_list,live_allowlist,live_denylist,live_include_list,enabled,id) VALUES(?,?,?,?,?,?,?,?,?,?)", args...)
				exec(tx, "INSERT INTO feed_flags SELECT user_id,?,? FROM category_defaults WHERE category='feeds' AND follow=0", fid, enabled)
			} else {
				exec(tx, "UPDATE feeds SET name=?,url_cipher=?,allowlist=?,denylist=?,include_list=?,live_allowlist=?,live_denylist=?,live_include_list=?,enabled=?,revision=revision+1 WHERE id=?", args...)
			}
			dirtyAll(tx, false)
			audit(tx, str(c.Actor["id"]), "save_feed", fid)
			rid = feedEnqueue(tx, fid, "manual", nil)
		})
		return M{"id": fid, "runId": rid}
	}
	h("POST /api/v2/admin/feeds", func(c *C) any { return save(c, true) })
	h("PATCH /api/v2/admin/feeds/{id}", func(c *C) any { return save(c, false) })
	h("DELETE /api/v2/admin/feeds/{id}", func(c *C) any {
		c.admin()
		transaction(s.DB, func(tx *sql.Tx) { exec(tx, "DELETE FROM feeds WHERE id=?", c.R.PathValue("id")); dirtyAll(tx, true) })
		return M{"ok": true}
	})
	preview := func(c *C) any {
		c.admin()
		fid := c.R.PathValue("id")
		var f M
		if fid != "" {
			f = one(s.DB, "SELECT * FROM feeds WHERE id=?", fid)
			if f == nil {
				fail(404, "not_found")
			}
		}
		b := c.body()
		raw := str(b["url"])
		if _, ok := b["url"]; !ok && f != nil {
			raw = feedOpen(s, str(f["url_cipher"]))
		}
		if !feedValidURL(raw) {
			fail(400, "unapproved_feed")
		}
		p, e := feedCollect(s, raw, feedRules(b, f), false)
		if e != nil {
			code := feedFailure(e)
			status := 422
			if code == "feed_timeout" {
				status = 504
			} else if code == "feed_unreachable" {
				status = 502
			}
			fail(status, code)
		}
		kept := []string{}
		for _, l := range p.Kept {
			kept = append(kept, str(l.Site["name"]))
		}
		return M{"counts": p.Counts, "kept": kept, "excluded": p.Excluded, "vod": p.Vod, "live": p.Live}
	}
	h("POST /api/v2/admin/feeds/preview", preview)
	h("POST /api/v2/admin/feeds/{id}/preview", preview)
	h("POST /api/v2/admin/feeds/{id}/refresh", func(c *C) any {
		c.admin()
		fid := c.R.PathValue("id")
		var rid string
		transaction(s.DB, func(tx *sql.Tx) {
			if one(tx, "SELECT id FROM feeds WHERE id=?", fid) == nil {
				fail(404, "not_found")
			}
			rid = feedEnqueue(tx, fid, "manual", nil)
		})
		c.reply(202, M{"runId": rid})
		return nil
	})
	h("GET /api/v2/admin/runs", func(c *C) any {
		c.admin()
		return rows(s.DB, "SELECT id,feed_id,kind,day,status,error,counts,queued_at,started_at,finished_at,attempts FROM runs ORDER BY rowid DESC LIMIT 100")
	})
	h("GET /api/v2/admin/runs/{id}", func(c *C) any {
		c.admin()
		r := one(s.DB, "SELECT id,feed_id,kind,day,status,error,counts,queued_at,started_at,finished_at,attempts FROM runs WHERE id=?", c.R.PathValue("id"))
		if r == nil {
			fail(404, "not_found")
		}
		return r
	})
	h("GET /api/v2/admin/tags", func(c *C) any { c.admin(); return rows(s.DB, "SELECT id,name FROM tags ORDER BY normalized") })
	h("POST /api/v2/admin/tags", func(c *C) any {
		c.admin()
		b := c.body()
		name := textField(b["name"], 50)
		tid := id()
		exec(s.DB, "INSERT INTO tags VALUES(?,?,?)", tid, name, feedNorm(name))
		c.reply(201, M{"id": tid})
		return nil
	})
	h("PATCH /api/v2/admin/tags/{id}", func(c *C) any {
		c.admin()
		tid := c.R.PathValue("id")
		name := textField(c.body()["name"], 50)
		n := exec(s.DB, "UPDATE tags SET name=?,normalized=? WHERE id=? AND NOT EXISTS(SELECT 1 FROM tags WHERE normalized=? AND id<>?)", name, feedNorm(name), tid, feedNorm(name), tid)
		if n == 0 {
			if one(s.DB, "SELECT id FROM tags WHERE id=?", tid) == nil {
				fail(404, "not_found")
			}
			fail(409, "name_in_use")
		}
		return M{"ok": true}
	})
	h("DELETE /api/v2/admin/tags/{id}", func(c *C) any {
		c.admin()
		if exec(s.DB, "DELETE FROM tags WHERE id=?", c.R.PathValue("id")) == 0 {
			fail(404, "not_found")
		}
		return M{"ok": true}
	})
	h("PUT /api/v2/admin/lines/{id}/tags", func(c *C) any {
		c.admin()
		lid := c.R.PathValue("id")
		tags := feedIds(c.body()["tagIds"], 100, true)
		transaction(s.DB, func(tx *sql.Tx) {
			if one(tx, "SELECT id FROM lines WHERE id=?", lid) == nil {
				fail(404, "not_found")
			}
			exec(tx, "DELETE FROM line_tags WHERE line_id=?", lid)
			for _, tid := range tags {
				exec(tx, "INSERT INTO line_tags VALUES(?,?)", lid, tid)
			}
			dirtyAll(tx, false)
		})
		return M{"ok": true}
	})
	h("POST /api/v2/admin/lines/tags/batch", func(c *C) any {
		c.admin()
		b := c.body()
		ids := feedIds(b["lineIds"], 500, false)
		tags := feedIds(b["tagIds"], 100, true)
		op := str(b["operation"])
		if op != "add" && op != "remove" {
			fail(400, "invalid")
		}
		var changes int64
		transaction(s.DB, func(tx *sql.Tx) {
			for _, lid := range ids {
				if one(tx, "SELECT id FROM lines WHERE id=?", lid) == nil {
					fail(409, "catalog_changed")
				}
			}
			for _, tid := range tags {
				if one(tx, "SELECT id FROM tags WHERE id=?", tid) == nil {
					fail(409, "catalog_changed")
				}
			}
			for _, lid := range ids {
				for _, tid := range tags {
					if op == "add" {
						changes += exec(tx, "INSERT OR IGNORE INTO line_tags VALUES(?,?)", lid, tid)
					} else {
						changes += exec(tx, "DELETE FROM line_tags WHERE line_id=? AND tag_id=?", lid, tid)
					}
				}
			}
		})
		return M{"ok": true, "changes": changes}
	})
	s.backupRoutes(m)
}
