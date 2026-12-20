package android.content.pm;

/** Package installs, for real: a session stages its APKs under the app's data folder, and
 * commit installs them where the host installs APKs -- Apps/<package>/base.apk (plus any
 * splits beside it) -- so the package is installed for the package manager, the launcher
 * and every later launch. A commit that cannot install (no APK written, an unreadable
 * archive, no Apps folder to install into) reports its failure through the status
 * receiver, as the platform does, instead of leaving the caller waiting. */
public class PackageInstaller {
    static final class HuskSession {
        int id;
        SessionParams params;
        java.io.File dir;
        final java.util.LinkedHashMap<String, java.io.File> files = new java.util.LinkedHashMap<>();
        long createdMillis, updatedMillis;
        float progress;
        boolean active = true, committed, sealed;
        String appPackageName;
    }
    private static final java.util.LinkedHashMap<Integer, HuskSession> sSessions = new java.util.LinkedHashMap<>();
    private static final java.util.ArrayList<Object[]> sCallbacks = new java.util.ArrayList<>();   /* {SessionCallback, Handler} */
    private static final java.util.ArrayList<IPackageInstallerCallback> sBinderCallbacks = new java.util.ArrayList<>();
    private static final java.util.concurrent.atomic.AtomicInteger sNextId = new java.util.concurrent.atomic.AtomicInteger(1);

