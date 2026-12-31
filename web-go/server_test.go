package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

var testSecretNames = [...]string{"BOOTSTRAP_SECRET", "LIBRARY_PAGE_SECRET", "CATALOG_KEY", "METADATA_KEY", "DRIVE_KEY"}

// Keep deployment keys out of temporary stores. Tests that need configured
// values can explicitly set synthetic ones after creating the directory.
func isolatedDataDir(t *testing.T) string {
	t.Helper()
	for _, name := range testSecretNames {
		t.Setenv(name, "")
	}
	return t.TempDir()
}

func TestSecretEnvironmentIsolation(t *testing.T) {
	dir := isolatedDataDir(t)
	configured := make(map[string]string)
	for _, name := range testSecretNames {
		configured[name] = randomKey()
		t.Setenv(name, configured[name])
	}
	t.Run("isolated server", func(t *testing.T) {
		s := newTestServer(t)
		for name, value := range configured {
			if s.Env[name] == "" || s.Env[name] == value {
				t.Fatalf("expected an independent %s", name)
			}
		}
	})
	// The child test must restore the parent's explicit synthetic settings.
	saved := loadSecrets(dir, true)
	for name, value := range configured {
		if saved[name] != value {
			t.Fatalf("explicit %s was not honored", name)
		}
	}
}

func TestFailedUpgradeKeepsLegacyKeys(t *testing.T) {
	dir := isolatedDataDir(t)
	secrets := loadSecrets(dir, true)
	delete(secrets, "DRIVE_KEY")
	raw, err := json.Marshal(secrets)
	check(err)
	path := filepath.Join(dir, "secrets.json")
	check(os.WriteFile(path, raw, 0600))
	dbPath := filepath.Join(dir, "cloudtv.sqlite")
	db := connect(dbPath)
	exec(db, "CREATE TABLE go_migrations(name TEXT PRIMARY KEY, checksum TEXT NOT NULL)")
	exec(db, "INSERT INTO go_migrations VALUES('0001_cloudtv.sql','changed')")
	check(db.Close())
	defer func() {
		if got := recover(); got != "migration history mismatch: 0001_cloudtv.sql" {
			t.Fatalf("unexpected startup error: %v", got)
		}
		after, err := os.ReadFile(path)
		check(err)
		if string(after) != string(raw) {
			t.Fatal("failed migration rewrote the four-key file")
		}
	}()
	check(openDatabase(dbPath, "../web/migrations", loadSecrets(dir, true)).Close())
}

func TestLegacySecretsAddOnlyDriveKey(t *testing.T) {
	dir := isolatedDataDir(t)
	old := loadSecrets(dir, true)
	delete(old, "DRIVE_KEY")
	path := filepath.Join(dir, "secrets.json")
	data, err := json.Marshal(old)
	check(err)
	check(os.WriteFile(path, data, 0600))
	db := openDatabase(filepath.Join(dir, "cloudtv.sqlite"), "../web/migrations", loadSecrets(dir, true))
	check(db.Close())
	upgraded := loadSecrets(dir, true)
	if len(upgraded["DRIVE_KEY"]) == 0 {
		t.Fatal("drive key was not provisioned")
	}
	for k, v := range old {
		if upgraded[k] != v {
			t.Fatalf("legacy key changed: %s", k)
		}
	}
	again := loadSecrets(dir, true)
	if upgraded["DRIVE_KEY"] != again["DRIVE_KEY"] {
		t.Fatal("drive key changed on restart")
	}
}

func TestLegacySecretsRequireOriginalDriveKey(t *testing.T) {
	dir := isolatedDataDir(t)
	secrets := loadSecrets(dir, true)
	delete(secrets, "DRIVE_KEY")
	data, err := json.Marshal(secrets)
	check(err)
	path := filepath.Join(dir, "secrets.json")
	check(os.WriteFile(path, data, 0600))
	db := openDatabase(filepath.Join(dir, "cloudtv.sqlite"), "../web/migrations", nil)
	exec(db, "INSERT INTO users(id,username,role,password_hash,created_at) VALUES('old','old','vip','unused',0)")
	exec(db, "INSERT INTO account_drive_settings VALUES('old',1,'existing-envelope',0)")
	exec(db, "DELETE FROM go_upgrades")
	exec(db, "INSERT INTO targets(id,revision,published) VALUES('default',8,8)")
	check(db.Close())
	defer func() {
		if got := recover(); got != "encrypted drive data exists without DRIVE_KEY; restore its original key" {
			t.Fatalf("unexpected result: %v", got)
		}
		after, e := os.ReadFile(path)
		check(e)
		if string(after) != string(data) {
			t.Fatal("modified key file after refusing missing key")
		}
		reopened := connect(filepath.Join(dir, "cloudtv.sqlite"))
		defer reopened.Close()
		if one(reopened, "SELECT 1 FROM go_upgrades") != nil || one(reopened, "SELECT 1 FROM outbox") != nil ||
			one(reopened, "SELECT 1 FROM targets WHERE id='default' AND revision=8 AND published=8") == nil {
			t.Fatal("refused key upgrade committed the migration marker or a publication")
		}
	}()
	check(openDatabase(filepath.Join(dir, "cloudtv.sqlite"), "../web/migrations", loadSecrets(dir, true)).Close())
}

