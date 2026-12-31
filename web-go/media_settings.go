package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"unicode"

	"golang.org/x/net/idna"
)

type accountProvider struct {
	Mode   string `json:"mode"`
	APIKey string `json:"apiKey"`
}
type accountTMDB struct {
	Mode       string `json:"mode"`
	APIKey     string `json:"apiKey"`
	APIProxy   string `json:"apiProxy"`
	ImageProxy string `json:"imageProxy"`
	Language   string `json:"language"`
}
type accountMedia struct {
	TMDB    accountTMDB     `json:"tmdb"`
	MDBList accountProvider `json:"mdblist"`
	Ratings map[string]bool `json:"ratings"`
}

func accountInitialMedia() accountMedia {
	return accountMedia{TMDB: accountTMDB{Mode: "disabled", Language: "zh-CN"}, MDBList: accountProvider{Mode: "disabled"}, Ratings: map[string]bool{"managed": true, "douban": true, "tmdb": true, "mdblist": true, "rotten": true}}
}
func accountMediaCipher(c *C) cipher.AEAD {
	key := c.Env["METADATA_KEY"]
	if key == "" {
		fail(503, "metadata_key_missing")
	}
	b, e := base64.StdEncoding.DecodeString(key)
	if e != nil || len(b) != 32 {
		fail(503, "metadata_key_invalid")
	}
	block, e := aes.NewCipher(b)
	if e != nil {
		fail(503, "metadata_key_invalid")
	}
	a, e := cipher.NewGCM(block)
	if e != nil {
		fail(503, "metadata_key_invalid")
	}
	return a
}
func accountMediaAAD(uid string, rev int64) []byte {
	return []byte(stringify([]any{"media-settings-v1", uid, rev}))
}
func accountMediaSeal(c *C, uid string, rev int64, p accountMedia) string {
	g := accountMediaCipher(c)
	nonce := make([]byte, g.NonceSize())
	_, e := rand.Read(nonce)
	check(e)
	body := g.Seal(nil, nonce, []byte(stringify(p)), accountMediaAAD(uid, rev))
	return base64.StdEncoding.EncodeToString(nonce) + "." + base64.StdEncoding.EncodeToString(body)
}
func accountMediaOpen(c *C, uid string, row M) accountMedia {
	if row == nil {
		return accountInitialMedia()
	}
	g := accountMediaCipher(c)
	parts := strings.Split(str(row["ciphertext"]), ".")
	if len(parts) != 2 {
		fail(503, "metadata_unavailable")
	}
	nonce, e := base64.StdEncoding.DecodeString(parts[0])
	if e != nil || len(nonce) != g.NonceSize() {
		fail(503, "metadata_unavailable")
	}
	data, e := base64.StdEncoding.DecodeString(parts[1])
	if e != nil {
		fail(503, "metadata_unavailable")
	}
	plain, e := g.Open(nil, nonce, data, accountMediaAAD(uid, num(row["revision"])))
	if e != nil {
		fail(503, "metadata_unavailable")
	}
	var p accountMedia
	if json.Unmarshal(plain, &p) != nil {
		fail(503, "metadata_unavailable")
	}
	// Retain old encrypted profiles without activating a disabled or local key.
	if p.TMDB.Mode != "enabled" || p.TMDB.APIKey == "" {
		p.TMDB.Mode = "disabled"
	}
	if p.MDBList.Mode != "enabled" || p.MDBList.APIKey == "" {
		p.MDBList.Mode = "disabled"
	}
	if p.Ratings == nil {
		p.Ratings = accountInitialMedia().Ratings
	}
	p.Ratings["managed"] = true
	return p
}
func accountMediaAllowed(v any, fields ...string) M {
	m, ok := v.(map[string]any)
	if !ok {
		fail(400, "invalid_metadata")
	}
	for k := range m {
		found := false
		for _, f := range fields {
			if k == f {
				found = true
				break
			}
		}
		if !found {
			fail(400, "invalid_metadata")
		}
	}
	return m
}

var accountMediaKey = regexp.MustCompile("^[A-Za-z0-9._~-]+$")
var accountMediaHostLabel = regexp.MustCompile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

