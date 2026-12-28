package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
)

var driveNames = []string{"quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak", "uc_tv"}
var driveASCII = regexp.MustCompile(`^[\x20-\x7e]*$`)
var driveToken = regexp.MustCompile(`^[A-Za-z0-9._~+/=%:-]+$`)
var driveBad = regexp.MustCompile(`(?i)^(?:https?:|\.?/|undefined$|\[)|<html|<!doctype|404 not found|502 bad gateway|nginx/|(?:^|[;"\s])(?:pass(?:word|wd)?|pwd)["\s]*[=:]`)
var driveLogin = regexp.MustCompile(`^[^\s@:]+@[^\s@:]+[:#|]`)

func driveBrowserOwner(c *C) string {
	u := accountMediaBrowser(c)
	if c.Actor["role"] != "vip" {
		fail(403, "vip_required")
	}
	return u
}
func driveCipher(c *C) cipher.AEAD {
	k := c.Env["DRIVE_KEY"]
	if k == "" {
		fail(503, "drive_key_missing")
	}
	b, e := base64.StdEncoding.DecodeString(k)
	if e != nil || len(b) != 32 || k == c.Env["METADATA_KEY"] || k == c.Env["CATALOG_KEY"] {
		fail(503, "drive_key_invalid")
	}
	bl, e := aes.NewCipher(b)
	check(e)
	g, e := cipher.NewGCM(bl)
	check(e)
	return g
}
func driveSeal(c *C, user string, rev int64, p any) string {
	g := driveCipher(c)
	nonce := make([]byte, g.NonceSize())
	_, e := rand.Read(nonce)
	check(e)
	sealed := g.Seal(nil, nonce, []byte(stringify(p)), []byte(stringify([]any{"drive-settings-v1", user, rev})))
	return base64.StdEncoding.EncodeToString(nonce) + "." + base64.StdEncoding.EncodeToString(sealed)
}
func driveOpen(c *C, user string, row M, target any) {
	if row == nil && c.Actor["device_id"] != nil {
		return
	}
	g := driveCipher(c)
	if row == nil {
		return
	}
	p := strings.Split(str(row["ciphertext"]), ".")
	if len(p) != 2 {
		fail(503, "drive_unavailable")
	}
	n, e := base64.StdEncoding.DecodeString(p[0])
	if e != nil || len(n) != g.NonceSize() {
		fail(503, "drive_unavailable")
	}
	b, e := base64.StdEncoding.DecodeString(p[1])
	if e != nil {
		fail(503, "drive_unavailable")
	}
	plain, e := g.Open(nil, n, b, []byte(stringify([]any{"drive-settings-v1", user, num(row["revision"])})))
	if e != nil || json.Unmarshal(plain, target) != nil {
		fail(503, "drive_unavailable")
	}
}
func driveRow(c *C, user string) M {
	return one(c.DB, "SELECT revision,ciphertext,updated_at FROM account_drive_settings WHERE user_id=?", user)
}
func driveDescribe(p map[string]string, rev, updated int64) M {
	d := M{}
	for _, name := range driveNames {
		d[name] = M{"configured": p[name] != ""}
	}
	return M{"revision": rev, "updatedAt": updated, "drives": d}
}
func driveCredential(name string, raw any) string {
	invalid := func() { fail(400, "invalid_drive_credential") }
	v, ok := raw.(string)
	if !ok || len(v) > 8192 || !driveASCII.MatchString(v) {
		invalid()
	}
	v = strings.TrimSpace(v)
	if len(v) < 10 || driveLogin.MatchString(v) || driveBad.MatchString(v) {
		invalid()
	}
	if name == "uc_tv" {
		valid := func(s string) bool {
			return len(s) >= 12 && len(s) <= 4096 && driveToken.MatchString(s) && !regexp.MustCompile(`(?i)^__puu?s=`).MatchString(s)
		}
		if !strings.HasPrefix(v, "{") {
			v = regexp.MustCompile(`(?i)^(uc_tv_token|uc_token)=`).ReplaceAllString(v, "")
			if !valid(v) {
				invalid()
			}
			return v
		}
		var p M
		if json.Unmarshal([]byte(v), &p) != nil || p == nil {
			invalid()
		}
		pick := func(keys ...string) any {
			for _, k := range keys {
				if p[k] != nil {
					return p[k]
				}
			}
			return nil
		}
		r := pick("refresh_token", "refreshToken", "uc_token", "uc_tv_token", "tv_refresh_token")
		refresh, ok := r.(string)
		if !ok || !valid(refresh) {
			invalid()
		}
		// The bundle itself is a string on the wire. Preserve the Worker field order.
		next := struct {
			Refresh string `json:"refresh_token"`
			Access  string `json:"access_token,omitempty"`
			Device  string `json:"device_id,omitempty"`
			Expires *int64 `json:"expires_at,omitempty"`
		}{Refresh: refresh}
		if a := pick("access_token", "accessToken"); a != nil {
			s, ok := a.(string)
			if !ok || !valid(s) {
				invalid()
			}
			next.Access = s
		}
		if a := pick("device_id", "deviceId"); a != nil {
			s, ok := a.(string)
			if !ok || !regexp.MustCompile(`^[!-~]{1,256}$`).MatchString(s) {
				invalid()
			}
			next.Device = s
		}
		if a := pick("expires_at", "expiresAt", "expires_at_ms", "expiresAtMs"); a != nil {
			n, ok := a.(float64)
			if !ok || n < 0 || n > 9007199254740991 || float64(int64(n)) != n {
				invalid()
			}
			expiry := int64(n)
			next.Expires = &expiry
		}
		normalized := stringify(next)
		if len(normalized) > 8192 {
			invalid()
		}
		return normalized
	}
	if name == "ali" {
		v = regexp.MustCompile(`(?i)^(ali_token|refresh_token)=`).ReplaceAllString(v, "")
		if len(v) < 16 || len(v) > 1024 || !driveToken.MatchString(v) || (len(v) > 160 && !regexp.MustCompile(`^eyJ[\w-]{7,}\.[\w-]{10,}\.[\w-]{10,}$`).MatchString(v)) {
			invalid()
		}
		return v
	}
	if strings.HasPrefix(v, "{") {
		if name != "189" && name != "123" {
			invalid()
		}
		var p M
		if json.Unmarshal([]byte(v), &p) != nil || p == nil {
			invalid()
		}
		found := false
		for k, x := range p {
			if regexp.MustCompile(`(?i)passw|pwd`).MatchString(k) {
				invalid()
			}
			s, ok := x.(string)
			if !ok {
				if _, ok = x.(float64); !ok {
					invalid()
				}
				s = stringify(x)
			}
			if !driveASCII.MatchString(s) {
				invalid()
			}
			if regexp.MustCompile(`(?i)token|cookie|authorization`).MatchString(k) && len(s) >= 8 {
				if _, ok := x.(string); ok {
					found = true
				}
			}
		}
		if !found {
			invalid()
		}
		normalized := stringify(p)
		if len(normalized) > 8192 {
			invalid()
		}
		return normalized
	}
	v = strings.TrimSpace(regexp.MustCompile(`(?i)^cookie:\s*`).ReplaceAllString(v, ""))
	if name == "quark" || name == "uc" || name == "baidu" {
		pattern := `(?i)(?:^|;\s*)__puu?s=[^;\s]+`
		if name == "baidu" {
			pattern = `(?i)(?:^|;\s*)BDUSS=[^;\s]{12,}`
		}
		if !regexp.MustCompile(pattern).MatchString(v) {
			invalid()
		}
	}
	if len(v) < 10 || regexp.MustCompile(`(?i)^(?:https?:|\.?/|<|\[|\{)`).MatchString(v) {
		invalid()
	}
	return v
}
func saveDrives(c *C, user string, b M) M {
	current := revision(b["revision"])
	row := driveRow(c, user)
	if num(row["revision"]) != current {
		fail(409, "conflict")
	}
	for k := range b {
		if k != "revision" && k != "drives" {
			fail(400, "invalid_drive_settings")
		}
	}
	changes, ok := b["drives"].(map[string]any)
	if !ok || len(changes) == 0 {
		fail(400, "invalid_drive_settings")
	}
	next := map[string]string{}
	driveOpen(c, user, row, &next)
	for name, raw := range changes {
		known := false
		for _, k := range driveNames {
			if name == k {
				known = true
				break
			}
		}
		if !known {
			fail(400, "invalid_drive_settings")
		}
		if raw == nil {
			delete(next, name)
		} else {
			next[name] = driveCredential(name, raw)
		}
	}
	sealed, n := driveSeal(c, user, current+1, next), now()
	var changed int64
	if current == 0 {
		changed = exec(c.DB, "INSERT INTO account_drive_settings(user_id,revision,ciphertext,updated_at) VALUES(?,1,?,?) ON CONFLICT(user_id) DO NOTHING", user, sealed, n)
	} else {
		changed = exec(c.DB, "UPDATE account_drive_settings SET revision=revision+1,ciphertext=?,updated_at=? WHERE user_id=? AND revision=?", sealed, n, user, current)
	}
	if changed != 1 {
		fail(409, "conflict")
	}
	return driveDescribe(next, current+1, n)
}
func (s *Server) driveSettingsRoutes(m *http.ServeMux) {
	base := "/api/v2/me/drive-settings"
	s.handle(m, "GET "+base, func(c *C) any {
		u := driveBrowserOwner(c)
		row := driveRow(c, u)
		p := map[string]string{}
		driveOpen(c, u, row, &p)
		return driveDescribe(p, num(row["revision"]), num(row["updated_at"]))
	})
	s.handle(m, "PATCH "+base, func(c *C) any { return saveDrives(c, driveBrowserOwner(c), c.body(131072)) })
	s.handle(m, "GET "+base+"/device", func(c *C) any {
		a := privateSettingsDevice(c)
		u := str(a["id"])
		row := driveRow(c, u)
		rev := num(row["revision"])
		if privateDeviceTag(c, "drives-1", rev) {
			return nil
		}
		p := map[string]string{}
		driveOpen(c, u, row, &p)
		return M{"schemaVersion": 1, "revision": rev, "drives": p}
	})
}