func newTestServer(t *testing.T) *Server {
	t.Helper()
	dir := isolatedDataDir(t)
	env := loadSecrets(dir, true)
	env["LIBRARY_SYNC_ENABLED"] = "1"
	db := openDatabase(filepath.Join(dir, "cloudtv.sqlite"), "../web/migrations", env)
	t.Cleanup(func() { db.Close() })
	return &Server{DB: db, Env: env}
}
func TestPersistence(t *testing.T) {
	dir := isolatedDataDir(t)
	env := loadSecrets(dir, true)
	path := filepath.Join(dir, "cloudtv.sqlite")
	db := openDatabase(path, "../web/migrations", env)
	exec(db, "INSERT INTO tags VALUES('one','tag','tag')")
	check(db.Close())
	again := loadSecrets(dir, true)
	for k, v := range env {
		if v != again[k] {
			t.Fatal("lost key", k)
		}
	}
	db = openDatabase(path, "../web/migrations", again)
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
		db = openDatabase(path, dir, nil)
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

func TestUpgradeFromGo0015(t *testing.T) {
	const dir = "../web/migrations"
	path := filepath.Join(t.TempDir(), "cloudtv.sqlite")
	db := connect(path)
	exec(db, "CREATE TABLE go_migrations(name TEXT PRIMARY KEY, checksum TEXT NOT NULL)")
	for _, file := range orderedMigrations(dir) {
		if filepath.Base(file) > "0015_line_recycle.sql" {
			continue
		}
		raw, err := os.ReadFile(file)
		check(err)
		script := strings.ReplaceAll(string(raw), "\r\n", "\n")
		exec(db, script)
		exec(db, "INSERT INTO go_migrations VALUES(?,?)", filepath.Base(file), digest(script))
	}
	exec(db, "INSERT INTO users(id,username,role,password_hash,created_at) VALUES('owner','owner','admin','unused',0),('vip','viewer','vip','unused',0)")
	exec(db, "INSERT INTO devices(id,user_id,installation,kind,last_seen) SELECT id,id,'fixture','android_tv',0 FROM users")
	exec(db, `INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until)
 SELECT id,id,id,id,1,id,id,id,0,0 FROM users UNION ALL SELECT 'web','owner',NULL,'web',1,'web','web','web',0,0`)
	legacy := []M{}
	for _, key := range []string{"a", "b"} {
		p := M{"name": key, "type": 1, "api": "https://media.example.invalid/a"}
		exec(db, "INSERT INTO lines(id,kind,identity,name,payload) VALUES(?,'custom_lines',?,?,?)", key, key, key, stringify(p))
		p["key"] = "ct_" + key
		legacy = append(legacy, p)
	}
	body := stringify(M{"sites": legacy, "lives": []any{}, "parses": []any{}})
	putObject(db, "snapshots/legacy", body)
	exec(db, "INSERT INTO targets(id,revision,published) VALUES('default',8,8)")
	exec(db, "INSERT INTO snapshots VALUES('default',8,'snapshots/legacy',?,0)", digest(body))
	if one(db, "SELECT 1 FROM sqlite_master WHERE name='client_updates'") != nil {
		t.Fatal("0015 fixture unexpectedly contains the update settings")
	}
	check(db.Close())

	db = openDatabase(path, dir, nil)
	if one(db, "SELECT 1 FROM client_updates WHERE id=1 AND enabled=0 AND interval_hours=6 AND revision=0 AND manifest=''") == nil {
		t.Fatal("upgrading from 0015 should add a disabled, empty update configuration")
	}
	exec(db, "UPDATE client_updates SET enabled=1, interval_hours=23, revision=1 WHERE id=1")
	if one(db, "SELECT 1 FROM targets WHERE id='default' AND revision=9 AND published=8") == nil ||
		one(db, "SELECT 1 FROM outbox WHERE kind='publish' AND entity='default' AND revision=9") == nil {
		t.Fatal("legacy snapshot wasn't scheduled for republishing")
	}
	if one(db, "SELECT 1 FROM sessions WHERE revoked!=(id='owner')") != nil || one(db, "SELECT 1 FROM devices WHERE revoked!=(user_id='owner')") != nil {
		t.Fatal("expected only legacy administrator device access to be revoked")
	}
	s := &Server{DB: db}
	s.publishDue()
	snap := one(db, "SELECT object_key,etag FROM snapshots WHERE target_id='default' AND revision=9")
	if snap == nil || snap["etag"] == digest(body) || getObject(db, "snapshots/legacy") != body {
		t.Fatal("republish did not create a new immutable snapshot")
	}
	sites := parse(getObject(db, str(snap["object_key"]))).(M)["sites"].([]any)
	if len(sites) != 1 || sites[0].(M)["key"] != "ct_a" || stringify(sites[0].(M)["ctAlternates"]) != `["ct_b"]` {
		t.Fatalf("legacy snapshot still contains duplicate lines: %v", sites)
	}
	check(db.Close())
	db = openDatabase(path, dir, nil)
	defer db.Close()
	if one(db, "SELECT 1 FROM targets WHERE id='default' AND revision=9 AND published=9") == nil || one(db, "SELECT 1 FROM outbox WHERE kind='publish'") != nil {
		t.Fatal("restart unexpectedly scheduled a second republish")
	}
	if one(db, "SELECT 1 FROM client_updates WHERE id=1 AND enabled=1 AND interval_hours=23 AND revision=1") == nil {
		t.Fatal("update configuration changed on restart")
	}
}

func TestMergedMigrationHistoryMismatch(t *testing.T) {
	for _, change := range []string{"checksum='changed'", "name='0012_unexpected.sql'"} {
		t.Run(change, func(t *testing.T) {
			const dir = "../web/migrations"
			path := filepath.Join(t.TempDir(), "cloudtv.sqlite")
			db := openDatabase(path, dir, nil)
			exec(db, "UPDATE go_migrations SET "+change+" WHERE name='0012_tv_login.sql'")
			check(db.Close())
			defer func() {
				if got := recover(); got != "migration history mismatch: 0012_tv_login.sql" {
					t.Fatalf("unexpected result for %s: %v", change, got)
				}
			}()
			check(openDatabase(path, dir, nil).Close())
		})
	}
}
