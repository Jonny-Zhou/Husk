package android.content;
/** The intent-sender binder interface: package-install status callbacks ride on it
 * (MT管理器 subclasses Stub for its install receiver). Local dispatch: send() is the
 * callback entry point a subclass overrides. */
public interface IIntentSender extends android.os.IInterface {
    void send(int code, Intent intent, int flagsMask, int flagsValues,
              android.app.IIntentReceiver finishedReceiver, String requiredPermission,
              android.os.Bundle options) throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IIntentSender {
        public Stub() {}
        public static IIntentSender asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IIntentSender) return (IIntentSender) obj;
            return new IIntentSender() {
                public android.os.IBinder asBinder() { return obj; }
                public void send(int c, Intent i, int fm, int fv, android.app.IIntentReceiver r,
                                 String p, android.os.Bundle o) {}
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public void send(int c, Intent i, int fm, int fv, android.app.IIntentReceiver r,
                         String p, android.os.Bundle o) throws android.os.RemoteException {}
    }
}
