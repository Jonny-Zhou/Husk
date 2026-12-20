package husk;

/** What Husk's runtime does for the framework: logging, the app's files and assets, the screen, input, the host's keyboard and clipboard. */
public final class Native {
    private Native() {}
    public static native void log(int priority, String tag, String msg);
    public static native byte[] readAsset(String path);
    public static native String[] listAssets(String dir);
    public static native long assetFd(String path);          // fd << 40 | offset; -1 when compressed or missing
    public static native long assetLength(String path);
    /** A file in one of the APKs: 0 the app's, 1 the platform's resources (framework-res), 2.. the app's split APKs. */
    public static native byte[] readApkFile(int apk, String path);
    public static native long apkFileFd(int apk, String path);
    public static native long apkFileLength(int apk, String path);
    public static native String apkPath();
    /** The app's split APKs (a Google Play install: libraries, resources, asset packs), in the order they were given. */
    public static native String[] splitPaths();
    /** The NDK looper of this thread: made with the Java one, and its callbacks run between messages. */
    public static native void nativeLooperPrepare();
    public static native boolean nativeLooperPoll();
    /** True when Husk is stopping this app so another can start. */
    public static native boolean sessionEnded();
    /** Class.getClassLoader for the app's own classes. */
    public static native void setAppClassLoader(ClassLoader loader);
    public static native String dataDir();
    public static native String externalDir();
    /** Real host stat for a guest path (the path is resolved as the native side resolves it): {errno, dev, ino, mode, nlink, uid, gid, rdev,
        size, atimeSec, atimeNsec, mtimeSec, mtimeNsec, ctimeSec, ctimeNsec, blksize, blocks}; errno is a Linux errno, 0 on success. */
    public static native long[] fileStat(String path, boolean follow);
    /** The raw target of a symlink (an absolute target is reported as the guest path it names), or null when the path is not a symlink. */
    public static native String fileReadlink(String path);
    /** symlink(2): 0 on success, else a Linux errno. An absolute guest target is stored as the host path it names. */
    public static native int fileSymlink(String target, String linkPath);
    /** link(2): 0 on success, else a Linux errno. */
    public static native int fileLink(String oldPath, String newPath);
    /** chmod(2) with the full mode (setuid/setgid/sticky kept): 0 on success, else a Linux errno. */
    public static native int fileChmod(String path, int mode);
    /** pipe(2): {readFd, writeFd} as host descriptors, or null on failure. */
    public static native int[] pipePair();
    /** socketpair(AF_UNIX, SOCK_STREAM): {fdA, fdB} as host descriptors, or null on failure. */
    public static native int[] socketPair();
    public static native String packageName();
    public static native int screenWidth();
    public static native int screenHeight();
    public static native float density();
    public static native void startGL(Object view, Object renderer, int esVersion);
    public static native void requestRender();
    public static native void setContentView(Object view);
    public static native int[] pollInput();                  // packed touch events, or null
    public static native String[] pollText();                // typed text, deletes and actions from the keyboard
    public static native void showKeyboard(boolean show, int inputType, int imeOptions);
    public static native void setClipboard(String text);
    public static native String getClipboard();
    public static native void share(String text);
    public static native void reportBarColors(int statusBarColor, int navigationBarColor, boolean lightStatusBars, boolean lightNavigationBars, boolean statusBarVisible, boolean navigationBarVisible, boolean statusBarColorSet, boolean navigationBarColorSet);
    public static native void pickDocuments(String mimeTypes, boolean multiple);   // the answer arrives through pollText ("f<path>", "F")
    public static native void setOrientation(int androidOrientation);
    public static native void setBarsHidden(boolean hidden);
    public static native int[] insets();
    public static native boolean nightMode();                // the phone is in dark mode                     // left, top, right, bottom of the screen the app must keep clear
    public static native String hostLocale();                // the locale Android reports, a BCP 47 tag ("zh-Hans-CN")
    public static native double[] hostLocation();            // {latitude, longitude, accuracy m, fix time epoch ms}, or null when the host has no authorized fix
    public static native int uiModeType();                   // Configuration UI_MODE_TYPE_*: 1 normal, 4 television
    public static native int displayRotation();              // Surface.ROTATION_* (1.0.29): follows the presentation's turn
    public static native void requestAppSwitch(String pkg, String component);   // another installed APK should take over (1.0.29)
    public static native void openSystemSettings(String action);   // android.settings.* opens the core's settings page (1.0.32)
    public static native void stopGL(Object view);           // the GLSurfaceView's surface is gone (1.0.29)
    public static native float fontScale();                  // Configuration.fontScale from the host config (1.0.29)
    public static native boolean is24Hour();                 // the phone's clock shows 24-hour time
    public static native void vibrate(long ms);
    public static native void openUrl(String url);
    public static native void exit();
    public static native long uptimeNanos();
}
