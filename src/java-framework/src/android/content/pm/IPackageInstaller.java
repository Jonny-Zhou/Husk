package android.content.pm;
/** The package installer's binder interface (hidden API; MT管理器 opens install sessions
 * through it). The local implementation is PackageInstaller's own session machinery. */
public interface IPackageInstaller extends android.os.IInterface {
    int createSession(PackageInstaller.SessionParams params, String installerPackageName, int userId) throws android.os.RemoteException;
    IPackageInstallerSession openSession(int sessionId) throws android.os.RemoteException;
    PackageInstaller.SessionInfo getSessionInfo(int sessionId) throws android.os.RemoteException;
    java.util.List<PackageInstaller.SessionInfo> getAllSessions(int userId) throws android.os.RemoteException;
    java.util.List<PackageInstaller.SessionInfo> getMySessions(String installerPackageName, int userId) throws android.os.RemoteException;
    void abandonSession(int sessionId) throws android.os.RemoteException;
    void uninstall(VersionedPackage versionedPackage, String installerPackageName, int userId, android.content.IntentSender statusReceiver) throws android.os.RemoteException;
    void installExistingPackage(String packageName, int installReason, int userId, android.content.IntentSender statusReceiver) throws android.os.RemoteException;
    void registerCallback(IPackageInstallerCallback callback, int userId) throws android.os.RemoteException;
    void unregisterCallback(IPackageInstallerCallback callback) throws android.os.RemoteException;

    /** The installer in this process. */
    class Local extends Stub {
        @Override public int createSession(PackageInstaller.SessionParams params, String installerPackageName, int userId) {
            if (params != null && params.appPackageName == null && installerPackageName != null) { /* the target stays the params' own */ }
            return PackageInstaller.huskCreateSession(params);
        }
        @Override public IPackageInstallerSession openSession(int sessionId) throws android.os.RemoteException {
            if (PackageInstaller.huskSession(sessionId) == null) throw new android.os.RemoteException("Session " + sessionId + " does not exist");
            return new IPackageInstallerSession.Local(sessionId);
        }
        @Override public PackageInstaller.SessionInfo getSessionInfo(int sessionId) {
            PackageInstaller.HuskSession s = PackageInstaller.huskSession(sessionId);
            return s != null ? PackageInstaller.huskSessionInfo(s) : null;
        }
        @Override public java.util.List<PackageInstaller.SessionInfo> getAllSessions(int userId) {
            java.util.ArrayList<PackageInstaller.SessionInfo> out = new java.util.ArrayList<>();
            for (PackageInstaller.HuskSession s : PackageInstaller.huskSessions()) out.add(PackageInstaller.huskSessionInfo(s));
            return out;
        }
        @Override public java.util.List<PackageInstaller.SessionInfo> getMySessions(String installerPackageName, int userId) { return getAllSessions(userId); }
        @Override public void abandonSession(int sessionId) { PackageInstaller.huskAbandon(sessionId); }
        @Override public void uninstall(VersionedPackage versionedPackage, String installerPackageName, int userId, android.content.IntentSender statusReceiver) {
            PackageInstaller.huskUninstall(versionedPackage != null ? versionedPackage.getPackageName() : null, statusReceiver);
        }
        @Override public void installExistingPackage(String packageName, int installReason, int userId, android.content.IntentSender statusReceiver) {
            boolean ok = PackageManager.knownPackage(packageName);
            PackageInstaller.deliverStatus(statusReceiver, ok ? PackageInstaller.STATUS_SUCCESS : PackageInstaller.STATUS_FAILURE_INVALID,
                packageName, ok ? null : "Package " + packageName + " is not installed", -1);
        }
        @Override public void registerCallback(IPackageInstallerCallback callback, int userId) { PackageInstaller.huskRegisterBinderCallback(callback); }
        @Override public void unregisterCallback(IPackageInstallerCallback callback) { PackageInstaller.huskUnregisterBinderCallback(callback); }
    }

    abstract class Stub extends android.os.Binder implements IPackageInstaller {
        public Stub() {}
        public static IPackageInstaller asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageInstaller) return (IPackageInstaller) obj;
            return new Local() { @Override public android.os.IBinder asBinder() { return obj; } };
        }
        public android.os.IBinder asBinder() { return this; }
        public int createSession(PackageInstaller.SessionParams params, String installerPackageName, int userId) { return -1; }
        public IPackageInstallerSession openSession(int sessionId) throws android.os.RemoteException { return null; }
        public PackageInstaller.SessionInfo getSessionInfo(int sessionId) { return null; }
        public java.util.List<PackageInstaller.SessionInfo> getAllSessions(int userId) { return new java.util.ArrayList<>(); }
        public java.util.List<PackageInstaller.SessionInfo> getMySessions(String installerPackageName, int userId) { return new java.util.ArrayList<>(); }
        public void abandonSession(int sessionId) {}
        public void uninstall(VersionedPackage versionedPackage, String installerPackageName, int userId, android.content.IntentSender statusReceiver) {}
        public void installExistingPackage(String packageName, int installReason, int userId, android.content.IntentSender statusReceiver) {}
        public void registerCallback(IPackageInstallerCallback callback, int userId) {}
        public void unregisterCallback(IPackageInstallerCallback callback) {}
    }
}
