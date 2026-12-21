"""Generate the identity extension without modifying the frozen v1 contract file."""
from copy import deepcopy

def extend(paths, schemas, write):
    ref=lambda s:{'$ref':'#/components/schemas/'+s}
    def obj(p,optional=()):return dict(type='object',properties=p,required=[k for k in p if k not in optional],additionalProperties=False)
    def arr(x,n,min=0):return dict(type='array',items=x,maxItems=n,minItems=min)
    def num(a=0,b=9007199254740991):return dict(type='integer',minimum=a,maximum=b)
    def opt(x):return {'anyOf':[x,{'type':'null'}]}
    def text(n):return dict(type='string',minLength=1,maxLength=n)
    def enum(*v):return {'enum':list(v)}
    c=lambda v:{'const':v}
    ops0=schemas['LibraryOperation']['oneOf']
    uuid=ops0[0]['properties']['mediaId'];slug={'type':'string','pattern':'^[A-Za-z0-9._-]{1,64}$'}
    day={'type':'string','pattern':'^[0-9]{8}$','description':'Real Gregorian YYYYMMDD'}
    scope={'oneOf':[obj(dict(kind=c('whole'))),obj(dict(kind=c('season'),season=num(1,999))),obj(dict(kind=c('absolute'),**{'from':num(1,1000000),'to':num(1,1000000)})),obj(dict(kind=c('date'),**{'from':day,'to':day}))]}
    mapping=obj(dict(formatVersion=c(1),mode=enum('identity','linear','date','range','special','explicit'),segments=arr(obj({'from':num(1,1000000),'to':num(1,1000000),'season':num(1,999),'first':num(1,1000000)}),8),exceptions=arr(obj({'from':slug,'to':slug}),16)))
    ev=arr(enum('verified_catalog','unique_episode','same_cut','manual','typed_external_id','confirmed_mapping','episode_titles','verified_credits','same_timeline','natural_completion','observed_playback'),8,1)
    edition=obj(dict(editionId=slug,kind=enum('main','cut','part','collection','special','theatrical','extended','director','other'),label=text(96)))
    prov=obj({k:obj(dict(type=enum('movie','series'),method=enum('origin','manual','cross_verified'))) for k in ('imdb','tmdb','douban')},('imdb','tmdb','douban'))
    p=dict(normalizedTitle=text(256),aliases=arr(text(200),5),directors=arr(text(200),2),cast=arr(text(200),5),region=text(256),episodeCount=num(1,100000),finished={'type':'boolean'},idProvenance=prov,editions=arr(edition,8))
    profile=obj({k:opt(v) for k,v in p.items()},p);profile['description']='Max 2048 UTF-8 JSON bytes; null never erases established identity.'
    schemas['IdentityScopeV2']=scope;schemas['IdentityMappingV2']=mapping;schemas['IdentityProfileV2']=profile
    extra=dict(scope=ref('IdentityScopeV2'),mapping=ref('IdentityMappingV2'),evidence=ev,ruleVersion=num(1,65535))
    add=dict(profile=ref('IdentityProfileV2'),category=enum('movie','series','anime','short','variety','documentary','other'))
    pointer=dict(sourceId=uuid,sourceRevision=num(1),sourceOpIndex=num(0,6))
    variants=[]
    for entry in deepcopy(ops0):
        ps=entry['properties'];t=ps['type']['const']
        if t=='media.merge':continue
        if t=='media.upsert':ps.update(add)
        if t=='source.bind':
            ps.update(extra,mediaRevision=num());entry['required']+=list(extra)+['mediaRevision']
            entry['allOf']=[{'if':{'properties':{'matchType':c('verified')}},'then':{'properties':{'evidence':{'contains':enum('typed_external_id','verified_catalog','verified_credits','confirmed_mapping','episode_titles','manual')}}}}]
        if t in ('history.update','progress.update','progress.complete','progress.restart'):
            ps.update(pointer)
            entry['dependentRequired']={'sourceRevision':['sourceId'],'sourceId':['sourceRevision']}
            entry['not']={'required':['sourceOpIndex','sourceId']}
        variants.append(entry)
    def op(t,fields):return obj(dict(type=c(t),baseRevision=num(),observedRevision=num(),mediaId=uuid,sourceId=uuid,**fields),('observedRevision',))
    variants+=[op('source.map',dict(mediaRevision=num(),mapping=ref('IdentityMappingV2'),ruleVersion=num(1,65535),evidence=ev)),op('source.review',dict(action=enum('confirm','dispute'),reasonCode=enum('manual_confirm','id_conflict','cut_conflict','scope_conflict','wrong_binding','reused_id','mapping_conflict'))),op('source.split',dict(parts=arr(obj(dict(mediaId=uuid,mediaRevision=num(),scope=ref('IdentityScopeV2'),mapping=ref('IdentityMappingV2'),matchType=enum('confirmed','verified'),evidence=ev)),5,1)))]
    schemas['LibraryOperationV2']={'oneOf':variants}
    request=deepcopy(schemas['LibraryRequest']);schemas['LibraryRequestV2']=request
    for v in request['oneOf']:v['properties']['schemaVersion']=c(2)
    request['oneOf'][1]['properties']['operations']['items']=ref('LibraryOperationV2')
    chang=deepcopy(schemas['LibraryChange'])
    for v in chang['oneOf'][:-1]:
        ps=v['properties'];k=ps['kind']['const'];q=ps['value']['properties']
        if k=='media':q.update(add)
        elif k=='source':q.update(extra,status=enum('active','disputed'),reasonCode=text(64))
        elif k in ('history','progress'):q.update(sourceId=opt(uuid),sourceRevision=opt(num()))
    schemas['LibraryChangeV2']=chang
    page=deepcopy(schemas['LibraryPage']);page['properties'].update(schemaVersion=c(2),changes=arr(ref('LibraryChangeV2'),100));schemas['LibraryPageV2']=page
    st=deepcopy(schemas['LibraryState']);st['properties'].update(schemaVersion=c(2),accountSchema=enum(1,2),identityBytes=num(),identityBytesLimit=c(8388608));st['required']+=['accountSchema','identityBytes','identityBytesLimit'];schemas['LibraryStateV2']=st
    cap=obj(dict(enabled={'type':'boolean'},supportedSchemas=arr(enum(1,2),2),accountSchema=enum(1,2),mappingVersion=c(1),profileBytes=c(2048),sourceExtraBytes=c(2048),identityBytes=c(8388608),maxRanges=c(32),maxSegments=c(8),maxExceptions=c(16)))
    schemas['LibraryIdentityCapability']=cap
    p=paths['/api/v2/me/capabilities']['get']['responses']['200']['content']['application/json']['schema'];p['properties']['libraryIdentity']=ref('LibraryIdentityCapability')
    for k in ('sync','state','snapshot'):
        u=paths['/api/v2/me/library/'+k]['post' if k=='sync' else 'get']
        u.setdefault('parameters',[]).append(dict(name='X-Library-Schema',**{'in':'header'},required=False,schema={'enum':['1','2']}))
        name='LibraryState' if k=='state' else 'LibraryPage'
        u['responses']['200']['content']['application/json']['schema']={'oneOf':[ref(name),ref(name+'V2')]}
        if k=='sync':u['requestBody']['content']['application/json']['schema']={'oneOf':[ref('LibraryRequest'),ref('LibraryRequestV2')]}
    # Preserve v1; point both independent clients at the same checked-in wire examples.
    write('library-v2.json',{'$schema':'https://json-schema.org/draft/2020-12/schema','title':'CloudTV native library v2','schemaVersion':2,'x-examples-file':'fixtures/library-sync-v2.json','x-error-semantics':{'scope_overlap':409,'mapping_conflict':409,'source_stale':409,'source_disputed':409,'schema_upgrade_required':409,'quota_exceeded':409,'rate_limited':429,'library_identity_paused':503},'$ref':'#/components/schemas/LibraryRequestV2','components':{'schemas':{k:v for k,v in schemas.items() if k.startswith(('Library','Identity'))}}})
