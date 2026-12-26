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
        schedule = (WORKER / "clients.ts").read_text("utf-8").split("series-schedule", 1)[1]
        self.assertIn("androidOwner", private)
        self.assertNotIn("ios_phone", private)
        self.assertNotIn("ios_pad", schedule.split("const row", 1)[0])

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
  const p = new Plan(state, rows, device, Date.now(), new Set(['one']), 0);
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
"""], cwd=tmp, capture_output=True, text=True, encoding="utf-8")
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
