// Local-only test service. Run from the repository root with Node 22+.
import { createRequire } from 'node:module';
import { readFile, readdir, stat } from 'node:fs/promises';
import { createReadStream } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { createServer as httpsServer } from 'node:https';
import { createServer as httpServer } from 'node:http';
import { randomBytes } from 'node:crypto';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
const web=resolve(dirname(fileURLToPath(import.meta.url)),'..'), here=resolve(web,'../build/al14-lab');
const require=createRequire(resolve(web,'package.json'));
const {Miniflare}=require('miniflare'), {build}=require('esbuild');
const bind='127.0.0.1',host=bind;
const port=Number(process.env.TEST_PORT||18940), mediaPort=Number(process.env.TEST_MEDIA_PORT||18941);
const secret=randomBytes(32).toString('hex');
const multi=process.env.AL14_MULTI_SITE==='1';
const password=process.env.AL14_SYNTHETIC_PASSWORD, username='play_test';
const bundle=(await build({stdin:{contents:`import w,{PublishCoordinator} from './worker/src/index.ts';export {PublishCoordinator};export default {...w,async fetch(req,env,ctx){const x=await env.DB.prepare("SELECT id FROM users WHERE username='play_test'").first();return w.fetch(req,{...env,LIBRARY_IDENTITY_ENABLED:"1",LIBRARY_IDENTITY_ACCOUNTS:x?.id??""},ctx)}}`,loader:'ts',resolveDir:web},write:false,
  bundle:true,format:'esm',platform:'browser',external:['cloudflare:workers']})).outputFiles[0].text;
const mf=new Miniflare({modules:true,script:bundle,compatibilityDate:'2025-11-01',
  d1Databases:['DB'],r2Buckets:['SNAPSHOTS'],durableObjects:{PUBLISHER:'PublishCoordinator'},
  serviceBindings:{ASSETS:()=>new Response('local test')},outboundService:()=>new Response(null,{status:403}),
  bindings:{STAGE:'local',BOOTSTRAP_SECRET:secret,CATALOG_KEY:randomBytes(32).toString('base64'),
    LIBRARY_SYNC_ENABLED:'1',LIBRARY_PAGE_SECRET:randomBytes(32).toString('hex')}});
await mf.ready;
const db=await mf.getD1Database('DB');
for(const name of (await readdir(resolve(web,'migrations'))).filter(x=>/^\d{4}_.+\.sql$/.test(x)).sort()){
  const sql=(await readFile(resolve(web,'migrations',name),'utf8')).split(/\r?\n/).filter(x=>x.trim()&&!x.trim().startsWith('--')).join('\n');
  await db.exec(sql);
}
async function api(path,body,token){
  const r=await mf.dispatchFetch('https://local.invalid'+path,{method:'POST',
    headers:{'content-type':'application/json',...(token?{authorization:'Bearer '+token}:{})},
    body:JSON.stringify(body)});
  const data=await r.json();
  if(!r.ok)throw Error(path+' '+r.status);
  return data;
}
await api('/api/v2/bootstrap',{username,password},secret);
const auth=await api('/api/v2/auth/login',{username,password,clientKind:'windows',installationId:'fixture-admin'});
await api('/api/v2/admin/custom-lines',{site:{name:'Local playback fixture',type:1,
  api:'http://'+host+':'+mediaPort+'/cms'}},auth.accessToken);
