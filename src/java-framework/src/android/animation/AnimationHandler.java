package android.animation;
/** Hidden animation handler handle; present so reflective probes resolve. */
public class AnimationHandler {
    public interface AnimationFrameCallbackProvider {
        void postCommitCallback(Runnable runnable);
        void postFrameCallback(AnimationFrameCallback callback);
        void postFrameCallback(android.view.Choreographer.FrameCallback callback);
        long getFrameTime();
        long getFrameDelay();
        void setFrameDelay(long delay);
    }
    public interface AnimationFrameCallback {
        boolean doAnimationFrame(long frameTime);
        void commitAnimationFrame(long frameTime);
    }
    public static AnimationHandler getInstance() { return new AnimationHandler(); }
    public void setProvider(AnimationFrameCallbackProvider provider) {}
    public AnimationFrameCallbackProvider getProvider() { return null; }
}
