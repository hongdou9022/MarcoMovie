// Run from the repository root. Uses the existing in-process Worker harness and disposable D1 only.
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';
import {fixture, uid, media, tick, favorite, sqlLine} from '../../../web/tests/library-harness.mjs';

assert.ok(process.argv.length===2 || (process.argv.length===4 && process.argv[2]==='--web-root'),
  'Usage: node al14-capacity.mjs [--web-root path-to-local-worker-project]');
process.chdir(process.argv[3] ?? fileURLToPath(new URL('../../../web/', import.meta.url)));
const digestService = async () => createHash('sha256').update(await readFile('worker/src/library/service.ts')).digest('hex');
const serviceSha256 = await digestService();
const prior = JSON.parse(await readFile(new URL('./al14-evidence/al14-identity-capacity.json', import.meta.url), 'utf8'));
const root = '/api/v2/me/library/', schema = {'X-Library-Schema':'2'}, lineId = 'synthetic';
const kinds = ['android_phone', 'android_pad', 'android_tv'];
const episodes = 72, durationMs = 400_000;
const users = Array.from({length:10}, () => uid());

function check(result) {
  assert.equal(result.status, 200, JSON.stringify(result.data));
  return result.data;
}

function summarize(samples) {
  const sums = {requests:samples.length};
  for (const name of ['rows_read', 'rows_written', 'responseBytes'])
    sums[name] = samples.reduce((s,r) => s+r[name], 0);
  sums.maxStatements = Math.max(...samples.map(r => r.queries));
  assert.ok(sums.maxStatements <= 50);
  return sums;
}

function report(groups) {
  return Object.fromEntries(Object.entries(groups).map(([k,v]) => [k,summarize(v)]));
}

function bind(mediaId) {
  return {type:'source.bind', mediaId, mediaRevision:0, baseRevision:0, vodId:mediaId, lineId,
    editionId:'main', matchType:'confirmed', scope:{kind:'whole'}, evidence:['manual'], ruleVersion:1,
    mapping:{formatVersion:1, mode:'identity', segments:[], exceptions:[]}};
}

function history(mediaId, episodeId, baseRevision, source) {
  return {type:'history.update', mediaId, editionId:'main', lineId, episodeId, baseRevision, ...source};
}

async function session(x,user,groups) {
  await x.user('vip',user);
  const devices = await Promise.all(kinds.map(k => x.device(user,k)));
  let cursor=0, accepted=0;
  const seq=[0,0,0];
  async function write(idx, label, operations, {replay=false,sameRevision=false}={}) {
    const body={schemaVersion:2, cursor, deviceSeq:++seq[idx], batchId:uid(), operations};
    const post=() => x.request(root+'sync','POST',body,devices[idx],schema);
    const result = await post(), page = check(result);
    assert.equal(page.receipt.replayed,false);
    assert.equal(page.hasMore,false);
    assert.equal(page.nextCursor,cursor+(sameRevision?0:1));
    cursor=page.nextCursor;
    (groups[label]??=[]).push(result.measurement);
    accepted++;
    if (replay || accepted%50===0) {
      const retry=await post(), replayed=check(retry);
      assert.equal(replayed.receipt.replayed,true);
      assert.equal(replayed.nextCursor,cursor);
      assert.deepEqual(replayed.changes,page.changes);
      assert.equal(retry.measurement.rows_written,0);
      (groups.replay??=[]).push(retry.measurement);
    }
    return page;
  }
  return {devices,write, cursor:()=>cursor};
}

async function inspect(db) {
  const row=await db.prepare(`
    SELECT (SELECT count(*) FROM library_operations) receipts,
           (SELECT count(*) FROM library_orphans) orphans,
           sum(CASE WHEN kind='history' AND deleted=0 THEN 1 ELSE 0 END) history,
           sum(CASE WHEN kind='progress' AND deleted=0 THEN 1 ELSE 0 END) progress,
           count(*) entities, coalesce(sum(deleted),0) tombs,
           coalesce(sum(length(CAST(body AS BLOB))),0) bodyBytes,
           coalesce(sum(identity_size),0) extensions,
           (SELECT coalesce(sum(identity_bytes),0) FROM library_state) charged
    FROM library_entities`).all();
  const r=row.results[0];
  assert.equal(r.extensions,r.charged);
  return {allocatedBytes:row.meta.size_after,...r,history:r.history??0,progress:r.progress??0};
}

