"""Source contracts for standalone TV pages, complementary to native/visual QA."""
from pathlib import Path
import unittest

SRC = (Path(__file__).resolve().parents[1] /
       "src/main/java/com/cloud/movie/tv")


def source(name):
    return (SRC / f"{name}.java").read_text(encoding="utf-8")


class StandaloneAffordanceChecks(unittest.TestCase):
    def test_update_install_and_recheck_row_grows_at_large_font_size(self):
        block = source("UpdateScreen").split("private void showTvLayout()", 1)[1].split("LinearLayout.LayoutParams leftLp", 1)[0]
        self.assertIn("primaryBtn.setSingleLine(false)", block)
        self.assertIn("secondaryActionBtn.setSingleLine(false)", block)
        self.assertIn("new LinearLayout.LayoutParams(0, -1, 1.35f)", block)
        self.assertIn("leftCard.addView(leftActionRow, new LinearLayout.LayoutParams(-1, a.dp(46)))", block)
        entire = source("UpdateScreen")
        self.assertIn("setActionHeight(leftActionRow, height)", entire)
        self.assertIn("setActionHeight(tvNotes, height)", entire)

    def test_crash_fallback_prioritizes_qr_before_long_reason_and_is_remote_focusable(self):
        block = source("CrashReportDialog").split("Bitmap qrBmp = renderQrBitmap(qrTargetUrl, qrSize)", 1)[1]
        before_code = source("CrashReportDialog").split("Bitmap qrBmp = renderQrBitmap(qrTargetUrl, qrSize)", 1)[0]
        hint = before_code[before_code.rfind("TextView note ="):]
        self.assertNotIn("+ reason", hint)
        self.assertLess(block.index('qr.setTag("crash-fallback-qr")'), block.index('"失败原因：" + reason'))
        self.assertIn("qr.setFocusable(a.isTvDevice())", block)
        self.assertIn("details.setFocusable(a.isTvDevice())", block)

    def test_account_drive_labels_wrap_without_changing_compact_banner(self):
        block = source("AccountPanel").split("// Lower Action Row: Primary Scan/Toggle", 1)[1].split("bindPressScale(btn);", 1)[0]
        self.assertEqual(block.count("new LinearLayout.LayoutParams(0, -1, 1f)"), 2)
        self.assertIn("tv.setSingleLine(compact)", block)
        self.assertIn("if (compact) tv.setEllipsize(", block)


if __name__ == "__main__":
    unittest.main()
