package android.view;
/** Hidden vsync receiver; present so reflective probes resolve (Choreographer drives frames here). */
public abstract class DisplayEventReceiver {
    public static final class VsyncEventData {
        public long frameTimeNanos;
        public long[] frameTimelines;
    }
    public DisplayEventReceiver(android.os.Looper looper) {}
    public DisplayEventReceiver(android.os.Looper looper, int vsyncSource, int eventRegistration) {}
    public void scheduleVsync() {}
    public void onVsync(long timestampNanos, long physicalDisplayId, int frame) {}
    public void onVsync(long timestampNanos, int builtInDisplayId, int frame) {}
    public void onVsync(long timestampNanos, long physicalDisplayId, int frame, VsyncEventData vsyncEventData) {}
    public void dispose() {}
}
