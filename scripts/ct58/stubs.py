"""Small Android surface for the offline UpdateManager lifecycle test."""

STUBS = {
    'android/os/Build': '''
public class Build {
    public static final String[] SUPPORTED_ABIS = {"arm64-v8a", "armeabi-v7a"};
    public static class VERSION { public static int SDK_INT = Integer.getInteger("sdk"); }
}''',
    'android/os/Process': '''
public class Process {
    public static final int THREAD_PRIORITY_BACKGROUND = 10;
    public static void setThreadPriority(int priority) {}
    public static boolean is64Bit() { return "arm64-v8a".equals(System.getProperty("abi")); }
}''',
    'android/os/Looper': '''
public class Looper { public static Looper getMainLooper() { return new Looper(); } }''',
    'android/os/Handler': '''
public class Handler {
    public Handler(Looper looper) {}
    public boolean post(Runnable callback) { callback.run(); return true; }
}''',
    'android/content/pm/ApplicationInfo': '''
public class ApplicationInfo {
    public int minSdkVersion = 23;
    public Metadata metaData = new Metadata();
    public static class Metadata extends java.util.HashMap<String, String> {
        public String getString(String key) { return get(key); }
    }
}''',
    'android/content/pm/Signature': '''
public class Signature {
    final String value;
    public Signature(String value) { this.value = value; }
    public String toCharsString() { return value; }
}''',
    'android/content/pm/PackageInfo': '''
public class PackageInfo {
    public String packageName, versionName;
    public int versionCode, versionCodeMajor;
    public long getLongVersionCode() { return ((long) versionCodeMajor << 32) | (versionCode & 0xffffffffL); }
    public ApplicationInfo applicationInfo = new ApplicationInfo();
    public Signature[] signatures;
    public SigningInfo signingInfo = new SigningInfo();
    public static class SigningInfo {
        public Signature[] current, history;
        public boolean hasMultipleSigners() { return current.length > 1; }
        public Signature[] getSigningCertificateHistory() { return history; }
        public Signature[] getApkContentsSigners() { return current; }
    }
    public void sign(String digest) {
        signatures = signingInfo.current = signingInfo.history = new Signature[] {new Signature(digest)};
    }
}''',
    'android/content/pm/PackageManager': '''
public class PackageManager {
    public static final int GET_META_DATA = 128, GET_SIGNING_CERTIFICATES = 134217728, GET_SIGNATURES = 64;
    public static class NameNotFoundException extends Exception {}
    public boolean failPackageOnce, failAppOnce;
    public PackageInfo current = new PackageInfo(), candidate = new PackageInfo();
    public PackageInfo getPackageInfo(String pkg, int flags) throws NameNotFoundException {
        if (failPackageOnce || current == null) {
            failPackageOnce = false;
            throw new NameNotFoundException();
        }
        return current;
    }
    public ApplicationInfo getApplicationInfo(String pkg, int flags) throws NameNotFoundException {
        if (failAppOnce) {
            failAppOnce = false;
            throw new NameNotFoundException();
        }
        return getPackageInfo(pkg, flags).applicationInfo;
    }
    public PackageInfo getPackageArchiveInfo(String path, int flags) { return candidate; }
}''',
    'android/content/Context': '''
import android.content.pm.PackageManager;
import java.io.File;
public class Context {
    public final PackageManager pm = new PackageManager();
    public Context getApplicationContext() { return this; }
    public File getCacheDir() { return new File("cache"); }
    public String getPackageName() { return packageName; }
    public String packageName;
    public PackageManager getPackageManager() { return pm; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new SharedPreferences(new File(name + ".properties"));
    }
}''',
    'android/content/SharedPreferences': '''
import java.io.*;
import java.util.Properties;
public class SharedPreferences {
    private final Properties data = new Properties();
    private final File file;
    SharedPreferences(File file) {
        this.file = file;
        if (file.exists()) try (InputStream in = new FileInputStream(file)) {
            data.load(in);
        } catch (IOException error) { throw new AssertionError(error); }
    }
    public int getInt(String k, int d) { return Integer.parseInt(getString(k, "" + d)); }
    public long getLong(String k, long d) { return Long.parseLong(getString(k, "" + d)); }
    public String getString(String k, String d) { return data.getProperty(k, d); }
    public boolean contains(String k) { return data.containsKey(k); }
    public Editor edit() { return new Editor(); }
    public class Editor {
        public Editor putString(String k, String v) { data.setProperty(k, v); return this; }
        public Editor putInt(String k, int v) { return putString(k, "" + v); }
        public Editor putLong(String k, long v) { return putString(k, "" + v); }
        public Editor remove(String k) { data.remove(k); return this; }
        public void apply() {
            try (OutputStream out = new FileOutputStream(file)) { data.store(out, null); }
            catch (IOException error) { throw new AssertionError(error); }
        }
    }
}''',
}


def sources(root, package):
    stubs = dict(STUBS)
    stubs[package.replace('.', '/') + '/AppLog'] = '''
class AppLog { static void w(String tag, String message, Throwable error) {} }'''
    for name, source in stubs.items():
        path = root / (name + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        namespace = name.rsplit('/', 1)[0].replace('/', '.')
        path.write_text(f'package {namespace};\n{source}\n', encoding='utf8')
        yield path
