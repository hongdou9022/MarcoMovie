"""Check the Android entry points and data boundaries retired in CT-34."""
from pathlib import Path
import re
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ANDROID = '{http://schemas.android.com/apk/res/android}'


def check(platform, suffix):
    main = ROOT / platform / 'src/main'
    java = main / 'java/com/cloud/movie' / suffix
    manifest = ET.parse(main / 'AndroidManifest.xml')
    assert manifest.find('application').get(ANDROID + 'allowBackup') == 'false'
    text = (java / 'MainActivity.java').read_text('utf8')
    assert 'final boolean privateMode = false, switchingPrivacy = false;' in text
    assert 'getSharedPreferences(Prefs.FILE, MODE_PRIVATE)' in text
    assert 'cleanupLegacyPrivateHistory' not in text
    assert not re.search(r'(MobileAuthorNotice|TvOfficialNotice)\.', text)
    for name in ('PrivacySpace', 'PrivacyPin', 'AiAuthManager', 'AiBetaGate',
                 'AiAssistantService', 'AiCinemaCopilot', 'AiSubtitleTranslator'):
        assert not (java / (name + '.java')).exists(), name
    excluded = ('NetdiskCookieSync.java', 'TvFtyCredentialHarvester.java')
    for path in java.rglob('*.java'):
        code = path.read_text('utf8')
        assert not re.search(r'\b(?:PrivacySpace|PrivacyPin)\s*\.', code), path
        assert '"private-lock"' not in code and '"private-space"' not in code, path
        # Existing plugin preference scanners must continue excluding the retired namespace.
        if path.name in excluded:
            assert 'lower.equals("movie-private")' in code, path
            code = code.replace('lower.equals("movie-private")', '')
        assert '"movie-private"' not in code, path
        if path.name != 'RemoteNoticeManager.java':
            assert not re.search(r'RemoteNoticeManager.*\.onActivityForeground\(', code), path
    print('PASS', platform, 'retired UI and legacy preference isolation')


if __name__ == '__main__':
    check('android-mobile', '')
    check('android-tv', 'tv')
