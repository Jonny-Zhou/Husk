package android.view;

import android.os.Handler;
import android.os.Looper;

/** Vsync events for one display, driven by the Choreographer of the receiver's looper: scheduleVsync
 *  arms one event, onVsync fires for it, and the receiver arms the next one itself. */
public abstract class DisplayEventReceiver {
    public static final class VsyncEventData {
        public long frameTimeNanos;
        public long[] frameTimelines;
    }

    private final Handler mHandler;
    private boolean mScheduled;
    private boolean mDisposed;
    private int mFrame;

    private final Choreographer.FrameCallback mFrameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            synchronized (DisplayEventReceiver.this) {
                mScheduled = false;
                if (mDisposed) return;
            }
            VsyncEventData data = new VsyncEventData();
            data.frameTimeNanos = frameTimeNanos;
            data.frameTimelines = new long[] { frameTimeNanos + 16_666_667L };
            onVsync(frameTimeNanos, 0L, ++mFrame, data);
        }
    };

    public DisplayEventReceiver(Looper looper) { mHandler = new Handler(looper); }
    public DisplayEventReceiver(Looper looper, int vsyncSource, int eventRegistration) { mHandler = new Handler(looper); }

    public void scheduleVsync() {
        synchronized (this) {
            if (mDisposed || mScheduled) return;
            mScheduled = true;
        }
        mHandler.post(() -> Choreographer.getInstance().postFrameCallback(mFrameCallback));
    }

    public void onVsync(long timestampNanos, long physicalDisplayId, int frame, VsyncEventData vsyncEventData) {
        onVsync(timestampNanos, (int) physicalDisplayId, frame);
    }
    public void onVsync(long timestampNanos, long physicalDisplayId, int frame) {
        onVsync(timestampNanos, (int) physicalDisplayId, frame);
    }
    public void onVsync(long timestampNanos, int builtInDisplayId, int frame) {
        onVsync(timestampNanos, builtInDisplayId);
    }
    public void onVsync(long timestampNanos, int builtInDisplayId) {}

    public void dispose() {
        synchronized (this) {
            if (mDisposed) return;
            mDisposed = true;
            mScheduled = false;
        }
        mHandler.post(() -> Choreographer.getInstance().removeFrameCallback(mFrameCallback));
    }
}
