package main

import (
	"database/sql"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strings"
	"unicode/utf8"
)

const dayMS int64 = 86400000

func removeObject(db DBTX, key string) {
	exec(db, "DELETE FROM catalog_chunks WHERE object_key=?", key)
}
func putObject(db DBTX, key, body string) {
	if conn, ok := db.(*sql.DB); ok {
		transaction(conn, func(tx *sql.Tx) { putObject(tx, key, body) })
		return
	}
	removeObject(db, key)
	const size = 192 * 1024
	parts := []string{}
	for len(body) > size {
		end := size
		for !utf8.RuneStart(body[end]) {
			end--
		}
		parts = append(parts, body[:end])
		body = body[end:]
	}
	parts = append(parts, body)
	ts := now()
	for i, p := range parts {
		exec(db, "INSERT INTO catalog_chunks(object_key,part,parts,body,created_at) VALUES(?,?,?,?,?)", key, i, len(parts), p, ts)
	}
}
func getObject(db DBTX, key string) string {
	parts := rows(db, "SELECT part,parts,body,created_at FROM catalog_chunks WHERE object_key=? ORDER BY part", key)
	if len(parts) == 0 || strings.HasPrefix(key, "feed-cache/") && num(parts[0]["created_at"]) < now()-7*dayMS {
		return ""
	}
	var buf strings.Builder
	for i, p := range parts {
		if num(p["part"]) != int64(i) || num(p["parts"]) != int64(len(parts)) {
			return ""
		}
		buf.WriteString(str(p["body"]))
	}
	return buf.String()
}
func activeTarget(db DBTX, a M) string {
	uid := str(a["id"])
	if a["role"] == "vip" && one(db, "SELECT 1 FROM feed_flags WHERE user_id=? UNION ALL SELECT 1 FROM line_flags WHERE user_id=? LIMIT 1", uid, uid) != nil {
		return "user:" + uid
	}
	return "default"
}
func targetLabel(t string) string {
	if t == "default" {
		return t
	}
	return "personal"
}
func dirtyAll(db DBTX, deleted bool) {
	exec(db, "INSERT OR IGNORE INTO targets(id) VALUES('default')")
	exec(db, "UPDATE targets SET revision=revision+1,due_at=?,min_valid=CASE WHEN ? THEN revision+1 ELSE min_valid END", now()+10000, deleted)
	exec(db, "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT id||':'||revision,'publish',id,revision,due_at FROM targets")
}
func dirtyMember(db DBTX, uid string) {
	t := "user:" + uid
	exec(db, "INSERT INTO targets(id,revision,due_at) VALUES(?,1,?) ON CONFLICT(id) DO UPDATE SET revision=revision+1,due_at=excluded.due_at", t, now()+10000)
	exec(db, "INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT id||':'||revision,'publish',id,revision,due_at FROM targets WHERE id=?", t)
}
func snapshotBody(db DBTX, uid string) string {
	g := catalog(db, uid)
	groups := map[string][]string{}
	for _, i := range g.items {
		if i["kind"] != "feeds" {
			p := parse(str(i["payload"])).(M)
			if !isLivePayload(p) {
				sig := playbackKey(p)
				groups[sig] = append(groups[sig], "ct_"+str(i["id"]))
			}
		}
	}
	sites, lives := []M{}, []M{}
	for _, i := range g.selectedLines() {
		p := parse(str(i["payload"])).(M)
		p["key"] = "ct_" + str(i["id"])
		delete(p, "ctAlternates")
		if isLivePayload(p) {
			lives = append(lives, p)
		} else {
			if keys := groups[playbackKey(p)]; len(keys) > 1 {
				alternates := []string{}
				for _, k := range keys {
					if k != p["key"] {
						alternates = append(alternates, k)
					}
				}
				sort.Strings(alternates)
				p["ctAlternates"] = alternates
			}
			sites = append(sites, p)
		}
	}
	return stringify(M{"sites": sites, "lives": lives, "parses": []any{}})
}

