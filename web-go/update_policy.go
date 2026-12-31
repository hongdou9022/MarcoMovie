package main

import (
	"crypto"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"net/url"
	"reflect"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"unicode/utf8"
)

const (
	updateLimit       = 65536
	updateHour  int64 = 3600000
)

var (
	updateRepoRE    = regexp.MustCompile(`(?i)^(?:https:\/\/github\.com/)?([a-z0-9][a-z0-9-]{0,38})/([a-z0-9_.-]+)(?:/releases)?/?$`)
	updateProxyRE   = regexp.MustCompile(`(?i)^https:\/\/([a-z0-9.-]+)((?:/[a-z0-9._~-]+)*)/?$`)
	updateASCII     = regexp.MustCompile(`^[\x21-\x7e]+$`)
	updateLabel     = regexp.MustCompile(`^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$`)
	updateTLD       = regexp.MustCompile(`^[a-z]{2,63}$`)
	updateReserved  = regexp.MustCompile(`^(localhost|local|lan|internal|home|arpa|onion|test|invalid|example|localdomain|intranet)$`)
	updateVersionRE = regexp.MustCompile(`^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$`)
	updateAppleRE   = regexp.MustCompile(`^https:\/\/(?:apps\.apple\.com/(?:[A-Za-z]{2}/)?app/(?:[A-Za-z0-9_-]+/)?id[0-9]+|testflight\.apple\.com/join/[A-Za-z0-9]+)$`)
	updateHashRE    = regexp.MustCompile(`^[0-9a-f]{64}$`)
	updateNumberRE  = regexp.MustCompile(`^[1-9][0-9]{0,9}$`)
	updatePlatforms = map[string]string{
		"android_phone": "android-mobile", "android_pad": "android-mobile", "android_tv": "android-tv",
		"windows": "windows", "ios_phone": "ios", "ios_pad": "ios",
	}
	updateABIs = map[string][]string{
		"android-mobile": {"arm64-v8a", "armeabi-v7a"}, "android-tv": {"arm64-v8a", "armeabi-v7a"},
		"windows": {"x64"}, "ios": {"arm64"},
	}
)

func updateRepository(raw string) string {
	v := strings.TrimSpace(raw)
	if jsLength(raw) > 512 || !updateASCII.MatchString(v) {
		return ""
	}
	m := updateRepoRE.FindStringSubmatch(v)
	if m == nil || strings.HasSuffix(m[1], "-") || strings.Contains(m[1], "--") {
		return ""
	}
	repo := m[2]
	if strings.HasSuffix(strings.ToLower(repo), ".git") {
		repo = repo[:len(repo)-4]
	}
	if repo == "" || len(repo) > 100 || repo == "." || repo == ".." || strings.HasSuffix(strings.ToLower(repo), ".git") {
		return ""
	}
	return m[1] + "/" + repo
}

func updateProxy(raw string) string {
	v := strings.TrimSpace(raw)
	if jsLength(raw) > 512 || len(v) > 240 || !updateASCII.MatchString(v) {
		return ""
	}
	m := updateProxyRE.FindStringSubmatch(v)
	if m == nil {
		return ""
	}
	host := strings.ToLower(m[1])
	parts := strings.Split(host, ".")
	tld := parts[len(parts)-1]
	if len(parts) < 2 || !updateTLD.MatchString(tld) || updateReserved.MatchString(tld) ||
		host == "github.com" || host == "raw.githubusercontent.com" {
		return ""
	}
	for _, p := range parts {
		if !updateLabel.MatchString(p) {
			return ""
		}
	}
	for _, p := range strings.Split(m[2], "/") {
		if p == "." || p == ".." {
			return ""
		}
	}
	canonical := "https://" + host + m[2] + "/"
	if len(canonical) > 240 {
		return ""
	}
	return canonical
}

func updateExact(v M, keys ...string) bool {
	if len(v) != len(keys) {
		return false
	}
	for _, k := range keys {
		if _, ok := v[k]; !ok {
			return false
		}
	}
	return true
}
func updateInt(v any, min, max int64) bool {
	n, ok := v.(float64)
	return ok && n >= float64(min) && n <= float64(max) && n == float64(int64(n))
}
func updateRevision(v any) int64 {
	if !updateInt(v, 0, 9007199254740991) {
		fail(400, "invalid_settings")
	}
	return num(v)
}

