package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const updateSelect = "SELECT * FROM client_updates WHERE id=1"

func (s *Server) updateRow() M {
	row := one(s.DB, updateSelect)
	if row == nil {
		fail(503, "updates_unavailable")
	}
	return row
}
func cachedUpdate(row M, ms int64) *signedUpdate {
	if num(row["expires_at"]) <= ms {
		return nil
	}
	data := verifyUpdates(str(row["manifest"]), str(row["repository"]), ms)
	if data == nil || data.serial != num(row["serial"]) || data.expires != num(row["expires_at"]) {
		return nil
	}
	return data
}

func describeUpdates(row M) M {
	ms := now()
	data := cachedUpdate(row, ms)
	state := str(row["state"])
	switch {
	case num(row["lease_until"]) > ms:
		state = "checking"
	case row["manifest"] != "" && num(row["expires_at"]) <= ms:
		state = "expired"
	case row["manifest"] != "" && data == nil:
		state = "invalid_manifest"
	case num(row["lease_until"]) != 0:
		state = "unavailable"
	}
	enabled := num(row["enabled"]) == 1
	settings := M{"revision": row["revision"], "enabled": enabled, "provider": row["provider"], "repository": row["repository"],
		"intervalHours": row["interval_hours"], "allowPreview": num(row["allow_preview"]) == 1, "proxies": parse(str(row["proxies"]))}
	next := int64(0)
	if enabled {
		next = num(row["next_check"])
	}
	status := M{"state": state, "lastAttempt": row["last_attempt"], "lastSuccess": row["last_success"], "nextCheck": next,
		"expiresAt": row["expires_at"], "cached": data != nil && state != "ready" && state != "empty" && state != "checking"}
	releases := []M{}
	if data != nil {
		for _, r := range data.releases {
			abis := []string{}
			for _, abi := range updateABIs[str(r["platform"])] {
				if r["artifacts"].(M)[abi] != nil {
					abis = append(abis, abi)
				}
			}
			releases = append(releases, M{"platform": r["platform"], "versionName": r["versionName"], "channel": r["channel"], "build": r["build"], "minOS": r["minOS"], "abis": abis})
		}
	}
	return M{"settings": settings, "status": status, "releases": releases}
}

func (s *Server) saveUpdates(b M) M {
	normalizeUpdateSettings(b)
	r := s.updateRow()
	rev := num(b["revision"])
	if rev != num(r["revision"]) {
		fail(409, "conflict")
	}
	change := !strings.EqualFold(str(r["repository"]), str(b["repository"]))
	clear := ""
	if change {
		clear = ",manifest='',etag='',state='never',serial=0,last_attempt=0,last_success=0,expires_at=0,history='{}'"
	}
	ms, interval := now(), num(b["intervalHours"])
	if exec(s.DB, `UPDATE client_updates SET revision=revision+1,
    repository=?,enabled=?,allow_preview=?,interval_hours=?,proxies=?,lease_until=0,
    next_check=CASE WHEN ?=0 THEN 0 WHEN ?=1 OR enabled=0 OR last_attempt=0 OR lease_until<>0 THEN ?
      WHEN interval_hours<>? THEN max(?,last_attempt+?) ELSE next_check END`+clear+" WHERE id=1 AND revision=?",
		b["repository"], flag(b["enabled"]), flag(b["allowPreview"]), interval, stringify(b["proxies"]),
		flag(b["enabled"]), flag(change), ms, interval, ms, interval*updateHour, rev) != 1 {
		fail(409, "conflict")
	}
	return describeUpdates(s.updateRow())
}

var updateETag = regexp.MustCompile(`^(?:W/)?"[\x21\x23-\x7e]{1,240}"$`)

func updateRetry(headers http.Header, ms int64) int64 {
	var delay int64
	raw := headers.Get("Retry-After")
	if value, err := strconv.ParseUint(raw, 10, 53); err == nil {
		delay = min(int64(value), 86400) * 1000
	} else if date, err := http.ParseTime(raw); err == nil {
		delay = date.UnixMilli() - ms
	}
	if epoch, err := strconv.ParseUint(headers.Get("X-RateLimit-Reset"), 10, 53); err == nil {
		delay = max(delay, int64(epoch)*1000-ms)
	}
	return min(max(delay, 0), 24*updateHour)
}

type updateResult struct {
	state   string
	success bool
	retry   int64
}

