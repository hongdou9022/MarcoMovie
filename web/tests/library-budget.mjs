// Convert local per-call D1 metadata into explicit whole-site scenarios. Not a billing export.
import {readFile,writeFile} from 'node:fs/promises';import {build} from 'esbuild';import {randomUUID} from 'node:crypto';
const read=async p=>JSON.parse(await readFile(p,'utf8'));const raw=await read('artifacts/library-capacity.json'),meter=raw.metrics,old=await read('artifacts/library-existing-baseline.json');
function ref(key){if(meter[key])return meter[key];const v=old[key];if(!v)throw Error('Unmeasured operation: '+key);return {reads:v.reads/v.samples,writes:v.writes/v.samples,queries:v.queries/v.samples}}
const totals=()=>({requests:0,reads:0,writes:0});const add=(obj,k,n)=>{const m=ref(k);obj.requests+=n;obj.reads+=n*m.reads;obj.writes+=n*m.writes};
const ceil=(o)=>Object.fromEntries(Object.entries(o).map(([k,v])=>[k,Math.ceil(v)]));
const catalog=await read('artifacts/capacity-last.json');
if(raw.catalogStorage?.backend!=='d1'||!(raw.catalogStorage.feedCacheBytes>0)||!(catalog.snapshotBytes>0))throw Error('Rerun the D1 capacity fixtures before generating the budget');
const result={sources:'Local D1 measurements plus scenario projections. Catalog body bytes use the synthetic full snapshot and one cached 100-line source. Excludes cleanup backlog, SQLite page and index overhead on those bodies, and rotating source URLs.',date:new Date().toISOString().slice(0,10),scenarios:[],usageAssumptions:{users:10,devices:30,feeds:20,linesPerFeed:100,tvHoursShare:.4,tvPollSeconds:7,refreshMinutes:15,foregroundCheckMinutes:5,pauseOrExitPostsPerHour:2,extraFavoriteOrPinPerUserPerDay:2,tagAndAdminRequests:24,changedFeedsDaily:2,privateSnapshotsIncludingDefaultPerChangedFeed:4,catalogStorage:'d1',snapshotBytes:catalog.snapshotBytes,feedCacheBytes:raw.catalogStorage.feedCacheBytes,snapshotRetentionDays:1,cleanupIntervalDays:1,feedCacheRetentionDays:7,auxiliaryRetryRate:.02}};
const assumptions=result.usageAssumptions;
const publishes=assumptions.changedFeedsDaily*assumptions.privateSnapshotsIncludingDefaultPerChangedFeed;
for(const hours of [2,4,8])for(const interval of [30,60,90,120]){
 const base=totals(),lib=totals(),activeHours=10*hours,tvPoll=Math.ceil(activeHours*.4*3600/7);
 add(base,'base_pairs',tvPoll);add(base,'base_claim',tvPoll);
 add(base,'POST /api/v2/auth/login',10);add(base,'POST /api/v2/auth/refresh',Math.ceil(activeHours*4));
 const check=Math.ceil(activeHours*12)+30;for(const k of ['base_me','base_settings','GET /api/v2/me/subscription/config'])add(base,k,check);
 add(base,'base_devices',30);add(base,'POST /api/v2/me/settings/bootstrap',10);add(base,'PATCH /api/v2/me/settings/android_phone',20);
 for(const k of ['POST /api/v2/pair-tickets','POST /api/v2/pairs','POST /api/v2/pairs/:id/confirm','POST /api/v2/pushes','POST /api/v2/pushes/sample-1/ack','GET /api/v2/pushes/sample-1'])add(base,k,10);
 add(base,'GET /api/v2/catalog',12);add(base,'base_adminUsers',4);add(base,'PATCH /api/v2/admin/catalog/batch',4);add(base,'POST /api/v2/admin/sites/import',2);add(base,'DELETE /api/v2/admin/sites/:id',1);add(base,'POST /api/v2/admin/feeds/:id/refresh',1);
 add(base,'base_daily20',1);add(base,'base_feed_first100',2);add(base,'base_feed_unchanged100',18);add(base,'base_publish',publishes);
 // The measured publish fixture has 100 lines: conservative 2000-line catalog read allowance on eight publishes.
 base.reads+=publishes*2000;
 // Original five-minute routine: compensate/lease expiry. Include budget for dispatch, DO wake-up and old outbox/maintenance.
 base.requests+=288+20+16;base.reads+=288*70+20*50;base.writes+=20*10+30;
 const ticks=Math.ceil(activeHours*3600/interval),events=activeHours*2+30,retries=Math.ceil((ticks+events)*.02);
 add(lib,'steady_tick',ticks);add(lib,'steady_tick',activeHours);add(lib,'event_new_episode_at_limit',activeHours*.5);add(lib,'event_complete',activeHours*.5);add(lib,'event_favorite_remove',10);add(lib,'event_favorite_restore',10);add(lib,'device_takeover',10);add(lib,'lost_response_replay',retries);
 add(lib,'no_change_pull',Math.ceil(activeHours*4)+30);add(lib,'burst_30_states',30);
 // Each fresh receipt is later physically removed: D1 measured per removed row + expiry index.
 // No duplicate Worker request for library GC in the existing cron.
 const removed=Math.max(1,Math.round(meter.cron_expired.writes/30));lib.writes+=(ticks+events)*Math.max(2,removed);
 lib.reads+=288*12+(ticks+events)*5;lib.writes+=20;lib.reads+=20*40;
 const extra=ceil(lib),prior=ceil(base),all=ceil({requests:base.requests+lib.requests,reads:base.reads+lib.reads,writes:base.writes+lib.writes});
 result.scenarios.push({hoursPerUser:hours,interval,foregroundTVHoursPerUser:hours*.4,progressWrites:ticks,retries,baseline:prior,library:extra,whole:all,quotaPct:{workers:all.requests/1000,d1Read:all.reads/50000,d1Write:all.writes/1000},resources:{r2ClassAperMonth:0,r2ClassBperMonth:0,queueOpsPerDay:Math.ceil(20*3*1.1),doRequestsPerDay:16,doGBSecondsPerDayModel:16*.125*.25,kv:0}})
}
result.allDayTVFloor={hours:24,pairedTVs:10,pollInterval:7,requests:2*10*Math.ceil(24*3600/7),excludes:'all other traffic'};
result.allTVHeavyFloor={hours:8,pairedTVs:10,pollInterval:7,requests:2*10*Math.ceil(8*3600/7)};
result.initialFullSnapshot={pages:870,reads:870*meter.full_snapshot_10_accounts.reads,writes:0,p95Ms:meter.full_snapshot_10_accounts.p95Ms,p99Ms:meter.full_snapshot_10_accounts.p99Ms};
result.peak={tenWriters:meter.peak_10_writers,thirtyWriteRecovery:meter.burst_30_write_and_recover,thirtyState:meter.burst_30_states,thirtyLoginAndOneRefresh:meter.burst_30_login,offline24:meter.offline_backlog,lateReplay:meter.lost_response_replay,errorsExpected:raw.lastSlotRace};
const normal=result.scenarios.find(v=>v.hoursPerUser===4&&v.interval===60);result.longTerm=[7,30,90,180,365].map(days=>{
 const active=raw.fullDBBytes, receipts=(normal.progressWrites+110)*Math.min(7,days)*raw.receiptMarginalBytesPerRow,tombs=20*Math.min(90,days)*raw.tombMarginalBytesPerRow;
 // Old subscription catalog metadata and operational logs have no per-account 90-day bound.
 const oldMetadata=days*128*1024;
 // Repeated daily updates of the same four targets. Count the last two revisions
 // per target or the recent bodies up to the next sweep, whichever is larger.
 const window=assumptions.snapshotRetentionDays+assumptions.cleanupIntervalDays;
 const retained=Math.min(days*publishes,Math.max(2*assumptions.privateSnapshotsIncludingDefaultPerChangedFeed,window*publishes));
 // Stable feed URLs overwrite their encrypted body under one cache key each.
 const snapshotBytes=retained*assumptions.snapshotBytes,feedCacheBytes=assumptions.feeds*assumptions.feedCacheBytes;
 return{days,activeDBBytes:active,receiptsBytes:Math.ceil(receipts),tombstonesBytes:Math.ceil(tombs),legacyMetadataModelBytes:oldMetadata,snapshotBytes,feedCacheBytes,projectedDBBytes:Math.ceil(active+receipts+tombs+oldMetadata+snapshotBytes+feedCacheBytes),standardR2Bytes:0}});