async function firstWatch(combined) {
  const x=await fixture({identityAccounts:users});
  try {
    const groups={};
    await sqlLine(x.db,lineId);
    await Promise.all(users.map(async (user,i)=>{
      const s=await session(x,user,groups), id=uid(), play=uid(), dev=i%2+1;
      const episode='s01-e001';
      const begin=[media(id),bind(id),history(id,episode,0,{sourceOpIndex:1})];
      const point=(rev,seq,pos,source)=>tick(id,play,rev,seq,pos,{episodeId:episode,durationMs,...source});
      if(combined) begin.push(point(0,1,2000,{sourceOpIndex:1}));
      const opened=await s.write(dev,'open',begin,{replay:true});
      const source={sourceId:opened.changes.find(c=>c.kind==='source').key,sourceRevision:opened.revision};
      if (!combined) await s.write(dev,'begin',[point(0,1,2000,source)]);
      const noop=await s.write(dev,'unchanged',[point(s.cursor(),2,2000,source)],{sameRevision:true});
      assert.deepEqual(noop.changes,[]);
      await s.write(dev,'pause',[point(s.cursor(),3,175000,source)]);
      const readback=check(await x.request(root+'snapshot','GET',undefined,s.devices[3-dev],schema));
      assert.equal(readback.changes.length,4);
      for (const change of readback.changes.filter(c=>['history','progress'].includes(c.kind))) {
        assert.equal(change.value.sourceId,source.sourceId);
        if(change.kind==='progress') assert.equal(change.value.positionMs,175000);
      }
    }));
    const db=await inspect(x.db);
    assert.equal(db.receipts,users.length*(combined?3:4));
    return {combined,requests:report(groups),db};
  } finally {await x.close();}
}

async function retention() {
  const x=await fixture({identityAccounts:users.slice(0,1)});
  try {
    await sqlLine(x.db,lineId);
    const groups={}, s=await session(x,users[0],groups);
    const samples={initial:await inspect(x.db)};
    for(let i=1;i<=220;i++) {
      const id=uid(), ptr={sourceOpIndex:1};
      const page=await s.write((i-1)%3,i===1?'promote':i<=200?'create':'evict',[
        media(id,'合成测试剧集 '+i), bind(id), history(id,'s01e02',0,ptr), tick(id,uid(),0,1,5000,ptr),
      ],{replay:i===1});
      assert.equal(page.changes.filter(c=>c.kind==='history'&&c.deleted).length,i>200?1:0);
      if ([1,100,200,201,220].includes(i)) {
        const r=await inspect(x.db);
        assert.deepEqual([r.history,r.progress,r.receipts,r.tombs],[Math.min(i,200),i,i,Math.max(i-200,0)]);
        samples[i]=r;
      }
    }
    // Advance only expiry metadata in this disposable fixture. No production clock or migration changes.
    await x.db.prepare('UPDATE library_operations SET expires=0').run();
    await x.db.prepare("UPDATE library_entities SET at=0 WHERE deleted=1").run();
    for(let i=1;i<=20;i++) {
      const r=await x.request('/_fixture_tick');
      check(r);
      (groups.maintenance??=[]).push(r.measurement);
      if ([1,2,3,20].includes(i)) {
        const m=await inspect(x.db);
        assert.deepEqual([m.history,m.progress,m.receipts,m.tombs,m.orphans],
          [200,220,Math.max(0,220-i*100),0,20-i]);
        samples['gc'+i]=m;
      }
    }
    const expired=await x.request(root+'sync','POST',{schemaVersion:2,cursor:0,operations:[]},s.devices[0],schema);
    assert.equal(expired.status,409);
    assert.equal(expired.data.error,'snapshot_required');
    let total=0, token='', pages=[];
    do {
      const result=await x.request(root+'snapshot?limit=100'+(token?'&page='+token:''),'GET',undefined,s.devices[0],schema);
      const p=check(result);
      pages.push(result.measurement);
      total+=p.changes.length;
      token=p.nextPage;
    } while(token);
    assert.equal(total,860);
    return {samples,requests:report(groups),afterGcSnapshot:{entities:total,...summarize(pages)}};
  } finally {await x.close();}
}

