package android.app;

/** The hidden ActivityThread apps reach by reflection for the process's Application (ActivityThread.currentApplication() and
 *  friends): one per process, answering from what AppRunner set up. */
public final class ActivityThread {
    private static final ActivityThread sCurrent = new ActivityThread();
    /* What packers and plugin loaders walk by reflection (AOSP's names): the APK record by package, the bound app's data, the
       first Application and all of them. AppRunner fills them in at launch; a loader shell may change them. */
    static volatile ActivityThread sCurrentActivityThread = sCurrent;
    final android.util.ArrayMap<String, java.lang.ref.WeakReference<LoadedApk>> mPackages = new android.util.ArrayMap<>();
    final android.util.ArrayMap<String, java.lang.ref.WeakReference<LoadedApk>> mResourcePackages = new android.util.ArrayMap<>();
    AppBindData mBoundApplication;
    Application mInitialApplication;
    final java.util.ArrayList<Application> mAllApplications = new java.util.ArrayList<>();
    Instrumentation mInstrumentation = new Instrumentation();
    final android.util.ArrayMap<Object, Object> mProviderMap = new android.util.ArrayMap<>();
    /* The main-thread handler and the live activity/service tables packers and APM SDKs walk by
       reflection (Matrix hooks mH's callback; loaders iterate mActivities for the top activity). */
    H mH;
    final android.util.ArrayMap<android.os.IBinder, ActivityClientRecord> mActivities = new android.util.ArrayMap<>();
    final android.util.ArrayMap<android.os.IBinder, Service> mServices = new android.util.ArrayMap<>();
    final android.util.ArrayMap<android.content.ComponentName, Service> mServicesByName = new android.util.ArrayMap<>();

    /** ActivityThread's handler: Husk drives the lifecycle itself, so protocol messages are
     *  swallowed here; a callback an app installs (the usual Matrix/Jarvis hook) still sees
     *  every message posted to mH first, as on Android. */
    public static final class H extends android.os.Handler {
        public static final int LAUNCH_ACTIVITY = 100, PAUSE_ACTIVITY = 101, PAUSE_ACTIVITY_FINISHING = 102,
            STOP_ACTIVITY_SHOW = 103, STOP_ACTIVITY_HIDE = 104, SHOW_WINDOW = 105, HIDE_WINDOW = 106,
            RESUME_ACTIVITY = 107, SEND_RESULT = 108, DESTROY_ACTIVITY = 109, BIND_APPLICATION = 110,
            EXIT_APPLICATION = 111, NEW_INTENT = 112, RECEIVER = 113, CREATE_SERVICE = 114,
            SERVICE_ARGS = 115, STOP_SERVICE = 116, CONFIGURATION_CHANGED = 118, CLEAN_UP_CONTEXT = 119,
            GC_WHEN_IDLE = 120, BIND_SERVICE = 121, UNBIND_SERVICE = 122, DUMP_SERVICE = 123,
            LOW_MEMORY = 124, ACTIVITY_CONFIGURATION_CHANGED = 125, RELAUNCH_ACTIVITY = 126,
            PROFILER_CONTROL = 127, CREATE_BACKUP_AGENT = 128, DESTROY_BACKUP_AGENT = 129,
            SUICIDE = 130, REMOVE_PROVIDER = 131, ENABLE_JIT = 132, DISPATCH_PACKAGE_BROADCAST = 133,
            SCHEDULE_CRASH = 134, DUMP_HEAP = 135, DUMP_ACTIVITY = 136, SLEEPING = 137,
            SET_CORE_SETTINGS = 138, UPDATE_PACKAGE_COMPATIBILITY_INFO = 139, TRIM_MEMORY = 140,
            DUMP_PROVIDER = 141, UNSTABLE_PROVIDER_DIED = 142, REQUEST_ASSIST_CONTEXT_EXTRAS = 143,
            TRANSLUCENT_CONVERSION_COMPLETE = 144, INSTALL_PROVIDER = 145, ON_NEW_ACTIVITY_OPTIONS = 146,
            CANCEL_VISIBLE_BEHIND = 147, BACKGROUND_VISIBLE_BEHIND_CHANGED = 148,
            ENTER_ANIMATION_COMPLETE = 149, START_BINDER_TRACKING = 150, STOP_BINDER_TRACKING = 151,
            MULTI_WINDOW_MODE_CHANGED = 152, PICTURE_IN_PICTURE_MODE_CHANGED = 153,
            LOCAL_VOICE_INTERACTION_STARTED = 154, ATTACH_AGENT = 155, APPLICATION_INFO_CHANGED = 156,
            RUN_ISOLATED_ENTRY_POINT = 157, EXECUTE_TRANSACTION = 159, RELAUNCH_ACTIVITY_LOCAL = 160,
            PURGE_RESOURCES = 161, ATTACH_SPLASH_SCREEN_VIEW = 162, STOP_ACTIVITY = 163;
        H() { super(android.os.Looper.getMainLooper()); }
        @Override public void handleMessage(android.os.Message msg) {}
        public static String codeToString(int code) {
            switch (code) {
                case LAUNCH_ACTIVITY: return "LAUNCH_ACTIVITY";
                case PAUSE_ACTIVITY: return "PAUSE_ACTIVITY";
                case RESUME_ACTIVITY: return "RESUME_ACTIVITY";
                case DESTROY_ACTIVITY: return "DESTROY_ACTIVITY";
                case BIND_APPLICATION: return "BIND_APPLICATION";
                case NEW_INTENT: return "NEW_INTENT";
                case RECEIVER: return "RECEIVER";
                case CREATE_SERVICE: return "CREATE_SERVICE";
                case STOP_SERVICE: return "STOP_SERVICE";
                case EXECUTE_TRANSACTION: return "EXECUTE_TRANSACTION";
                default: return Integer.toString(code);
            }
        }
    }