const b=await build({stdin:{contents:"export * from './worker/src/library/plan.ts';export * from './worker/src/library/model.ts'",resolveDir:process.cwd()},write:false,bundle:true,platform:'node',format:'esm'});
const {Plan,empty,validate,tuple}=await import('data:text/javascript;base64,'+Buffer.from(b.outputFiles[0].contents).toString('base64'));
const m=randomUUID(),pr=randomUUID(),ss=randomUUID(),dev=randomUUID(),st={...empty,revision:1,progress:1},meta={mediaId:m,title:'Synthetic',year:null,season:null,mediaType:'movie',externalIds:{}};
const row=(kind,key,natural,body)=>({kind,key,media:m,natural,rev:1,at:1,deleted:0,writer:dev,body,clear_rev:0});
const inputs=[row('media',m,m,meta),row('progress',pr,tuple(m,'main','e1'),{progressId:pr,mediaId:m,editionId:'main',episodeId:'e1',positionMs:100,durationMs:2000,completed:false,playSessionId:ss,sessionSeq:1,intentRevision:1})];
const op={schemaVersion:1,cursor:1,batchId:randomUUID(),deviceSeq:1,operations:[{type:'progress.update',baseRevision:1,mediaId:m,editionId:'main',episodeId:'e1',positionMs:300,durationMs:2000,playSessionId:ss,sessionSeq:2,intent:'tick'}]};
function measure(fn,n){for(let i=0;i<200;i++)fn();const a=process.cpuUsage();for(let i=0;i<n;i++)fn();const d=process.cpuUsage(a);return (d.user+d.system)/1000/n}
result.cpuPartial={steadyPlannerNodeMs:measure(()=>{validate(op);new Plan(st,inputs,dev,12345,new Set(),0).run(op)},12000),hundredRowJSONNodeMs:measure(()=>JSON.parse(JSON.stringify(Array(100).fill(inputs[1].body))),12000),note:'Node process CPU for production validation/planning and sample page JSON only. Does not measure authentication, JS binding overhead, Workers platform CPU, or PBKDF2 login. Not comparable to a complete 10ms invocation.'};
await writeFile('artifacts/library-budget.json',JSON.stringify(result,null,2));console.log('whole-site normal 60s',JSON.stringify(normal),'CPU partial',JSON.stringify(result.cpuPartial));
