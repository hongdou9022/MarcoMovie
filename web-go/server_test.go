package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func newTestServer(t *testing.T) *Server {
	t.Helper()
	dir := t.TempDir()
	env := loadSecrets(dir, true)
	env["LIBRARY_SYNC_ENABLED"] = "1"
	db := openDatabase(filepath.Join(dir, "cloudtv.sqlite"), "../web/migrations")
	t.Cleanup(func() { db.Close() })
	return &Server{DB: db, Env: env}
}
func TestPersistence(t *testing.T) {
	dir := t.TempDir()
	env := loadSecrets(dir, true)
	path := filepath.Join(dir, "cloudtv.sqlite")
	db := openDatabase(path, "../web/migrations")
	exec(db, "INSERT INTO tags VALUES('one','tag','tag')")
	check(db.Close())
	again := loadSecrets(dir, true)
	for k, v := range env {
		if v != again[k] {
			t.Fatal("lost key", k)
		}
	}
	db = openDatabase(path, "../web/migrations")
	defer db.Close()
	if one(db, "SELECT name FROM tags WHERE id='one'")["name"] != "tag" {
		t.Fatal("data lost")
	}
	if _, err := os.Stat(path); err != nil {
		t.Fatal(err)
	}
	if num(one(db, "PRAGMA foreign_keys")["foreign_keys"]) != 1 {
		t.Fatal("foreign keys disabled")
	}
}

func TestUpgradeFromGo0013(t *testing.T) {
	const dir = "../web/migrations"
	path := filepath.Join(t.TempDir(), "cloudtv.sqlite")
	// Recreate the pre-merge database independently of the new ordering code.
	files, err := filepath.Glob(filepath.Join(dir, "[0-9][0-9][0-9][0-9]_*.sql"))
	check(err)
	db := connect(path)
	exec(db, "CREATE TABLE go_migrations(name TEXT PRIMARY KEY, checksum TEXT NOT NULL)")
	for _, file := range files {
		name := filepath.Base(file)
		if name[:4] > "0011" && name != "0012_tv_login.sql" && name != "0013_lan_pairs.sql" {
			continue
		}
		raw, err := os.ReadFile(file)
		check(err)
		script := strings.ReplaceAll(string(raw), "\r\n", "\n")
		exec(db, script)
		exec(db, "INSERT INTO go_migrations VALUES(?,?)", name, digest(script))
	}
	exec(db, "INSERT INTO targets(id,revision) VALUES('existing',8)")
	check(db.Close())

	for pass := 1; pass <= 2; pass++ {
		db = openDatabase(path, dir)
		if len(rows(db, "SELECT name FROM go_migrations")) != len(files) ||
			one(db, "SELECT 1 FROM targets WHERE id='existing' AND revision=9") == nil ||
			one(db, "SELECT 1 FROM outbox WHERE entity='existing' AND revision=9 AND kind='publish'") == nil {
			t.Fatalf("expected a single migration and republish across restarts, pass %d", pass)
		}
		for _, table := range []string{"account_drive_settings", "drive_qr_sessions", "recycled_lines"} {
			if one(db, "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", table) == nil {
				t.Fatalf("missing table %s after upgrade", table)
			}
		}
		check(db.Close())
	}
}

func TestMergedMigrationHistoryMismatch(t *testing.T) {
	for _, change := range []string{"checksum='changed'", "name='0012_unexpected.sql'"} {
		t.Run(change, func(t *testing.T) {
			const dir = "../web/migrations"
			path := filepath.Join(t.TempDir(), "cloudtv.sqlite")
			db := openDatabase(path, dir)
			exec(db, "UPDATE go_migrations SET "+change+" WHERE name='0012_tv_login.sql'")
			check(db.Close())
			defer func() {
				if got := recover(); got != "migration history mismatch: 0012_tv_login.sql" {
					t.Fatalf("unexpected result for %s: %v", change, got)
				}
			}()
			check(openDatabase(path, dir).Close())
		})
	}
}
