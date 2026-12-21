"""Regression for first-party UI misclassified as unsolicited playback-plugin windows."""
from pathlib import Path
root=Path(__file__).resolve().parents[1]/"src/main/java/com/pilipala/marcomovie"
files=['ViewingLibrary', 'CloudTvMobilePanel', 'MobileWebsiteSources', 'MobileCloudDevices', 'MobileSettingsActions']
builder='MobileWebsiteDialog'
for name in files:
 text=(root/(name+".java")).read_text(encoding="utf-8")
 assert "new "+builder+"(" in text and "new AlertDialog.Builder(" not in text and "new android.app.AlertDialog.Builder(" not in text,name
marker='"app-dialog"'
assert marker in (root/(builder+".java")).read_text() and marker in (root/"PluginDialogStyler.java").read_text(encoding="utf-8")
print("PASS 6 ownership checks: five account-owned entry points and recognized native window marker")

# Prevent new UI/engine code from silently reopening the dormant archival store.
for module in root.glob("*.java"):
 if module.name != "ConfigLibrary.java":
  assert "new ConfigLibrary(" not in module.read_text(encoding="utf-8"),module.name
print("PASS production call sites cannot independently open the archival store")
