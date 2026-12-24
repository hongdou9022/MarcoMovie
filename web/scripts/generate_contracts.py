"""Generate the checked-in v2 wire contract; no runtime/deployment dependencies."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / 'contracts'
KINDS = 'android_phone android_pad android_tv windows ios_phone ios_pad'.split()
CATEGORIES = 'feeds subscription_lines custom_lines sites'.split()
def write(n,v):
    dest = ROOT / n
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes((json.dumps(v,ensure_ascii=False,indent=2)+'\n').encode('utf-8'))
def ref(s): return {'$ref':'#/components/schemas/'+s}
def obj(p,required=None):
    return dict(type='object',properties=p,required=list(p) if required is None else required,additionalProperties=False)
def enum(v): return dict(type='string',enum=v)
def number(a,b,d,kind='number'): return dict(type=kind,minimum=a,maximum=b,default=d)
STR=dict(type='string',minLength=1)
PWORD=dict(type='string',format='password',maxLength=256,writeOnly=True)
NEW_PASSWORD=dict(PWORD,minLength=7)
REV=dict(type='integer',minimum=0)
BOOL=dict(type='boolean')
SETTINGS=dict(playbackSpeed=number(0.25,4,1),resume=dict(type='boolean',default=True),
    skipIntroSeconds=number(0,3600,0,'integer'),skipOutroSeconds=number(0,3600,0,'integer'),
    subtitleScale=number(0.5,3,1),danmuEnabled=dict(type='boolean',default=True),
    danmuSize=number(0.5,3,1),danmuOpacity=number(0,1,0.8),danmuArea=number(0.1,1,0.75),
    danmuBlockedWords=dict(type='array',maxItems=100,items=dict(type='string',maxLength=80),default=[]),
    theme=dict(type='string',enum=['system','light','dark'],default='system'))
EACH=dict(
    videoEngine=dict(type='string',enum=['auto','native','mpv','exo','ijk','mdk','avplayer','range_proxy','media_kit'],default='auto',kinds=KINDS),
    hardwareDecode=dict(type='boolean',default=True,kinds=KINDS),
    HDR=dict(type='string',enum=['auto','sdr','hdr'],default='auto',kinds=KINDS),
    remoteNavigation=dict(type='string',enum=['auto','dpad'],default='auto',kinds=['android_tv']),
    gestures=dict(type='boolean',default=True,kinds=['android_phone','android_pad','ios_phone','ios_pad']))
schemas=dict(ClientKind=enum(KINDS),Category=enum(CATEGORIES),Settings=obj({**SETTINGS,**{k:{p:q for p,q in s.items() if p!='kinds'} for k,s in EACH.items()}},[]),
    Error=obj(dict(error=STR,requestId=STR)),
    Bootstrap=obj(dict(username=STR,password=NEW_PASSWORD)),
    Login=obj(dict(username=STR,password=PWORD,clientKind=ref('ClientKind'),installationId=STR),['username','password']),
    Follow={'oneOf':[obj(dict(scope={'const':s},modeRevision=REV,follow=BOOL,**p)) for s,p in [('global',{}),('category',dict(category=ref('Category'))),('item',dict(category=ref('Category'),itemId=STR))]]},
    Selections=obj(dict(modeRevision=REV,items=dict(type='array',minItems=1,maxItems=1000,items=obj(dict(category=ref('Category'),itemId=STR,enabled=BOOL))))),
    Push=obj(dict(messageId=STR,targetDeviceId=STR,publishedRevision=REV,lineId=STR,vodId=STR,groupId=STR,episodeId=STR,positionMs=REV)),
    TVBox=obj(dict(sites=dict(type='array',items=dict(type='object',required=['key','name','type','api'])),lives=dict(type='array',items=ref('PublishedLive')),parses=dict(type='array'))))
# Only public live addresses belong in the portable TVBox response.
LIVE_ADDRESS=dict(type='string',format='uri',maxLength=2048,pattern=r'^https?:/{2}[^\s?#]+$',
    description='Public HTTP(S) address without userinfo, signed parameters or fragments.')
LIVE_FIELDS=dict(name=dict(STR,maxLength=128),url=LIVE_ADDRESS,epg=LIVE_ADDRESS,logo=LIVE_ADDRESS,
    referer=LIVE_ADDRESS,origin=LIVE_ADDRESS,ua=dict(type='string',maxLength=512),
    timeout=dict(type='integer',minimum=1,maximum=30),type=dict(type='integer',enum=[0,1]))
MODE=enum(['local','enabled','disabled'])
PROXY=dict(type='string',maxLength=1024,pattern=r'^(?:https:/{2}[^\s\\?#@]+)?$')
TMDB_FIELDS=dict(language=enum(['zh-CN','zh-TW','en-US']),apiProxy=PROXY,imageProxy=PROXY)
def credential(minimum):
    return dict(type='string',minLength=minimum,maxLength=2048,pattern='^[A-Za-z0-9._~-]+$',format='password')
def edit_provider(minimum,fields):
    secret={'oneOf':[credential(minimum),{'type':'null'}],'writeOnly':True,
        'description':'Omit to keep the saved key. Null clears it. Local mode removes server storage. Enabled mode requires a key.'}
    return obj(dict(mode=MODE,apiKey=secret,**fields),['mode'])
def device_provider(minimum,fields):
    return {'oneOf':[obj(dict(mode=enum(['local','disabled']))),
        obj(dict(mode={'const':'enabled'},apiKey=credential(minimum),**fields))]}
TV_MEDIA=dict(schemaVersion={'const':1},revision=REV,tmdb=device_provider(16,TMDB_FIELDS))
schemas.update(
    Live=obj(LIVE_FIELDS,['name','url']),
    PublishedLive=obj(dict(key=dict(STR,pattern='^ct_'),**LIVE_FIELDS),['key','name','url']),
    CustomLineWrite={'oneOf':[obj(dict(enabled=BOOL,ordinal=REV,**{k:v}),[k])
        for k,v in [('site',dict(type='object')),('live',ref('Live'))]]},
    SavedLine=obj(dict(id=STR)),
    MediaRatings=obj(dict(managed=BOOL,douban=BOOL,tmdb=BOOL,mdblist=BOOL,rotten=BOOL)),
    MediaSettings=obj(dict(revision=REV,updatedAt=REV,tmdb=obj(dict(mode=MODE,configured=BOOL,**TMDB_FIELDS)),
        mdblist=obj(dict(mode=MODE,configured=BOOL)),ratings=ref('MediaRatings'))),
    MediaSettingsPatch=dict(obj(dict(revision=REV,tmdb=edit_provider(16,TMDB_FIELDS),
        mdblist=edit_provider(1,{}),ratings=ref('MediaRatings')),['revision']),minProperties=2),
    DeviceMediaSettings={'oneOf':[obj(TV_MEDIA),obj(dict(**TV_MEDIA,mdblist=device_provider(1,{}),ratings=ref('MediaRatings')))]},
)
def feed_rules(kind):
    return (
        dict(type='string',description=f'Allow {kind} names containing any listed keyword. Empty allows all names.'),
        dict(type='string',description=f'Exclude {kind} names containing any listed keyword. Takes precedence over the allowlist.'),
        dict(type='string',description=f'Keep exact normalized {kind} names regardless of either keyword list. Address and sensitive-field checks still apply.'))
FEED_FIELDS=dict(url=STR)
FEED_FIELDS['allowlist'],FEED_FIELDS['denylist'],FEED_FIELDS['includeList']=feed_rules('VOD')
FEED_FIELDS['liveAllowlist'],FEED_FIELDS['liveDenylist'],FEED_FIELDS['liveIncludeList']=feed_rules('live source')
FEED_WRITE=dict(name=dict(STR,maxLength=128),enabled=BOOL,**FEED_FIELDS)
FEED_PREVIEW=dict(counts=ref('FeedCounts'),kept=dict(type='array',items=STR),
    excluded=dict(type='array',items=obj(dict(name=STR,reason=enum(['blacklist','not_whitelisted','sensitive'])))))
schemas.update(
    SiteImport=obj(dict(sites=dict(type='array',minItems=1,maxItems=25,items={}),dryRun=dict(type='boolean',default=True)),['sites']),
    SiteImportResult=obj(dict(created=REV,results=dict(type='array',items=obj(dict(
        row=dict(type='integer',minimum=1),name=STR,status=enum(['invalid','duplicate','ready','created']),
        reason=enum(['invalid_or_unpublishable_site'])),['row','status'])))),
    SiteBatchDelete=obj(dict(ids=dict(type='array',minItems=1,maxItems=1000,items=dict(type='string',minLength=1,maxLength=128)))),
    SiteBatchDeleteResult=obj(dict(deleted=REV)),
    FeedRunAccepted=obj(dict(runId=STR)),
    FeedDetail=obj(dict(id=STR,name=STR,enabled=dict(type='integer',enum=[0,1]),**FEED_FIELDS)),
    FeedCreate=obj(FEED_WRITE,['name','url']),
    FeedPatch=obj(FEED_WRITE,[]),
    SavedFeed=obj(dict(id=STR,runId=STR)),
    FeedDraftPreview=obj(FEED_FIELDS,['url']),
    FeedSavedPreview=obj(FEED_FIELDS,[]),
    FeedCounts=obj(dict(raw=REV,keep=REV,blacklist=REV,not_whitelisted=REV,sensitive=REV,
        pinned=dict(REV,description='Kept by exact name, included in keep.'))),
    FeedPreviewPart=obj(FEED_PREVIEW),
    FeedPreviewResult=obj(dict(**FEED_PREVIEW,vod=ref('FeedPreviewPart'),live=ref('FeedPreviewPart'))),
)
BACKUP_ID=dict(STR,pattern=r'^[A-Za-z0-9_.:-]{1,128}$')
BACKUP_TAG_IDS=dict(type='array',items=BACKUP_ID,uniqueItems=True)
BACKUP_COMMON=dict(id=BACKUP_ID,enabled=BOOL,ordinal=REV,remark=dict(type='string',maxLength=400),tags=BACKUP_TAG_IDS)
BACKUP_GROUPS=['feeds','sites','customLines','managedLines','lives','tags']
schemas.update(
    BackupTag=obj(dict(id=BACKUP_ID,name=dict(STR,maxLength=50))),
    BackupFeed=obj(dict(**BACKUP_COMMON,name=dict(STR,maxLength=128),**FEED_FIELDS)),
    BackupLine=obj(dict(**BACKUP_COMMON,kind=enum(['sites','custom_lines','subscription_lines']),
        feedId=dict(BACKUP_ID,type=['string','null'],description='Parent feed ID for managed lines. Null for manual entries.'),
        identity=STR,payload=dict(type='object'),priorityOverride=dict(type=['integer','null'],minimum=0),
        settings=dict(type=['object','null'],description='Site metadata. Null for other line types.'))),
    CatalogBackup=obj(dict(format={'const':'cloudtv.catalog'},version={'const':1},
        exportedAt=dict(type='string',format='date-time'),
        feeds=dict(type='array',items=ref('BackupFeed')),lines=dict(type='array',items=ref('BackupLine')),
        tags=dict(type='array',items=ref('BackupTag')))),
    BackupImport=obj(dict(backup=ref('CatalogBackup'),mode=enum(['merge','update']),
        confirm=dict(STR,description='Omit for a preview. Submit the preview token to apply the same selection.')),
        ['backup','mode']),
    BackupItemCounts=obj(dict(created=REV,updated=REV,skipped=REV)),
    BackupChange=obj(dict(category=enum(BACKUP_GROUPS),action=enum(['created','updated']),name=STR,
        previousName=dict(type=['string','null']))),
    BackupImportResult=obj(dict(applied=BOOL,token=STR,counts=obj({k:ref('BackupItemCounts') for k in BACKUP_GROUPS}),
        details=dict(type='array',items=ref('BackupChange')))),
)
ID_LIST=dict(type='array',minItems=1,maxItems=1000,uniqueItems=True,items=dict(type='string',minLength=1,maxLength=128))
BATCH_ITEM=obj(dict(category=ref('Category'),itemId=dict(type='string',minLength=1,maxLength=128)))
schemas.update(
    BootstrapStatus=obj(dict(initialized=BOOL)),
    MemberCreate=obj(dict(username=STR,password=NEW_PASSWORD,role={'const':'vip'}),['username','password']),
    MemberReset=obj(dict(newPassword=NEW_PASSWORD)),
    OwnPassword=obj(dict(currentPassword=PWORD,newPassword=NEW_PASSWORD)),
    Ok=obj(dict(ok=BOOL)),
    FollowBatch={'oneOf': [
        obj(dict(modeRevision=REV,follow={'const':True},items=dict(type='array',minItems=1,maxItems=1000,uniqueItems=True,items=BATCH_ITEM))),
        obj(dict(modeRevision=REV,follow={'const':False},items=dict(type='array',minItems=1,maxItems=1000,uniqueItems=True,items=BATCH_ITEM),enabled=BOOL),['modeRevision','follow','items']),
    ]},
    FollowResult=obj(dict(modeRevision=REV,unchanged=BOOL),['modeRevision']),
    CatalogBatch=obj(dict(category=ref('Category'),ids=ID_LIST,enabled=BOOL,priority=dict(type='integer',minimum=0,maximum=9999),
        remark=dict(type='string',maxLength=400),tags={'oneOf': [
            obj(dict(operation=enum(['add','remove','replace']),tagIds=dict(type='array',minItems=1,maxItems=50,uniqueItems=True,items=STR))),
            obj(dict(operation={'const':'clear'},tagIds=dict(type='array',maxItems=0))),
        ]}),['category','ids']),
    CatalogBatchResult=obj(dict(changed=REV)),
)
paths={}
def route(path,methods,auth='session',body=None,out=None):
    import re
    group=paths.setdefault(path,{})
    for m in methods.split():
        op=dict(operationId=m+'_'+re.sub(r'\W+','_',path).strip('_'),security=[] if auth in ['public','download'] else [{'bearer':[]},{'webCookie':[]}],
            parameters=[dict(name=p,schema=STR,required=True,**{'in':'path'}) for p in re.findall(r'{(\w+)}',path)],
            responses={'200':{'description':'Success'},'default':{'description':'CloudTV error','content':{'application/json':{'schema':ref('Error')}}}})
        op['x-authorization']=auth
        if body and m!='get': op['requestBody']={'required':True,'content':{'application/json':{'schema':ref(body)}}}
        if out: op['responses']['200']['content']={'application/json':{'schema':ref(out)}}
        group[m]=op
for args in [('bootstrap','post','bootstrap-admin','Bootstrap'),('admin/runs','get','admin'),('auth/login','post','public','Login'),('auth/refresh','post','refresh'),('auth/logout','post'),('me','get'),('me/password','post'),('admin/lines/tags/batch','post','admin'),
    ('admin/feeds/{id}','get','admin',None,'FeedDetail'),('admin/feeds/{id}/refresh','post','admin'),('admin/runs/{id}','get','admin'),
    ('catalog','get'),('admin/lines/{id}/tags','put','admin'),('admin/defaults','patch','admin'),('me/follow','put','vip','Follow'),
    ('me/selections','patch','vip','Selections'),('me/subscription','get'),('me/subscription/generate','post'),('me/subscription/rotate','post'),
    ('me/subscription/config','get','session',None,'TVBox'),('me/devices','get'),('me/devices/{id}','delete'),
    ('me/settings/bootstrap','post','bound-device','Settings'),('me/settings/{kind}','get patch','bound-device','Settings'),
    ('pair-tickets','post','tv'),('pairs','get post'),('pairs/{id}/confirm','post','tv'),('pairs/{id}','delete'),
    ('pushes','post','mobile','Push'),('pushes/claim','post','tv'),('pushes/{id}/ack','post','tv'),('pushes/{id}/release','post','tv'),
    ('pushes/{id}','get'),('me/capabilities','get')]:
    route('/api/v2/'+args[0],*args[1:])
for name in ['users','sites','custom-lines','feeds','tags']:
    route('/api/v2/admin/'+name,'get post','admin');route('/api/v2/admin/'+name+'/{id}','patch delete','admin')
route('/api/v2/bootstrap/status','get','public',None,'BootstrapStatus')
route('/api/v2/admin/users','post','admin','MemberCreate')
route('/api/v2/admin/users/{id}/password','post','admin','MemberReset','Ok')
route('/api/v2/me/password','post','session','OwnPassword')
route('/api/v2/me/follow/batch','patch','vip','FollowBatch','FollowResult')
route('/api/v2/admin/catalog/batch','patch','admin','CatalogBatch','CatalogBatchResult')
route('/api/v2/admin/backup','get','admin',None,'CatalogBackup')
route('/api/v2/admin/backup/import','post','admin','BackupImport','BackupImportResult')
backup_export=paths['/api/v2/admin/backup']['get']
backup_export['description']=('Export a catalog up to 4 MiB with feed addresses, rules, saved lines, tags, remarks and ordering. '
    'Treat the response as private. File encryption and decryption take place in the browser.')
backup_import=paths['/api/v2/admin/backup/import']['post']
backup_import['description']=('Preview the supplied catalog before confirmation. Merge adds only missing entries. '
    'Update also changes matching entries. Both modes retain unrelated data and avoid fetching upstream sources.')
backup_import['parameters'].append(dict(name='X-CSRF-Token',required=False,schema=STR,
    description='Required for cookie-authenticated requests.',**{'in':'header'}))
for operation in (backup_export,backup_import):
    operation['responses']['413']=dict(description='backup_too_large',content={'application/json':{'schema':ref('Error')}})
for status,desc in [('400','invalid_backup'),('409','backup_conflict or backup_changed. Review a fresh preview before retrying.')]:
    backup_import['responses'][status]=dict(description=desc,content={'application/json':{'schema':ref('Error')}})
route('/api/v2/admin/sites/import','post','admin','SiteImport','SiteImportResult')
route('/api/v2/admin/sites/delete-batch','post','admin','SiteBatchDelete','SiteBatchDeleteResult')
paths['/api/v2/admin/sites/import']['post']['description'] = 'Only dryRun=false writes. Report invalid/duplicate rows without overwriting existing sites. Input is normalized and validated as a TVBox site; it is not fetched.'
site_delete = paths['/api/v2/admin/sites/delete-batch']['post']
site_delete['description'] = 'Delete selected records from the sites category only; report a conflict rather than partially committing a stale or mixed-category selection.'
site_delete['responses']['409'] = {'description':'Selection changed or included non-site IDs; no sites deleted.', 'content':{'application/json':{'schema':ref('Error')}}}
for path,method,body in [('/api/v2/admin/feeds','post','FeedCreate'),('/api/v2/admin/feeds/{id}','patch','FeedPatch')]:
    route(path,method,'admin',body,'SavedFeed')
    paths[path][method]['description'] = 'Save the feed and queue a refresh. VOD and live sources have separate filters. Live filters start empty. Omitted fields retain their saved values on update.'
for path,body in [('/api/v2/admin/feeds/preview','FeedDraftPreview'),('/api/v2/admin/feeds/{id}/preview','FeedSavedPreview')]:
    route(path,'post','admin',body,'FeedPreviewResult')
    paths[path]['post']['description'] = 'Preview the combined result and separate VOD and live results. No feed, job, cache or line changes. A saved feed supplies omitted fields.'
refresh = paths['/api/v2/admin/feeds/{id}/refresh']['post']
refresh['description'] = 'Immediately queue a manual fetch and filter run for one feed. Poll /api/v2/admin/runs/{id}. This is not subscription snapshot generation.'
refresh['responses'].pop('200')
refresh['responses']['202'] = dict(description='Fetch run accepted, not completed', content={'application/json':{'schema':ref('FeedRunAccepted')}})
route('/s/{token}/tvbox.json','get','download',None,'TVBox')
route('/health','get','public')
bootstrap=paths['/api/v2/bootstrap']['post']
bootstrap['security']=[{'bearer':[]}]
bootstrap['description']='Install-only operation protected by the deployment bootstrap bearer; atomically creates the sole administrator. No browser/client credential is built in.'
bootstrap['responses']['201']=bootstrap['responses'].pop('200')
paths['/api/v2/bootstrap/status']['get']['description']='Reports only whether the site has been initialized; never returns account identifiers or installation credentials.'
paths['/api/v2/admin/users']['post']['responses']['201']=paths['/api/v2/admin/users']['post']['responses'].pop('200')
def conflict(path,method,desc):
    paths['/api/v2/'+path][method]['responses']['409']={'description':desc,'content':{'application/json':{'schema':ref('Error')}}}
conflict('bootstrap','post','Already initialized. No administrator created.')
conflict('me/follow/batch','patch','Mode revision or selected entries changed. No selected entries were changed.')
conflict('admin/catalog/batch','patch','Selected entries or labels changed. Nothing was partially committed.')
paths['/api/v2/me/follow/batch']['patch']['description']='Change only the selected entries. Unfollow preserves their current value unless enabled is included; includes no change to the category new-item policy.'
paths['/api/v2/admin/catalog/batch']['patch']['description']='Enable, prioritize, and update tags or remarks for selected entries in one category. At least one update field is required; no source URL, payload, or link identity changes.'
paths['/api/v2/admin/users/{id}/password']['post']['description']='Resets an existing member’s password and revokes the member’s existing sessions. Never resets any administrator; own-password changes use /me/password.'

for path in ['/api/v2/me/subscription/config','/s/{token}/tvbox.json']:
    paths[path]['get']['responses']['304']={'description':'Not modified: authorized ETag matches the current revision'}
for path,method in [('/api/v2/me/follow','put'),('/api/v2/me/selections','patch'),('/api/v2/me/settings/{kind}','patch')]:
    for code in ('409','412'):paths[path][method]['responses'][code]={'description':'Stale revision / conflicting change. Fetch latest state before explicit retry.'}
route('/api/v2/admin/custom-lines','post','admin','CustomLineWrite','SavedLine')
route('/api/v2/admin/custom-lines/{id}','patch','admin','CustomLineWrite','SavedLine')
conflict('admin/custom-lines/{id}','patch','A saved line cannot switch between live and on-demand.')
schedule_path='/api/v2/me/series-schedule'
schemas['SeriesEntry']=obj(dict(title=dict(STR,maxLength=100),days=dict(type='integer',minimum=0,maximum=127,description='Weekday bits, Monday = 1 through Sunday = 64. Zero means unscheduled.'),year=dict(STR,pattern='^[0-9]{4}$'),site=dict(STR,pattern='^ct_[A-Za-z0-9_-]{1,100}$'),vod=dict(STR,pattern='^[A-Za-z0-9._-]{1,128}$')),['title','days'])
series_items=dict(type='array',maxItems=200,items=ref('SeriesEntry'))
schemas['SeriesScheduleWrite']=obj(dict(items=series_items))
schemas['SeriesSchedule']=obj(dict(revision=REV,items=series_items))
route(schedule_path,'get patch','bound-android','SeriesScheduleWrite','SeriesSchedule')
for op in paths[schedule_path].values():
    op['security']=[{'bearer':[]}]
    op['description']='Account schedule only. Titles are unique. Public managed site and video identifiers must be provided together. Devices check release status locally.'
paths[schedule_path]['get']['responses']['304']={'description':'Schedule has not changed.'}
paths[schedule_path]['patch']['parameters'].append(dict(name='If-Match',required=True,schema=STR,**{'in':'header'}))
paths[schedule_path]['patch']['responses']['412']={'description':'Schedule changed. Read and merge before retrying.'}
paths[schedule_path]['patch']['responses']['428']={'description':'A quoted revision is required.'}
media_path='/api/v2/me/media-settings'
route(media_path,'get patch','web-only','MediaSettingsPatch','MediaSettings')
for op in paths[media_path].values():
    op['security']=[{'webCookie':[]}]
    op['description']='Private account settings. Browser responses only report whether each key exists.'
paths[media_path]['patch']['parameters'].append(dict(name='X-CSRF-Token',required=True,schema=STR,**{'in':'header'}))
conflict('me/media-settings','patch','Stale account revision. Reload before retrying.')
route(media_path+'/device','get','bound-android',None,'DeviceMediaSettings')
device_media=paths[media_path+'/device']['get']
device_media['security']=[{'bearer':[]}]
device_media['description']='Bound Android devices only, no shared caching. TV receives TMDB only. Phone and tablet also receive MDBList and rating visibility. Only enabled providers include a key.'
device_media['parameters'].append(dict(name='If-None-Match',required=False,schema=STR,**{'in':'header'}))
device_media['responses']['200']['headers']={'ETag':dict(schema=STR,description='Schema, client kind and account settings revision')}
device_media['responses']['304']={'description':'The authorized device already has the current settings.'}
from library_contract import extend
route('/api/v2/pushes/{id}/renew','post','tv')  # Existing lease renewal is part of the baseline wire API.
extend(paths,schemas,route,write)
from library_identity_contract import extend as extend_identity
extend_identity(paths,schemas,write)
write('openapi.json',dict(openapi='3.1.0',info=dict(title='CloudTV Data Station',version='2.0.0'),paths=paths,
    components=dict(schemas=schemas,securitySchemes={'bearer':dict(type='http',scheme='bearer'),'webCookie':dict(type='apiKey',name='__Host-ct-session',**{'in':'cookie'})})))
write('settings-v1.json',dict(schema=1,clientKinds=KINDS,portable=SETTINGS,sameKindFields=EACH,perKindOnly=['videoEngine','hardwareDecode','HDR','remoteNavigation','gestures'],
    localOnly=['credentials','paths','history','favorites','privateSpace','rawSubscriptions','deviceId']))
write('fixtures/compatible.json',{'sites':[dict(key='ct_sample',name='CloudTV synthetic',type=1,api='https://media.example.invalid/api',searchable=1,quickSearch=1),dict(key='ct_xml_demo',name='CloudTV XML sample',type=0,api='https://media.example.invalid/xml'),dict(key='ct_type4_demo',name='CloudTV HTTP sample',type=4,api='https://media.example.invalid/http4')],'lives':[],'parses':[]})
write('fixtures/empty.json',dict(sites=[],lives=[],parses=[]));write('fixtures/invalid.json',dict(error='not a TVBox config'))
write('fixtures/states.json',dict(schema=1,globalFollowed=dict(modeRevision=1,following=8,total=8,eligible=6),
    feedBOff=dict(modeRevision=2,following=7,total=8,eligible=3),allIndependent=dict(modeRevision=3,following=0,total=8),
    expired=dict(status=401,error='expired'),disabled=dict(status=403,error='forbidden'),adminRouteForVip=dict(status=403,error='forbidden'),
    messageStates=dict(queued=['claimed','expired','failed'],claimed=['queued','played','rejected','failed','expired'],played=[],rejected=[],failed=[],expired=[])))