    /** Husk: an activity was attached (Activity.huskAttach); record it as ActivityThread does. */
    public android.os.IBinder huskRegisterActivity(Activity activity) {
        ActivityClientRecord r = new ActivityClientRecord();
        r.token = new android.os.Binder();
        r.activity = activity;
        r.intent = activity.getIntent();
        r.packageInfo = LoadedApk.self();
        synchronized (mActivities) { mActivities.put(r.token, r); }
        return r.token;
    }
    public void huskUnregisterActivity(Activity activity) {
        synchronized (mActivities) {
            for (int i = mActivities.size() - 1; i >= 0; i--) {
                if (mActivities.valueAt(i).activity == activity) mActivities.removeAt(i);
            }
        }
    }

    static final class AppBindData {
        LoadedApk info;
        String processName;
        android.content.pm.ApplicationInfo appInfo;
        java.util.List<android.content.pm.ProviderInfo> providers = new java.util.ArrayList<>();
        android.content.ComponentName instrumentationName;
        android.content.res.Configuration config;
        boolean restrictedBackupMode, persistent;
    }

    /** Husk: the app's Application was made (AppRunner.run). */
    public static void huskBind(Application app) {
        ActivityThread t = sCurrent;
        if (t.mH == null) t.mH = new H();
        LoadedApk apk = LoadedApk.self();
        apk.huskSetApplication(app);
        AppBindData d = new AppBindData();
        d.info = apk;
        d.appInfo = apk.getApplicationInfo();
        d.processName = apk.getPackageName();
        t.mBoundApplication = d;
        t.mInitialApplication = app;
        t.mPackages.put(apk.getPackageName(), new java.lang.ref.WeakReference<>(apk));
        t.mResourcePackages.put(apk.getPackageName(), new java.lang.ref.WeakReference<>(apk));
        t.huskAddApplication(app);
    }
    public Application huskInitialApplication() { return mInitialApplication; }
    public void huskAddApplication(Application app) { synchronized (mAllApplications) { if (!mAllApplications.contains(app)) mAllApplications.add(app); } }

    public static ActivityThread currentActivityThread() { return sCurrent; }
    public static Application currentApplication() { return husk.AppRunner.application(); }
    public static android.content.IContentProvider acquireProvider(android.content.Context c, String auth, int userId, boolean stable) { return null; }
    public static boolean releaseProvider(android.content.IContentProvider provider, boolean stable) { return true; }
    public static android.content.IContentProvider acquireExistingProvider(android.content.Context c, String auth, int userId, boolean stable) { return null; }
    public Instrumentation getInstrumentation() { return mInstrumentation; }
    public static String currentPackageName() { Application a = currentApplication(); return a != null ? a.getPackageName() : null; }
    public static String currentOpPackageName() { return currentPackageName(); }
    public static String currentProcessName() { return currentPackageName(); }
    public static boolean isSystem() { return false; }

