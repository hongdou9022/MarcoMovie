ALTER TABLE runs ADD COLUMN queued_at INTEGER;
ALTER TABLE runs ADD COLUMN started_at INTEGER;
ALTER TABLE runs ADD COLUMN finished_at INTEGER;
ALTER TABLE runs ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;
CREATE TRIGGER runs_set_queue_time AFTER INSERT ON runs BEGIN UPDATE runs SET queued_at=CAST(unixepoch('subsec')*1000 AS INTEGER) WHERE id=NEW.id; END;
CREATE TRIGGER runs_set_final_time AFTER UPDATE OF status ON runs WHEN NEW.status IN('success','stale','dead','failed') AND NEW.status!=OLD.status BEGIN UPDATE runs SET finished_at=CAST(unixepoch('subsec')*1000 AS INTEGER) WHERE id=NEW.id; END;
