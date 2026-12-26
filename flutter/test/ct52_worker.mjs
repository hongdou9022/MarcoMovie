// Run only from the isolated Flutter integration test. The harness owns a
// fresh in-memory D1 and two synthetic sessions. No TCP listener or real site.
import {fixture,sqlLine,media,uid,favorite} from '../../web/tests/library-harness.mjs';
import {readFileSync} from 'node:fs';
import {createInterface} from 'node:readline';
const x=await fixture({identityAccounts:['fixture-v2','fixture-map']});
try {
  await sqlLine(x.db,'movie');
  const user=await x.user('vip','fixture-v1');
  const v2=await x.user('vip','fixture-v2');
  const devices=[await x.device(user,'windows'),await x.device(user),await x.device(v2,'windows')];
  const id=uid();
  const seed=await x.request('/api/v2/me/library/sync','POST',{schemaVersion:2,cursor:0,deviceSeq:1,batchId:uid(),operations:[{...media(id),season:2},favorite(id)]},devices[2],{'X-Library-Schema':'2'});
  if(seed.status!==200)throw Error('seed refused: '+seed.data.error+' '+seed.data.reason);
  const mapped=await x.user('vip','fixture-map');
  devices.push(await x.device(mapped,'windows'));
  const batch=JSON.parse(readFileSync('contracts/fixtures/library-sync-v2.json','utf8')).firstWatch;
  batch.operations[1].lineId=batch.operations[2].lineId='movie';
  const start=await x.request('/api/v2/me/library/sync','POST',batch,devices[3],{'X-Library-Schema':'2'});
  if(start.status!==200)throw Error('mapping seed refused: '+start.data.error+' '+start.data.reason);
  const input=createInterface({input:process.stdin});
  for await(const line of input){
    const {index,method,path,data,schema,ifMatch}=JSON.parse(line);
    const headers=schema?{'X-Library-Schema':String(schema)}:{};
    if(ifMatch)headers['If-Match']=ifMatch;
    const result=await x.request(path,method,data??undefined,devices[index],headers);
    process.stdout.write(JSON.stringify([result.status,result.data])+'\n');
  }
}finally{
  await x.close();
}
