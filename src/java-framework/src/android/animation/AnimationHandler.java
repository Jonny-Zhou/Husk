package android.animation;

import android.os.SystemClock;
import android.view.Choreographer;

import java.util.ArrayList;

/** Animation frame callbacks on the Choreographer's animation phase, as the platform's AnimationHandler does. */
public class AnimationHandler {
    public interface AnimationFrameCallback {
        void doAnimationFrame(long frameTime);
    }

    private static AnimationHandler sInstance;
    private final ArrayList<AnimationFrameCallback> mCallbacks = new ArrayList<>();
    private boolean mScheduled;

    public AnimationHandler() {}

    public static AnimationHandler getInstance() {
        if (sInstance == null) sInstance = new AnimationHandler();
        return sInstance;
    }

    public void postFrameCallback(AnimationFrameCallback callback) {
        if (!mCallbacks.contains(callback)) mCallbacks.add(callback);
        schedule();
    }

    public void postFrameCallbackDelayed(AnimationFrameCallback callback, long delayMillis) {
        if (!mCallbacks.contains(callback)) mCallbacks.add(callback);
        Choreographer.getInstance().postFrameCallbackDelayed(new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) { runCallbacks(); }
        }, delayMillis);
    }

    public void removeFrameCallback(AnimationFrameCallback callback) {
        mCallbacks.remove(callback);
    }

    public void postCommitCallback(Runnable runnable) {
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) { runnable.run(); }
        });
    }

    private void schedule() {
        if (mScheduled) return;
        mScheduled = true;
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) { runCallbacks(); }
        });
    }

    private void runCallbacks() {
        mScheduled = false;
        ArrayList<AnimationFrameCallback> cbs = new ArrayList<>(mCallbacks);
        mCallbacks.clear();
        long frameTime = SystemClock.uptimeMillis();
        for (AnimationFrameCallback cb : cbs) cb.doAnimationFrame(frameTime);
    }

    public void setProvider(Object provider) {}
    public Object getProvider() { return null; }
}
