-- A confirmed LAN client can obtain a one-use grant. Regular account tickets stay separate.
CREATE TABLE lan_pair_tickets(digest TEXT PRIMARY KEY,tv_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,client_id TEXT NOT NULL,expires_at INTEGER NOT NULL,UNIQUE(tv_id,client_id));
CREATE INDEX lan_ticket_expiry ON lan_pair_tickets(expires_at);
CREATE TABLE lan_pairs(pair_id TEXT PRIMARY KEY REFERENCES pairs ON DELETE CASCADE,tv_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,client_id TEXT NOT NULL,UNIQUE(tv_id,client_id));
CREATE TRIGGER lan_revoke AFTER UPDATE OF revoked ON devices WHEN NEW.revoked=1 BEGIN DELETE FROM lan_pair_tickets WHERE tv_id=NEW.id; DELETE FROM pairs WHERE mobile_id=NEW.id OR tv_id=NEW.id; END;
-- A TV owns one pending programme page across all its paired phones. An idempotent retry never fires this trigger.
CREATE TRIGGER latest_tv_page AFTER INSERT ON pushes WHEN json_type(NEW.payload,'$.page')='object' BEGIN UPDATE pushes SET payload=NULL,status='replaced',lease_hash=NULL,lease_until=NULL,finished_at=NEW.created_at WHERE id<>NEW.id AND pair_id IN (SELECT id FROM pairs WHERE tv_id=(SELECT tv_id FROM pairs WHERE id=NEW.pair_id)) AND status IN ('queued','claimed') AND json_type(payload,'$.page')='object'; END;
