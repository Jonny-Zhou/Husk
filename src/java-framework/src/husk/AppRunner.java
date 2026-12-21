package husk;

import android.app.Activity;
import android.app.Application;
import android.content.*;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.ArrayList;

/**
 * Runs the app as ActivityThread would: the Application (with its content providers first), then the launcher activity, then the
 * main looper; activities started later go on a stack and come back off it as they finish. Input from Husk is delivered here.
 */
public final class AppRunner {
    private static final ArrayList<Activity> sStack = new ArrayList<>();
    private static Application sApp;
    private static Handler sHandler;
    private static final int[] ids = new int[16];
    private static final float[] xs = new float[16], ys = new float[16];
    private static int down;
    private static long downTime;
    private static boolean sPausedByHost;

    /** Another APK is about to start: forget this app's activities, loader and factory. */
    public static void resetSession() {
        /* The stop path reaches here without an onPause (the pause queued by
           the unload may never drain before the app thread ends), so flush
           SharedPreferences apply() writes explicitly: the host writes the
           staging data back to its permanent home once the core stops, and
           a queued prefs write lost here reads as data loss there (1.0.41). */
        android.content.HuskSharedPreferences.flushAll();
        sStack.clear();
        sApp = null;
        sHandler = null;
        down = 0;
        downTime = 0;
        sPausedByHost = false;
        sLoader = null;
        sAdopted = null;
        sFactory = android.app.AppComponentFactory.DEFAULT;
        Looper.setInputSink(null);
        Manifest.reset();
    }

    private static ClassLoader sLoader;
    /** The app's class loader, as Android gives every app: a PathClassLoader over its APK and splits. Its classes say they come from
     *  it (Class.getClassLoader), and resources in the APKs are found through it. */
    public static ClassLoader classLoader() {
        // a packer's stub may have put a loader over the app's real code into LoadedApk.mClassLoader: components come from it
        ClassLoader swapped = android.app.LoadedApk.self().getClassLoader();
        if (swapped != baseClassLoader() && swapped != sAdopted) {
            sAdopted = swapped;
            Native.setAppClassLoader(swapped);
            Thread.currentThread().setContextClassLoader(swapped);
            android.util.Log.d("Husk", "the app installed a class loader of its own: " + swapped);
        }
        return swapped;
    }
    private static ClassLoader sAdopted;
    /** The loader the app was launched with (its APK and splits, or what its component factory gave). */
    public static ClassLoader baseClassLoader() { return sLoader != null ? sLoader : AppRunner.class.getClassLoader(); }
    private static void installClassLoader() {
        try {
            StringBuilder path = new StringBuilder(Native.apkPath());
            String[] splits = Native.splitPaths();
            if (splits != null) for (String sp : splits) path.append(java.io.File.pathSeparatorChar).append(sp);
            sLoader = (ClassLoader) Class.forName("dalvik.system.PathClassLoader").getConstructor(String.class, String.class, ClassLoader.class)
                    .newInstance(path.toString(), android.content.pm.ApplicationInfo.self().nativeLibraryDir, AppRunner.class.getClassLoader());
            Native.setAppClassLoader(sLoader);
            Thread.currentThread().setContextClassLoader(sLoader);
        } catch (Throwable t) { android.util.Log.w("Husk", "the app's class loader: " + t); }
    }

