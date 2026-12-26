package main

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	_ "modernc.org/sqlite"
)

func getenv(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

func randomKey() string {
	var data [32]byte
	_, err := rand.Read(data[:])
	check(err)
	return base64.StdEncoding.EncodeToString(data[:])
}

// Keys are provisioned once. Losing them must never silently replace the keys
// for an existing catalog or a user's encrypted media settings.
func loadSecrets(dir string, init bool) map[string]string {
	path := filepath.Join(dir, "secrets.json")
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) && init {
		if _, e := os.Stat(filepath.Join(dir, "cloudtv.sqlite")); !errors.Is(e, os.ErrNotExist) {
			panic("database exists without secrets.json; restore its original keys")
		}
		secrets := map[string]string{"BOOTSTRAP_SECRET": token(), "LIBRARY_PAGE_SECRET": token(), "CATALOG_KEY": randomKey(), "METADATA_KEY": randomKey(), "DRIVE_KEY": randomKey()}
		for k := range secrets {
			secrets[k] = getenv(k, secrets[k])
		}
		validateSecrets(secrets)
		f, e := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
		check(e)
		defer f.Close()
		check(json.NewEncoder(f).Encode(secrets))
		check(f.Sync())
		return secrets
	}
	check(err)
	var secrets map[string]string
	check(json.Unmarshal(b, &secrets))
	validateSecrets(secrets)
	for k, v := range secrets {
		if val := os.Getenv(k); v != "" && val != "" && val != v {
			panic("configured " + k + " differs from persisted key")
		}
	}
	if init && secrets["DRIVE_KEY"] == "" {
		// Upgrade the old Go key file once, preserving all original keys.
		// Existing encrypted drive records require an explicitly restored key.
		driveKey := os.Getenv("DRIVE_KEY")
		if driveKey == "" {
			dbPath := filepath.Join(dir, "cloudtv.sqlite")
			if _, e := os.Stat(dbPath); e == nil {
				db := connect(dbPath)
				hasData := false
				for _, table := range []string{"account_drive_settings", "drive_qr_sessions"} {
					if one(db, "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", table) != nil && one(db, "SELECT 1 FROM "+table+" LIMIT 1") != nil {
						hasData = true
					}
				}
				check(db.Close())
				if hasData {
					panic("encrypted drive data exists without DRIVE_KEY; restore its original key")
				}
			} else if !errors.Is(e, os.ErrNotExist) {
				check(e)
			}
			driveKey = randomKey()
		}
		secrets["DRIVE_KEY"] = driveKey
		validateSecrets(secrets)
		f, e := os.CreateTemp(dir, ".secrets-*.tmp")
		check(e)
		defer os.Remove(f.Name())
		defer f.Close()
		check(f.Chmod(0600))
		check(json.NewEncoder(f).Encode(secrets))
		check(f.Sync())
		check(f.Close())
		check(os.Rename(f.Name(), path))
	}
	return secrets
}
func validateSecrets(m map[string]string) {
	seen := map[string]bool{}
	for _, k := range []string{"BOOTSTRAP_SECRET", "LIBRARY_PAGE_SECRET", "CATALOG_KEY", "METADATA_KEY"} {
		v := m[k]
		if len(v) < 32 || seen[v] {
			panic("invalid or reused key: " + k)
		}
		seen[v] = true
		if k == "CATALOG_KEY" || k == "METADATA_KEY" {
			b, err := base64.StdEncoding.DecodeString(v)
			if err != nil || len(b) != 32 {
				panic(k + " must encode 32 bytes as base64")
			}
		}
	}
	if v := m["DRIVE_KEY"]; v != "" {
		b, err := base64.StdEncoding.DecodeString(v)
		if err != nil || len(b) != 32 || seen[v] {
			panic("invalid or reused key: DRIVE_KEY")
		}
	}
}
func connect(path string) *sql.DB {
	path, err := filepath.Abs(path)
	check(err)
	name := filepath.ToSlash(path)
	if !strings.HasPrefix(name, "/") {
		name = "/" + name
	}
	u := url.URL{Scheme: "file", Path: name}
	db, err := sql.Open("sqlite", u.String()+"?_pragma=foreign_keys(1)&_pragma=busy_timeout(10000)&_pragma=journal_mode(WAL)&_txlock=immediate")
	check(err)
	db.SetMaxOpenConns(1)
	return db
}
func orderedMigrations(migrations string) []string {
	files, err := filepath.Glob(filepath.Join(migrations, "[0-9][0-9][0-9][0-9]_*.sql"))
	check(err)
	if len(files) < 17 {
		panic("missing migrations in " + migrations)
	}
	// Keep the original Go history through LAN pairing. The two drive scripts
	// shipped on a separate branch with the same numbers, before 0014.
	merged := map[string]int{
		"0012_tv_login.sql":       12,
		"0013_lan_pairs.sql":      13,
		"0012_drive_settings.sql": 14,
		"0013_drive_qr.sql":       15,
	}
	ordered := make([]string, len(files))
	for _, path := range files {
		name := filepath.Base(path)
		n, err := strconv.Atoi(name[:4])
		check(err)
		if n == 12 || n == 13 {
			n = merged[name]
		} else if n > 13 {
			n += 2
		}
		if n < 1 || n > len(files) || ordered[n-1] != "" {
			panic("unexpected migration order: " + name)
		}
		ordered[n-1] = path
	}
	return ordered
}
func openDatabase(path, migrations string) *sql.DB {
	files := orderedMigrations(migrations)
	db := connect(path)
	ready := false
	defer func() {
		if !ready {
			db.Close()
		}
	}()
	transaction(db, func(tx *sql.Tx) {
		if one(tx, "SELECT 1 FROM sqlite_master WHERE type='table' AND name='go_migrations'") == nil && one(tx, "SELECT 1 FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' LIMIT 1") != nil {
			panic("refusing to migrate an unmanaged database")
		}
		exec(tx, "CREATE TABLE IF NOT EXISTS go_migrations(name TEXT PRIMARY KEY, checksum TEXT NOT NULL)")
		applied := make(map[string]string)
		for _, row := range rows(tx, "SELECT name, checksum FROM go_migrations") {
			applied[str(row["name"])] = str(row["checksum"])
		}
		if len(applied) > len(files) {
			panic("database requires a newer server")
		}
		for i, path := range files {
			name := filepath.Base(path)
			raw, err := os.ReadFile(path)
			check(err)
			script := strings.ReplaceAll(string(raw), "\r\n", "\n")
			hash := digest(script)
			if i < len(applied) {
				if applied[name] != hash {
					panic("migration history mismatch: " + name)
				}
				continue
			}
			exec(tx, script)
			exec(tx, "INSERT INTO go_migrations VALUES(?,?)", name, hash)
		}
		// Older Go releases already recorded 0014 and 0015 but still issued
		// admin device sessions and published snapshots without deduplication.
		// Keep the shared SQL history and its checksums immutable.
		exec(tx, "CREATE TABLE IF NOT EXISTS go_upgrades(name TEXT PRIMARY KEY)")
		if exec(tx, "INSERT OR IGNORE INTO go_upgrades VALUES('admin-web-and-playback-v1')") == 1 && applied["0015_line_recycle.sql"] != "" {
			exec(tx, "UPDATE sessions SET revoked=1 WHERE revoked=0 AND device_id IS NOT NULL AND user_id IN (SELECT id FROM users WHERE role='admin')")
			exec(tx, "UPDATE devices SET revoked=1 WHERE revoked=0 AND user_id IN (SELECT id FROM users WHERE role='admin')")
			exec(tx, "UPDATE targets SET revision=revision+1,due_at=? WHERE published=revision AND published>0", now())
			exec(tx, `INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at)
 SELECT id||':'||revision,'publish',id,revision,due_at FROM targets WHERE published<revision`)
		}
	})
	ready = true
	return db
}
func publicOrigin(raw string) string {
	if raw == "" {
		return ""
	}
	u, e := url.Parse(raw)
	if e != nil || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || (u.Path != "" && u.Path != "/") || (u.Scheme != "https" && u.Scheme != "http") {
		panic("PUBLIC_ORIGIN must be an http(s) origin without a path")
	}
	return u.Scheme + "://" + u.Host
}

