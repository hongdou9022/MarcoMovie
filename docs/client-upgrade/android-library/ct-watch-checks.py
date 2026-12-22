"""Exercise public player labels and the UI-thread resume gate without network or a device."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
shared = root / "shared/java/com/pilipala/marcomovie"
cases = r"""
package com.pilipala.marcomovie;
public final class WatchChecks {
    private static int checks;
    static void check(boolean passed) {
        if (!passed) throw new AssertionError("Watch check " + (checks+1));
        checks++;
    }
    public static void main(String[] args) {
        check(WatchSpecs.episode("04").equals("第 4 集"));
        check(WatchSpecs.episode("第003话").equals("第 3 集"));
        check(WatchSpecs.episode("HD国语").equals("HD国语"));
        check(WatchSpecs.episode(null).isEmpty());
        check(WatchSpecs.resolution(1920,800).equals("1080P"));
        check(WatchSpecs.resolution(536,1280).equals("720P"));
        check(WatchSpecs.resolution(3840,1608).equals("4K"));
        check(WatchSpecs.resolution(0,1080).isEmpty());
        check(WatchSpecs.codec("video/hevc").equals("H.265"));
        check(WatchSpecs.codec("video/avc").equals("H.264"));
        check(WatchSpecs.source("站点"," \t").equals("站点"));
        check(WatchSpecs.fps(30.0).equals("30 fps"));
        check(WatchSpecs.fps(23.976).equals("23.98 fps"));
        check(WatchSpecs.summary(null, "", "unknown", Double.NaN, "und", 0).isEmpty());
        check(WatchSpecs.summary("蓝光", "1080P", "video/avc", 0, null, 2)
                .equals("蓝光   1080P   H.264   立体声"));
        check(!WatchResumeGate.shouldRefresh(5000,3000,0,0,false));
        check(WatchResumeGate.shouldRefresh(5000,3000,0,0,true));
        check(WatchResumeGate.shouldRefresh(5000,1000,0,0,false));
        check(!WatchResumeGate.shouldRefresh(5000,0,6000,0,true));
        check(!WatchResumeGate.shouldRefresh(5000,0,0,6000,true));
        WatchResumeGate waiting = new WatchResumeGate();
        int[] called={0};
        check(waiting.defer(()->called[0]+=100));
        check(waiting.defer(()->called[0]++));
        check(called[0]==0);
        waiting.run(); // One completion wins, whether network or timer.
        waiting.run();
        check(called[0]==1);
        WatchResumeGate released = new WatchResumeGate();
        released.run();
        check(!released.defer(()->called[0]++));
        released.run();
        check(called[0]==1 && WatchResumeGate.LIMIT_MS==650);
        System.out.println("PASS " + checks + " watch labels, resume throttling and race cases");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="cloudtv-watch-") as tmp:
    main = Path(tmp) / "WatchChecks.java"
    main.write_text(cases, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, shared / "WatchSpecs.java",
                    shared / "WatchResumeGate.java", main], check=True)
    subprocess.run(["java", "-cp", tmp, "com.pilipala.marcomovie.WatchChecks"], check=True)
