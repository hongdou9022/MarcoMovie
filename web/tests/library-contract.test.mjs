import test from 'node:test';import assert from 'node:assert/strict';import {readFile,readdir} from 'node:fs/promises';import {build} from 'esbuild';
const {outputFiles}=await build({entryPoints:['worker/src/library/model.ts'],write:false,bundle:true,format:'esm',platform:'browser'});
const {validate,specs}=await import('data:text/javascript;base64,'+Buffer.from(outputFiles[0].contents).toString('base64'));
const read=async f=>JSON.parse(await readFile('contracts/'+f,'utf8'));
test('all fifteen discriminators and three clear scopes match catalog, routes and fixture',async()=>{
 const [spec,open,fixtures]=await Promise.all([read('library-v1.json'),read('openapi.json'),read('fixtures/library-sync-v1.json')]);const variants=spec.components.schemas.LibraryOperation.oneOf;
 for(const contract of [spec,open])assert.deepEqual(contract.components.schemas.LibraryCapability.properties.progressIntervalSeconds.enum,[60,90]);
 assert.equal(Object.keys(specs).length,15);assert.deepEqual([...new Set(variants.map(v=>v.properties.type.const))].sort(),Object.keys(specs).sort());
 for(const v of variants){assert.equal(v.additionalProperties,false);assert.ok(v.required.includes('baseRevision'))}
 const routes=Object.keys(open.paths);assert.ok(routes.includes('/api/v2/pushes/{id}/renew'));assert.equal(routes.filter(x=>x.includes('/library/')).length,3);
 for(const p of routes.filter(x=>x.includes('/library/')))assert.deepEqual(Object.values(open.paths[p])[0].security,[{bearer:[]}]);
 validate(fixtures.pull);validate(fixtures.write);for(const extra of [{userId:'other'},{deviceId:'x'},{role:'admin'}])assert.throws(()=>validate({...fixtures.write,...extra}));
 const bs=await read('settings-v1.json');assert.ok(bs.localOnly.includes('history'));assert.ok(!('history' in bs.portable));
});
test('validation rejects unsupported secrets, addresses, types, rank/scope, malformed ids and compound duplicates',async()=>{
 const b=(await read('fixtures/library-sync-v1.json')).write,id=b.operations[0].mediaId;
 for(const op of [{...b.operations[0],title:'x\nprivate'},{...b.operations[0],externalIds:{private:'xx'}},{...b.operations[1],baseRevision:-1},{type:'source.bind',baseRevision:0,mediaId:id,lineId:'a',vodId:'https://example.invalid/key',editionId:'main',matchType:'confirmed'},{type:'progress.clear',scope:'all',mediaId:id,baseRevision:0},{type:'favorite.pin',pinnedRank:11,mediaId:id,baseRevision:0}])assert.throws(()=>validate({...b,operations:[op]}));
 assert.throws(()=>validate({...b,operations:[b.operations[1],b.operations[1]]}));assert.throws(()=>validate({...b,batchId:b.batchId.toUpperCase().replace(/^1/,'X')}));
});
