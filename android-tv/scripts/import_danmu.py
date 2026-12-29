# SPDX-License-Identifier: GPL-3.0-only
"""Reproduce the packaged tv-only adaptation of Old's pinned AGPLv3 engine, offline."""
import hashlib
import re
import shutil
from pathlib import Path

tv = Path(__file__).resolve().parents[1]
source = tv.parents[1] / "Old/app/src/main/assets/local_danmaku"
assets = tv / "src/main/assets/local_danmaku"
original = (source / "engine.js").read_bytes()
if hashlib.sha256(original).hexdigest() != "c5093406457902bf763d32f13a663ccc9daab9309704de5ce3f346b6656e3e7a":
    raise ValueError("Unexpected engine version")
engine = original.decode("utf-8")


def replace(old, new):
    global engine
    if engine.count(old) != 1:
        raise ValueError("Ambiguous edit " + old)
    engine = engine.replace(old, new)


# Use only the five direct providers and 360. The native host enforces its own allowlist.
replace('SOURCE_ORDER:"douban,360,renren,hanjutv"', 'SOURCE_ORDER:"tencent,iqiyi,youku,bilibili,imgo,360"')
replace('sourceOrder:["douban","360","renren","hanjutv"]', 'sourceOrder:["tencent","iqiyi","youku","bilibili","imgo","360"]')
replace('VOD_REQUEST_TIMEOUT:"10000"', 'VOD_REQUEST_TIMEOUT:"3000"')
replace('TENCENT_CONCURRENCY:"8"', 'TENCENT_CONCURRENCY:"2"')
replace('try{return await n()}finally{Tx()}', 'return await n()')
replace('T.logLevel="error",_x(),c0=!0', 'T.logLevel="error",c0=!0')
# Remove inherited static search identifiers, example cookies and unused service endpoints.
# Keep the license links, the engine's synthetic origin and only explicitly enabled platforms.
replace('this._useFallbackCna=!1,this._fallbackCna=null', 'this._useFallbackCna=!0,this._fallbackCna=null')
engine, trimmed = re.subn(r',H38:"[^"]+",H42:"[^"]+",Uk:"[^"]+",Cookie:"[^"]+"', '', engine)
if trimmed != 1:
    raise ValueError("Unexpected Tencent search headers")
replace('https://www.bilibili.com${t}', 'https://www.bilibili.com/${t.replace(/^[/]+/,"")}')
# Supplementary search calls only the pinned client adapters. Omit inherited
# installation identifiers, and require explicit episode metadata for automatic matches.
engine, devices = re.subn(r'sid:"[A-Za-z0-9]+",copyrightTerminal:3', 'copyrightTerminal:3', engine)
if devices != 1:
    raise ValueError("Unexpected Migu identifier")
engine, devices = re.subn(r'deviceId=t.deviceId\|\|"[^"]+",this.deviceInfo=t.deviceInfo\|\|"[^"]+"',
                          'deviceId=t.deviceId||Ta("0123456789abcdef",16),this.deviceInfo=t.deviceInfo||"Android"', engine)
if devices != 1:
    raise ValueError("Unexpected Aiyifan identifier")
replace('https://${this.API_CONFIG.WIN_HOST}/search/comprehensive/precise-mixed',
        'https://api.pleasfun.com/search/comprehensive/precise-mixed')
replace('https://${this.API_CONFIG.WEB_HOST}/m-station/drama/page',
        'https://api.rrmj.plus/m-station/drama/page')
replace('e.episodeNo)!=null?p:r+1,a=Number(s)', 'e.episodeNo)!=null?p:0,a=Number(s)')
replace('serialNo:Number.isFinite(a)&&a>0?a:r+1', 'serialNo:Number.isFinite(a)&&a>0?a:0')
replace('buildEpisodeLink(t,e){var a,o;', 'buildEpisodeLink(t,e){var a,o;if(!(t&&t.serialNo>0||e&&e.serialNo>0))return null;')
replace('s.episodeTitle||s.title||`\\u7B2C${a+1}\\u96C6`', 's.episodeTitle||s.title||""')
replace('if(!e)return{success:!0,animes:[]};let r=new URL("/api/v2/search/anime",mo)',
        'if(!e)return{success:!0,animes:[]};if(t.ctSupplement===true)return await ctSupplement(e);'
        'let r=new URL("/api/v2/search/anime",mo)')

enabled = {
    "m.douban.com", "jadeite.migu.cn", "v3-sc.miguvideo.com", "webapi.miguvideo.com",
    "m.so.tv.sohu.com", "tv.sohu.com", "so.le.com", "www.le.com",
    "hxqapi.hiyun.tv", "api.xiawen.tv", "api.pleasfun.com", "api.rrmj.plus",
    "api.tripdata.app", "rankv21.tripdata.app", "www.yfsp.tv",
    "omni.invalid", "github.com",
    "api.so.360kan.com", "api.web.360kan.com",
    "pbaccess.video.qq.com", "v.qq.com", "vv.video.qq.com", "dm.video.qq.com",
    "www.iqiyi.com", "pcw-api.iq.com", "pcw-api.iqiyi.com", "mesh.if.iqiyi.com", "cmts.iqiyi.com",
    "www.bilibili.com", "api.bilibili.com", "app.bilibili.com",
    "mobileso.bz.mgtv.com", "pcweb.api.mgtv.com", "www.mgtv.com", "galaxy.bz.mgtv.com",
    "www.youku.com", "openapi.youku.com", "search.youku.com", "v.youku.com", "acs.youku.com",
}


