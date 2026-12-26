"""Exercise TV production drive ownership, explicit confirmation and playback routing on the JVM."""

import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin
from java_dependencies import ensure_json_jar


SRC = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"

HARNESS = r"""
package com.cloud.movie.tv;
import java.io.IOException;
import java.util.*;
import org.json.JSONObject;

class Cms {
    static class Config { List<Site> sites = new ArrayList<>(); }
    static class Site { String name="same", api="csp_Pan"; boolean managed=true; }
}
class MainActivity {
    boolean privateMode, switchingPrivacy;
    Cms.Config config = new Cms.Config();
    CloudTvTvStation session = new CloudTvTvStation();
    boolean isFinishing() { return false; }
    boolean isDestroyed() { return false; }
    void closeEngines() {}
    void toast(String message) {}
    MainActivity engine(Cms.Site site) { return this; }
    String player(String flag, String id) { return "local"; }
}
class CloudTvTvStation {
    TvWebsiteDrives profile = TvWebsiteDrives.EMPTY;
    static CloudTvTvStation of(MainActivity a) { return a.session; }
    TvWebsiteDrives drives() { return profile; }
}
class CloudTvManagedSites {
    static boolean managed(MainActivity a, Cms.Site site) { return site.managed; }
    static boolean csp(Cms.Site s) { return true; }
}
class ProxyAddress { static int port=9978; }
class SourceController { static void ensureProxy(MainActivity a,Cms.Config cfg) {} }
class CspEngine {
    interface WebsiteGrant { boolean valid(); JSONObject panExt(int port) throws Exception; }
}
class TvCloudShareResolver {
    interface AccessGuard { boolean isCurrent(); }
    static String detectDriveFromLineName(String label) { return label; }
    static String parseQuarkShareSpec(String id) { return id; }
    static String resolveQuarkSharePlayerJson(MainActivity a,Cms.Config cfg,Cms.Site site,
            String id,String cookie,String flag,AccessGuard guard) {
        if (!guard.isCurrent() || !"quark-fixture".equals(cookie)) throw new AssertionError();
        if ("logout".equals(id)) a.session.profile=TvWebsiteDrives.EMPTY;
        return "website-quark";
    }
    static String resolveUcSharePlayerJson(MainActivity a,Cms.Config cfg,Cms.Site site,
            String id,String cookie,String tv,AccessGuard guard) {
        if (!guard.isCurrent() || !"uc-fixture".equals(cookie) || !"tv-fixture".equals(tv))
            throw new AssertionError();
        return "website-uc";
    }
}
class AccountPanel {
    static class DriveSpec { String key="ali",providerName="Ali"; }
}
class TvWebsiteDialog {
    interface Click { void run(TvWebsiteDialog d,int n); }
    static Click choose, confirm;
    TvWebsiteDialog(MainActivity a) {}
    TvWebsiteDialog setTitle(String title) { return this; }
    TvWebsiteDialog setMessage(String message) { return this; }
    TvWebsiteDialog setSingleChoiceItems(String[] entries,int index,Click action) { choose=action;return this; }
    TvWebsiteDialog setNegativeButton(String title,Click action) { return this; }
    TvWebsiteDialog setPositiveButton(String title,Click action) { confirm=action;return this; }
    void dismiss() {}
    void show() {}
}
public class TvWebsiteDriveChecks {
    static void check(boolean value,String name) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
    }
    public static void main(String[] args) throws Exception {
        MainActivity a=new MainActivity();
        Cms.Site first=new Cms.Site(), second=new Cms.Site();
        a.config.sites.addAll(Arrays.asList(first, second));
        JSONObject drives=new JSONObject().put("quark","quark-fixture").put("uc","uc-fixture")
                .put("uc_tv","tv-fixture").put("ali","ali-fixture").put("bili","not-supported");
        JSONObject data=new JSONObject().put("schemaVersion",1).put("revision",3).put("drives",drives);
        TvWebsiteDrives initial=a.session.profile=TvWebsiteDrives.read(data);
        Set<String> available=new HashSet<>(Arrays.asList("ali","uc_tv","baidu"));
        TvWebsiteDriveAccess.updatePlaybackDrives(a,first,available);
        check(available.equals(new HashSet<>(Arrays.asList("uc","quark","baidu"))),
                "CT-31 native website UC and Quark plus unmanaged local drives are eligible without Pan approval");
        TvWebsiteDriveAccess.updatePlaybackDrives(a,new Cms.Site(),available);
        check(available.equals(Collections.singleton("baidu")),
                "CT-31 an out-of-scope site cannot use website credentials or shadowed local values");
        a.session.profile=TvWebsiteDrives.read(new JSONObject().put("schemaVersion",1).put("revision",4)
                .put("drives",new JSONObject().put("uc_tv","tv-only")));
        available.clear();
        TvWebsiteDriveAccess.updatePlaybackDrives(a,first,available);
        check(available.isEmpty(),"CT-31 website UC TV alone never qualifies ordinary UC");
        available.add("uc");
        TvWebsiteDriveAccess.updatePlaybackDrives(a,first,available);
        check(available.equals(Collections.singleton("uc")),"CT-31 ordinary local UC still works independently of website TV");
        a.session.profile=initial;
        check("website-quark".equals(TvWebsiteDriveAccess.player(a,first,"quark","share"))
                && "website-uc".equals(TvWebsiteDriveAccess.player(a,first,"uc","share")),
                "Both native players receive only the credentials for their own drive");
        check("local".equals(TvWebsiteDriveAccess.player(a,first,"bili","share"))
                && "local".equals(TvWebsiteDriveAccess.player(a,first,"baidu","share")),
                "Bilibili and unconfigured drives retain local routing");
        a.privateMode=true;
        check(TvWebsiteDriveAccess.profile(a).size()==0
                && "local".equals(TvWebsiteDriveAccess.player(a,first,"uc","share")),
                "Private mode does not inherit website authorization");
        a.privateMode=false;
        TvWebsiteDriveAccess.showManaged(a,new AccountPanel.DriveSpec(),null);
        TvWebsiteDialog.choose.run(new TvWebsiteDialog(a),1);
        check(TvWebsiteDriveAccess.plugin(a,a.config,first)==null,"A highlighted site has no grant before confirmation");
        TvWebsiteDialog.confirm.run(null,0);
        CspEngine.WebsiteGrant grant=TvWebsiteDriveAccess.plugin(a,a.config,first);
        TvWebsiteDriveAccess.updatePlaybackDrives(a,first,available);
        check(available.contains("ali"),"CT-31 the explicitly approved Pan site can use website Ali");
        TvWebsiteDriveAccess.updatePlaybackDrives(a,second,available);
        check(!available.contains("ali"),"CT-31 approval is not inherited by another site");
        check(grant!=null && grant.valid() && TvWebsiteDriveAccess.plugin(a,a.config,second)==null,
                "Approval does not follow the same plugin or label onto another site");
        String id=grant.panExt(9978).getString("ali").split("grant=")[1];
        check("ali-fixture".equals(TvWebsiteDriveAccess.take(a,id,9978))
                && TvWebsiteDriveAccess.take(a,id,9978)==null,"Plugin credential is delivered exactly once");
        String removed=grant.panExt(9978).getString("ali").split("grant=")[1];
        first.managed=false;
        check(!grant.valid() && TvWebsiteDriveAccess.take(a,removed,9978)==null,"Withdrawn site loses its pending ticket");
        first.managed=true;
        initial.grant("uc",first);
        initial.grant("ali",null);
        check(!grant.valid(),"Revoking a single drive invalidates a loaded multi-drive engine");
        a.session.profile=TvWebsiteDrives.read(data);
        TvWebsiteDialog.confirm.run(null,0);
        check(TvWebsiteDriveAccess.plugin(a,a.config,first)==null,"A delayed confirmation cannot cross accounts");
        try {
            TvWebsiteDriveAccess.player(a,first,"quark","logout");
            throw new AssertionError("Stale player result accepted");
        } catch (IOException expected) {
            check(!expected.getMessage().contains("fixture"),"Logout during native resolution rejects the result without disclosing credentials");
        }
    }
}
"""


def main():
    jdk = resolve_jdk_bin()
    jar = str(ensure_json_jar())
    with tempfile.TemporaryDirectory(prefix="tv-drive-access-") as folder:
        harness = Path(folder) / "TvWebsiteDriveChecks.java"
        harness.write_text(HARNESS, encoding="utf8")
        subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-cp", jar, "-d", folder,
                        SRC / "TvWebsiteDrives.java", SRC / "TvWebsiteDriveAccess.java", harness],
                       check=True, timeout=30)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", folder + os.pathsep + jar,
                        "com.cloud.movie.tv.TvWebsiteDriveChecks"], check=True, timeout=30)


if __name__ == "__main__":
    main()
