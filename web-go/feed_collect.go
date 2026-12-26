package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"golang.org/x/net/html"
)

var errFeedUnapproved = errors.New("unapproved_feed")

func feedKey(s *Server) []byte {
	if s.Env["CATALOG_KEY"] == "" {
		fail(503, "catalog_key_missing")
	}
	k, err := base64.StdEncoding.DecodeString(s.Env["CATALOG_KEY"])
	if err != nil || len(k) != 32 {
		fail(503, "catalog_key_invalid")
	}
	return k
}
func feedSeal(s *Server, plain string) string {
	b, e := aes.NewCipher(feedKey(s))
	check(e)
	g, e := cipher.NewGCM(b)
	check(e)
	iv := make([]byte, g.NonceSize())
	_, e = rand.Read(iv)
	check(e)
	enc := g.Seal(nil, iv, []byte(plain), nil)
	return base64.StdEncoding.EncodeToString(iv) + "." + base64.StdEncoding.EncodeToString(enc)
}
func feedOpen(s *Server, sealed string) string {
	k := feedKey(s)
	p := strings.Split(sealed, ".")
	if len(p) != 2 {
		panic(errors.New("invalid_cipher"))
	}
	iv, e := base64.StdEncoding.DecodeString(p[0])
	check(e)
	ct, e := base64.StdEncoding.DecodeString(p[1])
	check(e)
	b, e := aes.NewCipher(k)
	check(e)
	g, e := cipher.NewGCM(b)
	check(e)
	if len(iv) != g.NonceSize() {
		panic(errors.New("invalid_cipher"))
	}
	out, e := g.Open(nil, iv, ct, nil)
	check(e)
	return string(out)
}
func feedPublicIP(ip net.IP) bool {
	if !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() {
		return false
	}
	// Reserved, documentation, carrier-grade NAT and transition networks.
	for _, cidr := range []string{"0.0.0.0/8", "100.64.0.0/10", "192.0.0.0/24", "192.0.2.0/24", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "240.0.0.0/4", "2001:db8::/32", "2001::/32", "2002::/16", "64:ff9b::/96", "64:ff9b:1::/48", "::/96", "100::/64"} {
		_, n, _ := net.ParseCIDR(cidr)
		if n.Contains(ip) {
			return false
		}
	}
	return true
}
func feedTransport(s *Server) http.RoundTripper {
	if s.FeedTransport != nil {
		return s.FeedTransport
	}
	return &http.Transport{
		Proxy: nil, DisableCompression: true, ForceAttemptHTTP2: true,
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			host, port, e := net.SplitHostPort(address)
			if e != nil {
				return nil, e
			}
			ips, e := net.DefaultResolver.LookupIPAddr(ctx, host)
			if e != nil || len(ips) == 0 {
				return nil, errors.New("feed_unreachable")
			}
			for _, ip := range ips {
				if !feedPublicIP(ip.IP) {
					return nil, errFeedUnapproved
				}
			}
			var last error
			for _, ip := range ips {
				d := net.Dialer{Timeout: 5 * time.Second}
				conn, e := d.DialContext(ctx, network, net.JoinHostPort(ip.IP.String(), port))
				if e == nil {
					return conn, nil
				}
				last = e
			}
			return nil, last
		},
		TLSHandshakeTimeout: 5 * time.Second, ResponseHeaderTimeout: 8 * time.Second,
		MaxIdleConns: 20, IdleConnTimeout: 30 * time.Second,
	}
}
func feedPrimary(htmlText, page string) string {
	parent, e := url.Parse(page)
	if e != nil {
		return ""
	}
	z := html.NewTokenizer(strings.NewReader(htmlText))
	found := map[string]bool{}
	for {
		tt := z.Next()
		if tt == html.ErrorToken {
			break
		}
		if tt != html.StartTagToken && tt != html.SelfClosingTagToken {
			continue
		}
		t := z.Token()
		a := map[string]string{}
		for _, attr := range t.Attr {
			a[attr.Key] = attr.Val
		}
		group := strings.TrimSpace(a["data-category"])
		if a["data-type"] != "copy" || strings.TrimSpace(a["data-badge"]) != "主用" || (group != "空壳接口" && !strings.EqualFold(group, "TVBox接口") && group != "影视接口") {
			continue
		}
		if raw := strings.TrimSpace(a["data-url"]); raw != "" {
			found[raw] = true
		}
	}
	if len(found) != 1 {
		return ""
	}
	for raw := range found {
		u, ok := feedURL(raw)
		if !ok || u.Hostname() != parent.Hostname() || u.Scheme != parent.Scheme || u.RawQuery != "" || u.String() == page {
			return ""
		}
		return u.String()
	}
	return ""
}
func feedRules(body, saved M) M {
	out := M{}
	for _, pair := range [][2]string{{"allowlist", "allowlist"}, {"denylist", "denylist"}, {"includeList", "include_list"}, {"liveAllowlist", "live_allowlist"}, {"liveDenylist", "live_denylist"}, {"liveIncludeList", "live_include_list"}} {
		v, ok := body[pair[0]]
		if !ok || v == nil {
			v = saved[pair[1]]
		}
		if v == nil {
			v = ""
		}
		switch x := v.(type) {
		case string:
		case []string:
		case []any:
			for _, t := range x {
				if _, ok := t.(string); !ok {
					fail(400, "invalid")
				}
			}
		default:
			fail(400, "invalid")
		}
		if strings.Contains(pair[1], "include_list") {
			out[pair[0]] = feedPinText(v)
		} else {
			out[pair[0]] = strings.Join(feedTerms(v), ",")
		}
	}
	return out
}

