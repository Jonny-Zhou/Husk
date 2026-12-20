package android.content.pm;

import android.content.ComponentName;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;

/** The one package there is (the app), answered from its manifest. */
public class PackageManager {
    public static final int PERMISSION_GRANTED = 0, PERMISSION_DENIED = -1, SIGNATURE_MATCH = 0, SIGNATURE_NO_MATCH = -3, SIGNATURE_UNKNOWN_PACKAGE = -4;
    public static final int GET_ACTIVITIES = 1, GET_RECEIVERS = 2, GET_SERVICES = 4, GET_PROVIDERS = 8, GET_INSTRUMENTATION = 16, GET_INTENT_FILTERS = 32, GET_SIGNATURES = 64,
        GET_RESOLVED_FILTER = 64, GET_META_DATA = 128, GET_GIDS = 256, GET_DISABLED_COMPONENTS = 512, GET_SHARED_LIBRARY_FILES = 1024, GET_URI_PERMISSION_PATTERNS = 2048,
        GET_PERMISSIONS = 4096, MATCH_UNINSTALLED_PACKAGES = 8192, GET_UNINSTALLED_PACKAGES = 8192, GET_CONFIGURATIONS = 16384, MATCH_DISABLED_UNTIL_USED_COMPONENTS = 32768,
        MATCH_DEFAULT_ONLY = 65536, MATCH_ALL = 131072, MATCH_DIRECT_BOOT_UNAWARE = 262144, MATCH_DIRECT_BOOT_AWARE = 524288, MATCH_SYSTEM_ONLY = 1048576,
        MATCH_DISABLED_COMPONENTS = 512, MATCH_APEX = 1073741824, GET_SIGNING_CERTIFICATES = 134217728, MATCH_DIRECT_BOOT_AUTO = 268435456;
    public static final int COMPONENT_ENABLED_STATE_DEFAULT = 0, COMPONENT_ENABLED_STATE_ENABLED = 1, COMPONENT_ENABLED_STATE_DISABLED = 2, COMPONENT_ENABLED_STATE_DISABLED_USER = 3,
        COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED = 4, DONT_KILL_APP = 1, SYNCHRONOUS = 2, INSTALL_REASON_UNKNOWN = 0, VERIFICATION_ALLOW = 1, CERT_INPUT_SHA256 = 1;
    public static final String FEATURE_TOUCHSCREEN = "android.hardware.touchscreen", FEATURE_TOUCHSCREEN_MULTITOUCH = "android.hardware.touchscreen.multitouch",
        FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT = "android.hardware.touchscreen.multitouch.distinct", FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND = "android.hardware.touchscreen.multitouch.jazzhand",
        FEATURE_CAMERA = "android.hardware.camera", FEATURE_CAMERA_ANY = "android.hardware.camera.any", FEATURE_CAMERA_FRONT = "android.hardware.camera.front", FEATURE_CAMERA_FLASH = "android.hardware.camera.flash",
        FEATURE_CAMERA_AUTOFOCUS = "android.hardware.camera.autofocus", FEATURE_TELEPHONY = "android.hardware.telephony", FEATURE_WIFI = "android.hardware.wifi", FEATURE_BLUETOOTH = "android.hardware.bluetooth",
        FEATURE_BLUETOOTH_LE = "android.hardware.bluetooth_le", FEATURE_NFC = "android.hardware.nfc", FEATURE_LOCATION = "android.hardware.location", FEATURE_LOCATION_GPS = "android.hardware.location.gps",
        FEATURE_MICROPHONE = "android.hardware.microphone", FEATURE_SENSOR_ACCELEROMETER = "android.hardware.sensor.accelerometer", FEATURE_SENSOR_GYROSCOPE = "android.hardware.sensor.gyroscope",
        FEATURE_SENSOR_COMPASS = "android.hardware.sensor.compass", FEATURE_LEANBACK = "android.software.leanback", FEATURE_TELEVISION = "android.hardware.type.television",
        FEATURE_WATCH = "android.hardware.type.watch", FEATURE_AUTOMOTIVE = "android.hardware.type.automotive", FEATURE_PC = "android.hardware.type.pc", FEATURE_FINGERPRINT = "android.hardware.fingerprint",
        FEATURE_VULKAN_HARDWARE_LEVEL = "android.hardware.vulkan.level", FEATURE_VULKAN_HARDWARE_VERSION = "android.hardware.vulkan.version", FEATURE_OPENGLES_EXTENSION_PACK = "android.hardware.opengles.aep",
        FEATURE_WEBVIEW = "android.software.webview", FEATURE_FAKETOUCH = "android.hardware.faketouch", FEATURE_SCREEN_PORTRAIT = "android.hardware.screen.portrait",
        FEATURE_SCREEN_LANDSCAPE = "android.hardware.screen.landscape", FEATURE_GAMEPAD = "android.hardware.gamepad", FEATURE_AUDIO_OUTPUT = "android.hardware.audio.output",
        FEATURE_PICTURE_IN_PICTURE = "android.software.picture_in_picture", FEATURE_FREEFORM_WINDOW_MANAGEMENT = "android.software.freeform_window_management",
        FEATURE_EMBEDDED = "android.hardware.type.embedded", FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS = "android.software.activities_on_secondary_displays",
        FEATURE_HARDWARE_KEYSTORE = "android.hardware.hardware_keystore", FEATURE_STRONGBOX_KEYSTORE = "android.hardware.strongbox_keystore", FEATURE_USB_HOST = "android.hardware.usb.host",
        FEATURE_SECURE_LOCK_SCREEN = "android.software.secure_lock_screen", FEATURE_DEVICE_ADMIN = "android.software.device_admin", FEATURE_MANAGED_USERS = "android.software.managed_users",
        FEATURE_APP_WIDGETS = "android.software.app_widgets", FEATURE_HOME_SCREEN = "android.software.home_screen", FEATURE_INPUT_METHODS = "android.software.input_methods",
        FEATURE_LIVE_WALLPAPER = "android.software.live_wallpaper", FEATURE_PRINTING = "android.software.print", FEATURE_BACKUP = "android.software.backup";
    public static final String EXTRA_VERIFICATION_ID = "android.content.pm.extra.VERIFICATION_ID";
    public static class NameNotFoundException extends android.util.AndroidException { public NameNotFoundException() {} public NameNotFoundException(String s) { super(s); } }
    private static PackageManager sSelf;
    public static synchronized PackageManager self() { if (sSelf == null) sSelf = new PackageManager(); return sSelf; }
    private static boolean mine(String pkg) { return pkg != null && pkg.equals(husk.Native.packageName()); }
    /* 1.0.12: the installed-package list an app may read (QUERY_ALL_PACKAGES
     * is fake-granted like every permission). It answers with the APKs ZC
     * Droid has installed -- the Apps/<package> folders beside this app's
     * own data -- plus a stub list of core system packages, as a phone's
     * list would start. It never reflects iOS apps: the guest can only see
     * its own Android world. Other packages' entries are shallow (name,
     * source path, install time from base.apk); only the running app gets
     * a full manifest read. */
    private static final String[] SYSTEM_STUBS = {
        "com.android.systemui", "com.android.settings", "com.android.packageinstaller",
        "com.android.providers.settings", "com.android.providers.media.module", "com.android.shell",
        "com.android.inputmethod.latin", "com.android.launcher3", "com.android.dialer",
        "com.android.contacts", "com.android.calendar", "com.android.documentsui",
    };
    private static java.io.File appsRoot() {
        /* The running APK's own path names the Apps folder directly
         * (Apps/<pkg>/base.apk); that is the reliable anchor (1.0.29).
         * The dataDir walk stays as the fallback for layouts where the
         * APK is staged elsewhere. */
        String apk = husk.Native.apkPath();
        if (apk != null) {
            java.io.File pkgDir = new java.io.File(apk).getParentFile();
            java.io.File root = pkgDir != null ? pkgDir.getParentFile() : null;
            if (root != null && "Apps".equals(root.getName())) return root;
        }
        java.io.File d = new java.io.File(husk.Native.dataDir());
        for (int i = 0; i < 5 && d != null; i++, d = d.getParentFile()) {
            if ("Apps".equals(d.getName())) return d;
        }
        return null;
    }
    private static java.util.ArrayList<String> installedApks() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        java.io.File root = appsRoot();
        if (root != null) {
            java.io.File[] kids = root.listFiles();
            if (kids != null) for (java.io.File k : kids) {
                if (k.isDirectory() && new java.io.File(k, "base.apk").isFile()) out.add(k.getName());
            }
        }
        if (!out.contains(husk.Native.packageName())) out.add(husk.Native.packageName());
        java.util.Collections.sort(out);
        return out;
    }
    private static boolean stubSystem(String pkg) {
        if (pkg == null) return false;
        for (String s : SYSTEM_STUBS) if (s.equals(pkg)) return true;
        return false;
    }
    /** The uid a package runs as: the app's own, the platform's for system packages, and a stable per-package uid
        for the other installed APKs (never the same for two packages: an app grouping by uid must not merge them). */
    static int uidFor(String pkg) {
        if (mine(pkg)) return android.os.Process.myUid();
        if ("android".equals(pkg)) return 1000;
        if ("com.android.shell".equals(pkg)) return 2000;
        if (stubSystem(pkg)) return 1000;
        if (husk.GooglePackages.is(pkg)) return husk.GooglePackages.applicationInfo(pkg).uid;
        java.util.ArrayList<String> installed = installedApks();
        int n = 0;
        for (String s : installed) {
            if (mine(s)) continue;
            if (s.equals(pkg)) return 10002 + n;
            n++;
        }
        /* an uninstalled package named by an archive: the uid it would take, by the same ordering */
        int slot = 0;
        for (String s : installed) if (!mine(s) && s.compareTo(pkg) < 0) slot++;
        return 10002 + slot;
    }

    /** Another APK's parsed manifest and resources, cached by path and mtime. */
    static final class ArchiveInfo {
        husk.Manifest.Archive archive;
        husk.ArchiveResources resources;
        long mtime;
    }
    /* Bounded (1.0.32): an unbounded archive cache kept every
       installed APK's resource table resident, and one unreadable
       archive's exception escaped into the asking app's main thread
       (MT died building its app list). Failures are cached too, so
       a broken archive is not re-parsed on every query. */
    private static final java.util.LinkedHashMap<String, ArchiveInfo> sArchives = new java.util.LinkedHashMap<String, ArchiveInfo>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, ArchiveInfo> e) { return size() > 8; }
    };
    static ArchiveInfo archiveInfo(String apkPath) {
        if (apkPath == null) return null;
        java.io.File f = new java.io.File(apkPath);
        if (!f.isFile()) return null;
        synchronized (sArchives) {
            ArchiveInfo ai = sArchives.get(apkPath);
            if (ai != null && ai.mtime == f.lastModified()) return ai;
            ai = new ArchiveInfo();
            ai.mtime = f.lastModified();
            try {
                ai.archive = husk.Manifest.parseArchive(apkPath);
                ai.resources = new husk.ArchiveResources(apkPath);
            } catch (Throwable t) {
                android.util.Log.w("PackageManager", "pm: archive unreadable: " + apkPath + ": " + t);
                ai.archive = null;
                ai.resources = null;
            }
            sArchives.put(apkPath, ai);
            return ai;
        }
    }
    /** A foreign archive's label, or null: never throws into the caller. */
    private static String archiveLabel(ArchiveInfo ai) {
        try {
            if (ai == null || ai.archive == null) return null;
            if (ai.archive.appLabelText != null) return ai.archive.appLabelText;
            return ai.resources != null ? ai.resources.label(ai.archive.appLabelRes) : null;
        } catch (Throwable t) {
            return null;
        }
    }
    private static java.io.File installedApkFile(String pkg) {
        java.io.File root = appsRoot();
        if (root == null) return null;
        java.io.File apk = new java.io.File(new java.io.File(root, pkg), "base.apk");
        return apk.isFile() ? apk : null;
    }
    static boolean knownPackage(String pkg) {
        return pkg != null && (mine(pkg) || "android".equals(pkg) || stubSystem(pkg) || husk.GooglePackages.is(pkg) || installedApkFile(pkg) != null);
    }
    /** The Apps/ folder an installed package's base.apk lives in, for PackageInstaller's commit. */
    static java.io.File appsRootDir() { return appsRoot(); }
    private static Signature[] certsFor(String pkg) {
        if (mine(pkg) || "android".equals(pkg) || stubSystem(pkg)) return husk.ApkSigner.signatures();
        if (husk.GooglePackages.is(pkg)) return husk.GooglePackages.packageInfo(pkg).signatures;
        java.io.File apk = installedApkFile(pkg);
        return apk != null ? husk.ApkSigner.signatures(apk.getPath()) : null;
    }

    private static PackageInfo shallowInfo(String pkg, boolean system) {
        PackageInfo p = new PackageInfo();
        p.packageName = pkg; p.versionCode = 1; p.versionName = "1.0";
        ApplicationInfo a = new ApplicationInfo();
        a.packageName = a.processName = pkg; a.enabled = true;
        a.flags = (system ? ApplicationInfo.FLAG_SYSTEM : 0) | ApplicationInfo.FLAG_HAS_CODE | ApplicationInfo.FLAG_INSTALLED
            | ApplicationInfo.FLAG_ALLOW_BACKUP | ApplicationInfo.FLAG_SUPPORTS_RTL | ApplicationInfo.FLAG_HARDWARE_ACCELERATED
            | ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS;
        a.uid = uidFor(pkg);
        a.targetSdkVersion = android.os.Build.VERSION.SDK_INT; a.minSdkVersion = 26;
        a.nonLocalizedLabel = pkg;
        java.io.File root = appsRoot();
        if (system) {
            a.sourceDir = a.publicSourceDir = "/system/app/" + pkg + "/base.apk";
            a.dataDir = "/data/data/" + pkg;
            p.signatures = husk.ApkSigner.signatures();
            p.signingInfo = new SigningInfo(p.signatures, husk.ApkSigner.schemeVersion());
        } else if (root != null) {
            java.io.File apk = new java.io.File(new java.io.File(root, pkg), "base.apk");
            if (apk.isFile()) {
                a.sourceDir = a.publicSourceDir = apk.getPath();
                a.nativeLibraryDir = apk.getParent() + "/lib/arm64";
                a.dataDir = "/data/data/" + pkg;
                p.firstInstallTime = p.lastUpdateTime = apk.lastModified();
                ArchiveInfo ai = archiveInfo(apk.getPath());
                if (ai != null && ai.archive != null) {
                    p.versionCode = ai.archive.versionCode;
                    p.versionName = ai.archive.versionName != null ? ai.archive.versionName : "1.0";
                    a.targetSdkVersion = ai.archive.targetSdk;
                    a.minSdkVersion = ai.archive.minSdk;
                    a.labelRes = ai.archive.appLabelRes;
                    a.icon = ai.archive.appIconRes;
                    a.theme = ai.archive.appTheme;
                    String label = archiveLabel(ai);
                    if (label != null) a.nonLocalizedLabel = label;
                    p.requestedPermissions = ai.archive.permissions.toArray(new String[0]);
                    p.requestedPermissionsFlags = new int[p.requestedPermissions.length];
                    java.util.Arrays.fill(p.requestedPermissionsFlags, PackageInfo.REQUESTED_PERMISSION_GRANTED);
                }
                try {
                    p.signatures = husk.ApkSigner.signatures(apk.getPath());
                    p.signingInfo = new SigningInfo(p.signatures, husk.ApkSigner.schemeVersion(apk.getPath()));
                } catch (Throwable t) { /* a foreign archive's signature read must not kill the asker (1.0.32) */ }
            }
        }
        p.applicationInfo = a;
        if (p.signatures == null) p.signatures = new Signature[] { new Signature("") };
        if (p.requestedPermissions == null) { p.requestedPermissions = new String[0]; p.requestedPermissionsFlags = new int[0]; }
        return p;
    }
    /** An APK file that is not (or not yet) installed, read the way the platform reads it for
        getPackageArchiveInfo: the manifest names the package, its version, label and icon
        resources and the components it declares; the signing certificates come from the file
        itself. The ApplicationInfo's sourceDir is the archive path, so loadLabel/loadIcon and
        getResourcesForApplication resolve against this APK's own resources. Null when the file
        is not a readable APK, as on Android. */
    static PackageInfo archivePackageInfo(String apkPath, int flags) {
        ArchiveInfo ai = archiveInfo(apkPath);
        if (ai == null || ai.archive == null || ai.archive.packageName == null) return null;
        husk.Manifest.Archive ar = ai.archive;
        String pkg = ar.packageName;
        PackageInfo p = new PackageInfo();
        p.packageName = pkg;
        p.versionCode = ar.versionCode;
        p.versionName = ar.versionName != null ? ar.versionName : "1.0";
        java.io.File apk = new java.io.File(apkPath);
        p.firstInstallTime = p.lastUpdateTime = apk.lastModified();
        p.requestedPermissions = ar.permissions.toArray(new String[0]);
        p.requestedPermissionsFlags = new int[p.requestedPermissions.length];
        java.util.Arrays.fill(p.requestedPermissionsFlags, PackageInfo.REQUESTED_PERMISSION_GRANTED);
        if ((flags & GET_PERMISSIONS) != 0) {
            p.permissions = new PermissionInfo[ar.declaredPermissions.size()];
            for (int i = 0; i < p.permissions.length; i++) p.permissions[i] = permissionInfo(ar.declaredPermissions.get(i), pkg);
        }
        ApplicationInfo a = new ApplicationInfo();
        a.packageName = pkg;
        a.processName = pkg;
        a.className = ar.applicationClass;
        a.name = ar.applicationClass;
        a.enabled = true;
        a.uid = uidFor(pkg);
        a.targetSdkVersion = ar.targetSdk;
        a.minSdkVersion = ar.minSdk;
        a.labelRes = ar.appLabelRes;
        a.icon = ar.appIconRes;
        a.theme = ar.appTheme;
        String label = archiveLabel(ai);
        a.nonLocalizedLabel = label != null ? label : pkg;
        a.sourceDir = a.publicSourceDir = apkPath;
        a.nativeLibraryDir = apk.getParent() != null ? apk.getParent() + "/lib/arm64" : "/data/app/" + pkg + "/lib/arm64";
        a.dataDir = "/data/data/" + pkg;
        a.flags = ApplicationInfo.FLAG_HAS_CODE | ApplicationInfo.FLAG_ALLOW_BACKUP | ApplicationInfo.FLAG_SUPPORTS_RTL
            | ApplicationInfo.FLAG_HARDWARE_ACCELERATED | ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS
            | (knownPackage(pkg) ? ApplicationInfo.FLAG_INSTALLED : 0);
        p.applicationInfo = a;
        if ((flags & GET_ACTIVITIES) != 0) {
            p.activities = new ActivityInfo[ar.activities.size()];
            for (int i = 0; i < p.activities.length; i++) { p.activities[i] = activity(pkg, ar.activities.get(i)); p.activities[i].applicationInfo = a; }
        }
        if ((flags & GET_RECEIVERS) != 0) {
            p.receivers = new ActivityInfo[ar.receivers.size()];
            for (int i = 0; i < p.receivers.length; i++) { p.receivers[i] = activity(pkg, ar.receivers.get(i)); p.receivers[i].applicationInfo = a; }
        }
        if ((flags & GET_SERVICES) != 0) {
            p.services = new ServiceInfo[ar.services.size()];
            for (int i = 0; i < p.services.length; i++) { p.services[i] = service(pkg, ar.services.get(i)); p.services[i].applicationInfo = a; }
        }
        if ((flags & GET_PROVIDERS) != 0) {
            p.providers = new ProviderInfo[ar.providers.size()];
            for (int i = 0; i < p.providers.length; i++) { p.providers[i] = provider(pkg, ar.providers.get(i)); p.providers[i].applicationInfo = a; }
        }
        p.signatures = husk.ApkSigner.signatures(apkPath);
        p.signingInfo = new SigningInfo(p.signatures, husk.ApkSigner.schemeVersion(apkPath));
        if (p.signatures == null) p.signatures = new Signature[0];
        return p;
    }
    /* the process a component names (android:process: ":x" is the app's own "<package>:x"), the app's process when it names none */
    private static String process(husk.Manifest.Component c) {
        String pkg = husk.Native.packageName();
        return c.process == null || c.process.isEmpty() ? pkg : c.process.startsWith(":") ? pkg + c.process : c.process;
    }
    /* a component's stored enabled state (setComponentEnabledSetting) over its manifest state: an app that disabled
       its own alias (an icon switcher) must read it back disabled, or query results keep offering it */
    private static boolean componentEnabled(String pkg, husk.Manifest.Component c) {
        if (mine(pkg)) {
            int state = self().getComponentEnabledSetting(new ComponentName(pkg, c.name));
            if (state == COMPONENT_ENABLED_STATE_DISABLED || state == COMPONENT_ENABLED_STATE_DISABLED_USER || state == COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) return false;
            if (state == COMPONENT_ENABLED_STATE_ENABLED) return true;
        }
        return c.enabled;
    }
    private static ActivityInfo activity(husk.Manifest.Component c) { return activity(husk.Native.packageName(), c); }
    private static ActivityInfo activity(String pkg, husk.Manifest.Component c) {
        ActivityInfo a = new ActivityInfo();
        a.name = c.name; a.packageName = pkg; a.theme = c.theme; a.labelRes = c.label; a.icon = c.icon; a.screenOrientation = c.screenOrientation;
        a.configChanges = c.configChanges; a.launchMode = c.launchMode; a.exported = c.exported; a.enabled = componentEnabled(pkg, c); a.metaData = c.metaData; a.parentActivityName = c.parentActivity;
        a.softInputMode = c.windowSoftInputMode; a.processName = mine(pkg) ? process(c) : (c.process == null || c.process.isEmpty() ? pkg : c.process.startsWith(":") ? pkg + c.process : c.process); a.taskAffinity = a.packageName;
        return a;
    }
    private static ServiceInfo service(husk.Manifest.Component c) { return service(husk.Native.packageName(), c); }
    private static ServiceInfo service(String pkg, husk.Manifest.Component c) { ServiceInfo s = new ServiceInfo(); s.name = c.name; s.packageName = pkg; s.exported = c.exported; s.enabled = componentEnabled(pkg, c); s.metaData = c.metaData; s.permission = c.permission; s.processName = mine(pkg) ? process(c) : pkg; return s; }
    private static ProviderInfo provider(husk.Manifest.Component c) { return provider(husk.Native.packageName(), c); }
    private static ProviderInfo provider(String pkg, husk.Manifest.Component c) { ProviderInfo p = new ProviderInfo(); p.name = c.name; p.packageName = pkg; p.authority = c.authorities; p.exported = c.exported; p.enabled = componentEnabled(pkg, c); p.metaData = c.metaData; p.processName = mine(pkg) ? process(c) : pkg; return p; }
    public PackageInfo getPackageInfo(String pkg, int flags) throws NameNotFoundException {
        if ("android".equals(pkg)) {
            // the platform itself (okhttp, Play libraries and WebView checks read its version)
            PackageInfo p = new PackageInfo();
            p.packageName = "android"; p.versionCode = android.os.Build.VERSION.SDK_INT; p.versionName = android.os.Build.VERSION.RELEASE;
            ApplicationInfo a = new ApplicationInfo();
            a.packageName = a.processName = "android"; a.flags = ApplicationInfo.FLAG_SYSTEM; a.targetSdkVersion = a.minSdkVersion = android.os.Build.VERSION.SDK_INT; a.enabled = true;
            a.uid = 1000; a.sourceDir = a.publicSourceDir = "/system/framework/framework-res.apk"; a.dataDir = "/data/system";
            p.applicationInfo = a;
            p.signatures = husk.ApkSigner.signatures();
            p.signingInfo = new SigningInfo(p.signatures, husk.ApkSigner.schemeVersion());
            return p;
        }
        if (husk.GooglePackages.is(pkg)) return husk.GooglePackages.packageInfo(pkg);
        if (stubSystem(pkg)) return shallowInfo(pkg, true);
        if (!mine(pkg)) {
            if (installedApks().contains(pkg)) {
                /* Another installed APK answers from its own manifest,
                 * flags honored (1.0.29): GET_ACTIVITIES and friends
                 * must not come back empty for other packages -- a
                 * launcher counting launchable apps reads exactly that. */
                java.io.File apk = installedApkFile(pkg);
                PackageInfo full = apk != null ? archivePackageInfo(apk.getPath(), flags) : null;
                return full != null ? full : shallowInfo(pkg, false);
            }
            throw new NameNotFoundException(pkg);
        }
        husk.Manifest.read();
        PackageInfo p = new PackageInfo();
        p.packageName = pkg; p.versionCode = husk.Manifest.versionCode; p.versionName = husk.Manifest.versionName != null ? husk.Manifest.versionName : "1.0";
        p.firstInstallTime = p.lastUpdateTime = new java.io.File(husk.Native.apkPath()).lastModified();
        p.installLocation = husk.Manifest.installLocation;
        p.requestedPermissions = husk.Manifest.permissions.toArray(new String[0]);
        p.requestedPermissionsFlags = new int[p.requestedPermissions.length];
        java.util.Arrays.fill(p.requestedPermissionsFlags, PackageInfo.REQUESTED_PERMISSION_GRANTED);
        if ((flags & GET_ACTIVITIES) != 0) { p.activities = new ActivityInfo[husk.Manifest.activities.size()]; for (int i = 0; i < p.activities.length; i++) p.activities[i] = activity(husk.Manifest.activities.get(i)); }
        if ((flags & GET_RECEIVERS) != 0) { p.receivers = new ActivityInfo[husk.Manifest.receivers.size()]; for (int i = 0; i < p.receivers.length; i++) p.receivers[i] = activity(husk.Manifest.receivers.get(i)); }
        if ((flags & GET_SERVICES) != 0) { p.services = new ServiceInfo[husk.Manifest.services.size()]; for (int i = 0; i < p.services.length; i++) p.services[i] = service(husk.Manifest.services.get(i)); }
        if ((flags & GET_PROVIDERS) != 0) { p.providers = new ProviderInfo[husk.Manifest.providers.size()]; for (int i = 0; i < p.providers.length; i++) p.providers[i] = provider(husk.Manifest.providers.get(i)); }
        return p;
    }
    public PackageInfo getPackageInfo(String pkg, PackageInfoFlags flags) throws NameNotFoundException { return getPackageInfo(pkg, (int) flags.getValue()); }
    public PackageInfo getPackageInfo(android.content.pm.VersionedPackage v, int flags) throws NameNotFoundException { return getPackageInfo(v.getPackageName(), flags); }
    public static final class PackageInfoFlags { private final long v; private PackageInfoFlags(long v) { this.v = v; } public static PackageInfoFlags of(long v) { return new PackageInfoFlags(v); } public long getValue() { return v; } }
    public static final class ApplicationInfoFlags { private final long v; private ApplicationInfoFlags(long v) { this.v = v; } public static ApplicationInfoFlags of(long v) { return new ApplicationInfoFlags(v); } public long getValue() { return v; } }
    public static final class ComponentInfoFlags { private final long v; private ComponentInfoFlags(long v) { this.v = v; } public static ComponentInfoFlags of(long v) { return new ComponentInfoFlags(v); } public long getValue() { return v; } }
    public static final class ResolveInfoFlags { private final long v; private ResolveInfoFlags(long v) { this.v = v; } public static ResolveInfoFlags of(long v) { return new ResolveInfoFlags(v); } public long getValue() { return v; } }
    public ApplicationInfo getApplicationInfo(String pkg, int flags) throws NameNotFoundException {
        if ("android".equals(pkg)) return getPackageInfo("android", flags).applicationInfo;
        if (husk.GooglePackages.is(pkg)) return husk.GooglePackages.applicationInfo(pkg);
        if (stubSystem(pkg)) return shallowInfo(pkg, true).applicationInfo;
        if (!mine(pkg)) {
            if (installedApks().contains(pkg)) return shallowInfo(pkg, false).applicationInfo;
            throw new NameNotFoundException(pkg);
        }
        return ApplicationInfo.self();
    }
    public ApplicationInfo getApplicationInfo(String pkg, ApplicationInfoFlags flags) throws NameNotFoundException { return getApplicationInfo(pkg, 0); }
    public ActivityInfo getActivityInfo(ComponentName c, int flags) throws NameNotFoundException {
        husk.Manifest.Component m = husk.Manifest.activity(c.getClassName());
        if (m == null) for (husk.Manifest.Component a : husk.Manifest.activities) if (a.name.endsWith(c.getClassName())) m = a;
        if (m == null) throw new NameNotFoundException(c.toString());
        return activity(m);
    }
    public ActivityInfo getActivityInfo(ComponentName c, ComponentInfoFlags flags) throws NameNotFoundException { return getActivityInfo(c, 0); }
    public ActivityInfo getReceiverInfo(ComponentName c, int flags) throws NameNotFoundException { for (husk.Manifest.Component r : husk.Manifest.receivers) if (r.name.equals(c.getClassName())) return activity(r); throw new NameNotFoundException(c.toString()); }
    public ServiceInfo getServiceInfo(ComponentName c, int flags) throws NameNotFoundException { for (husk.Manifest.Component s : husk.Manifest.services) if (s.name.equals(c.getClassName())) return service(s); throw new NameNotFoundException(c.toString()); }
    public ServiceInfo getServiceInfo(ComponentName c, ComponentInfoFlags flags) throws NameNotFoundException { return getServiceInfo(c, 0); }
    public ProviderInfo getProviderInfo(ComponentName c, int flags) throws NameNotFoundException { for (husk.Manifest.Component p : husk.Manifest.providers) if (p.name.equals(c.getClassName())) return provider(p); throw new NameNotFoundException(c.toString()); }
    public ProviderInfo resolveContentProvider(String authority, int flags) { for (husk.Manifest.Component p : husk.Manifest.providers) if (p.authorities != null && java.util.Arrays.asList(p.authorities.split(";")).contains(authority)) return provider(p); return null; }
    public List<ProviderInfo> queryContentProviders(String process, int uid, int flags) { ArrayList<ProviderInfo> l = new ArrayList<>(); for (husk.Manifest.Component p : husk.Manifest.providers) l.add(provider(p)); return l; }
    public boolean hasSystemFeature(String name) { return hasSystemFeature(name, 0); }
    /* Pixel-like: apps refuse to start when a common phone feature is missing. TV/watch/car stay false. */
    private static final String[] FEATURES_YES = {
        FEATURE_TOUCHSCREEN, FEATURE_TOUCHSCREEN_MULTITOUCH, FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND,
        FEATURE_FAKETOUCH, FEATURE_SCREEN_PORTRAIT, FEATURE_SCREEN_LANDSCAPE, FEATURE_WIFI, FEATURE_AUDIO_OUTPUT,
        "android.hardware.audio.low_latency",
        FEATURE_OPENGLES_EXTENSION_PACK, FEATURE_SENSOR_ACCELEROMETER, FEATURE_SENSOR_GYROSCOPE, FEATURE_SENSOR_COMPASS,
        FEATURE_INPUT_METHODS, FEATURE_GAMEPAD, FEATURE_CAMERA, FEATURE_CAMERA_ANY, FEATURE_CAMERA_FRONT, FEATURE_CAMERA_FLASH, FEATURE_CAMERA_AUTOFOCUS,
        FEATURE_MICROPHONE, FEATURE_LOCATION, FEATURE_LOCATION_GPS, "android.hardware.location.network",
        FEATURE_BLUETOOTH, FEATURE_BLUETOOTH_LE, FEATURE_WEBVIEW, FEATURE_PICTURE_IN_PICTURE, "android.software.autofill",
        FEATURE_HOME_SCREEN, FEATURE_BACKUP, FEATURE_PRINTING, FEATURE_APP_WIDGETS, FEATURE_LIVE_WALLPAPER,
        FEATURE_SECURE_LOCK_SCREEN, FEATURE_DEVICE_ADMIN, FEATURE_MANAGED_USERS, FEATURE_TELEPHONY,
        "android.software.midi", "android.hardware.ram.normal", FEATURE_HARDWARE_KEYSTORE, "android.software.connectionservice",
        FEATURE_VULKAN_HARDWARE_LEVEL, FEATURE_VULKAN_HARDWARE_VERSION, "android.software.opengles.deqp.level",
        FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS, FEATURE_FREEFORM_WINDOW_MANAGEMENT,
    };
    public boolean hasSystemFeature(String name, int version) {
        if (name == null) return false;
        if (name.startsWith("android.hardware.touchscreen") || name.startsWith("android.hardware.faketouch")
                || name.startsWith("android.hardware.camera") || name.startsWith("android.hardware.wifi")
                || name.startsWith("android.hardware.opengles") || name.startsWith("android.hardware.vulkan")
                || name.startsWith("android.hardware.sensor.accelerometer") || name.startsWith("android.hardware.audio")
                || name.startsWith("android.software.webview") || name.startsWith("android.software.opengles"))
            return true;
        /* A leanback app runs as a TV (1.0.20): the TV features answer true for it, matching its
         * TELEVISION uiMode, so TV-gated code paths are reachable consistently. */
        if (name.equals(FEATURE_LEANBACK) || name.equals(FEATURE_TELEVISION)
                || name.equals("android.software.live_tv") || name.equals("android.software.leanback_only"))
            return husk.Native.uiModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
        if (name.equals(FEATURE_WATCH)
                || name.equals(FEATURE_AUTOMOTIVE) || name.equals(FEATURE_PC) || name.equals(FEATURE_EMBEDDED)
                || name.equals(FEATURE_NFC) || name.equals("android.hardware.consumerir") || name.equals(FEATURE_FINGERPRINT)
                || name.equals("android.hardware.biometrics.face") || name.equals("android.hardware.biometrics.iris")
                || name.equals("android.hardware.ethernet"))
            return false;
        for (String y : FEATURES_YES) if (y.equals(name)) return true;
        return false;
    }
    public FeatureInfo[] getSystemAvailableFeatures() {
        FeatureInfo[] f = new FeatureInfo[FEATURES_YES.length + 1];
        for (int i = 0; i < FEATURES_YES.length; i++) { f[i] = new FeatureInfo(); f[i].name = FEATURES_YES[i]; }
        f[FEATURES_YES.length] = new FeatureInfo();
        f[FEATURES_YES.length].reqGlEsVersion = ConfigurationInfo.huskDevice().reqGlEsVersion;
        return f;
    }
    public String[] getSystemSharedLibraryNames() {
        return new String[] { "android.test.base", "android.test.mock", "android.test.runner", "org.apache.http.legacy",
                              "android.ext.shared", "javax.obex" };
    }
    public int checkPermission(String perm, String pkg) {
        if (perm == null || pkg == null) return PERMISSION_DENIED;
        if (mine(pkg)) { husk.Manifest.read(); return husk.Manifest.permissions.contains(perm) ? PERMISSION_GRANTED : PERMISSION_DENIED; }
        if ("android".equals(pkg) || stubSystem(pkg) || husk.GooglePackages.is(pkg)) return PERMISSION_GRANTED;
        java.io.File apk = installedApkFile(pkg);
        if (apk == null) return PERMISSION_DENIED;
        ArchiveInfo ai = archiveInfo(apk.getPath());
        return ai != null && ai.archive != null && ai.archive.permissions.contains(perm) ? PERMISSION_GRANTED : PERMISSION_DENIED;
    }
    public boolean isPermissionRevokedByPolicy(String perm, String pkg) { return false; }
    /* the platform's own permissions and their protection levels (the ones an app asks about when deciding what it may do) */
    private static final java.util.HashSet<String> PERM_DANGEROUS = new java.util.HashSet<>(java.util.Arrays.asList(
        "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO", "android.permission.CAMERA", "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.GET_ACCOUNTS", "android.permission.READ_CALENDAR",
        "android.permission.WRITE_CALENDAR", "android.permission.SEND_SMS", "android.permission.RECEIVE_SMS", "android.permission.READ_SMS",
        "android.permission.CALL_PHONE", "android.permission.READ_PHONE_STATE", "android.permission.READ_PHONE_NUMBERS", "android.permission.BODY_SENSORS",
        "android.permission.POST_NOTIFICATIONS", "android.permission.NEARBY_WIFI_DEVICES", "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE", "android.permission.UWB_RANGING", "android.permission.ACTIVITY_RECOGNITION"));
    private static final java.util.HashSet<String> PERM_SIGNATURE = new java.util.HashSet<>(java.util.Arrays.asList(
        "android.permission.BIND_ACCESSIBILITY_SERVICE", "android.permission.BIND_DEVICE_ADMIN", "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        "android.permission.BIND_VPN_SERVICE", "android.permission.BIND_WALLPAPER", "android.permission.MANAGE_USERS", "android.permission.INSTALL_PACKAGES",
        "android.permission.DELETE_PACKAGES", "android.permission.WRITE_SECURE_SETTINGS", "android.permission.READ_PRIVILEGED_PHONE_STATE",
        "android.permission.MASTER_CLEAR", "android.permission.BATTERY_STATS", "android.permission.DEVICE_POWER", "android.permission.SET_TIME"));
    public PermissionInfo getPermissionInfo(String name, int flags) throws NameNotFoundException {
        if (name == null) throw new NameNotFoundException("null");
        husk.Manifest.read();
        for (husk.Manifest.DeclaredPermission dp : husk.Manifest.declaredPermissions) if (name.equals(dp.name)) return permissionInfo(dp, husk.Native.packageName());
        for (String pkg : installedApks()) {
            if (mine(pkg)) continue;
            java.io.File apk = installedApkFile(pkg);
            ArchiveInfo ai = apk != null ? archiveInfo(apk.getPath()) : null;
            if (ai != null && ai.archive != null) for (husk.Manifest.DeclaredPermission dp : ai.archive.declaredPermissions) if (name.equals(dp.name)) return permissionInfo(dp, pkg);
        }
        if (!name.startsWith("android.permission.")) throw new NameNotFoundException(name);
        PermissionInfo p = new PermissionInfo();
        p.name = name; p.packageName = "android";
        p.nonLocalizedLabel = name.substring("android.permission.".length()).replace('_', ' ');
        if (PERM_DANGEROUS.contains(name)) p.protectionLevel = PermissionInfo.PROTECTION_DANGEROUS;
        else if (PERM_SIGNATURE.contains(name)) p.protectionLevel = PermissionInfo.PROTECTION_SIGNATURE;
        else if (name.equals("android.permission.MANAGE_EXTERNAL_STORAGE") || name.equals("android.permission.REQUEST_INSTALL_PACKAGES")) p.protectionLevel = PermissionInfo.PROTECTION_SIGNATURE | PermissionInfo.PROTECTION_FLAG_APPOP;
        else if (name.equals("android.permission.WRITE_SETTINGS") || name.equals("android.permission.SYSTEM_ALERT_WINDOW")) p.protectionLevel = PermissionInfo.PROTECTION_SIGNATURE | PermissionInfo.PROTECTION_FLAG_APPOP | PermissionInfo.PROTECTION_FLAG_PREINSTALLED | PermissionInfo.PROTECTION_FLAG_DEVELOPMENT;
        else p.protectionLevel = PermissionInfo.PROTECTION_NORMAL;
        return p;
    }
    private static PermissionInfo permissionInfo(husk.Manifest.DeclaredPermission dp, String pkg) {
        PermissionInfo p = new PermissionInfo();
        p.name = dp.name; p.packageName = pkg; p.protectionLevel = dp.protectionLevel; p.labelRes = dp.labelRes;
        p.nonLocalizedLabel = dp.label != null ? dp.label : dp.name.substring(dp.name.lastIndexOf('.') + 1);
        return p;
    }
    private static java.util.HashSet<String> certKeys(Signature[] sigs) {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        if (sigs != null) for (Signature s : sigs) { byte[] b = s.toByteArray(); if (b.length > 0) out.add(java.util.Base64.getEncoder().encodeToString(b)); }
        return out;
    }
    public int checkSignatures(String a, String b) {
        Signature[] sa = certsFor(a), sb = certsFor(b);
        if (sa == null || sb == null) return SIGNATURE_UNKNOWN_PACKAGE;
        java.util.HashSet<String> ka = certKeys(sa), kb = certKeys(sb);
        if (ka.isEmpty() || kb.isEmpty()) return SIGNATURE_UNKNOWN_PACKAGE;
        return ka.equals(kb) ? SIGNATURE_MATCH : SIGNATURE_NO_MATCH;
    }
    public int checkSignatures(int a, int b) {
        String[] pa = getPackagesForUid(a), pb = getPackagesForUid(b);
        if (pa == null || pb == null || pa.length == 0 || pb.length == 0) return SIGNATURE_UNKNOWN_PACKAGE;
        return checkSignatures(pa[0], pb[0]);
    }
    public boolean hasSigningCertificate(String pkg, byte[] cert, int type) {
        Signature[] sigs = certsFor(pkg);
        if (sigs == null || cert == null) return false;
        for (Signature s : sigs) {
            byte[] raw = s.toByteArray();
            if (type == CERT_INPUT_SHA256) {
                try {
                    byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw);
                    if (java.util.Arrays.equals(digest, cert)) return true;
                } catch (Exception e) { return false; }
            } else if (java.util.Arrays.equals(raw, cert)) return true;
        }
        return false;
    }
    public CharSequence getApplicationLabel(ApplicationInfo a) { return a.loadLabel(this); }
    public android.graphics.drawable.Drawable getApplicationIcon(ApplicationInfo a) { return a.loadIcon(this); }
    public android.graphics.drawable.Drawable getApplicationIcon(String pkg) throws NameNotFoundException { return getApplicationIcon(getApplicationInfo(pkg, 0)); }
    public android.graphics.drawable.Drawable getApplicationLogo(ApplicationInfo a) { return null; }
    public android.graphics.drawable.Drawable getActivityIcon(ComponentName c) throws NameNotFoundException { return getActivityInfo(c, 0).loadIcon(this); }
    public android.graphics.drawable.Drawable getDefaultActivityIcon() { return new android.graphics.drawable.ColorDrawable(0); }
    public android.graphics.drawable.Drawable getDrawable(String pkg, int res, ApplicationInfo a) {
        try { return getResourcesForApplication(pkg).getDrawable(res); } catch (Exception e) { return null; }
    }
    public CharSequence getText(String pkg, int res, ApplicationInfo a) {
        try { return getResourcesForApplication(pkg).getText(res); } catch (Exception e) { return null; }
    }
    public android.content.res.Resources getResourcesForApplication(String pkg) throws NameNotFoundException {
        if (mine(pkg) || "android".equals(pkg)) return husk.ContextImpl.app().getResources();
        java.io.File apk = installedApkFile(pkg);
        if (apk != null) { ArchiveInfo ai = archiveInfo(apk.getPath()); if (ai != null) return ai.resources; }
        if (a_sourceDirOf(pkg) != null) { ArchiveInfo ai = archiveInfo(a_sourceDirOf(pkg)); if (ai != null) return ai.resources; }
        throw new NameNotFoundException(pkg);
    }
    private static String a_sourceDirOf(String pkg) {
        try { ApplicationInfo a = self().getApplicationInfo(pkg, 0); return a != null ? a.sourceDir : null; } catch (Exception e) { return null; }
    }
    public android.content.res.Resources getResourcesForApplication(ApplicationInfo a) throws NameNotFoundException {
        if (a == null) throw new NameNotFoundException("null");
        /* An archive's ApplicationInfo (getPackageArchiveInfo) names its file in sourceDir: its
           resources are that file's, installed or not. */
        if (a.sourceDir != null && !mine(a.packageName) && new java.io.File(a.sourceDir).isFile()) {
            ArchiveInfo ai = archiveInfo(a.sourceDir);
            if (ai != null) return ai.resources;
        }
        return getResourcesForApplication(a.packageName);
    }
    /** The application's resources under an override configuration (a locale or font scale the
        caller picked): a fresh Resources over the same tables, never the shared one mutated. */
    static android.content.res.Resources resourcesWithConfig(android.content.res.Resources base, android.content.res.Configuration cfg) {
        if (cfg == null) return base;
        if (base instanceof husk.ArchiveResources) return new husk.ArchiveResources(((husk.ArchiveResources) base).apkPath(), cfg);
        return new android.content.res.Resources(base.getAssets(), base.getDisplayMetrics(), cfg);
    }
    public android.content.res.Resources getResourcesForActivity(ComponentName c) { return husk.ContextImpl.app().getResources(); }
    public String getInstallerPackageName(String pkg) { return "com.android.vending"; }
    public InstallSourceInfo getInstallSourceInfo(String pkg) throws NameNotFoundException { return new InstallSourceInfo(); }
    private static android.content.IntentFilter filterOf(husk.Manifest.Filter f) {
        android.content.IntentFilter out = new android.content.IntentFilter();
        for (String a : f.actions) if (a != null) out.addAction(a);
        for (String c : f.categories) if (c != null) out.addCategory(c);
        for (String s : f.schemes) if (s != null && !s.startsWith("@")) out.addDataScheme(s);
        for (String m : f.mimeTypes) if (m != null && !m.startsWith("@")) try { out.addDataType(m); } catch (Exception e) {}
        return out;
    }
    private static boolean queryable(husk.Manifest.Component c, husk.Manifest.Filter f, int flags) {
        boolean disabled = !componentEnabled(husk.Native.packageName(), c);
        if (disabled && (flags & MATCH_DISABLED_COMPONENTS) == 0) return false;
        if ((flags & MATCH_DEFAULT_ONLY) != 0 && (f == null || !f.categories.contains(Intent.CATEGORY_DEFAULT))) return false;
        return true;
    }
    public List<ResolveInfo> queryIntentActivities(Intent i, int flags) {
        ArrayList<ResolveInfo> l = new ArrayList<>();
        /* the app's own matches, all of them (a chooser or a file manager counting handlers needs the whole list) */
        for (husk.Manifest.Component c : husk.Manifest.match(husk.Manifest.activities, i)) {
            husk.Manifest.Filter matched = null;
            for (husk.Manifest.Filter f : c.filters) if (husk.Manifest.matches(f, i)) { matched = f; break; }
            if (!queryable(c, matched, flags)) continue;
            ResolveInfo r = new ResolveInfo();
            r.activityInfo = activity(c);
            r.filter = matched != null ? filterOf(matched) : null;
            l.add(r);
        }
        /* Other installed APKs (1.0.29): an explicit component, a
         * package-scoped intent, and a fully implicit intent all resolve
         * against their archives' filters, as on Android -- a TV
         * launcher's "my apps" is exactly an implicit MAIN+LAUNCHER (or
         * LEANBACK_LAUNCHER) query, and it must see every installed
         * app, not just the running one. Only Android apps are exposed;
         * iOS guests never enter this list. */
        String targetPkg = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        if (targetPkg == null || !mine(targetPkg)) {
            for (String pkg : installedApks()) {
                if (mine(pkg)) continue;
                if (targetPkg != null && !targetPkg.equals(pkg)) continue;
                java.io.File apk = installedApkFile(pkg);
                ArchiveInfo ai = apk != null ? archiveInfo(apk.getPath()) : null;
                if (ai == null || ai.archive == null) continue;
                if (i.getComponent() != null) {
                    for (husk.Manifest.Component c : ai.archive.activities) if (c.name.equals(i.getComponent().getClassName())) {
                        ResolveInfo r = new ResolveInfo(); r.activityInfo = activity(pkg, c); r.activityInfo.applicationInfo = shallowInfo(pkg, false).applicationInfo; l.add(r); break;
                    }
                    continue;
                }
                for (husk.Manifest.Component c : ai.archive.activities) {
                    if (!c.exported) continue;
                    husk.Manifest.Filter matched = null;
                    for (husk.Manifest.Filter f : c.filters) if (husk.Manifest.matches(f, i)) { matched = f; break; }
                    if (matched == null) continue;
                    if (!componentEnabled(pkg, c) && (flags & MATCH_DISABLED_COMPONENTS) == 0) continue;
                    if ((flags & MATCH_DEFAULT_ONLY) != 0 && !matched.categories.contains(Intent.CATEGORY_DEFAULT)) continue;
                    ResolveInfo r = new ResolveInfo();
                    r.activityInfo = activity(pkg, c);
                    r.activityInfo.applicationInfo = shallowInfo(pkg, false).applicationInfo;
                    r.filter = filterOf(matched);
                    l.add(r);
                }
            }
        }
        if (l.isEmpty() && Intent.ACTION_VIEW.equals(i.getAction()) && "application/vnd.android.package-archive".equals(i.getType())) {
            ResolveInfo r = new ResolveInfo();
            r.activityInfo = new ActivityInfo();
            r.activityInfo.name = "com.android.packageinstaller.PackageInstallerActivity";
            r.activityInfo.packageName = "com.android.packageinstaller";
            r.activityInfo.exported = true; r.activityInfo.enabled = true;
            r.nonLocalizedLabel = "Package installer";
            l.add(r);
        }
        /* The system Settings screens resolve (1.0.32): the core's own
         * settings page answers android.settings.*, as com.android.settings
         * does on a phone -- apps that check resolveActivity before
         * asking must find it. AppRunner.startActivity routes the
         * intent to the settings page (it excludes com.android.settings
         * from the app-switch path by reaching the system branch). */
        if (l.isEmpty() && i.getAction() != null && i.getAction().startsWith("android.settings.")) {
            ResolveInfo r = new ResolveInfo(); r.activityInfo = new ActivityInfo();
            r.activityInfo.name = "com.android.settings.Settings"; r.activityInfo.packageName = "com.android.settings";
            r.activityInfo.exported = true; r.activityInfo.enabled = true;
            r.nonLocalizedLabel = "Settings"; l.add(r);
        }
        if (l.isEmpty() && i.getData() != null && ("http".equals(i.getData().getScheme()) || "https".equals(i.getData().getScheme()) || "mailto".equals(i.getData().getScheme()))) {
            ResolveInfo r = new ResolveInfo(); r.activityInfo = new ActivityInfo(); r.activityInfo.name = "com.android.browser.Browser"; r.activityInfo.packageName = "com.android.browser"; r.nonLocalizedLabel = "Browser"; l.add(r);
        }
        return l;
    }
    public List<ResolveInfo> queryIntentActivities(Intent i, ResolveInfoFlags flags) { return queryIntentActivities(i, 0); }
    public ResolveInfo resolveActivity(Intent i, int flags) { List<ResolveInfo> l = queryIntentActivities(i, flags); return l.isEmpty() ? null : l.get(0); }
    public ResolveInfo resolveActivity(Intent i, ResolveInfoFlags flags) { return resolveActivity(i, 0); }
    public ResolveInfo resolveService(Intent i, int flags) { List<ResolveInfo> l = queryIntentServices(i, flags); return l.isEmpty() ? null : l.get(0); }
    /** The app's own services the intent reaches; and an intent meant for Google Play services (push registration, its APIs)
     *  resolves to it, as it is installed (husk.GooglePackages) -- apps take the first answer without checking for none. */
    public List<ResolveInfo> queryIntentServices(Intent i, int flags) {
        ArrayList<ResolveInfo> l = new ArrayList<>();
        for (husk.Manifest.Component c : husk.Manifest.match(husk.Manifest.services, i)) { ResolveInfo r = new ResolveInfo(); r.serviceInfo = service(c); l.add(r); }
        /* other installed APKs' exported services answer too (1.0.29) */
        String targetPkg = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        if (targetPkg == null || !mine(targetPkg)) {
            for (String pkg : installedApks()) {
                if (mine(pkg)) continue;
                if (targetPkg != null && !targetPkg.equals(pkg)) continue;
                java.io.File apk = installedApkFile(pkg);
                ArchiveInfo ai = apk != null ? archiveInfo(apk.getPath()) : null;
                if (ai == null || ai.archive == null) continue;
                for (husk.Manifest.Component c : ai.archive.services) {
                    if (!c.exported) continue;
                    if (i.getComponent() != null) {
                        if (!c.name.equals(i.getComponent().getClassName())) continue;
                    } else {
                        boolean hit = false;
                        for (husk.Manifest.Filter f : c.filters) if (husk.Manifest.matches(f, i)) { hit = true; break; }
                        if (!hit) continue;
                    }
                    ResolveInfo r = new ResolveInfo(); r.serviceInfo = service(pkg, c); r.serviceInfo.applicationInfo = shallowInfo(pkg, false).applicationInfo; l.add(r);
                }
            }
        }
        if (l.isEmpty() && googleService(i)) {
            ResolveInfo r = new ResolveInfo(); ServiceInfo s = new ServiceInfo();
            s.packageName = "com.google.android.gms"; s.name = "com.google.android.gms.chimera.GmsIntentOperationService"; s.exported = true; s.enabled = true;
            try { s.applicationInfo = husk.GooglePackages.applicationInfo(s.packageName); } catch (Exception e) {}
            r.serviceInfo = s; l.add(r);
        }
        return l;
    }
    private static boolean googleService(Intent i) {
        String p = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        String a = i.getAction();
        return "com.google.android.gms".equals(p) || (a != null && (a.startsWith("com.google.android.c2dm.intent.") || a.startsWith("com.google.android.gms.") || a.startsWith("com.google.firebase.")));
    }
    public List<ResolveInfo> queryBroadcastReceivers(Intent i, int flags) {
        ArrayList<ResolveInfo> l = new ArrayList<>();
        for (husk.Manifest.Component c : husk.Manifest.match(husk.Manifest.receivers, i)) { ResolveInfo r = new ResolveInfo(); r.activityInfo = activity(c); l.add(r); }
        /* other installed APKs' exported receivers answer too (1.0.29) */
        String targetPkg = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        if (targetPkg == null || !mine(targetPkg)) {
            for (String pkg : installedApks()) {
                if (mine(pkg)) continue;
                if (targetPkg != null && !targetPkg.equals(pkg)) continue;
                java.io.File apk = installedApkFile(pkg);
                ArchiveInfo ai = apk != null ? archiveInfo(apk.getPath()) : null;
                if (ai == null || ai.archive == null) continue;
                for (husk.Manifest.Component c : ai.archive.receivers) {
                    if (!c.exported) continue;
                    if (i.getComponent() != null) {
                        if (!c.name.equals(i.getComponent().getClassName())) continue;
                    } else {
                        boolean hit = false;
                        for (husk.Manifest.Filter f : c.filters) if (husk.Manifest.matches(f, i)) { hit = true; break; }
                        if (!hit) continue;
                    }
                    ResolveInfo r = new ResolveInfo(); r.activityInfo = activity(pkg, c); r.activityInfo.applicationInfo = shallowInfo(pkg, false).applicationInfo; l.add(r);
                }
            }
        }
        return l;
    }
    public List<ResolveInfo> queryIntentContentProviders(Intent i, int flags) { return new ArrayList<>(); }
    public Intent getLaunchIntentForPackage(String pkg) {
        if (!mine(pkg)) {
            /* another installed APK: name its launcher activity from its own manifest, as the platform does */
            java.io.File apk = installedApkFile(pkg);
            if (apk == null) return null;
            ArchiveInfo ai = archiveInfo(apk.getPath());
            husk.Manifest.Component c = ai != null && ai.archive != null ? ai.archive.launcher() : null;
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            return c != null ? i.setClassName(pkg, c.name) : i.setPackage(pkg);
        }
        husk.Manifest.Component c = husk.Manifest.launcher();
        return c == null ? null : new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(pkg, c.name);
    }
    public Intent getLeanbackLaunchIntentForPackage(String pkg) {
        /* The TV launch intent (1.0.29): a leanback launcher activity
         * when the package declares one, else null as on Android. */
        if (mine(pkg)) {
            husk.Manifest.Component c = husk.Manifest.leanbackLauncher();
            return c == null ? null : new Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.LEANBACK_LAUNCHER").setClassName(pkg, c.name);
        }
        java.io.File apk = installedApkFile(pkg);
        if (apk == null) return null;
        ArchiveInfo ai = archiveInfo(apk.getPath());
        husk.Manifest.Component c = ai != null && ai.archive != null ? ai.archive.leanbackLauncher() : null;
        return c == null ? null : new Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.LEANBACK_LAUNCHER").setClassName(pkg, c.name);
    }
    public List<PackageInfo> getInstalledPackages(int flags) {
        ArrayList<PackageInfo> l = new ArrayList<>();
        for (String pkg : installedApks()) {
            try { l.add(getPackageInfo(pkg, flags)); } catch (Throwable t) { /* one unreadable package must not kill the list (1.0.32) */ }
        }
        try { l.add(getPackageInfo("android", flags)); } catch (NameNotFoundException e) {}
        for (String g : new String[] { husk.GooglePackages.GMS, husk.GooglePackages.VENDING, husk.GooglePackages.GSF, husk.GooglePackages.WEBVIEW })
            try { l.add(getPackageInfo(g, flags)); } catch (NameNotFoundException e) {}
        for (String s : SYSTEM_STUBS) l.add(shallowInfo(s, true));
        return l;
    }
    public List<PackageInfo> getInstalledPackages(PackageInfoFlags flags) { return getInstalledPackages(0); }
    public List<ApplicationInfo> getInstalledApplications(int flags) {
        ArrayList<ApplicationInfo> l = new ArrayList<>();
        for (PackageInfo p : getInstalledPackages(flags)) if (p.applicationInfo != null) l.add(p.applicationInfo);
        return l;
    }
    public String[] getPackagesForUid(int uid) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        java.util.ArrayList<String> all = new java.util.ArrayList<>(installedApks());
        all.add("android");
        for (String s : SYSTEM_STUBS) all.add(s);
        for (String g : new String[] { husk.GooglePackages.GMS, husk.GooglePackages.VENDING, husk.GooglePackages.GSF, husk.GooglePackages.WEBVIEW }) all.add(g);
        for (String pkg : all) if (uidFor(pkg) == uid && !out.contains(pkg)) out.add(pkg);
        return out.isEmpty() ? null : out.toArray(new String[0]);
    }
    public String getNameForUid(int uid) {
        String[] pkgs = getPackagesForUid(uid);
        if (pkgs != null && pkgs.length > 0) return pkgs[0];
        return uid == 1000 ? "android" : String.valueOf(uid);
    }
    public int getPackageUid(String pkg, int flags) throws NameNotFoundException {
        if (!knownPackage(pkg)) throw new NameNotFoundException(pkg);
        return uidFor(pkg);
    }
    /* components the app enabled or disabled (Instagram turns its own on in stages and checks each took), kept across launches */
    private static java.util.Properties sStates;
    private static synchronized java.util.Properties states() {
        if (sStates == null) {
            sStates = new java.util.Properties();
            try (java.io.FileInputStream in = new java.io.FileInputStream(stateFile())) { sStates.load(in); } catch (Exception e) {}
        }
        return sStates;
    }
    private static java.io.File stateFile() { return new java.io.File(ApplicationInfo.self().dataDir, ".husk-component-states"); }
    public void setComponentEnabledSetting(ComponentName c, int state, int flags) {
        if (c == null) return;
        synchronized (PackageManager.class) {
            java.util.Properties p = states();
            String k = c.flattenToString(), v = Integer.toString(state);
            if (state == COMPONENT_ENABLED_STATE_DEFAULT ? p.remove(k) == null : v.equals(p.setProperty(k, v))) return;    /* unchanged */
            /* written once, shortly after a burst of changes (apps set hundreds at start-up) */
            if (sSavePending) return;
            sSavePending = true;
        }
        new Thread(() -> {
            try { Thread.sleep(500); } catch (InterruptedException e) {}
            synchronized (PackageManager.class) {
                sSavePending = false;
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(stateFile())) { sStates.store(out, null); } catch (Exception e) {}
            }
        }, "husk-component-states").start();
    }
    private static boolean sSavePending;
    public void setComponentEnabledSettings(java.util.List settings) {
        for (Object o : settings) { ComponentEnabledSetting s = (ComponentEnabledSetting) o; setComponentEnabledSetting(s.getComponentName(), s.getEnabledState(), s.getEnabledFlags()); }
    }
    public int getComponentEnabledSetting(ComponentName c) {
        if (c == null) return COMPONENT_ENABLED_STATE_DEFAULT;
        synchronized (PackageManager.class) { String v = states().getProperty(c.flattenToString()); return v == null ? COMPONENT_ENABLED_STATE_DEFAULT : Integer.parseInt(v); }
    }
    public void setApplicationEnabledSetting(String pkg, int state, int flags) {}
    public int getApplicationEnabledSetting(String pkg) { return COMPONENT_ENABLED_STATE_DEFAULT; }
    public boolean isSafeMode() { return false; }
    public boolean isInstantApp() { return false; }
    public boolean isInstantApp(String pkg) { return false; }
    /* The core fake-grants permissions, and installing APKs is a file
       manager's core job (MT管理器): the answer is yes, as a phone with the
       install-unknown-apps grant gives. The install itself goes through
       PackageInstaller below and lands in the same Apps/ folders the host
       installs into. */
    public boolean canRequestPackageInstalls() { return true; }
    private static PackageInstaller sInstaller;
    /* no sessions, none to install: an app store (F-Droid) builds its install manager on it as it starts */
    public PackageInstaller getPackageInstaller() { synchronized (PackageManager.class) { if (sInstaller == null) sInstaller = new PackageInstaller(); return sInstaller; } }
    public android.content.pm.ModuleInfo getModuleInfo(String pkg, int flags) throws NameNotFoundException { throw new NameNotFoundException(pkg); }
    public List<SharedLibraryInfo> getSharedLibraries(int flags) { return new ArrayList<>(); }
    public boolean isPackageSuspended() { return false; }
    public CharSequence getUserBadgedLabel(CharSequence l, android.os.UserHandle u) { return l; }
    public android.graphics.drawable.Drawable getUserBadgedIcon(android.graphics.drawable.Drawable d, android.os.UserHandle u) { return d; }
    public android.content.res.XmlResourceParser getXml(String pkg, int res, ApplicationInfo a) { return husk.ContextImpl.app().getResources().getXml(res); }
    public android.content.pm.ChangedPackages getChangedPackages(int seq) { return null; }
    public void addPermissionHusk() {}
    public Bundle_ getSuspendedPackageAppExtrasHusk() { return null; }
    interface Bundle_ {}
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    private final java.util.HashMap<String, Object> huskFill = new java.util.HashMap<>();
    public static final java.lang.String ACTION_REQUEST_PERMISSIONS = "android.content.pm.action.REQUEST_PERMISSIONS";
    public static final java.lang.String ACTION_REQUEST_PERMISSIONS_FOR_OTHER = "android.content.pm.action.REQUEST_PERMISSIONS_FOR_OTHER";
    public static final java.lang.String ACTION_VERIFY_DEVELOPER = "android.content.pm.action.VERIFY_DEVELOPER";
    public static final boolean APPLY_DEFAULT_TO_DEVICE_PROTECTED_STORAGE = true;
    public static java.lang.String APP_DETAILS_ACTIVITY_CLASS_NAME;
    public static final boolean APP_ENUMERATION_ENABLED_BY_DEFAULT = true;
    public static final int APP_METADATA_SOURCE_APK = 1;
    public static final int APP_METADATA_SOURCE_INSTALLER = 2;
    public static final int APP_METADATA_SOURCE_SYSTEM_IMAGE = 3;
    public static final int APP_METADATA_SOURCE_UNKNOWN = 0;
    public static final int CERT_INPUT_RAW_X509 = 0;
    public static final int DELETE_ALL_USERS = 2;
    public static final int DELETE_ARCHIVE = 16;
    public static final int DELETE_CHATTY = -2147483648;
    public static final int DELETE_DONT_KILL_APP = 8;
    public static final int DELETE_FAILED_ABORTED = -5;
    public static final int DELETE_FAILED_APP_PINNED = -7;
    public static final int DELETE_FAILED_DEVICE_POLICY_MANAGER = -2;
    public static final int DELETE_FAILED_FOR_CHILD_PROFILE = -8;
    public static final int DELETE_FAILED_INTERNAL_ERROR = -1;
    public static final int DELETE_FAILED_OWNER_BLOCKED = -4;
    public static final int DELETE_FAILED_USED_SHARED_LIBRARY = -6;
    public static final int DELETE_FAILED_USER_RESTRICTED = -3;
    public static final int DELETE_KEEP_DATA = 1;
    public static final int DELETE_SUCCEEDED = 1;
    public static final int DELETE_SYSTEM_APP = 4;
    public static final boolean ENABLE_SHARED_UID_MIGRATION = true;
    public static final java.lang.String EXTRA_FAILURE_EXISTING_PACKAGE = "android.content.pm.extra.FAILURE_EXISTING_PACKAGE";
    public static final java.lang.String EXTRA_FAILURE_EXISTING_PERMISSION = "android.content.pm.extra.FAILURE_EXISTING_PERMISSION";
    public static final java.lang.String EXTRA_INTENT_FILTER_VERIFICATION_HOSTS = "android.content.pm.extra.INTENT_FILTER_VERIFICATION_HOSTS";
    public static final java.lang.String EXTRA_INTENT_FILTER_VERIFICATION_ID = "android.content.pm.extra.INTENT_FILTER_VERIFICATION_ID";
    public static final java.lang.String EXTRA_INTENT_FILTER_VERIFICATION_PACKAGE_NAME = "android.content.pm.extra.INTENT_FILTER_VERIFICATION_PACKAGE_NAME";
    public static final java.lang.String EXTRA_INTENT_FILTER_VERIFICATION_URI_SCHEME = "android.content.pm.extra.INTENT_FILTER_VERIFICATION_URI_SCHEME";
    public static final java.lang.String EXTRA_MOVE_ID = "android.content.pm.extra.MOVE_ID";
    public static final java.lang.String EXTRA_PACKAGE_MONITOR_CALLBACK_RESULT = "android.content.pm.extra.EXTRA_PACKAGE_MONITOR_CALLBACK_RESULT";
    public static final java.lang.String EXTRA_REQUEST_PERMISSIONS_DEVICE_ID = "android.content.pm.extra.REQUEST_PERMISSIONS_DEVICE_ID";
    public static final java.lang.String EXTRA_REQUEST_PERMISSIONS_LEGACY_ACCESS_PERMISSION_NAMES = "android.content.pm.extra.REQUEST_PERMISSIONS_LEGACY_ACCESS_PERMISSION_NAMES";
    public static final java.lang.String EXTRA_REQUEST_PERMISSIONS_NAMES = "android.content.pm.extra.REQUEST_PERMISSIONS_NAMES";
    public static final java.lang.String EXTRA_REQUEST_PERMISSIONS_RESULTS = "android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS";
    public static final java.lang.String EXTRA_USER_ACTION_REQUIRED = "android.content.pm.extra.USER_ACTION_REQUIRED";
    public static final java.lang.String EXTRA_VERIFICATION_INSTALLER_PACKAGE = "android.content.pm.extra.VERIFICATION_INSTALLER_PACKAGE";
    public static final java.lang.String EXTRA_VERIFICATION_INSTALLER_UID = "android.content.pm.extra.VERIFICATION_INSTALLER_UID";
    public static final java.lang.String EXTRA_VERIFICATION_INSTALL_FLAGS = "android.content.pm.extra.VERIFICATION_INSTALL_FLAGS";
    public static final java.lang.String EXTRA_VERIFICATION_LONG_VERSION_CODE = "android.content.pm.extra.VERIFICATION_LONG_VERSION_CODE";
    public static final java.lang.String EXTRA_VERIFICATION_PACKAGE_NAME = "android.content.pm.extra.VERIFICATION_PACKAGE_NAME";
    public static final java.lang.String EXTRA_VERIFICATION_RESULT = "android.content.pm.extra.VERIFICATION_RESULT";
    public static final java.lang.String EXTRA_VERIFICATION_ROOT_HASH = "android.content.pm.extra.VERIFICATION_ROOT_HASH";
    public static final java.lang.String EXTRA_VERIFICATION_URI = "android.content.pm.extra.VERIFICATION_URI";
    public static final java.lang.String EXTRA_VERIFICATION_VERSION_CODE = "android.content.pm.extra.VERIFICATION_VERSION_CODE";
    public static final java.lang.String FEATURE_ADOPTABLE_STORAGE = "android.software.adoptable_storage";
    public static final java.lang.String FEATURE_APP_COMPAT_OVERRIDES = "android.software.app_compat_overrides";
    public static final java.lang.String FEATURE_APP_ENUMERATION = "android.software.app_enumeration";
    public static final java.lang.String FEATURE_ASSIST_GESTURE = "android.hardware.sensor.assist";
    public static final java.lang.String FEATURE_AUDIO_LOW_LATENCY = "android.hardware.audio.low_latency";
    public static final java.lang.String FEATURE_AUDIO_PRO = "android.hardware.audio.pro";
    public static final java.lang.String FEATURE_AUDIO_SPATIAL_HEADTRACKING_LOW_LATENCY = "android.hardware.audio.spatial.headtracking.low_latency";
    public static final java.lang.String FEATURE_AUTOFILL = "android.software.autofill";
    public static final java.lang.String FEATURE_BLUETOOTH_LE_CHANNEL_SOUNDING = "android.hardware.bluetooth_le.channel_sounding";
    public static final java.lang.String FEATURE_BROADCAST_RADIO = "android.hardware.broadcastradio";
    public static final java.lang.String FEATURE_CAMERA_AR = "android.hardware.camera.ar";
    public static final java.lang.String FEATURE_CAMERA_CAPABILITY_MANUAL_POST_PROCESSING = "android.hardware.camera.capability.manual_post_processing";
    public static final java.lang.String FEATURE_CAMERA_CAPABILITY_MANUAL_SENSOR = "android.hardware.camera.capability.manual_sensor";
    public static final java.lang.String FEATURE_CAMERA_CAPABILITY_RAW = "android.hardware.camera.capability.raw";
    public static final java.lang.String FEATURE_CAMERA_CONCURRENT = "android.hardware.camera.concurrent";
    public static final java.lang.String FEATURE_CAMERA_EXTERNAL = "android.hardware.camera.external";
    public static final java.lang.String FEATURE_CAMERA_LEVEL_FULL = "android.hardware.camera.level.full";
    public static final java.lang.String FEATURE_CANT_SAVE_STATE = "android.software.cant_save_state";
    public static final java.lang.String FEATURE_CAR_DISPLAY_COMPATIBILITY = "android.software.car.display_compatibility";
    public static final java.lang.String FEATURE_CAR_SPLITSCREEN_MULTITASKING = "android.software.car.splitscreen_multitasking";
    public static final java.lang.String FEATURE_CAR_TEMPLATES_HOST = "android.software.car.templates_host";
    public static final java.lang.String FEATURE_CAR_TEMPLATES_HOST_MEDIA = "android.software.car.templates_host.media";
    public static final java.lang.String FEATURE_COMMUNAL_MODE = "android.software.communal_mode";
    public static final java.lang.String FEATURE_COMPANION_DEVICE_SETUP = "android.software.companion_device_setup";
    public static final java.lang.String FEATURE_CONNECTION_SERVICE = "android.software.connectionservice";
    public static final java.lang.String FEATURE_CONSUMER_IR = "android.hardware.consumerir";
    public static final java.lang.String FEATURE_CONTEXTUAL_SEARCH_HELPER = "android.software.contextualsearch";
    public static final java.lang.String FEATURE_CONTEXT_HUB = "android.hardware.context_hub";
    public static final java.lang.String FEATURE_CONTROLS = "android.software.controls";
    public static final java.lang.String FEATURE_CREDENTIALS = "android.software.credentials";
    public static final java.lang.String FEATURE_CTS = "android.software.cts";
    public static final java.lang.String FEATURE_DEVICE_ID_ATTESTATION = "android.software.device_id_attestation";
    public static final java.lang.String FEATURE_DEVICE_LOCK = "android.software.device_lock";
    public static final java.lang.String FEATURE_DEVICE_UNIQUE_ATTESTATION = "android.hardware.device_unique_attestation";
    public static final java.lang.String FEATURE_DREAM_OVERLAY = "android.software.dream_overlay";
    public static final java.lang.String FEATURE_EROFS = "android.software.erofs";
    public static final java.lang.String FEATURE_EROFS_LEGACY = "android.software.erofs_legacy";
    public static final java.lang.String FEATURE_ETHERNET = "android.hardware.ethernet";
    public static final java.lang.String FEATURE_EXPANDED_PICTURE_IN_PICTURE = "android.software.expanded_picture_in_picture";
    public static final java.lang.String FEATURE_FACE = "android.hardware.biometrics.face";
    public static final java.lang.String FEATURE_FAKETOUCH_MULTITOUCH_DISTINCT = "android.hardware.faketouch.multitouch.distinct";
    public static final java.lang.String FEATURE_FAKETOUCH_MULTITOUCH_JAZZHAND = "android.hardware.faketouch.multitouch.jazzhand";
    public static final java.lang.String FEATURE_FELICA = "android.hardware.felica";
    public static final java.lang.String FEATURE_FILE_BASED_ENCRYPTION = "android.software.file_based_encryption";
    public static final java.lang.String FEATURE_GAME_SERVICE = "android.software.game_service";
    public static final java.lang.String FEATURE_HDMI_CEC = "android.hardware.hdmi.cec";
    public static final java.lang.String FEATURE_HIFI_SENSORS = "android.hardware.sensor.hifi_sensors";
    public static final java.lang.String FEATURE_IDENTITY_CREDENTIAL_HARDWARE = "android.hardware.identity_credential";
    public static final java.lang.String FEATURE_IDENTITY_CREDENTIAL_HARDWARE_DIRECT_ACCESS = "android.hardware.identity_credential_direct_access";
    public static final java.lang.String FEATURE_INCREMENTAL_DELIVERY = "android.software.incremental_delivery";
    public static final java.lang.String FEATURE_IPSEC_TUNNELS = "android.software.ipsec_tunnels";
    public static final java.lang.String FEATURE_IPSEC_TUNNEL_MIGRATION = "android.software.ipsec_tunnel_migration";
    public static final java.lang.String FEATURE_IRIS = "android.hardware.biometrics.iris";
    public static final java.lang.String FEATURE_KEYSTORE_APP_ATTEST_KEY = "android.hardware.keystore.app_attest_key";
    public static final java.lang.String FEATURE_KEYSTORE_LIMITED_USE_KEY = "android.hardware.keystore.limited_use_key";
    public static final java.lang.String FEATURE_KEYSTORE_SINGLE_USE_KEY = "android.hardware.keystore.single_use_key";
    public static final java.lang.String FEATURE_LEANBACK_ONLY = "android.software.leanback_only";
    public static final java.lang.String FEATURE_LIVE_TV = "android.software.live_tv";
    public static final java.lang.String FEATURE_LOCATION_NETWORK = "android.hardware.location.network";
    public static final java.lang.String FEATURE_LOWPAN = "android.hardware.lowpan";
    public static final java.lang.String FEATURE_MANAGED_PROFILES = "android.software.managed_users";
    public static final java.lang.String FEATURE_MIDI = "android.software.midi";
    public static final java.lang.String FEATURE_NFC_ANY = "android.hardware.nfc.any";
    public static final java.lang.String FEATURE_NFC_BEAM = "android.sofware.nfc.beam";
    public static final java.lang.String FEATURE_NFC_CHARGING = "android.hardware.nfc.charging";
    public static final java.lang.String FEATURE_NFC_HCE = "android.hardware.nfc.hce";
    public static final java.lang.String FEATURE_NFC_HOST_CARD_EMULATION = "android.hardware.nfc.hce";
    public static final java.lang.String FEATURE_NFC_HOST_CARD_EMULATION_NFCF = "android.hardware.nfc.hcef";
    public static final java.lang.String FEATURE_NFC_OFF_HOST_CARD_EMULATION_ESE = "android.hardware.nfc.ese";
    public static final java.lang.String FEATURE_NFC_OFF_HOST_CARD_EMULATION_UICC = "android.hardware.nfc.uicc";
    public static final java.lang.String FEATURE_OPENGLES_DEQP_LEVEL = "android.software.opengles.deqp.level";
    public static final java.lang.String FEATURE_RAM_LOW = "android.hardware.ram.low";
    public static final java.lang.String FEATURE_RAM_NORMAL = "android.hardware.ram.normal";
    public static final java.lang.String FEATURE_REBOOT_ESCROW = "android.hardware.reboot_escrow";
    public static final java.lang.String FEATURE_ROTARY_ENCODER_LOW_RES = "android.hardware.rotaryencoder.lowres";
    public static final java.lang.String FEATURE_SDK_SANDBOX_WORK_PROFILE_INSTALL = "android.software.sdksandbox.sdk_install_work_profile";
    public static final java.lang.String FEATURE_SECURELY_REMOVES_USERS = "android.software.securely_removes_users";
    public static final java.lang.String FEATURE_SECURITY_MODEL_COMPATIBLE = "android.hardware.security.model.compatible";
    public static final java.lang.String FEATURE_SENSOR_ACCELEROMETER_LIMITED_AXES = "android.hardware.sensor.accelerometer_limited_axes";
    public static final java.lang.String FEATURE_SENSOR_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED = "android.hardware.sensor.accelerometer_limited_axes_uncalibrated";
    public static final java.lang.String FEATURE_SENSOR_AMBIENT_TEMPERATURE = "android.hardware.sensor.ambient_temperature";
    public static final java.lang.String FEATURE_SENSOR_BAROMETER = "android.hardware.sensor.barometer";
    public static final java.lang.String FEATURE_SENSOR_DYNAMIC_HEAD_TRACKER = "android.hardware.sensor.dynamic.head_tracker";
    public static final java.lang.String FEATURE_SENSOR_GYROSCOPE_LIMITED_AXES = "android.hardware.sensor.gyroscope_limited_axes";
    public static final java.lang.String FEATURE_SENSOR_GYROSCOPE_LIMITED_AXES_UNCALIBRATED = "android.hardware.sensor.gyroscope_limited_axes_uncalibrated";
    public static final java.lang.String FEATURE_SENSOR_HEADING = "android.hardware.sensor.heading";
    public static final java.lang.String FEATURE_SENSOR_HEART_RATE = "android.hardware.sensor.heartrate";
    public static final java.lang.String FEATURE_SENSOR_HEART_RATE_ECG = "android.hardware.sensor.heartrate.ecg";
    public static final java.lang.String FEATURE_SENSOR_HINGE_ANGLE = "android.hardware.sensor.hinge_angle";
    public static final java.lang.String FEATURE_SENSOR_LIGHT = "android.hardware.sensor.light";
    public static final java.lang.String FEATURE_SENSOR_PROXIMITY = "android.hardware.sensor.proximity";
    public static final java.lang.String FEATURE_SENSOR_RELATIVE_HUMIDITY = "android.hardware.sensor.relative_humidity";
    public static final java.lang.String FEATURE_SENSOR_STEP_COUNTER = "android.hardware.sensor.stepcounter";
    public static final java.lang.String FEATURE_SENSOR_STEP_DETECTOR = "android.hardware.sensor.stepdetector";
    public static final java.lang.String FEATURE_SE_OMAPI_ESE = "android.hardware.se.omapi.ese";
    public static final java.lang.String FEATURE_SE_OMAPI_SD = "android.hardware.se.omapi.sd";
    public static final java.lang.String FEATURE_SE_OMAPI_UICC = "android.hardware.se.omapi.uicc";
    public static final java.lang.String FEATURE_SIP = "android.software.sip";
    public static final java.lang.String FEATURE_SIP_VOIP = "android.software.sip.voip";
    public static final java.lang.String FEATURE_SLICES_DISABLED = "android.software.slices_disabled";
    public static final java.lang.String FEATURE_TELECOM = "android.software.telecom";
    public static final java.lang.String FEATURE_TELEPHONY_CALLING = "android.hardware.telephony.calling";
    public static final java.lang.String FEATURE_TELEPHONY_CARRIERLOCK = "android.hardware.telephony.carrierlock";
    public static final java.lang.String FEATURE_TELEPHONY_CDMA = "android.hardware.telephony.cdma";
    public static final java.lang.String FEATURE_TELEPHONY_DATA = "android.hardware.telephony.data";
    public static final java.lang.String FEATURE_TELEPHONY_EUICC = "android.hardware.telephony.euicc";
    public static final java.lang.String FEATURE_TELEPHONY_EUICC_MEP = "android.hardware.telephony.euicc.mep";
    public static final java.lang.String FEATURE_TELEPHONY_GSM = "android.hardware.telephony.gsm";
    public static final java.lang.String FEATURE_TELEPHONY_IMS = "android.hardware.telephony.ims";
    public static final java.lang.String FEATURE_TELEPHONY_IMS_SINGLE_REGISTRATION = "android.hardware.telephony.ims.singlereg";
    public static final java.lang.String FEATURE_TELEPHONY_MBMS = "android.hardware.telephony.mbms";
    public static final java.lang.String FEATURE_TELEPHONY_MESSAGING = "android.hardware.telephony.messaging";
    public static final java.lang.String FEATURE_TELEPHONY_RADIO_ACCESS = "android.hardware.telephony.radio.access";
    public static final java.lang.String FEATURE_TELEPHONY_SATELLITE = "android.hardware.telephony.satellite";
    public static final java.lang.String FEATURE_TELEPHONY_SUBSCRIPTION = "android.hardware.telephony.subscription";
    public static final java.lang.String FEATURE_THREAD_NETWORK = "android.hardware.thread_network";
    public static final java.lang.String FEATURE_TUNER = "android.hardware.tv.tuner";
    public static final java.lang.String FEATURE_USB_ACCESSORY = "android.hardware.usb.accessory";
    public static final java.lang.String FEATURE_UWB = "android.hardware.uwb";
    public static final java.lang.String FEATURE_VERIFIED_BOOT = "android.software.verified_boot";
    public static final java.lang.String FEATURE_VIRTUALIZATION_FRAMEWORK = "android.software.virtualization_framework";
    public static final java.lang.String FEATURE_VOICE_RECOGNIZERS = "android.software.voice_recognizers";
    public static final java.lang.String FEATURE_VR_HEADTRACKING = "android.hardware.vr.headtracking";
    public static final java.lang.String FEATURE_VR_MODE = "android.software.vr.mode";
    public static final java.lang.String FEATURE_VR_MODE_HIGH_PERFORMANCE = "android.hardware.vr.high_performance";
    public static final java.lang.String FEATURE_VULKAN_DEQP_LEVEL = "android.software.vulkan.deqp.level";
    public static final java.lang.String FEATURE_VULKAN_HARDWARE_COMPUTE = "android.hardware.vulkan.compute";
    public static final java.lang.String FEATURE_WALLET_LOCATION_BASED_SUGGESTIONS = "android.software.wallet_location_based_suggestions";
    public static final java.lang.String FEATURE_WIFI_AWARE = "android.hardware.wifi.aware";
    public static final java.lang.String FEATURE_WIFI_DIRECT = "android.hardware.wifi.direct";
    public static final java.lang.String FEATURE_WIFI_PASSPOINT = "android.hardware.wifi.passpoint";
    public static final java.lang.String FEATURE_WIFI_RTT = "android.hardware.wifi.rtt";
    public static final java.lang.String FEATURE_WINDOW_MAGNIFICATION = "android.software.window_magnification";
    public static final java.lang.String FEATURE_XR_API_OPENXR = "android.software.xr.api.openxr";
    public static final java.lang.String FEATURE_XR_API_SPATIAL = "android.software.xr.api.spatial";
    public static final java.lang.String FEATURE_XR_INPUT_CONTROLLER = "android.hardware.xr.input.controller";
    public static final java.lang.String FEATURE_XR_INPUT_EYE_TRACKING = "android.hardware.xr.input.eye_tracking";
    public static final java.lang.String FEATURE_XR_INPUT_HAND_TRACKING = "android.hardware.xr.input.hand_tracking";
    public static final java.lang.String FEATURE_XR_PERIPHERAL = "android.hardware.type.xr_peripheral";
    public static final long FILTER_APPLICATION_QUERY = 135549675L;
    public static final int FLAGS_PERMISSION_RESERVED_PERMISSION_CONTROLLER = -268435456;
    public static final int FLAGS_PERMISSION_RESTRICTION_ANY_EXEMPT = 14336;
    public static final int FLAG_PERMISSION_APPLY_RESTRICTION = 16384;
    public static final int FLAG_PERMISSION_AUTO_REVOKED = 131072;
    public static final int FLAG_PERMISSION_GRANTED_BY_DEFAULT = 32;
    public static final int FLAG_PERMISSION_GRANTED_BY_ROLE = 32768;
    public static final int FLAG_PERMISSION_ONE_TIME = 65536;
    public static final int FLAG_PERMISSION_POLICY_FIXED = 4;
    public static final int FLAG_PERMISSION_RESTRICTION_INSTALLER_EXEMPT = 2048;
    public static final int FLAG_PERMISSION_RESTRICTION_SYSTEM_EXEMPT = 4096;
    public static final int FLAG_PERMISSION_RESTRICTION_UPGRADE_EXEMPT = 8192;
    public static final int FLAG_PERMISSION_REVIEW_REQUIRED = 64;
    public static final int FLAG_PERMISSION_REVOKED_COMPAT = 8;
    public static final int FLAG_PERMISSION_REVOKE_ON_UPGRADE = 8;
    public static final int FLAG_PERMISSION_REVOKE_WHEN_REQUESTED = 128;
    public static final int FLAG_PERMISSION_SELECTED_LOCATION_ACCURACY = 524288;
    public static final int FLAG_PERMISSION_SYSTEM_FIXED = 16;
    public static final int FLAG_PERMISSION_USER_FIXED = 2;
    public static final int FLAG_PERMISSION_USER_SENSITIVE_WHEN_DENIED = 512;
    public static final int FLAG_PERMISSION_USER_SENSITIVE_WHEN_GRANTED = 256;
    public static final int FLAG_PERMISSION_USER_SET = 1;
    public static final int FLAG_PERMISSION_WHITELIST_INSTALLER = 2;
    public static final int FLAG_PERMISSION_WHITELIST_SYSTEM = 1;
    public static final int FLAG_PERMISSION_WHITELIST_UPGRADE = 4;
    public static final int FLAG_SUSPEND_QUARANTINED = 1;
    public static final int GET_ATTRIBUTIONS = -2147483648;
    public static final long GET_ATTRIBUTIONS_LONG = 2147483648L;
    public static final int GET_DISABLED_UNTIL_USED_COMPONENTS = 32768;
    public static final int INSTALL_ACTIVATION_FAILED = -128;
    public static final int INSTALL_ALLOCATE_AGGRESSIVE = 32768;
    public static final int INSTALL_ALLOW_DOWNGRADE = 1048576;
    public static final int INSTALL_ALLOW_TEST = 4;
    public static final int INSTALL_ALL_USERS = 64;
    public static final int INSTALL_ALL_WHITELIST_RESTRICTED_PERMISSIONS = 4194304;
    public static final int INSTALL_APEX = 131072;
    public static final int INSTALL_ARCHIVED = 134217728;
    public static final int INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK = 16777216;
    public static final int INSTALL_DEVELOPMENT_FORCE_NON_STAGED_APEX_UPDATE = 1;
    public static final int INSTALL_DISABLE_ALLOWED_APEX_UPDATE_CHECK = 8388608;
    public static final int INSTALL_DISABLE_VERIFICATION = 524288;
    public static final int INSTALL_DONT_KILL_APP = 4096;
    public static final int INSTALL_ENABLE_ROLLBACK = 262144;
    public static final int INSTALL_FAILED_ABORTED = -115;
    public static final int INSTALL_FAILED_ALREADY_EXISTS = -1;
    public static final int INSTALL_FAILED_BAD_DEX_METADATA = -117;
    public static final int INSTALL_FAILED_BAD_PERMISSION_GROUP = -127;
    public static final int INSTALL_FAILED_BAD_SIGNATURE = -118;
    public static final int INSTALL_FAILED_CONFLICTING_PROVIDER = -13;
    public static final int INSTALL_FAILED_CONTAINER_ERROR = -18;
    public static final int INSTALL_FAILED_CPU_ABI_INCOMPATIBLE = -16;
    public static final int INSTALL_FAILED_DEPRECATED_SDK_VERSION = -29;
    public static final int INSTALL_FAILED_DEXOPT = -11;
    public static final int INSTALL_FAILED_DUPLICATE_PACKAGE = -5;
    public static final int INSTALL_FAILED_DUPLICATE_PERMISSION = -112;
    public static final int INSTALL_FAILED_DUPLICATE_PERMISSION_GROUP = -126;
    public static final int INSTALL_FAILED_INSUFFICIENT_STORAGE = -4;
    public static final int INSTALL_FAILED_INTERNAL_ERROR = -110;
    public static final int INSTALL_FAILED_INVALID_APK = -2;
    public static final int INSTALL_FAILED_INVALID_INSTALL_LOCATION = -19;
    public static final int INSTALL_FAILED_INVALID_URI = -3;
    public static final int INSTALL_FAILED_MEDIA_UNAVAILABLE = -20;
    public static final int INSTALL_FAILED_MISSING_FEATURE = -17;
    public static final int INSTALL_FAILED_MISSING_SHARED_LIBRARY = -9;
    public static final int INSTALL_FAILED_MISSING_SPLIT = -28;
    public static final int INSTALL_FAILED_MULTIPACKAGE_INCONSISTENCY = -120;
    public static final int INSTALL_FAILED_MULTI_ARCH_NOT_MATCH_ALL_NATIVE_ABIS = -131;
    public static final int INSTALL_FAILED_NEWER_SDK = -14;
    public static final int INSTALL_FAILED_NO_MATCHING_ABIS = -113;
    public static final int INSTALL_FAILED_NO_SHARED_USER = -6;
    public static final int INSTALL_FAILED_OLDER_SDK = -12;
    public static final int INSTALL_FAILED_OTHER_STAGED_SESSION_IN_PROGRESS = -119;
    public static final int INSTALL_FAILED_PACKAGE_CHANGED = -23;
    public static final int INSTALL_FAILED_PERMISSION_MODEL_DOWNGRADE = -26;
    public static final int INSTALL_FAILED_PRE_APPROVAL_NOT_AVAILABLE = -129;
    public static final int INSTALL_FAILED_PROCESS_NOT_DEFINED = -122;
    public static final int INSTALL_FAILED_REPLACE_COULDNT_DELETE = -10;
    public static final int INSTALL_FAILED_SANDBOX_VERSION_DOWNGRADE = -27;
    public static final int INSTALL_FAILED_SESSION_INVALID = -116;
    public static final int INSTALL_FAILED_SHARED_LIBRARY_BAD_CERTIFICATE_DIGEST = -130;
    public static final int INSTALL_FAILED_SHARED_USER_INCOMPATIBLE = -8;
    public static final int INSTALL_FAILED_TEST_ONLY = -15;
    public static final int INSTALL_FAILED_UID_CHANGED = -24;
    public static final int INSTALL_FAILED_UPDATE_INCOMPATIBLE = -7;
    public static final int INSTALL_FAILED_USER_RESTRICTED = -111;
    public static final int INSTALL_FAILED_VERIFICATION_FAILURE = -22;
    public static final int INSTALL_FAILED_VERIFICATION_TIMEOUT = -21;
    public static final int INSTALL_FAILED_VERSION_DOWNGRADE = -25;
    public static final int INSTALL_FAILED_WRONG_INSTALLED_VERSION = -121;
    public static final int INSTALL_FORCE_PERMISSION_PROMPT = 1024;
    public static final int INSTALL_FORCE_VOLUME_UUID = 512;
    public static final int INSTALL_FROM_ADB = 32;
    public static final int INSTALL_FROM_MANAGED_USER_OR_PROFILE = 67108864;
    public static final int INSTALL_FULL_APP = 16384;
    public static final int INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS = 256;
    public static final int INSTALL_IGNORE_DEXOPT_PROFILE = 268435456;
    public static final int INSTALL_INSTANT_APP = 2048;
    public static final int INSTALL_INTERNAL = 16;
    public static final int INSTALL_PARSE_FAILED_BAD_MANIFEST = -101;
    public static final int INSTALL_PARSE_FAILED_BAD_PACKAGE_NAME = -106;
    public static final int INSTALL_PARSE_FAILED_BAD_SHARED_USER_ID = -107;
    public static final int INSTALL_PARSE_FAILED_CERTIFICATE_ENCODING = -105;
    public static final int INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES = -104;
    public static final int INSTALL_PARSE_FAILED_MANIFEST_EMPTY = -109;
    public static final int INSTALL_PARSE_FAILED_MANIFEST_MALFORMED = -108;
    public static final int INSTALL_PARSE_FAILED_NOT_APK = -100;
    public static final int INSTALL_PARSE_FAILED_NO_CERTIFICATES = -103;
    public static final int INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED = -124;
    public static final int INSTALL_PARSE_FAILED_SKIPPED = -125;
    public static final int INSTALL_PARSE_FAILED_UNEXPECTED_EXCEPTION = -102;
    public static final int INSTALL_REASON_DEVICE_RESTORE = 2;
    public static final int INSTALL_REASON_DEVICE_SETUP = 3;
    public static final int INSTALL_REASON_POLICY = 1;
    public static final int INSTALL_REASON_ROLLBACK = 5;
    public static final int INSTALL_REASON_USER = 4;
    public static final int INSTALL_REPLACE_EXISTING = 2;
    public static final int INSTALL_REQUEST_DOWNGRADE = 128;
    public static final int INSTALL_REQUEST_UPDATE_OWNERSHIP = 33554432;
    public static final int INSTALL_SCENARIO_BULK = 2;
    public static final int INSTALL_SCENARIO_BULK_SECONDARY = 3;
    public static final int INSTALL_SCENARIO_DEFAULT = 0;
    public static final int INSTALL_SCENARIO_FAST = 1;
    public static final int INSTALL_STAGED = 2097152;
    public static final int INSTALL_SUCCEEDED = 1;
    public static final int INSTALL_UNARCHIVE = 1073741824;
    public static final int INSTALL_UNARCHIVE_DRAFT = 536870912;
    public static final int INSTALL_UNKNOWN = 0;
    public static final int INSTALL_VIRTUAL_PRELOAD = 65536;
    public static final int INTENT_FILTER_DOMAIN_VERIFICATION_STATUS_ALWAYS = 2;
    public static final int INTENT_FILTER_DOMAIN_VERIFICATION_STATUS_ALWAYS_ASK = 4;
    public static final int INTENT_FILTER_DOMAIN_VERIFICATION_STATUS_ASK = 1;
    public static final int INTENT_FILTER_DOMAIN_VERIFICATION_STATUS_NEVER = 3;
    public static final int INTENT_FILTER_DOMAIN_VERIFICATION_STATUS_UNDEFINED = 0;
    public static final int INTENT_FILTER_VERIFICATION_FAILURE = -1;
    public static final int INTENT_FILTER_VERIFICATION_SUCCESS = 1;
    public static final int MASK_PERMISSION_FLAGS = 255;
    public static final int MASK_PERMISSION_FLAGS_ALL = 261119;
    public static final int MATCH_ANY_USER = 4194304;
    public static final long MATCH_ARCHIVED_PACKAGES = 4294967296L;
    public static final int MATCH_CLONE_PROFILE = 536870912;
    public static final long MATCH_CLONE_PROFILE_LONG = 17179869184L;
    public static final int MATCH_DEBUG_TRIAGED_MISSING = 268435456;
    public static final int MATCH_EXPLICITLY_VISIBLE_ONLY = 33554432;
    public static final int MATCH_FACTORY_ONLY = 2097152;
    public static final int MATCH_HIDDEN_UNTIL_INSTALLED_COMPONENTS = 536870912;
    public static final int MATCH_INSTANT = 8388608;
    public static final int MATCH_KNOWN_PACKAGES = 4202496;
    public static final long MATCH_QUARANTINED_COMPONENTS = 8589934592L;
    public static final int MATCH_STATIC_SHARED_AND_SDK_LIBRARIES = 67108864;
    public static final int MATCH_VISIBLE_TO_INSTANT_APP_ONLY = 16777216;
    public static final long MAXIMUM_VERIFICATION_TIMEOUT = 3600000L;
    public static final int MODULE_APEX_NAME = 1;
    public static final int MOVE_EXTERNAL_MEDIA = 2;
    public static final int MOVE_FAILED_3RD_PARTY_NOT_ALLOWED_ON_INTERNAL = -9;
    public static final int MOVE_FAILED_DEVICE_ADMIN = -8;
    public static final int MOVE_FAILED_DOESNT_EXIST = -2;
    public static final int MOVE_FAILED_INSUFFICIENT_STORAGE = -1;
    public static final int MOVE_FAILED_INTERNAL_ERROR = -6;
    public static final int MOVE_FAILED_INVALID_LOCATION = -5;
    public static final int MOVE_FAILED_LOCKED_USER = -10;
    public static final int MOVE_FAILED_OPERATION_PENDING = -7;
    public static final int MOVE_FAILED_SYSTEM_PACKAGE = -3;
    public static final int MOVE_INTERNAL = 1;
    public static final int MOVE_SUCCEEDED = -100;
    public static final int NOTIFY_PACKAGE_USE_ACTIVITY = 0;
    public static final int NOTIFY_PACKAGE_USE_BACKUP = 5;
    public static final int NOTIFY_PACKAGE_USE_BROADCAST_RECEIVER = 3;
    public static final int NOTIFY_PACKAGE_USE_CONTENT_PROVIDER = 4;
    public static final int NOTIFY_PACKAGE_USE_CROSS_PACKAGE = 6;
    public static final int NOTIFY_PACKAGE_USE_FOREGROUND_SERVICE = 2;
    public static final int NOTIFY_PACKAGE_USE_INSTRUMENTATION = 7;
    public static final int NOTIFY_PACKAGE_USE_REASONS_COUNT = 8;
    public static final int NOTIFY_PACKAGE_USE_SERVICE = 1;
    public static final int NO_NATIVE_LIBRARIES = -114;
    public static final int ONLY_IF_NO_MATCH_FOUND = 4;
    public static final java.lang.String PROPERTY_ALLOW_ADB_BACKUP = "android.backup.ALLOW_ADB_BACKUP";
    public static final java.lang.String PROPERTY_ANDROID_SAFETY_LABEL = "android.content.PROPERTY_ANDROID_SAFETY_LABEL";
    public static final java.lang.String PROPERTY_COMPAT_OVERRIDE_LANDSCAPE_TO_PORTRAIT = "android.camera.PROPERTY_COMPAT_OVERRIDE_LANDSCAPE_TO_PORTRAIT";
    public static final java.lang.String PROPERTY_LEGACY_UPDATE_OWNERSHIP_DENYLIST = "android.app.PROPERTY_LEGACY_UPDATE_OWNERSHIP_DENYLIST";
    public static final java.lang.String PROPERTY_MEDIA_CAPABILITIES = "android.media.PROPERTY_MEDIA_CAPABILITIES";
    public static final java.lang.String PROPERTY_NO_APP_DATA_STORAGE = "android.internal.PROPERTY_NO_APP_DATA_STORAGE";
    public static final java.lang.String PROPERTY_SELF_CERTIFIED_NETWORK_CAPABILITIES = "android.net.PROPERTY_SELF_CERTIFIED_NETWORK_CAPABILITIES";
    public static final java.lang.String PROPERTY_SPECIAL_USE_FGS_SUBTYPE = "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE";
    public static final java.lang.String PROPERTY_USE_RESTRICTED_BACKUP_MODE = "android.app.backup.PROPERTY_USE_RESTRICTED_BACKUP_MODE";
    public static final int RESTRICTION_HIDE_FROM_SUGGESTIONS = 1;
    public static final int RESTRICTION_HIDE_NOTIFICATIONS = 2;
    public static final int RESTRICTION_NONE = 0;
    public static final int ROLLBACK_DATA_POLICY_RESTORE = 0;
    public static final int ROLLBACK_DATA_POLICY_RETAIN = 2;
    public static final int ROLLBACK_DATA_POLICY_WIPE = 1;
    public static final int ROLLBACK_USER_IMPACT_HIGH = 1;
    public static final int ROLLBACK_USER_IMPACT_LOW = 0;
    public static final int ROLLBACK_USER_IMPACT_ONLY_MANUAL = 2;
    public static final int SDK_FEATURE_COUNT = 188;
    public static final int SIGNATURE_FIRST_NOT_SIGNED = -1;
    public static final int SIGNATURE_NEITHER_SIGNED = 1;
    public static final int SIGNATURE_SECOND_NOT_SIGNED = -2;
    public static final int SKIP_CURRENT_PROFILE = 2;
    public static final int SYSTEM_APP_STATE_HIDDEN_UNTIL_INSTALLED_HIDDEN = 0;
    public static final int SYSTEM_APP_STATE_HIDDEN_UNTIL_INSTALLED_VISIBLE = 1;
    public static final int SYSTEM_APP_STATE_INSTALLED = 2;
    public static final int SYSTEM_APP_STATE_UNINSTALLED = 3;
    public static final java.lang.String SYSTEM_SHARED_LIBRARY_SERVICES = "android.ext.services";
    public static final java.lang.String SYSTEM_SHARED_LIBRARY_SHARED = "android.ext.shared";
    public static java.util.List TRUST_ALL;
    public static java.util.List TRUST_NONE;
    public static final int TYPE_ACTIVITY = 1;
    public static final int TYPE_APPLICATION = 5;
    public static final int TYPE_PROVIDER = 4;
    public static final int TYPE_RECEIVER = 2;
    public static final int TYPE_SERVICE = 3;
    public static final int TYPE_UNKNOWN = 0;
    public static final int UNINSTALL_REASON_UNKNOWN = 0;
    public static final int UNINSTALL_REASON_USER_TYPE = 1;
    public static final int USER_MIN_ASPECT_RATIO_16_9 = 4;
    public static final int USER_MIN_ASPECT_RATIO_3_2 = 5;
    public static final int USER_MIN_ASPECT_RATIO_4_3 = 3;
    public static final int USER_MIN_ASPECT_RATIO_APP_DEFAULT = 7;
    public static final int USER_MIN_ASPECT_RATIO_DISPLAY_SIZE = 2;
    public static final int USER_MIN_ASPECT_RATIO_FULLSCREEN = 6;
    public static final int USER_MIN_ASPECT_RATIO_SPLIT_SCREEN = 1;
    public static final int USER_MIN_ASPECT_RATIO_UNSET = 0;
    public static final int VERIFICATION_ALLOW_WITHOUT_SUFFICIENT = 2;
    public static final int VERIFICATION_REJECT = -1;
    public static final int VERSION_CODE_HIGHEST = -1;
    public static void corkPackageInfoCache() {}
    public static int deleteStatusToPublicStatus(int p0) { return 0; }
    public static java.lang.String deleteStatusToString(int p0) { return null; }
    public static java.lang.String deleteStatusToString(int p0, java.lang.String p1) { return null; }
    public static void disableApplicationInfoCache() {}
    public static void disablePackageInfoCache() {}
    public static android.content.pm.ApplicationInfo getApplicationInfoAsUserCached(java.lang.String p0, long p1, int p2) { return null; }
    public static android.content.pm.PackageInfo getPackageInfoAsUserCached(java.lang.String p0, long p1, int p2) { return null; }
    public static android.content.pm.SigningInfo getVerifiedSigningInfo(java.lang.String p0, int p1) { return null; }
    public static int installStatusToPublicStatus(int p0) { return 0; }
    public static java.lang.String installStatusToString(int p0) { return null; }
    public static java.lang.String installStatusToString(int p0, java.lang.String p1) { return null; }
    public static void invalidatePackageInfoCache() {}
    public static boolean isMoveStatusFinished(int p0) { return false; }
    public static int maybeGetSdkFeatureIndex(java.lang.String p0) { return 0; }
    public static java.lang.String permissionFlagToString(int p0) { return null; }
    public static void uncorkPackageInfoCache() {}
    public void addCrossProfileIntentFilter(android.content.IntentFilter p0, int p1, int p2, int p3) {}
    public void addOnPermissionsChangeListener(android.content.pm.PackageManager.OnPermissionsChangedListener p0) {}
    public void addPackageToPreferred(java.lang.String p0) {}
    public boolean addPermission(android.content.pm.PermissionInfo p0) { return false; }
    public boolean addPermissionAsync(android.content.pm.PermissionInfo p0) { return false; }
    public void addPreferredActivity(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3) {}
    public void addPreferredActivityAsUser(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3, int p4) {}
    public void addUniquePreferredActivity(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3) {}
    public boolean addWhitelistedRestrictedPermission(java.lang.String p0, java.lang.String p1, int p2) { return false; }
    public boolean arePermissionsIndividuallyControlled() { return false; }
    public android.content.Intent buildRequestPermissionsIntent(java.lang.String[] p0) { return null; }
    public boolean canPackageQuery(java.lang.String p0, java.lang.String p1) { return false; }
    public boolean[] canPackageQuery(java.lang.String p0, java.lang.String[] p1) { return null; }
    public boolean canUserUninstall(java.lang.String p0, android.os.UserHandle p1) { return false; }
    public java.lang.String[] canonicalToCurrentPackageNames(java.lang.String[] p0) { return null; }
    public void clearCrossProfileIntentFilters(int p0) {}
    public void clearInstantAppCookie() {}
    public void clearPackagePreferredActivities(java.lang.String p0) {}
    public java.lang.String[] currentToCanonicalPackageNames(java.lang.String[] p0) { return null; }
    public void deletePackage(java.lang.String p0, android.content.pm.IPackageDeleteObserver p1, int p2) {}
    public void deletePackageAsUser(java.lang.String p0, android.content.pm.IPackageDeleteObserver p1, int p2, int p3) {}
    public void extendVerificationTimeout(int p0, int p1, long p2) {}
    public android.content.res.TypedArray extractPackageItemInfoAttributes(android.content.pm.PackageItemInfo p0, java.lang.String p1, java.lang.String p2, int[] p3) { return null; }
    public void flushPackageRestrictionsAsUser(int p0) {}
    public void freeStorage(long p0, android.content.IntentSender p1) {}
    public void freeStorage(java.lang.String p0, long p1, android.content.IntentSender p2) {}
    public android.graphics.drawable.Drawable getActivityBanner(android.content.ComponentName p0) { return null; }
    public android.graphics.drawable.Drawable getActivityBanner(android.content.Intent p0) { return null; }
    public android.graphics.drawable.Drawable getActivityIcon(android.content.Intent p0) { return null; }
    public android.graphics.drawable.Drawable getActivityLogo(android.content.ComponentName p0) { return null; }
    public android.graphics.drawable.Drawable getActivityLogo(android.content.Intent p0) { return null; }
    public java.util.List getAllIntentFilters(java.lang.String p0) { return new java.util.ArrayList(); }
    public java.util.List getAllPermissionGroups(int p0) { return new java.util.ArrayList(); }
    public android.os.PersistableBundle getAppMetadata(java.lang.String p0) { return null; }
    public int getAppMetadataSource(java.lang.String p0) { return 0; }
    public java.lang.String getAppPredictionServicePackageName() { return null; }
    public android.graphics.drawable.Drawable getApplicationBanner(android.content.pm.ApplicationInfo p0) { return null; }
    public android.graphics.drawable.Drawable getApplicationBanner(java.lang.String p0) { return null; }
    public boolean getApplicationHiddenSettingAsUser(java.lang.String p0, android.os.UserHandle p1) { return false; }
    public android.content.pm.ApplicationInfo getApplicationInfoAsUser(java.lang.String p0, int p1, int p2) { return null; }
    public android.content.pm.ApplicationInfo getApplicationInfoAsUser(java.lang.String p0, int p1, android.os.UserHandle p2) { try { return getApplicationInfo(p0, p1); } catch (NameNotFoundException e) { return null; } }
    public android.content.pm.ApplicationInfo getApplicationInfoAsUser(java.lang.String p0, android.content.pm.PackageManager.ApplicationInfoFlags p1, int p2) { try { return getApplicationInfo(p0, p1); } catch (NameNotFoundException e) { return null; } }
    public android.content.pm.ApplicationInfo getApplicationInfoAsUser(java.lang.String p0, android.content.pm.PackageManager.ApplicationInfoFlags p1, android.os.UserHandle p2) { try { return getApplicationInfo(p0, p1); } catch (NameNotFoundException e) { return null; } }
    public android.graphics.drawable.Drawable getApplicationLogo(java.lang.String p0) { return null; }
    public android.content.pm.ArchivedPackageInfo getArchivedPackage(java.lang.String p0) { return null; }
    public java.lang.String getAttentionServicePackageName() { return null; }
    public java.lang.CharSequence getBackgroundPermissionOptionLabel() { return null; }
    public android.content.Intent getCarLaunchIntentForPackage(java.lang.String p0) { return null; }
    public java.lang.String getContentCaptureServicePackageName() { return null; }
    public java.util.List getDeclaredSharedLibraries(java.lang.String p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List getDeclaredSharedLibraries(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return new java.util.ArrayList(); }
    public java.lang.String getDefaultBrowserPackageNameAsUser(int p0) { return null; }
    public java.lang.String getDefaultTextClassifierPackageName() { return null; }
    public void getGroupOfPlatformPermission(java.lang.String p0, java.util.concurrent.Executor p1, java.util.function.Consumer p2) {}
    public java.lang.CharSequence getHarmfulAppWarning(java.lang.String p0) { return null; }
    public android.os.IBinder getHoldLockToken() { return null; }
    public android.content.ComponentName getHomeActivities(java.util.List p0) { return null; }
    public java.lang.String getIncidentReportApproverPackageName() { return null; }
    public int getInstallReason(java.lang.String p0, android.os.UserHandle p1) { return 0; }
    public java.util.List getInstalledApplications(android.content.pm.PackageManager.ApplicationInfoFlags p0) { return getInstalledApplications(p0 == null ? 0 : (int) p0.getValue()); }
    public java.util.List getInstalledApplicationsAsUser(int p0, int p1) { return getInstalledApplications(p0); }
    public java.util.List getInstalledApplicationsAsUser(android.content.pm.PackageManager.ApplicationInfoFlags p0, int p1) { return getInstalledApplications(p0); }
    public java.util.List getInstalledModules(int p0) { return new java.util.ArrayList(); }
    public java.util.List getInstalledPackagesAsUser(int p0, int p1) { return getInstalledPackages(p0); }
    public java.util.List getInstalledPackagesAsUser(android.content.pm.PackageManager.PackageInfoFlags p0, int p1) { return getInstalledPackages(p0); }
    public java.lang.String getInstantAppAndroidId(java.lang.String p0, android.os.UserHandle p1) { return null; }
    public byte[] getInstantAppCookie() { return (byte[]) huskFill.get("InstantAppCookie"); }
    public int getInstantAppCookieMaxBytes() { return 0; }
    public int getInstantAppCookieMaxSize() { return 0; }
    public android.graphics.drawable.Drawable getInstantAppIcon(java.lang.String p0) { return null; }
    public android.content.ComponentName getInstantAppInstallerComponent() { return null; }
    public android.content.ComponentName getInstantAppResolverSettingsComponent() { return null; }
    public java.util.List getInstantApps() { return new java.util.ArrayList(); }
    public android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName p0, int p1) { return null; }
    public java.util.List getIntentFilterVerifications(java.lang.String p0) { return new java.util.ArrayList(); }
    public int getIntentVerificationStatusAsUser(java.lang.String p0, int p1) { return 0; }
    public android.content.Intent getLaunchIntentForPackage(java.lang.String p0, boolean p1) { return getLaunchIntentForPackage(p0); }
    public android.content.IntentSender getLaunchIntentSenderForPackage(java.lang.String p0) { return null; }
    public java.util.Set getMimeGroup(java.lang.String p0) { return new java.util.HashSet(); }
    public int getMoveStatus(int p0) { return 0; }
    public java.lang.String[] getNamesForUids(int[] p0) { return null; }
    public android.content.pm.PackageInfo getPackageArchiveInfo(java.lang.String p0, int p1) { return archivePackageInfo(p0, p1); }
    public android.content.pm.PackageInfo getPackageArchiveInfo(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return archivePackageInfo(p0, p1 == null ? 0 : (int) p1.getValue()); }
    public java.util.List getPackageCandidateVolumes(android.content.pm.ApplicationInfo p0) { return new java.util.ArrayList(); }
    public int[] getPackageGids(java.lang.String p0) { return null; }
    public int[] getPackageGids(java.lang.String p0, int p1) { return null; }
    public int[] getPackageGids(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return null; }
    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return null; }
    public android.content.pm.PackageInfo getPackageInfoAsUser(java.lang.String p0, int p1, int p2) { return null; }
    public android.content.pm.PackageInfo getPackageInfoAsUser(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1, int p2) { return null; }
    public int getPackageUid(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return 0; }
    public int getPackageUidAsUser(java.lang.String p0, int p1) { try { return getPackageUid(p0, 0); } catch (NameNotFoundException e) { return -1; } }
    public int getPackageUidAsUser(java.lang.String p0, int p1, int p2) { try { return getPackageUid(p0, p1); } catch (NameNotFoundException e) { return -1; } }
    public int getPackageUidAsUser(java.lang.String p0, android.content.pm.PackageManager.PackageInfoFlags p1, int p2) { try { return getPackageUid(p0, p1 == null ? 0 : (int) p1.getValue()); } catch (NameNotFoundException e) { return -1; } }
    public java.util.List getPackagesHoldingPermissions(java.lang.String[] p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List getPackagesHoldingPermissions(java.lang.String[] p0, android.content.pm.PackageManager.PackageInfoFlags p1) { return new java.util.ArrayList(); }
    public java.lang.String getPageSizeCompatWarningMessage(java.lang.String p0) { return null; }
    public java.lang.String getPermissionControllerPackageName() { return null; }
    public int getPermissionFlags(java.lang.String p0, java.lang.String p1, android.os.UserHandle p2) { return 0; }
    public android.content.pm.PermissionGroupInfo getPermissionGroupInfo(java.lang.String p0, int p1) { return null; }
    public void getPlatformPermissionsForGroup(java.lang.String p0, java.util.concurrent.Executor p1, java.util.function.Consumer p2) {}
    public int getPreferredActivities(java.util.List p0, java.util.List p1, java.lang.String p2) { return 0; }
    public java.util.List getPreferredPackages(int p0) { return new java.util.ArrayList(); }
    public java.util.List getPrimaryStorageCandidateVolumes() { return new java.util.ArrayList(); }
    public android.content.pm.PackageManager.Property getProperty(java.lang.String p0, android.content.ComponentName p1) { return null; }
    public android.content.pm.PackageManager.Property getProperty(java.lang.String p0, java.lang.String p1) { return null; }
    public android.content.pm.PackageManager.Property getPropertyAsUser(java.lang.String p0, java.lang.String p1, java.lang.String p2, int p3) { return null; }
    public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName p0, android.content.pm.PackageManager.ComponentInfoFlags p1) { return null; }
    public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName p0, android.content.pm.PackageManager.ComponentInfoFlags p1) { return null; }
    public android.content.res.Resources getResourcesForApplication(android.content.pm.ApplicationInfo p0, android.content.res.Configuration p1) { try { return resourcesWithConfig(getResourcesForApplication(p0), p1); } catch (NameNotFoundException e) { return null; } }
    public android.content.res.Resources getResourcesForApplicationAsUser(java.lang.String p0, int p1) { try { return getResourcesForApplication(p0); } catch (NameNotFoundException e) { return null; } }
    public java.lang.String getRotationResolverPackageName() { return null; }
    public java.lang.String getSdkSandboxPackageName() { return null; }
    public java.lang.String getServicesSystemSharedLibraryPackageName() { return null; }
    public java.lang.String getSetupWizardPackageName() { return null; }
    public java.util.List getSharedLibraries(android.content.pm.PackageManager.PackageInfoFlags p0) { return new java.util.ArrayList(); }
    public java.util.List getSharedLibrariesAsUser(int p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List getSharedLibrariesAsUser(android.content.pm.PackageManager.PackageInfoFlags p0, int p1) { return new java.util.ArrayList(); }
    public java.lang.String getSharedSystemSharedLibraryPackageName() { return null; }
    public android.os.Bundle getSuspendedPackageAppExtras() { return null; }
    public java.lang.String getSuspendingPackage(java.lang.String p0) { return null; }
    public boolean getSyntheticAppDetailsActivityEnabled(java.lang.String p0) { return false; }
    public java.lang.String getSystemCaptionsServicePackageName() { return null; }
    public java.lang.String getSystemTextClassifierPackageName() { return null; }
    public int getTargetSdkVersion(java.lang.String p0) { return 0; }
    public int getUidForSharedUser(java.lang.String p0) { return 0; }
    public java.lang.String[] getUnsuspendablePackages(java.lang.String[] p0) { return null; }
    public android.graphics.drawable.Drawable getUserBadgeForDensity(android.os.UserHandle p0, int p1) { return null; }
    public android.graphics.drawable.Drawable getUserBadgeForDensityNoBackground(android.os.UserHandle p0, int p1) { return null; }
    public android.graphics.drawable.Drawable getUserBadgedDrawableForDensity(android.graphics.drawable.Drawable p0, android.os.UserHandle p1, android.graphics.Rect p2, int p3) { return null; }
    public int getUserId() { return 0; }
    public java.lang.String getWellbeingPackageName() { return null; }
    public java.util.Set getWhitelistedRestrictedPermissions(java.lang.String p0, int p1) { return new java.util.HashSet(); }
    public void grantRuntimePermission(java.lang.String p0, java.lang.String p1, android.os.UserHandle p2) {}
    public boolean hasSigningCertificate(int p0, byte[] p1, int p2) { String[] pkgs = getPackagesForUid(p0); return pkgs != null && pkgs.length > 0 && hasSigningCertificate(pkgs[0], p1, p2); }
    public void holdLock(android.os.IBinder p0, int p1) {}
    public int installExistingPackage(java.lang.String p0) { return 0; }
    public int installExistingPackage(java.lang.String p0, int p1) { return 0; }
    public int installExistingPackageAsUser(java.lang.String p0, int p1) { return 0; }
    public boolean isAppArchivable(java.lang.String p0) { return false; }
    public boolean isAutoRevokeWhitelisted() { return (huskFill.get("AutoRevokeWhitelisted") instanceof Boolean ? (Boolean) huskFill.get("AutoRevokeWhitelisted") : false); }
    public boolean isAutoRevokeWhitelisted(java.lang.String p0) { return false; }
    public boolean isDefaultApplicationIcon(android.graphics.drawable.Drawable p0) { return false; }
    public boolean isDeviceUpgrading() { return false; }
    public boolean isPackageAvailable(java.lang.String p0) { return knownPackage(p0); }
    public boolean isPackageQuarantined(java.lang.String p0) { return false; }
    public boolean isPackageStateProtected(java.lang.String p0, int p1) { return false; }
    public boolean isPackageStopped(java.lang.String p0) { return false; }
    public boolean isPackageSuspended(java.lang.String p0) { return false; }
    public boolean isPackageSuspendedForUser(java.lang.String p0, int p1) { return false; }
    public boolean isPageSizeCompatEnabled(java.lang.String p0) { return false; }
    public boolean isUpgrade() { return false; }
    public boolean isWirelessConsentModeEnabled() { return false; }
    public android.graphics.drawable.Drawable loadItemIcon(android.content.pm.PackageItemInfo p0, android.content.pm.ApplicationInfo p1) { return null; }
    public android.graphics.drawable.Drawable loadUnbadgedItemIcon(android.content.pm.PackageItemInfo p0, android.content.pm.ApplicationInfo p1) { return null; }
    public void makeProviderVisible(int p0, java.lang.String p1) {}
    public void makeUidVisible(int p0, int p1) {}
    public java.lang.Object parseAndroidManifest(android.os.ParcelFileDescriptor p0, java.util.function.Function p1) { return null; }
    public java.lang.Object parseAndroidManifest(java.io.File p0, java.util.function.Function p1) { return null; }
    public java.util.List queryActivityProperty(java.lang.String p0) { return new java.util.ArrayList(); }
    public java.util.List queryApplicationProperty(java.lang.String p0) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceivers(android.content.Intent p0, int p1, int p2) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceivers(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceiversAsUser(android.content.Intent p0, int p1, int p2) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceiversAsUser(android.content.Intent p0, int p1, android.os.UserHandle p2) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceiversAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return new java.util.ArrayList(); }
    public java.util.List queryBroadcastReceiversAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, android.os.UserHandle p2) { return new java.util.ArrayList(); }
    public java.util.List queryContentProviders(java.lang.String p0, int p1, int p2, java.lang.String p3) { return new java.util.ArrayList(); }
    public java.util.List queryContentProviders(java.lang.String p0, int p1, android.content.pm.PackageManager.ComponentInfoFlags p2) { return new java.util.ArrayList(); }
    public java.util.List queryContentProviders(java.lang.String p0, int p1, android.content.pm.PackageManager.ComponentInfoFlags p2, java.lang.String p3) { return new java.util.ArrayList(); }
    public java.util.List queryInstrumentation(java.lang.String p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List queryIntentActivitiesAsUser(android.content.Intent p0, int p1, int p2) { return queryIntentActivities(p0, p1); }
    public java.util.List queryIntentActivitiesAsUser(android.content.Intent p0, int p1, android.os.UserHandle p2) { return queryIntentActivities(p0, p1); }
    public java.util.List queryIntentActivitiesAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return queryIntentActivities(p0, p1); }
    public java.util.List queryIntentActivitiesAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, android.os.UserHandle p2) { return queryIntentActivities(p0, p1); }
    public java.util.List queryIntentActivityOptions(android.content.ComponentName p0, java.util.List p1, android.content.Intent p2, android.content.pm.PackageManager.ResolveInfoFlags p3) { return new java.util.ArrayList(); }
    public java.util.List queryIntentActivityOptions(android.content.ComponentName p0, android.content.Intent[] p1, android.content.Intent p2, int p3) { return new java.util.ArrayList(); }
    public java.util.List queryIntentContentProviders(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1) { return new java.util.ArrayList(); }
    public java.util.List queryIntentContentProvidersAsUser(android.content.Intent p0, int p1, int p2) { return new java.util.ArrayList(); }
    public java.util.List queryIntentContentProvidersAsUser(android.content.Intent p0, int p1, android.os.UserHandle p2) { return new java.util.ArrayList(); }
    protected java.util.List queryIntentContentProvidersAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return new java.util.ArrayList(); }
    public java.util.List queryIntentContentProvidersAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, android.os.UserHandle p2) { return new java.util.ArrayList(); }
    public java.util.List queryIntentServices(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1) { return queryIntentServices(p0, p1 == null ? 0 : (int) p1.getValue()); }
    public java.util.List queryIntentServicesAsUser(android.content.Intent p0, int p1, int p2) { return queryIntentServices(p0, p1); }
    public java.util.List queryIntentServicesAsUser(android.content.Intent p0, int p1, android.os.UserHandle p2) { return queryIntentServices(p0, p1); }
    public java.util.List queryIntentServicesAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return queryIntentServices(p0, p1); }
    public java.util.List queryIntentServicesAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, android.os.UserHandle p2) { return queryIntentServices(p0, p1); }
    public java.util.List queryPermissionsByGroup(java.lang.String p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List queryProviderProperty(java.lang.String p0) { return new java.util.ArrayList(); }
    public java.util.List queryReceiverProperty(java.lang.String p0) { return new java.util.ArrayList(); }
    public java.util.List queryServiceProperty(java.lang.String p0) { return new java.util.ArrayList(); }
    public void registerDexModule(java.lang.String p0, android.content.pm.PackageManager.DexModuleRegisterCallback p1) {}
    public void registerMoveCallback(android.content.pm.PackageManager.MoveCallback p0, android.os.Handler p1) {}
    public void registerPackageMonitorCallback(android.os.IRemoteCallback p0, int p1) {}
    public void relinquishUpdateOwnership(java.lang.String p0) {}
    public boolean removeCrossProfileIntentFilter(android.content.IntentFilter p0, int p1, int p2, int p3) { return false; }
    public void removeOnPermissionsChangeListener(android.content.pm.PackageManager.OnPermissionsChangedListener p0) {}
    public void removePackageFromPreferred(java.lang.String p0) {}
    public void removePermission(java.lang.String p0) {}
    public boolean removeWhitelistedRestrictedPermission(java.lang.String p0, java.lang.String p1, int p2) { return false; }
    public void replacePreferredActivity(android.content.IntentFilter p0, int p1, java.util.List p2, android.content.ComponentName p3) {}
    public void replacePreferredActivity(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3) {}
    public void replacePreferredActivityAsUser(android.content.IntentFilter p0, int p1, android.content.ComponentName[] p2, android.content.ComponentName p3, int p4) {}
    public void requestChecksums(java.lang.String p0, boolean p1, int p2, java.util.List p3, android.content.pm.PackageManager.OnChecksumsReadyListener p4) {}
    public android.content.pm.ResolveInfo resolveActivityAsUser(android.content.Intent p0, int p1, int p2) { return resolveActivity(p0, p1); }
    public android.content.pm.ResolveInfo resolveActivityAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return resolveActivity(p0, p1 == null ? 0 : (int) p1.getValue()); }
    public android.content.pm.ResolveInfo resolveActivityAsUser(android.content.Intent p0, java.lang.String p1, int p2, int p3) { return resolveActivity(p0, p2); }
    public android.content.pm.ResolveInfo resolveActivityAsUser(android.content.Intent p0, java.lang.String p1, android.content.pm.PackageManager.ResolveInfoFlags p2, int p3) { return resolveActivity(p0, p2 == null ? 0 : (int) p2.getValue()); }
    public android.content.pm.ProviderInfo resolveContentProvider(java.lang.String p0, android.content.pm.PackageManager.ComponentInfoFlags p1) { return null; }
    public android.content.pm.ProviderInfo resolveContentProviderAsUser(java.lang.String p0, int p1, int p2) { return null; }
    public android.content.pm.ProviderInfo resolveContentProviderAsUser(java.lang.String p0, android.content.pm.PackageManager.ComponentInfoFlags p1, int p2) { return null; }
    public android.content.pm.ProviderInfo resolveContentProviderForUid(java.lang.String p0, android.content.pm.PackageManager.ComponentInfoFlags p1, int p2) { return null; }
    public android.content.pm.ResolveInfo resolveService(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1) { return null; }
    public android.content.pm.ResolveInfo resolveServiceAsUser(android.content.Intent p0, int p1, int p2) { return null; }
    public android.content.pm.ResolveInfo resolveServiceAsUser(android.content.Intent p0, android.content.pm.PackageManager.ResolveInfoFlags p1, int p2) { return null; }
    public void revokeRuntimePermission(java.lang.String p0, java.lang.String p1, android.os.UserHandle p2) {}
    public void revokeRuntimePermission(java.lang.String p0, java.lang.String p1, android.os.UserHandle p2, java.lang.String p3) {}
    public void sendDeviceCustomizationReadyBroadcast() {}
    public void setApplicationCategoryHint(java.lang.String p0, int p1) {}
    public boolean setApplicationHiddenSettingAsUser(java.lang.String p0, boolean p1, android.os.UserHandle p2) { return false; }
    public boolean setAutoRevokeWhitelisted(java.lang.String p0, boolean p1) { return false; }
    public boolean setDefaultBrowserPackageNameAsUser(java.lang.String p0, int p1) { return false; }
    public java.lang.String[] setDistractingPackageRestrictions(java.lang.String[] p0, int p1) { return null; }
    public void setHarmfulAppWarning(java.lang.String p0, java.lang.CharSequence p1) {}
    public void setInstallerPackageName(java.lang.String p0, java.lang.String p1) {}
    public boolean setInstantAppCookie(byte[] p0) { return false; }
    public void setKeepUninstalledPackages(java.util.List p0) {}
    public void setMimeGroup(java.lang.String p0, java.util.Set p1) {}
    public java.lang.String[] setPackagesSuspended(java.lang.String[] p0, boolean p1, android.os.PersistableBundle p2, android.os.PersistableBundle p3, java.lang.String p4) { return null; }
    public void setPageSizeAppCompatFlagsSettingsOverride(java.lang.String p0, boolean p1) {}
    public void setSyntheticAppDetailsActivityEnabled(java.lang.String p0, boolean p1) {}
    public void setSystemAppState(java.lang.String p0, int p1) {}
    public void setUpdateAvailable(java.lang.String p0, boolean p1) {}
    public boolean shouldShowNewAppInstalledNotification() { return false; }
    public boolean shouldShowRequestPermissionRationale(java.lang.String p0) { return false; }
    public void unregisterMoveCallback(android.content.pm.PackageManager.MoveCallback p0) {}
    public void unregisterPackageMonitorCallback(android.os.IRemoteCallback p0) {}
    public void updateInstantAppCookie(byte[] p0) {}
    public boolean updateIntentVerificationStatusAsUser(java.lang.String p0, int p1, int p2) { return false; }
    public void updatePermissionFlags(java.lang.String p0, java.lang.String p1, int p2, int p3, android.os.UserHandle p4) {}
    public void verifyIntentFilter(int p0, int p1, java.util.List p2) {}
    public void verifyPendingInstall(int p0, int p1) {}
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static final class ComponentEnabledSetting implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public ComponentEnabledSetting(android.content.ComponentName p0, int p1, int p2) { huskProps.put("ComponentName", p0); huskProps.put("EnabledState", p1); huskProps.put("EnabledFlags", p2); }
        public ComponentEnabledSetting(java.lang.String p0, int p1, int p2) {}
        public int describeContents() { return 0; }
        public java.lang.String getClassName() { return (java.lang.String) huskProps.get("ClassName"); }
        public android.content.ComponentName getComponentName() { return (android.content.ComponentName) huskProps.get("ComponentName"); }
        public int getEnabledFlags() { return (huskProps.get("EnabledFlags") instanceof Integer ? (Integer) huskProps.get("EnabledFlags") : 0); }
        public int getEnabledState() { return (huskProps.get("EnabledState") instanceof Integer ? (Integer) huskProps.get("EnabledState") : 0); }
        public java.lang.String getPackageName() { return (java.lang.String) huskProps.get("PackageName"); }
        public boolean isComponent() { return (huskProps.get("Component") instanceof Boolean ? (Boolean) huskProps.get("Component") : false); }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        ComponentEnabledSetting() { this((android.content.ComponentName) null, (int) 0, (int) 0); }
    }
    public static abstract class DexModuleRegisterCallback {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public DexModuleRegisterCallback() {}
        public abstract void onDexModuleRegistered(java.lang.String p0, boolean p1, java.lang.String p2);
    }
    public static class Flags {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        protected Flags(long p0) {}
        public long getValue() { return (huskProps.get("Value") instanceof Long ? (Long) huskProps.get("Value") : 0L); }
        Flags() { this((long) 0L); }
    }
    public static abstract class LegacyPackageDeleteObserver extends android.app.PackageDeleteObserver {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public LegacyPackageDeleteObserver(android.content.pm.IPackageDeleteObserver p0) { super(); }
        public void onPackageDeleted(java.lang.String p0, int p1, java.lang.String p2) {}
        LegacyPackageDeleteObserver() { this((android.content.pm.IPackageDeleteObserver) null); }
    }
    public static abstract class MoveCallback {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public MoveCallback() {}
        public void onCreated(int p0, android.os.Bundle p1) {}
        public abstract void onStatusChanged(int p0, int p1, long p2);
    }
    public interface OnChecksumsReadyListener {
        void onChecksumsReady(java.util.List p0);
    }
    public interface OnPermissionsChangedListener {
        void onPermissionsChanged(int p0);
        default void onPermissionsChanged(int p0, java.lang.String p1) {}
    }
    public static final class Property implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public Property(java.lang.String p0, float p1, java.lang.String p2, java.lang.String p3) {}
        public Property(java.lang.String p0, int p1, java.lang.String p2, java.lang.String p3) {}
        public Property(java.lang.String p0, int p1, boolean p2, java.lang.String p3, java.lang.String p4) {}
        public Property(java.lang.String p0, java.lang.String p1, java.lang.String p2, java.lang.String p3) {}
        public Property(java.lang.String p0, boolean p1, java.lang.String p2, java.lang.String p3) {}
        public int describeContents() { return 0; }
        public boolean getBoolean() { return (huskProps.get("Boolean") instanceof Boolean ? (Boolean) huskProps.get("Boolean") : false); }
        public java.lang.String getClassName() { return (java.lang.String) huskProps.get("ClassName"); }
        public float getFloat() { return (huskProps.get("Float") instanceof Float ? (Float) huskProps.get("Float") : 0f); }
        public int getInteger() { return (huskProps.get("Integer") instanceof Integer ? (Integer) huskProps.get("Integer") : 0); }
        public java.lang.String getName() { return (java.lang.String) huskProps.get("Name"); }
        public java.lang.String getPackageName() { return (java.lang.String) huskProps.get("PackageName"); }
        public int getResourceId() { return (huskProps.get("ResourceId") instanceof Integer ? (Integer) huskProps.get("ResourceId") : 0); }
        public java.lang.String getString() { return (java.lang.String) huskProps.get("String"); }
        public int getType() { return (huskProps.get("Type") instanceof Integer ? (Integer) huskProps.get("Type") : 0); }
        public boolean isBoolean() { return (huskProps.get("Boolean") instanceof Boolean ? (Boolean) huskProps.get("Boolean") : false); }
        public boolean isFloat() { return (huskProps.get("Float") instanceof Boolean ? (Boolean) huskProps.get("Float") : false); }
        public boolean isInteger() { return (huskProps.get("Integer") instanceof Boolean ? (Boolean) huskProps.get("Integer") : false); }
        public boolean isResourceId() { return (huskProps.get("ResourceId") instanceof Boolean ? (Boolean) huskProps.get("ResourceId") : false); }
        public boolean isString() { return (huskProps.get("String") instanceof Boolean ? (Boolean) huskProps.get("String") : false); }
        public android.os.Bundle toBundle(android.os.Bundle p0) { return null; }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        Property() { this((java.lang.String) null, (float) 0f, (java.lang.String) null, (java.lang.String) null); }
    }
    public static final class UninstallCompleteCallback implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public UninstallCompleteCallback(android.os.IBinder p0) {}
        public int describeContents() { return 0; }
        public void onUninstallComplete(java.lang.String p0, int p1, java.lang.String p2) {}
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        UninstallCompleteCallback() { this((android.os.IBinder) null); }
    }
    // ---- end of generated nested classes
}
