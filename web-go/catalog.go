package main

import (
	"database/sql"
	"net/http"
	"slices"
	"sort"
	"strings"
)

var categories = []string{"feeds", "subscription_lines", "custom_lines", "sites"}

type catalogView struct {
	items           []M
	index           map[string]M
	flags, defaults map[string]bool
}

func catalog(db DBTX, uid string) *catalogView {
	g := &catalogView{index: map[string]M{}, flags: map[string]bool{}, defaults: map[string]bool{}}
	g.items = rows(db, `SELECT id,'feeds' AS kind,NULL AS feedId,name,enabled,ordinal,NULL AS payload,remark FROM feeds
 UNION ALL SELECT l.id,l.kind,l.feed_id,l.name,l.enabled,COALESCE(l.priority_override,l.ordinal),l.payload,COALESCE(json_extract(sc.settings,'$.remark'),l.remark)
 FROM lines l LEFT JOIN site_configs sc ON sc.line_id=l.id`)
	for _, i := range g.items {
		g.index[str(i["id"])] = i
	}
	for _, r := range rows(db, "SELECT feed_id AS id,enabled FROM feed_flags WHERE user_id=? UNION ALL SELECT line_id AS id,enabled FROM line_flags WHERE user_id=?", uid, uid) {
		g.flags[str(r["id"])] = num(r["enabled"]) != 0
	}
	for _, r := range rows(db, "SELECT category,follow FROM category_defaults WHERE user_id=?", uid) {
		g.defaults[str(r["category"])] = num(r["follow"]) != 0
	}
	return g
}
func (g *catalogView) follows(k string) bool { v, set := g.defaults[k]; return !set || v }
func (g *catalogView) enabled(i M) bool {
	if b, set := g.flags[str(i["id"])]; set {
		return b
	}
	return num(i["enabled"]) != 0
}
func (g *catalogView) selectedLines() []M {
	items := []M{}
	for _, i := range g.items {
		parent := str(i["feedId"])
		if i["kind"] != "feeds" && g.enabled(i) && (parent == "" || g.enabled(g.index[parent])) {
			items = append(items, i)
		}
	}
	sort.Slice(items, func(i, j int) bool {
		a, b := items[i], items[j]
		if x, y := num(g.index[str(a["feedId"])]["ordinal"]), num(g.index[str(b["feedId"])]["ordinal"]); x != y {
			return x < y
		}
		if x, y := num(a["ordinal"]), num(b["ordinal"]); x != y {
			return x < y
		}
		return str(a["id"]) < str(b["id"])
	})
	selected, seen := []M{}, map[string]bool{}
	for _, i := range items {
		sig := playbackKey(parse(str(i["payload"])).(M))
		if !seen[sig] {
			seen[sig] = true
			selected = append(selected, i)
		}
	}
	return selected
}
func (g *catalogView) summary(kind string) M {
	following, total := 0, 0
	for _, i := range g.items {
		if kind != "" && i["kind"] != kind {
			continue
		}
		total++
		if _, ok := g.flags[str(i["id"])]; !ok {
			following++
		}
	}
	result := M{"following": following, "total": total, "mode": "partial"}
	if kind != "" {
		result["newItemsFollow"] = g.follows(kind)
	}
	if total == 0 {
		for _, k := range categories {
			if kind == "" || k == kind {
				total++
				if g.follows(k) {
					following++
				}
			}
		}
	}
	if following == 0 {
		result["mode"] = "independent"
	} else if following == total {
		result["mode"] = "following"
	}
	return result
}
func getCatalog(c *C) any {
	var result M
	transaction(c.DB, func(tx *sql.Tx) {
		g := catalog(tx, str(c.Actor["id"]))
		selected := map[string]bool{}
		for _, i := range g.selectedLines() {
			selected[str(i["id"])] = true
		}
		marks := map[string][]string{}
		for _, r := range rows(tx, `SELECT lt.line_id,t.name FROM line_tags lt JOIN tags t ON t.id=lt.tag_id
   UNION ALL SELECT ft.feed_id,t.name FROM feed_tags ft JOIN tags t ON t.id=ft.tag_id ORDER BY name`) {
			key := str(r["line_id"])
			marks[key] = append(marks[key], str(r["name"]))
		}
		items := []M{}
		for _, i := range g.items {
			key := str(i["id"])
			_, independent := g.flags[key]
			item := M{"id": key, "category": i["kind"], "name": i["name"], "feedId": i["feedId"], "tags": append([]string{}, marks[key]...), "following": !independent, "enabled": g.enabled(i), "effective": selected[key] || i["kind"] == "feeds" && g.enabled(i)}
			if p := str(i["payload"]); p != "" && isLivePayload(parse(p)) {
				item["live"] = true
			}
			if c.Actor["role"] == "admin" {
				item["priority"] = i["ordinal"]
				item["remark"] = i["remark"]
			}
			items = append(items, item)
		}
		cats := M{}
		for _, k := range categories {
			cats[k] = g.summary(k)
		}
		result = M{"modeRevision": c.Actor["mode_revision"], "global": g.summary(""), "categories": cats, "items": items}
	})
	return result
}
func catalogTable(kind string) (src, flags, key, tags string) {
	if kind == "feeds" {
		return "feeds", "feed_flags", "feed_id", "feed_tags"
	}
	return "lines", "line_flags", "line_id", "line_tags"
}
func selectedIDs(v any) bool {
	list, ok := v.([]any)
	if !ok || len(list) == 0 || len(list) > 1000 {
		return false
	}
	seen := map[string]bool{}
	for _, raw := range list {
		s := str(raw)
		if seen[s] || s == "" || jsLength(s) > 128 {
			return false
		}
		seen[s] = true
	}
	return true
}
func has(m M, k string) bool { _, ok := m[k]; return ok }