def allowed_url(match):
    if match[1] in enabled and match[0].startswith("https:"):
        return match[0]
    return "https://disabled.invalid/"


engine = re.sub(r'https?://(\$\{[^}]+\}|[A-Za-z0-9.:-]+)', allowed_url, engine)
# Publish only completed, non-truncated direct groups. A timed-out pipeline can never publish
# a late preview. The other sources still settle normally, including for manual searches.
replace('D=await Promise.allSettled(M.map(x=>x.promise))',
        '''D=await Promise.allSettled(M.map(x=>Promise.race([x.promise,new Promise((_,reject)=>
setTimeout(()=>reject(Error("timeout")),globalThis.__ctSearchMs))]).then(()=>{
if(!["tencent","iqiyi","youku","bilibili","imgo"].includes(x.key)||typeof globalThis.DanmakuHost.group!=="function"||
!x.animes.length||x.animes.length>48)return;
try{
const animes=ctSnapshot(x.animes,x.detailStore);
if(animes.length===x.animes.length&&animes.every(a=>a.source===x.key&&
a.__episodes.length>0&&a.__episodes.length<=1000))
globalThis.DanmakuHost.group(JSON.stringify({success:true,animes}));
}catch{}
})))''')

# Preserve actual source labels. List position is never a reliable episode label.
replace(r'this.buildEpisodeTitle(p)||`\u7B2C${h+1}\u96C6`', 'this.buildEpisodeTitle(p)||"未标集号"')
replace('order:C!==void 0?C:f.length', 'order:C==null?"":C')
replace('a.title||String(o+1),l=a.long_title', 'a.title||"未标集号",l=a.long_title')
replace('A.index_title||A.index||(_+1).toString()', 'A.index_title||A.index||"未标集号"')
# The Bilibili search and season endpoints may already include long_title in title.
# Test the separate field rather than stripping legitimate repeated words from a name.
replace('I&&I!==D&&(N+=` ${I}`)', 'I&&I!==D&&!String(N).trim().endsWith(" "+String(I).trim())&&(N+=` ${I}`)')
replace('l&&l!==u&&(c+=` ${l}`)', 'l&&l!==u&&!String(c).trim().endsWith(" "+String(l).trim())&&(c+=` ${l}`)')
replace('let i=t.displayName||t.title,s=', 'let i=t.displayName||t.title||"未标集号",s=')
replace(r'`\u7B2C${e}\u671F ${(u=(c=t.published)==null?void 0:c.split(" ")[0])!=null?u:""} ${i}`', 'i')
replace(r'return/^第\d+集/.test(i)?i:`\u7B2C${e}\u96C6 ${i}`', 'return i')
replace(r'`\u3010${l.seriesSite}\u3011 \u7B2C${p+1}\u96C6`',
        r'`\u3010${l.seriesSite}\u3011 ${g.playlink_num?"第"+g.playlink_num+"集":"未标集号"}`')
replace('name:(f+1).toString(),url:d,sort:(f+1).toString()', 'name:"",url:d,sort:(f+1).toString()')
replace('let h=d.url,p=f+1;l.push({name:String(p)', 'let h=d.url,p=d.playlink_num||"";l.push({name:String(p)')
replace(r'`\u3010${p}\u3011 \u7B2C${b.name}\u96C6`',
        r'`\u3010${p}\u3011 ${b.name?"第"+b.name+"集":"未标集号"}`')

# The short 360 listing frequently omits episode numbers. Join only an exact title's
# links against the platform's detailed list. Never derive episode numbers from order.
replace('if(T.vodAllowedPlatforms.includes(l.seriesSite))for(let p=0;p<l.seriesPlaylinks.length;p++){let g=l.seriesPlaylinks[p],y="";',
        'let ctSeries=await ct360Labels(this,l,d,e);if(T.vodAllowedPlatforms.includes(l.seriesSite))for(let p=0;p<ctSeries.length;p++){let g=ctSeries[p],y="";')
replace('typeof g=="string"&&(y=l.playlinks&&l.playlinks[l.seriesSite]?l.playlinks[l.seriesSite]:"")',
        'typeof g=="string"&&(y=/^https?:/.test(g)?g:"")')

