package android.app;
/** Completion callback for an intent send (binder interface; inert locally). */
public interface IIntentReceiver extends android.os.IInterface {
    void performReceive(android.content.Intent intent, int resultCode, String data,
                        android.os.Bundle extras, boolean ordered, boolean sticky, int sendingUser)
            throws android.os.RemoteException;

    abstract class Stub extends android.os.Binder implements IIntentReceiver {
        public Stub() {}
        public static IIntentReceiver asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IIntentReceiver) return (IIntentReceiver) obj;
            return new IIntentReceiver() {
                public android.os.IBinder asBinder() { return obj; }
                public void performReceive(android.content.Intent i, int rc, String d,
                                           android.os.Bundle e, boolean o, boolean s, int u) {}
            };
        }
        public android.os.IBinder asBinder() { return this; }
        public void performReceive(android.content.Intent i, int rc, String d,
                                   android.os.Bundle e, boolean o, boolean s, int u)
                throws android.os.RemoteException {}
    }
}
