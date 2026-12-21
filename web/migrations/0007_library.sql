-- Native library data is always partitioned by immutable user id. No legacy data migration.
CREATE TABLE library_state(user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,revision INTEGER NOT NULL DEFAULT 0,min_revision INTEGER NOT NULL DEFAULT 0,favorites INTEGER NOT NULL DEFAULT 0 CHECK(favorites BETWEEN 0 AND 500),pinned INTEGER NOT NULL DEFAULT 0 CHECK(pinned BETWEEN 0 AND 10),history INTEGER NOT NULL DEFAULT 0 CHECK(history BETWEEN 0 AND 200),progress INTEGER NOT NULL DEFAULT 0 CHECK(progress BETWEEN 0 AND 5000),history_clear INTEGER NOT NULL DEFAULT 0,progress_clear INTEGER NOT NULL DEFAULT 0,CHECK(min_revision BETWEEN 0 AND revision));
CREATE TABLE library_devices(user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,seq INTEGER NOT NULL CHECK(seq>0),last_batch_id TEXT,last_digest TEXT,last_applied_revision INTEGER NOT NULL DEFAULT 0,minute INTEGER NOT NULL DEFAULT 0,accepted INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(user_id,device_id)) WITHOUT ROWID;
CREATE TABLE library_operations(user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,batch_id TEXT NOT NULL,seq INTEGER NOT NULL,digest TEXT NOT NULL,revision INTEGER NOT NULL,aliases TEXT NOT NULL,expires INTEGER NOT NULL,PRIMARY KEY(user_id,device_id,batch_id)) WITHOUT ROWID;
CREATE INDEX library_ops_expiry ON library_operations(expires);
CREATE TABLE library_entities(user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,kind TEXT NOT NULL CHECK(kind IN ('media','alias','source','favorite','history','progress')),key TEXT NOT NULL,media TEXT NOT NULL,natural TEXT NOT NULL,rev INTEGER NOT NULL CHECK(rev>0),at INTEGER NOT NULL,deleted INTEGER NOT NULL CHECK(deleted IN (0,1)),body TEXT CHECK(body IS NULL OR json_valid(body)),writer TEXT,clear_rev INTEGER NOT NULL DEFAULT 0,seen_seq INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(user_id,kind,key),CHECK((deleted=1)=(body IS NULL))) WITHOUT ROWID;
CREATE UNIQUE INDEX library_natural ON library_entities(user_id,kind,natural);
CREATE INDEX library_page ON library_entities(user_id,rev,kind,key);
CREATE INDEX library_by_media ON library_entities(user_id,media,kind);
CREATE INDEX library_tomb ON library_entities(at,user_id) WHERE deleted=1;
CREATE INDEX library_old_history ON library_entities(user_id,at,key) WHERE kind='history' AND deleted=0;
CREATE UNIQUE INDEX library_rank ON library_entities(user_id,json_extract(body,'$.pinnedRank')) WHERE kind='favorite' AND deleted=0 AND json_extract(body,'$.pinnedRank') IS NOT NULL;
CREATE TABLE library_orphans(user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,media TEXT NOT NULL,PRIMARY KEY(user_id,media)) WITHOUT ROWID;
CREATE VIEW library_assert AS SELECT 1 AS ok;
CREATE TRIGGER library_assert_write INSTEAD OF INSERT ON library_assert BEGIN SELECT CASE WHEN COALESCE(NEW.ok,0)<>1 THEN RAISE(ABORT,'library_guard') END; END;
-- Current TV checks pairs + claims every 7s. Avoid scanning 30 days of retained sessions on each claim.
CREATE INDEX IF NOT EXISTS ct_sessions_expiry ON sessions(refresh_until);
CREATE INDEX IF NOT EXISTS ct_pushes_expiry ON pushes(status,expires_at);
CREATE INDEX IF NOT EXISTS ct_pushes_finished ON pushes(finished_at) WHERE finished_at IS NOT NULL;
CREATE INDEX IF NOT EXISTS ct_tickets_expiry ON pair_tickets(expires_at);
CREATE INDEX IF NOT EXISTS ct_attempt_bucket ON auth_attempts(bucket);
CREATE INDEX IF NOT EXISTS ct_pairs_tv ON pairs(tv_id,status);
CREATE INDEX library_strong_tmdb ON library_entities(user_id,json_extract(body,'$.externalIds.tmdb')) WHERE kind='media' AND deleted=0 AND json_extract(body,'$.externalIds.tmdb') IS NOT NULL;
CREATE INDEX library_strong_imdb ON library_entities(user_id,json_extract(body,'$.externalIds.imdb')) WHERE kind='media' AND deleted=0 AND json_extract(body,'$.externalIds.imdb') IS NOT NULL;
CREATE INDEX library_strong_douban ON library_entities(user_id,json_extract(body,'$.externalIds.douban')) WHERE kind='media' AND deleted=0 AND json_extract(body,'$.externalIds.douban') IS NOT NULL;
CREATE INDEX ct_daily_runs ON runs(kind,day,status);

-- Sparse index: completed, non-current episodes are first eviction candidates at the account cap.
CREATE INDEX library_evict_done ON library_entities(user_id,at,key) WHERE kind='progress' AND deleted=0 AND json_extract(body,'$.completed')=1;
