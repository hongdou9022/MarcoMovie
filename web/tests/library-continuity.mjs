import assert from 'node:assert/strict';
import {fixture, uid, media, favorite, tick} from './library-harness.mjs';

function expect(reply, status = 200, reason) {
  assert.equal(reply.status, status, JSON.stringify(reply.data));
  if (reason) assert.equal(reply.data.reason ?? reply.data.error, reason);
  return reply.data;
}

async function exercise(schemaVersion) {
  const account = uid(), other = uid();
  const x = await fixture({deferIdentity: schemaVersion === 1, identityAccounts: [account, other]});
  try {
    const phone = await x.device(await x.user('vip', account));
    const tv = await x.device(account, 'android_tv');
    const unrelated = await x.device(await x.user('vip', other));
    const headers = {'X-Library-Schema': String(schemaVersion)};
    const read = async (d, action) =>
      expect(await x.request('/api/v2/me/library/' + action, 'GET', undefined, d, headers));
    const state = d => read(d, 'state');
    const snapshot = d => read(d, 'snapshot');
    async function write(device, ...operations) {
      const {revision, deviceSeq} = await state(device);
      return x.send(device, {schemaVersion, cursor: revision, deviceSeq: deviceSeq + 1, batchId: uid(), operations});
    }
    const pending = async () => (await x.db.prepare(
      'SELECT media FROM library_orphans WHERE user_id=? ORDER BY media'
    ).bind(account).all()).results.map(row => row.media);
    const id = uid(), sid = uid(), a = uid(), b = uid();
    const history = (mediaId, baseRevision = 0) => ({
      type: 'history.update', baseRevision, mediaId, editionId: 'main', episodeId: 's01e02', lineId: null
    });
    const seed = expect(await write(phone, media(id), favorite(id), history(id), tick(id, sid, 0, 1, 5000)));
    expect(await write(unrelated, media(id), favorite(id), media(a), favorite(a)));
    const otherBefore = await snapshot(unrelated);
    const f = seed.revision;
    const removed = expect(await write(tv, favorite(id, 'remove', f)));
    // A delayed add from before the deletion cannot resurrect it. Nor may
    // the valid progress in the same batch commit or advance this phone.
    const before = await state(phone);
    expect(await write(phone, tick(id, sid, f, 2, 10000),
      {...favorite(id), observedRevision: f}), 409, 'deleted');
    assert.deepEqual(await state(phone), before);
    assert.equal((await snapshot(tv)).changes.find(c => c.kind === 'progress').value.positionMs, 5000);
    const restored = expect(await write(phone, favorite(id, 'add', removed.revision)));
    expect(await write(tv, {...favorite(id, 'remove', f), observedRevision: f}), 409, 'base_mismatch');
    assert.equal((await state(tv)).counts.favorites, 1);
    assert.deepEqual(await pending(), [], 'history and progress still reference the removed favorite');
    console.log('PASS v' + schemaVersion + ' offline favorite, newer re-add, atomic failure and intact device sequence');

    // A missing duration inherits the known one, even on a new connection.
    const bad = tick(id, sid, f, 2, 2700001, {durationMs: null});
    expect(await write(phone, favorite(id, 'remove', restored.revision), bad), 409, 'duration_mismatch');
    assert.equal((await state(tv)).counts.favorites, 1);
    const valid = expect(await write(phone, {...bad, positionMs: 10000}));
    assert.equal(valid.changes.find(c => c.kind === 'progress').value.durationMs, 2700000);
    console.log('PASS v' + schemaVersion + ' omitted duration cannot store an impossible resume point');

    // A large clear should queue exactly the two titles losing their last
    // reference. The other account intentionally uses the same media key.
    const kept = Array.from({length: 24}, () => uid());
    for (let i = 0; i < kept.length; i += 2) {
      expect(await write(tv, ...kept.slice(i, i + 2).flatMap(m =>
        [media(m), favorite(m), history(m), tick(m, uid(), 0, 1, 5000)])));
    }
    const last = expect(await write(phone, media(a), history(a), media(b), tick(b, uid(), 0, 1, 12000)));
    const cleared = expect(await write(tv, {type:'history.clear', baseRevision:last.revision, clearProgress:true}));
    assert.deepEqual(await pending(), [a, b].sort());
    assert.deepEqual((await state(tv)).counts, {favorites:25, pinnedFavorites:0, history:0, progress:0});
    expect(await write(phone, {...history(id, f), observedRevision:last.revision}), 409, 'cleared');
    expect(await write(phone, tick(id, sid, valid.revision, 3, 18000, {observedRevision:last.revision})), 409, 'cleared');
    for (let i = 0; i < 2; i++) expect(await x.request('/_fixture_tick'));
    assert.deepEqual(await pending(), []);
    const rows = (await snapshot(tv)).changes;
    assert.equal(rows.filter(c => c.kind === 'media').length, 25);
    assert.ok(!rows.some(c => c.key === a || c.key === b));
    assert.ok((await state(phone)).revision > cleared.revision);
    assert.deepEqual(await snapshot(unrelated), otherBefore);
    // A retained favorite now loses its last reference via a single edit.
    // If the user changes their mind before maintenance, GC must re-check it.
    expect(await write(phone, favorite(id, 'remove', restored.revision)));
    assert.deepEqual(await pending(), [id]);
    const addedBack = expect(await write(tv, favorite(id)));
    expect(await x.request('/_fixture_tick'));
    assert.deepEqual(await pending(), []);
    assert.equal((await state(phone)).revision, addedBack.revision);
    assert.equal((await state(phone)).counts.favorites, 25);
    console.log('PASS v' + schemaVersion + ' clearing 27 titles queues only 2 orphans, stale events blocked, account isolated');

    if (schemaVersion === 2) {
      const strong = {externalIds: {tmdb:'101'}, profile: {idProvenance: {tmdb: {type:'series', method:'manual'}}}};
      const first = uid(), missingId = uid(), missingSeason = uid();
      const seed = expect(await write(phone, {...media(first), ...strong}, favorite(first), media(missingId), favorite(missingId)));
      const edit = {...media(missingId), baseRevision:seed.revision, season:null, ...strong};
      expect(await write(tv, edit), 409, 'identity_already_bound');
      const partial = expect(await write(phone, {...media(missingSeason), ...strong, season:null}, favorite(missingSeason)));
      const complete = {...media(missingSeason), baseRevision:partial.revision};
      const blocked = expect(await write(tv, complete), 409, 'identity_already_bound');
      assert.equal(blocked.current.mediaId, first);
      const secondSeason = expect(await write(tv, {...complete, season:2}));
      const result = secondSeason.changes.find(c => c.key === missingSeason).value;
      assert.equal(result.season, 2);
      assert.deepEqual(result.externalIds, strong.externalIds);
      expect(await write(unrelated, {...media(first), ...strong}, favorite(first)));
      console.log('PASS v2 retained season and retained ID prevent duplicate titles, separate seasons and accounts allowed');
    }
  } finally {
    await x.close();
  }
}

export async function continuity() {
  for (const version of [1, 2]) await exercise(version);
}
if (process.argv[1]?.endsWith('library-continuity.mjs')) await continuity();
