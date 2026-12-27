"""Regression for first-party UI misclassified as unsolicited playback-plugin windows."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]/"src/main/java/com/cloud/movie"
files=['ViewingLibrary', 'MobileTvCloud', 'MobileTvRemote', 'MobileWebsiteSources', 'MobileSettingsActions']
panel=(root/"CloudTvMobilePanel.java").read_text(encoding="utf-8")
assert "MobileBottomSheet.showPicker(" in panel and "AlertDialog.Builder(" not in panel
builder='MobileWebsiteDialog'
for name in files:
 text=(root/(name+".java")).read_text(encoding="utf-8")
 assert "new "+builder+"(" in text and "new AlertDialog.Builder(" not in text and "new android.app.AlertDialog.Builder(" not in text,name
marker='"app-dialog"'
styler=(root/"PluginDialogStyler.java").read_text(encoding="utf-8")
sheet=(root/"MobileBottomSheet.java").read_text(encoding="utf-8")
adapter=(root/(builder+".java")).read_text(encoding="utf-8")
assert "MobileBottomSheet.showHandle(" in adapter and "AlertDialog" not in adapter
assert 'decor.setTag(DRAWER_TAG)' in sheet and '"mobile-drawer"' in sheet
assert marker in styler and "mobile-drawer" in styler
page=(root/"MobileAccountPage.java").read_text(encoding="utf-8")
assert "extends Dialog" in page and "getDecorView().setTag("+marker in page
assert page.index("getDecorView().setTag(")<page.index("        show();")
assert "new AlertDialog.Builder(" not in page and "new android.app.AlertDialog.Builder(" not in page
assert "Dialog" not in (root/"MobileCloudDevices.java").read_text(encoding="utf-8")
assert "MobileAccountPage.open(a)" in (root/"CloudTvMobilePanel.java").read_text(encoding="utf-8")
print("PASS account ownership: guarded sheets, TV remote, full-screen account window, device model and native marker")

# Prevent new UI/engine code from silently reopening the dormant archival store.
for module in root.glob("*.java"):
 if module.name != "ConfigLibrary.java":
  assert "new ConfigLibrary(" not in module.read_text(encoding="utf-8"),module.name
print("PASS production call sites cannot independently open the archival store")
