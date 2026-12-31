package main

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"golang.org/x/net/idna"
	"golang.org/x/text/unicode/norm"
)

var feedLabelRE = regexp.MustCompile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
var feedBadHostRE = regexp.MustCompile("(?i)(?:^|\\.)(?:localhost|local|localdomain|internal|lan|home|intranet|private|corp|arpa)$")
var feedSchemeRE = regexp.MustCompile("(?i)^[a-z][a-z0-9+.-]*://")
var feedSecretRE = regexp.MustCompile("(?i)cookie|header|token|password|secret|authorization|credential")
var feedAuthRE = regexp.MustCompile("(?i)\\b(?:bearer|basic)\\s+\\S+")
var feedJsTypeRE = regexp.MustCompile("(?i)\\.(?:m?js|py|jar)(?:[?#]|$)")
var feedNumberLabelRE = regexp.MustCompile("(?i)^(?:[0-9]+|0x[0-9a-f]*)$")
var feedHTTPRE = regexp.MustCompile("(?i)^https?://")

// feedIPv4 also accepts the numeric host forms supported by the URL standard.
func feedIPv4(host string) (string, bool) {
	parts := strings.Split(host, ".")
	if len(parts) > 1 && parts[len(parts)-1] == "" {
		parts = parts[:len(parts)-1]
	}
	if len(parts) == 0 || len(parts) > 4 {
		return "", false
	}
	nums := make([]uint64, len(parts))
	for i, p := range parts {
		if p == "" {
			return "", false
		}
		base := 10
		if strings.HasPrefix(strings.ToLower(p), "0x") {
			base = 16
			p = p[2:]
		} else if len(p) > 1 && p[0] == '0' {
			base = 8
			p = p[1:]
		}
		if p == "" {
			nums[i] = 0
			continue
		}
		n, err := strconv.ParseUint(p, base, 32)
		if err != nil {
			return "", false
		}
		nums[i] = n
	}
	for i := 0; i < len(nums)-1; i++ {
		if nums[i] > 255 {
			return "", false
		}
	}
	limit := uint64(1) << uint(8*(5-len(nums)))
	if nums[len(nums)-1] >= limit {
		return "", false
	}
	n := nums[len(nums)-1]
	for i := 0; i < len(nums)-1; i++ {
		n += nums[i] << uint(8*(3-i))
	}
	return fmt.Sprintf("%d.%d.%d.%d", byte(n>>24), byte(n>>16), byte(n>>8), byte(n)), true
}
func feedURL(raw string) (*url.URL, bool) {
	if strings.ContainsAny(raw, "\r\n\t\\") {
		return nil, false
	}
	u, err := url.Parse(raw)
	if err != nil || u == nil || u.User != nil || u.Fragment != "" || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return nil, false
	}
	h := strings.ToLower(u.Hostname())
	p := u.Port()
	if p != "" {
		n, err := strconv.Atoi(p)
		if err != nil || n < 1 || n > 65535 {
			return nil, false
		}
	}
	if strings.Contains(h, ":") {
		if net.ParseIP(h) == nil || !strings.HasPrefix(u.Host, "[") {
			return nil, false
		}
		h = "[" + strings.ToLower(h) + "]"
	} else {
		h, err = idna.Lookup.ToASCII(h)
		if err != nil {
			return nil, false
		}
		if ip, ok := feedIPv4(h); ok {
			h = ip
		} else {
			if len(h) > 253 || !strings.Contains(h, ".") || feedBadHostRE.MatchString(h) {
				return nil, false
			}
			// Numeric final labels are interpreted as IPv4 by browser URL parsers.
			labels := strings.Split(h, ".")
			if last := labels[len(labels)-1]; feedNumberLabelRE.MatchString(last) {
				return nil, false
			}
			for _, label := range strings.Split(h, ".") {
				if !feedLabelRE.MatchString(label) {
					return nil, false
				}
			}
		}
	}
	if (u.Scheme == "http" && p == "80") || (u.Scheme == "https" && p == "443") {
		p = ""
	}
	u.Host = h
	if p != "" {
		u.Host += ":" + p
	}
	if u.Path == "" {
		u.Path = "/"
	}
	return u, true
}
func feedValidURL(raw string) bool { _, ok := feedURL(raw); return ok }
func feedResolve(raw, base string) (string, bool) {
	u, err := url.Parse(raw)
	if err != nil {
		return "", false
	}
	b, err := url.Parse(base)
	if err != nil {
		return "", false
	}
	if u.Scheme == "" {
		u = b.ResolveReference(u)
	}
	v, ok := feedURL(u.String())
	if !ok {
		return "", false
	}
	return v.String(), true
}
func feedNorm(s string) string { return strings.ToLower(strings.TrimSpace(norm.NFKC.String(s))) }
func feedTerms(v any) []string {
	var s string
	switch x := v.(type) {
	case string:
		s = x
	case []string:
		s = strings.Join(x, ",")
	case []any:
		a := []string{}
		for _, y := range x {
			if t, ok := y.(string); ok {
				a = append(a, t)
			}
		}
		s = strings.Join(a, ",")
	}
	fields := strings.FieldsFunc(s, func(r rune) bool { return strings.ContainsRune(",，、\r\n", r) })
	seen := map[string]bool{}
	out := []string{}
	for _, f := range fields {
		n := feedNorm(f)
		if n != "" && !seen[n] {
			seen[n] = true
			out = append(out, n)
		}
	}
	return out
}
func feedPinNames(v any) []string {
	if a, ok := v.([]any); ok {
		out := []string{}
		for _, x := range a {
			if s, ok := x.(string); ok && strings.TrimSpace(s) != "" {
				out = append(out, strings.TrimSpace(s))
			}
		}
		return out
	}
	if a, ok := v.([]string); ok {
		return a
	}
	s, _ := v.(string)
	r := []rune(s)
	out := []string{}
	var b strings.Builder
	flush := func() {
		if n := strings.TrimSpace(b.String()); n != "" {
			out = append(out, n)
		}
		b.Reset()
	}
	for i := 0; i < len(r); i++ {
		c := r[i]
		if c == '\\' && i+1 < len(r) && strings.ContainsRune("\\,，、", r[i+1]) {
			i++
			b.WriteRune(r[i])
		} else if strings.ContainsRune(",，、\r\n", c) {
			flush()
		} else {
			b.WriteRune(c)
		}
	}
	flush()
	return out
}
func feedPinText(v any) string {
	out := []string{}
	seen := map[string]bool{}
	for _, n := range feedPinNames(v) {
		if seen[n] {
			continue
		}
		seen[n] = true
		var b strings.Builder
		for _, r := range n {
			if strings.ContainsRune("\\,，、", r) {
				b.WriteByte('\\')
			}
			b.WriteRune(r)
		}
		out = append(out, b.String())
	}
	return strings.Join(out, ",")
}
func feedPublishable(v any) bool {
	switch x := v.(type) {
	case nil, bool, float64, float32, int, int64, json.Number:
		return true
	case string:
		if strings.ContainsAny(x, "\r\n") || feedAuthRE.MatchString(x) {
			return false
		}
		if feedSchemeRE.MatchString(x) {
			u, err := url.Parse(strings.Split(x, ";md5;")[0])
			return err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" && u.User == nil && u.RawQuery == "" && u.Fragment == "" && !u.ForceQuery
		}
		return true
	case []any:
		for _, i := range x {
			if !feedPublishable(i) {
				return false
			}
		}
		return true
	case map[string]any:
		for k, i := range x {
			if feedSecretRE.MatchString(k) || !feedPublishable(i) {
				return false
			}
		}
		return true
	default:
		return false
	}
}
func feedInteger(v any) (int, bool) {
	switch n := v.(type) {
	case int:
		return n, true
	case int64:
		return int(n), true
	case float64:
		if n >= -9007199254740991 && n <= 9007199254740991 && n == float64(int(n)) {
			return int(n), true
		}
	case json.Number:
		i, e := strconv.Atoi(string(n))
		return i, e == nil
	}
	return 0, false
}

