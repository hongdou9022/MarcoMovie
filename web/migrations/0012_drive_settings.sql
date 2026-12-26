-- Independent from subscriptions, metadata and settings-v1. Only encrypted account data.
CREATE TABLE IF NOT EXISTS account_drive_settings(user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, revision INTEGER NOT NULL CHECK(revision>0), ciphertext TEXT NOT NULL, updated_at INTEGER NOT NULL);
