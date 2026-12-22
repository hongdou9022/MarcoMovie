"""Regression for first-party UI misclassified as unsolicited playback-plugin windows."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]/"src/main/java/com/pilipala/marcomovie"
files=['ViewingLibrary', 'CloudTvTvReceiver', 'TvWebsiteSources',  'TvSettingsActions']
builder='TvWebsiteDialog'
for name in files:
 text=(root/(name+".java")).read_text(encoding="utf-8")
 assert "new "+builder+"(" in text and "new AlertDialog.Builder(" not in text and "new android.app.AlertDialog.Builder(" not in text,name
marker='R.id.marco_owned_tv_window'
assert marker in (root/(builder+".java")).read_text() and marker in (root/"PluginDialogStyler.java").read_text(encoding="utf-8")
page=(root/"TvAccountPage.java").read_text(encoding="utf-8")
assert "extends Dialog" in page and "getDecorView().setTag("+marker in page
assert page.index("getDecorView().setTag(")<page.index("        show();")
assert "new AlertDialog.Builder(" not in page and "new android.app.AlertDialog.Builder(" not in page
assert "Dialog" not in (root/"TvCloudDevices.java").read_text(encoding="utf-8")
assert "TvAccountPage.open(a)" in (root/"CloudTvTvReceiver.java").read_text(encoding="utf-8")
print("PASS account ownership: four guarded sheet entry points, full-screen account window, device model and native marker")

# Prevent new UI/engine code from silently reopening the dormant archival store.
for module in root.glob("*.java"):
 if module.name != "ConfigLibrary.java":
  assert "new ConfigLibrary(" not in module.read_text(encoding="utf-8"),module.name
print("PASS production call sites cannot independently open the archival store")