// An eight-hour short-episode sensitivity run. Each device plays 24 previously unseen episodes.
// Separate, paired and triplet requests represent different arrival patterns, not live client rates.
async function exercise(x,user,mode,events,other) {
  const s=await session(x,user,events), id=uid();
  const seed=await s.write(0,'setup',[media(id), bind(id), favorite(id)],{replay:true});
  const src={sourceId:seed.changes.find(c=>c.kind==='source').key,sourceRevision:seed.revision};
  let historyRev=0;
  for(let d=0;d<3;d++) {
    const dev=s.devices[d];
    const sample=(label,r)=>{
      (other[label]??=[]).push(r.measurement);
      return check(r);
    };
    sample('capabilities',await x.request('/api/v2/me/capabilities','GET',undefined,dev));
    sample('state',await x.request(root+'state','GET',undefined,dev,schema));
    sample('snapshot',await x.request(root+'snapshot?limit=100','GET',undefined,dev,schema));
    sample('empty',await x.request(root+'sync','POST',{schemaVersion:2,cursor:s.cursor(),operations:[]},dev,schema));
    check(await x.request('/api/v2/me/settings/bootstrap','POST',{fields:{}},dev));
    sample('settings',await x.request('/api/v2/me/settings/'+dev.kind,'GET',undefined,dev));
    if(d===2) assert.equal(sample('claim',await x.request('/api/v2/pushes/claim','POST',{},dev)).message,null);
    let end;
    for(let j=1;j<=episodes/3;j++) {
      const n=d*(episodes/3)+j, episodeId='s01-e'+String(n).padStart(3,'0'), play=uid();
      const point=(rev,seq,pos)=>tick(id,play,rev,seq,pos,{episodeId,durationMs,...src});
      const h=history(id,episodeId,historyRev,src), p=point(0,1,2000);
      if (mode==='transition'&&end) {
        await s.write(d,'transition',[end,h,p]);
        historyRev=s.cursor();
      } else {
        if(end) await s.write(d,'complete',[end]);
        if (mode==='separate') {
          await s.write(d,'history',[h]);
          historyRev=s.cursor();
          await s.write(d,'begin',[p]);
        } else {
          await s.write(d,'pair',[h,p]);
          historyRev=s.cursor();
        }
      }
      if(n%9===0) await s.write(d,'pause',[point(s.cursor(),2,175000)]);
      end=point(s.cursor(),n%9===0?3:2,durationMs);
      end.type='progress.complete';
      delete end.intent;
    }
    await s.write(d,'complete',[end]);
  }
  const end=check(await x.request(root+'snapshot?limit=100','GET',undefined,s.devices[0],schema));
  assert.equal(end.hasMore,false);
  const completed=end.changes.filter(c=>c.kind==='progress'&&c.value.completed&&c.value.positionMs===durationMs);
  assert.equal(new Set(completed.map(c=>c.value.episodeId)).size,episodes);
  assert.equal(end.changes.find(c=>c.kind==='history').value.episodeId,'s01-e072');
}

async function run(mode) {
  const x=await fixture({identityAccounts:users});
  try {
    const events={},other={};
    await sqlLine(x.db,lineId);
    await Promise.all(users.map(user=>exercise(x,user,mode,events,other)));
    const db=await inspect(x.db);
    const {setup,replay,...play}=events;
    const measured=summarize(Object.values(play).flat());
    assert.equal(db.receipts,measured.requests+setup.length);
    assert.equal(db.progress,episodes*users.length);
    // Retain the prior AL14 optional activity weights. Playback and pause costs use only this run.
    const extra={favorite_remove:10,favorite_restore:10,takeover:10,v2_first_profiles_10:50,bind_evidence:30,mapping_update:10};
    const auxiliaryWrites=Object.entries(extra).reduce((n,[k,v])=>n+v*prior.routeMetrics[k].rows_written.mean,0);
    const batches=measured.requests+Object.values(extra).reduce((a,b)=>a+b,0);
    const projected=measured.rows_written+auxiliaryWrites+2*batches+20;
    const libraryRequests=batches+Math.ceil(.02*batches)+350+30; // replay, empty delta, state
    const siteRequests=2197+2620+libraryRequests; // fixed non-viewing, TV foreground claim assumptions
    return {mode,measured,requests:report(events),control:report(other),db,
      modeled:{auxiliaryWrites,acceptedBatches:batches,libraryRequests,siteRequests,
        libraryWrites:projected,deltaTo20000:projected-20000}};
  } finally {await x.close();}
}

const coldStart=[await firstWatch(false),await firstWatch(true)];
const historyMetrics=await retention();
const modes=[];
for (const mode of ['separate','pair','transition']) modes.push(await run(mode));
assert.equal(await digestService(),serviceSha256,'Worker changed during the run');
console.log(JSON.stringify({scope:'Local Worker + synthetic D1. No cloud CPU, billing or observed client ratios.',
  serviceSha256,coldStart,history:historyMetrics,modes},null,2));
