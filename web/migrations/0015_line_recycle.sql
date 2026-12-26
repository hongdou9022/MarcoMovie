-- Store the original ID so restored snapshots keep their stable ct_ keys. The source
-- may be deleted while an item is in the bin, so feed_id is deliberately historical.
CREATE TABLE recycled_lines(id TEXT PRIMARY KEY,kind TEXT NOT NULL CHECK(kind IN('subscription_lines','custom_lines')),feed_id TEXT,feed_name TEXT NOT NULL,identity TEXT NOT NULL,name TEXT NOT NULL,payload TEXT NOT NULL CHECK(json_valid(payload)),enabled INTEGER NOT NULL,ordinal INTEGER NOT NULL,priority_override INTEGER,remark TEXT NOT NULL,removed_at INTEGER NOT NULL,CHECK((kind='subscription_lines')=(feed_id IS NOT NULL)),UNIQUE(feed_id,identity));
CREATE INDEX recycled_order ON recycled_lines(removed_at DESC,id);
CREATE TABLE recycled_tags(line_id TEXT NOT NULL REFERENCES recycled_lines ON DELETE CASCADE,tag_id TEXT NOT NULL REFERENCES tags ON DELETE CASCADE,PRIMARY KEY(line_id,tag_id));
CREATE TABLE recycled_flags(line_id TEXT NOT NULL REFERENCES recycled_lines ON DELETE CASCADE,user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,enabled INTEGER NOT NULL,PRIMARY KEY(line_id,user_id));
CREATE INDEX line_flags_by_line ON line_flags(line_id);
-- Only explicit moves copy associations, before the active line's FK cascade.
CREATE TRIGGER recycle_relations AFTER INSERT ON recycled_lines BEGIN INSERT INTO recycled_tags SELECT line_id,tag_id FROM line_tags WHERE line_id=NEW.id; INSERT INTO recycled_flags SELECT line_id,user_id,enabled FROM line_flags WHERE line_id=NEW.id; END;
-- Returning upstream rows and manual restores use the same path. A matching backup
-- import may also reintroduce a line with its original ID.
CREATE TRIGGER restore_relations AFTER INSERT ON lines WHEN EXISTS(SELECT 1 FROM recycled_lines WHERE id=NEW.id) BEGIN INSERT INTO line_tags SELECT line_id,tag_id FROM recycled_tags WHERE line_id=NEW.id; INSERT INTO line_flags SELECT user_id,line_id,enabled FROM recycled_flags WHERE line_id=NEW.id; DELETE FROM recycled_lines WHERE id=NEW.id; END;
-- Republish existing targets once under the new playback deduplication rule.
UPDATE targets SET revision=revision+1,due_at=CAST(unixepoch('subsec')*1000 AS INTEGER);
INSERT OR IGNORE INTO outbox(id,kind,entity,revision,due_at) SELECT id||':'||revision,'publish',id,revision,due_at FROM targets;
