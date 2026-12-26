package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

type libRow struct {
	Kind    string `json:"kind"`
	Key     string `json:"key"`
	Media   string `json:"media"`
	Natural string `json:"natural"`
	Rev     int64  `json:"rev"`
	At      int64  `json:"at"`
	Deleted bool   `json:"deleted"`
	Body    M      `json:"body"`
	Writer  string `json:"writer"`
	Clear   int64  `json:"clear_rev"`
	Seen    int64  `json:"seen_seq"`
}

type libState struct {
	Ready                                                                                                            bool
	Version, Revision, MinRevision, Favorites, Pinned, History, Progress, HistoryClear, ProgressClear, IdentityBytes int64
}

var libUUID = regexp.MustCompile(`^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$`)
var libSlug = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)
var libLabelBad = regexp.MustCompile(`[\x00-\x1f\x7f\\/?#&=:@|]`)
var libSimpleBad = regexp.MustCompile(`[\x00-\x1f\x7f\\/?#&=@|]`)
var libIDValue = regexp.MustCompile(`^[A-Za-z0-9-]{1,40}$`)

func libMap(v any) M {
	if m, ok := v.(map[string]any); ok {
		return m
	}
	return nil
}
func libList(v any) []any       { a, _ := v.([]any); return a }
func libHas(m M, k string) bool { _, ok := m[k]; return ok }
func libStr(v any) string       { s, _ := v.(string); return s }
func libNum(v any) int64 {
	switch n := v.(type) {
	case float64:
		if n >= 0 && n <= 9007199254740991 && n == float64(int64(n)) {
			return int64(n)
		}
	case int:
		return int64(n)
	case int64:
		return n
	}
	return -1
}
func libInt(v any, lo, hi int64) bool { n := libNum(v); return n >= lo && n <= hi }
func libIn(v any, choices ...string) bool {
	s, ok := v.(string)
	if !ok {
		return false
	}
	for _, x := range choices {
		if s == x {
			return true
		}
	}
	return false
}
func libKeys(m M, required, optional []string) bool {
	if m == nil {
		return false
	}
	allowed := map[string]bool{}
	for _, k := range required {
		if !libHas(m, k) {
			return false
		}
		allowed[k] = true
	}
	for _, k := range optional {
		allowed[k] = true
	}
	for k := range m {
		if !allowed[k] {
			return false
		}
	}
	return true
}
func libFields(s string) []string {
	if s == "" {
		return nil
	}
	return strings.Fields(s)
}
func libJSON(v any) string {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	_ = e.Encode(v)
	return strings.TrimSuffix(b.String(), "\n")
}
func libTuple(values ...any) string { return libJSON(values) }
func libEqual(a, b any) bool        { return libJSON(a) == libJSON(b) }
func libSimple(v any, max int) bool {
	s, ok := v.(string)
	return ok && s != "" && strings.TrimSpace(s) == s && len(libJSON(s)) <= max && !libSimpleBad.MatchString(s)
}
func libLabel(v any, max int) bool {
	s, ok := v.(string)
	return ok && s != "" && strings.TrimSpace(s) == s && len(s) <= max && !libLabelBad.MatchString(s)
}
func libSlugOK(v any) bool { return libSlug.MatchString(libStr(v)) }
func libDate(v any) bool {
	s, ok := v.(string)
	if !ok || len(s) != 8 {
		return false
	}
	t, e := time.Parse("20060102", s)
	return e == nil && t.Format("20060102") == s
}
func libScope(s M) bool {
	switch libStr(s["kind"]) {
	case "whole":
		return libKeys(s, libFields("kind"), nil)
	case "season":
		return libKeys(s, libFields("kind season"), nil) && libInt(s["season"], 1, 999)
	case "absolute":
		return libKeys(s, libFields("kind from to"), nil) && libInt(s["from"], 1, 1000000) && libInt(s["to"], 1, 1000000) && libNum(s["from"]) <= libNum(s["to"])
	case "date":
		return libKeys(s, libFields("kind from to"), nil) && libDate(s["from"]) && libDate(s["to"]) && libStr(s["from"]) <= libStr(s["to"])
	}
	return false
}
func libScopeKey(s M) string {
	switch libStr(s["kind"]) {
	case "season":
		return "season:" + fmt.Sprint(libNum(s["season"]))
	case "absolute":
		return "absolute:" + fmt.Sprint(libNum(s["from"])) + ":" + fmt.Sprint(libNum(s["to"]))
	case "date":
		return "date:" + libStr(s["from"]) + ":" + libStr(s["to"])
	}
	return "whole"
}
func libWhole() M { return M{"kind": "whole"} }
func libIdentity() M {
	return M{"formatVersion": 1, "mode": "identity", "segments": []any{}, "exceptions": []any{}}
}
func libNatural(l, v, e string, s M) string {
	if s == nil || libStr(s["kind"]) == "whole" {
		return libTuple(l, v, e)
	}
	return libTuple(l, v, e, libScopeKey(s))
}
func libOverlap(a, b M) bool {
	if a == nil {
		a = libWhole()
	}
	if b == nil {
		b = libWhole()
	}
	ak, bk := libStr(a["kind"]), libStr(b["kind"])
	if ak == "whole" || bk == "whole" || ak != bk {
		return true
	}
	if ak == "season" {
		return libNum(a["season"]) == libNum(b["season"])
	}
	if ak == "date" {
		return libStr(a["from"]) <= libStr(b["to"]) && libStr(b["from"]) <= libStr(a["to"])
	}
	return libNum(a["from"]) <= libNum(b["to"]) && libNum(b["from"]) <= libNum(a["to"])
}
func libEvidence(v any) bool {
	a := libList(v)
	if len(a) < 1 || len(a) > 8 {
		return false
	}
	seen := map[string]bool{}
	for _, x := range a {
		s := libStr(x)
		if !libIn(x, "verified_catalog", "unique_episode", "same_cut", "manual", "typed_external_id", "confirmed_mapping", "episode_titles", "verified_credits", "same_timeline", "natural_completion", "observed_playback") || seen[s] {
			return false
		}
		seen[s] = true
	}
	return true
}
func libProfile(v any) bool {
	p := libMap(v)
	if !libKeys(p, nil, libFields("normalizedTitle aliases directors cast region episodeCount finished idProvenance editions")) || len(libJSON(p)) > 2048 {
		return false
	}
	for k, v := range p {
		if v == nil {
			continue
		}
		switch k {
		case "aliases", "directors", "cast":
			a, ok := v.([]any)
			max := 5
			if k == "directors" {
				max = 2
			}
			if !ok || len(a) > max {
				return false
			}
			seen := map[string]bool{}
			for _, x := range a {
				t := libJSON(x)
				if !libSimple(x, 200) || seen[t] {
					return false
				}
				seen[t] = true
			}
		case "editions":
			a, ok := v.([]any)
			if !ok || len(a) > 8 {
				return false
			}
			seen := map[string]bool{}
			for _, x := range a {
				e := libMap(x)
				s := libStr(e["editionId"])
				if !libKeys(e, libFields("editionId kind label"), nil) || !libSlugOK(s) || seen[s] || !libIn(e["kind"], "main", "cut", "part", "collection", "special", "theatrical", "extended", "director", "other") || !libSimple(e["label"], 96) {
					return false
				}
				seen[s] = true
			}
		case "idProvenance":
			m := libMap(v)
			if !libKeys(m, nil, libFields("douban tmdb imdb")) {
				return false
			}
			for _, x := range m {
				p := libMap(x)
				if !libKeys(p, libFields("type method"), nil) || !libIn(p["type"], "movie", "series") || !libIn(p["method"], "origin", "manual", "cross_verified") {
					return false
				}
			}
		case "episodeCount":
			if !libInt(v, 1, 100000) {
				return false
			}
		case "finished":
			if _, ok := v.(bool); !ok {
				return false
			}
		default:
			if !libSimple(v, 256) {
				return false
			}
		}
	}
	return true
}