func normalizeUpdateSettings(b M) {
	repo := updateRepository(str(b["repository"]))
	proxies, hasProxies := b["proxies"].([]any)
	_, enabled := b["enabled"].(bool)
	_, preview := b["allowPreview"].(bool)
	if !updateExact(b, "revision", "repository", "provider", "enabled", "allowPreview", "intervalHours", "proxies") ||
		b["provider"] != "github" || repo == "" || !enabled || !preview || !updateInt(b["intervalHours"], 1, 24) || !hasProxies || len(proxies) > 6 {
		fail(400, "invalid_settings")
	}
	updateRevision(b["revision"])
	b["repository"] = repo
	seen := map[string]bool{}
	for _, raw := range proxies {
		p, _ := raw.(M)
		name := updateProxy(str(p["url"]))
		_, ok := p["enabled"].(bool)
		if !updateExact(p, "url", "enabled") || !ok || name == "" || seen[name] {
			fail(400, "invalid_settings")
		}
		p["url"] = name
		seen[name] = true
	}
}

func validUpdateRelease(r M, repo string) bool {
	platform, version := str(r["platform"]), str(r["versionName"])
	channel, notes := str(r["channel"]), str(r["notes"])
	assets, _ := r["artifacts"].(M)
	_, withNotes := r["notes"].(string)
	if !updateExact(r, "platform", "channel", "versionName", "build", "minOS", "notes", "artifacts") ||
		(channel != "stable" && channel != "preview") || len(version) > 48 || !updateVersionRE.MatchString(version) ||
		(channel == "stable" && strings.Contains(version, "-")) || !updateInt(r["build"], 1, 2147483646) ||
		!updateInt(r["minOS"], 1, 999) || !withNotes || jsLength(notes) > 2000 || len(assets) == 0 {
		return false
	}
	base := "https://github.com/" + repo + "/releases/"
	tag := "cloudtv-" + platform + "-v" + version
	for abi, raw := range assets {
		if !slices.Contains(updateABIs[platform], abi) {
			return false
		}
		asset, _ := raw.(M)
		href := str(asset["url"])
		if platform == "ios" {
			if !updateExact(asset, "url") || len(href) > 512 || (href != base+"tag/"+tag && !updateAppleRE.MatchString(href)) {
				return false
			}
			continue
		}
		ext, limit := ".apk", int64(134217728)
		if platform == "windows" {
			ext, limit = ".zip", 2147483647
		}
		expected := base + "download/" + tag + "/MarcoMovie-" + version + "-" + platform + "-" + abi + ext
		if !updateExact(asset, "url", "sha256", "size") || href != expected || !updateHashRE.MatchString(str(asset["sha256"])) ||
			!updateInt(asset["size"], 1, limit) {
			return false
		}
	}
	return true
}

type updateHistory map[string]M

func advanceUpdates(old updateHistory, releases []M) updateHistory {
	next := updateHistory{}
	for key, r := range old {
		next[key] = r
	}
	seen := map[string]bool{}
	for _, r := range releases {
		key := str(r["platform"]) + ":" + str(r["channel"])
		if seen[key] || num(old[key]["build"]) > num(r["build"]) {
			return nil
		}
		seen[key] = true
		for _, history := range []updateHistory{old, next} {
			for _, before := range history {
				if r["platform"] != before["platform"] {
					continue
				}
				sameBuild, sameName := r["build"] == before["build"], r["versionName"] == before["versionName"]
				if (sameBuild || sameName) && (!sameBuild || !sameName || r["minOS"] != before["minOS"] || !reflect.DeepEqual(r["artifacts"], before["artifacts"])) {
					return nil
				}
			}
		}
		next[key] = r
	}
	return next
}

func updateBase64(s string) []byte {
	b, err := base64.StdEncoding.Strict().DecodeString(s)
	if err != nil || len(b) == 0 || base64.StdEncoding.EncodeToString(b) != s {
		return nil
	}
	return b
}
func parseUpdateKey(value string) *rsa.PublicKey {
	key, err := x509.ParsePKIXPublicKey(updateBase64(value))
	k, ok := key.(*rsa.PublicKey)
	if err != nil || !ok || k.Size() != 384 || k.E != 65537 {
		panic("incorrect release public key")
	}
	return k
}

// Only the integration test binary substitutes its own ephemeral public key.
var releaseVerificationKey = parseUpdateKey(updateSPKI)