# Use the public TV ID already paired with the iQIYI episode page in the catalogue.
# Keep the original metadata / displayBarrage check and the page lookup for missing IDs.
replace('order:C==null?"":C,link:x', 'order:C==null?"":C,link:ctIqiyiPage(x,I)')
replace('id:C,title:x,order:E,link:v', 'id:C,title:x,order:E,link:ctIqiyiPage(v,C)')
replace('Dt(t)!==null||r==null||r===""', 'Dt(t)!==null||r==null||r===""||r===0||r==="0"')
replace('async getEpisodeDanmuSegments(t){m("info","[iqiyi]',
        'async getEpisodeDanmuSegments(t,ctKnown){m("info","[iqiyi]')
replace('i,s;try{let d=t.match(/v_', 'i,s;if(ctKnown){i=ctKnown}else try{let d=t.match(/v_')
replace('if(!a&&s&&s!==i)', 'if(!a&&ctKnown)return this.getEpisodeDanmuSegments(t);if(!a&&s&&s!==i)')

# Mango's V2/V3 search cards can represent different cuts of the same show. Retain their
# individual titles and IDs. Use the original classifier, sorting and explicit t2 + t1 labels.
replace('if(u.type==="mediaRebirthV2")for(let l of u.data){if(l.source&&l.source!=="imgo"||!l.clipId)',
        'if(u&&["mediaRebirthV2","mediaRebirthV3"].includes(u.type)&&Array.isArray(u.data))'
        'for(let l of u.data){if(!l||l.source&&l.source!=="imgo"||!ctMangoId(l.clipId)||'
        'typeof l.title!=="string"||!l.title.trim()||c.some(row=>row.mediaId===String(l.clipId)))')
start = engine.index('async getEpisodes(t){try{m("info",`[mango]')
replace(engine[start:engine.index('let a=/^(.*?)(抢先', start)],
        'async getEpisodes(t){try{let e=await ctMangoCatalogue(t);')
replace('let a=/^(.*?)(抢先(看|版)|加更', 'let a=/^(.*?)(抢[先鲜]|加更')
# A numbered issue's subtitle can mention a preview or contain an ordinary word ending
# in 篇. Only the label before the colon identifies the cut. Keep the full display title.
replace('陪看(记)?|.{3,}篇|影评', '陪看(记)?|特别篇|先导篇|影评')
replace('a.test(l)?(m("info",`[mango]', 'a.test(l.split(/[：:]/,1)[0])?(m("info",`[mango]')
start = engine.index('async _getMovieEpisode(t){try{m("info",`[mango]')
replace(engine[start:engine.index('_processVarietyEpisodes(t){', start)],
        'async _getMovieEpisode(t){return (await ctMangoCatalogue(t)).find(row=>String(row.isIntact)==="1")}')
# The TV requests only the minutes intersecting its window. Drop the whole-show downloader,
# the remote CDN selector, and the upstream catch-all that returns [] on transport failures.
start = engine.index('async getEpisodeDanmu(t){m("info","[mango]')
replace(engine[start:engine.index('formatComments(t){', start)],
        'async getEpisodeDanmuSegments(t,start,end){return ctMangoSegments(t,start,end)}'
        'async getEpisodeSegmentDanmu(t){return ctMangoItems(t)}')
replace('let r=Rl(t.color_left),i=Rl(t.color_right)', 'let r=Rl(t.color_left||{}),i=Rl(t.color_right||{})')

# Both paths use the same snapshot logic. The early path has its own source-local detail map.
replace('async function Lh(', '''function ctSnapshot(rows,store){
return (Array.isArray(rows)?rows:[]).slice(0,48).map(a=>{
const entry=Dr(a.animeId,store,a.source)||kr(a.animeId,store,a.source);
if(!entry||entry.source!==a.source)return null;
const detail=Ic(entry).bangumi;
if(!detail||detail.episodes.length>1000)return null;
return {...a,__episodes:detail.episodes.slice(0,1000).map(e=>({
episodeId:e.episodeId,episodeTitle:e.episodeTitle,url:f0(e.url||Pi(Number(e.episodeId))),
ctTvId:a.source==="iqiyi"?ctIqiyiIds.get(e.url)||undefined:undefined
}))}
}).filter(Boolean)
}
async function Lh(''')
replace('animes:Array.isArray(i&&i.animes)?i.animes:[]', 'animes:ctSnapshot(i&&i.animes,null)')

# This isolated method accepts a validated page URL, its optional iQIYI TV ID and a playback range.
window = (tv / "scripts/danmu_window.js").read_text("utf8")
window = (tv / "scripts/danmu_fallback.js").read_text("utf8") + "\n" + window
replace('var Ox={async info(n)', '\n' + window + '\nvar Ox={async window(n){return xs(()=>ctPlaybackWindow(As(n)))},async info(n)')

assets.mkdir(parents=True, exist_ok=True)
shutil.copyfile(source / "LICENSE.danmu_api", assets / "LICENSE.danmu_api")
data = engine.replace("\r\n", "\n").encode("utf-8")
(assets / "engine.js").write_bytes(data)
print("SHA256", hashlib.sha256(data).hexdigest())
