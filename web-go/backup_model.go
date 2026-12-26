package main

import (
	"regexp"
	"sort"
	"strings"
	"time"
)

const feedMaxBackup = 4 * 1024 * 1024

var feedBackupID = regexp.MustCompile("^[A-Za-z0-9_.:-]{1,128}$")

func backupRows(v any) []M {
	switch a := v.(type) {
	case []M:
		return a
	case []any:
		out := make([]M, 0, len(a))
		for _, x := range a {
			m, ok := x.(map[string]any)
			if !ok {
				fail(400, "invalid_backup")
			}
			out = append(out, m)
		}
		return out
	}
	fail(400, "invalid_backup")
	return nil
}
func backupStringList(v any) []string {
	switch a := v.(type) {
	case []string:
		return a
	case []any:
		out := make([]string, 0, len(a))
		for _, x := range a {
			s, ok := x.(string)
			if !ok {
				fail(400, "invalid_backup")
			}
			out = append(out, s)
		}
		return out
	}
	fail(400, "invalid_backup")
	return nil
}
func backupShape(m M, keys ...string) {
	if len(m) != len(keys) {
		fail(400, "invalid_backup")
	}
	for _, k := range keys {
		if _, ok := m[k]; !ok {
			fail(400, "invalid_backup")
		}
	}
}
func backupValid(test bool) {
	if !test {
		fail(400, "invalid_backup")
	}
}
func backupRank(v any) bool {
	switch n := v.(type) {
	case int64:
		return n >= 0
	case int:
		return n >= 0
	case float64:
		return n >= 0 && n == float64(int64(n)) && n <= 9007199254740991
	}
	return false
}
func backupBase(r M) M {
	return M{"id": r["id"], "enabled": num(r["enabled"]) != 0, "ordinal": r["ordinal"], "remark": r["remark"], "tags": []string{}}
}
func backupSnapshot(s *Server, db DBTX) (M, M) {
	ts := rows(db, "SELECT id,name,normalized FROM tags ORDER BY id")
	fs := rows(db, "SELECT * FROM feeds ORDER BY id")
	ls := rows(db, "SELECT l.*,s.settings FROM lines l LEFT JOIN site_configs s ON s.line_id=l.id ORDER BY l.id")
	ft := rows(db, "SELECT feed_id,tag_id FROM feed_tags ORDER BY tag_id")
	lt := rows(db, "SELECT line_id,tag_id FROM line_tags ORDER BY tag_id")
	ftm := map[string][]string{}
	ltm := map[string][]string{}
	for _, r := range ft {
		k := str(r["feed_id"])
		ftm[k] = append(ftm[k], str(r["tag_id"]))
	}
	for _, r := range lt {
		k := str(r["line_id"])
		ltm[k] = append(ltm[k], str(r["tag_id"]))
	}
	tags := []M{}
	feeds := []M{}
	lines := []M{}
	for _, r := range ts {
		tags = append(tags, M{"id": r["id"], "name": r["name"]})
	}
	for _, r := range fs {
		f := backupBase(r)
		f["name"] = r["name"]
		f["url"] = feedOpen(s, str(r["url_cipher"]))
		if t := ftm[str(r["id"])]; t != nil {
			f["tags"] = t
		}
		for k, v := range feedRules(nil, r) {
			f[k] = v
		}
		feeds = append(feeds, f)
	}
	for _, r := range ls {
		l := backupBase(r)
		if t := ltm[str(r["id"])]; t != nil {
			l["tags"] = t
		}
		l["kind"] = r["kind"]
		l["feedId"] = r["feed_id"]
		l["identity"] = r["identity"]
		l["payload"] = parse(str(r["payload"]))
		l["priorityOverride"] = r["priority_override"]
		l["settings"] = nil
		if r["settings"] != nil {
			l["settings"] = parse(str(r["settings"]))
		}
		lines = append(lines, l)
	}
	data := M{"tags": tags, "feeds": feeds, "lines": lines}
	// Raw records include revisions and ciphertext to detect intervening edits.
	state := M{"tags": ts, "feeds": fs, "lines": ls, "feedTags": ft, "lineTags": lt}
	return data, state
}
func backupEntry(r M, tagIDs map[string]bool) M {
	backupValid(feedBackupID.MatchString(str(r["id"])) && backupRank(r["ordinal"]))
	_, enabled := r["enabled"].(bool)
	_, remark := r["remark"].(string)
	backupValid(enabled && remark && jsLength(str(r["remark"])) <= 400)
	tags := backupStringList(r["tags"])
	seen := map[string]bool{}
	for _, t := range tags {
		backupValid(tagIDs[t] && !seen[t])
		seen[t] = true
	}
	sort.Strings(tags)
	return M{"id": r["id"], "enabled": r["enabled"], "ordinal": r["ordinal"], "remark": r["remark"], "tags": tags}
}
func backupValidate(raw M) (out M) {
	defer func() {
		if recover() != nil {
			fail(400, "invalid_backup")
		}
	}()
	backupShape(raw, "format", "version", "exportedAt", "tags", "feeds", "lines")
	version, versionOK := feedInteger(raw["version"])
	backupValid(raw["format"] == "cloudtv.catalog" && versionOK && version == 1)
	_, e := time.Parse(time.RFC3339Nano, str(raw["exportedAt"]))
	backupValid(e == nil)
	tags := backupRows(raw["tags"])
	feeds := backupRows(raw["feeds"])
	lines := backupRows(raw["lines"])
	ids := map[string]bool{}
	names := map[string]bool{}
	tagIDs := map[string]bool{}
	feedIDs := map[string]bool{}
	unique := func(r M) { k := str(r["id"]); backupValid(feedBackupID.MatchString(k) && !ids[k]); ids[k] = true }
	tagOut := []M{}
	feedOut := []M{}
	lineOut := []M{}
	for _, r := range tags {
		backupShape(r, "id", "name")
		unique(r)
		n := str(r["name"])
		key := feedNorm(n)
		backupValid(key != "" && jsLength(n) <= 50 && !names[key])
		names[key] = true
		tagIDs[str(r["id"])] = true
		tagOut = append(tagOut, M{"id": r["id"], "name": strings.TrimSpace(n)})
	}
	for _, r := range feeds {
		backupShape(r, "id", "enabled", "ordinal", "remark", "tags", "name", "url", "allowlist", "denylist", "includeList", "liveAllowlist", "liveDenylist", "liveIncludeList")
		unique(r)
		name := str(r["name"])
		backupValid(strings.TrimSpace(name) != "" && jsLength(name) <= 128 && feedValidURL(str(r["url"])))
		for _, k := range []string{"allowlist", "denylist", "includeList", "liveAllowlist", "liveDenylist", "liveIncludeList"} {
			_, ok := r[k].(string)
			backupValid(ok)
		}
		f := backupEntry(r, tagIDs)
		f["name"] = strings.TrimSpace(name)
		f["url"] = r["url"]
		for k, v := range feedRules(r, nil) {
			f[k] = v
		}
		feedIDs[str(r["id"])] = true
		feedOut = append(feedOut, f)
	}
	identities := map[string]bool{}
	defaults := 0
	for _, r := range lines {
		backupShape(r, "id", "enabled", "ordinal", "remark", "tags", "kind", "feedId", "identity", "payload", "settings", "priorityOverride")
		unique(r)
		kind := str(r["kind"])
		managed := kind == "subscription_lines"
		backupValid(managed || kind == "sites" || kind == "custom_lines")
		if managed {
			backupValid(feedIDs[str(r["feedId"])])
		} else {
			backupValid(r["feedId"] == nil)
		}
		identity := str(r["identity"])
		backupValid(strings.TrimSpace(identity) != "" && !strings.ContainsRune(identity, 0))
		if managed {
			k := stringify([]any{r["feedId"], identity})
			backupValid(!identities[k])
			identities[k] = true
		}
		if r["priorityOverride"] != nil {
			backupValid(backupRank(r["priorityOverride"]))
		}
		if r["settings"] != nil {
			settings, ok := r["settings"].(map[string]any)
			backupValid(ok && kind == "sites")
			checkSiteMetadata(settings)
			if settings["isDefault"] == true {
				defaults++
			}
		}
		payload, ok := r["payload"].(map[string]any)
		backupValid(ok && feedPublishable(payload))
		var site M
		if isLivePayload(payload) {
			backupValid(kind != "sites")
			site = livePayload(payload)
		} else if managed {
			site = feedNormalizeSite(payload, "https://invalid.invalid/", nil)
			backupValid(site != nil && feedPublishable(site))
		} else {
			site = sitePayload(payload)
		}
		if v, ok := payload["key"]; ok {
			key, yes := v.(string)
			backupValid(yes && jsLength(key) <= 512)
			site["key"] = key
		}
		for k := range payload {
			_, ok := site[k]
			backupValid(ok)
		}
		l := backupEntry(r, tagIDs)
		for _, k := range []string{"kind", "feedId", "identity", "settings", "priorityOverride"} {
			l[k] = r[k]
		}
		l["payload"] = site
		lineOut = append(lineOut, l)
	}
	backupValid(defaults <= 1)
	return M{"tags": tagOut, "feeds": feedOut, "lines": lineOut}
}
func backupKey(r M, category string) string {
	switch category {
	case "tags":
		return feedNorm(str(r["name"]))
	case "feeds":
		u, ok := feedURL(str(r["url"]))
		if !ok {
			fail(400, "invalid_backup")
		}
		return u.String()
	default:
		if r["feedId"] != nil {
			return stringify([]any{r["feedId"], r["identity"]})
		}
		p, _ := r["payload"].(map[string]any)
		jar := p["jar"]
		if jar == nil {
			jar = ""
		}
		return stringify([]any{r["kind"], p["url"], p["type"], p["api"], jar, p["ext"]})
	}
}
func backupCategory(r M) string {
	if isLivePayload(r["payload"]) {
		return "lives"
	}
	switch str(r["kind"]) {
	case "sites":
		return "sites"
	case "custom_lines":
		return "customLines"
	}
	return "managedLines"
}
func backupPlan(current, incoming M, mode string) M {
	counts := M{}
	for _, cat := range []string{"feeds", "sites", "customLines", "managedLines", "lives", "tags"} {
		counts[cat] = M{"created": 0, "updated": 0, "skipped": 0}
	}
	details := []M{}
	changes := M{"tags": []M{}, "feeds": []M{}, "lines": []M{}}
	occupied := map[string]bool{}
	taken := map[string]bool{}
	mapped := map[string]string{}
	changedSources := map[string]bool{}
	for _, cat := range []string{"tags", "feeds", "lines"} {
		for _, r := range backupRows(current[cat]) {
			occupied[str(r["id"])] = true
		}
	}
	conflict := func() { fail(409, "backup_conflict") }
	increment := func(cat, action string) { m := counts[cat].(M); m[action] = num(m[action]) + 1 }
	defaults := map[string]bool{}
	for _, r := range backupRows(current["lines"]) {
		p, _ := r["settings"].(map[string]any)
		if p["isDefault"] == true {
			defaults[str(r["id"])] = true
		}
	}
	for _, group := range []string{"tags", "feeds", "lines"} {
		existing := backupRows(current[group])
		byID := map[string]M{}
		byKey := map[string]M{}
		ambiguous := map[string]bool{}
		for _, r := range existing {
			k := backupKey(r, group)
			byID[str(r["id"])] = r
			if _, ok := byKey[k]; ok {
				ambiguous[k] = true
			}
			byKey[k] = r
		}
		out := []M{}
		for _, orig := range backupRows(incoming[group]) {
			r := M{}
			for k, v := range orig {
				r[k] = v
			}
			sourceID := str(r["id"])
			if group != "tags" {
				ts := backupStringList(r["tags"])
				linked := []string{}
				for _, t := range ts {
					if mapped[t] == "" {
						conflict()
					}
					linked = append(linked, mapped[t])
				}
				sort.Strings(linked)
				r["tags"] = linked
			}
			cat := group
			if group == "lines" {
				cat = backupCategory(r)
				if fid := str(r["feedId"]); fid != "" {
					if changedSources[fid] {
						increment(cat, "skipped")
						continue
					}
					if mapped[fid] == "" {
						conflict()
					}
					r["feedId"] = mapped[fid]
				}
			}
			key := backupKey(r, group)
			old := byID[sourceID]
			candidate := byKey[key]
			if old == nil && (ambiguous[key] || occupied[sourceID]) {
				conflict()
			}
			if old == nil {
				old = candidate
			}
			target := sourceID
			if old != nil {
				target = str(old["id"])
			}
			if taken[target] || (old != nil && group == "lines" && backupCategory(old) != cat) {
				conflict()
			}
			if group == "lines" && old != nil && (str(old["kind"]) != str(r["kind"]) || str(old["feedId"]) != str(r["feedId"]) || (r["feedId"] != nil && old["identity"] != r["identity"])) {
				conflict()
			}
			taken[target] = true
			mapped[sourceID] = target
			r["id"] = target
			if old != nil && group == "lines" && r["feedId"] == nil {
				r["identity"] = old["identity"]
			}
			if group == "feeds" && old != nil && mode == "merge" && backupKey(old, group) != backupKey(r, group) {
				changedSources[sourceID] = true
			}
			if old != nil && (mode == "merge" || stringify(old) == stringify(r)) {
				increment(cat, "skipped")
				continue
			}
			if group == "lines" {
				p, _ := r["settings"].(map[string]any)
				if p["isDefault"] == true {
					defaults[target] = true
				} else {
					delete(defaults, target)
				}
			}
			if old != nil && candidate != nil && str(candidate["id"]) != target {
				conflict()
			}
			action := "created"
			var prev any
			name := func(m M) string {
				if n, ok := m["name"].(string); ok {
					return n
				}
				p, _ := m["payload"].(map[string]any)
				return str(p["name"])
			}
			if old != nil {
				action = "updated"
				prev = name(old)
			}
			increment(cat, action)
			details = append(details, M{"category": cat, "action": action, "name": name(r), "previousName": prev})
			r["fresh"] = old == nil
			out = append(out, r)
		}
		changes[group] = out
	}
	if len(defaults) > 1 {
		conflict()
	}
	return M{"counts": counts, "details": details, "changes": changes}
}
