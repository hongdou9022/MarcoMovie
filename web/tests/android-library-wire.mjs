// Run in web/ with the local JDK. No device IDs, credentials or live service required.
import {fixture,uid,sqlLine} from './library-harness.mjs';
import {execFileSync} from 'node:child_process';
import {mkdtempSync,rmSync} from 'node:fs';
import {androidLibrary} from './android-library-source.mjs';
import {tmpdir} from 'node:os';
import {resolve,delimiter,join} from 'node:path';
import assert from 'node:assert/strict';
const x=await fixture();
const out=mkdtempSync(resolve(tmpdir(),'cloudtv-wire-'));
function client(edition) {
  const {base,src,jar,pkg} = androidLibrary(edition);
  const dir = join(out,edition);
  execFileSync('javac',['-encoding','UTF-8','-cp',jar,'-d',dir,
    join(src,'LibraryWire.java'),join(base,'tests/LibraryWireChecks.java')]);
  return id => JSON.parse(execFileSync('java',['-Dfile.encoding=UTF-8','-cp',dir+delimiter+jar,
    pkg+'.LibraryWireChecks',id],{encoding:'utf8'}));
}
try {
  const clients={mobile:client('mobile'), tv:client('tv')};
  await sqlLine(x.db,'test-library');
  for (const sender of ['mobile','tv']) {
    const u=await x.user(),id=uid(),a=await x.device(u,sender==='tv'?'android_tv':'android_phone'),
      b=await x.device(u,sender==='tv'?'android_phone':'android_tv');
    const A=clients[sender](id), B=clients[sender==='mobile'?'tv':'mobile'](id);
    const send=async(device,batch)=>{const r=await x.send(device,batch);assert.equal(r.status,200,JSON.stringify(r.data));return r.data};
    await send(a,A[0]);
    assert.equal((await send(a,A[0])).receipt.replayed,true);
    await send(a,A[1]);
    assert.equal((await x.snap(b)).data.changes.find(c=>c.kind==='progress').value.positionMs,120000);
    await send(b,B[2]);await send(b,B[3]);await send(b,B[4]);
    const stale={...A[1],batchId:uid(),deviceSeq:3,cursor:2};
    stale.operations[0].sessionSeq=2;
    assert.equal((await x.send(a,stale)).status,409);
    const state=(await x.state(a)).data;
    assert.equal(state.revision,5);assert.equal(state.counts.favorites,1);assert.equal(state.counts.progress,1);
    console.log('PASS',sender,'→ peer: native Java wire → local service, replay, takeover, seek, completion, stale rejection');
  }
} finally {await x.close();rmSync(out,{recursive:true,force:true})}
