package android.view;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;

/** Frames at 60 Hz on the main looper: input is already in, then animations, then the window's traversal (ViewRoot). */
public final class Choreographer {
    public interface FrameCallback { void doFrame(long frameTimeNanos); }
    public static final int CALLBACK_INPUT = 0, CALLBACK_ANIMATION = 1, CALLBACK_INSETS_ANIMATION = 2, CALLBACK_TRAVERSAL = 3, CALLBACK_COMMIT = 4;
    private static final long FRAME_NS = 16_666_667L;
    private static final ThreadLocal<Choreographer> sThread = new ThreadLocal<>();
    private static Choreographer sMain;
    private final Handler mHandler;
    @SuppressWarnings("unchecked")
    private final ArrayList<Object[]>[] mQueues = new ArrayList[5];   /* {callback (Runnable or FrameCallback), token, dueNanos} */
    private boolean mScheduled;
    private long mLastFrameTimeNanos;
    private long mFrameCount;
    private final ArrayList<VsyncCallback> mVsyncCallbacks = new ArrayList<>();
    private final Runnable mDoFrame = this::doFrame;

    private Choreographer(Looper l) { mHandler = new Handler(l); for (int i = 0; i < 5; i++) mQueues[i] = new ArrayList<>(); }
    public static Choreographer getInstance() {
        Choreographer c = sThread.get();
        if (c == null) {
            Looper l = Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper();
            if (l == Looper.getMainLooper() && sMain != null) c = sMain;
            else { c = new Choreographer(l); if (l == Looper.getMainLooper()) sMain = c; }
            sThread.set(c);
        }
        return c;
    }
    public static Choreographer getMainThreadInstance() { if (sMain == null) sMain = new Choreographer(Looper.getMainLooper()); return sMain; }
    public static long getFrameDelay() { return 16; }
    public static void setFrameDelay(long d) {}
    public long getFrameTime() { return mLastFrameTimeNanos / 1_000_000L; }
    public long getFrameTimeNanos() { return mLastFrameTimeNanos; }
    public long getFrameIntervalNanos() { return FRAME_NS; }

    private synchronized void add(int type, Object cb, Object token, long delayMs) {
        mQueues[type].add(new Object[] { cb, token, System.nanoTime() + delayMs * 1_000_000L });
        schedule();
    }
    private void schedule() {
        if (mScheduled) return;
        mScheduled = true;
        long now = System.nanoTime(), next = Math.max(now, mLastFrameTimeNanos + FRAME_NS);
        mHandler.postDelayed(mDoFrame, Math.max(0, (next - now) / 1_000_000L));
    }
    public void postCallback(int type, Runnable r, Object token) { add(type, r, token, 0); }
    public void postCallbackDelayed(int type, Runnable r, Object token, long delayMs) { add(type, r, token, delayMs); }
    public void removeCallbacks(int type, Runnable r, Object token) { remove(type, r, token); }
    public void postFrameCallback(FrameCallback cb) { add(CALLBACK_ANIMATION, cb, null, 0); }
    public void postFrameCallbackDelayed(FrameCallback cb, long delayMs) { add(CALLBACK_ANIMATION, cb, null, delayMs); }
    public void removeFrameCallback(FrameCallback cb) { remove(CALLBACK_ANIMATION, cb, null); }
    private synchronized void remove(int type, Object cb, Object token) {
        ArrayList<Object[]> q = mQueues[type];
        for (int i = q.size() - 1; i >= 0; i--) { Object[] e = q.get(i); if ((cb == null || e[0] == cb) && (token == null || e[1] == token)) q.remove(i); }
    }

    public void postVsyncCallback(VsyncCallback cb) {
        if (cb == null) return;
        synchronized (this) { if (!mVsyncCallbacks.contains(cb)) mVsyncCallbacks.add(cb); }
        schedule();
    }
    public void removeVsyncCallback(VsyncCallback cb) {
        synchronized (this) { mVsyncCallbacks.remove(cb); }
    }