if(multi)await api('/api/v2/admin/custom-lines',{site:{name:'Local alternate fixture',type:1,api:'http://'+host+':'+mediaPort+'/altcms'}},auth.accessToken);
await api('/api/v2/me/subscription/generate',{},auth.accessToken);
const synthetic=(await db.prepare('SELECT id FROM users WHERE username=?').bind(username).first()).id;
const clip=resolve(here,'long.mp4'), size=(await stat(clip)).size;
// One small ffprobe read of the owned fixture: moov may be nearly a MB, so raw header delays do not emulate a decoder underrun.
let mediaStart=null,mediaRate=null;
try{const q=JSON.parse(execFileSync('ffprobe',['-v','error','-select_streams','v:0','-read_intervals','%+#1','-show_packets','-show_format','-show_entries','packet=pos:format=duration','-of','json',clip],{encoding:'utf8',timeout:8000}));mediaStart=Number(q.packets[0].pos);mediaRate=Math.ceil((size-mediaStart)/Number(q.format.duration));if(!(mediaRate>0&&mediaStart>=0))throw Error('unusable');}catch{mediaStart=null;mediaRate=null;}
let scenario='normal', originHits=0;const counters=new Map();const count=(k,n=1)=>counters.set(k,(counters.get(k)||0)+n);const record=()=>Object.fromEntries(counters);
function cms(req,res){
  const u=new URL(req.url,'http://local.invalid');
  if(u.pathname==='/qa/library'&&req.method==='GET'){
    // A disposable in-memory database bound only to the synthetic admin. No tokens, source URLs or personal metadata.
    Promise.all([db.prepare('SELECT kind,key,body,rev FROM library_entities WHERE user_id=? AND deleted=0 ORDER BY rev,kind,key LIMIT 300').bind(synthetic).all(),db.prepare('SELECT revision,schema_version FROM library_state WHERE user_id=?').bind(synthetic).first()]).then(([e,s])=>{
      res.writeHead(200,{'content-type':'application/json','cache-control':'no-store'});res.end(JSON.stringify({origin:'isolated fixture only',state:s,entities:e.results.map(r=>{let b=JSON.parse(r.body);return Object.fromEntries(Object.entries({kind:r.kind,key:r.key,rev:r.rev,media:b.mediaId,source:b.sourceId,episode:b.episodeId,position:b.positionMs,duration:b.durationMs,edition:b.editionId,status:b.status,match:b.matchType,scope:b.scope,mapping:b.mapping,evidence:b.evidence}).filter(([,v])=>v!=null));})}));}).catch(()=>{res.writeHead(500);res.end();});return;
  }
  if(u.pathname==='/qa/control'){
    if(req.method==='GET'){res.writeHead(200,{'content-type':'application/json'});res.end(JSON.stringify({scenario,originHits,counters:record()}));return;}
    if(req.method!=='POST'||!['normal','gone','missing','delay3','delay10','intermittent','decode','offline','limited','throttle','noEpisode','reorder','stream3','stream10','streamRepeat','allMissing','unmatchable','selfHeal','retryOnce','primaryWithdrawn'].includes(u.searchParams.get('mode'))){res.writeHead(400);res.end();return;}
    scenario=u.searchParams.get('mode');originHits=0;res.writeHead(204);res.end();return;
  }
  if(/^\/(?:sample|backup1|backup2|backup3)\.mp4$/.test(u.pathname)){
    const route=u.pathname.substring(1, u.pathname.indexOf('.'));count(route+'.requests');if(route==='sample')originHits++;
    if(scenario==='allMissing'||(route==='sample'&&scenario==='unmatchable')){count(route+'.status404');res.writeHead(404);res.end();return;}
    if(route==='sample'&&scenario==='retryOnce'&&originHits===1){count(route+'.status410');res.writeHead(410);res.end();return;}
    if(route==='sample'&&['gone','missing','limited','offline'].includes(scenario)){
      if(scenario==='offline'){res.destroy();return;}
      const sc={gone:410,missing:404,limited:429}[scenario];count(route+'.status'+sc);res.writeHead(sc,sc===429?{'Retry-After':'3'}:{});res.end();return;
    }
    if(route==='sample'&&scenario==='decode'){res.writeHead(200,{'content-type':'video/mp4','content-length':40});res.end(Buffer.alloc(40));return;}

    let start=0,end=size-1;
    if(req.headers.range){
      const m=/^bytes=(\d+)-(\d*)$/.exec(req.headers.range);
      if(!m||Number(m[1])>=size){res.writeHead(416,{'content-range':'bytes */'+size});res.end();return;}
      start=Number(m[1]);if(m[2])end=Math.min(Number(m[2]),end);
      if(end<start){res.writeHead(416);res.end();return;}
    }
    const headers={'content-type':'video/mp4','accept-ranges':'bytes','content-length':end-start+1};
    if(req.headers.range)headers['content-range']='bytes '+start+'-'+end+'/'+size;
    const fixedMode=scenario;
    if(route==='sample'&&['stream3','stream10','streamRepeat','selfHeal'].includes(fixedMode)){
      if(mediaRate===null){res.writeHead(503);res.end('owned fixture metadata unavailable');return;}
      res.writeHead(req.headers.range?206:200,headers);let canceled=false,pos=start,gaps=0,next=Math.max(start,mediaStart)+mediaRate*6;
      const input=createReadStream(clip,{start,end,highWaterMark:8*1024});res.once('close',()=>{canceled=true;input.destroy();});const wait=ms=>new Promise(ok=>setTimeout(ok,ms));
      (async()=>{try{for await(const bytes of input){if(canceled)break;
          if(pos>=next&&scenario===fixedMode&&(gaps===0||fixedMode==='streamRepeat'&&gaps<4)){
            gaps++;const ms={stream3:3000,stream10:15000,streamRepeat:4200,selfHeal:2500}[fixedMode];count(route+'.injectedGaps');count(route+'.injectedMs',ms);await wait(ms);next=pos+mediaRate*3;
          }
          if(canceled)break;if(!res.write(bytes))await new Promise(ok=>{const done=()=>{res.removeListener('drain',done);res.removeListener('close',done);ok();};res.once('drain',done);res.once('close',done);});pos+=bytes.length;count(route+'.bytes',bytes.length);
          if(fixedMode==='streamRepeat'&&pos>mediaStart&&gaps<4)await wait(Math.min(800,1000*bytes.length/mediaRate));
        }if(!canceled)res.end();}catch{if(!canceled)res.destroy();}})();return;
    }
    const send=()=>{if(res.destroyed)return;res.writeHead(req.headers.range?206:200,headers);
      const input=createReadStream(clip,{start,end,highWaterMark:64*1024});res.once('close',()=>input.destroy());
      input.on('error',()=>res.destroy());input.on('data',x=>{count(route+'.bytes',x.length);if(route==='sample'&&scenario==='throttle'){input.pause();setTimeout(()=>input.resume(),300);}});input.pipe(res);};
    let delay=route!=='sample'?0:scenario==='delay3'?3000:scenario==='delay10'?10000:scenario==='intermittent'&&originHits%2?3500:0;if(delay)setTimeout(send,delay);else send();return;
  }
  if(u.pathname!=='/cms'&&!(multi&&u.pathname==='/altcms')){res.writeHead(404);res.end();return;}
  const video={vod_id:101,vod_name:'Local Test Series',vod_year:'2026',type_id:1,
    type_name:'Series',vod_remarks:'2 episodes',vod_content:'Synthetic local playback test',
    vod_play_from:'local$$$backup1$$$backup2$$$backup3',vod_play_url:['sample','backup1','backup2','backup3'].map((route,i)=>(['noEpisode','unmatchable'].includes(scenario)&&i?['Episode 03']:scenario==='reorder'&&i?['Episode 02','Episode 01']:['Episode 01','Episode 02']).map(n=>n+'$http://'+host+':'+mediaPort+'/'+route+'.mp4').join('#')).join('$$$')};
  if(multi){video.vod_id=u.pathname==='/altcms'?202:101;Object.assign(video,{vod_name:'Local Test Series S01',vod_douban_id:'12345678',tmdb_series_id:'43210',vod_director:'Fixture Director',vod_actor:'Fixture Actor A,Fixture Actor B',vod_area:'Fixture Region'});}
  const detail=u.searchParams.get('ac')==='detail'||u.searchParams.has('ids');count((u.pathname==='/altcms'?'alternate':'primary')+'.'+(u.searchParams.has('ids')?'details':u.searchParams.has('wd')?'search':'catalogue'));
  const data={code:1,msg:'ok',page:1,pagecount:1,limit:20,total:1,
    class:[{type_id:1,type_name:'Series'}],list:detail?[video]:[{vod_id:video.vod_id,vod_name:video.vod_name,type_id:1,vod_year:'2026',...(multi?{vod_douban_id:video.vod_douban_id,tmdb_series_id:video.tmdb_series_id,vod_director:video.vod_director,vod_actor:video.vod_actor}:{})}]};
  if(multi && scenario==='primaryWithdrawn'&&u.pathname==='/cms'&&(u.searchParams.has('ids')||u.searchParams.has('wd'))){data.list=[];data.total=0;count('primary.withdrawnResponses');}
  res.writeHead(200,{'content-type':'application/json; charset=utf-8'});res.end(JSON.stringify(data));
}
const media=httpServer(cms);
const server=httpsServer({key:await readFile(resolve(here,'server-key.pem')),cert:await readFile(resolve(here,'server.pem'))},async(req,res)=>{
  try{
    const chunks=[];for await(const chunk of req)chunks.push(chunk);
    const body=Buffer.concat(chunks);
    if(req.url.startsWith('/api/v2/me/library/sync') && body.length){try{const q=JSON.parse(body); console.log('EVENT '+JSON.stringify({t:Date.now(),schema:q.schemaVersion||1,ops:(q.operations||q.ops||[]).map(o=>[o.type||o.op,o.episodeId,o.positionMs])}));}catch{}}
    const r=await mf.dispatchFetch('https://'+req.headers.host+req.url,{method:req.method,headers:req.headers,
      ...(!['GET','HEAD'].includes(req.method)&&body.length?{body}:{})});
    let bytes=Buffer.from(await r.arrayBuffer());
    let h=Object.fromEntries(r.headers);delete h['content-length'];res.writeHead(r.status,h);res.end(bytes);
    console.log(req.method,req.url.split('?')[0],r.status);
  }catch(e){console.error('fixture request failure');res.writeHead(500);res.end();}
});
await new Promise((ok,fail)=>media.once('error',fail).listen(mediaPort,bind,ok));
await new Promise((ok,fail)=>server.once('error',fail).listen(port,bind,ok));
console.log('Isolated origin ready');
async function close(){server.close();media.close();await mf.dispose();process.exit();}
process.on('SIGINT',close);process.on('SIGTERM',close);
if(process.env.AL14_PIPE_OWNER==='1'){process.stdin.resume();process.stdin.once('end',close);}
