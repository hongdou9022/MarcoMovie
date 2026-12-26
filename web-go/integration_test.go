package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"testing"
	"time"
)

// Test-only subprocess for integration.mjs. The Node suites own the fixture
// schema (including pre-upgrade cases) and supply synthetic upstream responses.
func TestWebFixture(t *testing.T) {
	if os.Getenv("CLOUDTV_GO_FIXTURE") != "1" {
		t.Skip("started by integration.mjs")
	}
	var cfg struct {
		DB, Upstream string
		Bindings     map[string]string
		Queue        bool
	}
	input := json.NewDecoder(os.Stdin)
	check(input.Decode(&cfg))
	db := connect(cfg.DB)
	defer db.Close()
	s := &Server{DB: db, Env: cfg.Bindings}
	s.FeedTransport = feedTestTransport(func(req *http.Request) (*http.Response, error) {
		r := req.Clone(req.Context())
		r.URL, _ = url.Parse(cfg.Upstream)
		r.Host = r.URL.Host
		r.Header.Set("X-Fixture-URL", req.URL.String())
		return http.DefaultTransport.RoundTrip(r)
	})
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan struct{})
	if cfg.Queue {
		go func() {
			defer close(done)
			for ctx.Err() == nil && one(db, "SELECT 1 FROM sqlite_master WHERE name='outbox'") == nil {
				time.Sleep(20 * time.Millisecond)
			}
			s.background(ctx)
		}()
	} else {
		close(done)
	}
	mux := http.NewServeMux()
	mux.Handle("/", s.handler())
	mux.HandleFunc("/_fixture_tick", func(w http.ResponseWriter, r *http.Request) {
		s.maintainLibrary(now())
		io.WriteString(w, "{}")
	})
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	check(err)
	server := &http.Server{Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go server.Serve(ln)
	fmt.Println("http://" + ln.Addr().String())
	io.Copy(io.Discard, os.Stdin)
	server.Close()
	cancel()
	<-done
}
