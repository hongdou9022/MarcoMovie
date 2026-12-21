// Run in web/ with the local JDK. No device IDs, credentials or live service required.
import {fixture,uid,sqlLine} from './library-harness.mjs';
import {execFileSync} from 'node:child_process';
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {resolve,delimiter} from 'node:path';
import assert from 'node:assert/strict';
const x=await fixture();
const out=mkdtempSync(resolve(tmpdir(),'cloudtv-wire-'));
function requests(edition,id){
  const root=resolve('../android-'+edition),jar=root+'/tests/lib/json-20240303.jar';
  execFileSync('javac',['-encoding','UTF-8','-cp',jar,'-d',out,root+'/src/main/java/com/pilipala/marcomovie/LibraryWire.java',root+'/tests/LibraryWireChecks.java']);
  return JSON.parse(execFileSync('java',['-cp',out+delimiter+jar,'com.pilipala.marcomovie.LibraryWireChecks',id],{encoding:'utf8'}));
}
try {
  await sqlLine(x.db,'test-library');
  for (const sender of ['mobile','tv']) {
    const u=await x.user(),id=uid(),a=await x.device(u,sender==='tv'?'android_tv':'android_phone'),
      b=await x.device(u,sender==='tv'?'android_phone':'android_tv');
    const A=requests(sender,id), B=requests(sender==='mobile'?'tv':'mobile',id);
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
    console.log('PASS',sender,'→ peer: native Java wire → local Worker/D1, replay, takeover, seek, completion, stale rejection');
  }
} finally {await x.close();rmSync(out,{recursive:true,force:true})}
