package main

import (
	"context"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strings"
	"time"
)

const driveQRUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

func trimQR(s string) string               { return strings.TrimSpace(s) }
func trimQRSuffix(s, suffix string) string { return strings.TrimSpace(strings.TrimSuffix(s, suffix)) }
func driveQRText(v any, max int) string {
	s, ok := v.(string)
	if !ok || strings.TrimSpace(s) == "" || len(s) > max || regexp.MustCompile(`[\x00-\x1f\x7f]`).MatchString(s) {
		panic("qr_response")
	}
	return strings.TrimSpace(s)
}
func driveQRToken(v any) string {
	s := driveQRText(v, 4096)
	if !regexp.MustCompile(`^[!-~]+$`).MatchString(s) || strings.ContainsAny(s, ";\\") || regexp.MustCompile(`(?i)^https?:`).MatchString(s) {
		panic("qr_response")
	}
	return s
}
func driveQRCode(v any) string {
	switch x := v.(type) {
	case string:
		return x
	case float64:
		return stringify(x)
	case int:
		return stringify(x)
	case int64:
		return stringify(x)
	}
	panic("qr_response")
}
func driveQRDigits(v any) string {
	s := driveQRCode(v)
	if !regexp.MustCompile(`^\d{1,20}$`).MatchString(s) {
		panic("qr_response")
	}
	return s
}
func driveQROfficial(v any, hosts ...string) string {
	s := driveQRText(v, 4096)
	u, e := url.Parse(s)
	if e != nil || u.Scheme != "https" || u.User != nil || u.Port() != "" || regexp.MustCompile(`[\s\\]`).MatchString(s) {
		panic("qr_response")
	}
	for _, host := range hosts {
		if u.Hostname() == host {
			return s
		}
	}
	panic("qr_response")
}

type driveQROptions struct {
	Headers map[string]string
	Form    url.Values
	Cookies map[string]string
	Timeout time.Duration
	JSON    string
	Pending bool
}

func driveQRRequest(c *C, raw string, o driveQROptions) string {
	u, e := url.Parse(raw)
	if e != nil || u.Scheme != "https" || u.User != nil || u.Port() != "" || len(raw) > 8192 {
		panic("qr_target")
	}
	hosts := map[string]bool{"uop.quark.cn": true, "pan.quark.cn": true, "drive-pc.quark.cn": true, "api.open.uc.cn": true, "drive.uc.cn": true, "pc-api.uc.cn": true, "passport.baidu.com": true, "pan.baidu.com": true, "passport.aliyundrive.com": true, "qrcodeapi.115.com": true, "login.123pan.com": true, "open-api-drive.uc.cn": true, "api.extscreen.com": true}
	if !hosts[u.Hostname()] {
		panic("qr_target")
	}
	if u.Hostname() == "open-api-drive.uc.cn" && (u.Path != "/oauth/authorize" && u.Path != "/oauth/code") {
		panic("qr_target")
	}
	if u.Hostname() == "api.extscreen.com" && (u.Path != "/ucdrive/token" || o.JSON == "") {
		panic("qr_target")
	}
	timeout := o.Timeout
	if timeout == 0 {
		timeout = 10 * time.Second
	}
	if timeout > 35*time.Second {
		timeout = 35 * time.Second
	}
	ctx, cancel := context.WithTimeout(c.R.Context(), timeout)
	defer cancel()
	method, body := "GET", ""
	if o.Form != nil {
		method, body = "POST", o.Form.Encode()
	}
	if o.JSON != "" {
		method, body = "POST", o.JSON
	}
	r, e := http.NewRequestWithContext(ctx, method, raw, strings.NewReader(body))
	check(e)
	r.Header.Set("User-Agent", driveQRUA)
	r.Header.Set("Cache-Control", "no-store")
	for k, v := range o.Headers {
		r.Header.Set(k, v)
	}
	if o.Form != nil {
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
	}
	if o.JSON != "" {
		r.Header.Set("Content-Type", "application/json; charset=UTF-8")
	}
	if o.Cookies != nil {
		keys := []string{}
		for k := range o.Cookies {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		pairs := []string{}
		for _, k := range keys {
			pairs = append(pairs, k+"="+o.Cookies[k])
		}
		if len(pairs) > 0 {
			r.Header.Set("Cookie", strings.Join(pairs, "; "))
		}
	}
	client := &http.Client{Transport: c.DriveTransport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	resp, e := client.Do(r)
	if e != nil {
		if o.Pending {
			panic("qr_transient")
		}
		if ctx.Err() != nil {
			panic("qr_timeout")
		}
		panic("qr_response")
	}
	defer resp.Body.Close()
	if o.Pending && resp.StatusCode >= 500 {
		panic("qr_transient")
	}
	if (resp.StatusCode < 200 || resp.StatusCode >= 300) && !(o.Pending && resp.StatusCode == 400) {
		panic("qr_response")
	}
	if resp.ContentLength > 512*1024 {
		panic("qr_response")
	}
	bytes, e := io.ReadAll(io.LimitReader(resp.Body, 512*1024+1))
	if e != nil || len(bytes) > 512*1024 {
		panic("qr_response")
	}
	if o.Cookies != nil {
		for _, cookie := range resp.Cookies() {
			if len(cookie.Name) > 80 || len(cookie.Value) > 8192 || !regexp.MustCompile(`^[A-Za-z0-9_.-]+$`).MatchString(cookie.Name) || !regexp.MustCompile(`^[!-~]*$`).MatchString(cookie.Value) {
				continue
			}
			if cookie.Value == "" || cookie.MaxAge < 0 {
				delete(o.Cookies, cookie.Name)
			} else {
				o.Cookies[cookie.Name] = cookie.Value
			}
		}
		if len(stringify(o.Cookies)) > 32768 {
			panic("qr_response")
		}
	}
	text := string(bytes)
	if o.Pending && resp.StatusCode == 400 && driveQRCode(driveQRParse(text, "")["status"]) == "0" {
		panic("qr_response")
	}
	return text
}
func driveQRReply(c *C, raw string, o driveQROptions) M {
	return driveQRParse(driveQRRequest(c, raw, o), "")
}