    /** android:appComponentFactory, as LoadedApk uses it: it may replace the class loader, then makes the app's components.
     *  Protectors decrypt the app's real code there ("Protected app component factory was not installed" otherwise), and
     *  androidx's CoreComponentFactory builds components through it. DEFAULT when the manifest names none. */
    private static android.app.AppComponentFactory sFactory = android.app.AppComponentFactory.DEFAULT;
    private static void installComponentFactory() {
        String f = Manifest.appComponentFactory;
        // androidx's CoreComponentFactory only builds components the default way (most AndroidX apps name it): leave those apps
        // on the path they have always taken
        if (f == null || f.isEmpty() || f.equals("androidx.core.app.CoreComponentFactory")) return;
        try {
            sFactory = (android.app.AppComponentFactory) Class.forName(f, true, classLoader()).newInstance();
            ClassLoader cl = sFactory.instantiateClassLoader(classLoader(), android.content.pm.ApplicationInfo.self());
            if (cl != null && cl != classLoader()) {
                sLoader = cl;
                Native.setAppClassLoader(cl);
                Thread.currentThread().setContextClassLoader(cl);
                android.util.Log.d("Husk", "component factory " + f + " gave the app a class loader of its own");
            }
        } catch (Throwable t) {
            android.util.Log.w("Husk", "component factory " + f + " did not start: " + t);
            sFactory = android.app.AppComponentFactory.DEFAULT;
        }
    }
    private static boolean usesFactory() { return sFactory != android.app.AppComponentFactory.DEFAULT; }

