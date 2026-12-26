package main

import (
	"database/sql"
	"net/http"
	"strconv"
)

// The schema triggers copy tags and per-member switches before the active row
// cascades, and restore them when the original stable ID returns.
func archiveLines(db DBTX, where string, args ...any) {
	exec(db, `INSERT INTO recycled_lines
 (id,kind,feed_id,feed_name,identity,name,payload,enabled,ordinal,priority_override,remark,removed_at)
 SELECT id,kind,feed_id,COALESCE((SELECT name FROM feeds WHERE id=l.feed_id),''),
 identity,name,payload,enabled,ordinal,priority_override,remark,? FROM lines l WHERE `+where,
		append([]any{now()}, args...)...)
}

func (s *Server) recycleRoutes(m *http.ServeMux) {
	const base = "/api/v2/admin/recycle-bin"
	s.handle(m, "GET "+base, func(c *C) any {
		c.admin()
		items := rows(c.DB, `SELECT r.id,r.kind,r.name,r.enabled,
 COALESCE(r.priority_override,r.ordinal) ordinal,r.remark,r.removed_at removedAt,
 r.feed_name feedName,f.id IS NOT NULL feedAvailable,
 json_type(r.payload,'$.url')='text' AND json_type(r.payload,'$.api') IS NULL live,
 (SELECT json_group_array(name) FROM (SELECT t.name FROM recycled_tags rt
 JOIN tags t ON t.id=rt.tag_id WHERE rt.line_id=r.id ORDER BY t.name)) tags
 FROM recycled_lines r LEFT JOIN feeds f ON f.id=r.feed_id ORDER BY r.removed_at DESC,r.id`)
		for _, row := range items {
			for _, k := range []string{"enabled", "feedAvailable", "live"} {
				row[k] = num(row[k]) != 0
			}
			row["tags"] = parse(str(row["tags"]))
		}
		return M{"items": items}
	})
	s.handle(m, "POST "+base+"/{id}/restore", func(c *C) any {
		c.admin()
		key, b := c.R.PathValue("id"), c.body()
		for k, v := range b {
			if _, ok := v.(bool); k != "asCustom" || !ok {
				fail(400, "invalid")
			}
		}
		var kind string
		transaction(c.DB, func(tx *sql.Tx) {
			r := one(tx, "SELECT * FROM recycled_lines WHERE id=?", key)
			if r == nil {
				fail(404, "not_found")
			}
			if version, supplied := c.R.URL.Query()["removedAt"]; supplied && version[0] != strconv.FormatInt(num(r["removed_at"]), 10) {
				fail(409, "catalog_changed")
			}
			kind = str(r["kind"])
			feed, identity, ordinal, priority := r["feed_id"], r["identity"], r["ordinal"], r["priority_override"]
			convert := b["asCustom"] == true && kind == "subscription_lines"
			if convert {
				if p := parse(str(r["payload"])); isLivePayload(p) {
					livePayload(p)
				} else {
					sitePayload(p)
				}
				kind, feed, identity = "custom_lines", nil, key
				if priority != nil {
					ordinal = priority
				}
				priority = nil
			}
			if feed != nil && one(tx, "SELECT id FROM feeds WHERE id=?", feed) == nil || one(tx, "SELECT id FROM lines WHERE id=? OR (feed_id=? AND identity=?)", key, feed, identity) != nil {
				fail(409, "catalog_changed")
			}
			exec(tx, `INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal,priority_override,remark)
 SELECT id,?,?,?,name,payload,enabled,?,?,remark FROM recycled_lines WHERE id=?`, kind, feed, identity, ordinal, priority, key)
			exec(tx, "INSERT OR IGNORE INTO line_flags(user_id,line_id,enabled) SELECT user_id,?,? FROM category_defaults WHERE category=? AND follow=0", key, r["enabled"], kind)
			dirtyAll(tx, false)
			action := "restore_line"
			if convert {
				action = "restore_as_custom"
			}
			audit(tx, str(c.Actor["id"]), action, key)
		})
		return M{"id": key, "kind": kind}
	})
	s.handle(m, "DELETE "+base+"/{id}", func(c *C) any {
		c.admin()
		key := c.R.PathValue("id")
		transaction(c.DB, func(tx *sql.Tx) {
			r := one(tx, "SELECT removed_at FROM recycled_lines WHERE id=?", key)
			if r == nil {
				fail(409, "catalog_changed")
			}
			if version, supplied := c.R.URL.Query()["removedAt"]; supplied && version[0] != strconv.FormatInt(num(r["removed_at"]), 10) {
				fail(409, "catalog_changed")
			}
			exec(tx, "DELETE FROM recycled_lines WHERE id=?", key)
			audit(tx, str(c.Actor["id"]), "purge_line", key)
		})
		return M{"ok": true}
	})
}