func accountMediaProxy(v any) string {
	if v == "" {
		return ""
	}
	s, ok := v.(string)
	if !ok || accountLength(s) > 1024 || strings.ContainsAny(s, "\\?#@|^") || strings.IndexFunc(s, unicode.IsSpace) >= 0 || !strings.HasPrefix(s, "https://") {
		fail(400, "invalid_metadata_proxy")
	}
	u, e := url.Parse(s)
	if e != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil || u.Port() == "0" {
		fail(400, "invalid_metadata_proxy")
	}
	// An invalid java.net.URI host makes Android reject the entire profile.
	host := strings.ToLower(u.Hostname())
	ip := net.ParseIP(host)
	ipv6 := strings.Contains(host, ":")
	if ipv6 != strings.HasPrefix(u.Host, "[") || (ipv6 && ip == nil) {
		fail(400, "invalid_metadata_proxy")
	}
	if ipv6 {
		host = "[" + host + "]"
	} else if ip == nil {
		if strings.IndexFunc(host, func(r rune) bool { return r > unicode.MaxASCII }) >= 0 {
			host, e = idna.Lookup.ToASCII(host)
		}
		domain := strings.TrimSuffix(host, ".")
		if e != nil || len(domain) > 253 {
			fail(400, "invalid_metadata_proxy")
		}
		labels := strings.Split(domain, ".")
		for _, label := range labels {
			if !accountMediaHostLabel.MatchString(label) {
				fail(400, "invalid_metadata_proxy")
			}
		}
		// A multi-label, non-IP hostname must end in a label starting with a letter.
		if first := labels[len(labels)-1][0]; len(labels) > 1 && first >= '0' && first <= '9' {
			fail(400, "invalid_metadata_proxy")
		}
	}
	if port := u.Port(); port != "" {
		n, err := strconv.Atoi(port)
		if err != nil || n < 1 || n > 65535 {
			fail(400, "invalid_metadata_proxy")
		}
		if n != 443 {
			host += ":" + strconv.Itoa(n)
		}
	}
	u.Host = host
	normalized := strings.TrimRight(u.String(), "/")
	if len(normalized) > 1024 || strings.ContainsAny(u.EscapedPath(), "[]") {
		fail(400, "invalid_metadata_proxy")
	}
	return normalized
}
func accountMediaUpdate(old accountMedia, raw M) accountMedia {
	b := accountMediaAllowed(raw, "revision", "tmdb", "mdblist", "ratings")
	if len(b) < 2 {
		fail(400, "invalid_metadata")
	}
	p := accountInitialMedia()
	for _, name := range []string{"tmdb", "mdblist"} {
		part, exists := b[name]
		if !exists {
			if name == "tmdb" {
				p.TMDB = old.TMDB
			} else {
				p.MDBList = old.MDBList
			}
			continue
		}
		var m M
		if name == "tmdb" {
			m = accountMediaAllowed(part, "mode", "apiKey", "language", "apiProxy", "imageProxy")
		} else {
			m = accountMediaAllowed(part, "mode", "apiKey")
		}
		mode, ok := m["mode"].(string)
		if !ok || (mode != "enabled" && mode != "disabled") {
			fail(400, "invalid_metadata")
		}
		if v, exists := m["apiKey"]; mode == "disabled" && (!exists || v != nil) {
			fail(400, "invalid_metadata_key")
		}
		credential := old.MDBList.APIKey
		if name == "tmdb" {
			credential = old.TMDB.APIKey
		}
		supplied := false
		if v, ok := m["apiKey"]; ok {
			if v == nil {
				credential = ""
			} else {
				var valid bool
				credential, valid = v.(string)
				if !valid {
					fail(400, "invalid_metadata_key")
				}
				supplied = credential != ""
			}
		}
		min := 1
		if name == "tmdb" {
			min = 16
		}
		if len(credential) > 2048 || (credential != "" && (len(credential) < min || !accountMediaKey.MatchString(credential))) || (mode == "enabled") != (credential != "") {
			fail(400, "invalid_metadata_key")
		}
		if name == "mdblist" {
			p.MDBList = accountProvider{Mode: mode, APIKey: credential}
			continue
		}
		t := old.TMDB
		t.Mode = mode
		t.APIKey = credential
		if v, ok := m["language"]; ok {
			lang, ok := v.(string)
			if !ok || (lang != "zh-CN" && lang != "zh-TW" && lang != "en-US") {
				fail(400, "invalid_metadata")
			}
			t.Language = lang
		}
		if v, ok := m["apiProxy"]; ok {
			t.APIProxy = accountMediaProxy(v)
		}
		if v, ok := m["imageProxy"]; ok {
			t.ImageProxy = accountMediaProxy(v)
		}
		if t.APIProxy != "" && t.APIProxy != old.TMDB.APIProxy && credential != "" && !supplied {
			fail(400, "confirm_metadata_proxy")
		}
		p.TMDB = t
	}
	if v, ok := b["ratings"]; ok {
		m := accountMediaAllowed(v, "managed", "douban", "tmdb", "mdblist", "rotten")
		for k := range p.Ratings {
			x, ok := m[k].(bool)
			if !ok {
				fail(400, "invalid_metadata")
			}
			p.Ratings[k] = x
		}
		if !p.Ratings["managed"] {
			fail(400, "invalid_metadata")
		}
	} else {
		p.Ratings = old.Ratings
	}
	return p
}
func accountMediaDescribe(p accountMedia, rev, updated int64) M {
	return M{"revision": rev, "updatedAt": updated,
		"tmdb":    M{"mode": p.TMDB.Mode, "configured": p.TMDB.APIKey != "", "language": p.TMDB.Language, "apiProxy": p.TMDB.APIProxy, "imageProxy": p.TMDB.ImageProxy},
		"mdblist": M{"mode": p.MDBList.Mode, "configured": p.MDBList.APIKey != ""}, "ratings": p.Ratings}
}
func accountMediaTransport(c *C) {
	u, e := url.Parse(c.Origin)
	if e != nil {
		fail(403, "https_required")
	}
	if u.Scheme == "https" {
		return
	}
	host := u.Hostname()
	if u.Scheme == "http" && (host == "localhost" || host == "127.0.0.1" || host == "::1") {
		return
	}
	fail(403, "https_required")
}
func accountMediaBrowser(c *C) string {
	accountMediaTransport(c)
	if c.Actor["device_id"] != nil || c.Actor["kind"] != nil || c.R.Header.Get("Authorization") != "" {
		fail(403, "web_only")
	}
	return str(c.Actor["id"])
}
func accountMediaRow(c *C, uid string) M {
	return one(c.DB, "SELECT revision,ciphertext,updated_at FROM account_media_settings WHERE user_id=?", uid)
}
func privateSettingsDevice(c *C) M {
	accountMediaTransport(c)
	// session() only accepts a device session via the bearer channel.
	return accountDevice(c, "android_phone", "android_pad", "android_tv", "windows", "ios_phone", "ios_pad")
}
func privateDeviceTag(c *C, schema string, revision int64) bool {
	tag := "\"" + schema + "-" + digest(stringify([]any{c.Actor["id"], c.Actor["kind"], revision})) + "\""
	return accountTag(c, tag)
}
func accountDeviceProvider(mode, key string) M {
	if mode == "enabled" {
		return M{"mode": mode, "apiKey": key}
	}
	return M{"mode": mode}
}
func (s *Server) mediaSettingsRoutes(m *http.ServeMux) {
	s.handle(m, "GET /api/v2/me/media-settings", func(c *C) any {
		c.admin()
		uid := accountMediaBrowser(c)
		row := accountMediaRow(c, uid)
		if row == nil {
			accountMediaCipher(c)
		}
		p := accountMediaOpen(c, uid, row)
		return accountMediaDescribe(p, num(row["revision"]), num(row["updated_at"]))
	})
	s.handle(m, "PATCH /api/v2/me/media-settings", func(c *C) any {
		c.admin()
		uid := accountMediaBrowser(c)
		b := c.body()
		current := revision(b["revision"])
		row := accountMediaRow(c, uid)
		if num(row["revision"]) != current {
			fail(409, "conflict")
		}
		next := accountMediaUpdate(accountMediaOpen(c, uid, row), b)
		ciphertext, n := accountMediaSeal(c, uid, current+1, next), now()
		var count int64
		if current == 0 {
			count = exec(c.DB, "INSERT INTO account_media_settings(user_id,revision,ciphertext,updated_at) VALUES(?,1,?,?) ON CONFLICT(user_id) DO NOTHING", uid, ciphertext, n)
		} else {
			count = exec(c.DB, "UPDATE account_media_settings SET revision=revision+1,ciphertext=?,updated_at=? WHERE user_id=? AND revision=?", ciphertext, n, uid, current)
		}
		if count != 1 {
			fail(409, "conflict")
		}
		return accountMediaDescribe(next, current+1, n)
	})
	s.handle(m, "GET /api/v2/me/media-settings/device", func(c *C) any {
		a := privateSettingsDevice(c)
		kind := str(a["kind"])
		// Member profiles from older Go versions stay stored but never supply devices.
		row := one(c.DB, "SELECT m.user_id,m.revision,m.ciphertext,m.updated_at FROM users u JOIN account_media_settings m ON m.user_id=u.id WHERE u.role='admin' AND u.enabled=1")
		rev := num(row["revision"])
		// Legacy TV clients reject the entire profile if it contains MDBList.
		schema, ratings := "media-3", kind != "android_tv"
		if kind == "android_tv" {
			c.W.Header().Add("Vary", "X-CloudTV-Media")
			if versions := c.R.Header.Values("X-CloudTV-Media"); len(versions) == 1 && versions[0] == "2" {
				schema, ratings = "media-3-tv2", true
			}
		}
		if privateDeviceTag(c, schema, rev) {
			return nil
		}
		p := accountMediaOpen(c, str(row["user_id"]), row)
		tm := accountDeviceProvider(p.TMDB.Mode, p.TMDB.APIKey)
		if p.TMDB.Mode == "enabled" {
			tm["apiProxy"] = p.TMDB.APIProxy
			tm["imageProxy"] = p.TMDB.ImageProxy
			tm["language"] = p.TMDB.Language
		}
		out := M{"schemaVersion": 1, "revision": rev, "tmdb": tm}
		if ratings {
			out["mdblist"] = accountDeviceProvider(p.MDBList.Mode, p.MDBList.APIKey)
			out["ratings"] = p.Ratings
		}
		return out
	})
}