// The target revision, selected catalog and immutable response are committed
// together. A queued job for an older revision can never publish stale data.
func publish(db DBTX, t string, immediate bool) {
	if immediate {
		exec(db, "INSERT OR IGNORE INTO targets(id,revision) VALUES(?,1)", t)
	}
	target := one(db, "SELECT * FROM targets WHERE id=?", t)
	if target == nil || !immediate && num(target["due_at"]) > now() {
		return
	}
	rev := num(target["revision"])
	exec(db, "DELETE FROM outbox WHERE kind='publish' AND entity=? AND revision<=?", t, rev)
	if num(target["published"]) == rev && rev > 0 {
		return
	}
	uid := strings.TrimPrefix(t, "user:")
	if t == "default" {
		uid = ""
	} else {
		u := one(db, "SELECT id,role FROM users WHERE id=? AND enabled=1", uid)
		if u == nil || activeTarget(db, u) != t {
			return
		}
	}
	body := snapshotBody(db, uid)
	hash := digest(body)
	key := fmt.Sprintf("snapshots/%s/%d/%s.json", url.QueryEscape(t), rev, hash)
	putObject(db, key, body)
	exec(db, "INSERT INTO snapshots(target_id,revision,object_key,etag,created_at) VALUES(?,?,?,?,?)", t, rev, key, hash, now())
	exec(db, "UPDATE targets SET published=? WHERE id=?", rev, t)
}
func readConfig(c *C, a M, link string) any {
	var etag, body string
	var rev int64
	transaction(c.DB, func(tx *sql.Tx) {
		if link != "" {
			a = one(tx, "SELECT u.id,u.role FROM feed_tokens f JOIN users u ON f.user_id=u.id WHERE f.token_hash=? AND u.enabled=1", digest(link))
			if a == nil {
				fail(401, "unauthenticated")
			}
		}
		t := activeTarget(tx, a)
		selectSnap := func(target string) M {
			return one(tx, `SELECT s.etag,s.revision,s.object_key,t.id AS owner,t.revision AS latest,t.min_valid
    FROM targets t LEFT JOIN snapshots s ON t.id=s.target_id AND t.published=s.revision AND t.published>=t.min_valid WHERE t.id=?`, target)
		}
		snap := selectSnap(t)
		if t != "default" && snap["object_key"] == nil && num(snap["min_valid"]) == 0 {
			snap = selectSnap("default")
		}
		key := str(snap["object_key"])
		if key == "" {
			fail(503, "pending")
		}
		rev = num(snap["revision"])
		hash := str(snap["etag"])
		etag = "\"" + hash + "\""
		if c.R.Header.Get("If-None-Match") == etag {
			return
		}
		body = getObject(tx, key)
		if body == "" || digest(body) != hash {
			if num(snap["latest"]) != rev {
				fail(503, "unavailable")
			}
			uid := ""
			if snap["owner"] != "default" {
				uid = str(a["id"])
			}
			body = snapshotBody(tx, uid)
			if digest(body) != hash {
				fail(503, "unavailable")
			}
			putObject(tx, key, body)
		}
	})
	c.W.Header().Set("ETag", etag)
	c.W.Header().Set("X-CloudTV-Revision", fmt.Sprint(rev))
	if body == "" {
		c.W.WriteHeader(http.StatusNotModified)
		return nil
	}
	c.W.Header().Set("Content-Type", "application/json; charset=utf-8")
	io.WriteString(c.W, body)
	return nil
}

var linkPattern = regexp.MustCompile("^[0-9a-f]{64}$")

func (s *Server) publishRoutes(m *http.ServeMux) {
	const base = "/api/v2/me/subscription"
	s.handle(m, "GET "+base, func(c *C) any {
		t := activeTarget(c.DB, c.Actor)
		v := one(c.DB, "SELECT revision,published,due_at FROM targets WHERE id=?", t)
		link := one(c.DB, "SELECT user_id FROM feed_tokens WHERE user_id=?", c.Actor["id"])
		return M{"target": targetLabel(t), "revision": num(v["revision"]), "publishedRevision": num(v["published"]), "dueAt": num(v["due_at"]), "hasLink": link != nil}
	})
	s.handle(m, "POST "+base+"/rotate", func(c *C) any {
		secret := token()
		exec(c.DB, "INSERT INTO feed_tokens VALUES(?,?) ON CONFLICT(user_id) DO UPDATE SET token_hash=excluded.token_hash", c.Actor["id"], digest(secret))
		return M{"url": c.Origin + "/s/" + secret + "/tvbox.json"}
	})
	s.handle(m, "POST "+base+"/generate", func(c *C) any {
		var result M
		transaction(c.DB, func(tx *sql.Tx) {
			t := activeTarget(tx, c.Actor)
			publish(tx, t, true)
			result = one(tx, "SELECT revision,published FROM targets WHERE id=?", t)
			result["target"] = targetLabel(t)
		})
		return result
	})
	s.handle(m, "GET "+base+"/config", func(c *C) any { return readConfig(c, c.Actor, "") })
	s.handle(m, "GET /s/{token}/tvbox.json", func(c *C) any {
		k := c.R.PathValue("token")
		if !linkPattern.MatchString(k) {
			fail(401, "unauthenticated")
		}
		return readConfig(c, nil, k)
	})
}
