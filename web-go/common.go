package main

import (
	"bytes"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/google/uuid"
)

type M = map[string]any
type Server struct {
	DB              *sql.DB
	Env             map[string]string
	FeedTransport   http.RoundTripper
	DriveTransport  http.RoundTripper
	UpdateTransport http.RoundTripper
}
type C struct {
	*Server
	W                 http.ResponseWriter
	R                 *http.Request
	Actor             M
	Origin, RequestID string
}

type fault struct {
	status  int
	code    string
	details M
}

func fail(status int, code string, details ...M) {
	f := fault{status: status, code: code}
	if len(details) > 0 {
		f.details = details[0]
	}
	panic(f)
}
func check(err error) {
	if err != nil {
		panic(err)
	}
}
func id() string { return uuid.NewString() }
func now() int64 { return time.Now().UnixMilli() }
func token() string {
	var b [32]byte
	_, err := rand.Read(b[:])
	check(err)
	return hex.EncodeToString(b[:])
}
func digest(s string) string { v := sha256.Sum256([]byte(s)); return hex.EncodeToString(v[:]) }
func constant(a, b string) bool {
	x, y := sha256.Sum256([]byte(a)), sha256.Sum256([]byte(b))
	return subtle.ConstantTimeCompare(x[:], y[:]) == 1
}
func str(v any) string { s, _ := v.(string); return s }
func num(v any) int64 {
	switch n := v.(type) {
	case int:
		return int64(n)
	case int64:
		return n
	case float64:
		return int64(n)
	}
	return 0
}
func flag(v any) int {
	b, ok := v.(bool)
	if !ok {
		fail(400, "invalid")
	}
	if b {
		return 1
	}
	return 0
}
func revision(v any) int64 {
	n, ok := v.(float64)
	if !ok || n < 0 || n > 9007199254740991 || math.Trunc(n) != n {
		fail(400, "invalid")
	}
	return int64(n)
}
func jsLength(s string) int {
	n := 0
	for _, r := range s {
		n++
		if r > 0xffff {
			n++
		}
	}
	return n
}
func textField(v any, max ...int) string {
	limit := 128
	if len(max) > 0 {
		limit = max[0]
	}
	s := str(v)
	if strings.TrimSpace(s) == "" || jsLength(s) > limit {
		fail(400, "invalid")
	}
	return strings.TrimSpace(s)
}
func stringify(v any) string {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	check(enc.Encode(v))
	return strings.TrimSuffix(buf.String(), "\n")
}
func parse(s string) any { var v any; check(json.Unmarshal([]byte(s), &v)); return v }
func (c *C) body(limit ...int) M {
	if !strings.HasPrefix(c.R.Header.Get("Content-Type"), "application/json") {
		fail(415, "invalid_content_type")
	}
	n := 262144
	if len(limit) > 0 {
		n = limit[0]
	}
	b, err := io.ReadAll(io.LimitReader(c.R.Body, int64(n)+1))
	if len(b) > n {
		fail(413, "body_too_large")
	}
	var m M
	if err != nil || !utf8.Valid(b) || json.Unmarshal(bytes.TrimPrefix(b, []byte("\xef\xbb\xbf")), &m) != nil || m == nil {
		fail(400, "invalid_json")
	}
	return m
}
func (c *C) admin() {
	if c.Actor["role"] != "admin" {
		fail(403, "forbidden")
	}
}
func (c *C) reply(status int, v any) {
	data := stringify(v)
	c.W.Header().Set("Content-Type", "application/json; charset=utf-8")
	c.W.WriteHeader(status)
	io.WriteString(c.W, data)
}
func (c *C) recoverError() {
	x := recover()
	if x == nil {
		return
	}
	f, ok := x.(fault)
	if !ok {
		msg := fmt.Sprint(x)
		f.status = 409
		switch {
		case strings.Contains(msg, "cloudtv_mode_guard"), strings.Contains(msg, "UNIQUE constraint"):
			f.code = "conflict"
		case strings.Contains(msg, "cloudtv_catalog_guard"):
			f.code = "catalog_changed"
		case strings.Contains(msg, "last_admin"):
			f.code = "last_admin"
		default:
			f.status = 500
			f.code = "internal"
			// Never log arbitrary SQL values, request paths with link tokens, or upstream URLs.
			log.Printf("request %s (%s) failed: %T", c.RequestID, c.R.Pattern, x)
		}
	}
	body := M{"error": f.code, "requestId": c.RequestID}
	for k, v := range f.details {
		body[k] = v
	}
	c.reply(f.status, body)
}

