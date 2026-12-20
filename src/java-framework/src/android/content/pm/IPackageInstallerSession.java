package android.content.pm;
/** One package-install session (hidden API). Writes are accepted and discarded; commit
 * reports through the status receiver as a generic failure, so callers take their error
 * path instead of hanging. */
public interface IPackageInstallerSession extends android.os.IInterface {
    void abandon() throws android.os.RemoteException;
    void commit(android.content.IIntentSender statusReceiver) throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IPackageInstallerSession {
        public Stub() {}
        public static IPackageInstallerSession asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageInstallerSession) return (IPackageInstallerSession) obj;
            return new IPackageInstallerSession() {
                public android.os.IBinder asBinder() { return obj; }
                public void abandon() {}
                public void commit(android.content.IIntentSender r) {}
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public void abandon() {}
        public void commit(android.content.IIntentSender r) {}
    }
}