// Validate the entire selection and its account revision under the same SQLite
// write lock as flag updates, the revision bump and the publication request.
func changeSelection(c *C, mode string) any {
	if c.Actor["role"] != "vip" {
		fail(403, "forbidden")
	}
	uid := str(c.Actor["id"])
	b := c.body()
	rev := revision(b["modeRevision"])
	result := M{"modeRevision": rev}
	transaction(c.DB, func(tx *sql.Tx) {
		if rev != num(c.Actor["mode_revision"]) || one(tx, "SELECT id FROM users WHERE id=? AND enabled=1 AND role='vip' AND mode_revision=?", uid, rev) == nil {
			fail(409, "conflict")
		}
		g := catalog(tx, uid)
		changed := false
		update := func(i M, follow bool, enabled any) {
			_, tbl, key, _ := catalogTable(str(i["kind"]))
			iid := str(i["id"])
			old, set := g.flags[iid]
			if follow {
				if set {
					exec(tx, "DELETE FROM "+tbl+" WHERE user_id=? AND "+key+"=?", uid, iid)
					changed = true
				}
				return
			}
			val := num(i["enabled"])
			if enabled != nil {
				val = int64(flag(enabled))
			} else if set {
				return
			}
			if set && old == (val != 0) {
				return
			}
			exec(tx, "INSERT INTO "+tbl+" VALUES(?,?,?) ON CONFLICT DO UPDATE SET enabled=excluded.enabled", uid, iid, val)
			changed = true
		}
		if mode == "follow" {
			scope, kind := str(b["scope"]), str(b["category"])
			follow, valid := b["follow"].(bool)
			if !valid || !slices.Contains([]string{"global", "category", "item"}, scope) || scope != "global" && !slices.Contains(categories, kind) {
				fail(400, "invalid_scope")
			}
			if scope == "item" && g.index[str(b["itemId"])]["kind"] != kind {
				fail(400, "invalid_scope")
			}
			for _, k := range categories {
				if scope == "item" || scope == "category" && kind != k || g.follows(k) == follow {
					continue
				}
				exec(tx, "INSERT INTO category_defaults VALUES(?,?,?) ON CONFLICT(user_id,category) DO UPDATE SET follow=excluded.follow", uid, k, follow)
				changed = true
			}
			for _, i := range g.items {
				if scope != "global" && kind != i["kind"] || scope == "item" && b["itemId"] != i["id"] {
					continue
				}
				update(i, follow, nil)
			}
		} else {
			list, _ := b["items"].([]any)
			if len(list) < 1 || len(list) > 1000 {
				fail(400, "invalid_selection")
			}
			follow := false
			if mode == "batch" {
				follow = flag(b["follow"]) == 1
				if has(b, "enabled") {
					if follow {
						fail(400, "invalid_selection")
					}
					flag(b["enabled"])
				}
				changed = true
			}
			seen := map[string]bool{}
			for _, raw := range list {
				x, _ := raw.(M)
				key := str(x["itemId"])
				i := g.index[key]
				if mode == "batch" {
					if key == "" || jsLength(key) > 128 || seen[key] || !slices.Contains(categories, str(x["category"])) {
						fail(400, "invalid_selection")
					}
					if i == nil || x["category"] != i["kind"] {
						fail(409, "conflict")
					}
					update(i, follow, b["enabled"])
				} else {
					if _, set := g.flags[key]; !set || i == nil || x["category"] != i["kind"] || seen[key] {
						fail(409, "not_independent")
					}
					flag(x["enabled"])
					update(i, false, x["enabled"])
				}
				seen[key] = true
			}
		}
		if !changed {
			result["unchanged"] = true
			return
		}
		exec(tx, "UPDATE users SET mode_revision=mode_revision+1 WHERE id=?", uid)
		dirtyMember(tx, uid)
		result["modeRevision"] = rev + 1
	})
	return result
}

