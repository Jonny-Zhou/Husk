package android.content;
/** Hidden broadcast-receiver binder interface; present so reflective probes resolve. */
public interface IIntentReceiver extends android.os.IInterface {
    void performReceive(Intent intent, int resultCode, String data, android.os.Bundle extras, boolean ordered, boolean sticky, int sendingUser);
    abstract class Stub extends android.os.Binder implements IIntentReceiver {
        public Stub() {}
        @Override public android.os.IBinder asBinder() { return this; }
    }
}
