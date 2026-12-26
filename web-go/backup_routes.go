package main

import (
	"database/sql"
	"fmt"
	"net/http"
	"strings"
	"time"
)

func backupWrite(s *Server, tx *sql.Tx, uid string, changes M) {
	tags := backupRows(changes["tags"])
	feeds := backupRows(changes["feeds"])
	lines := backupRows(changes["lines"])
	if len(tags)+len(feeds)+len(lines) == 0 {
		return
	}
	for _, r := range tags {
		exec(tx, "INSERT INTO tags(id,name,normalized) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,normalized=excluded.normalized", r["id"], r["name"], feedNorm(str(r["name"])))
	}
	for _, r := range feeds {
		exec(tx, `INSERT INTO feeds(id,name,url_cipher,enabled,ordinal,remark,allowlist,denylist,include_list,live_allowlist,live_denylist,live_include_list)
  VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,url_cipher=excluded.url_cipher,
  enabled=excluded.enabled,ordinal=excluded.ordinal,remark=excluded.remark,allowlist=excluded.allowlist,denylist=excluded.denylist,
  include_list=excluded.include_list,live_allowlist=excluded.live_allowlist,live_denylist=excluded.live_denylist,
  live_include_list=excluded.live_include_list,revision=feeds.revision+1`,
			r["id"], r["name"], feedSeal(s, str(r["url"])), flag(r["enabled"]), r["ordinal"], r["remark"],
			r["allowlist"], r["denylist"], r["includeList"], r["liveAllowlist"], r["liveDenylist"], r["liveIncludeList"])
		if r["fresh"] == true {
			exec(tx, "INSERT OR IGNORE INTO feed_flags SELECT user_id,?,? FROM category_defaults WHERE category='feeds' AND follow=0", r["id"], flag(r["enabled"]))
		}
		exec(tx, "DELETE FROM feed_tags WHERE feed_id=?", r["id"])
		for _, t := range backupStringList(r["tags"]) {
			exec(tx, "INSERT INTO feed_tags VALUES(?,?)", r["id"], t)
		}
	}
	for _, r := range lines {
		p := r["payload"].(map[string]any)
		// Inserting a recycled ID restores its private flags via a trigger.
		// Never attach those flags to a different logical line.
		if one(tx, `SELECT 1 FROM recycled_lines
 WHERE (id=? OR (feed_id=? AND identity=?))
 AND (id!=? OR kind!=? OR feed_id IS NOT ? OR identity!=?) LIMIT 1`,
			r["id"], r["feedId"], r["identity"], r["id"], r["kind"], r["feedId"], r["identity"]) != nil {
			fail(409, "backup_changed")
		}
		exec(tx, `INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark)
  VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name,payload=excluded.payload,
  enabled=excluded.enabled,ordinal=excluded.ordinal,priority_override=excluded.priority_override,remark=excluded.remark`,
			r["id"], r["kind"], r["feedId"], r["identity"], p["name"], stringify(p), flag(r["enabled"]), r["ordinal"], r["priorityOverride"], r["remark"])
		if r["fresh"] == true {
			exec(tx, "INSERT OR IGNORE INTO line_flags SELECT user_id,?,? FROM category_defaults WHERE category=? AND follow=0", r["id"], flag(r["enabled"]), r["kind"])
		}
		if r["settings"] == nil {
			exec(tx, "DELETE FROM site_configs WHERE line_id=?", r["id"])
		} else {
			exec(tx, "INSERT INTO site_configs(line_id,settings) VALUES(?,?) ON CONFLICT(line_id) DO UPDATE SET settings=excluded.settings", r["id"], stringify(r["settings"]))
		}
		exec(tx, "DELETE FROM line_tags WHERE line_id=?", r["id"])
		for _, t := range backupStringList(r["tags"]) {
			exec(tx, "INSERT INTO line_tags VALUES(?,?)", r["id"], t)
		}
	}
	if len(feeds)+len(lines) > 0 {
		dirtyAll(tx, false)
	}
	audit(tx, uid, "import_catalog", "catalog")
}
func (s *Server) backupRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/admin/backup", func(c *C) any {
		c.admin()
		var data M
		transaction(s.DB, func(tx *sql.Tx) { data, _ = backupSnapshot(s, tx) })
		data["format"] = "cloudtv.catalog"
		data["version"] = 1
		data["exportedAt"] = time.Now().UTC().Format(time.RFC3339Nano)
		if len(stringify(data)) > feedMaxBackup {
			fail(413, "backup_too_large")
		}
		return data
	})
	s.handle(m, "POST /api/v2/admin/backup/import", func(c *C) (result any) {
		c.admin()
		var b M
		func() {
			defer func() {
				if x := recover(); x != nil {
					if f, ok := x.(fault); ok && f.status == 413 {
						fail(413, "backup_too_large")
					}
					panic(x)
				}
			}()
			b = c.body(feedMaxBackup + 4096)
		}()
		mode := str(b["mode"])
		raw, ok := b["backup"].(map[string]any)
		if (mode != "merge" && mode != "update") || !ok {
			fail(400, "invalid_backup")
		}
		for k := range b {
			if k != "mode" && k != "backup" && k != "confirm" {
				fail(400, "invalid_backup")
			}
		}
		if len(stringify(raw)) > feedMaxBackup {
			fail(413, "backup_too_large")
		}
		incoming := backupValidate(raw)
		uid := str(c.Actor["id"])
		confirm, applied := b["confirm"]
		defer func() {
			if x := recover(); x != nil {
				msg := fmt.Sprint(x)
				if strings.Contains(msg, "UNIQUE constraint") {
					fail(409, "backup_conflict")
				}
				panic(x)
			}
		}()
		// Snapshot, conflict check and writes share a transaction.
		transaction(s.DB, func(tx *sql.Tx) {
			data, state := backupSnapshot(s, tx)
			t := digest(stringify([]any{uid, mode, raw, state}))
			if applied && str(confirm) != t {
				fail(409, "backup_changed")
			}
			p := backupPlan(data, incoming, mode)
			if applied {
				backupWrite(s, tx, uid, p["changes"].(map[string]any))
			}
			result = M{"applied": applied, "token": t, "counts": p["counts"], "details": p["details"]}
		})
		return result
	})
}
