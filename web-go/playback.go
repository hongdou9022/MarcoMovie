package main

import (
	"net/url"
	"regexp"
	"strings"
)

var playbackChecksum = regexp.MustCompile("(?i);md5;[a-f0-9]{32}$")

func playbackEndpoint(value any) any {
	s, ok := value.(string)
	if !ok {
		return value
	}
	s = strings.TrimSpace(s)
	if feedHTTPRE.MatchString(s) {
		if u, err := url.Parse(s); err == nil && u.Host != "" {
			u.Scheme, u.Host = strings.ToLower(u.Scheme), strings.ToLower(u.Host)
			if u.Scheme == "https" && u.Port() == "443" || u.Scheme == "http" && u.Port() == "80" {
				u.Host = strings.TrimSuffix(u.Host, ":"+u.Port())
			}
			if u.Path == "" {
				u.Path = "/"
			}
			return u.String()
		}
	}
	return s
}

// Only the display name/key and options unused by playback are excluded.
// stringify sorts object keys recursively while preserving array order.
func playbackKey(p M) string {
	if isLivePayload(p) {
		typ := p["type"]
		if typ == nil {
			typ = 0
		}
		return stringify([]any{"live", playbackEndpoint(p["url"]), typ, str(p["ua"]), playbackEndpoint(str(p["referer"])), playbackEndpoint(str(p["origin"]))})
	}
	api := playbackEndpoint(p["api"])
	typ := num(p["type"])
	direct := (typ == 0 || typ == 1 || typ == 4) && feedHTTPRE.MatchString(str(api)) && !feedJsTypeRE.MatchString(str(api))
	var jar any
	if !direct && feedTruthy(p["jar"]) {
		jar = playbackEndpoint(p["jar"])
		if s, ok := jar.(string); ok {
			jar = playbackChecksum.ReplaceAllStringFunc(s, strings.ToLower)
		}
	}
	ext := p["ext"]
	if ext == "" {
		ext = nil
	}
	return stringify([]any{"vod", p["type"], api, ext, jar, p["playerType"]})
}