    public static void run(String activityClass, String applicationClass) throws Exception {
        android.webkit.MimeTypeMap.huskInstallDefault();
        KeyStoreProvider.install();
        /* The phone's locale is the app's default, as Android's zygote sets it from
           persist.sys.locale before any app code runs: resources, dates and numbers
           all read it. Without this the runtime's en_US default stands and every
           app shows English. */
        try {
            String tag = Native.hostLocale();
            if (tag != null && !tag.isEmpty()) {
                java.util.Locale loc = java.util.Locale.forLanguageTag(tag.replace('_', '-'));
                java.util.Locale.setDefault(loc);
                android.os.LocaleList.setDefault(new android.os.LocaleList(loc));
                android.util.Log.i("Husk", "default locale " + loc.toLanguageTag());
            }
        } catch (Throwable t) { android.util.Log.w("Husk", "default locale not set: " + t); }
        Looper.prepareMainLooper();
        sHandler = new Handler(Looper.getMainLooper());
        /* as RuntimeInit: there is always a default handler (apps wrap it and call through). Android's kills the app; this one
           reports the exception and lets the thread end, as Husk did before. */
        if (Thread.getDefaultUncaughtExceptionHandler() == null) Thread.setDefaultUncaughtExceptionHandler(new UncaughtLogger());
        long tBoot = System.nanoTime();
        Manifest.read();
        installClassLoader();
        installComponentFactory();
        android.app.LoadedApk.self().huskSetClassLoader(baseClassLoader());
        ContextImpl base = ContextImpl.app();
        String appCls = applicationClass != null ? applicationClass : Manifest.applicationClass;
        Application app;
        try {
            if (appCls != null && usesFactory()) app = sFactory.instantiateApplication(classLoader(), appCls);
            else app = appCls != null ? (Application) Class.forName(appCls, true, classLoader()).newInstance() : new Application();
        }
        catch (ClassNotFoundException e) { android.util.Log.w("Husk", "no application class " + appCls); app = new Application(); }
        /* startup milestones (1.0.42): where the seconds before the first
         * frame go -- application class load+clinit, attach+providers,
         * onCreate, activity launch */
        android.util.Log.i("Husk", "startup: application " + appCls + " created in " + (System.nanoTime() - tBoot) / 1000000 + "ms");
        sApp = app;
        android.app.ActivityThread.huskBind(app);
        Application.huskSet(app);
        ContextImpl.setApplication(app);
        /* AOSP: the base ContextImpl's outer context is the
           Application wrapping it (1.0.32) */
        if (base instanceof ContextImpl) ((ContextImpl) base).setOuterContext(app);
        app.huskAttach(base);
        installProviders(app);
        android.util.Log.i("Husk", "startup: attach+providers done at " + (System.nanoTime() - tBoot) / 1000000 + "ms");
        Looper.setInputSink(AppRunner::deliver);
        applyInsets();
        app.onCreate();
        android.util.Log.i("Husk", "startup: application onCreate done at " + (System.nanoTime() - tBoot) / 1000000 + "ms");
        /* as the system after boot: receivers in the manifest hear the device is up and the user is present, so WorkManager
           and the app's own start-up jobs run before the first activity */
        Broadcasts.send(app, new Intent(Intent.ACTION_BOOT_COMPLETED), true);
        Broadcasts.send(app, new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED), true);
        Broadcasts.send(app, new Intent("android.intent.action.USER_UNLOCKED"), true);
        Manifest.Component launcher = Manifest.activity(activityClass);
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        // started through the launcher's alias, the activity's component is the alias (Android compares that, not the class, when
        // the app later starts the target by name: LinkedIn's MainActivity starts a new one of itself and finishes)
        Manifest.Component entry = Manifest.launcher();
        String startedAs = entry != null && "activity-alias".equals(entry.kind) && activityClass.equals(entry.parentActivity) ? entry.name : activityClass;
        main.setComponent(new ComponentName(Native.packageName(), startedAs));
        main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        launch(activityClass, main, null, -1, launcher);
        android.util.Log.i("Husk", "startup: launcher activity launched at " + (System.nanoTime() - tBoot) / 1000000 + "ms");
        Looper.loop();
    }
    public static Application application() { Application a = android.app.ActivityThread.currentActivityThread().huskInitialApplication(); return a != null ? a : sApp; }
    /** LoadedApk.makeApplication: the app's Application class (or the plain one) made through the loader and attached, not created
     *  (whoever asked calls onCreate, as Instrumentation.callApplicationOnCreate does). */
    public static Application makeApplication(String cls, ClassLoader loader) {
        Application app;
        try {
            if (cls == null || cls.isEmpty()) app = new Application();
            else if (usesFactory()) app = sFactory.instantiateApplication(loader, cls);
            else app = (Application) Class.forName(cls, true, loader).newInstance();
        } catch (Throwable t) {
            android.util.Log.w("Husk", "makeApplication " + cls + ": " + t);
            app = new Application();
        }
        if (app.getBaseContext() == null) app.huskAttach(ContextImpl.app());
        android.app.ActivityThread.currentActivityThread().huskAddApplication(app);
        return app;
    }
    static final class UncaughtLogger implements Thread.UncaughtExceptionHandler {
        public void uncaughtException(Thread t, Throwable e) {
            android.util.Log.e("AndroidRuntime", "FATAL EXCEPTION: " + t.getName(), e);
            if (t == Looper.getMainLooper().getThread()) { if (e instanceof RuntimeException) throw (RuntimeException) e; if (e instanceof Error) throw (Error) e; throw new RuntimeException(e); }
        }
    }

    /** The manifest process is this (the main) process: no android:process, or the package's own name. */
    static boolean isMainProcess(String process) {
        if (process == null || process.isEmpty()) return true;
        String pkg = Native.packageName();
        return process.equals(pkg);
    }
    /* Providers declared for another process (:support, :mars, ...): on a phone they
       install in their own process at its start. Creating them here at startup pulls
       whole subsystems (XWeb/Chromium kernels, plugin containers) into the main
       process before the first frame. They are created lazily on first acquire
       instead, which is when Android would have started their process anyway. */
    private static final java.util.ArrayList<Manifest.Component> sDeferredProviders = new java.util.ArrayList<>();
    private static Application sProviderApp;
    public static android.content.ContentProvider acquireDeferredProvider(String authority) {
        Manifest.Component found = null;
        synchronized (sDeferredProviders) {
            for (Manifest.Component p : sDeferredProviders) {
                if (p.authorities == null) continue;
                for (String a : p.authorities.split(";")) if (a.trim().equals(authority)) { found = p; break; }
                if (found != null) break;
            }
            if (found != null) sDeferredProviders.remove(found);
        }
        if (found == null || sProviderApp == null) return null;
        final Manifest.Component comp = found;
        final android.content.ContentProvider[] out = new android.content.ContentProvider[1];
        Runnable make = () -> { out[0] = makeProvider(sProviderApp, comp); };
        if (Looper.myLooper() == Looper.getMainLooper()) make.run();
        else {
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            new Handler(Looper.getMainLooper()).post(() -> { make.run(); latch.countDown(); });
            try { latch.await(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        return out[0];
    }
    private static android.content.ContentProvider makeProvider(Application app, Manifest.Component p) {
        try {
            ContentProvider cp = usesFactory() ? sFactory.instantiateProvider(classLoader(), p.name)
                    : (ContentProvider) Class.forName(p.name, true, classLoader()).newInstance();
            ProviderInfo info = new ProviderInfo();
            info.name = p.name; info.authority = p.authorities; info.packageName = Native.packageName(); info.exported = p.exported; info.metaData = p.metaData; info.grantUriPermissions = p.grantUriPermissions;
            info.applicationInfo = app.getApplicationInfo();
            cp.attachInfo(app, info);
            ContentResolver.register(p.authorities, cp);
            return cp;
        } catch (Throwable t) {
            android.util.Log.w("Husk", "content provider " + p.name + " did not start: " + t);
            return null;
        }
    }
    private static void installProviders(Application app) {
        sProviderApp = app;
        /* as ActivityThread: providers with a higher initOrder first (Reddit builds its object graph in one that the startup
           initializers then wait for), the rest in manifest order */
        java.util.ArrayList<Manifest.Component> ordered = new java.util.ArrayList<>(Manifest.providers);
        java.util.Collections.sort(ordered, (x, y) -> Integer.compare(y.initOrder, x.initOrder));
        for (Manifest.Component p : ordered) {
            if (!p.enabled) continue;
            if (!isMainProcess(p.process)) {
                synchronized (sDeferredProviders) { sDeferredProviders.add(p); }
                android.util.Log.d("Husk", "content provider " + p.name + " (process " + p.process + ") deferred to first use");
                continue;
            }
            makeProvider(app, p);
        }
    }

    // ---- activities
    public static Activity top() { return sStack.isEmpty() ? null : sStack.get(sStack.size() - 1); }
    public static Activity base() { return sStack.isEmpty() ? null : sStack.get(0); }
    public static int stackSize() { return sStack.size(); }
    public static CharSequence appLabel(Context c) {
        try { if (Manifest.appLabel != 0) return c.getResources().getText(Manifest.appLabel); } catch (Exception e) {}
        return Native.packageName();
    }
    static Activity launch(String cls, Intent intent, Activity caller, int request, Manifest.Component info) throws Exception {
        return launch(cls, intent, caller, request, info, null);
    }
    static Activity launch(String cls, Intent intent, Activity caller, int request, Manifest.Component info, Bundle state) throws Exception {
        android.util.Log.d("Husk", "launch " + cls);
        Activity prev = top();
        Activity a = usesFactory() ? sFactory.instantiateActivity(classLoader(), cls, intent) : (Activity) Class.forName(cls, true, classLoader()).newInstance();
        ContextImpl base = ContextImpl.forActivity();
        a.huskAttach(base, sApp, intent, info, caller, request);
        if (prev != null && prev.isResumedHusk()) prev.huskPause();
        sStack.add(a);
        a.huskCreate(state);
        if (!a.isFinishing()) { a.huskStart(); if (state != null) a.huskRestoreInstanceState(state); a.huskResume(); }
        if (prev != null && !a.isFinishing()) {
            final Activity p = prev;
            // the one below stops once the new one covers it (a translucent or floating window leaves it visible)
            if (!a.getWindow().isFloating()) p.huskStop();
        }
        return a;
    }
    /** The component an activity was started as: its class, or the alias it was reached through. */
    private static String startedAs(Activity a) {
        Intent i = a.getIntent();
        return i != null && i.getComponent() != null ? i.getComponent().getClassName() : a.getClass().getName();
    }
    /** Context.startActivity: an activity of the app's own, or something the host can open (a web page, mail, the store). */
    public static void startActivity(Context from, Intent i, int request, Bundle opts) {
        Manifest.Component c = Manifest.resolve(i);
        android.util.Log.d("Husk", "startActivity " + i + (c != null ? " -> " + c.name : " (not an activity of this app)"));
        if (c != null) {
            final Activity caller = from instanceof Activity ? (Activity) from : top();
            final Intent intent = new Intent(i);
            if (intent.getComponent() == null) intent.setComponent(new ComponentName(Native.packageName(), c.name));
            sHandler.post(() -> {
                try {
                    if ((intent.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0) {
                        for (int k = sStack.size() - 1; k >= 0; k--) if (startedAs(sStack.get(k)).equals(intent.getComponent().getClassName())) {
                            Activity existing = sStack.get(k);
                            while (top() != existing) finishNow(top(), false);
                            existing.setIntent(intent);
                            existing.huskActivityResult(-1, 0, null);
                            if (!existing.isResumedHusk()) { existing.huskRestart(); existing.huskStart(); existing.huskResume(); }
                            return;
                        }
                    }
                    if ((intent.getFlags() & 0x20000000 /* SINGLE_TOP */) != 0 || c.launchMode == 1) {
                        Activity t = top();
                        if (t != null && !t.isFinishing() && startedAs(t).equals(intent.getComponent().getClassName())) { t.huskNewIntent(intent); return; }
                    }
                    // an <activity-alias> starts the activity it names; the intent keeps the alias as its component, as on Android
                    launch("activity-alias".equals(c.kind) && c.parentActivity != null ? c.parentActivity : c.name, intent, caller, request, c);
                } catch (Throwable t) {
                    android.util.Log.e("Husk", "starting " + c.name + " failed", t);
                    if (t instanceof RuntimeException) throw (RuntimeException) t;
                    throw new RuntimeException(t);
                }
            });
            return;
        }
        android.net.Uri u = i.getData();
        String action = i.getAction();
        if (u != null && (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SENDTO.equals(action) || action == null || "android.intent.action.DIAL".equals(action))) {
            String s = u.toString();
            if (s.startsWith("market://")) s = "https://play.google.com/store/apps/" + s.substring(9);
            Native.openUrl(s);
            return;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            String text = i.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) Native.share(text);
            return;
        }
        if (Documents.handles(i)) {
            final Activity caller = from instanceof Activity ? (Activity) from : top();
            sHandler.post(() -> Documents.pick(caller, i, request));
            return;
        }
        if ("android.intent.action.CHOOSER".equals(action)) { Intent inner = i.getParcelableExtra("android.intent.extra.INTENT"); if (inner != null) startActivity(from, inner, request, opts); return; }
        /* Another installed APK (1.0.29): apps can launch each other.
         * One process runs one APK, so a foreign start is a host
         * switch: resolve the target through the package manager
         * (explicit component or implicit match), write the switch
         * request for the host, and end this app cleanly. The host
         * spawns a fresh core process for the requested package. */
        /* Only an intent that names its target (explicit component or
           package scope) switches apps (1.0.32): a bare implicit
           intent an app fires at startup (MT's housekeeping) must
           not end the app because some other APK happens to match
           it. Launchers reach foreign apps through explicit
           components, as Android launchers do. */
        if (i.getComponent() != null || i.getPackage() != null) {
            android.content.pm.PackageManager pm = from.getPackageManager();
            android.content.pm.ResolveInfo target = null;
            try { target = pm.resolveActivity(i, 0); } catch (Exception e) {}
            if (target != null && target.activityInfo != null
                    && !Native.packageName().equals(target.activityInfo.packageName)
                    && !"com.android.packageinstaller".equals(target.activityInfo.packageName)
                    && !"com.android.settings".equals(target.activityInfo.packageName)
                    && !"com.android.browser".equals(target.activityInfo.packageName)) {
                android.util.Log.d("Husk", "startActivity -> switching to " + target.activityInfo.packageName + "/" + target.activityInfo.name);
                Native.requestAppSwitch(target.activityInfo.packageName, target.activityInfo.name);
                Native.exit();
                return;
            }
        }
        /* a screen of the system's (the account chooser, Settings pages, the permission dialog): Husk has none of them -- asked for a
           result, the caller hears the user backed out, as it would on a phone; otherwise nothing opens */
        String pkg = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        boolean system = "android".equals(pkg) || "com.android.settings".equals(pkg) || "com.android.permissioncontroller".equals(pkg)
            || (action != null && (action.startsWith("android.settings.") || action.startsWith("android.provider.Settings")))
            // the platform's own dialogs (turn on Bluetooth, NFC, device admin, the camera, request a role...): a phone always has
            // a screen for these; Husk has none, so the caller hears the user said no (#170: SwagCycle asked for Bluetooth)
            || (action != null && action.startsWith("android.") && pkg == null && i.getComponent() == null);
        if (system) {
            /* A Settings screen (1.0.32): the core has one -- its own
             * settings page, opened the way the host's ZCDroid settings
             * entry opens it. Swallowing the intent left an app whose
             * only job is opening Settings to finish and exit, which
             * read as a crash. Asked for a result, the caller still
             * hears the user backed out (the settings page is a host
             * switch, not a child activity); otherwise this app ends
             * cleanly and the host opens the settings page. */
            boolean settings = "com.android.settings".equals(pkg)
                || (action != null && action.startsWith("android.settings."));
            if (settings) {
                android.util.Log.d("Husk", "startActivity -> system settings page (" + action + ")");
                Native.openSystemSettings(action != null ? action : "android.settings.SETTINGS");
                if (request < 0) { Native.exit(); return; }
                final Activity caller = from instanceof Activity ? (Activity) from : top();
                if (caller != null) sHandler.post(() -> caller.huskActivityResult(request, Activity.RESULT_CANCELED, null));
                return;
            }
            final Activity caller = from instanceof Activity ? (Activity) from : top();
            if (request >= 0 && caller != null) sHandler.post(() -> caller.huskActivityResult(request, Activity.RESULT_CANCELED, null));
            return;
        }
        throw new ActivityNotFoundException("No Activity found to handle " + i);
    }
    /** Activity.finish: the one below comes back (with the result when it asked for one). */
    public static void finish(Activity a) { sHandler.post(() -> finishNow(a, true)); }
    private static void finishNow(Activity a, boolean resumeBelow) {
        android.util.Log.d("Husk", "finish " + a.getClass().getName());
        int idx = sStack.indexOf(a);
        if (idx < 0) return;
        boolean wasTop = idx == sStack.size() - 1;
        if (a.isResumedHusk()) a.huskPause();
        sStack.remove(idx);
        Activity below = top();
        if (wasTop && below != null && resumeBelow) {
            Activity caller = a.huskCaller();
            if (caller != null && a.huskRequestCode() >= 0 && caller == below) below.huskActivityResult(a.huskRequestCode(), a.huskResultCode(), a.huskResultData());
            if (below.huskConfigDirty()) {
                // the configuration changed while it was covered: recreate it with its
                // state instead of resuming it stale (Android does the same)
                recreate(below);
            } else if (!below.isResumedHusk()) {
                if (!below.huskVisible()) { below.huskRestart(); below.huskStart(); }
                below.huskResume();
            }
        }
        /* Stop and destroy on a later turn, as Android does (the incoming activity
           resumes and draws first): destroying in this same turn races messages the
           app already queued -- a video player's progress tick landing after its
           service released and nulled the player crashed Fongmi TV on Back. */
        sHandler.post(() -> {
            a.huskStop();
            a.huskDestroy();
            // the app ends with its last activity, unless one it started just before (finish(); startActivity(...)) is still to come
            if (sStack.isEmpty()) sHandler.post(() -> { if (sStack.isEmpty()) Native.exit(); });
        });
    }
    public static void finishAll() { sHandler.post(() -> { while (!sStack.isEmpty()) finishNow(top(), false); }); }
    /** Activity.finishAffinity(): the activity and those under it in the task go; activities it started, above it, stay. */
    public static void finishAffinity(Activity a) {
        sHandler.post(() -> {
            int i = sStack.indexOf(a);
            if (i < 0) return;
            for (int k = i; k >= 0; k--) if (k < sStack.size()) finishNow(sStack.get(k), sStack.size() - 1 == k);
        });
    }
    /** The screen's size or night mode changed under the running app (the window was
     *  resized, the app turned landscape, the phone flipped dark mode). As Android:
     *  an activity that declared it handles these changes hears onConfigurationChanged;
     *  one that did not is recreated so its resources re-read. */
    public static void onConfigurationChanged(android.content.res.Configuration cfg, int changed) {
        sHandler.post(() -> {
            Application app = application();
            if (app != null) app.onConfigurationChanged(cfg);
            Activity top = top();
            if (top == null) return;
            // activities under the top one are not recreated now (Android defers
            // them); mark them so finishNow recreates them (with state)
            for (Activity a : sStack) if (a != top) a.huskMarkConfigDirty();
            Manifest.Component info = Manifest.activity(top.getClass().getName());
            int handles = info != null ? info.configChanges : 0;
            if ((handles & changed) == changed) {
                android.util.Log.i("Husk", "configuration changed (" + changed + "); " + top.getClass().getSimpleName() + " handles it");
                top.onConfigurationChanged(cfg);
            } else {
                android.util.Log.i("Husk", "configuration changed (" + changed + "); recreating " + top.getClass().getSimpleName());
                recreate(top);
            }
        });
    }

    public static void recreate(Activity a) {
        sHandler.post(() -> {
            int idx = sStack.indexOf(a);
            if (idx < 0) return;
            Bundle state = new Bundle();
            if (a.isResumedHusk()) a.huskPause();
            a.huskSaveInstanceState(state);
            a.huskStop();
            a.huskDestroy();
            sStack.remove(idx);
            try { launch(a.getClass().getName(), a.getIntent(), a.huskCaller(), a.huskRequestCode(), Manifest.activity(a.getClass().getName()), state); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    // ---- input from Husk
    /** events: [n, then n x (phase, id, xbits, ybits)] -- phase 0 down, 1 move, 2 up, 3 cancel; 4 key (id = code, x = down); 5 back; 6 host pause (id 1) / resume (0); 7 text waiting; 8 insets changed; 9 web view events waiting */
    private static void deliver(int[] ev) {
        int n = ev[0];
        for (int k = 0; k < n; k++) {
            int phase = ev[1 + 4 * k], id = ev[2 + 4 * k];
            float x = Float.intBitsToFloat(ev[3 + 4 * k]), y = Float.intBitsToFloat(ev[4 + 4 * k]);
            try {
                if (phase == 5) { back(); continue; }
                if (phase == 6) { hostPause(id != 0); continue; }
                if (phase == 7) { InputMethods.deliverPending(); continue; }
                if (phase == 8) { applyInsets(); continue; }
                if (phase == 9) { Web.deliver(); continue; }
                if (phase == 10) { android.app.NotificationManager.huskDeliver(); continue; }
                if (phase == 4) {
                    long t = SystemClock.uptimeMillis();
                    KeyEvent ke = new KeyEvent(t, t, ev[3 + 4 * k] != 0 ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, id, 0);
                    if (!InputMethods.key(ke)) ViewRootDispatch.key(ke);
                    continue;
                }
                touch(phase, id, x, y);
            } catch (RuntimeException e) {
                android.util.Log.e("Husk", "input threw", e);
                throw e;
            }
        }
    }
    /** The screen's notch / home indicator areas and the keyboard, from the host. */
    private static void applyInsets() {
        int[] in = Native.insets();
        if (in == null || in.length < 4) return;
        ViewRoot.setInsets(in[0], in[1], in[2], in[3]);
        if (in.length > 4) ViewRoot.setImeHeight(in[4]);
    }
    private static void back() {
        ViewRoot r = ViewRoot.top();
        Activity a = top();
        if (r != null && a != null && r.getView() == a.getWindow().peekDecorView()) { a.huskBack(); return; }
        long t = SystemClock.uptimeMillis();
        boolean h = ViewRoot.dispatchKey(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0));
        h |= ViewRoot.dispatchKey(new KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0));
        if (!h && a != null) a.huskBack();
    }
    private static void hostPause(boolean pause) {
        if (pause == sPausedByHost) return;
        sPausedByHost = pause;
        Activity a = top();
        if (a == null) return;
        if (pause) {
            if (a.isResumedHusk()) a.huskPause();
            // Android takes SurfaceView surfaces away when the window hides;
            // apps rebuild on the matching surfaceCreated when it returns.
            surfaceCycle(a, false);
        } else {
            if (!a.isResumedHusk()) a.huskResume();
            surfaceCycle(a, true);
            // The Metal drawable does not survive backgrounding: without a
            // fresh traversal the returned window stays black.
            android.view.View decor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            if (decor != null) { decor.requestLayout(); decor.invalidate(); }
        }
    }
    private static void surfaceCycle(Activity a, boolean created) {
        if (a.getWindow() == null) return;
        walkSurfaceViews(a.getWindow().getDecorView(), created);
    }
    private static void walkSurfaceViews(android.view.View v, boolean created) {
        if (v == null) return;
        if (v instanceof android.view.SurfaceView) {
            if (created) ((android.view.SurfaceView) v).huskHostSurfaceCreated();
            else ((android.view.SurfaceView) v).huskHostSurfaceDestroyed();
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walkSurfaceViews(g.getChildAt(i), created);
        }
    }
    private static long sLastTouchAt;
    /** Rotation re-registers input (1.0.32): forget every pointer the
     *  host thinks is down, so the next tap starts a fresh gesture
     *  instead of joining a stale one. */
    public static void resetTouchPointers() { down = 0; downTime = 0; sLastTouchAt = 0; }
    private static void touch(int phase, int id, float x, float y) {
        long now = SystemClock.uptimeMillis();
        /* Self-heal (1.0.32): a pointer whose UP/CANCEL was lost
           (rotation, queue pressure) would turn every later tap
           into POINTER_DOWN with no DOWN before it -- dead touch
           until reopen. A fresh DOWN after a quiet gap while
           pointers are still tabled means the old gesture is gone:
           forget it and start clean. */
        if (phase == 0 && down > 0 && now - sLastTouchAt > 1500) resetTouchPointers();
        sLastTouchAt = now;
        int idx = -1;
        for (int i = 0; i < down; i++) if (ids[i] == id) idx = i;
        int action;
        if (phase == 0) {
            if (idx >= 0 || down >= 16) return;
            idx = down++; ids[idx] = id; xs[idx] = x; ys[idx] = y;
            if (down == 1) downTime = now;
            action = down == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN | (idx << 8);
        } else if (phase == 1) {
            if (idx < 0) return;
            xs[idx] = x; ys[idx] = y;
            action = MotionEvent.ACTION_MOVE;
        } else {
            if (idx < 0) return;
            xs[idx] = x; ys[idx] = y;
            action = phase == 3 ? MotionEvent.ACTION_CANCEL : down == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP | (idx << 8);
        }
        MotionEvent e = MotionEvent.huskObtain(downTime, now, action, down, java.util.Arrays.copyOf(ids, down), java.util.Arrays.copyOf(xs, down), java.util.Arrays.copyOf(ys, down));
        ViewRoot.dispatchTouch(e);
        if (phase >= 2) {
            for (int i = idx; i + 1 < down; i++) { ids[i] = ids[i + 1]; xs[i] = xs[i + 1]; ys[i] = ys[i + 1]; }
            down--;
            if (phase == 3) down = 0;
        }
    }
    static final class ViewRootDispatch { static void key(KeyEvent e) { if (ViewRoot.keyTarget() != null) ViewRoot.dispatchKey(e); else { Activity a = top(); if (a != null) a.dispatchKeyEvent(e); } } }
}
