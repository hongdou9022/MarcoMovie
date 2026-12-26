package main

import (
	"database/sql"
	"maps"
	"net/http"
	"regexp"
	"strings"
)

var siteHTTP = regexp.MustCompile("(?i)^https?://")
var siteCSP = regexp.MustCompile("^csp_[a-zA-Z0-9_]+$")

func livePayload(value any) M {
	if feedPublishable(value) {
		if p := feedNormalizeLive(value); p != nil && feedPublishable(p) {
			return p
		}
	}
	fail(400, "invalid_live")
	return nil
}
func validatedSite(value any) (M, string) {
	raw, _ := value.(M)
	p := feedNormalizeSite(raw, "https://invalid.invalid/", "")
	if p == nil {
		return nil, "invalid_site"
	}
	typ, api := num(p["type"]), str(p["api"])
	allowed := typ == 0 || typ == 1 || typ == 3 || typ == 4
	plugin := typ == 3 && siteCSP.MatchString(api) && siteHTTP.MatchString(str(p["jar"]))
	if !allowed || (!siteHTTP.MatchString(api) && !plugin) || strings.ContainsAny(api, "?#@") || !feedPublishable(raw) || !feedPublishable(p) {
		return nil, "unpublishable_site"
	}
	return p, ""
}
func sitePayload(value any) M {
	p, code := validatedSite(value)
	if code != "" {
		fail(400, code)
	}
	return p
}
func checkSiteMetadata(metadata M) {
	for k, v := range metadata {
		switch k {
		case "legacyKey", "remark":
			max := 400
			if k == "legacyKey" {
				max = 128
			}
			if s, ok := v.(string); !ok || jsLength(s) > max {
				fail(400, "invalid_site_metadata")
			}
		case "isHomeSearch", "isDefault":
			if _, ok := v.(bool); !ok {
				fail(400, "invalid_site_metadata")
			}
		case "legacyProxy":
			if v != "off" && v != "not_carried" {
				fail(400, "unsupported_proxy")
			}
		default:
			fail(400, "invalid_site_metadata")
		}
	}
}
func insertLine(tx *sql.Tx, key, kind string, p M, enabled int, ord int64) {
	exec(tx, "INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,?,?,?,?,?,?)", key, kind, key, p["name"], stringify(p), enabled, ord)
	exec(tx, "INSERT INTO line_flags SELECT user_id,?,? FROM category_defaults WHERE category=? AND follow=0", key, enabled, kind)
}
func saveLine(c *C, kind string) any {
	c.admin()
	b := c.body()
	key := c.R.PathValue("id")
	create := key == ""
	live := has(b, "live")
	if live && (kind != "custom_lines" || has(b, "site")) {
		fail(400, "invalid_live")
	}
	transaction(c.DB, func(tx *sql.Tx) {
		if create {
			key = id()
		} else {
			r := one(tx, "SELECT payload FROM lines WHERE id=? AND kind=?", key, kind)
			if r == nil {
				fail(404, "not_found")
			}
			if live != isLivePayload(parse(str(r["payload"]))) {
				fail(409, "catalog_changed")
			}
		}
		var p M
		if live {
			p = livePayload(b["live"])
		} else {
			p = sitePayload(b["site"])
		}
		enabled := 1
		var ord int64
		if has(b, "enabled") {
			enabled = flag(b["enabled"])
		}
		if has(b, "ordinal") {
			ord = revision(b["ordinal"])
		}
		if create {
			insertLine(tx, key, kind, p, enabled, ord)
		} else {
			exec(tx, "UPDATE lines SET name=?,payload=?,enabled=?,ordinal=? WHERE id=? AND kind=?", p["name"], stringify(p), enabled, ord, key, kind)
		}
		if kind == "sites" {
			metadata := M{}
			if r := one(tx, "SELECT settings FROM site_configs WHERE line_id=?", key); r != nil {
				metadata = parse(str(r["settings"])).(M)
			}
			if b["metadata"] != nil {
				updates, ok := b["metadata"].(M)
				if !ok {
					fail(400, "invalid_site_metadata")
				}
				maps.Copy(metadata, updates)
			}
			checkSiteMetadata(metadata)
			if metadata["isDefault"] == true {
				exec(tx, "UPDATE site_configs SET settings=json_set(settings,'$.isDefault',json('false')) WHERE line_id!=? AND json_extract(settings,'$.isDefault')=1", key)
			}
			exec(tx, "INSERT INTO site_configs(line_id,settings) VALUES(?,?) ON CONFLICT(line_id) DO UPDATE SET settings=excluded.settings", key, stringify(metadata))
		}
		dirtyAll(tx, false)
		audit(tx, str(c.Actor["id"]), "save_line", key)
	})
	return M{"id": key}
}
func importSites(c *C) any {
	c.admin()
	b := c.body()
	list, _ := b["sites"].([]any)
	_, boolean := b["dryRun"].(bool)
	if len(list) < 1 || len(list) > 25 || has(b, "dryRun") && !boolean {
		fail(400, "invalid_site_import")
	}
	result := []M{}
	created := 0
	identity := func(p M) string { return stringify([]any{p["type"], p["api"], str(p["jar"])}) }
	transaction(c.DB, func(tx *sql.Tx) {
		keys := map[string]bool{}
		for _, l := range rows(tx, "SELECT payload FROM lines WHERE kind='sites'") {
			keys[identity(parse(str(l["payload"])).(M))] = true
		}
		for i, raw := range list {
			row := M{"row": i + 1, "status": "invalid"}
			result = append(result, row)
			p, code := validatedSite(raw)
			if code != "" {
				row["reason"] = "invalid_or_unpublishable_site"
				continue
			}
			row["name"] = p["name"]
			k := identity(p)
			if keys[k] {
				row["status"] = "duplicate"
				continue
			}
			keys[k] = true
			row["status"] = "ready"
			if b["dryRun"] == false {
				insertLine(tx, id(), "sites", p, 1, 0)
				row["status"] = "created"
				created++
			}
		}
		if created > 0 {
			dirtyAll(tx, false)
			audit(tx, str(c.Actor["id"]), "import_sites", "sites")
		}
	})
	return M{"results": result, "created": created}
}
func removeSites(c *C) any {
	c.admin()
	list, _ := c.body()["ids"].([]any)
	if len(list) < 1 || len(list) > 1000 {
		fail(400, "invalid_site_selection")
	}
	seen := map[string]bool{}
	for _, raw := range list {
		key := str(raw)
		if key == "" || jsLength(key) > 128 {
			fail(400, "invalid_site_selection")
		}
		seen[key] = true
	}
	transaction(c.DB, func(tx *sql.Tx) {
		n := exec(tx, "DELETE FROM lines WHERE kind='sites' AND id IN (SELECT value FROM json_each(?))", stringify(list))
		if n != int64(len(seen)) {
			fail(409, "catalog_changed")
		}
		dirtyAll(tx, true)
		audit(tx, str(c.Actor["id"]), "delete_sites", "sites")
	})
	return M{"deleted": len(seen)}
}