var libSeasonEpisode = regexp.MustCompile(`^s(\d+)-e(\d+)$`)
var libLinearEpisode = regexp.MustCompile(`^(?:e|ep-)?(\d+)$`)
var libDateEpisode = regexp.MustCompile(`^d(\d{8})(?:-(?:a|b|full|extra|pure))?$`)

func libDigits(s string) int64 {
	n, e := strconv.ParseInt(s, 10, 64)
	if e != nil {
		return -1
	}
	return n
}
func libMapping(v any, s M) bool {
	m := libMap(v)
	if !libKeys(m, libFields("formatVersion mode segments exceptions"), nil) || libNum(m["formatVersion"]) != 1 || !libIn(m["mode"], "identity", "linear", "date", "range", "special", "explicit") {
		return false
	}
	seg, ok := m["segments"].([]any)
	if !ok || len(seg) > 8 {
		return false
	}
	exc, ok := m["exceptions"].([]any)
	if !ok || len(exc) > 16 {
		return false
	}
	mode := libStr(m["mode"])
	if (mode == "linear") != (len(seg) > 0) {
		return false
	}
	var prior []M
	for _, item := range seg {
		x := libMap(item)
		if !libKeys(x, libFields("from to season first"), nil) || !libInt(x["from"], 1, 1000000) || !libInt(x["to"], 1, 1000000) || !libInt(x["first"], 1, 1000000) || !libInt(x["season"], 1, 999) {
			return false
		}
		f, t, first, season := libNum(x["from"]), libNum(x["to"]), libNum(x["first"]), libNum(x["season"])
		if f > t || first+t-f > 1000000 {
			return false
		}
		switch libStr(s["kind"]) {
		case "absolute":
			if f < libNum(s["from"]) || t > libNum(s["to"]) {
				return false
			}
		case "season":
			if season != libNum(s["season"]) {
				return false
			}
		case "date":
			return false
		}
		for _, y := range prior {
			yf, yt, yfirst := libNum(y["from"]), libNum(y["to"]), libNum(y["first"])
			if yf <= t && f <= yt || libNum(y["season"]) == season && yfirst <= first+t-f && first <= yfirst+yt-yf {
				return false
			}
		}
		prior = append(prior, x)
	}
	sources, targets := map[string]bool{}, map[string]bool{}
	for _, item := range exc {
		x := libMap(item)
		from, to := libStr(x["from"]), libStr(x["to"])
		if !libKeys(x, libFields("from to"), nil) || !libSlugOK(from) || !libSlugOK(to) || sources[from] || targets[to] {
			return false
		}
		switch libStr(s["kind"]) {
		case "absolute":
			n := libDigits(from)
			if n < libNum(s["from"]) || n > libNum(s["to"]) {
				return false
			}
		case "date":
			if len(from) < 8 || !libDate(from[:8]) || from[:8] < libStr(s["from"]) || from[:8] > libStr(s["to"]) {
				return false
			}
		case "season":
			re := regexp.MustCompile(`(?i)^s0*` + fmt.Sprint(libNum(s["season"])) + `(?:[-._]|e)`)
			if !re.MatchString(from) {
				return false
			}
		}
		n := libDigits(from)
		m := regexp.MustCompile(`(?i)^s(\d+)-e(\d+)$`).FindStringSubmatch(to)
		for _, y := range prior {
			f, t, first := libNum(y["from"]), libNum(y["to"]), libNum(y["first"])
			if n >= f && n <= t || len(m) > 0 && libDigits(m[1]) == libNum(y["season"]) && libDigits(m[2]) >= first && libDigits(m[2]) <= first+t-f {
				return false
			}
		}
		sources[from] = true
		targets[to] = true
	}
	for k := range sources {
		if targets[k] {
			return false
		}
	}
	return true
}
func libOrigin(b M, episode string) (string, bool) {
	m, s := libMap(b["mapping"]), libMap(b["scope"])
	if m == nil {
		m = libIdentity()
	}
	if s == nil {
		s = libWhole()
	}
	for _, v := range libList(m["exceptions"]) {
		x := libMap(v)
		if x["to"] == episode {
			return libStr(x["from"]), true
		}
	}
	switch libStr(m["mode"]) {
	case "linear":
		a := libSeasonEpisode.FindStringSubmatch(episode)
		if len(a) == 0 {
			return "", false
		}
		for _, v := range libList(m["segments"]) {
			x := libMap(v)
			n, f, t := libDigits(a[2]), libNum(x["first"]), libNum(x["to"])-libNum(x["from"])
			if libDigits(a[1]) == libNum(x["season"]) && f <= n && n <= f+t {
				return fmt.Sprint(libNum(x["from"]) + n - f), true
			}
		}
		return "", false
	case "explicit":
		return "", false
	}
	switch libStr(s["kind"]) {
	case "season":
		a := regexp.MustCompile(`^s(\d+)(?:e|-e)(\d+)$`).FindStringSubmatch(episode)
		return episode, len(a) > 0 && libDigits(a[1]) == libNum(s["season"])
	case "date":
		a := libDateEpisode.FindStringSubmatch(episode)
		return episode, len(a) > 0 && libDate(a[1]) && a[1] >= libStr(s["from"]) && a[1] <= libStr(s["to"])
	case "absolute":
		a := libLinearEpisode.FindStringSubmatch(episode)
		return episode, len(a) > 0 && libDigits(a[1]) >= libNum(s["from"]) && libDigits(a[1]) <= libNum(s["to"])
	}
	return episode, true
}

