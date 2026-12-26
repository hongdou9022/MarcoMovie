package main

import (
	"encoding/base64"
	"encoding/json"
	"net/url"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"
)

const driveAliQR = "https://passport.aliyundrive.com/newlogin/qrcode"
const drive115QR = "https://qrcodeapi.115.com"
const drive123QR = "https://login.123pan.com/api/user/qr-code"

func drive115Data(r M) M {
	if r["state"] != true && r["state"] != float64(1) && r["state"] != "1" {
		panic("qr_response")
	}
	return driveQRFields(r["data"])
}
func drive123Headers(uuid string) map[string]string {
	if !regexp.MustCompile(`^[a-f0-9-]{36}$`).MatchString(uuid) {
		panic("qr_response")
	}
	return map[string]string{"loginuuid": uuid, "app-version": "3", "platform": "web", "Referer": "https://www.123pan.com/"}
}
func drivePanStart(c *C, drive string) driveQRStart {
	switch drive {
	case "ali":
		r := driveQRReply(c, driveAliQR+"/generate.do?appName=aliyun_drive&fromSite=52&appEntrance=web&_csrf_token=&isMobile=false&lang=zh_CN&returnUrl=&hsbegin="+stringify(now()), driveQROptions{Timeout: 12 * time.Second})
		d := driveQRFields(driveQRFields(r["content"])["data"])
		return driveQRStart{QR: driveQROfficial(d["codeContent"], "passport.aliyundrive.com", "auth.aliyundrive.com", "www.aliyundrive.com", "aliyundrive.com", "passport.alipan.com", "auth.alipan.com", "www.alipan.com", "alipan.com"), State: driveQRState{Token: driveQRToken(d["ck"]), Extra: driveQRDigits(d["t"])}}
	case "115":
		d := drive115Data(driveQRReply(c, drive115QR+"/api/1.0/web/1.0/token/", driveQROptions{Timeout: 12 * time.Second}))
		return driveQRStart{QR: driveQROfficial(d["qrcode"], "115.com", "qrcodeapi.115.com"), State: driveQRState{Token: driveQRToken(d["uid"]), Extra: stringify(M{"time": driveQRDigits(d["time"]), "sign": driveQRToken(d["sign"])})}}
	case "123":
		uuid := id()
		r := driveQRReply(c, drive123QR+"/generate", driveQROptions{Headers: drive123Headers(uuid), Timeout: 12 * time.Second})
		if driveQRDigits(r["code"]) != "0" {
			panic("qr_response")
		}
		d := driveQRFields(r["data"])
		base := driveQROfficial(d["url"], "yun.123pan.cn")
		if strings.ContainsAny(base, "?#") {
			panic("qr_response")
		}
		t := driveQRToken(d["uniID"])
		return driveQRStart{QR: base + "?env=production&uniID=" + url.QueryEscape(t) + "&source=123pan&type=login", State: driveQRState{Token: t, Extra: uuid}}
	}
	panic("qr_response")
}
func driveAliRefresh(v any) string {
	s := driveQRText(v, 131072)
	s = strings.NewReplacer("-", "+", "_", "/").Replace(s)
	s = strings.TrimRight(s, "=")
	raw, e := base64.RawStdEncoding.DecodeString(s)
	if e != nil {
		panic("qr_response")
	}
	if !utf8.Valid(raw) { // Match the legacy GBK fallback without treating a trail byte as JSON escaping.
		decoded := []byte{}
		for i := 0; i < len(raw); i++ {
			b := raw[i]
			if b >= 0x81 && b <= 0xfe && i+1 < len(raw) && ((raw[i+1] >= 0x40 && raw[i+1] <= 0x7e) || (raw[i+1] >= 0x80 && raw[i+1] <= 0xfe)) {
				decoded = append(decoded, []byte("�")...)
				i++
			} else if b >= 0x80 {
				panic("qr_response")
			} else {
				decoded = append(decoded, b)
			}
		}
		raw = decoded
	}
	root := driveQRParse(string(raw), "")
	r := root
	if root["pds_login_result"] != nil {
		r = driveQRFields(root["pds_login_result"])
	}
	value := r["refreshToken"]
	if value == nil || value == "" {
		value = r["refresh_token"]
	}
	t := driveQRText(value, 1024)
	if len(t) < 16 || !driveToken.MatchString(t) || regexp.MustCompile(`(?i)^https?:`).MatchString(t) {
		panic("qr_response")
	}
	return t
}
func drivePanPoll(c *C, drive string, state driveQRState) driveQRPoll {
	t := driveQRToken(state.Token)
	extra := driveQRText(state.Extra, 4096)
	switch drive {
	case "ali":
		r := driveQRReply(c, driveAliQR+"/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3", driveQROptions{Form: url.Values{"ck": {t}, "t": {driveQRDigits(extra)}, "appName": {"aliyun_drive"}, "appEntrance": {"web"}, "fromSite": {"52"}, "isMobile": {"false"}, "lang": {"zh_CN"}}, Timeout: 12 * time.Second})
		content := driveQRFields(r["content"])
		if content["success"] == false {
			panic("qr_response")
		}
		d := driveQRFields(content["data"])
		if (d["qrCodeStatus"] == nil || d["qrCodeStatus"] == "") && content["success"] == true {
			return driveQRPoll{Status: "waiting"}
		}
		switch strings.ToUpper(driveQRText(d["qrCodeStatus"], 2048)) {
		case "NEW":
			return driveQRPoll{Status: "waiting"}
		case "SCANED", "SCANNED":
			return driveQRPoll{Status: "scanned"}
		case "CANCELED", "CANCELLED":
			return driveQRPoll{Status: "cancelled"}
		case "EXPIRED":
			return driveQRPoll{Status: "expired"}
		case "CONFIRMED":
			return driveQRPoll{Status: "confirmed", Credential: driveAliRefresh(d["bizExt"])}
		}
	case "115":
		var signed M
		if json.Unmarshal([]byte(extra), &signed) != nil {
			panic("qr_response")
		}
		q := url.Values{"uid": {t}, "time": {driveQRDigits(signed["time"])}, "sign": {driveQRToken(signed["sign"])}}
		var r M
		var timeout bool
		func() {
			defer func() {
				if x := recover(); x != nil {
					if x == "qr_timeout" {
						timeout = true
					} else {
						panic(x)
					}
				}
			}()
			r = driveQRReply(c, drive115QR+"/get/status/?"+q.Encode(), driveQROptions{Timeout: 35 * time.Second})
		}()
		if timeout {
			return driveQRPoll{Status: "waiting"}
		}
		event := drive115Data(r)
		if len(event) == 0 && driveQRDigits(r["code"]) == "0" {
			return driveQRPoll{Status: "waiting"}
		}
		switch driveQRCode(event["status"]) {
		case "0":
			return driveQRPoll{Status: "waiting"}
		case "1":
			return driveQRPoll{Status: "scanned"}
		case "-1":
			return driveQRPoll{Status: "expired"}
		case "-2":
			return driveQRPoll{Status: "cancelled"}
		case "2":
		default:
			panic("qr_response")
		}
		login := driveQRReply(c, drive115QR+"/app/1.0/web/1.0/login/qrcode/", driveQROptions{Form: url.Values{"account": {t}}, Timeout: 12 * time.Second})
		cookies := driveQRFields(drive115Data(login)["cookie"])
		names := []string{"UID", "CID", "SEID"}
		if cookies["KID"] != nil && cookies["KID"] != "" {
			names = append(names, "KID")
		}
		pairs := []string{}
		for _, name := range names {
			v := driveQRText(cookies[name], 4096)
			if !regexp.MustCompile(`^[\x21-\x7e]+$`).MatchString(v) || strings.ContainsAny(v, ";,\"\\") {
				panic("qr_response")
			}
			pairs = append(pairs, name+"="+v)
		}
		value := strings.Join(pairs, "; ")
		if len(value) > 8192 {
			panic("qr_response")
		}
		return driveQRPoll{Status: "confirmed", Credential: value}
	case "123":
		r := driveQRReply(c, drive123QR+"/result?uniID="+url.QueryEscape(t), driveQROptions{Headers: drive123Headers(extra), Timeout: 12 * time.Second})
		d := driveQRFields(r["data"])
		code := driveQRDigits(r["code"])
		if code != "0" && code != "200" {
			panic("qr_response")
		}
		status := "3"
		if code != "200" || d["loginStatus"] != nil {
			status = driveQRDigits(d["loginStatus"])
		}
		switch status {
		case "0":
			return driveQRPoll{Status: "waiting"}
		case "1":
			return driveQRPoll{Status: "scanned"}
		case "2":
			return driveQRPoll{Status: "cancelled"}
		case "4":
			return driveQRPoll{Status: "expired"}
		case "3":
			v := driveQRText(d["token"], 8192)
			if !regexp.MustCompile(`(?i)^(?:Bearer )?[A-Za-z0-9._~+/=%:-]{10,}$`).MatchString(v) || regexp.MustCompile(`(?i)^https?:`).MatchString(v) {
				panic("qr_response")
			}
			return driveQRPoll{Status: "confirmed", Credential: v}
		}
	}
	panic("qr_response")
}
func driveProviderStart(c *C, drive string) driveQRStart {
	switch drive {
	case "quark", "uc", "baidu":
		return driveCloudStart(c, drive)
	case "ali", "115", "123":
		return drivePanStart(c, drive)
	case "uc_tv":
		return driveUcTVStart(c)
	}
	panic("qr_response")
}
func driveProviderPoll(c *C, drive string, state driveQRState) driveQRPoll {
	switch drive {
	case "quark", "uc", "baidu":
		return driveCloudPoll(c, drive, state)
	case "ali", "115", "123":
		return drivePanPoll(c, drive, state)
	case "uc_tv":
		return driveUcTVPoll(c, state)
	}
	panic("qr_response")
}
