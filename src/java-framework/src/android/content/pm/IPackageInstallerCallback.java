package android.content.pm;
/** Install-session events (hidden API): registered through IPackageInstaller.registerCallback. */
public interface IPackageInstallerCallback extends android.os.IInterface {
    void onSessionCreated(int sessionId) throws android.os.RemoteException;
    void onSessionBadgingChanged(int sessionId) throws android.os.RemoteException;
    void onSessionActiveChanged(int sessionId, boolean active) throws android.os.RemoteException;
    void onSessionProgressChanged(int sessionId, float progress) throws android.os.RemoteException;
    void onSessionFinished(int sessionId, boolean success) throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IPackageInstallerCallback {
        public Stub() {}
        public static IPackageInstallerCallback asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageInstallerCallback) return (IPackageInstallerCallback) obj;
            return new IPackageInstallerCallback() {
                public android.os.IBinder asBinder() { return obj; }
                public void onSessionCreated(int sessionId) {}
                public void onSessionBadgingChanged(int sessionId) {}
                public void onSessionActiveChanged(int sessionId, boolean active) {}
                public void onSessionProgressChanged(int sessionId, float progress) {}
                public void onSessionFinished(int sessionId, boolean success) {}
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public void onSessionCreated(int sessionId) {}
        public void onSessionBadgingChanged(int sessionId) {}
        public void onSessionActiveChanged(int sessionId, boolean active) {}
        public void onSessionProgressChanged(int sessionId, float progress) {}
        public void onSessionFinished(int sessionId, boolean success) {}
    }
}
