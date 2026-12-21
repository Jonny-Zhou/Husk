package android.support.v4.content;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;

/** In-process broadcasts (the support library's LocalBroadcastManager, same-process by design). */
public class LocalBroadcastManager {
    private static LocalBroadcastManager sInstance;
    private final Context mAppContext;
    private final List<Object[]> mReceivers = new ArrayList<>();   // {receiver, filter, handler}

    private LocalBroadcastManager(Context context) { mAppContext = context.getApplicationContext(); }

    public static synchronized LocalBroadcastManager getInstance(Context context) {
        if (sInstance == null) sInstance = new LocalBroadcastManager(context);
        return sInstance;
    }

    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        synchronized (mReceivers) { mReceivers.add(new Object[] { receiver, filter, new Handler(Looper.getMainLooper()) }); }
    }
    public void unregisterReceiver(BroadcastReceiver receiver) {
        synchronized (mReceivers) { mReceivers.removeIf(r -> r[0] == receiver); }
    }
    public boolean sendBroadcast(final Intent intent) {
        List<Object[]> copy;
        synchronized (mReceivers) { copy = new ArrayList<>(mReceivers); }
        boolean sent = false;
        for (Object[] r : copy) {
            IntentFilter f = (IntentFilter) r[1];
            if (f == null || f.matchAction(intent.getAction())) {
                final BroadcastReceiver br = (BroadcastReceiver) r[0];
                ((Handler) r[2]).post(() -> br.onReceive(mAppContext, intent));
                sent = true;
            }
        }
        return sent;
    }
    public void sendBroadcastSync(Intent intent) {
        List<Object[]> copy;
        synchronized (mReceivers) { copy = new ArrayList<>(mReceivers); }
        for (Object[] r : copy) {
            IntentFilter f = (IntentFilter) r[1];
            if (f == null || f.matchAction(intent.getAction())) ((BroadcastReceiver) r[0]).onReceive(mAppContext, intent);
        }
    }
}