func main() {
	dir := getenv("DATA_DIR", "data")
	addr := getenv("LISTEN_ADDR", "127.0.0.1:8080")
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "bootstrap-secret":
			fmt.Println(loadSecrets(dir, false)["BOOTSTRAP_SECRET"])
		case "healthcheck":
			host, port, err := net.SplitHostPort(addr)
			check(err)
			if host == "" || host == "0.0.0.0" || host == "::" {
				host = "127.0.0.1"
			}
			client := http.Client{Timeout: 4 * time.Second}
			res, err := client.Get("http://" + net.JoinHostPort(host, port) + "/health")
			check(err)
			res.Body.Close()
			if res.StatusCode != 200 {
				os.Exit(1)
			}
		default:
			log.Fatal("usage: cloudtv [bootstrap-secret|healthcheck]")
		}
		return
	}
	admin := getenv("ADMIN_DIR", "../web/dist/admin")
	if _, err := os.Stat(filepath.Join(admin, "index.html")); err != nil {
		log.Fatal("admin UI missing; run npm run build:admin in web/")
	}
	check(os.MkdirAll(dir, 0700))
	env := loadSecrets(dir, true)
	env["ADMIN_DIR"] = admin
	env["PUBLIC_ORIGIN"] = publicOrigin(os.Getenv("PUBLIC_ORIGIN"))
	env["LIBRARY_SYNC_ENABLED"] = getenv("LIBRARY_SYNC_ENABLED", "1")
	env["LIBRARY_IDENTITY_ENABLED"] = getenv("LIBRARY_IDENTITY_ENABLED", "0")
	env["LIBRARY_IDENTITY_ACCOUNTS"] = os.Getenv("LIBRARY_IDENTITY_ACCOUNTS")
	env["UC_TV_CLIENT_ID"] = os.Getenv("UC_TV_CLIENT_ID")
	env["UC_TV_SIGN_KEY"] = os.Getenv("UC_TV_SIGN_KEY")
	db := openDatabase(filepath.Join(dir, "cloudtv.sqlite"), getenv("MIGRATIONS_DIR", "../web/migrations"))
	defer db.Close()
	s := &Server{DB: db, Env: env}
	server := &http.Server{Addr: addr, Handler: s.handler(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 30 * time.Second, WriteTimeout: 60 * time.Second, IdleTimeout: 90 * time.Second}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	listener, err := net.Listen("tcp", addr)
	check(err)
	log.Printf("CloudTV listening on %s", listener.Addr())
	done := make(chan struct{})
	go func() { s.background(ctx); close(done) }()
	drained := make(chan struct{})
	go func() {
		defer close(drained)
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		server.Shutdown(shutdown)
	}()
	if err := server.Serve(listener); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
	<-done
	<-drained
}
