-- Account-only. Never include this table in subscription publishing or portable preferences.
CREATE TABLE IF NOT EXISTS account_media_settings(user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, revision INTEGER NOT NULL CHECK(revision>0), ciphertext TEXT NOT NULL, updated_at INTEGER NOT NULL);
