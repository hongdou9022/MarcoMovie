"""CT-51. Read-only Worker contract probes and native project wiring, without a site or device."""
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

IOS = Path(__file__).resolve().parent
ROOT = IOS.parent
WORKER = ROOT / "web/worker/src"
CORE = IOS / "Sources/MarcoIOSCore"
APP = IOS / "Sources/MarcoMovieIOS"


class CloudTVContractTests(unittest.TestCase):
    def test_offline_title_bundle_matches_mobile(self):
        titles = CORE / "Resources/title-phrases.txt"
        source = ROOT / "android-mobile/src/main/assets/search/title-phrases.txt"
        self.assertEqual(titles.read_text("utf-8"), source.read_text("utf-8"))
        rows = [line.split("\t") for line in titles.read_text("utf-8").splitlines()
                if line and not line.startswith("#")]
        self.assertEqual(len({row[0] for row in rows}), 1567)
        self.assertEqual(sum(len(row) - 1 for row in rows), 138)
        self.assertIn(["流浪地球", "小破球"], rows)
        self.assertIn('.copy("Resources/title-phrases.txt")', (IOS / "Package.swift").read_text("utf-8"))
        self.assertIn("catpaw_bfile, titles_bfile", (IOS / "prepare_ios.py").read_text("utf-8"))
        index = (CORE / "Services/CloudTVTitleIndex.swift").read_text("utf-8")
        for token in ("URLSession", "UserDefaults", "searchHistory", "aiService"):
            self.assertNotIn(token, index)

    def test_device_and_service_matrix(self):
        account = (CORE / "Services/CloudTVAccount.swift").read_text("utf-8")
        spec = json.loads((ROOT / "web/contracts/settings-v1.json").read_text("utf-8"))
        for kind in ("ios_phone", "ios_pad"):
            self.assertIn(kind, spec["clientKinds"])
            self.assertIn(f'"{kind}"', account)
        self.assertNotIn('"android_phone"', account)
        self.assertIn('user["role"] as? String == "vip"', account)
        self.assertIn('authorized("/api/v2/me/" + path', account)
        self.assertIn('path: "password", method: "POST"', account)
        for path in ("me/devices", "auth/tv/approve", "me/subscription/config"):
            self.assertIn("/api/v2/" + path, account)
        private = (WORKER / "private-settings.ts").read_text("utf-8")
        schedule = (WORKER / "clients.ts").read_text("utf-8").split("const scheduleOwner", 1)[1]
        self.assertIn("managedDeviceOwner", private)
        for kind in ("ios_phone", "ios_pad"):
            self.assertIn(f'"{kind}"', private)
        self.assertIn('device(c, [...mobilenew, "android_tv"])', schedule)
        self.assertEqual(schedule.count("const a = scheduleOwner(c)"), 2)

    def test_mobile_wiring(self):
        settings = (APP / "Features/Settings/SettingsSplitViewController.swift").read_text("utf-8")
        self.assertIn("case .account: return CloudTVAccountPanel", settings)
        history = (APP / "Features/Library/LibraryViewController.swift").read_text("utf-8")
        self.assertIn("CloudTVRecordsPanel(owner:", history)
        mini = (APP / "Features/Detail/SplitMiniPlayerViewController.swift").read_text("utf-8")
        self.assertGreaterEqual(mini.count("persistManagedProgress(force: false)"), 2)
        store = (CORE / "Storage/IOSStorageManager.swift").read_text("utf-8")
        for kind in ("play", "hide", "remove"):
            self.assertIn("CloudTVLibrary.record(." + kind, store)
        self.assertIn("CloudTVScope.playbackSubscription", store)
        self.assertIn("CloudTVScope.shared.acceptsSite", store)

    @unittest.skipUnless(shutil.which("node"), "requires Node for Worker subscription fixtures")
    def test_worker_catalog_switch_and_live_only(self):
        result = subprocess.run(["node", "--input-type=module", "-e", r"""
import {subscriptionBody} from './domain.mjs';
import {normalizeLive} from './live.mjs';
const live = normalizeLive({name:'测试台',url:'https://live.invalid/list',epg:'https://live.invalid/show.xml',
                          logo:'https://live.invalid/icon',ua:'fixture'},'https://fixture.invalid/');
const item = (id,ordinal,payload) => ({kind:'custom_lines', enabled:true,id,ordinal,payload});
const vod = {api:'https://fixture.invalid/api',type:1,name:'测试'};
const rows = [item('a',0,vod), item('b',1,{...vod,name:'替补'}), item('c',2,live)];
const read = disabled=>JSON.parse(subscriptionBody(rows,new Map(disabled.map(key=>[key,false]))));
console.log(JSON.stringify([read([]),read(['a']),read(['a','b']),read(['a','b','c'])]));
"""], cwd=WORKER, capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(result.returncode, 0, result.stderr)
        first, swapped, live_only, empty = json.loads(result.stdout)
        self.assertEqual(first["sites"][0]["ctAlternates"], ["ct_b"])
        self.assertEqual(swapped["sites"][0]["key"], "ct_b")
        self.assertEqual(swapped["sites"][0]["ctAlternates"], ["ct_a"])
        self.assertEqual(live_only["sites"], [])
        self.assertEqual(live_only["lives"][0]["key"], "ct_c")
        self.assertEqual(live_only["lives"][0]["epg"], "https://live.invalid/show.xml")
        self.assertEqual(empty, {"sites": [], "lives": [], "parses": []})

    def test_native_paths_do_not_cross_account_or_guess_episode(self):
        panel = (APP / "Features/Settings/CloudTVAccountPanel.swift").read_text("utf-8")
        self.assertIn("publicDanmuSettings()", panel)
        self.assertIn("savePublicDanmuSettings(dm)", panel)
        self.assertNotIn(".danmuSettings()", panel)
        danmu = (CORE / "Services/DanmuService.swift").read_text("utf-8")
        self.assertNotIn("idx + 1 == episodeIndex", danmu)
        self.assertIn("DanmuSegmentCache.sample(parsed,limit:maxItems)", danmu)
        self.assertIn("segUrl.port == url.port", danmu)
        mini = (APP / "Features/Detail/SplitMiniPlayerViewController.swift").read_text("utf-8")
        self.assertIn("miniStageMediaArea.safeAreaLayoutGuide", mini)
        self.assertIn("self.sharedPlaybackSession.loadedStreamKey == key", mini)
        self.assertIn("CloudTVEpisode.index(pending.name", mini)
        account = (CORE / "Services/CloudTVAccount.swift").read_text("utf-8")
        self.assertNotIn("danmu-provider", account)
        self.assertIn("X-Library-Schema", account)
        for path in ("Library/LibraryViewController.swift", "Home/HomeViewController.swift"):
            source = (APP / "Features" / path).read_text("utf-8")
            self.assertIn("offerCloudSourceSearch", source)
            self.assertIn("playManagedOnOpen:", source)

    def test_ct102_ui_favorite_entrypoints_and_private_file_boundaries(self):
        for source in ("Features/Detail/SplitMiniPlayerViewController.swift",
                       "Features/Detail/VideoDetailViewController.swift",
                       "Features/Home/HomeViewController.swift", "Player/CinemaPlayerViewController.swift",
                       "Features/Library/LibraryViewController.swift",
                       "Features/Library/NetdiskAndMediaBrowserViewController.swift"):
            page = (APP / source).read_text("utf-8")
            self.assertIn(".changeFavorite(from:", page, source)
            self.assertNotIn(".toggleFavorite(", page, source)
        state = (APP / "App/AppStateStore.swift").read_text("utf-8")
        self.assertIn("favoriteWrites.insert(intent.key).inserted", state)
        self.assertIn("await CloudTVLibrary.shared.changeFavorite", state)
        self.assertIn("storage.isCurrentFavorite(intent)", state)
        fields = (CORE / "Models/MarcoModels.swift").read_text("utf-8").split(
            "public struct FavoriteItem", 1)[1].split("public init(", 1)[0]
        for value in ("pickCode", "driveId", "mmcloudlib", "accessToken", "rawRef"):
            self.assertNotIn(value, fields)

    def test_ct100_shared_renderer_and_native_metric_observers(self):
        overlay = (APP / "Player/DanmakuMetalLayerView.swift").read_text("utf-8")
        self.assertIn("DanmuLanePlanner.rowCount", overlay)
        self.assertIn("planner.occupy(", overlay)
        self.assertIn("nextPinIndex = lowerBound(pins", overlay)
        self.assertNotIn("Int.random(", overlay)
        self.assertNotIn("allowOverflowFallback", overlay)
        bridge = (IOS / "Sources/MarcoNativeBridges/MMMpvNativeBridge.mm").read_text("utf-8")
        mpv = (APP / "Player/MarcoMpvMetalView.swift").read_text("utf-8")
        props = re.findall(r'mpv_observe_property\(_mpv, (\d+), "([^"]+)"', bridge)
        self.assertEqual(len(props), len(set(number for number, _ in props)))
        for field in ("cache-speed", "video-bitrate"):
            self.assertIn(field, dict(props).values())
            self.assertIn(f'case "{field}":', mpv)
            self.assertNotRegex(mpv, rf'getProperty\w+\("{field}"')

    def test_ct94_search_delivery_is_the_only_ordinary_stats_writer(self):
        page = (APP / "Features/Search/SearchViewController.swift").read_text("utf-8")
        lane = page.split("func runSiteSearchLane", 1)[1].split("func clearSearchToZeroState", 1)[0]
        self.assertNotIn("CloudTVRoutes.record", lane)
        self.assertNotIn("CloudTVSearchStats", lane)
        self.assertLess(page.index("resultCache.result("), page.index("let handleOutcome:"))
        accepted = page.split("let handleOutcome:", 1)[1].split("searchTask = Task", 1)[0]
        self.assertLess(accepted.index("scope.accepts(source)"), accepted.index("resultCache.store("))
        self.assertIn("videos.isEmpty ? .empty : .hit", accepted)
        self.assertIn("timeout ? .timeout : .failure", accepted)
        self.assertNotIn("CloudTVSearchStats", accepted.split("case .verificationRequired", 1)[1].split("case .failed", 1)[0])

    def test_library_wire_fields(self):
        schema = json.loads((ROOT / "web/contracts/library-v1.json").read_text("utf-8"))
        operations = schema["components"]["schemas"]["LibraryOperation"]["oneOf"]
        wire = (CORE / "Services/CloudTVLibraryWire.swift").read_text("utf-8")
        for op in operations:
            name = op["properties"]["type"]["const"]
            if name in ("media.upsert", "source.bind", "history.update", "favorite.add", "favorite.remove",
                        "progress.update", "progress.restart", "progress.complete", "history.remove"):
                self.assertIn('"' + name + '"', wire)
                for field in op["required"]:
                    self.assertIn('"' + field + '"', wire)
        for forbidden in ("sourceApi", "sourceExt", "password", "accessToken", "refreshToken", "Cookie"):
            self.assertNotIn(forbidden, wire)

    @unittest.skipUnless(shutil.which("node"), "requires Node 22.7+ for Worker TypeScript")
    def test_worker_transaction_fixture(self):
        # Execute the repository's operation validation and in-memory transaction plan
        # on a disposable module copy. Only type-only import annotations / extensions change.
        with tempfile.TemporaryDirectory(dir=IOS) as work:
            tmp = Path(work)
            for name in ("common", "library/identity", "library/identity-plan", "library/model", "library/plan"):
                source = (WORKER / (name + ".ts")).read_text("utf-8")
                source = source.replace("import {Kind,Obj,Row,State,", "import {type Kind,type Obj,type Row,type State,")
                source = source.replace("import {Obj,Row,", "import {type Obj,type Row,")
                source = re.sub(r'from "(\.[^"]+)"', r'from "\1.mts"', source)
                out = tmp / (name + ".mts")
                out.parent.mkdir(exist_ok=True)
                out.write_text(source, encoding="utf-8")
            result = subprocess.run(["node", "--experimental-transform-types", "--input-type=module", "-e", r"""
import assert from 'node:assert/strict';
import {validate,empty} from './library/model.mts';
import {Plan} from './library/plan.mts';
const mediaId = crypto.randomUUID(), playSessionId = crypto.randomUUID();
let state = empty, rows = [], seq = 0;
function tx(operations, device='iphone',schemaVersion=1) {
  const b = {schemaVersion,cursor:state.revision,deviceSeq:++seq,batchId:crypto.randomUUID(),operations};
  validate(b);
  const count = rows.filter(r=>r.kind==='progress'&&r.media===operations[0]?.mediaId&&r.body).length;
  const p = new Plan(state, rows, device, Date.now(), new Set(['one']), count);
  p.run(b);
  state = p.s;
  rows = Array.from(p.rows.values());
}
const op = (type,baseRevision,fields={}) => ({type,mediaId,baseRevision,observedRevision:state.revision,...fields});
const episode = {editionId:'main',episodeId:'ep-2'};
const pos = {...episode,positionMs:20000,durationMs:100000,playSessionId,sessionSeq:1,intent:'tick'};
tx([op('media.upsert',0,{title:'示例',mediaType:'other',season:null,year:null,externalIds:{}}),
    op('source.bind',0,{lineId:'one',vodId:'42',editionId:'main',matchType:'confirmed'}),
    op('history.update',0,{...episode,lineId:'one'}), op('progress.update',0,pos)]);
tx([op('favorite.add',0)]);
assert.equal(state.favorites,1);
const peer = {...pos,playSessionId:crypto.randomUUID(),intent:'takeover'};
assert.throws(()=>tx([op('progress.update',1,{...peer,positionMs:17000})],'ipad'), e=>e.details.reason==='takeover_position');
tx([op('progress.update',1,peer)],'ipad');
assert.throws(()=>tx([op('progress.update',1,{...pos,sessionSeq:2})]), e=>e.details.reason==='stale_session');
tx([op('progress.update',3,{...peer,intent:'seek',sessionSeq:2,positionMs:17000})],'ipad');
tx([op('history.remove',1,{clearProgress:false})]);
assert.equal(state.history,0);
assert.equal(state.progress,1);
assert.equal(state.favorites,1);
tx([op('favorite.pin',2,{pinnedRank:1})]);
assert.equal(state.pinned,1);
tx([op('progress.clear',state.revision,{scope:'media'})]);
assert.equal(state.progress,0);
assert.throws(()=>tx([op('source.bind',0,{lineId:'one',vodId:'https://example.invalid',editionId:'main',matchType:'confirmed'})]));
state = empty; rows = []; seq = 0;
const identity = {formatVersion:1,mode:'identity',segments:[],exceptions:[]};
tx([op('media.upsert',0,{title:'示例',mediaType:'other',season:null,year:null,externalIds:{}}),
    op('source.bind',0,{lineId:'one',vodId:'42',editionId:'main',matchType:'verified',
        mediaRevision:0,scope:{kind:'whole'},mapping:identity,evidence:['verified_catalog'],ruleVersion:1}),
    op('history.update',0,{...episode,lineId:'one',sourceOpIndex:1}),
    op('progress.update',0,{...pos,sourceOpIndex:1})], 'ipad',2);
const source = rows.find(row=>row.kind==='source');
assert.equal(source.body.status,'active');
assert.equal(source.body.mapping.mode,'identity');
const saved = {sourceId:source.key,sourceRevision:source.rev};
tx([op('progress.update',1,{...pos,...saved,sessionSeq:2,positionMs:30000})],'ipad',2);
assert.equal(rows.find(row=>row.kind==='progress').body.positionMs,30000);
assert.throws(()=>tx([op('progress.update',2,{...pos,...saved,sourceRevision:2,sessionSeq:3})],'ipad',2));
const sid = {sourceId:source.key};
tx([op('source.review',1,{...sid,action:'dispute',reasonCode:'wrong_binding'})],'iphone',2);
assert.equal(rows.find(row=>row.kind==='source').body.status,'disputed');
tx([op('source.review',3,{...sid,action:'confirm',reasonCode:'manual_confirm'})],'ipad',2);
tx([op('source.map',4,{...sid,mapping:identity,mediaRevision:1,ruleVersion:1,evidence:['manual']})],'ipad',2);
const other=crypto.randomUUID();
tx([op('media.upsert',0,{mediaId:other,title:'后篇',mediaType:'other',season:null,year:null,externalIds:{}}),op('favorite.add',0,{mediaId:other})],'ipad',2);
const part=(id,from,to)=>({mediaId:id,mediaRevision:rows.find(r=>r.kind==='media'&&r.key===id).rev,
    scope:{kind:'absolute',from,to},mapping:identity,matchType:'confirmed',evidence:['manual']});
const revision=rows.find(r=>r.kind==='source').rev;
const beforeSplit=[state,rows];
const datePart=(id,from,to)=>({...part(id,from,to),scope:{kind:'date',from,to}});
tx([op('source.split',revision,{...sid,parts:[
    datePart(mediaId,'20240201','20240229'),datePart(other,'20240301','20240331')]})],'ipad',2);
assert.equal(rows.filter(r=>r.kind==='source'&&r.body.scope.kind==='date').length,2);
[state,rows]=beforeSplit;
const seasons=Array.from({length:5},(_,index)=>({...part(index?other:mediaId,0,0),scope:{kind:'season',season:index+1}}));
tx([op('source.split',revision,{...sid,parts:seasons})],'iphone',2);
assert.equal(rows.filter(r=>r.kind==='source'&&r.body.scope.kind==='season').length,5);
// The picker identifies a work by mediaId even when a single site/vod spans both.
const favorite=id=>rows.find(r=>r.kind==='favorite'&&r.key===id);
assert.equal(state.favorites,1);
const originalOther=favorite(other).rev;
tx([op('favorite.add',0)],'iphone',2);
assert.equal(state.favorites,2);
assert.equal(favorite(other).rev,originalOther);
const prior=favorite(mediaId).rev;
tx([op('favorite.remove',prior)],'ipad',2);
assert.equal(state.favorites,1);
assert.equal(favorite(other).rev,originalOther);
assert.throws(()=>tx([op('favorite.add',prior,{observedRevision:prior})],'iphone',2));
tx([op('favorite.add',favorite(mediaId).rev)],'iphone',2);
assert.equal(state.favorites,2);
assert.equal(favorite(other).rev,originalOther);
[state,rows]=beforeSplit;
assert.throws(()=>tx([op('source.split',revision,{...sid,parts:[part(mediaId,1,10),part(other,10,21)]})],'ipad',2));
const mapping={formatVersion:1,mode:'linear',segments:[{from:1,to:12,season:1,first:1},{from:13,to:24,season:2,first:1}],
              exceptions:[{from:'25',to:'s02-e013'}]};
validate({schemaVersion:2,cursor:state.revision,deviceSeq:1,batchId:crypto.randomUUID(),operations:[
    op('source.map',revision,{...sid,mapping,mediaRevision:1,ruleVersion:1,evidence:['manual']})]});
tx([op('source.split',revision,{...sid,parts:[part(mediaId,1,10),part(other,11,20)]})],'ipad',2);
assert.equal(rows.filter(r=>r.kind==='source'&&r.body).length,2);
assert.throws(()=>tx([op('media.merge',1,{targetMediaId:other,targetRevision:1,confirmed:true})],'ipad',2));
"""], cwd=tmp, capture_output=True, text=True, encoding="utf-8")
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
