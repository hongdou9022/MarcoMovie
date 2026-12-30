// Isolated v2 sessions. Compile each native editor and playback projection from its own source tree.
import assert from 'node:assert/strict';
import {androidLibrary} from './android-library-source.mjs';
import {spawnSync} from 'node:child_process';
import {delimiter, join, resolve} from 'node:path';
import {mkdtempSync, writeFileSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {fixture, media, favorite, uid, sqlLine} from './library-harness.mjs';

const work = mkdtempSync(join(tmpdir(), 'al14-source-'));
function run(cmd, args, input) {
  const r = spawnSync(cmd, args, {encoding:'utf8', input, timeout:30000});
  if (r.error) throw r.error;
  assert.equal(r.status, 0, r.stderr);
  return r.stdout;
}
function compile(platform) {
  const phone = platform === 'mobile', dir = join(work, platform);
  const {pkg, src, jar} = androidLibrary(platform);
  const scope = phone ? 'MobileEpisodeScope' : 'TvSourceEdition';
  const edit = phone ? 'MobileSourceRules' : 'TvSourceEdit';
  const driver = join(work, 'ScopeBridge.java');
  const split = phone
    ? 'MobileSourceRules.split(s,new JSONObject[]{a,b},"absolute",new String[]{"1-12 1 1","13-24 2 1"}).put("observedRevision",rev)'
    : `TvSourceEdit.split(s,rev,new JSONArray()
         .put(TvSourceEdit.part(a,TvSourceEdit.absolute(1,12),TvSourceEdit.linear(1,12,1,1)))
         .put(TvSourceEdit.part(b,TvSourceEdit.absolute(13,24),TvSourceEdit.linear(13,24,2,1))))`;
  const map = phone
    ? 'MobileSourceRules.map(s,b,"13-23 2 1","24 s02-e015").put("observedRevision",rev)'
    : `TvSourceEdit.map(s,b,rev,TvSourceEdit.linear(13,23,2,1).put("exceptions",
       new JSONArray().put(new JSONObject().put("from","24").put("to","s02-e015"))))`;
  const project = phone
    ? 'MobileEpisodeScope.target(s,MobileEpisodeScope.coordinate(row),MobileEpisodeScope.nice(label,legacy))'
    : 'TvSourceEdition.resolve(s,TvSourceEdition.sourceKey(row),TvSourceEdition.canonical(label,legacy))';
  writeFileSync(driver, `package ${pkg};
import org.json.*;
class ScopeBridge {
  public static void main(String[] args) throws Exception {
    JSONObject v=new JSONObject(new String(System.in.readAllBytes(),"UTF-8"));
    JSONObject s=v.getJSONObject("source"),a=v.optJSONObject("first"),b=v.optJSONObject("second");
    long rev=v.optLong("cursor");
    if(args[0].equals("split")){System.out.println(${split});return;}
    if(args[0].equals("map")){System.out.println(${map});return;}
    JSONObject result=new JSONObject();
    for(int i=1;i<=25;i++){
      String label="第"+i+"集";
      JSONObject row=new JSONObject().put("id",s.getString("vodId")).put("episode",label);
      String legacy=LibraryWire.episode(row),id=${project};
      if(id.isEmpty()) continue;
      if(!${scope}.covers(s,id)||result.has(id))throw new AssertionError("ambiguous "+id);
      result.put(id,i);
    }
    if(args[0].equals("play")){
      String episode=v.getString("episode");
      if(!result.has(episode))throw new AssertionError(episode);
      JSONObject prior=v.optJSONObject("prior");
      JSONObject op=LibraryWire.play(s.getString("mediaId"),s.getString("editionId"),episode,
          new JSONObject().put("position",v.getLong("ms")).put("duration",2700000),prior,
          prior==null?0:prior.getLong("_rev"),v.getString("session"),v.getString("intent"));
      System.out.println(op.put("sourceId",s.getString("sourceId")).put("sourceRevision",s.getLong("_rev")));
    }else System.out.println(result);
  }
}`);
  run('javac', ['-encoding','UTF-8','-cp',jar,'-d',dir,driver,
    ...['LibraryWire',scope,edit].map(c=>join(src,c+'.java'))]);
  return (action, data) => JSON.parse(run('java', ['-Dfile.encoding=UTF-8','-cp',
    dir+delimiter+jar,pkg+'.ScopeBridge',action], JSON.stringify(data)));
}
async function exercise(initiator, clients, pair) {
  const peer = initiator==='mobile'?'tv':'mobile';
  const account=pair?.account ?? uid();
  const x=pair?.x ?? await fixture({identityAccounts:[account],upgrade:true});
  const initialMs=pair?.initialMs ?? 83000, finalMs=pair?.finalMs ?? 34000;
  try {
    const a=uid(),b=uid(), line='range-fixture', episode='s02-e005', editionId='main';
    const devices={mobile:await x.device(await x.user('vip',account)),tv:await x.device(account,'android_tv')};
    if (!pair) await sqlLine(x.db,line);
    const request=(who,path,body)=>x.request('/api/v2/me/library/'+path,body?'POST':'GET',body,
      devices[who],{'X-Library-Schema':'2'});
    const ok=r=>{assert.equal(r.status,200,JSON.stringify(r.data));return r.data};
    async function send(who,operations,expect=200){
      const s=ok(await request(who,'state'));
      const body={schemaVersion:2,cursor:s.revision,batchId:uid(),deviceSeq:s.deviceSeq+1,operations};
      const r=await request(who,'sync',body);
      assert.equal(r.status,expect,JSON.stringify(r.data));
      return body;
    }
    const read=async (who,secondSource)=>{
      const rows=ok(await request(who,'snapshot')).changes.filter(c=>!c.deleted);
      const all=k=>rows.filter(c=>c.kind===k).map(c=>({...c.value,_rev:c.revision}));
      const of=(k,id)=>all(k).find(v=>v.mediaId===id);
      return {cursor:Math.max(...rows.map(c=>c.revision)),first:of('media',a),second:of('media',b),
        one:of('source',a),two:all('source').find(v=>v.mediaId===b&&(!secondSource||v.sourceId===secondSource)),
        favorites:all('favorite'),progress:all('progress'),history:all('history')};
    };
    const bind={type:'source.bind',mediaId:a,mediaRevision:0,baseRevision:0,editionId,vodId:'v42',
      lineId:line,matchType:'confirmed',scope:{kind:'whole'},ruleVersion:1,evidence:['manual'],
      mapping:{formatVersion:1,mode:'identity',segments:[],exceptions:[]}};
    await send(initiator,[media(a,'Series I'),bind,favorite(a)]);
    await send(peer,[{...media(b,'Series II'),season:2},favorite(b)]);
    const start=await read(initiator);
    const op=clients[initiator]('split',{...start,source:start.one});
    const invalid=structuredClone(op);
    invalid.parts[1].mediaRevision=0;
    await send(initiator,[invalid],409);
    assert.deepEqual(await read(peer),start,'stale target must roll back all parts');
    const posted=await send(initiator,[op]);
    assert.equal(ok(await request(initiator,'sync',posted)).receipt.replayed,true);
    const parts=await read(peer);
    assert.equal(parts.one.sourceId,start.one.sourceId);
    assert.notEqual(parts.two.sourceId,start.one.sourceId);
    const change=clients[peer]('map',{...parts,source:parts.two});
    await send(peer,[change]);
    await send(initiator,[change],409);
    const snapshots=await Promise.all([read(initiator),read(peer)]);
    const projections=snapshots.map((s,i)=>{
      const client=clients[i?peer:initiator];
      const first=client('read',{source:s.one}),second=client('read',{source:s.two});
      assert.deepEqual(new Set(s.favorites.map(f=>f.mediaId)),new Set([a,b]));
      assert.deepEqual(Object.values(first).sort((a,b)=>a-b),Array.from({length:12},(_,n)=>n+1));
      assert.deepEqual(Object.values(second).sort((a,b)=>a-b),Array.from({length:12},(_,n)=>n+13));
      assert.equal(first[episode],undefined);
      assert.equal(second[episode],17);
      assert.equal(second['s02-e015'],24);
      assert.equal(second['s02-e012'],undefined);
      return {first,second};
    });
    assert.deepEqual(projections[0],projections[1]);
    const [s]=snapshots, session=uid(), next=uid();
    const event=(who,source,prior,ms,intent,session)=>clients[who]('play',{source,episode,prior,ms,intent,session});
    const play=event(initiator,s.two,null,initialMs,'tick',session);
    const history={type:'history.update',mediaId:b,baseRevision:0,editionId,episodeId:episode,lineId:line,
      sourceId:s.two.sourceId,sourceRevision:s.two._rev};
    await send(initiator,[{...play,sourceRevision:parts.two._rev}],409);
    await send(initiator,[history,play]);
    const verify=async(who,ms,source=s.two)=>{
      const state=await read(who,source.sourceId), p=state.progress[0];
      assert.equal(state.progress.length,1);
      assert.equal(p.positionMs,ms);
      for(const row of [p,state.history[0]]){
        assert.equal(row.mediaId,b);assert.equal(row.sourceId,source.sourceId);
        assert.equal(row.episodeId,episode);assert.equal(row.editionId,editionId);
      }
      assert.equal(clients[who]('read',{source:state.two})[p.episodeId],17);
      return p;
    };
    const prior=await verify(peer,initialMs);
    const full=async who=>ok(await request(who,'snapshot?limit=100'));
    let source=s.two, before;
    const takeover=[], rewind=[];
    if (pair) {
      // The initiating client goes offline at this revision. Its progress and history
      // must move together even though both lines can play the same edition and episode.
      before=await full(initiator);
      await send(peer,[{...bind,mediaId:b,mediaRevision:s.second._rev,lineId:'range-alt',
        vodId:'v43',scope:s.two.scope,mapping:s.two.mapping}]);
      const alt=(await full(peer)).changes.find(c=>c.kind==='source'&&c.value.lineId==='range-alt');
      source={...alt.value,_rev:alt.revision};
      assert.notEqual(source.sourceId,s.two.sourceId);
      const old=(await read(peer)).history[0];
      takeover.push({...history,baseRevision:old._rev,lineId:source.lineId,
        sourceId:source.sourceId,sourceRevision:source._rev});
      rewind.push(favorite(a,'remove',s.favorites.find(v=>v.mediaId===a)._rev));
    }
    await send(peer,[...takeover,event(peer,source,prior,initialMs,'takeover',next)]);
    const owned=await verify(peer,initialMs,source);
    const seek=await send(peer,[event(peer,source,owned,finalMs,'seek',next),...rewind]);
    assert.equal(ok(await request(peer,'sync',seek)).receipt.replayed,true);
    await send(initiator,[event(initiator,s.two,prior,99000,'tick',session)],409);
    await verify(initiator,finalMs,source);
    if (pair) {
      const delta=ok(await request(initiator,'sync',
        {schemaVersion:2,cursor:before.nextCursor,operations:[]}));
      const after=await full(initiator);
      for (const response of [before,delta,after]) assert.equal(response.hasMore,false);
      assert.equal(delta.nextCursor,after.nextCursor);
      assert.deepEqual(delta.changes.map(c=>c.kind).sort(),['favorite','history','progress','source']);
      assert.equal(delta.changes.find(c=>c.kind==='favorite').deleted,true);
      assert.deepEqual(after.changes.filter(c=>c.kind==='favorite').map(c=>c.value.mediaId),[b]);
      assert.equal(after.changes.find(c=>c.kind==='history').value.lineId,'range-alt');
      const state=new Map(), key=c=>JSON.stringify([c.kind,c.key]);
      for (const c of before.changes) state.set(key(c),c);
      // Reapplying a lost acknowledgement must give the same view as a new device.
      for (let i=0;i<2;i++) {
        for (const c of delta.changes) {
          if (c.deleted) state.delete(key(c));
          else state.set(key(c),c);
        }
        assert.deepEqual(state,new Map(after.changes.map(c=>[key(c),c])));
      }
      return {account,first:a,second:b,after};
    }
    return {initiator,peer,upstream:'v42',owners:['season 1','season 2'],favorites:2,
      projection:projections[0],progressOwner:'season 2',editionId,episode,peerReadMs:83000,
      afterTakeoverAndSeekMs:34000,staleSplitAtomic:true,staleMapAndSourceRejected:true,
      lateSessionRejected:true,idempotentReplay:true,actualDeviceResumeMs:null};
  } finally {if (!pair) await x.close()}
}

// Leave both accounts on the same database with overlapping catalog keys and titles.
async function pairedRecovery(clients) {
  const accounts=[uid(),uid()];
  const x=await fixture({identityAccounts:accounts,upgrade:true});
  try {
    await sqlLine(x.db,'range-fixture');
    await sqlLine(x.db,'range-alt');
    const a=await exercise('mobile',clients,{x,account:accounts[0],initialMs:83000,finalMs:34000});
    const b=await exercise('tv',clients,{x,account:accounts[1],initialMs:91000,finalMs:42000});
    for (const [own,other] of [[a,b],[b,a]]) {
      const device=await x.device(own.account,'android_tv');
      const fresh=await x.request('/api/v2/me/library/snapshot?limit=100','GET',undefined,device,
        {'X-Library-Schema':'2'});
      assert.equal(fresh.status,200);
      assert.deepEqual(fresh.data.changes,own.after.changes);
      assert.deepEqual(new Set(fresh.data.changes.filter(c=>c.kind==='media').map(c=>c.value.mediaId)),
        new Set([own.first,own.second]));
      const data=JSON.stringify(fresh.data.changes);
      for (const id of [other.account,other.first,other.second]) assert.ok(!data.includes(id));
    }
    console.log('PASS paired accounts, cross-line resume, favorite deletion, replay and cold read');
  } finally {await x.close()}
}
try {
  const clients={mobile:compile('mobile'),tv:compile('tv')};
  const runs=[];
  for(const k of Object.keys(clients))runs.push(await exercise(k,clients));
  await pairedRecovery(clients);
  if (!process.argv.includes('--no-write')) writeFileSync(new URL('../../docs/client-upgrade/android-library/al14-evidence/source-crosswire.json',import.meta.url),
    JSON.stringify({basis:'Native Java editors, episode projection and play operations. Synthetic local Worker/D1 sessions. No Android UI or real playback.',runs},null,2)+'\n');
  console.log('PASS mobile → TV → mobile and TV → mobile → TV, two seasons, remap, takeover, seek, replay, stale edits');
} finally {rmSync(work,{recursive:true,force:true})}
