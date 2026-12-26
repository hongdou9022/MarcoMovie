// Offline SQLite fixtures, constructed only from this run's stopped smoke server.
import assert from 'node:assert/strict';
import { createCipheriv, createHash, randomBytes } from 'node:crypto';
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const sql = join(import.meta.dirname, '../web/migrations');
const files = readdirSync(sql).filter(n => /^\d{4}_.*\.sql$/.test(n)).sort();
const scripts = files.map(name => [name, readFileSync(join(sql, name), 'utf8').replaceAll('\r\n','\n')]);
const history = scripts.map(([name, body]) => name + ':' + sha(body));
// Freeze the original 17 file names and LF checksums independently of Go startup.
assert.equal(sha(history.filter(line => line.slice(0,4) <= '0015').join('\n')),
  '61f0143bbf0f93b14872be919da60a2d41d8d03128663848fdd91bb9be84d894');
const keys = dir => JSON.parse(readFileSync(join(dir,'secrets.json'), 'utf8'));
const database = dir => join(dir,'cloudtv.sqlite');
const rows = (db, query) => db.prepare(query).all().map(row => Object.values(row));

export function fingerprints(dir) {
  return readdirSync(dir).sort().map(name => [name, sha(readFileSync(join(dir,name)))]);
}

// Simulate a provider confirmation already stored by the old process. The real
// handler must decrypt the envelope and apply it exactly once after restart.
function confirmedGrant(db, key) {
  const [[user, family, revision]] = rows(db, 'SELECT s.user_id,s.family,d.revision FROM sessions s JOIN account_drive_settings d USING(user_id) WHERE s.device_id IS NULL');
  const id = randomBytes(32).toString('hex'), expires = Date.now() + 180000;
  const credential = randomBytes(20).toString('hex');
  const context = JSON.stringify(['drive-qr-v1', user, family, id, '123', expires, true]);
  const iv = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', Buffer.from(key,'base64'), iv);
  cipher.setAAD(Buffer.from(JSON.stringify(['drive-settings-v1', context, revision])));
  const encrypted = Buffer.concat([cipher.update(JSON.stringify({status:'confirmed', credential})),
    cipher.final(), cipher.getAuthTag()]);
  db.prepare("INSERT INTO drive_qr_sessions VALUES(?,?,?,'123',?,?,0,'confirmed',?)")
    .run(user, family, id, revision, expires, iv.toString('base64') + '.' + encrypted.toString('base64'));
  return {id, credential};
}

export function legacy(dir, fresh, version) {
  const old = version === '0013';
  const secrets = keys(fresh);
  if (old) delete secrets.DRIVE_KEY;
  writeFileSync(join(dir,'secrets.json'), JSON.stringify(secrets), {mode:0o600});
  const db = new DatabaseSync(database(dir));
  try {
    db.exec('CREATE TABLE go_migrations(name TEXT PRIMARY KEY, checksum TEXT NOT NULL)');
    const names = files.filter(name => name.slice(0,4) <= '0011');
    names.push('0012_tv_login.sql','0013_lan_pairs.sql');
    if (!old) names.push('0012_drive_settings.sql','0013_drive_qr.sql','0014_admin_web_only.sql','0015_line_recycle.sql');
    const source = new Map(scripts);
    for (const name of names) {
      db.exec(source.get(name));
      db.prepare('INSERT INTO go_migrations VALUES(?,?)').run(name, sha(source.get(name)));
    }
    db.prepare('ATTACH DATABASE ? AS fresh').run(database(fresh));
    const tables = ['bootstrap','users','devices','sessions','settings_roots','client_settings',
      'account_media_settings','lines','feed_tokens'];
    if (!old) tables.push('account_drive_settings','recycled_lines');
    for (const table of tables) db.exec('INSERT INTO main.' + table + ' SELECT * FROM fresh.' + table);
    const adminToken = randomBytes(32).toString('hex');
    db.exec("INSERT INTO devices(id,user_id,installation,kind,last_seen) SELECT 'old-tv',id,'legacy','android_tv',0 FROM users WHERE role='admin'");
    db.prepare("INSERT INTO sessions SELECT 'old-tv',user_id,id,'legacy',1,?,'legacy','legacy',?,?,0 FROM devices WHERE id='old-tv'")
      .run(sha(adminToken), Date.now()+900000, Date.now()+900000);
    const sites = rows(db, 'SELECT id,payload FROM main.lines ORDER BY ordinal,id')
      .map(([id, payload]) => ({...JSON.parse(payload), key:'ct_' + id}));
    assert.equal(sites.length, 2);
    const body = JSON.stringify({sites, lives:[], parses:[]});
    db.exec("INSERT INTO targets(id,revision,published) VALUES('default',8,8)");
    db.prepare("INSERT INTO catalog_chunks VALUES('snapshots/legacy',0,1,?,?)").run(body, Date.now());
    db.prepare("INSERT INTO snapshots VALUES('default',8,'snapshots/legacy',?,?)").run(sha(body), Date.now());
    const qr = old ? null : confirmedGrant(db, secrets.DRIVE_KEY);
    return {secrets, adminToken, qr, body};
  } finally {
    db.close();
  }
}

export function verifyUpgrade(dir, before, revision) {
  const after = keys(dir);
  for (const [name, key] of Object.entries(before.secrets)) assert.ok(after[name] === key, name + ' changed');
  assert.equal(new Set(Object.values(after)).size, 5);
  assert.equal(Buffer.from(after.DRIVE_KEY, 'base64').length, 32);
  const db = new DatabaseSync(database(dir), {readOnly:true});
  try {
    assert.deepEqual(rows(db,'PRAGMA integrity_check'), [['ok']]);
    assert.deepEqual(rows(db,'PRAGMA foreign_key_check'), []);
    assert.deepEqual(rows(db,'SELECT name,checksum FROM go_migrations ORDER BY name').map(r => r.join(':')), history);
    assert.deepEqual(rows(db,'SELECT name FROM go_upgrades'), [['admin-web-and-playback-v1']]);
    assert.deepEqual(rows(db,'SELECT id FROM sessions WHERE revoked=1'), [['old-tv']]);
    assert.deepEqual(rows(db,'SELECT id FROM devices WHERE revoked=1'), [['old-tv']]);
    assert.deepEqual(rows(db,"SELECT body FROM catalog_chunks WHERE object_key='snapshots/legacy'"), [[before.body]]);
    assert.deepEqual(rows(db,"SELECT revision,published FROM targets WHERE id='default'"), [[revision,revision]]);
    assert.deepEqual(rows(db,"SELECT revision FROM snapshots WHERE target_id='default' ORDER BY revision"), [[8],[9]]);
    assert.deepEqual(rows(db,"SELECT id FROM outbox WHERE kind='publish'"), []);
    assert.deepEqual(rows(db,'SELECT id FROM drive_qr_sessions'), []);
  } finally {
    db.close();
  }
}