type feedGroup struct {
	Counts   map[string]int `json:"counts"`
	Kept     []string       `json:"kept"`
	Excluded []M            `json:"excluded"`
}
type feedLine struct {
	Identity string
	Site     M
}
type feedResult struct {
	Kept      []feedLine
	Excluded  []M
	Counts    map[string]int
	Vod, Live feedGroup
}

func feedCounts() map[string]int {
	return map[string]int{"raw": 0, "keep": 0, "pinned": 0, "blacklist": 0, "not_whitelisted": 0, "sensitive": 0, "duplicate": 0}
}
func feedNewGroup() feedGroup {
	return feedGroup{Counts: feedCounts(), Kept: []string{}, Excluded: []M{}}
}

type feedSelection struct {
	keys      map[string]string
	anonymous map[string]int
	playback  map[string]bool
}

func newFeedSelection(playback map[string]bool) *feedSelection {
	return &feedSelection{keys: map[string]string{}, anonymous: map[string]int{}, playback: playback}
}
func feedSelect(g *feedGroup, site M, identity, configPrefix string, explicit bool, selection *feedSelection, rules M, live bool, result *feedResult) error {
	signature := playbackKey(site)
	if explicit {
		if prior, exists := selection.keys[identity]; exists && prior != signature {
			return errors.New("duplicate_key")
		}
		selection.keys[identity] = signature
	}
	allow, deny, pin := rules["allowlist"], rules["denylist"], rules["includeList"]
	if live {
		allow, deny, pin = rules["liveAllowlist"], rules["liveDenylist"], rules["liveIncludeList"]
	}
	name := str(site["name"])
	n := feedNorm(name)
	reason := "keep"
	for _, p := range feedPinNames(pin) {
		if feedNorm(p) == n {
			reason = "pinned"
			break
		}
	}
	if reason == "keep" {
		for _, p := range feedTerms(deny) {
			if strings.Contains(n, p) {
				reason = "blacklist"
				break
			}
		}
	}
	if reason == "keep" {
		a := feedTerms(allow)
		if len(a) > 0 {
			reason = "not_whitelisted"
			for _, p := range a {
				if strings.Contains(n, p) {
					reason = "keep"
					break
				}
			}
		}
	}
	if (reason == "pinned" || reason == "keep") && selection.playback[signature] {
		reason = "duplicate"
	}
	if reason == "pinned" {
		g.Counts["pinned"]++
		result.Counts["pinned"]++
		reason = "keep"
	}
	g.Counts[reason]++
	result.Counts[reason]++
	if reason == "keep" {
		selection.playback[signature] = true
		if !explicit {
			if index, exists := selection.anonymous[identity]; exists {
				prior := &result.Kept[index]
				if prior.Identity == identity {
					prior.Identity = configPrefix + playbackKey(prior.Site)
				}
				identity = configPrefix + signature
			} else {
				selection.anonymous[identity] = len(result.Kept)
			}
		}
		g.Kept = append(g.Kept, name)
		result.Kept = append(result.Kept, feedLine{identity, site})
	} else {
		ex := M{"name": name, "reason": reason}
		g.Excluded = append(g.Excluded, ex)
		result.Excluded = append(result.Excluded, ex)
	}
	return nil
}
func feedSensitive(g *feedGroup, result *feedResult, label string) {
	g.Counts["sensitive"]++
	result.Counts["sensitive"]++
	ex := M{"name": label, "reason": "sensitive"}
	g.Excluded = append(g.Excluded, ex)
	result.Excluded = append(result.Excluded, ex)
}
func feedCollect(s *Server, raw string, rules M, save bool) (*feedResult, error) {
	result := &feedResult{Counts: feedCounts(), Vod: feedNewGroup(), Live: feedNewGroup(), Kept: []feedLine{}, Excluded: []M{}}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	transport := feedTransport(s)
	if s.FeedTransport == nil {
		defer transport.(*http.Transport).CloseIdleConnections()
	}
	client := &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	size, requests := int64(0), 0
	readDoc := func(start string, tvbox, directory bool) (M, string, string, error) {
		current := start
		for hop := 0; hop < 4; hop++ {
			u, ok := feedURL(current)
			if !ok {
				return nil, "", "", errors.New("unapproved_feed")
			}
			current = u.String()
			requests++
			if requests > 24 {
				return nil, "", "", errors.New("feed_limits")
			}
			resource := current
			if tvbox {
				resource = "tvbox:" + current
			}
			key := "feed-cache/v1/" + digest(resource)
			var prior M
			if obj := getObject(s.DB, key); obj != "" {
				func() { defer func() { _ = recover() }(); _ = json.Unmarshal([]byte(feedOpen(s, obj)), &prior) }()
			}
			req, e := http.NewRequestWithContext(ctx, "GET", current, nil)
			if e != nil {
				return nil, "", "", errors.New("unapproved_feed")
			}
			req.Header.Set("Accept", "application/json")
			if tvbox {
				req.Header.Set("User-Agent", "okhttp/3.15")
			}
			if v := str(prior["etag"]); v != "" {
				req.Header.Set("If-None-Match", v)
			}
			if v := str(prior["modified"]); v != "" {
				req.Header.Set("If-Modified-Since", v)
			}
			resp, e := client.Do(req)
			if e != nil {
				if ctx.Err() != nil {
					return nil, "", "", errors.New("feed_timeout")
				}
				if errors.Is(e, errFeedUnapproved) {
					return nil, "", "", errFeedUnapproved
				}
				return nil, "", "", errors.New("feed_unreachable")
			}
			if resp.StatusCode == 301 || resp.StatusCode == 302 || resp.StatusCode == 303 || resp.StatusCode == 307 || resp.StatusCode == 308 {
				loc := resp.Header.Get("Location")
				resp.Body.Close()
				target, e := u.Parse(loc)
				if e != nil || loc == "" {
					return nil, "", "", errors.New("feed_unreachable")
				}
				current = target.String()
				continue
			}
			cached := resp.StatusCode == 304 && prior != nil
			var body string
			if cached {
				resp.Body.Close()
				body = str(prior["body"])
				size += int64(len(body))
			} else {
				if resp.StatusCode < 200 || resp.StatusCode >= 300 {
					resp.Body.Close()
					if tvbox && resp.StatusCode == 406 {
						return nil, "", "", nil
					}
					return nil, "", "", errors.New("feed_unreachable")
				}
				b, e := io.ReadAll(io.LimitReader(resp.Body, 1024*1024-size+1))
				resp.Body.Close()
				if e != nil {
					if ctx.Err() != nil {
						return nil, "", "", errors.New("feed_timeout")
					}
					return nil, "", "", errors.New("feed_unreachable")
				}
				body = string(b)
				size += int64(len(b))
			}
			if size > 1024*1024 {
				return nil, "", "", errors.New("feed_limits")
			}
			doc, e := feedDocument(body)
			if e != nil {
				if e.Error() == "feed_html" {
					if directory {
						if entry := feedPrimary(body, current); entry != "" {
							return nil, "", entry, nil
						}
					}
					if tvbox {
						return nil, "", "", nil
					}
				}
				return nil, "", "", e
			}
			if save && !cached {
				validator := func(s string) string {
					if len(s) > 512 || strings.ContainsAny(s, "\r\n") {
						return ""
					}
					return s
				}
				etag, modified := validator(resp.Header.Get("ETag")), validator(resp.Header.Get("Last-Modified"))
				if etag != "" || modified != "" {
					putObject(s.DB, key, feedSeal(s, stringify(M{"etag": etag, "modified": modified, "body": body})))
				} else if prior != nil {
					removeObject(s.DB, key)
				}
			}
			return doc, current, "", nil
		}
		return nil, "", "", errors.New("feed_limits")
	}
	visited := map[string]bool{}
	// Nested documents share a refresh scope. Their identities are prefixed by
	// document, but two aliases of the same playback configuration compete.
	vodPlayback, livePlayback := map[string]bool{}, map[string]bool{}
	var load func(string, int, bool) error
	load = func(raw string, depth int, directory bool) error {
		u, ok := feedURL(raw)
		if !ok {
			return errors.New("unapproved_feed")
		}
		entry := u.String()
		if depth > 3 || visited[entry] || len(visited) >= 16 {
			return errors.New("feed_limits")
		}
		visited[entry] = true
		doc, base, primary, e := readDoc(entry, true, directory)
		if e != nil {
			return e
		}
		if primary != "" {
			return load(primary, depth, false)
		}
		if doc == nil {
			doc, base, primary, e = readDoc(entry, false, directory)
			if e != nil {
				return e
			}
			if primary != "" {
				return load(primary, depth, false)
			}
		}
		if doc == nil {
			return errors.New("invalid_config")
		}
		prefix := "root"
		if depth > 0 {
			b, _ := url.Parse(base)
			prefix = b.Scheme + "://" + b.Host + b.EscapedPath()
		}
		sites, _ := doc["sites"].([]any)
		lives, _ := doc["lives"].([]any)
		selection, liveSelection := newFeedSelection(vodPlayback), newFeedSelection(livePlayback)
		for _, v := range sites {
			result.Vod.Counts["raw"]++
			result.Counts["raw"]++
			m, _ := v.(map[string]any)
			if m != nil && !feedPublishable(m) {
				feedSensitive(&result.Vod, result, "[受保护的来源]")
				continue
			}
			site := feedNormalizeSite(m, base, doc["spider"])
			if site == nil {
				return errors.New("invalid_config")
			}
			if !feedPublishable(site) {
				feedSensitive(&result.Vod, result, "[受保护的来源]")
				continue
			}
			key := ""
			if k := strings.TrimSpace(str(m["key"])); k != "" {
				key = "key:" + k
			} else {
				key = "anonymous:" + stringify([]any{site["type"], site["api"], site["ext"]})
			}
			if err := feedSelect(&result.Vod, site, prefix+"|"+key, prefix+"|config:", strings.TrimSpace(str(m["key"])) != "", selection, rules, false, result); err != nil {
				return err
			}
		}
		if len(lives) > 500 {
			return errors.New("invalid_config")
		}
		for i, v := range lives {
			result.Live.Counts["raw"]++
			result.Counts["raw"]++
			m, ok := v.(map[string]any)
			if !ok {
				if u, yes := v.(string); yes {
					m = M{"name": "直播 " + strconv.Itoa(i+1), "url": u}
				} else {
					m = M{}
				}
			}
			m2 := M{}
			for k, x := range m {
				m2[k] = x
			}
			for _, k := range []string{"epg", "logo"} {
				if m2[k] == nil || m2[k] == "" {
					m2[k] = doc[k]
				}
			}
			site := feedNormalizeLiveBase(m2, base)
			if !feedPublishable(m) || site == nil || !feedPublishable(site) {
				feedSensitive(&result.Live, result, "[已过滤的直播源]")
				continue
			}
			key := "url:" + str(site["url"])
			if k := strings.TrimSpace(str(m["key"])); k != "" {
				key = "key:" + k
			}
			key = "live:" + key
			if err := feedSelect(&result.Live, site, prefix+"|"+key, prefix+"|live:config:", strings.TrimSpace(str(m["key"])) != "", liveSelection, rules, true, result); err != nil {
				return err
			}
		}
		urls, _ := doc["urls"].([]any)
		if len(sites) > 0 || len(urls) == 0 {
			return nil
		}
		for _, child := range urls {
			m, ok := child.(map[string]any)
			if !ok || strings.TrimSpace(str(m["url"])) == "" {
				return errors.New("invalid_config")
			}
			b, _ := url.Parse(base)
			u, e := b.Parse(str(m["url"]))
			if e != nil {
				return errors.New("unapproved_feed")
			}
			if e = load(u.String(), depth+1, false); e != nil {
				return e
			}
		}
		return nil
	}
	if e := load(raw, 0, true); e != nil {
		return nil, e
	}
	if len(result.Kept) > 5000 {
		return nil, errors.New("duplicate_or_large")
	}
	// Query parameters aren't part of the persistent source identity.
	// Reject collisions across documents before returning a partial catalog.
	identities := make(map[string]bool, len(result.Kept))
	for _, line := range result.Kept {
		if identities[line.Identity] {
			return nil, errors.New("duplicate_or_large")
		}
		identities[line.Identity] = true
	}
	return result, nil
}
