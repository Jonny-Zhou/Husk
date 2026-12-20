package android.content.pm;
/** The package manager's binder interface, as hidden-API callers reach it (MT管理器 drives
 * installs through it). One process here: asInterface hands back a local implementation. */
public interface IPackageManager extends android.os.IInterface {
    IPackageInstaller getPackageInstaller() throws android.os.RemoteException;
    boolean isPackageAvailable(String packageName, int userId) throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IPackageManager {
        public Stub() {}
        public static IPackageManager asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageManager) return (IPackageManager) obj;
            return new IPackageManager() {
                public android.os.IBinder asBinder() { return obj; }
                public IPackageInstaller getPackageInstaller() { return IPackageInstaller.Stub.asInterface(obj); }
                public boolean isPackageAvailable(String p, int u) { return false; }
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public IPackageInstaller getPackageInstaller() { return IPackageInstaller.Stub.asInterface(this); }
        public boolean isPackageAvailable(String p, int u) { return false; }
    }
}