func (s *Server) handle(m *http.ServeMux, pattern string, fn func(*C) any) {
	m.HandleFunc(pattern, func(w http.ResponseWriter, r *http.Request) {
		origin := s.Env["PUBLIC_ORIGIN"]
		if origin == "" {
			scheme := "http"
			if r.TLS != nil {
				scheme = "https"
			}
			origin = scheme + "://" + r.Host
		}
		c := &C{Server: s, W: w, R: r, Origin: origin, RequestID: w.Header().Get("X-Request-Id")}
		defer c.recoverError()
		switch pattern {
		case "GET /api/v2/bootstrap/status", "POST /api/v2/bootstrap", "POST /api/v2/auth/login", "POST /api/v2/auth/refresh", "POST /api/v2/auth/tv/start", "POST /api/v2/auth/tv/exchange", "GET /s/{token}/tvbox.json", "GET /health", "/":
		default:
			c.Actor = session(c)
		}
		if result := fn(c); result != nil {
			c.reply(200, result)
		}
	})
}

func (s *Server) handler() http.Handler {
	m := http.NewServeMux()
	s.handle(m, "GET /health", func(c *C) any {
		check(c.DB.PingContext(c.R.Context()))
		return M{"service": "cloudtv", "contract": "2.0.0"}
	})
	s.accountRoutes(m)
	s.updateRoutes(m)
	s.libraryRoutes(m)
	s.feedRoutes(m)
	s.subscriptionRoutes(m)
	assets := s.Env["ADMIN_DIR"]
	if assets == "" {
		assets = "../web/dist/admin"
	}
	static := http.FileServer(http.Dir(assets))
	m.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) { http.ServeFile(w, r, assets+"/index.html") })
	m.HandleFunc("GET /assets/", func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/") {
			http.NotFound(w, r)
			return
		}
		static.ServeHTTP(w, r)
	})
	s.handle(m, "/", func(c *C) any { fail(404, "not_found"); return nil })
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "private, no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("X-Request-Id", id())
		m.ServeHTTP(w, r)
	})
}

type DBTX interface {
	Exec(string, ...any) (sql.Result, error)
	Query(string, ...any) (*sql.Rows, error)
	QueryRow(string, ...any) *sql.Row
}

func rows(db DBTX, q string, args ...any) []M {
	r, err := db.Query(q, args...)
	check(err)
	defer r.Close()
	names, err := r.Columns()
	check(err)
	values := make([]any, len(names))
	argsOut := make([]any, len(names))
	for i := range values {
		argsOut[i] = &values[i]
	}
	result := []M{}
	for r.Next() {
		check(r.Scan(argsOut...))
		m := M{}
		for i, k := range names {
			m[k] = values[i]
		}
		result = append(result, m)
	}
	check(r.Err())
	return result
}
func one(db DBTX, q string, args ...any) M {
	rs := rows(db, q, args...)
	if len(rs) > 0 {
		return rs[0]
	}
	return nil
}
func exec(db DBTX, q string, args ...any) int64 {
	r, err := db.Exec(q, args...)
	check(err)
	n, err := r.RowsAffected()
	check(err)
	return n
}
func transaction(db *sql.DB, fn func(*sql.Tx)) {
	tx, err := db.Begin()
	check(err)
	defer tx.Rollback()
	fn(tx)
	check(tx.Commit())
}
func audit(db DBTX, uid, action, target string) {
	exec(db, "INSERT INTO audit_events(user_id,action,target_id,result,at) VALUES(?,?,?,'ok',?)", uid, action, target, now())
}
