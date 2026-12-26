package main

import (
	"net/url"
	"strconv"
	"strings"
	"time"
)

type driveCAS struct{ Login, Pan, Client, Scan, Style, Member string }

var driveCASProviders = map[string]driveCAS{
	"quark": {"https://uop.quark.cn", "https://pan.quark.cn", "532", "https://su.quark.cn/4_eMHBJ", "&ssb=weblogin&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400", "https://drive-pc.quark.cn/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true"},
	"uc":    {"https://api.open.uc.cn", "https://drive.uc.cn", "381", "https://su.uc.cn/1_n0ZCv", "&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix", "https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc"},
}

func driveQRHeaders(pan string) map[string]string {
	return map[string]string{"User-Agent": driveQRUA, "Referer": pan + "/"}
}
func driveQRCASHeaders(p driveCAS) map[string]string {
	h := driveQRHeaders(p.Pan)
	h["Origin"] = p.Pan
	return h
}
func driveQRMembers(result M) M { return driveQRFields(driveQRFields(result["data"])["members"]) }
func driveQRConfirmed(cookies map[string]string, names ...string) driveQRPoll {
	parts := []string{}
	for _, name := range names {
		if cookies[name] != "" {
			parts = append(parts, name+"="+driveQRToken(cookies[name]))
		}
	}
	v := strings.Join(parts, "; ")
	if len(v) < 10 || len(v) > 8192 {
		panic("qr_response")
	}
	return driveQRPoll{Status: "confirmed", Credential: v}
}
func driveCloudStart(c *C, drive string) driveQRStart {
	if p, ok := driveCASProviders[drive]; ok {
		r := driveQRReply(c, p.Login+"/cas/ajax/getTokenForQrcodeLogin?client_id="+p.Client+"&v=1.2&request_id="+stringify(now()), driveQROptions{Headers: driveQRCASHeaders(p)})
		if driveQRCode(r["status"]) != "2000000" {
			panic("qr_response")
		}
		t := driveQRToken(driveQRMembers(r)["token"])
		return driveQRStart{QR: p.Scan + "?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token=" + url.QueryEscape(t) + "&client_id=" + p.Client + p.Style, State: driveQRState{Token: t, Extra: drive}}
	}
	at := now()
	gid := strings.ToUpper(id())
	cb := "tangram_guid_" + stringify(at)
	cookies := map[string]string{}
	raw := "https://passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid=" + gid + "&callback=" + cb + "&apiver=v3&tt=" + stringify(at) + "&tpl=netdisk&logPage=traceId:pc_loginv5_" + stringify(at) + ",logPage:loginv5&_=" + stringify(at)
	r := driveQRParse(driveQRRequest(c, raw, driveQROptions{Headers: driveQRHeaders("https://pan.baidu.com"), Cookies: cookies}), cb)
	sign := driveQRToken(r["sign"])
	seconds := at / 1000
	if r["time"] != nil {
		var err error
		seconds, err = strconv.ParseInt(driveQRDigits(r["time"]), 10, 64)
		check(err)
	}
	if seconds <= 0 || seconds > 9007199254740991 {
		panic("qr_response")
	}
	return driveQRStart{QR: "https://wappass.baidu.com/wp/?qrlogin&t=" + stringify(seconds) + "&error=0&sign=" + url.QueryEscape(sign) + "&cmd=login&lp=pc&adapter=3&qrloginfrom=pc", State: driveQRState{Token: sign, Extra: gid, Cookies: cookies}}
}
func driveCloudPoll(c *C, drive string, state driveQRState) driveQRPoll {
	if p, ok := driveCASProviders[drive]; ok {
		if state.Extra != drive {
			panic("qr_response")
		}
		r := driveQRReply(c, p.Login+"/cas/ajax/getServiceTicketByQrcodeToken?client_id="+p.Client+"&v=1.2&token="+url.QueryEscape(driveQRToken(state.Token))+"&request_id="+stringify(now()), driveQROptions{Headers: driveQRCASHeaders(p)})
		switch driveQRCode(r["status"]) {
		case "50004001":
			return driveQRPoll{Status: "waiting"}
		case "50004002":
			return driveQRPoll{Status: "expired"}
		case "2000000":
		default:
			panic("qr_response")
		}
		ticket := driveQRMembers(r)["service_ticket"]
		if ticket == nil || ticket == "" {
			return driveQRPoll{Status: "waiting"}
		}
		st := driveQRToken(ticket)
		cookies := map[string]string{}
		o := driveQROptions{Headers: driveQRHeaders(p.Pan), Cookies: cookies}
		if drive == "quark" {
			driveQRRequest(c, p.Pan+"/account/info?st="+url.QueryEscape(st)+"&lw=scan", o)
		}
		if cookies["__pus"] == "" && cookies["__puus"] == "" {
			product := "ucpro"
			if drive == "uc" {
				product = "UCBrowser"
			}
			info := driveQRReply(c, p.Pan+"/account/mobileinfo?pr="+product+"&fr=h5&st="+url.QueryEscape(st), o)
			if info["data"] != nil {
				if v := driveQRFields(info["data"])["__pus"]; v != nil {
					cookies["__pus"] = driveQRToken(v)
				}
			}
		}
		if cookies["__pus"] == "" && cookies["__puus"] == "" {
			panic("qr_response")
		}
		h := driveQRCASHeaders(p)
		h["Accept"] = "application/json"
		account := driveQRReply(c, p.Member, driveQROptions{Headers: h, Cookies: cookies})
		if (account["code"] != nil && driveQRCode(account["code"]) != "0") || (account["status"] != nil && driveQRCode(account["status"]) != "200") || cookies["__pus"] == st || cookies["__puus"] == st {
			panic("qr_response")
		}
		if drive == "uc" {
			return driveQRConfirmed(cookies, "__pus", "__puus", "__pugs", "uid")
		}
		return driveQRConfirmed(cookies, "__pus", "__puus")
	}
	if len(state.Extra) != 36 || state.Extra != strings.ToUpper(state.Extra) {
		panic("qr_response")
	}
	at := now()
	cb := "tangram_guid_" + stringify(at)
	cookies := map[string]string{}
	for k, v := range state.Cookies {
		cookies[k] = v
	}
	o := driveQROptions{Headers: driveQRHeaders("https://pan.baidu.com"), Cookies: cookies, Timeout: 8 * time.Second}
	raw := "https://passport.baidu.com/channel/unicast?channel_id=" + url.QueryEscape(driveQRToken(state.Token)) + "&gid=" + state.Extra + "&tpl=netdisk&_sdkFrom=1&callback=" + cb + "&apiver=v3&tt=" + stringify(at) + "&_=" + stringify(at)
	var body string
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
		body = driveQRRequest(c, raw, o)
	}()
	if timeout {
		return driveQRPoll{Status: "waiting"}
	}
	r := driveQRParse(body, cb)
	if driveQRCode(r["errno"]) == "1" {
		return driveQRPoll{Status: "waiting"}
	}
	if driveQRCode(r["errno"]) != "0" {
		panic("qr_response")
	}
	if r["channel_v"] == nil || r["channel_v"] == "" {
		return driveQRPoll{Status: "waiting"}
	}
	var channel M
	if s, ok := r["channel_v"].(string); ok {
		channel = driveQRParse(s, "")
	} else {
		channel = driveQRFields(r["channel_v"])
	}
	switch driveQRCode(channel["status"]) {
	case "1":
		return driveQRPoll{Status: "scanned"}
	case "2":
		return driveQRPoll{Status: "expired"}
	case "0":
	default:
		panic("qr_response")
	}
	if channel["v"] == nil || channel["v"] == "" {
		return driveQRPoll{Status: "waiting"}
	}
	ticket := driveQRToken(channel["v"])
	for _, k := range []string{"BDUSS", "STOKEN", "PTOKEN"} {
		delete(cookies, k)
	}
	at = now()
	exchange := driveQRReply(c, "https://passport.baidu.com/v3/login/main/qrbdusslogin?v="+stringify(at)+"&bduss="+url.QueryEscape(ticket)+"&u="+url.QueryEscape("https://pan.baidu.com/disk/home")+"&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3&tt="+stringify(at), o)
	if exchange["errno"] != nil && driveQRCode(exchange["errno"]) != "0" {
		panic("qr_response")
	}
	if exchange["data"] != nil {
		if session := driveQRFields(exchange["data"])["session"]; session != nil {
			for _, k := range []string{"bduss", "stoken", "ptoken"} {
				if v := driveQRFields(session)[k]; v != nil && v != "" {
					cookies[strings.ToUpper(k)] = driveQRToken(v)
				}
			}
		}
	}
	if len(cookies["BDUSS"]) < 12 || cookies["BDUSS"] == ticket {
		panic("qr_response")
	}
	verify := driveQRReply(c, "https://pan.baidu.com/rest/2.0/membership/user/info?method=query&clienttype=0&app_id=250528&web=1", o)
	if driveQRCode(verify["errno"]) != "0" || len(cookies["BDUSS"]) < 12 || cookies["BDUSS"] == ticket {
		panic("qr_response")
	}
	return driveQRConfirmed(cookies, "BDUSS", "STOKEN", "PTOKEN")
}
