package android.content.pm;
import android.content.Intent;
/** The package manager's binder interface, as hidden-API callers reach it (MT管理器 drives
 * installs through it). One process here: asInterface hands back a local implementation
 * backed by PackageManager itself. */
public interface IPackageManager extends android.os.IInterface {
    IPackageInstaller getPackageInstaller() throws android.os.RemoteException;
    boolean isPackageAvailable(String packageName, int userId) throws android.os.RemoteException;
    PackageInfo getPackageInfo(String packageName, long flags, int userId) throws android.os.RemoteException;
    ApplicationInfo getApplicationInfo(String packageName, long flags, int userId) throws android.os.RemoteException;
    int getPackageUid(String packageName, long flags, int userId) throws android.os.RemoteException;
    String[] getPackagesForUid(int uid) throws android.os.RemoteException;
    ResolveInfo resolveIntent(Intent intent, String resolvedType, long flags, int userId) throws android.os.RemoteException;
    java.util.List<ResolveInfo> queryIntentActivities(Intent intent, String resolvedType, long flags, int userId) throws android.os.RemoteException;

    /** The package manager in this process. */
    final class Local extends Stub {
        @Override public IPackageInstaller getPackageInstaller() { return new IPackageInstaller.Local(); }
        @Override public boolean isPackageAvailable(String packageName, int userId) { return PackageManager.knownPackage(packageName); }
        @Override public PackageInfo getPackageInfo(String packageName, long flags, int userId) {
            try { return PackageManager.self().getPackageInfo(packageName, (int) flags); } catch (Exception e) { return null; }
        }
        @Override public ApplicationInfo getApplicationInfo(String packageName, long flags, int userId) {
            try { return PackageManager.self().getApplicationInfo(packageName, (int) flags); } catch (Exception e) { return null; }
        }
        @Override public int getPackageUid(String packageName, long flags, int userId) {
            try { return PackageManager.self().getPackageUid(packageName, (int) flags); } catch (Exception e) { return -1; }
        }
        @Override public String[] getPackagesForUid(int uid) { return PackageManager.self().getPackagesForUid(uid); }
        @Override public ResolveInfo resolveIntent(Intent intent, String resolvedType, long flags, int userId) {
            return PackageManager.self().resolveActivity(intent, (int) flags);
        }
        @Override public java.util.List<ResolveInfo> queryIntentActivities(Intent intent, String resolvedType, long flags, int userId) {
            return PackageManager.self().queryIntentActivities(intent, (int) flags);
        }
    }

    abstract class Stub extends android.os.Binder implements IPackageManager {
        public Stub() {}
        public static IPackageManager asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageManager) return (IPackageManager) obj;
            return new Local() { @Override public android.os.IBinder asBinder() { return obj; } };
        }
        public android.os.IBinder asBinder() { return this; }
        public IPackageInstaller getPackageInstaller() { return new IPackageInstaller.Local(); }
        public boolean isPackageAvailable(String packageName, int userId) { return PackageManager.knownPackage(packageName); }
        public PackageInfo getPackageInfo(String packageName, long flags, int userId) { return null; }
        public ApplicationInfo getApplicationInfo(String packageName, long flags, int userId) { return null; }
        public int getPackageUid(String packageName, long flags, int userId) { return -1; }
        public String[] getPackagesForUid(int uid) { return null; }
        public ResolveInfo resolveIntent(Intent intent, String resolvedType, long flags, int userId) { return null; }
        public java.util.List<ResolveInfo> queryIntentActivities(Intent intent, String resolvedType, long flags, int userId) { return new java.util.ArrayList<>(); }
    }
}