func (s *Server) siteRoutes(m *http.ServeMux) {
	s.handle(m, "POST /api/v2/admin/sites/import", importSites)
	s.handle(m, "POST /api/v2/admin/sites/delete-batch", removeSites)
	for path, kind := range map[string]string{"sites": "sites", "custom-lines": "custom_lines"} {
		base := "/api/v2/admin/" + path
		s.handle(m, "GET "+base, func(c *C) any {
			c.admin()
			return rows(c.DB, "SELECT l.id,l.name,l.payload,l.enabled,l.ordinal,s.settings FROM lines l LEFT JOIN site_configs s ON l.id=s.line_id WHERE l.kind=? ORDER BY l.ordinal,l.id", kind)
		})
		save := func(c *C) any { return saveLine(c, kind) }
		s.handle(m, "POST "+base, save)
		s.handle(m, "PATCH "+base+"/{id}", save)
		s.handle(m, "DELETE "+base+"/{id}", func(c *C) any {
			c.admin()
			transaction(c.DB, func(tx *sql.Tx) {
				if kind == "custom_lines" {
					archiveLines(tx, "id=? AND kind=?", c.R.PathValue("id"), kind)
				}
				if exec(tx, "DELETE FROM lines WHERE id=? AND kind=?", c.R.PathValue("id"), kind) == 0 {
					fail(404, "not_found")
				}
				dirtyAll(tx, true)
			})
			return M{"ok": true}
		})
	}
}