type signedUpdate struct {
	envelope        M
	repository      string
	serial, expires int64
	releases        []M
}

func verifyUpdates(raw, repo string, ms int64) *signedUpdate {
	var envelope, doc M
	if len(raw) > updateLimit || !utf8.ValidString(raw) || json.Unmarshal([]byte(raw), &envelope) != nil ||
		!updateExact(envelope, "schema", "payload", "signature") || envelope["schema"] != float64(1) {
		return nil
	}
	payload := updateBase64(str(envelope["payload"]))
	sig := updateBase64(str(envelope["signature"]))
	hash := sha256.Sum256(payload)
	if len(sig) != 384 || !utf8.Valid(payload) || rsa.VerifyPKCS1v15(releaseVerificationKey, crypto.SHA256, hash[:], sig) != nil ||
		json.Unmarshal(payload, &doc) != nil || !updateExact(doc, "schema", "repository", "serial", "issuedAt", "expiresAt", "releases") ||
		doc["schema"] != float64(1) {
		return nil
	}
	for _, key := range []string{"issuedAt", "expiresAt", "serial"} {
		if !updateInt(doc[key], 1, 9007199254740991) {
			return nil
		}
	}
	name := str(doc["repository"])
	issued, expires := num(doc["issuedAt"]), num(doc["expiresAt"])
	releases, ok := doc["releases"].([]any)
	if name == "" || updateRepository(name) != name || !strings.EqualFold(name, repo) || issued > ms+300000 || expires <= ms ||
		expires <= issued || expires-issued > 366*24*updateHour || !ok || len(releases) > 8 {
		return nil
	}
	data := &signedUpdate{envelope: envelope, repository: name, serial: num(doc["serial"]), expires: expires}
	for _, raw := range releases {
		r, _ := raw.(M)
		if !validUpdateRelease(r, name) {
			return nil
		}
		data.releases = append(data.releases, r)
	}
	if advanceUpdates(nil, data.releases) == nil {
		return nil
	}
	return data
}

type updateDevice struct {
	platform, abi, channel string
	build, os              int64
}

func parseUpdateDevice(kind string, raw string) updateDevice {
	q, err := url.ParseQuery(raw)
	platform := updatePlatforms[kind]
	if err != nil || len(q) != 4 || !slices.Contains(updateABIs[platform], q.Get("abi")) ||
		(q.Get("channel") != "stable" && q.Get("channel") != "preview") {
		fail(400, "invalid_device")
	}
	for _, v := range q {
		if len(v) != 1 {
			fail(400, "invalid_device")
		}
	}
	number := func(name string, max int64) int64 {
		value := q.Get(name)
		n, e := strconv.ParseInt(value, 10, 64)
		if e != nil || n > max || !updateNumberRE.MatchString(value) {
			fail(400, "invalid_device")
		}
		return n
	}
	return updateDevice{platform, q.Get("abi"), q.Get("channel"), number("build", 2147483646), number("os", 999)}
}
func matchUpdate(d updateDevice, row M) M {
	if num(row["enabled"]) == 0 {
		return M{"state": "disabled"}
	}
	if row["state"] == "empty" && row["manifest"] == "" {
		return M{"state": "empty"}
	}
	data := cachedUpdate(row, now())
	if data == nil {
		return M{"state": "unavailable"}
	}
	preview := num(row["allow_preview"]) == 1 && d.channel == "preview"
	state := "empty"
	var best M
	for _, r := range data.releases {
		if r["platform"] != d.platform || (r["channel"] != "stable" && !preview) {
			continue
		}
		if state == "empty" {
			state = "current"
		}
		if num(r["build"]) <= d.build {
			continue
		}
		state = "incompatible"
		if num(r["minOS"]) > d.os || r["artifacts"].(M)[d.abi] == nil {
			continue
		}
		if num(r["build"]) > num(best["build"]) || (num(r["build"]) == num(best["build"]) && r["channel"] == "stable") {
			best = r
		}
	}
	if best == nil {
		return M{"state": state}
	}
	proxies := []string{}
	for _, raw := range parse(str(row["proxies"])).([]any) {
		p := raw.(M)
		if p["enabled"] == true {
			proxies = append(proxies, str(p["url"]))
		}
	}
	return M{"state": "available", "repository": data.repository, "channel": best["channel"], "manifest": data.envelope, "proxies": proxies}
}