var libSpecs = map[string]string{
	"media.upsert": "mediaId title year mediaType season externalIds", "media.merge": "mediaId targetMediaId targetRevision confirmed",
	"source.bind": "mediaId lineId vodId editionId matchType", "source.unbind": "mediaId sourceId", "favorite.add": "mediaId", "favorite.remove": "mediaId", "favorite.pin": "mediaId pinnedRank",
	"history.update": "mediaId editionId episodeId lineId", "history.hide": "mediaId", "history.remove": "mediaId clearProgress", "history.clear": "clearProgress",
	"progress.update": "mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq intent", "progress.complete": "mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq", "progress.restart": "mediaId editionId episodeId positionMs durationMs playSessionId sessionSeq", "progress.clear": "scope",
}
var libV2Specs = map[string]string{"source.map": "mediaId sourceId mediaRevision mapping ruleVersion evidence", "source.review": "mediaId sourceId action reasonCode", "source.split": "mediaId sourceId parts"}
var libV2Options = map[string]string{"media.upsert": "profile category", "source.bind": "scope mapping evidence ruleVersion mediaRevision", "history.update": "sourceId sourceRevision sourceOpIndex", "progress.update": "sourceId sourceRevision sourceOpIndex", "progress.restart": "sourceId sourceRevision sourceOpIndex", "progress.complete": "sourceId sourceRevision sourceOpIndex"}