    private void doFrame() {
        long now = System.nanoTime();
        ArrayList<VsyncCallback> vsync;
        synchronized (this) { mScheduled = false; vsync = new ArrayList<>(mVsyncCallbacks); }
        mLastFrameTimeNanos = now;
        if (!vsync.isEmpty()) {
            FrameTimeline timeline = new FrameTimeline(now + FRAME_NS, now + FRAME_NS, ++mFrameCount);
            FrameData data = new FrameData(now, new FrameTimeline[] { timeline }, 0);
            for (VsyncCallback cb : vsync) cb.onVsync(data);
        }
        boolean later = false;
        for (int type = 0; type < 5; type++) {
            ArrayList<Object[]> run = new ArrayList<>();
            synchronized (this) {
                ArrayList<Object[]> q = mQueues[type];
                for (int i = 0; i < q.size(); ) { Object[] e = q.get(i); if ((Long) e[2] <= now) { run.add(e); q.remove(i); } else { i++; later = true; } }
            }
            for (Object[] e : run) {
                if (e[0] instanceof FrameCallback) ((FrameCallback) e[0]).doFrame(now);
                else ((Runnable) e[0]).run();
            }
        }
        synchronized (this) {
            boolean any = later || !mVsyncCallbacks.isEmpty();
            for (ArrayList<Object[]> q : mQueues) any |= !q.isEmpty();
            if (any) schedule();
        }
    }
    public static android.view.Choreographer getSfInstance() { return getMainThreadInstance(); }
    public static void releaseInstance() { sThread.remove(); }
    public static long subtractFrameDelay(long p0) { return p0 - FRAME_NS; }
    public long getExpectedPresentationTimeMillis() { return (mLastFrameTimeNanos + FRAME_NS) / 1_000_000L; }
    public long getFrameDeadline() { return mLastFrameTimeNanos + FRAME_NS; }
    public long getLastFrameTimeNanos() { return mLastFrameTimeNanos; }
    public long getLatestExpectedPresentTimeNanos() { return mLastFrameTimeNanos + FRAME_NS; }
    public android.os.Looper getLooper() { return mHandler.getLooper(); }
    public void onWaitForBufferRelease(long p0) {}
    public static class FrameData {
        private final long mFrameTimeNanos;
        private final FrameTimeline[] mFrameTimelines;
        private final int mPreferredFrameTimelineIndex;
        FrameData(long frameTimeNanos, FrameTimeline[] frameTimelines, int preferredFrameTimelineIndex) {
            mFrameTimeNanos = frameTimeNanos;
            mFrameTimelines = frameTimelines;
            mPreferredFrameTimelineIndex = preferredFrameTimelineIndex;
        }
        protected FrameData() { this(0L, new FrameTimeline[0], 0); }
        public long getFrameTimeNanos() { return mFrameTimeNanos; }
        public FrameTimeline[] getFrameTimelines() { return mFrameTimelines; }
        public FrameTimeline getPreferredFrameTimeline() {
            return mFrameTimelines != null && mPreferredFrameTimelineIndex >= 0 && mPreferredFrameTimelineIndex < mFrameTimelines.length
                    ? mFrameTimelines[mPreferredFrameTimelineIndex] : null;
        }
    }
    public static class FrameTimeline {
        private final long mDeadlineNanos;
        private final long mExpectedPresentationTimeNanos;
        private final long mVsyncId;
        FrameTimeline(long deadlineNanos, long expectedPresentationTimeNanos, long vsyncId) {
            mDeadlineNanos = deadlineNanos;
            mExpectedPresentationTimeNanos = expectedPresentationTimeNanos;
            mVsyncId = vsyncId;
        }
        protected FrameTimeline() { this(0L, 0L, 0L); }
        public long getDeadlineNanos() { return mDeadlineNanos; }
        public long getExpectedPresentationTimeNanos() { return mExpectedPresentationTimeNanos; }
        public long getVsyncId() { return mVsyncId; }
    }
    public interface VsyncCallback {
        void onVsync(android.view.Choreographer.FrameData p0);
    }
    // ---- end of generated nested classes
}