func adminDefaults(c *C) any {
	c.admin()
	list, _ := c.body()["items"].([]any)
	if len(list) < 1 || len(list) > 1000 {
		fail(400, "invalid")
	}
	changed := 0
	transaction(c.DB, func(tx *sql.Tx) {
		g := catalog(tx, "")
		seen := map[string]bool{}
		for _, r := range list {
			x, _ := r.(M)
			key := str(x["itemId"])
			i := g.index[key]
			if i == nil || i["kind"] != x["category"] || seen[key] {
				fail(400, "invalid_item")
			}
			seen[key] = true
			v := flag(x["enabled"])
			if num(i["enabled"]) == int64(v) {
				continue
			}
			src, _, _, _ := catalogTable(str(i["kind"]))
			exec(tx, "UPDATE "+src+" SET enabled=? WHERE id=?", v, key)
			changed++
		}
		if changed > 0 {
			dirtyAll(tx, false)
		}
	})
	return M{"changed": changed}
}
func adminBatch(c *C) any {
	c.admin()
	b := c.body()
	for k := range b {
		switch k {
		case "category", "ids", "enabled", "priority", "remark", "tags":
		default:
			fail(400, "unsupported_catalog_field")
		}
	}
	kind := str(b["category"])
	if !slices.Contains(categories, kind) || !selectedIDs(b["ids"]) || !(has(b, "enabled") || has(b, "priority") || has(b, "remark") || has(b, "tags")) {
		fail(400, "invalid_catalog_batch")
	}
	var enabled, priority, remark any
	if has(b, "enabled") {
		enabled = flag(b["enabled"])
	}
	if has(b, "priority") {
		priority = revision(b["priority"])
	}
	if has(b, "remark") {
		s, ok := b["remark"].(string)
		if !ok || jsLength(s) > 400 {
			fail(400, "invalid_catalog_batch")
		}
		remark = strings.TrimSpace(s)
	}
	action := ""
	tags := []any{}
	if has(b, "tags") {
		p, _ := b["tags"].(M)
		action = str(p["operation"])
		var ok bool
		tags, ok = p["tagIds"].([]any)
		if !ok || action == "clear" && len(tags) != 0 || action != "clear" && (!slices.Contains([]string{"add", "remove", "replace"}, action) || !selectedIDs(tags) || len(tags) > 50) {
			fail(400, "invalid_catalog_batch")
		}
	}
	ids := stringify(b["ids"])
	count := len(b["ids"].([]any))
	tagList := stringify(tags)
	src, _, key, table := catalogTable(kind)
	where := "id IN (SELECT value FROM json_each(?))"
	args := []any{ids}
	if kind != "feeds" {
		where += " AND kind=?"
		args = append(args, kind)
	}
	transaction(c.DB, func(tx *sql.Tx) {
		if num(one(tx, "SELECT COUNT(*) AS n FROM "+src+" WHERE "+where, args...)["n"]) != int64(count) || num(one(tx, "SELECT COUNT(*) AS n FROM tags WHERE id IN (SELECT value FROM json_each(?))", tagList)["n"]) != int64(len(tags)) {
			fail(409, "catalog_changed")
		}
		column := "ordinal"
		if kind == "subscription_lines" {
			column = "priority_override"
		}
		if kind == "sites" && remark != nil {
			exec(tx, "INSERT INTO site_configs(line_id,settings) SELECT id,json_object('remark',?) FROM lines WHERE "+where+" ON CONFLICT(line_id) DO UPDATE SET settings=json_set(site_configs.settings,'$.remark',json_extract(excluded.settings,'$.remark'))", append([]any{remark}, args...)...)
			remark = nil
		}
		if enabled != nil || priority != nil || remark != nil {
			exec(tx, "UPDATE "+src+" SET enabled=COALESCE(?,enabled),"+column+"=COALESCE(?,"+column+"),remark=COALESCE(?,remark) WHERE "+where, append([]any{enabled, priority, remark}, args...)...)
		}
		del := "DELETE FROM " + table + " WHERE " + key + " IN (SELECT value FROM json_each(?))"
		switch action {
		case "remove":
			exec(tx, del+" AND tag_id IN (SELECT value FROM json_each(?))", ids, tagList)
		case "clear", "replace":
			exec(tx, del, ids)
		}
		if action == "add" || action == "replace" {
			exec(tx, "INSERT OR IGNORE INTO "+table+"("+key+",tag_id) SELECT i.value,t.value FROM json_each(?) i CROSS JOIN json_each(?) t", ids, tagList)
		}
		if enabled != nil || priority != nil {
			dirtyAll(tx, false)
		}
		audit(tx, str(c.Actor["id"]), "edit_catalog_batch", kind)
	})
	return M{"changed": count}
}

func (s *Server) subscriptionRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/catalog", getCatalog)
	s.handle(m, "PUT /api/v2/me/follow", func(c *C) any { return changeSelection(c, "follow") })
	s.handle(m, "PATCH /api/v2/me/selections", func(c *C) any { return changeSelection(c, "selection") })
	s.handle(m, "PATCH /api/v2/me/follow/batch", func(c *C) any { return changeSelection(c, "batch") })
	s.handle(m, "PATCH /api/v2/admin/catalog/batch", adminBatch)
	s.handle(m, "PATCH /api/v2/admin/defaults", adminDefaults)
	s.siteRoutes(m)
	s.recycleRoutes(m)
	s.publishRoutes(m)
}
