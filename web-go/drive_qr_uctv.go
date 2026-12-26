package main

import (
	"bytes"
	"crypto/md5"
	"encoding/base64"
	"encoding/hex"
	"image/png"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var ucTVDeviceID = regexp.MustCompile("^[a-f0-9]{32}$")

func ucTVValue(v any) string {
	s := str(v)
	if len(s) == 0 || len(s) > 4096 || !driveToken.MatchString(s) || strings.HasPrefix(strings.ToLower(s), "http:") || strings.HasPrefix(strings.ToLower(s), "https:") {
		panic("qr_response")
	}
	return s
}

// The legacy TV protocol uses MD5 only for the per-request identifier.
// No CloudTV device identifier or personal UC cookie participates in this grant.
func ucTVParams(device, tm string) map[string]string {
	if !ucTVDeviceID.MatchString(device) {
		panic("qr_response")
	}
	req := md5.Sum([]byte(device + tm))
	return map[string]string{
		"req_id": hex.EncodeToString(req[:]), "device_id": device, "app_ver": "1.7.2.2", "platform": "tv",
		"device_brand": "Xiaomi", "device_name": "M2004J7AC", "device_model": "M2004J7AC", "build_device": "M2004J7AC",
		"build_product": "M2004J7AC", "device_gpu": "Adreno (TM) 550", "activity_rect": "{}", "channel": "UCTVOFFICIALWEB",
	}
}

func ucTVQuery(c *C, device, path string, q url.Values) M {
	client, sign := c.Env["UC_TV_CLIENT_ID"], c.Env["UC_TV_SIGN_KEY"]
	if client == "" || sign == "" {
		panic("qr_unconfigured")
	}
	tm := strconv.FormatInt(now(), 10)
	for k, v := range ucTVParams(device, tm) {
		q.Set(k, v)
	}
	q.Set("scope", "netdisk")
	q.Set("access_token", "")
	q.Set("client_id", client)
	endpoint := "https://open-api-drive.uc.cn" + path + "?" + q.Encode()
	o := driveQROptions{Timeout: 12 * time.Second, Pending: path == "/oauth/code", Headers: map[string]string{
		"Accept":     "application/json, text/plain, */*",
		"User-Agent": "Mozilla/5.0 (Linux; U; Android 13; zh-cn; M2004J7AC Build/UKQ1.231108.001) AppleWebKit/533.1 (KHTML, like Gecko) Mobile Safari/533.1",
		"X-Pan-Tm":   tm, "X-Pan-Client-Id": client, "X-Pan-Token": digest("GET&" + path + "&" + tm + "&" + sign),
	}}
	// Only the status read may retry once after a transient transport failure.
	if o.Pending {
		var reply M
		func() {
			defer func() {
				if v := recover(); v != nil && v != "qr_transient" {
					panic(v)
				}
			}()
			reply = driveQRReply(c, endpoint, o)
		}()
		if reply != nil {
			return reply
		}
	}
	return driveQRReply(c, endpoint, o)
}

func ucTVPNG(v any) string {
	const prefix = "data:image/png;base64,"
	raw := strings.TrimSpace(str(v))
	if len(raw) >= len(prefix) && strings.EqualFold(raw[:len(prefix)], prefix) {
		raw = raw[len(prefix):]
	}
	if len(raw) > 349970 {
		panic("qr_response")
	}
	data, err := base64.StdEncoding.DecodeString(raw)
	if err != nil || !bytes.HasSuffix(data, []byte("IEND\xae\x42\x60\x82")) {
		panic("qr_response")
	}
	cfg, err := png.DecodeConfig(bytes.NewReader(data))
	if err != nil || cfg.Width != cfg.Height || cfg.Width < 96 || cfg.Width > 1024 {
		panic("qr_response")
	}
	return prefix + base64.StdEncoding.EncodeToString(data)
}

func driveUcTVStart(c *C) driveQRStart {
	device := token()[:32]
	r := ucTVQuery(c, device, "/oauth/authorize", url.Values{"auth_type": {"code"}, "qrcode": {"1"}, "qr_width": {"460"}, "qr_height": {"460"}})
	if driveQRCode(r["status"]) != "0" {
		panic("qr_response")
	}
	return driveQRStart{State: driveQRState{Token: ucTVValue(r["query_token"]), Extra: device}, Image: ucTVPNG(r["qr_data"])}
}

func driveUcTVPoll(c *C, state driveQRState) driveQRPoll {
	r := ucTVQuery(c, state.Extra, "/oauth/code", url.Values{"query_token": {ucTVValue(state.Token)}})
	errno := "0"
	if r["errno"] != nil {
		errno = driveQRCode(r["errno"])
	}
	message := strings.ToLower(str(r["error_info"]))
	switch {
	case regexp.MustCompile("取消|拒绝|cancel|denied").MatchString(message):
		return driveQRPoll{Status: "cancelled"}
	case errno == "11002" || errno == "11004" || regexp.MustCompile("过期|失效|expired").MatchString(message):
		return driveQRPoll{Status: "expired"}
	case errno == "11003" || regexp.MustCompile("未确认|未扫|等待|wait").MatchString(message):
		return driveQRPoll{Status: "waiting"}
	case driveQRCode(r["status"]) != "0" || errno != "0":
		panic("qr_response")
	}
	code := r["code"]
	if code == nil || code == "" {
		data, _ := r["data"].(M)
		code = data["code"]
	}
	if code == nil || code == "" {
		return driveQRPoll{Status: "waiting"}
	}
	return driveQRPoll{Status: "confirmed", UcTV: &driveQRGrant{DeviceID: state.Extra, Code: ucTVValue(code)}}
}

func driveUcTVExchange(c *C, g driveQRGrant) string {
	payload := ucTVParams(g.DeviceID, strconv.FormatInt(now(), 10))
	payload["code"] = ucTVValue(g.Code)
	r := driveQRReply(c, "https://api.extscreen.com/ucdrive/token", driveQROptions{
		Timeout: 12 * time.Second, JSON: stringify(payload), Headers: map[string]string{"Accept": "application/json", "User-Agent": "okhttp/4.12.0"},
	})
	d := driveQRFields(r["data"])
	if driveQRCode(r["code"]) != "200" || (d["status"] != nil && driveQRCode(d["status"]) != "0") || (d["errno"] != nil && driveQRCode(d["errno"]) != "0") {
		panic("qr_response")
	}
	field := func(key, alias string) any {
		if d[key] != nil {
			return d[key]
		}
		return d[alias]
	}
	refresh := ucTVValue(field("refresh_token", "refreshToken"))
	access := field("access_token", "accessToken")
	if refresh == g.Code || access == g.Code {
		panic("qr_response")
	}
	number := func(v any) float64 {
		if v == nil {
			return 0
		}
		n, e := strconv.ParseFloat(driveQRCode(v), 64)
		if e != nil {
			panic("qr_response")
		}
		return n
	}
	var expiry float64
	if secs := number(field("expires_in", "expiresIn")); secs > 0 {
		expiry = float64(now()) + secs*1000
	} else {
		expiry = number(field("expires_at_ms", "expiresAtMs"))
	}
	if expiry < 0 || expiry > 9007199254740991 || float64(int64(expiry)) != expiry {
		panic("qr_response")
	}
	bundle := M{"refresh_token": refresh, "device_id": g.DeviceID, "expires_at": int64(expiry)}
	if access != nil && access != "" {
		bundle["access_token"] = ucTVValue(access)
	}
	return stringify(bundle)
}