func libValid(b M) {
	if !libKeys(b, libFields("schemaVersion cursor operations"), libFields("batchId deviceSeq page limit")) {
		fail(400, "invalid_request")
	}
	ver := libNum(b["schemaVersion"])
	if ver != 1 && ver != 2 {
		fail(400, "unsupported_schema")
	}
	ops, ok := b["operations"].([]any)
	if !libInt(b["cursor"], 0, 9007199254740991) || !ok || len(ops) > 8 || libHas(b, "limit") && !libInt(b["limit"], 1, 100) {
		fail(400, "invalid_request")
	}
	if len(ops) > 0 {
		if !libUUID.MatchString(libStr(b["batchId"])) || !libInt(b["deviceSeq"], 1, 9007199254740991) || libHas(b, "page") {
			fail(400, "invalid_request")
		}
	} else if libHas(b, "batchId") || libHas(b, "deviceSeq") {
		fail(400, "invalid_request")
	} else if libHas(b, "page") {
		if _, ok := b["page"].(string); !ok {
			fail(400, "invalid_request")
		}
	}
	targets := map[string]bool{}
	cursor := libNum(b["cursor"])
	for i, item := range ops {
		o := libMap(item)
		bad := func() { fail(400, "invalid_operation", M{"opIndex": i}) }
		typ := libStr(o["type"])
		spec, ok := libSpecs[typ]
		if !ok && ver == 2 {
			spec, ok = libV2Specs[typ]
		}
		if !ok {
			bad()
		}
		req := append(libFields("type baseRevision"), libFields(spec)...)
		if typ == "progress.clear" {
			if !libIn(o["scope"], "episode", "media", "all") {
				bad()
			}
			if o["scope"] != "all" {
				req = append(req, "mediaId")
			}
			if o["scope"] == "episode" {
				req = append(req, "editionId", "episodeId")
			}
		}
		opt := libFields("observedRevision")
		if ver == 2 {
			opt = append(opt, libFields(libV2Options[typ])...)
		}
		if !libKeys(o, req, opt) || !libInt(o["baseRevision"], 0, 9007199254740991) {
			bad()
		}
		obs := cursor
		if libHas(o, "observedRevision") {
			if !libInt(o["observedRevision"], libNum(o["baseRevision"]), cursor) {
				bad()
			}
			obs = libNum(o["observedRevision"])
		} else if libNum(o["baseRevision"]) > cursor {
			bad()
		}
		for _, k := range libFields("mediaId targetMediaId playSessionId sourceId") {
			if libHas(o, k) && !libUUID.MatchString(libStr(o[k])) {
				bad()
			}
		}
		if typ == "media.upsert" {
			title := libStr(o["title"])
			if !libIn(o["mediaType"], "movie", "series", "variety", "other") || strings.TrimSpace(title) == "" || utf8.RuneCountInString(strings.TrimSpace(title)) > 160 || regexp.MustCompile(`[\x00-\x1f\x7f]`).MatchString(title) || o["year"] != nil && !libInt(o["year"], 1800, 2200) || o["season"] != nil && !libInt(o["season"], 0, 999) {
				bad()
			}
			ids := libMap(o["externalIds"])
			if !libKeys(ids, nil, libFields("imdb tmdb douban")) {
				bad()
			}
			for _, v := range ids {
				if !libIDValue.MatchString(libStr(v)) {
					bad()
				}
			}
		}
		if libHas(o, "confirmed") && (o["confirmed"] != true || o["mediaId"] == o["targetMediaId"] || !libInt(o["targetRevision"], 0, obs)) {
			bad()
		}
		for _, k := range libFields("editionId episodeId") {
			if libHas(o, k) && !libSlugOK(o[k]) {
				bad()
			}
		}
		if libHas(o, "lineId") && !(o["lineId"] == nil && typ == "history.update") && !libLabel(o["lineId"], 128) || libHas(o, "vodId") && !libLabel(o["vodId"], 256) {
			bad()
		}
		if libHas(o, "matchType") && !libIn(o["matchType"], "confirmed", "verified") || libHas(o, "pinnedRank") && o["pinnedRank"] != nil && !libInt(o["pinnedRank"], 1, 10) {
			bad()
		}
		if libHas(o, "clearProgress") {
			if _, ok := o["clearProgress"].(bool); !ok {
				bad()
			}
		}
		if libHas(o, "sessionSeq") && (!libInt(o["sessionSeq"], 1, 9007199254740991) || !libInt(o["positionMs"], 0, 604800000) || o["durationMs"] != nil && (!libInt(o["durationMs"], 1, 604800000) || libNum(o["positionMs"]) > libNum(o["durationMs"]))) {
			bad()
		}
		if libHas(o, "intent") && !libIn(o["intent"], "seek", "tick", "takeover") {
			bad()
		}
		if (libIn(typ, "media.merge", "history.clear", "progress.clear") || typ == "history.remove" && o["clearProgress"] == true) && len(ops) != 1 {
			bad()
		}
		if ver == 2 {
			if typ == "media.merge" || libHas(o, "profile") && !libProfile(o["profile"]) || libHas(o, "category") && !libIn(o["category"], "movie", "series", "anime", "short", "variety", "other", "documentary") || libHas(o, "mediaRevision") && !libInt(o["mediaRevision"], 0, cursor) || libHas(o, "ruleVersion") && !libInt(o["ruleVersion"], 1, 65535) {
				bad()
			}
			if typ == "source.review" && (!libIn(o["action"], "confirm", "dispute") || !libIn(o["reasonCode"], "manual_confirm", "wrong_binding", "id_conflict", "scope_conflict", "mapping_conflict", "cut_conflict", "reused_id")) {
				bad()
			}
			if typ == "source.bind" {
				s := libMap(o["scope"])
				if !libHas(o, "mediaRevision") || !libHas(o, "ruleVersion") || !libScope(s) || !libMapping(o["mapping"], s) || !libEvidence(o["evidence"]) {
					bad()
				}
				if o["matchType"] == "verified" {
					good := false
					for _, x := range libList(o["evidence"]) {
						if libIn(x, "typed_external_id", "verified_catalog", "verified_credits", "confirmed_mapping", "episode_titles", "manual") {
							good = true
						}
					}
					if !good {
						bad()
					}
				}
			}
			if typ == "source.map" && (libMap(o["mapping"]) == nil || !libEvidence(o["evidence"])) {
				bad()
			}
			if typ == "source.split" {
				parts, ok := o["parts"].([]any)
				if len(ops) != 1 || !ok || len(parts) < 1 || len(parts) > 5 {
					bad()
				}
				for _, v := range parts {
					p := libMap(v)
					s := libMap(p["scope"])
					if !libKeys(p, libFields("mediaId mediaRevision scope mapping matchType evidence"), nil) || !libUUID.MatchString(libStr(p["mediaId"])) || !libInt(p["mediaRevision"], 0, cursor) || !libScope(s) || !libMapping(p["mapping"], s) || !libIn(p["matchType"], "confirmed", "verified") || !libEvidence(p["evidence"]) {
						bad()
					}
				}
			}
			if libHas(o, "sourceOpIndex") {
				n := libNum(o["sourceOpIndex"])
				if libHas(o, "sourceId") || libHas(o, "sourceRevision") || n < 0 || n >= int64(i) || libMap(ops[n])["type"] != "source.bind" {
					bad()
				}
			} else if strings.Contains(" "+libV2Options[typ]+" ", " sourceId ") {
				if libHas(o, "sourceId") != libHas(o, "sourceRevision") || libHas(o, "sourceId") && !libInt(o["sourceRevision"], 1, cursor) {
					bad()
				}
			}
		}
		group := strings.Split(typ, ".")[0]
		target := libTuple(group, libStr(o["mediaId"]), "")
		if group == "source" {
			n := libStr(o["sourceId"])
			if n == "" {
				n = libNatural(libStr(o["lineId"]), libStr(o["vodId"]), libStr(o["editionId"]), libMap(o["scope"]))
			}
			target = libTuple(group, libStr(o["mediaId"]), n)
		}
		if group == "progress" {
			target = libTuple(group, libStr(o["mediaId"]), libTuple(libStr(o["editionId"]), libStr(o["episodeId"])))
		}
		if targets[target] {
			bad()
		}
		targets[target] = true
	}
}