    private static java.io.File stagingRoot() {
        java.io.File d = new java.io.File(husk.Native.dataDir(), ".husk-install");
        d.mkdirs();
        return d;
    }
    static synchronized HuskSession huskSession(int id) { return sSessions.get(id); }
    static synchronized java.util.ArrayList<HuskSession> huskSessions() { return new java.util.ArrayList<>(sSessions.values()); }
    private static String safeName(String name) {
        if (name == null || name.isEmpty()) return "base.apk";
        String n = name.replace('\\', '/');
        java.util.ArrayList<String> parts = new java.util.ArrayList<>();
        for (String seg : n.split("/")) if (!seg.isEmpty() && !seg.equals(".") && !seg.equals("..")) parts.add(seg);
        return parts.isEmpty() ? "base.apk" : String.join("/", parts);
    }
    static int huskCreateSession(SessionParams params) {
        HuskSession s = new HuskSession();
        s.id = sNextId.getAndIncrement();
        s.params = params;
        s.appPackageName = params != null ? params.appPackageName : null;
        s.createdMillis = s.updatedMillis = System.currentTimeMillis();
        s.dir = new java.io.File(stagingRoot(), String.valueOf(s.id));
        s.dir.mkdirs();
        synchronized (PackageInstaller.class) { sSessions.put(s.id, s); }
        android.util.Log.i("Husk", "mt128: install session " + s.id + " created for " + s.appPackageName);
        notifyCreated(s.id);
        return s.id;
    }
    static Session huskOpenSession(int id) {
        HuskSession s = huskSession(id);
        if (s == null) throw new IllegalStateException("Session " + id + " does not exist");
        return new Session(new IPackageInstallerSession.Local(id));
    }
    static java.io.File huskSessionFile(HuskSession s, String name) {
        String safe = safeName(name);
        java.io.File f = new java.io.File(s.dir, safe);
        java.io.File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        synchronized (s) { s.files.put(safe, f); s.updatedMillis = System.currentTimeMillis(); }
        return f;
    }
    static void huskAbandon(int id) {
        HuskSession s;
        synchronized (PackageInstaller.class) { s = sSessions.remove(id); }
        if (s == null) return;
        deleteTree(s.dir);
        android.util.Log.i("Husk", "mt128: install session " + id + " abandoned");
        notifyFinished(id, false);
    }
    private static void deleteTree(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) deleteTree(k);
        f.delete();
    }
    private static boolean copyFile(java.io.File from, java.io.File to) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(from); java.io.FileOutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.getFD().sync();
            return true;
        } catch (Exception e) { return false; }
    }
    /** Commit: install the staged APKs, then report through the status receiver either way. */
    static void huskCommit(int id, android.content.IntentSender statusReceiver) {
        HuskSession s = huskSession(id);
        if (s == null) { deliverStatus(statusReceiver, STATUS_FAILURE_INVALID, null, "Session " + id + " does not exist", id); return; }
        synchronized (s) { s.committed = true; s.sealed = true; s.active = false; s.updatedMillis = System.currentTimeMillis(); }
        int status = STATUS_SUCCESS;
        String pkg = s.appPackageName, message = null;
        try {
            java.io.File base = null;
            java.util.ArrayList<java.io.File> splits = new java.util.ArrayList<>();
            synchronized (s) {
                for (java.util.Map.Entry<String, java.io.File> e : s.files.entrySet()) {
                    if (!e.getValue().isFile()) continue;
                    if (e.getKey().equals("base.apk") || base == null) { if (base != null) splits.add(base); base = e.getValue(); }
                    else splits.add(e.getValue());
                }
            }
            if (base == null) { status = STATUS_FAILURE_INVALID; message = "No APK was written to the session"; }
            else {
                PackageInfo info = PackageManager.archivePackageInfo(base.getPath(), 0);
                if (info == null) { status = STATUS_FAILURE_INVALID; message = "The staged file is not a readable APK"; }
                else {
                    pkg = info.packageName;
                    java.io.File root = PackageManager.appsRootDir();
                    if (root == null) { status = STATUS_FAILURE; message = "No install folder is available"; }
                    else {
                        java.io.File dir = new java.io.File(root, pkg);
                        dir.mkdirs();
                        java.io.File tmp = new java.io.File(dir, ".base.apk.husk-new");
                        if (!copyFile(base, tmp) || !tmp.renameTo(new java.io.File(dir, "base.apk"))) {
                            tmp.delete();
                            status = STATUS_FAILURE_STORAGE; message = "The APK could not be written to the install folder";
                        } else {
                            for (java.io.File split : splits) copyFile(split, new java.io.File(dir, split.getName()));
                            new java.io.File(dir, "data").mkdirs();
                        }
                    }
                }
            }
        } catch (Exception e) {
            status = STATUS_FAILURE;
            message = String.valueOf(e);
        }
        android.util.Log.i("Husk", "mt128: install session " + id + " commit -> status " + status + " pkg " + pkg + (message != null ? " (" + message + ")" : ""));
        synchronized (PackageInstaller.class) { sSessions.remove(id); }
        deleteTree(s.dir);
        notifyFinished(id, status == STATUS_SUCCESS);
        deliverStatus(statusReceiver, status, pkg, message, id);
    }
    static void deliverStatus(android.content.IntentSender receiver, int status, String pkg, String message, int sessionId) {
        if (receiver == null) return;
        android.content.Intent i = new android.content.Intent();
        i.putExtra(EXTRA_STATUS, status);
        if (pkg != null) i.putExtra(EXTRA_PACKAGE_NAME, pkg);
        if (message != null) i.putExtra(EXTRA_STATUS_MESSAGE, message);
        i.putExtra(EXTRA_SESSION_ID, sessionId);
        try { receiver.sendIntent(husk.ContextImpl.app(), 0, i, null, null); }
        catch (Exception e) { android.util.Log.w("Husk", "install status delivery failed: " + e); }
    }
    static void huskUninstall(String pkg, android.content.IntentSender receiver) {
        int status = STATUS_SUCCESS;
        String message = null;
        if (pkg == null || pkg.equals(husk.Native.packageName())) { status = STATUS_FAILURE_INVALID; message = "The running app cannot uninstall itself"; }
        else {
            java.io.File root = PackageManager.appsRootDir();
            java.io.File dir = root != null ? new java.io.File(root, pkg) : null;
            if (dir == null || !new java.io.File(dir, "base.apk").isFile()) { status = STATUS_FAILURE_INVALID; message = "Package " + pkg + " is not installed"; }
            else deleteTree(dir);
        }
        android.util.Log.i("Husk", "mt128: uninstall " + pkg + " -> status " + status);
        deliverStatus(receiver, status, pkg, message, -1);
    }
    static SessionInfo huskSessionInfo(HuskSession s) {
        SessionInfo i = new SessionInfo();
        i.sessionId = s.id;
        i.appPackageName = s.appPackageName;
        i.createdMillis = s.createdMillis;
        i.updatedMillis = s.updatedMillis;
        i.progress = s.progress;
        i.active = s.active;
        i.isCommitted = s.committed;
        i.sealed = s.sealed;
        i.installerPackageName = husk.Native.packageName();
        i.installerUid = android.os.Process.myUid();
        i.userId = 0;
        if (s.params != null) {
            i.mode = s.params.mode;
            i.sizeBytes = s.params.sizeBytes;
            i.installLocation = s.params.installLocation;
            i.installReason = s.params.installReason;
            i.appLabel = s.params.appLabel;
            i.appIcon = s.params.appIcon;
            i.originatingUid = s.params.originatingUid;
            i.originatingUri = s.params.originatingUri;
            i.referrerUri = s.params.referrerUri;
            i.packageSource = s.params.packageSource;
            i.requireUserAction = s.params.requireUserAction;
            i.isMultiPackage = s.params.isMultiPackage;
            i.isStaged = s.params.isStaged;
        }
        synchronized (s) {
            long total = 0;
            for (java.io.File f : s.files.values()) if (f.isFile()) total += f.length();
            if (total > 0) i.sizeBytes = total;
        }
        return i;
    }
    static void notifyCreated(int id) {
        java.util.ArrayList<Object[]> cbs;
        java.util.ArrayList<IPackageInstallerCallback> bcbs;
        synchronized (PackageInstaller.class) { cbs = new java.util.ArrayList<>(sCallbacks); bcbs = new java.util.ArrayList<>(sBinderCallbacks); }
        for (Object[] e : cbs) postCallback(e, () -> ((SessionCallback) e[0]).onCreated(id));
        for (IPackageInstallerCallback c : bcbs) try { c.onSessionCreated(id); } catch (Exception ignored) {}
    }
    static void notifyFinished(int id, boolean success) {
        java.util.ArrayList<Object[]> cbs;
        java.util.ArrayList<IPackageInstallerCallback> bcbs;
        synchronized (PackageInstaller.class) { cbs = new java.util.ArrayList<>(sCallbacks); bcbs = new java.util.ArrayList<>(sBinderCallbacks); }
        for (Object[] e : cbs) postCallback(e, () -> ((SessionCallback) e[0]).onFinished(id, success));
        for (IPackageInstallerCallback c : bcbs) try { c.onSessionFinished(id, success); } catch (Exception ignored) {}
    }
    static void notifyProgress(int id, float progress) {
        java.util.ArrayList<Object[]> cbs;
        java.util.ArrayList<IPackageInstallerCallback> bcbs;
        synchronized (PackageInstaller.class) { cbs = new java.util.ArrayList<>(sCallbacks); bcbs = new java.util.ArrayList<>(sBinderCallbacks); }
        for (Object[] e : cbs) postCallback(e, () -> ((SessionCallback) e[0]).onProgressChanged(id, progress));
        for (IPackageInstallerCallback c : bcbs) try { c.onSessionProgressChanged(id, progress); } catch (Exception ignored) {}
    }
    private static void postCallback(Object[] e, Runnable r) {
        android.os.Handler h = (android.os.Handler) e[1];
        if (h != null) h.post(r); else r.run();
    }
    static void huskRegisterCallback(SessionCallback cb, android.os.Handler h) {
        if (cb == null) return;
        synchronized (PackageInstaller.class) { sCallbacks.add(new Object[] { cb, h }); }
    }
    static void huskUnregisterCallback(SessionCallback cb) {
        synchronized (PackageInstaller.class) { for (int i = sCallbacks.size() - 1; i >= 0; i--) if (sCallbacks.get(i)[0] == cb) sCallbacks.remove(i); }
    }
    static void huskRegisterBinderCallback(IPackageInstallerCallback cb) {
        if (cb == null) return;
        synchronized (PackageInstaller.class) { if (!sBinderCallbacks.contains(cb)) sBinderCallbacks.add(cb); }
    }
    static void huskUnregisterBinderCallback(IPackageInstallerCallback cb) {
        synchronized (PackageInstaller.class) { sBinderCallbacks.remove(cb); }
    }
    public java.util.List<SessionInfo> getMySessions() {
        java.util.ArrayList<SessionInfo> out = new java.util.ArrayList<>();
        for (HuskSession s : huskSessions()) out.add(huskSessionInfo(s));
        return out;
    }
    public static class SessionInfo {
    // ---- generated by tools/compat/fillmembers.py (SessionInfo): the platform's members this class does not write (signatures only)
    public SessionInfo() {}
    public static android.os.Parcelable.Creator CREATOR = husk.StubCreator.of(PackageInstaller.class);
    public static final int INVALID_ID = -1;
    public static final int SESSION_ACTIVATION_FAILED = 2;
    public static final int SESSION_CONFLICT = 4;
    public static final int SESSION_NO_ERROR = 0;
    public static final int SESSION_UNKNOWN_ERROR = 3;
    public static final int SESSION_VERIFICATION_FAILED = 1;
    public static final int STAGED_SESSION_ACTIVATION_FAILED = 2;
    public static final int STAGED_SESSION_CONFLICT = 4;
    public static final int STAGED_SESSION_NO_ERROR = 0;
    public static final int STAGED_SESSION_UNKNOWN = 3;
    public static final int STAGED_SESSION_VERIFICATION_FAILED = 1;
    public boolean active;
    public android.graphics.Bitmap appIcon;
    public java.lang.CharSequence appLabel;
    public java.lang.String appPackageName;
    public boolean applicationEnabledSettingPersistent;
    public int autoRevokePermissionsMode;
    public int[] childSessionIds;
    public long createdMillis;
    public boolean forceQueryable;
    public java.lang.String[] grantedRuntimePermissions;
    public int installFlags;
    public int installLocation;
    public int installReason;
    public int installScenario;
    public java.lang.String installerAttributionTag;
    public java.lang.String installerPackageName;
    public int installerUid;
    public boolean isAutoInstallingDependenciesEnabled;
    public boolean isCommitted;
    public boolean isMultiPackage;
    public boolean isPreapprovalRequested;
    public boolean isSessionApplied;
    public boolean isSessionFailed;
    public boolean isSessionReady;
    public boolean isStaged;
    public int mode;
    public int originatingUid;
    public android.net.Uri originatingUri;
    public int packageSource;
    public int parentSessionId;
    public int pendingUserActionReason;
    public float progress;
    public android.net.Uri referrerUri;
    public int requireUserAction;
    public java.lang.String resolvedBaseCodePath;
    public int rollbackDataPolicy;
    public int rollbackImpactLevel;
    public long rollbackLifetimeMillis;
    public boolean sealed;
    public int sessionId;
    public long sizeBytes;
    public long updatedMillis;
    public int userId;
    public java.util.List whitelistedRestrictedPermissions;
    public SessionInfo(android.os.Parcel p0) { this(); }
    public android.content.Intent createDetailsIntent() { return null; }
    public int describeContents() { return 0; }
    public boolean getAllocateAggressive() { return false; }
    public boolean getAllowDowngrade() { return false; }
    public android.graphics.Bitmap getAppIcon() { return appIcon; }
    public java.lang.CharSequence getAppLabel() { return appLabel; }
    public java.lang.String getAppPackageName() { return appPackageName; }
    public int getAutoRevokePermissionsMode() { return autoRevokePermissionsMode; }
    public int[] getChildSessionIds() { return childSessionIds != null ? childSessionIds : new int[0]; }
    public long getCreatedMillis() { return createdMillis; }
    public android.content.Intent getDetailsIntent() { return null; }
    public boolean getDontKillApp() { return false; }
    public boolean getEnableRollback() { return false; }
    public java.lang.String[] getGrantedRuntimePermissions() { return null; }
    public boolean getInstallAsFullApp(boolean p0) { return false; }
    public boolean getInstallAsInstantApp(boolean p0) { return false; }
    public boolean getInstallAsVirtualPreload() { return false; }
    public int getInstallLocation() { return installLocation; }
    public int getInstallReason() { return installReason; }
    public java.lang.String getInstallerAttributionTag() { return installerAttributionTag; }
    public java.lang.String getInstallerPackageName() { return installerPackageName; }
    public int getInstallerUid() { return installerUid; }
    public int getMode() { return mode; }
    public int getOriginatingUid() { return originatingUid; }
    public android.net.Uri getOriginatingUri() { return originatingUri; }
    public int getPackageSource() { return packageSource; }
    public int getParentSessionId() { return parentSessionId; }
    public int getPendingUserActionReason() { return pendingUserActionReason; }
    public float getProgress() { return progress; }
    public android.net.Uri getReferrerUri() { return referrerUri; }
    public boolean getRequestDowngrade() { return false; }
    public int getRequireUserAction() { return requireUserAction; }
    public java.lang.String getResolvedBaseApkPath() { return resolvedBaseCodePath; }
    public int getRollbackDataPolicy() { return rollbackDataPolicy; }
    public int getSessionId() { return sessionId; }
    public long getSize() { return sizeBytes; }
    public int getStagedSessionErrorCode() { return 0; }
    public java.lang.String getStagedSessionErrorMessage() { return null; }
    public long getUpdatedMillis() { return updatedMillis; }
    public android.os.UserHandle getUser() { return android.os.UserHandle.of(userId); }
    public java.util.Set getWhitelistedRestrictedPermissions() { return new java.util.HashSet(); }
    public boolean hasParentSessionId() { return parentSessionId != INVALID_ID; }
    public boolean isActive() { return active; }
    public boolean isApplicationEnabledSettingPersistent() { return applicationEnabledSettingPersistent; }
    public boolean isAutoInstallDependenciesEnabled() { return false; }
    public boolean isCommitted() { return isCommitted; }
    public boolean isForceQueryable() { return forceQueryable; }
    public boolean isMultiPackage() { return isMultiPackage; }
    public boolean isOpen() { return active; }
    public boolean isPreApprovalRequested() { return false; }
    public boolean isRequestUpdateOwnership() { return false; }
    public boolean isSealed() { return sealed; }
    public boolean isStaged() { return isStaged; }
    public boolean isStagedSessionActive() { return isStaged && active; }
    public boolean isStagedSessionApplied() { return isSessionApplied; }
    public boolean isStagedSessionFailed() { return isSessionFailed; }
    public boolean isStagedSessionReady() { return isSessionReady; }
    public boolean isUnarchival() { return false; }
    public void setSessionErrorCode(int p0, java.lang.String p1) {}
    public void writeToParcel(android.os.Parcel p0, int p1) {}
    // ---- end of generated members (SessionInfo)
}     // ---- generated by tools/compat/genstubs.py: signatures only
    public static abstract class SessionCallback {
        protected SessionCallback() {}
        // ---- generated by tools/compat/fillmembers.py (SessionCallback): the platform's members this class does not write (signatures only)
        public void onActiveChanged(int p0, boolean p1) {}
        public void onBadgingChanged(int p0) {}
        public void onCreated(int p0) {}
        public void onFinished(int p0, boolean p1) {}
        public void onProgressChanged(int p0, float p1) {}
        // ---- end of generated members (SessionCallback)
    }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    private final java.util.HashMap<String, Object> huskFill = new java.util.HashMap<>();
    public static final java.lang.String ACTION_CONFIRM_DEVELOPER_VERIFICATION = "android.content.pm.action.CONFIRM_DEVELOPER_VERIFICATION";
    public static final java.lang.String ACTION_CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL";
    public static final java.lang.String ACTION_CONFIRM_PRE_APPROVAL = "android.content.pm.action.CONFIRM_PRE_APPROVAL";
    public static final java.lang.String ACTION_INSTALL_DEPENDENCY = "android.content.pm.action.INSTALL_DEPENDENCY";
    public static final java.lang.String ACTION_SESSION_COMMITTED = "android.content.pm.action.SESSION_COMMITTED";
    public static final java.lang.String ACTION_SESSION_DETAILS = "android.content.pm.action.SESSION_DETAILS";
    public static final java.lang.String ACTION_SESSION_UPDATED = "android.content.pm.action.SESSION_UPDATED";
    public static final int DATA_LOADER_TYPE_INCREMENTAL = 2;
    public static final int DATA_LOADER_TYPE_NONE = 0;
    public static final int DATA_LOADER_TYPE_STREAMING = 1;
    public static final int DEVELOPER_VERIFICATION_FAILED_REASON_DEVELOPER_BLOCKED = 2;
    public static final int DEVELOPER_VERIFICATION_FAILED_REASON_NETWORK_UNAVAILABLE = 1;
    public static final int DEVELOPER_VERIFICATION_FAILED_REASON_UNKNOWN = 0;
    public static final int DEVELOPER_VERIFICATION_POLICY_BLOCK_FAIL_CLOSED = 3;
    public static final int DEVELOPER_VERIFICATION_POLICY_BLOCK_FAIL_OPEN = 1;
    public static final int DEVELOPER_VERIFICATION_POLICY_BLOCK_FAIL_WARN = 2;
    public static final int DEVELOPER_VERIFICATION_POLICY_NONE = 0;
    public static final int DEVELOPER_VERIFICATION_USER_RESPONSE_ABORT = 1;
    public static final int DEVELOPER_VERIFICATION_USER_RESPONSE_ERROR = 0;
    public static final int DEVELOPER_VERIFICATION_USER_RESPONSE_INSTALL_ANYWAY = 3;
    public static final int DEVELOPER_VERIFICATION_USER_RESPONSE_RETRY = 2;
    public static final boolean ENABLE_REVOCABLE_FD = false;
    public static final java.lang.String EXTRA_CALLBACK = "android.content.pm.extra.CALLBACK";
    public static final java.lang.String EXTRA_DATA_LOADER_TYPE = "android.content.pm.extra.DATA_LOADER_TYPE";
    public static final java.lang.String EXTRA_DELETE_FLAGS = "android.content.pm.extra.DELETE_FLAGS";
    public static final java.lang.String EXTRA_DEVELOPER_VERIFICATION_EXTENSION_RESPONSE = "android.content.pm.extra.DEVELOPER_VERIFICATION_EXTENSION_RESPONSE";
    public static final java.lang.String EXTRA_DEVELOPER_VERIFICATION_FAILURE_REASON = "android.content.pm.extra.DEVELOPER_VERIFICATION_FAILURE_REASON";
    public static final java.lang.String EXTRA_DEVELOPER_VERIFICATION_LITE_PERFORMED = "android.content.pm.extra.DEVELOPER_VERIFICATION_LITE_PERFORMED";
    public static final java.lang.String EXTRA_INSTALL_CONSTRAINTS = "android.content.pm.extra.INSTALL_CONSTRAINTS";
    public static final java.lang.String EXTRA_INSTALL_CONSTRAINTS_RESULT = "android.content.pm.extra.INSTALL_CONSTRAINTS_RESULT";
    public static final java.lang.String EXTRA_LEGACY_BUNDLE = "android.content.pm.extra.LEGACY_BUNDLE";
    public static final java.lang.String EXTRA_LEGACY_STATUS = "android.content.pm.extra.LEGACY_STATUS";
    public static final java.lang.String EXTRA_OTHER_PACKAGE_NAME = "android.content.pm.extra.OTHER_PACKAGE_NAME";
    public static final java.lang.String EXTRA_PACKAGE_NAME = "android.content.pm.extra.PACKAGE_NAME";
    public static final java.lang.String EXTRA_PACKAGE_NAMES = "android.content.pm.extra.PACKAGE_NAMES";
    public static final java.lang.String EXTRA_PRE_APPROVAL = "android.content.pm.extra.PRE_APPROVAL";
    public static final java.lang.String EXTRA_RESOLVED_BASE_PATH = "android.content.pm.extra.RESOLVED_BASE_PATH";
    public static final java.lang.String EXTRA_SESSION = "android.content.pm.extra.SESSION";
    public static final java.lang.String EXTRA_SESSION_ID = "android.content.pm.extra.SESSION_ID";
    public static final java.lang.String EXTRA_STATUS = "android.content.pm.extra.STATUS";
    public static final java.lang.String EXTRA_STATUS_MESSAGE = "android.content.pm.extra.STATUS_MESSAGE";
    public static final java.lang.String EXTRA_STORAGE_PATH = "android.content.pm.extra.STORAGE_PATH";
    public static final java.lang.String EXTRA_UNARCHIVE_ALL_USERS = "android.content.pm.extra.UNARCHIVE_ALL_USERS";
    public static final java.lang.String EXTRA_UNARCHIVE_ID = "android.content.pm.extra.UNARCHIVE_ID";
    public static final java.lang.String EXTRA_UNARCHIVE_PACKAGE_NAME = "android.content.pm.extra.UNARCHIVE_PACKAGE_NAME";
    public static final java.lang.String EXTRA_UNARCHIVE_STATUS = "android.content.pm.extra.UNARCHIVE_STATUS";
    public static final java.lang.String EXTRA_WARNINGS = "android.content.pm.extra.WARNINGS";
    public static final int LOCATION_DATA_APP = 0;
    public static final int LOCATION_MEDIA_DATA = 2;
    public static final int LOCATION_MEDIA_OBB = 1;
    public static final int PACKAGE_SOURCE_DOWNLOADED_FILE = 4;
    public static final int PACKAGE_SOURCE_LOCAL_FILE = 3;
    public static final int PACKAGE_SOURCE_OTHER = 1;
    public static final int PACKAGE_SOURCE_STORE = 2;
    public static final int PACKAGE_SOURCE_UNSPECIFIED = 0;
    public static final int REASON_CONFIRM_PACKAGE_CHANGE = 0;
    public static final int REASON_OWNERSHIP_CHANGED = 1;
    public static final int REASON_REMIND_OWNERSHIP = 2;
    public static final int STATUS_FAILURE = 1;
    public static final int STATUS_FAILURE_ABORTED = 3;
    public static final int STATUS_FAILURE_BLOCKED = 2;
    public static final int STATUS_FAILURE_CONFLICT = 5;
    public static final int STATUS_FAILURE_INCOMPATIBLE = 7;
    public static final int STATUS_FAILURE_INVALID = 4;
    public static final int STATUS_FAILURE_STORAGE = 6;
    public static final int STATUS_FAILURE_TIMEOUT = 8;
    public static final int STATUS_PENDING_STREAMING = -2;
    public static final int STATUS_PENDING_USER_ACTION = -1;
    public static final int STATUS_SUCCESS = 0;
    public static final int UNARCHIVAL_ERROR_INSTALLER_DISABLED = 4;
    public static final int UNARCHIVAL_ERROR_INSTALLER_UNINSTALLED = 5;
    public static final int UNARCHIVAL_ERROR_INSUFFICIENT_STORAGE = 2;
    public static final int UNARCHIVAL_ERROR_NO_CONNECTIVITY = 3;
    public static final int UNARCHIVAL_ERROR_USER_ACTION_NEEDED = 1;
    public static final int UNARCHIVAL_GENERIC_ERROR = 100;
    public static final int UNARCHIVAL_OK = 0;
    public static final int UNARCHIVAL_STATUS_UNSET = -1;
    public void abandonSession(int p0) { huskAbandon(p0); }
    public void addSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0) { huskRegisterCallback(p0, null); }
    public void addSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0, android.os.Handler p1) { huskRegisterCallback(p0, p1); }
    public void checkInstallConstraints(java.util.List p0, android.content.pm.PackageInstaller.InstallConstraints p1, java.util.concurrent.Executor p2, java.util.function.Consumer p3) {}
    public void commitSessionAfterInstallConstraintsAreMet(int p0, android.content.IntentSender p1, android.content.pm.PackageInstaller.InstallConstraints p2, long p3) {}
    public int createSession(android.content.pm.PackageInstaller.SessionParams p0) { return huskCreateSession(p0); }
    public android.content.pm.PackageInstaller.SessionInfo getActiveStagedSession() { return null; }
    public java.util.List getActiveStagedSessions() { return new java.util.ArrayList(); }
    public java.util.List getAllSessions() { return getMySessions(); }
    public int getDeveloperVerificationPolicy() { return (huskFill.get("DeveloperVerificationPolicy") instanceof Integer ? (Integer) huskFill.get("DeveloperVerificationPolicy") : 0); }
    public java.lang.String getDeveloperVerificationPolicyDelegatePackage() { return null; }
    public android.content.ComponentName getDeveloperVerificationServiceProvider() { return null; }
    public android.content.pm.PackageInstaller.DeveloperVerificationUserConfirmationInfo getDeveloperVerificationUserConfirmationInfo(int p0) { return null; }
    public android.content.pm.PackageInstaller.SessionInfo getSessionInfo(int p0) { HuskSession s = huskSession(p0); return s != null ? huskSessionInfo(s) : null; }
    public java.util.List getStagedSessions() { return new java.util.ArrayList(); }
    public void installExistingPackage(java.lang.String p0, int p1, android.content.IntentSender p2) { boolean ok = PackageManager.knownPackage(p0); deliverStatus(p2, ok ? STATUS_SUCCESS : STATUS_FAILURE_INVALID, p0, ok ? null : "Package " + p0 + " is not installed", -1); }
    public void installPackageArchived(android.content.pm.ArchivedPackageInfo p0, android.content.pm.PackageInstaller.SessionParams p1, android.content.IntentSender p2) {}
    public android.content.pm.PackageInstaller.Session openSession(int p0) { return huskOpenSession(p0); }
    public android.content.pm.PackageInstaller.InstallInfo readInstallInfo(android.os.ParcelFileDescriptor p0, java.lang.String p1, int p2) { return null; }
    public android.content.pm.PackageInstaller.InstallInfo readInstallInfo(java.io.File p0, int p1) { return null; }
    public void registerSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0) { huskRegisterCallback(p0, null); }
    public void registerSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0, android.os.Handler p1) { huskRegisterCallback(p0, p1); }
    public void removeSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0) { huskUnregisterCallback(p0); }
    public void reportUnarchivalState(android.content.pm.PackageInstaller.UnarchivalState p0) {}
    public void reportUnarchivalStatus(int p0, int p1, long p2, android.app.PendingIntent p3) {}
    public void requestArchive(java.lang.String p0, android.content.IntentSender p1) {}
    public void requestUnarchive(java.lang.String p0, android.content.IntentSender p1) {}
    public boolean setDeveloperVerificationPolicy(int p0) { return false; }
    public void setDeveloperVerificationUserResponse(int p0, int p1) {}
    public void setPermissionsResult(int p0, boolean p1) {}
    public void uninstall(android.content.pm.VersionedPackage p0, int p1, android.content.IntentSender p2) { huskUninstall(p0 != null ? p0.getPackageName() : null, p2); }
    public void uninstall(android.content.pm.VersionedPackage p0, android.content.IntentSender p1) { huskUninstall(p0 != null ? p0.getPackageName() : null, p1); }
    public void uninstall(java.lang.String p0, int p1, android.content.IntentSender p2) { huskUninstall(p0, p2); }
    public void uninstall(java.lang.String p0, android.content.IntentSender p1) { huskUninstall(p0, p1); }
    public void uninstallExistingPackage(java.lang.String p0, android.content.IntentSender p1) { huskUninstall(p0, p1); }
    public void unregisterSessionCallback(android.content.pm.PackageInstaller.SessionCallback p0) { huskUnregisterCallback(p0); }
    public void updateSessionAppIcon(int p0, android.graphics.Bitmap p1) { HuskSession s = huskSession(p0); if (s != null && s.params != null) s.params.appIcon = p1; }
    public void updateSessionAppLabel(int p0, java.lang.CharSequence p1) { HuskSession s = huskSession(p0); if (s != null && s.params != null) s.params.appLabel = p1 != null ? p1.toString() : null; }
    public void waitForInstallConstraints(java.util.List p0, android.content.pm.PackageInstaller.InstallConstraints p1, android.content.IntentSender p2, long p3) {}
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static final class DeveloperVerificationUserConfirmationInfo implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public static final int DEVELOPER_VERIFICATION_USER_ACTION_NEEDED_REASON_DEVELOPER_BLOCKED = 2;
        public static final int DEVELOPER_VERIFICATION_USER_ACTION_NEEDED_REASON_LITE_VERIFICATION = 3;
        public static final int DEVELOPER_VERIFICATION_USER_ACTION_NEEDED_REASON_NETWORK_UNAVAILABLE = 1;
        public static int DEVELOPER_VERIFICATION_USER_ACTION_NEEDED_REASON_UNKNOWN;
        public DeveloperVerificationUserConfirmationInfo(int p0, int p1) {}
        public int describeContents() { return 0; }
        public int getUserActionNeededReason() { return (huskProps.get("UserActionNeededReason") instanceof Integer ? (Integer) huskProps.get("UserActionNeededReason") : 0); }
        public int getVerificationPolicy() { return (huskProps.get("VerificationPolicy") instanceof Integer ? (Integer) huskProps.get("VerificationPolicy") : 0); }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        DeveloperVerificationUserConfirmationInfo() { this((int) 0, (int) 0); }
    }
    public static final class InstallConstraints implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public static android.content.pm.PackageInstaller.InstallConstraints GENTLE_UPDATE;
        public InstallConstraints(boolean p0, boolean p1, boolean p2, boolean p3, boolean p4) {}
        public int describeContents() { return 0; }
        public boolean isAppNotForegroundRequired() { return (huskProps.get("AppNotForegroundRequired") instanceof Boolean ? (Boolean) huskProps.get("AppNotForegroundRequired") : false); }
        public boolean isAppNotInteractingRequired() { return (huskProps.get("AppNotInteractingRequired") instanceof Boolean ? (Boolean) huskProps.get("AppNotInteractingRequired") : false); }
        public boolean isAppNotTopVisibleRequired() { return (huskProps.get("AppNotTopVisibleRequired") instanceof Boolean ? (Boolean) huskProps.get("AppNotTopVisibleRequired") : false); }
        public boolean isDeviceIdleRequired() { return (huskProps.get("DeviceIdleRequired") instanceof Boolean ? (Boolean) huskProps.get("DeviceIdleRequired") : false); }
        public boolean isNotInCallRequired() { return (huskProps.get("NotInCallRequired") instanceof Boolean ? (Boolean) huskProps.get("NotInCallRequired") : false); }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        InstallConstraints() { this((boolean) false, (boolean) false, (boolean) false, (boolean) false, (boolean) false); }
        public static final class Builder {
            private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
            public Builder() {}
            public android.content.pm.PackageInstaller.InstallConstraints build() { android.content.pm.PackageInstaller.InstallConstraints x = new android.content.pm.PackageInstaller.InstallConstraints(); x.huskProps.putAll(huskProps); return x; }
            public android.content.pm.PackageInstaller.InstallConstraints.Builder setAppNotForegroundRequired() { return this; }
            public android.content.pm.PackageInstaller.InstallConstraints.Builder setAppNotInteractingRequired() { return this; }
            public android.content.pm.PackageInstaller.InstallConstraints.Builder setAppNotTopVisibleRequired() { return this; }
            public android.content.pm.PackageInstaller.InstallConstraints.Builder setDeviceIdleRequired() { return this; }
            public android.content.pm.PackageInstaller.InstallConstraints.Builder setNotInCallRequired() { return this; }
        }
    }
    public static final class InstallConstraintsResult implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public InstallConstraintsResult(boolean p0) {}
        public boolean areAllConstraintsSatisfied() { return false; }
        public int describeContents() { return 0; }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        InstallConstraintsResult() { this((boolean) false); }
    }
    public static class InstallInfo {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public long calculateInstalledSize(android.content.pm.PackageInstaller.SessionParams p0) { return 0L; }
        public long calculateInstalledSize(android.content.pm.PackageInstaller.SessionParams p0, android.os.ParcelFileDescriptor p1) { return 0L; }
        public int getInstallLocation() { return (huskProps.get("InstallLocation") instanceof Integer ? (Integer) huskProps.get("InstallLocation") : 0); }
        public java.lang.String getPackageName() { return (java.lang.String) huskProps.get("PackageName"); }
        protected InstallInfo() {}
    }
    public static class PackageParsingException extends java.lang.Exception {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public PackageParsingException(int p0, java.lang.String p1) { super(); }
        public int getErrorCode() { return (huskProps.get("ErrorCode") instanceof Integer ? (Integer) huskProps.get("ErrorCode") : 0); }
        PackageParsingException() { this((int) 0, (java.lang.String) null); }
    }
    public static final class PreapprovalDetails implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public int describeContents() { return 0; }
        public android.graphics.Bitmap getIcon() { return (android.graphics.Bitmap) huskProps.get("Icon"); }
        public java.lang.CharSequence getLabel() { return (java.lang.CharSequence) huskProps.get("Label"); }
        public java.lang.String getPackageName() { return (java.lang.String) huskProps.get("PackageName"); }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        public static final class Builder {
            private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
            public Builder() {}
            public android.content.pm.PackageInstaller.PreapprovalDetails build() { android.content.pm.PackageInstaller.PreapprovalDetails x = new android.content.pm.PackageInstaller.PreapprovalDetails(); x.huskProps.putAll(huskProps); return x; }
            public android.content.pm.PackageInstaller.PreapprovalDetails.Builder setIcon(android.graphics.Bitmap p0) { huskProps.put("Icon", p0); return this; }
            public android.content.pm.PackageInstaller.PreapprovalDetails.Builder setLabel(java.lang.CharSequence p0) { huskProps.put("Label", p0); return this; }
            public android.content.pm.PackageInstaller.PreapprovalDetails.Builder setPackageName(java.lang.String p0) { huskProps.put("PackageName", p0); return this; }
        }
    }
    public static class Session implements java.io.Closeable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        protected android.content.pm.IPackageInstallerSession mSession;
        public Session(android.content.pm.IPackageInstallerSession p0) { mSession = p0; }
        private HuskSession state() {
            if (mSession instanceof IPackageInstallerSession.Local) return huskSession(((IPackageInstallerSession.Local) mSession).sessionId());
            return null;
        }
        private int id() { HuskSession s = state(); return s != null ? s.id : -1; }
        public void abandon() { try { if (mSession != null) mSession.abandon(); } catch (Exception e) {} }
        public void addChildSessionId(int p0) {}
        public void addFile(int p0, java.lang.String p1, long p2, byte[] p3, byte[] p4) {}
        public void addProgress(float p0) { HuskSession s = state(); if (s != null) { s.progress = Math.max(0f, Math.min(1f, s.progress + p0)); notifyProgress(s.id, s.progress); } }
        public void close() { try { if (mSession != null) mSession.close(); } catch (Exception e) {} }
        public void commit(android.content.IntentSender p0) {
            try { if (mSession != null) mSession.commit(p0 != null ? p0.getTarget() : null, false); }
            catch (Exception e) { deliverStatus(p0, STATUS_FAILURE, null, String.valueOf(e), id()); }
        }
        public void commitTransferred(android.content.IntentSender p0) { commit(p0); }
        public void fsync(java.io.OutputStream p0) {
            try {
                if (p0 instanceof java.io.FileOutputStream) ((java.io.FileOutputStream) p0).getFD().sync();
                else if (p0 != null) p0.flush();
            } catch (Exception e) {}
        }
        public android.os.PersistableBundle getAppMetadata() { return (android.os.PersistableBundle) huskProps.get("AppMetadata"); }
        public int[] getChildSessionIds() { return new int[0]; }
        public android.content.pm.DataLoaderParams getDataLoaderParams() { return (android.content.pm.DataLoaderParams) huskProps.get("DataLoaderParams"); }
        public int getInstallFlags() { HuskSession s = state(); return s != null && s.params != null ? s.params.installFlags : 0; }
        public java.lang.String[] getNames() {
            try { String[] n = mSession != null ? mSession.getNames() : null; if (n != null) return n; } catch (Exception e) {}
            return new String[0];
        }
        public int getParentSessionId() { return SessionInfo.INVALID_ID; }
        public java.util.Set getPreVerifiedDomains() { return (huskProps.get("PreVerifiedDomains") != null ? (java.util.Set) huskProps.get("PreVerifiedDomains") : new java.util.HashSet()); }
        public boolean isApplicationEnabledSettingPersistent() { return (huskProps.get("ApplicationEnabledSettingPersistent") instanceof Boolean ? (Boolean) huskProps.get("ApplicationEnabledSettingPersistent") : false); }
        public boolean isMultiPackage() { HuskSession s = state(); return s != null && s.params != null && s.params.isMultiPackage; }
        public boolean isRequestUpdateOwnership() { return (huskProps.get("RequestUpdateOwnership") instanceof Boolean ? (Boolean) huskProps.get("RequestUpdateOwnership") : false); }
        public boolean isStaged() { HuskSession s = state(); return s != null && s.params != null && s.params.isStaged; }
        public java.io.InputStream openRead(java.lang.String p0) {
            try {
                android.os.ParcelFileDescriptor pfd = mSession != null ? mSession.openRead(p0) : null;
                if (pfd != null) return new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd);
            } catch (Exception e) {}
            throw new IllegalStateException("No file " + p0 + " in the session");
        }
        public java.io.OutputStream openWrite(java.lang.String p0, long p1, long p2) {
            try {
                android.os.ParcelFileDescriptor pfd = mSession != null ? mSession.openWrite(p0, p1, p2) : null;
                if (pfd != null) return new android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd);
            } catch (Exception e) { throw new IllegalStateException("openWrite failed: " + e); }
            throw new IllegalStateException("The session is not open");
        }
        public void removeChildSessionId(int p0) {}
        public void removeFile(int p0, java.lang.String p1) {}
        public void removeSplit(java.lang.String p0) { HuskSession s = state(); if (s != null) synchronized (s) { java.io.File f = s.files.remove(p0); if (f != null) f.delete(); } }
        public void requestChecksums(java.lang.String p0, int p1, java.util.List p2, java.util.concurrent.Executor p3, android.content.pm.PackageManager.OnChecksumsReadyListener p4) {}
        public void requestUserPreapproval(android.content.pm.PackageInstaller.PreapprovalDetails p0, android.content.IntentSender p1) {
            /* Preapproval is a user-action prompt on the platform; here the install is already
               user-initiated (the file manager asked), so it is granted through the same status path. */
            deliverStatus(p1, STATUS_SUCCESS, p0 != null ? p0.getPackageName() : null, null, id());
        }
        public void setAppMetadata(android.os.PersistableBundle p0) { huskProps.put("AppMetadata", p0); }
        public void setChecksums(java.lang.String p0, java.util.List p1, byte[] p2) {}
        public void setPreVerifiedDomains(java.util.Set p0) { huskProps.put("PreVerifiedDomains", p0); }
        public void setProgress(float p0) { HuskSession s = state(); if (s != null) { s.progress = Math.max(0f, Math.min(1f, p0)); notifyProgress(s.id, s.progress); } huskProps.put("Progress", Float.valueOf(p0)); }
        public void setStagingProgress(float p0) { setProgress(p0); }
        public void stageViaHardLink(java.lang.String p0) {}
        public void transfer(java.lang.String p0) {}
        public void write(java.lang.String p0, long p1, long p2, android.os.ParcelFileDescriptor p3) {
            try { if (mSession != null) mSession.write(p0, p1, p2, p3); } catch (Exception e) { throw new IllegalStateException("write failed: " + e); }
        }
        Session() { this((android.content.pm.IPackageInstallerSession) null); }
    }
    public static class SessionParams implements android.os.Parcelable {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.os.Parcelable.Creator CREATOR;
        public static final int MAX_PACKAGE_NAME_LENGTH = 255;
        public static final int MAX_PERMISSION_STATES_SIZE = 16384;
        public static final int MAX_URI_LENGTH = 2048;
        public static final int MODE_FULL_INSTALL = 1;
        public static final int MODE_INHERIT_EXISTING = 2;
        public static final int MODE_INVALID = -1;
        public static final int PERMISSION_STATE_DEFAULT = 0;
        public static final int PERMISSION_STATE_DENIED = 2;
        public static final int PERMISSION_STATE_GRANTED = 1;
        public static java.util.Set RESTRICTED_PERMISSIONS_ALL;
        public static final int UID_UNKNOWN = -1;
        public static final int USER_ACTION_NOT_REQUIRED = 2;
        public static final int USER_ACTION_REQUIRED = 1;
        public static int USER_ACTION_UNSPECIFIED;
        public java.lang.String abiOverride;
        public android.graphics.Bitmap appIcon;
        public long appIconLastModified;
        public java.lang.String appLabel;
        public java.lang.String appPackageName;
        public boolean applicationEnabledSettingPersistent;
        public int autoRevokePermissionsMode;
        public android.content.pm.DataLoaderParams dataLoaderParams;
        public int developmentInstallFlags;
        public java.lang.String dexoptCompilerFilter;
        public android.os.PersistableBundle extensionParams;
        public boolean forceQueryableOverride;
        public boolean forceVerification;
        public int installFlags;
        public int installLocation;
        public int installReason;
        public int installScenario;
        public java.lang.String installerPackageName;
        public boolean isAutoInstallDependenciesEnabled;
        public boolean isMultiPackage;
        public boolean isStaged;
        public int mode;
        public int originatingUid;
        public android.net.Uri originatingUri;
        public int packageSource;
        public android.net.Uri referrerUri;
        public int requireUserAction;
        public long requiredInstalledVersionCode;
        public int rollbackDataPolicy;
        public int rollbackImpactLevel;
        public long rollbackLifetimeMillis;
        public long sizeBytes;
        public int unarchiveId;
        public java.lang.String volumeUuid;
        public java.util.List whitelistedRestrictedPermissions;
        public SessionParams(int p0) { mode = p0; }
        public SessionParams(android.os.Parcel p0) {}
        public boolean areHiddenOptionsSet() { return false; }
        public android.content.pm.PackageInstaller.SessionParams copy() { SessionParams c = new SessionParams(mode); c.appPackageName = appPackageName; c.appLabel = appLabel; c.appIcon = appIcon; c.sizeBytes = sizeBytes; c.installLocation = installLocation; c.installReason = installReason; c.installScenario = installScenario; c.originatingUid = originatingUid; c.originatingUri = originatingUri; c.referrerUri = referrerUri; c.packageSource = packageSource; c.requireUserAction = requireUserAction; c.isMultiPackage = isMultiPackage; c.isStaged = isStaged; c.installerPackageName = installerPackageName; return c; }
        public int describeContents() { return 0; }
        public boolean getEnableRollback() { return (huskProps.get("EnableRollback") instanceof Boolean ? (Boolean) huskProps.get("EnableRollback") : false); }
        public java.lang.String[] getLegacyGrantedRuntimePermissions() { return (java.lang.String[]) huskProps.get("LegacyGrantedRuntimePermissions"); }
        public android.util.ArrayMap getPermissionStates() { return (android.util.ArrayMap) huskProps.get("PermissionStates"); }
        public void setAllocateAggressive(boolean p0) { huskProps.put("AllocateAggressive", Boolean.valueOf(p0)); }
        public void setAllowDowngrade(boolean p0) { huskProps.put("AllowDowngrade", Boolean.valueOf(p0)); }
        public void setAppIcon(android.graphics.Bitmap p0) { appIcon = p0; }
        public void setAppLabel(java.lang.CharSequence p0) { appLabel = p0 != null ? p0.toString() : null; }
        public void setAppPackageName(java.lang.String p0) { appPackageName = p0; }
        public void setApplicationEnabledSettingPersistent() { applicationEnabledSettingPersistent = true; }
        public void setAutoInstallDependenciesEnabled(boolean p0) { huskProps.put("AutoInstallDependenciesEnabled", Boolean.valueOf(p0)); }
        public void setAutoRevokePermissionsMode(boolean p0) { huskProps.put("AutoRevokePermissionsMode", Boolean.valueOf(p0)); }
        public void setDataLoaderParams(android.content.pm.DataLoaderParams p0) { huskProps.put("DataLoaderParams", p0); }
        public void setDexoptCompilerFilter(java.lang.String p0) { huskProps.put("DexoptCompilerFilter", p0); }
        public void setDontKillApp(boolean p0) { huskProps.put("DontKillApp", Boolean.valueOf(p0)); }
        public void setEnableRollback(boolean p0) { huskProps.put("EnableRollback", Boolean.valueOf(p0)); }
        public void setEnableRollback(boolean p0, int p1) {}
        public void setExtensionParams(android.os.PersistableBundle p0) { huskProps.put("ExtensionParams", p0); }
        public void setForceQueryable() {}
        public void setForceVerification() {}
        public void setGrantedRuntimePermissions(java.lang.String[] p0) { huskProps.put("GrantedRuntimePermissions", p0); }
        public void setInstallAsApex() {}
        public void setInstallAsInstantApp(boolean p0) { huskProps.put("InstallAsInstantApp", Boolean.valueOf(p0)); }
        public void setInstallAsVirtualPreload() {}
        public void setInstallFlagAllowTest() {}
        public void setInstallFlagsForcePermissionPrompt() {}
        public void setInstallLocation(int p0) { installLocation = p0; }
        public void setInstallReason(int p0) { installReason = p0; }
        public void setInstallScenario(int p0) { installScenario = p0; }
        public void setInstallerPackageName(java.lang.String p0) { installerPackageName = p0; }
        public void setMultiPackage() { isMultiPackage = true; }
        public void setOriginatingUid(int p0) { originatingUid = p0; }
        public void setOriginatingUri(android.net.Uri p0) { originatingUri = p0; }
        public void setPackageSource(int p0) { packageSource = p0; }
        public android.content.pm.PackageInstaller.SessionParams setPermissionState(java.lang.String p0, int p1) { return this; }
        public void setPermissionStates(java.util.Collection p0, java.util.Collection p1) {}
        public void setReferrerUri(android.net.Uri p0) { referrerUri = p0; }
        public void setRequestDowngrade(boolean p0) { huskProps.put("RequestDowngrade", Boolean.valueOf(p0)); }
        public void setRequestUpdateOwnership(boolean p0) { huskProps.put("RequestUpdateOwnership", Boolean.valueOf(p0)); }
        public void setRequireUserAction(int p0) { requireUserAction = p0; }
        public void setRequiredInstalledVersionCode(long p0) { requiredInstalledVersionCode = p0; }
        public void setRollbackImpactLevel(int p0) { rollbackImpactLevel = p0; }
        public void setRollbackLifetimeMillis(long p0) { rollbackLifetimeMillis = p0; }
        public void setSize(long p0) { sizeBytes = p0; }
        public void setStaged() { isStaged = true; }
        public void setUnarchiveId(int p0) { unarchiveId = p0; }
        public void setWhitelistedRestrictedPermissions(java.util.Set p0) { huskProps.put("WhitelistedRestrictedPermissions", p0); }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        SessionParams() { this((int) 0); }
    }
    public static final class UnarchivalState {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static android.content.pm.PackageInstaller.UnarchivalState createGenericErrorState(int p0) { return new UnarchivalState(); }
        public static android.content.pm.PackageInstaller.UnarchivalState createInsufficientStorageState(int p0, long p1, android.app.PendingIntent p2) { return new UnarchivalState(); }
        public static android.content.pm.PackageInstaller.UnarchivalState createNoConnectivityState(int p0) { return new UnarchivalState(); }
        public static android.content.pm.PackageInstaller.UnarchivalState createOkState(int p0) { return new UnarchivalState(); }
        public static android.content.pm.PackageInstaller.UnarchivalState createUserActionRequiredState(int p0, android.app.PendingIntent p1) { return new UnarchivalState(); }
        protected UnarchivalState() {}
    }
    // ---- end of generated nested classes
}
