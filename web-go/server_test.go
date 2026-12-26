package main

import (
	"os"
	"path/filepath"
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
