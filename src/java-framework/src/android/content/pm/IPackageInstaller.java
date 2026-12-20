package android.content.pm;
/** The package installer's binder interface (hidden API; MT管理器 opens install sessions
 * through it). Sessions here accept writes and report nothing installed. */
public interface IPackageInstaller extends android.os.IInterface {
    IPackageInstallerSession openSession(int sessionId) throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IPackageInstaller {
        public Stub() {}
        public static IPackageInstaller asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageInstaller) return (IPackageInstaller) obj;
            return new IPackageInstaller() {
                public android.os.IBinder asBinder() { return obj; }
                public IPackageInstallerSession openSession(int id) { return IPackageInstallerSession.Stub.asInterface(obj); }
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public IPackageInstallerSession openSession(int id) { return IPackageInstallerSession.Stub.asInterface(this); }
    }
}
