"""Build the independently versioned native library contract (no deployment)."""
def extend(paths, schemas, route, write):
    ref=lambda name:{'$ref':'#/components/schemas/'+name}
    def obj(fields,optional=()):return {'type':'object','properties':fields,'required':[k for k in fields if k not in optional],'additionalProperties':False}
    def enum(*s):return {'enum':list(s)}
    def num(lo=0,hi=9007199254740991):return {'type':'integer','minimum':lo,'maximum':hi}
    def string(n):return {'type':'string','minLength':1,'maxLength':n}
    def arr(v,n):return {'type':'array','maxItems':n,'items':v}
    def nullable(v):return {'anyOf':[v,{'type':'null'}]}
    u={'type':'string','pattern':'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'}
    code={'type':'string','pattern':'^[a-zA-Z0-9._-]{1,64}$'}
    rev=num();boolean={'type':'boolean'}
    media=dict(mediaId=u,title=string(160),year=nullable(num(1800,2200)),mediaType=enum('movie','series','variety','other'),season=nullable(num(0,999)),externalIds=obj({k:{'type':'string','pattern':'^[a-zA-Z0-9-]{1,40}$'} for k in ('imdb','tmdb','douban')},('imdb','tmdb','douban')))
    m=dict(mediaId=u);episode=dict(**m,editionId=code,episodeId=code);play=dict(**episode,positionMs=num(0,604800000),durationMs=nullable(num(1,604800000)),playSessionId=u,sessionSeq=num(1));source=dict(**m,lineId=string(128),vodId=string(256),editionId=code,matchType=enum('verified','confirmed'))
    history=dict(**episode,lineId=nullable(string(128)))
    inputs={'media.upsert':media,'media.merge':{**m,'targetMediaId':u,'targetRevision':rev,'confirmed':{'const':True}},'source.bind':source,'source.unbind':{**m,'sourceId':u},'favorite.add':m,'favorite.remove':m,'favorite.pin':{**m,'pinnedRank':nullable(num(1,10))},'history.update':history,'history.hide':m,'history.remove':{**m,'clearProgress':boolean},'history.clear':dict(clearProgress=boolean),'progress.update':{**play,'intent':enum('tick','seek','takeover')},'progress.complete':play,'progress.restart':play}
    def op(t,f):return obj({'type':{'const':t},'baseRevision':rev,'observedRevision':rev,**f},('observedRevision',))
    ops=[op(k,v) for k,v in inputs.items()]+[op('progress.clear',dict(scope={'const':k},**v)) for k,v in [('episode',episode),('media',m),('all',{})]]
    schemas['LibraryOperation']={'oneOf':ops}
    limits=obj({k:{'const':v} for k,v in dict(favorites=500,history=200,progress=5000,pinnedFavorites=10,sourcesPerMedia=5).items()})
    schemas['LibraryCapability']=obj(dict(enabled=boolean,schemaVersion={'const':1},maxBatchSize={'const':8},maxPageSize={'const':100},progressIntervalSeconds={'enum':[60,90]},limits=limits))
    schemas['LibraryState']=obj(dict(schemaVersion={'const':1},revision=rev,minRevision=rev,deviceSeq=rev,counts=obj({k:rev for k in ('favorites','pinnedFavorites','history','progress')}),limits=limits))
    info=dict(schemaVersion={'const':1},cursor=rev,limit=num(1,100))
    schemas['LibraryRequest']={'oneOf':[obj(dict(**info,operations=arr({},0),page=string(2048)),('limit','page')),obj(dict(**info,batchId=u,deviceSeq=num(1),operations={**arr(ref('LibraryOperation'),8),'minItems':1}),('limit',))]}
    aliases=obj({'from':u,'to':u});data={'media':obj(media),'source':obj({**source,'sourceId':u}),'alias':aliases,'favorite':obj({**m,'addedAt':rev,'pinnedRank':nullable(num(1,10))}),'history':obj({**history,'watchedAt':rev,'hidden':boolean}),'progress':obj({**play,'progressId':u,'completed':boolean,'intentRevision':rev})}
    change=dict(key=string(256),revision=rev)
    schemas['LibraryChange']={'oneOf':[obj(dict(**change,kind={'const':k},deleted={'const':False},value=v)) for k,v in data.items()]+[obj(dict(**change,kind=enum(*data),deleted={'const':True},value={'type':'null'}))]}
    schemas['LibraryReceipt']=obj(dict(batchId=u,deviceSeq=num(1),appliedRevision=rev,replayed=boolean,mediaAliases=arr(aliases,128)))
    schemas['LibraryPage']=obj(dict(schemaVersion={'const':1},revision=rev,nextCursor=nullable(rev),hasMore=boolean,nextPage=nullable(string(2048)),receipt=nullable(ref('LibraryReceipt')),changes=arr(ref('LibraryChange'),100)))
    schemas['LibraryError']=obj(dict(error=string(80),requestId=string(100),opIndex=num(0,7),kind=enum(*data),reason=string(100),currentRevision=rev,current={'oneOf':[{'type':'object'},{'type':'null'}]},resource=string(64),limit=rev,count=rev,deviceSeq=rev,receipt=ref('LibraryReceipt')),('opIndex','kind','reason','currentRevision','current','resource','limit','count','deviceSeq','receipt'))
    for name,method,inp,out in [('state','get',None,'LibraryState'),('sync','post','LibraryRequest','LibraryPage'),('snapshot','get',None,'LibraryPage')]:
        p='/api/v2/me/library/'+name;route(p,method,'bound-native-bearer',inp,out);o=paths[p][method];o['security']=[{'bearer':[]}];o['description']='Current authenticated native device/account only; private, no-store. No user-id override.'
        for status in (400,401,403,409,413,415,429,500,503):o['responses'][str(status)]={'description':'Typed library error; never discard unacknowledged edits.', 'content':{'application/json':{'schema':ref('LibraryError')}}}
        o['responses']['default']['content']['application/json']['schema']=ref('LibraryError')
        if name=='snapshot':o['parameters']=[{'name':k,'in':'query','required':False,'schema':s} for k,s in [('limit',num(1,100)),('page',string(2048))]]
    for p,v in [('me/capabilities',{'version':rev,'managedSubscription':boolean,'danmu':boolean,'librarySync':ref('LibraryCapability')}),('me',dict(id=string(128),username=string(80),role=enum('admin','vip'),kind=nullable(string(32)),deviceId=nullable(u),modeRevision=rev,libraryRevision=rev))]:
        paths['/api/v2/'+p]['get']['responses']['200']['content']={'application/json':{'schema':obj(v,('libraryRevision',))}}
    write('library-v1.json',{'$schema':'https://json-schema.org/draft/2020-12/schema','title':'CloudTV native library envelope','schemaVersion':1,'$ref':'#/components/schemas/LibraryRequest','components':{'schemas':{k:v for k,v in schemas.items() if k.startswith('Library')}}})
    write('fixtures/library-sync-v1.json',{'pull':{'schemaVersion':1,'cursor':0,'operations':[]},'write':{'schemaVersion':1,'cursor':0,'batchId':'10000000-0000-4000-8000-000000000001','deviceSeq':1,'operations':[{'type':'media.upsert','baseRevision':0,'mediaId':'20000000-0000-4000-8000-000000000001','title':'Example','year':None,'season':None,'mediaType':'movie','externalIds':{}},{'type':'favorite.add','baseRevision':0,'mediaId':'20000000-0000-4000-8000-000000000001'}]},'conflict':{'error':'conflict','requestId':'synthetic','opIndex':0,'kind':'progress','currentRevision':4,'reason':'stale_session'}})
