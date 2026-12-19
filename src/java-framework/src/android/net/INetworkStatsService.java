package android.net;
/** Hidden network-stats binder interface; present so reflective probes resolve. */
public interface INetworkStatsService extends android.os.IInterface {
    String[] getMobileIfaces();
    abstract class Stub extends android.os.Binder implements INetworkStatsService {
        public Stub() {}
        @Override public android.os.IBinder asBinder() { return this; }
        public static INetworkStatsService asInterface(android.os.IBinder obj) { return null; }
    }
}