func feedTruthy(v any) bool {
	switch x := v.(type) {
	case nil:
		return false
	case bool:
		return x
	case string:
		return x != ""
	case float64:
		return x != 0
	case int:
		return x != 0
	default:
		return true
	}
}
func feedNormalizeSiteE(raw map[string]any, base string, jar any) (map[string]any, error) {
	name, ok := raw["name"].(string)
	typ, tok := feedInteger(raw["type"])
	api, aok := raw["api"].(string)
	if !ok || feedNorm(name) == "" || !tok || !aok || strings.TrimSpace(api) == "" {
		return nil, errors.New("invalid_site")
	}
	out := map[string]any{"name": strings.TrimSpace(name), "type": typ, "api": api}
	for _, k := range []string{"ext", "jar", "searchable", "quickSearch", "filterable", "playerType", "timeout"} {
		if v, ok := raw[k]; ok {
			out[k] = v
		}
	}
	resolve := func(s string) (string, error) {
		if strings.HasPrefix(s, "./") || strings.HasPrefix(s, "../") || strings.HasPrefix(s, "/") {
			b, be := url.Parse(base)
			u, ue := url.Parse(s)
			if be != nil || ue != nil {
				return "", errors.New("invalid_site")
			}
			return b.ResolveReference(u).String(), nil
		}
		return s, nil
	}
	for _, k := range []string{"api", "ext", "jar"} {
		if s, ok := out[k].(string); ok {
			v, err := resolve(s)
			if err != nil {
				return nil, err
			}
			out[k] = v
		}
	}
	if j, ok := out["jar"]; !ok || j == nil || j == "" {
		if s, ok := jar.(string); ok && s != "" {
			v, err := resolve(s)
			if err != nil {
				return nil, err
			}
			out["jar"] = v
		}
	}
	return out, nil
}
func feedNormalizeLiveE(raw map[string]any, base string) (map[string]any, error) {
	bad := errors.New("invalid_live")
	name, ok := raw["name"].(string)
	if !ok || strings.TrimSpace(name) == "" || jsLength(name) > 128 || strings.IndexFunc(name, unicode.IsControl) >= 0 {
		return nil, bad
	}
	for _, k := range []string{"api", "jar", "groups", "channels"} {
		if feedTruthy(raw[k]) {
			return nil, bad
		}
	}
	addr := func(v any) (string, bool) {
		s, ok := v.(string)
		s = strings.TrimSpace(s)
		if !ok || s == "" || jsLength(s) > 2048 || strings.ContainsAny(s, "\\?#") || strings.IndexFunc(s, func(r rune) bool { return r <= 32 }) >= 0 {
			return "", false
		}
		if base == "" {
			u, ok := feedURL(s)
			if !ok {
				return "", false
			}
			return u.String(), true
		}
		return feedResolve(s, base)
	}
	u, ok := addr(raw["url"])
	if !ok {
		return nil, bad
	}
	out := map[string]any{"name": strings.TrimSpace(name), "url": u}
	for _, k := range []string{"epg", "logo", "referer", "origin"} {
		if v, yes := raw[k]; yes && feedTruthy(v) {
			s, ok := addr(v)
			if !ok {
				return nil, bad
			}
			out[k] = s
		}
	}
	if v, yes := raw["ua"]; yes && feedTruthy(v) {
		s, ok := v.(string)
		if !ok || jsLength(s) > 512 || strings.IndexFunc(s, unicode.IsControl) >= 0 {
			return nil, bad
		}
		out["ua"] = strings.TrimSpace(s)
	}
	for _, k := range []string{"timeout", "type"} {
		if n, ok := feedInteger(raw[k]); ok && ((k == "timeout" && n > 0 && n <= 30) || (k == "type" && n >= 0 && n <= 1)) {
			out[k] = n
		}
	}
	return out, nil
}
func feedIsLive(raw map[string]any) bool {
	_, hasURL := raw["url"].(string)
	return hasURL && !has(raw, "api")
}
func feedDocument(body string) (map[string]any, error) {
	if !utf8.ValidString(body) {
		return nil, errors.New("invalid_config")
	}
	s := strings.TrimSpace(strings.TrimPrefix(body, "\ufeff"))
	if strings.HasPrefix(s, "<") {
		return nil, errors.New("feed_html")
	}
	if !(strings.HasPrefix(s, "{") || strings.HasPrefix(s, "//") || strings.HasPrefix(s, "/*")) {
		if i := strings.LastIndex(s, "**"); i >= 0 {
			s = s[i+2:]
		}
		s = strings.Map(func(r rune) rune {
			if unicode.IsSpace(r) {
				return -1
			}
			return r
		}, s)
		b, err := base64.RawStdEncoding.DecodeString(strings.TrimRight(strings.NewReplacer("-", "+", "_", "/").Replace(s), "="))
		if err != nil || !utf8.Valid(b) {
			return nil, errors.New("invalid_config")
		}
		s = strings.TrimSpace(string(b))
	}
	var doc map[string]any
	if json.Unmarshal([]byte(s), &doc) != nil {
		var b strings.Builder
		in := false
		var last byte
		for i := 0; i < len(s); i++ {
			c := s[i]
			if in {
				b.WriteByte(c)
				if c == '\\' && i+1 < len(s) {
					i++
					b.WriteByte(s[i])
				} else if c == '"' {
					in = false
					last = '"'
				}
				continue
			}
			if c == '"' {
				in = true
				b.WriteByte(c)
				continue
			}
			if c == '/' && i+1 < len(s) && s[i+1] == '/' {
				i += 2
				for i < len(s) && s[i] != '\n' && s[i] != '\r' {
					i++
				}
				b.WriteByte(' ')
				if i < len(s) {
					b.WriteByte(s[i])
				}
				continue
			}
			if c == '/' && i+1 < len(s) && s[i+1] == '*' {
				j := strings.Index(s[i+2:], "*/")
				if j < 0 {
					return nil, errors.New("invalid_config")
				}
				i += j + 3
				b.WriteByte(' ')
				continue
			}
			if c == ',' {
				if last == 0 || strings.ContainsRune("[{,", rune(last)) {
					return nil, errors.New("invalid_config")
				}
				j := i + 1
				for j < len(s) {
					if strings.ContainsRune(" \r\n\t", rune(s[j])) {
						j++
					} else if strings.HasPrefix(s[j:], "//") {
						j += 2
						for j < len(s) && s[j] != '\n' && s[j] != '\r' {
							j++
						}
					} else if strings.HasPrefix(s[j:], "/*") {
						end := strings.Index(s[j+2:], "*/")
						if end < 0 {
							return nil, errors.New("invalid_config")
						}
						j += end + 4
					} else {
						break
					}
				}
				if j < len(s) && (s[j] == '}' || s[j] == ']') {
					continue
				}
			}
			b.WriteByte(c)
			if !strings.ContainsRune(" \r\n\t", rune(c)) {
				last = c
			}
		}
		doc = nil
		if json.Unmarshal([]byte(b.String()), &doc) != nil {
			return nil, errors.New("invalid_config")
		}
	}
	if doc == nil {
		return nil, errors.New("invalid_config")
	}
	// Top-level lists win independently, including empty lists. Validate the
	// nested ones below too, before replacing any previously collected lines.
	if v, ok := doc["video"].(map[string]any); ok {
		if !has(doc, "sites") && has(v, "sites") {
			doc["sites"] = v["sites"]
			if v["spider"] != nil {
				doc["spider"] = v["spider"]
			}
		}
		if !has(doc, "lives") && has(v, "lives") {
			doc["lives"] = v["lives"]
			for _, key := range []string{"logo", "epg"} {
				if v[key] != nil {
					doc[key] = v[key]
				}
			}
		}
	}
	if _, ok := doc["urls"]; !ok {
		if a, ok := doc["storeHouse"].([]any); ok {
			xs := []any{}
			for _, x := range a {
				m, _ := x.(map[string]any)
				xs = append(xs, map[string]any{"url": m["sourceUrl"]})
			}
			doc["urls"] = xs
		}
	}
	sites, sok := doc["sites"].([]any)
	_, lok := doc["lives"].([]any)
	urls, uok := doc["urls"].([]any)
	_, hasSites := doc["sites"]
	_, hasLives := doc["lives"]
	if (!sok && !lok && !(uok && len(urls) > 0)) || (hasSites && !sok) || (hasLives && !lok) {
		return nil, errors.New("invalid_config")
	}
	if len(sites) > 10000 {
		return nil, errors.New("feed_limits")
	}
	for _, v := range sites {
		m, ok := v.(map[string]any)
		if !ok {
			continue
		}
		if m["name"] == nil || m["name"] == "" {
			if k, ok := m["key"].(string); ok {
				m["name"] = k
			}
		}
		if t, ok := m["type"].(string); ok && regexp.MustCompile("^[0134]$").MatchString(strings.TrimSpace(t)) {
			n, _ := strconv.Atoi(strings.TrimSpace(t))
			m["type"] = n
		}
		if m["type"] == nil && !feedTruthy(m["jar"]) {
			if api, ok := m["api"].(string); ok && feedHTTPRE.MatchString(api) && !feedJsTypeRE.MatchString(api) {
				u, e := url.Parse(api)
				if e != nil {
					return nil, errors.New("invalid_config")
				}
				if strings.Contains(strings.ToLower(u.Path), "xml") {
					m["type"] = 0
				} else {
					m["type"] = 1
				}
			}
		}
	}
	return doc, nil
}
func feedNormalizeSite(raw M, base string, jar any) M {
	out, err := feedNormalizeSiteE(raw, base, jar)
	if err != nil {
		return nil
	}
	return out
}
func feedNormalizeLiveBase(raw any, base string) M {
	m, ok := raw.(map[string]any)
	if !ok {
		return nil
	}
	v, err := feedNormalizeLiveE(m, base)
	if err != nil {
		return nil
	}
	return v
}
func feedNormalizeLive(raw any) M { return feedNormalizeLiveBase(raw, "") }
func isLivePayload(raw any) bool  { m, ok := raw.(map[string]any); return ok && feedIsLive(m) }