func acceptUpdate(data *signedUpdate) updateResult {
	state := "empty"
	if data != nil && len(data.releases) > 0 {
		state = "ready"
	}
	return updateResult{state: state, success: true}
}
func (s *Server) fetchUpdate(ctx context.Context, row M) updateResult {
	unavailable := updateResult{state: "unavailable"}
	invalid := updateResult{state: "invalid_manifest"}
	repo := str(row["repository"])
	if repo == "" || updateRepository(repo) != repo {
		return invalid
	}
	// No browser/device headers, redirects, proxy prefixes or implicit cookies.
	client := &http.Client{Timeout: 12 * time.Second, Transport: s.UpdateTransport,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://raw.githubusercontent.com/"+repo+"/cloudtv/updates/index.json", nil)
	if err != nil {
		return invalid
	}
	req.Header.Set("User-Agent", "CloudTV-Update/1")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Cache-Control", "no-cache")
	known := cachedUpdate(row, now())
	if tag := str(row["etag"]); known != nil && updateETag.MatchString(tag) {
		req.Header.Set("If-None-Match", tag)
	}
	res, err := client.Do(req)
	if err != nil {
		return unavailable
	}
	defer res.Body.Close()
	ms := now()
	switch res.StatusCode {
	case 304:
		if known != nil && known.expires > ms && req.Header.Get("If-None-Match") != "" {
			return acceptUpdate(known)
		}
		return unavailable
	case 404:
		if row["manifest"] == "" {
			return acceptUpdate(nil)
		}
		return unavailable
	case 200:
	default:
		if res.StatusCode == 429 || (res.StatusCode == 403 && (res.Header.Get("Retry-After") != "" || res.Header.Get("X-RateLimit-Remaining") == "0")) {
			unavailable.state = "rate_limited"
		}
		unavailable.retry = updateRetry(res.Header, ms)
		return unavailable
	}
	if res.ContentLength > updateLimit {
		return invalid
	}
	raw, err := io.ReadAll(io.LimitReader(res.Body, updateLimit+1))
	if err != nil {
		return unavailable
	}
	data := verifyUpdates(string(raw), repo, now())
	if data == nil || data.serial < num(row["serial"]) {
		return invalid
	}
	if data.serial == num(row["serial"]) {
		var old M
		if json.Unmarshal([]byte(str(row["manifest"])), &old) != nil || old["payload"] != data.envelope["payload"] {
			return invalid
		}
	}
	var history updateHistory
	if json.Unmarshal([]byte(str(row["history"])), &history) != nil {
		return invalid
	}
	next := advanceUpdates(history, data.releases)
	if next == nil {
		return invalid
	}
	tag := res.Header.Get("ETag")
	if !updateETag.MatchString(tag) {
		tag = ""
	}
	row["etag"], row["manifest"], row["history"] = tag, string(raw), stringify(next)
	row["serial"], row["expires_at"] = data.serial, data.expires
	return acceptUpdate(data)
}

// A short persistent lease handles manual checks racing another request or
// the scheduler. Never hold a SQLite transaction across the upstream fetch.
func (s *Server) checkUpdates(ctx context.Context, revision int64) {
	ms := now()
	manual := revision >= 0
	query := updateSelect
	args := []any{}
	if !manual {
		query += " AND enabled=1 AND next_check<=? AND lease_until<=?"
		args = []any{ms, ms}
	}
	row := one(s.DB, query, args...)
	if row == nil {
		if manual {
			fail(503, "updates_unavailable")
		}
		return
	}
	rev := num(row["revision"])
	if manual && rev != revision {
		fail(409, "conflict")
	}
	lease := ms + 30000
	if exec(s.DB, `UPDATE client_updates SET lease_until=?,last_attempt=?
   WHERE id=1 AND revision=? AND lease_until<=? AND last_attempt=? AND (? OR (enabled=1 AND next_check<=?))`,
		lease, ms, rev, ms, row["last_attempt"], flag(manual), ms) != 1 {
		if manual {
			if num(s.updateRow()["revision"]) != revision {
				fail(409, "conflict")
			}
			fail(409, "check_running")
		}
		return
	}
	result := s.fetchUpdate(ctx, row)
	done := now()
	if result.success {
		row["last_success"] = done
	}
	next := int64(0)
	if num(row["enabled"]) == 1 {
		next = done + max(num(row["interval_hours"])*updateHour, result.retry)
	}
	changed := exec(s.DB, `UPDATE client_updates SET lease_until=0,state=?,last_success=?,next_check=?,
    etag=?,manifest=?,expires_at=?,serial=?,history=? WHERE id=1 AND revision=? AND lease_until=? AND last_attempt=?`,
		result.state, row["last_success"], next, row["etag"], row["manifest"], row["expires_at"], row["serial"], row["history"], rev, lease, ms)
	if manual && changed != 1 {
		fail(409, "conflict")
	}
}

func (s *Server) updateRoutes(m *http.ServeMux) {
	const path = "/api/v2/admin/updates"
	s.handle(m, "GET "+path, func(c *C) any {
		c.admin()
		accountMediaBrowser(c)
		return describeUpdates(s.updateRow())
	})
	s.handle(m, "PATCH "+path, func(c *C) any {
		c.admin()
		accountMediaBrowser(c)
		return s.saveUpdates(c.body(8192))
	})
	s.handle(m, "POST "+path+"/check", func(c *C) any {
		c.admin()
		accountMediaBrowser(c)
		b := c.body(1024)
		if !updateExact(b, "revision") {
			fail(400, "invalid_settings")
		}
		s.checkUpdates(c.R.Context(), updateRevision(b["revision"]))
		return describeUpdates(s.updateRow())
	})
	s.handle(m, "GET /api/v2/me/updates", func(c *C) any {
		user := accountDevice(c)
		d := parseUpdateDevice(str(user["kind"]), c.R.URL.RawQuery)
		return matchUpdate(d, s.updateRow())
	})
}
