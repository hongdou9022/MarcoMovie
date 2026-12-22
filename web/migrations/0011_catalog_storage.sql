-- Immutable subscription bodies and encrypted conditional HTTP responses.
CREATE TABLE catalog_chunks(object_key TEXT NOT NULL,part INTEGER NOT NULL,parts INTEGER NOT NULL,body TEXT NOT NULL,created_at INTEGER NOT NULL,PRIMARY KEY(object_key,part),CHECK(part>=0 AND part<parts)) WITHOUT ROWID;
CREATE INDEX catalog_chunk_age ON catalog_chunks(created_at,object_key) WHERE part=0;
CREATE INDEX snapshots_object_key ON snapshots(object_key);
CREATE INDEX snapshots_issued ON snapshots(created_at);
