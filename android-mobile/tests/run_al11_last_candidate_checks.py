"""Guard the Android callback ordering exercised by the AL11 last-provider withdrawal UI case."""
from pathlib import Path

p = Path(__file__).resolve().parents[1] / "src/main/java/com/pilipala/marcomovie/CatalogScreen.java"
s = p.read_text(encoding="utf8")
b = s.index("finishedCount[0]++;", s.index("final boolean[] allDone"))
e = s.index("coordRef[0] = coordinator;", b)
cb = s[b:e]
observe = cb.index("allDone[0] = finishedCount[0] >= candidates.size();")
dispatch = cb.index("tryNextHitRef[0].run();")
assert observe < dispatch and "return;" not in cb[:observe], "last callback must mark completion before returning a candidate"
assert "if (allDone[0]) handleAllExhausted.run();" in s[:e]
print("PASS completion recorded before candidate dispatch; exhausted UI remains reachable")
