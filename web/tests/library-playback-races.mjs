import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {fixture, sqlLine, uid} from './library-harness.mjs';

// Exercise the real Worker with an allowlisted, synthetic v2 account on two devices.
export async function playbackRaces() {
  const user = uid();
  let next;
  const x = await fixture({identityAccounts: [user], afterReceiptRead: async () => {
    const action = next;
    next = undefined;
    await action?.();
    return new Response(null, {status: 204});
  }});
  try {
    await exercise(x, user, action => { next = action; });
  } finally {
    await x.close();
  }
}

async function exercise(x, user, onRead) {
  const {firstWatch} = JSON.parse(await readFile('contracts/fixtures/library-sync-v2.json', 'utf8'));
  const [, binding, history, initial] = firstWatch.operations;
  await sqlLine(x.db, binding.lineId);
  const pad = await x.device(await x.user('vip', user));
  const tv = await x.device(user, 'android_tv');
  const root = '/api/v2/me/library/', headers = {'X-Library-Schema': '2'};
  const get = (d, path) => x.request(root + path, 'GET', undefined, d, headers);
  const send = (d, body) => x.request(root + 'sync', 'POST', body, d, headers);
  // Commit one copy after another has missed its receipt, but before it reads the entity.
  async function overlap(d, body, heldBody = body, afterCommit) {
    let committed;
    onRead(async () => {
      committed = await send(d, body);
      await afterCommit?.();
    });
    const held = await send(d, heldBody);
    assert.ok(committed, 'the duplicate request must reach the receipt barrier');
    return [committed, held];
  }
  function ok(r) {
    assert.equal(r.status, 200, JSON.stringify(r.data));
    return r.data;
  }
  function refused(r, reason) {
    assert.equal(r.status, 409, JSON.stringify(r.data));
    assert.equal(r.data.reason ?? r.data.error, reason);
  }
  const state = async d => ok(await get(d, 'state'));
  const snapshot = async d => ok(await get(d, 'snapshot'));
  async function batch(d, ...operations) {
    const {revision, deviceSeq} = await state(d);
    return {schemaVersion: 2, cursor: revision, deviceSeq: deviceSeq + 1, batchId: uid(), operations};
  }
  const seed = ok(await send(pad, firstWatch));
  const source = seed.changes.find(c => c.kind === 'source');
  const ptr = {sourceId: source.key, sourceRevision: source.revision};
  const at = (episodeId, playSessionId, baseRevision, sessionSeq, positionMs, intent = 'tick') => ({
    ...initial, sourceOpIndex: undefined, ...ptr, episodeId, playSessionId, baseRevision, sessionSeq, positionMs, intent
  });
  const hist = (episodeId, baseRevision) => ({...history, sourceOpIndex: undefined, ...ptr, episodeId, baseRevision});
  const e5 = initial.episodeId, e6 = 's02-e006', e7 = 's02-e007';
  const tvSession = uid();
  const late = await batch(pad, hist(e6, seed.revision), at(e5, initial.playSessionId, seed.revision, 2, 90000));
  const takeover = at(e5, tvSession, seed.revision, 1, initial.positionMs, 'takeover');
  const taken = ok(await send(tv, await batch(tv, takeover)));
  const rewind = at(e5, tvSession, taken.revision, 2, 8000, 'seek');
  const sought = ok(await send(tv, await batch(tv, rewind)));
  const before = await snapshot(pad);
  refused(await send(pad, late), 'stale_session');
  refused(await send(tv, await batch(tv, at(e5, tvSession, taken.revision, 3, 120000))), 'intent_changed');
  assert.deepEqual(await snapshot(tv), before);
  assert.equal((await state(pad)).deviceSeq, firstWatch.deviceSeq);
  assert.equal((await state(tv)).deviceSeq, 2);
  assert.equal(before.changes.find(c => c.kind === 'progress').value.positionMs, rewind.positionMs);
  assert.equal(before.changes.find(c => c.kind === 'history').value.episodeId, e5);
  console.log('PASS v2 takeover + rewind reject delayed events atomically, without consuming either sequence');

  // Two new sessions race for exactly the same observed point. Neither device is privileged.
  const devices = [pad, tv];
  const contenders = await Promise.all(devices.map(d =>
    batch(d, at(e5, uid(), sought.revision, 1, rewind.positionMs, 'takeover'))));
  const results = await Promise.all(devices.map((d, i) => send(d, contenders[i])));
  assert.deepEqual(results.map(r => r.status).sort(), [200, 409]);
  const winner = results.findIndex(r => r.status === 200);
  refused(results[1 - winner], 'base_mismatch');
  const acquired = ok(results[winner]).receipt;
  assert.equal(acquired.appliedRevision, sought.revision + 1);
  const owner = (await snapshot(tv)).changes.find(c => c.kind === 'progress').value;
  assert.equal(owner.playSessionId, contenders[winner].operations[0].playSessionId);
  assert.equal(owner.positionMs, rewind.positionMs);
  assert.equal((await state(devices[1 - winner])).deviceSeq, contenders[1 - winner].deviceSeq - 1);
  console.log('PASS v2 simultaneous takeover has a single winner and preserves the observed position');

  const a = uid(), b = uid();
  const episode6 = await batch(pad, at(e6, a, 0, 1, 4000));
  const episode7 = await batch(tv, at(e7, b, 0, 1, 5000));
  const starts = (await Promise.all([send(pad, episode6), send(tv, episode7)])).map(ok);
  const [r6, r7] = starts.map(r => r.receipt.appliedRevision);
  assert.deepEqual([r6, r7].sort((l, r) => l - r), [acquired.appliedRevision + 1, acquired.appliedRevision + 2]);
  const offline = await batch(pad, at(e6, a, r6, 2, 57000));
  const online = ok(await send(tv, await batch(tv, at(e7, b, r7, 2, 62000))));
  assert.ok(online.revision > offline.cursor);
  // The first reply was lost. A duplicate may not create a second revision or touch the other episode.
  const deliveries = await overlap(pad, offline);
  const retries = deliveries.map(ok);
  assert.deepEqual(retries.map(r => r.receipt.replayed), [false, true]);
  assert.equal(deliveries[1].measurement.rows_written, 0);
  for (const r of retries) assert.equal(r.receipt.appliedRevision, online.revision + 1);
  const end = await state(pad);
  assert.equal(end.deviceSeq, offline.deviceSeq);
  assert.equal(end.revision, online.revision + 1);
  assert.equal(end.counts.progress, 3);
  const latest = await snapshot(tv);
  const positions = latest.changes.filter(c => c.kind === 'progress').map(c => c.value);
  assert.deepEqual(Object.fromEntries(positions.map(p => [p.episodeId, p.positionMs])),
    {[e5]: rewind.positionMs, [e6]: 57000, [e7]: 62000});
  assert.ok(positions.every(p => p.sourceId === source.key && p.sourceRevision === source.revision));
  assert.deepEqual(await snapshot(pad), latest);
  console.log('PASS v2 distinct episodes converge across devices, duplicate offline delivery commits once');

  const old = await send(pad, firstWatch);
  const replay = ok(old);
  assert.equal(old.measurement.rows_written, 0);
  assert.equal(replay.receipt.replayed, true);
  assert.equal(replay.receipt.appliedRevision, seed.revision);
  assert.equal(replay.revision, end.revision);
  refused(await send(pad, {...offline, operations: [at(e6, a, r6, 2, 99000)]}), 'batch_reused');
  assert.deepEqual(await state(pad), end);
  assert.deepEqual(await snapshot(tv), latest);
  console.log('PASS v2 old receipt returns original applied revision and rejects changed payload');

  // Send the completion alongside the actual next start, then retry the entire transition.
  const e8 = 's02-e008';
  const done = at(e7, b, online.revision, 3, initial.durationMs);
  delete done.intent;
  const transition = await batch(tv, {...done, type: 'progress.complete'}, hist(e8, seed.revision),
    at(e8, uid(), 0, 1, 1500));
  const changed = {...transition, operations: transition.operations.map((op, i) => i === 2 ? {...op, positionMs: 7000} : op)};
  const [applied, reused] = await overlap(tv, transition, changed);
  const next = ok(applied);
  refused(reused, 'batch_reused');
  assert.equal(next.revision, end.revision + 1);
  assert.equal(next.changes.length, 3);
  assert.ok(next.changes.every(c => c.revision === next.revision && c.value.sourceId === source.key));
  const retry = await send(tv, transition);
  assert.deepEqual(ok(retry).receipt, {...next.receipt, replayed: true});
  assert.equal(retry.measurement.rows_written, 0);
  const delayed = at(e7, b, online.revision, 4, 80000);
  refused(await send(tv, await batch(tv, delayed)), 'intent_changed');
  const after = await snapshot(pad);
  assert.equal(after.revision, next.revision);
  assert.equal(after.changes.find(c => c.kind === 'history').value.episodeId, e8);
  const progress = id => after.changes.find(c => c.kind === 'progress' && c.value.episodeId === id).value;
  assert.equal(progress(e7).completed, true);
  assert.equal(progress(e7).positionMs, initial.durationMs);
  assert.equal(progress(e8).completed, false);
  assert.equal(progress(e8).positionMs, 1500);
  assert.equal((await state(tv)).deviceSeq, transition.deviceSeq);
  console.log('PASS v2 completion + actual next start in one revision, replay writes zero D1 rows');

  // The TV can report the same position with a new sequence. This advances
  // stale-event protection without rewriting the snapshot visible to the pad.
  const samePosition = await batch(tv, at(e8, progress(e8).playSessionId, next.revision, 8, 1500));
  const unchanged = ok(await send(tv, samePosition));
  assert.equal(unchanged.revision, next.revision);
  assert.deepEqual(unchanged.changes, []);
  assert.deepEqual(await snapshot(pad), after);
  const behind = await batch(tv, at(e8, progress(e8).playSessionId, next.revision, 7, 7000));
  refused(await send(tv, behind), 'stale_session');
  assert.equal((await state(tv)).deviceSeq, samePosition.deviceSeq);
  assert.deepEqual(await snapshot(pad), after);
  console.log('PASS v2 equal-position ticks reject stale updates and preserve the peer snapshot');

  const expiry = await batch(pad, at(e6, a, progress(e6).intentRevision, 3, 63000));
  const [accepted, expired] = await overlap(pad, expiry, expiry, () =>
    x.db.prepare('UPDATE library_operations SET expires=0 WHERE user_id=? AND device_id=? AND batch_id=?')
      .bind(user, pad.id, expiry.batchId).run());
  ok(accepted);
  refused(expired, 'sequence_replayed');
  assert.ok(!expired.data.receipt);
  assert.equal((await state(pad)).deviceSeq, expiry.deviceSeq);
  console.log('PASS v2 expired overlapping receipt preserves device sequence');

  const resume = await batch(tv, at(e8, progress(e8).playSessionId, next.revision, 9, 7000));
  const [written, denied] = await overlap(tv, resume, resume, () =>
    x.db.prepare('UPDATE sessions SET revoked=1 WHERE id=?').bind(tv.sid).run());
  const resumed = ok(written).changes.find(c => c.kind === 'progress' && c.value.episodeId === e8);
  assert.equal(resumed.value.sessionSeq, 9);
  assert.equal(resumed.value.positionMs, 7000);
  assert.equal(denied.status, 401);
  assert.equal(denied.data.error, 'unauthenticated');
  assert.ok(!denied.data.receipt);
  console.log('PASS v2 revoked device cannot replay an overlapping request');
}

if (process.argv[1]?.endsWith('library-playback-races.mjs')) await playbackRaces();
