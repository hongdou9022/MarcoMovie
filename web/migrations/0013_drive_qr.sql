-- One short-lived, encrypted authorization attempt per web login. Never part of a device profile.
CREATE TABLE IF NOT EXISTS drive_qr_sessions (user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, family TEXT NOT NULL, id TEXT NOT NULL, drive TEXT NOT NULL, revision INTEGER NOT NULL, expires_at INTEGER NOT NULL, next_poll INTEGER NOT NULL, status TEXT NOT NULL CHECK(status IN ('starting','waiting','scanned','confirmed')), ciphertext TEXT NOT NULL, PRIMARY KEY(user_id,family));
CREATE INDEX IF NOT EXISTS drive_qr_expiry ON drive_qr_sessions(expires_at);
