import {Miniflare} from 'miniflare';
import {build} from 'esbuild';
import {readFile,readdir} from 'node:fs/promises';
import {randomUUID,randomBytes,createHash,pbkdf2Sync} from 'node:crypto';
import {webLogin} from './web-auth.mjs';
import {performance} from 'node:perf_hooks';
import assert from 'node:assert/strict';
export const uid=randomUUID;
export const wrapper=`import worker, {PublishCoordinator} from './worker/src/index.ts';import {maintainLibrary} from './worker/src/library/maintenance.ts';import {daily,runFetch} from './worker/src/feeds.ts';import {publish} from './worker/src/publishing.ts';
export {PublishCoordinator};
export default {queue:worker.queue,scheduled:worker.scheduled, async fetch(req,env,ctx){
 let reads=0,writes=0,queries=0;const per=[]; const orig=env.DB;
 function count(r){if(r?.meta){reads+=r.meta.rows_read??0;writes+=r.meta.rows_written??0;queries++;per.push([r.meta.rows_read,r.meta.rows_written])}return r}
 const db={prepare(s){const wrap=(p)=>({inner:p,sql:s,bind(...args){return wrap(p.bind(...args))},async first(column){const r=count(await p.all());return column?(r.results[0]?.[column]??null):r.results[0]??null},async all(){return count(await p.all())},async run(){return count(await p.run())}});return wrap(orig.prepare(s))},async batch(ps){
  const result=await orig.batch(ps.map(p=>p.inner));result.forEach(count);
  // Opt-in barrier after the actual D1 read, before the Worker can plan its operations.
  if(env.AFTER_RECEIPT_READ && ps.some(p=>p.sql.includes('FROM library_operations ')))
    await env.AFTER_RECEIPT_READ.fetch('https://fixture.invalid/');
  return result
 }};
 const e={...env,DB:db,JOBS:env.JOBS??{send:async()=>{}},PUBLISHER:env.PUBLISHER??{idFromName:x=>x,get:()=>({fetch:async()=>new Response(null,{status:204})})}};let r; const path=new URL(req.url).pathname;
 if(path.startsWith('/_fixture_background/')){
   let queue=0,doCalls=0;
   const f={...e,JOBS:{send:async()=>{queue++}},PUBLISHER:{idFromName:x=>x,get:()=>({fetch:async()=>{doCalls++;return new Response(null,{status:204})}})}};
   if(path.endsWith('/day'))await daily(f,Number(new URL(req.url).searchParams.get('ms')));
   else if(path.endsWith('/publish'))await publish(f,'default',true);
   else if(path.endsWith('/fetch'))await runFetch(f,new URL(req.url).searchParams.get('run'));
   else throw Error('fixture');
   r=Response.json({queue,doCalls});
 }else
 if(new URL(req.url).pathname==='/_fixture_tick'){await maintainLibrary(e,Date.now());r=new Response('{}')}else r=await worker.fetch(req,e,ctx);
 let response=new Response(r.body,r);response.headers.set('x-fixture-d1',[queries,reads,writes].join(','));response.headers.set('x-fixture-statements',JSON.stringify(per));return response
}};`;
export async function fixture({on=true,upgrade=false,deferIdentity=false,reopen=false,persist,identityAccounts=[],identityMode="1",pageSecret=randomBytes(32).toString('hex'),afterReceiptRead}={}){
 const b=(await build({stdin:{contents:wrapper,resolveDir:process.cwd(),sourcefile:'fixture.ts',loader:'ts'},write:false,bundle:true,format:'esm',platform:'browser',external:['cloudflare:workers']})).outputFiles[0].text;
 const serviceBindings={ASSETS:()=>new Response('')};
 if(afterReceiptRead)serviceBindings.AFTER_RECEIPT_READ=afterReceiptRead;
 const mf=new Miniflare({modules:true,script:b,compatibilityDate:'2025-11-01',d1Databases:['DB'],...(persist?{d1Persist:persist}:{}),serviceBindings,bindings:{STAGE:'local',CATALOG_KEY:randomBytes(32).toString('base64'),LIBRARY_SYNC_ENABLED:on?'1':'0',LIBRARY_IDENTITY_ENABLED:identityMode,LIBRARY_IDENTITY_ACCOUNTS:identityAccounts.join(','),LIBRARY_PAGE_SECRET:pageSecret},outboundService:req=>{
   if(new URL(req.url).hostname!=='example.test')return new Response(null,{status:403});
   const headers={etag:'"synthetic-catalog-v1"'};
   if(req.headers.get('if-none-match')===headers.etag)return new Response(null,{status:304,headers});
   return Response.json({sites:Array.from({length:100},(_,i)=>({key:'demo_'+i,name:'Demo '+i,type:1,api:'https://media.example.invalid/api/'+i}))},{headers});
 }});
 await mf.ready;const db=await mf.getD1Database('DB');
 const migrations=(await readdir('migrations')).filter(f=>/^\d{4}_.+\.sql$/.test(f)).sort();
 for(const f of reopen?[]:migrations){if(deferIdentity&&f.startsWith('0008'))continue;if(f.startsWith('0007')&&upgrade)await db.prepare("INSERT INTO users(id,username,role,password_hash,created_at) VALUES('prior','prior','vip','synthetic-unused',0)").run();await db.exec((await readFile('migrations/'+f,'utf8')).split(/\r?\n/).filter(x=>x.trim()&&!x.trim().startsWith('--')).join('\n'))}
 if(upgrade)assert.equal((await db.prepare("SELECT COUNT(*) n FROM users WHERE id='prior'").first()).n,1);
 const metrics=[];
 async function request(path,method='GET',body,device,headers={}){
  const session=device?.headers??(device?{Authorization:'Bearer '+device.token}:{});
  const start=performance.now();const r=await mf.dispatchFetch('https://fixture.invalid'+path,{method,headers:{...session,...(body!==undefined?{'Content-Type':'application/json'}:{}),...headers},...(body!==undefined?{body:typeof body==='string'?body:JSON.stringify(body)}:{})});
  const raw=await r.text();let data;try{data=JSON.parse(raw)}catch{data=raw}
  const [queries,rows_read,rows_written]=(r.headers.get('x-fixture-d1')??'0,0,0').split(',').map(Number);const measurement={path:path.split('?')[0],status:r.status,queries,rows_read,rows_written,responseBytes:Buffer.byteLength(raw),ms:performance.now()-start};
  metrics.push(measurement);return {status:r.status,data,measurement,statementMetrics:JSON.parse(r.headers.get('x-fixture-statements')??'[]')}
 }
 async function user(role='vip',id=uid()){await db.prepare('INSERT INTO users(id,username,role,password_hash,created_at) VALUES(?,?,?,?,0)').bind(id,id,role,'synthetic-unused').run();return id}
 async function browser(role){
  const username=await user(role),password=randomBytes(24).toString('hex'),salt=randomBytes(24).toString('hex');
  const hash='pbkdf2-sha256$100000$'+salt+'$'+pbkdf2Sync(password,salt,100000,32,'sha256').toString('hex');
  await db.prepare('UPDATE users SET password_hash=? WHERE id=?').bind(hash,username).run();
  return {user:username,headers:await webLogin(mf,{username,password},'https://fixture.invalid')};
 }
 async function device(user,kind='android_phone'){const id=uid(),installation=uid(),sid=uid(),token=randomBytes(32).toString('hex'),hash=createHash('sha256').update(token).digest('hex');
  await db.prepare('INSERT INTO devices(id,user_id,installation,kind,last_seen) VALUES(?,?,?,?,0)').bind(id,user,installation,kind).run();
  await db.prepare('INSERT INTO sessions VALUES(?,?,?,?,?,?,?,?,?,?,0)').bind(sid,user,id,uid(),1,hash,uid(),uid(),Date.now()+86400000,Date.now()+86400000).run();return{id,sid,token,user,kind,installation}
 }
 const base='/api/v2/me/library/';
 const state=(a)=>request(base+'state','GET',undefined,a),send=(a,b)=>request(base+'sync','POST',b,a),snap=(a,q='')=>request(base+'snapshot'+q,'GET',undefined,a);
 async function batch(a,ops,opts={}){const s=(await state(a)).data;return send(a,{schemaVersion:1,cursor:s.revision,batchId:uid(),deviceSeq:s.deviceSeq+1,operations:ops,...opts})}
 return {mf,db,request,user,device,browser,state,send,snap,batch,metrics,close:()=>mf.dispose()}
}
export const media=(id,title='Synthetic show')=>({type:'media.upsert',baseRevision:0,mediaId:id,title,year:2026,mediaType:'series',season:1,externalIds:{}});
export const favorite=(id,op='add',rev=0)=>({type:'favorite.'+op,baseRevision:rev,mediaId:id});
export const tick=(id,sid,rev,seq,pos,extras={})=>({type:'progress.update',baseRevision:rev,mediaId:id,editionId:'main',episodeId:'s01e02',positionMs:pos,durationMs:2700000,playSessionId:sid,sessionSeq:seq,intent:'tick',...extras});
export async function sqlLine(db,id){await db.prepare("INSERT INTO lines(id,kind,identity,name,payload,enabled,ordinal) VALUES(?,'sites',?,?,'{}',1,0)").bind(id,id,id).run()}
