package main

import (
	"context"
	"database/sql"
	"log"
	"time"
)

// Errors remain retryable in the durable outbox. Do not log third-party URLs.
func work(label string, fn func()) (ok bool) {
	defer func() {
		if err := recover(); err != nil {
			log.Printf("%s failed: %T", label, err)
		}
	}()
	fn()
	return true
}

func (s *Server) fetchNext() bool {
	job := one(s.DB, "SELECT id,entity FROM outbox WHERE kind='fetch' AND status='pending' AND due_at<=? ORDER BY due_at LIMIT 1", now())
	if job == nil {
		return false
	}
	rid := str(job["entity"])
	ok := work("feed refresh", func() { s.runFetch(rid) })
	transaction(s.DB, func(tx *sql.Tx) {
		if !ok {
			r := one(tx, "SELECT attempts,status FROM runs WHERE id=?", rid)
			if r != nil && r["status"] != "success" && r["status"] != "stale" {
				if num(r["attempts"]) < 4 {
					exec(tx, "UPDATE outbox SET due_at=? WHERE id=?", now()+30000, job["id"])
					return
				}
				exec(tx, "UPDATE runs SET status='dead',error=coalesce(error,'feed_refresh_failed') WHERE id=?", rid)
			}
		}
		exec(tx, "DELETE FROM outbox WHERE id=?", job["id"])
	})
	return true
}
func (s *Server) publishDue() {
	for _, job := range rows(s.DB, `SELECT DISTINCT entity FROM outbox o JOIN targets t ON t.id=o.entity
 WHERE kind='publish' AND status='pending' AND t.due_at<=? LIMIT 100`, now()) {
		work("subscription publish", func() { transaction(s.DB, func(tx *sql.Tx) { publish(tx, str(job["entity"]), false) }) })
	}
}
func (s *Server) cleanup(ms int64) {
	transaction(s.DB, func(tx *sql.Tx) {
		exec(tx, `DELETE FROM snapshots WHERE rowid IN (
   SELECT s.rowid FROM snapshots s LEFT JOIN targets t ON t.id=s.target_id
   WHERE s.created_at<? AND (t.id IS NULL OR
   (t.id LIKE 'user:%' AND NOT EXISTS(SELECT 1 FROM users WHERE id=substr(t.id,6))) OR
   (s.revision<>t.published AND s.revision<>t.revision AND
    s.revision IS NOT (SELECT max(p.revision) FROM snapshots p
     WHERE p.target_id=t.id AND p.revision<t.published)))
   ORDER BY s.created_at LIMIT 256)`, ms-dayMS)
		exec(tx, `DELETE FROM catalog_chunks WHERE object_key IN (
   SELECT c.object_key FROM catalog_chunks c WHERE part=0 AND created_at<?
   AND object_key GLOB 'snapshots/*' AND NOT EXISTS(SELECT 1 FROM snapshots s WHERE s.object_key=c.object_key)
   ORDER BY created_at LIMIT 256)`, ms-dayMS)
		exec(tx, `DELETE FROM catalog_chunks WHERE object_key IN (
   SELECT object_key FROM catalog_chunks WHERE part=0 AND created_at<?
   AND object_key GLOB 'feed-cache/*' ORDER BY created_at LIMIT 256)`, ms-7*dayMS)
	})
}
func (s *Server) background(ctx context.Context) {
	// Network I/O must never stall publication or the five-minute maintenance job.
	finished := make(chan struct{})
	go func() {
		defer close(finished)
		for ctx.Err() == nil {
			more := false
			work("fetch queue", func() { more = s.fetchNext() })
			if !more {
				select {
				case <-ctx.Done():
					return
				case <-time.After(300 * time.Millisecond):
				}
			}
		}
	}()
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	// Updates have their own five-minute timer. Slow GitHub responses must
	// never delay publication, feed collection or library maintenance.
	updateDone := make(chan struct{})
	go func() {
		defer close(updateDone)
		timer := time.NewTicker(5 * time.Minute)
		defer timer.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-timer.C:
				work("release check", func() { s.checkUpdates(ctx, -1) })
			}
		}
	}()
	maintenance := time.NewTicker(5 * time.Minute)
	defer maintenance.Stop()
	day := feedBusinessDay(now())
	for {
		select {
		case <-ctx.Done():
			<-finished
			<-updateDone
			return
		case <-tick.C:
			work("publication queue", s.publishDue)
			ms := now()
			if next := feedBusinessDay(ms); next != day {
				if work("daily maintenance", func() { s.daily(ms); s.cleanup(ms) }) {
					day = next
				}
			}
		case <-maintenance.C:
			ms := now()
			work("device cleanup", func() { s.expire(ms) })
			work("library maintenance", func() { s.maintainLibrary(ms) })
		}
	}
}