    public Application getApplication() { return currentApplication(); }
    public String getProcessName() { return currentProcessName(); }
    public android.content.Context getSystemContext() { return currentApplication(); }
    public android.os.Looper getLooper() { return android.os.Looper.getMainLooper(); }
    public android.os.Handler getHandler() {
        H h = mH;
        if (h == null) { h = new H(); mH = h; }
        return h;
    }
    public android.content.res.Configuration getConfiguration() { Application a = currentApplication(); return a != null ? a.getResources().getConfiguration() : new android.content.res.Configuration(); }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    public static final boolean DEBUG_BROADCAST = false;
    public static final boolean DEBUG_CONFIGURATION = false;
    public static final boolean DEBUG_MEMORY_TRIM = false;
    public static final boolean DEBUG_ORDER = false;
    public static final long INVALID_PROC_STATE_SEQ = -1L;
    public static final java.lang.String PROC_START_SEQ_IDENT = "seq=";
    public static final int SERVICE_DONE_EXECUTING_ANON = 0;
    public static final int SERVICE_DONE_EXECUTING_REBIND = 3;
    public static final int SERVICE_DONE_EXECUTING_START = 1;
    public static final int SERVICE_DONE_EXECUTING_STOP = 2;
    public static final int SERVICE_DONE_EXECUTING_UNBIND = 4;
    public static final java.lang.String TAG = "ActivityThread";
    public static android.app.ActivityThread createSystemActivityThreadForTesting() { return null; }
    public static android.content.AttributionSource currentAttributionSource() { return null; }
    public static android.content.Context currentSystemContext() { return null; }
    public static void dumpBitmapsProto(android.util.proto.ProtoOutputStream p0, int p1, java.lang.String p2, java.lang.String p3) {}
    public static void dumpMemInfoTable(android.util.proto.ProtoOutputStream p0, android.os.Debug.MemoryInfo p1, boolean p2, boolean p3, long p4, long p5, long p6, long p7, long p8, long p9) {}
    public static void dumpMemInfoTable(java.io.PrintWriter p0, android.os.Debug.MemoryInfo p1, boolean p2, boolean p3, boolean p4, boolean p5, int p6, java.lang.String p7, long p8, long p9, long p10, long p11, long p12, long p13) {}
    public static android.content.Intent getIntentBeingBroadcast() { return null; }
    public static void initializeMainlineModules() {}
    public static boolean isProtectedBroadcast(android.content.Intent p0) { return false; }
    public static boolean isProtectedComponent(android.content.pm.ActivityInfo p0) { return false; }
    public static boolean isProtectedComponent(android.content.pm.ServiceInfo p0) { return false; }
    public static void main(java.lang.String[] p0) {}
    public static android.app.ActivityThread systemMain() { return null; }
    public static void throwIfNotInstrumenting() {}
    public static void updateHttpProxy(android.content.Context p0) {}
    public void addConfigurationChangedListener(java.util.concurrent.Executor p0, java.util.function.Consumer p1) {}
    public void applyConfigurationToResources(android.content.res.Configuration p0) {}
    public java.util.ArrayList collectComponentCallbacks(boolean p0) { return new java.util.ArrayList(); }
    public void countLaunchingActivities(int p0) {}
    public android.content.Context createDisplayContextIfNeeded(android.content.Context p0, android.app.ActivityThread.ReceiverData p1) { return null; }
    public android.content.Context createSystemUiContextForTesting(int p0) { return null; }
    public java.util.Map getActivitiesToBeDestroyed() { return new java.util.HashMap(); }
    public android.app.Activity getActivity(android.os.IBinder p0) {
        ActivityClientRecord r = getActivityClient(p0);
        return r != null ? r.activity : null;
    }
    public android.app.ActivityThread.ActivityClientRecord getActivityClient(android.os.IBinder p0) {
        synchronized (mActivities) { return mActivities.get(p0); }
    }
    public java.util.concurrent.Executor getExecutor() { return null; }
    public android.app.Activity getLastCreatedActivity() { return null; }
    public android.app.LoadedApk getPackageInfoNoCheck(android.content.pm.ApplicationInfo p0) { return LoadedApk.self(); }
    public java.lang.String getProfileFilePath() { return null; }
    public android.content.Context getSystemUiContext() { return null; }
    public android.content.Context getSystemUiContext(int p0) { return null; }
    public android.content.Context getSystemUiContextNoCreate() { return null; }
    public void handleActivityConfigurationChanged(android.app.ActivityThread.ActivityClientRecord p0, android.content.res.Configuration p1, int p2, android.window.ActivityWindowInfo p3) {}
    public void handleApplicationInfoChanged(android.content.pm.ApplicationInfo p0) {}
    public void handleAttachSplashScreenView(android.app.ActivityThread.ActivityClientRecord p0, android.window.SplashScreenView.SplashScreenViewParcelable p1, android.view.SurfaceControl p2) {}
    public void handleConfigurationChanged(android.content.res.Configuration p0, int p1) {}
    public void handleDestroyActivity(android.app.ActivityThread.ActivityClientRecord p0, boolean p1, boolean p2, java.lang.String p3) {}
    public void handleInstallProvider(android.content.pm.ProviderInfo p0) {}
    public void handleNewIntent(android.app.ActivityThread.ActivityClientRecord p0, java.util.List p1) {}
    public void handlePictureInPictureRequested(android.app.ActivityThread.ActivityClientRecord p0) {}
    public void handlePictureInPictureStateChanged(android.app.ActivityThread.ActivityClientRecord p0, android.app.PictureInPictureUiState p1) {}
    public void handleRelaunchActivityLocally(android.os.IBinder p0) {}
    public void handleResumeActivity(android.app.ActivityThread.ActivityClientRecord p0, boolean p1, boolean p2, boolean p3, java.lang.String p4) {}
    public void handleSendResult(android.app.ActivityThread.ActivityClientRecord p0, java.util.List p1, java.lang.String p2) {}
    public void handleSystemApplicationInfoChanged(android.content.pm.ApplicationInfo p0) {}
    public void handleTopResumedActivityChanged(android.app.ActivityThread.ActivityClientRecord p0, boolean p1, java.lang.String p2) {}
    public void handleTranslucentConversionComplete(android.os.IBinder p0, boolean p1) {}
    public void handleWindowContextWindowRemoval(android.os.IBinder p0) {}
    public void installSystemApplicationInfo(android.content.pm.ApplicationInfo p0, java.lang.ClassLoader p1) {}
    public void installSystemProviders(java.util.List p0) {}
    public boolean isHandleSplashScreenExit(android.os.IBinder p0) { return false; }
    public boolean isInDensityCompatMode() { return false; }
    public boolean isProfiling() { return false; }
    public void onNewSceneTransitionInfo(android.os.IBinder p0, android.app.ActivityOptions.SceneTransitionInfo p1) {}
    public android.app.LoadedApk peekPackageInfo(java.lang.String p0, boolean p1) { return LoadedApk.self().getPackageName().equals(p0) ? LoadedApk.self() : null; }
    public void performRestartActivity(android.app.ActivityThread.ActivityClientRecord p0, boolean p1) {}
    public boolean performResumeActivity(android.app.ActivityThread.ActivityClientRecord p0, boolean p1, java.lang.String p2) { return false; }
    public void registerSplashScreenManager(android.window.SplashScreen.SplashScreenManagerGlobal p0) {}
    public void removeConfigurationChangedListener(java.util.function.Consumer p0) {}
    public void reportRefresh(android.app.ActivityThread.ActivityClientRecord p0) {}
    public void reportRelaunch(android.app.ActivityThread.ActivityClientRecord p0) {}
    public android.content.pm.ActivityInfo resolveActivityInfo(android.content.Intent p0) { return null; }
    public void sendActivityResult(android.os.IBinder p0, java.lang.String p1, int p2, int p3, android.content.Intent p4) {}
    public void stopProfiling() {}
    public void updatePendingActivityConfiguration(android.os.IBinder p0, android.content.res.Configuration p1) {}
    public void updatePendingConfiguration(android.content.res.Configuration p0) {}
    public void updateProcessState(int p0, boolean p1) {}
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static final class ActivityClientRecord {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public Activity activity;
        public android.content.Intent intent;
        public android.content.pm.ActivityInfo activityInfo;
        public boolean paused;
        public boolean stopped;
        public android.os.IBinder assistToken;
        public android.os.IBinder initialCallerInfoAccessToken;
        public boolean isForward;
        public android.os.IBinder mTaskFragmentToken;
        public android.app.LoadedApk packageInfo;
        public android.os.IBinder shareableActivityToken;
        public android.os.IBinder token;
        public ActivityClientRecord() {}
        public android.window.ActivityWindowInfo getActivityWindowInfo() { return (android.window.ActivityWindowInfo) huskProps.get("ActivityWindowInfo"); }
        public int getLifecycleState() { return (huskProps.get("LifecycleState") instanceof Integer ? (Integer) huskProps.get("LifecycleState") : 0); }
        public java.lang.String getStateString() { return (java.lang.String) huskProps.get("StateString"); }
        public boolean isPersistable() { return (huskProps.get("Persistable") instanceof Boolean ? (Boolean) huskProps.get("Persistable") : false); }
        public boolean isVisibleFromServer() { return (huskProps.get("VisibleFromServer") instanceof Boolean ? (Boolean) huskProps.get("VisibleFromServer") : false); }
        public void setState(int p0) { huskProps.put("State", Integer.valueOf(p0)); }
    }
    public static final class ReceiverData extends android.content.BroadcastReceiver.PendingResult {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public ReceiverData(android.content.Intent p0, int p1, java.lang.String p2, android.os.Bundle p3, boolean p4, boolean p5, boolean p6, android.os.IBinder p7, int p8, int p9, java.lang.String p10) { super(); }
        ReceiverData() { this((android.content.Intent) null, (int) 0, (java.lang.String) null, (android.os.Bundle) null, (boolean) false, (boolean) false, (boolean) false, (android.os.IBinder) null, (int) 0, (int) 0, (java.lang.String) null); }
    }
    // ---- end of generated nested classes
}
