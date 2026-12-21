package android.graphics.drawable;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;

/** Animated GIF/WebP playback (1.0.40): frames decoded once by the native GIF
 *  decoder, advanced on the drawable's own schedule like AnimationDrawable. */
public class AnimatedImageDrawable extends Drawable implements Animatable2, Runnable {
    public static final int REPEAT_INFINITE = -1;
    public static final int LOOP_INFINITE = -1;
    private long mGif;
    private int mW, mH, mCount, mDuration;
    private int mFrame;
    private boolean mRunning;
    private int mRepeatCount = REPEAT_INFINITE;
    private int mLoopsDone;
    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    public AnimatedImageDrawable(long gif) {
        mGif = gif;
        int[] info = new int[4];
        husk.Gfx.gifInfo(gif, info);
        mW = info[0]; mH = info[1]; mCount = info[2]; mDuration = info[3];
    }

    @Override public void draw(Canvas c) {
        if (mGif == 0) return;
        long f = husk.Gfx.gifFrameAt(mGif, husk.Gfx.gifFrameStart(mGif, mFrame));
        if (f == 0) return;
        // borrowed frame: never recycled, the gif owns the pixels
        Bitmap bm = Bitmap.huskWrap(f, mW, mH);
        c.drawBitmap(bm, null, getBounds(), mPaint);
    }
    @Override public int getIntrinsicWidth() { return mW; }
    @Override public int getIntrinsicHeight() { return mH; }
    @Override public void setAlpha(int a) { mPaint.setAlpha(a); }
    @Override public void setColorFilter(android.graphics.ColorFilter cf) { mPaint.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public void start() {
        if (mRunning || mCount <= 1) return;
        mRunning = true;
        mFrame = 0;
        mLoopsDone = 0;
        invalidateSelf();
        scheduleNext();
    }
    @Override public void stop() { mRunning = false; unscheduleSelf(this); }
    @Override public boolean isRunning() { return mRunning; }
    @Override public void run() {
        if (!mRunning) return;
        mFrame++;
        if (mFrame >= mCount) {
            mLoopsDone++;
            if (mRepeatCount != REPEAT_INFINITE && mLoopsDone > mRepeatCount) { mRunning = false; return; }
            mFrame = 0;
        }
        invalidateSelf();
        scheduleNext();
    }
    private void scheduleNext() {
        int cur = husk.Gfx.gifFrameStart(mGif, mFrame);
        int next = husk.Gfx.gifFrameStart(mGif, mFrame + 1);
        int delay = Math.max(10, next - cur);
        scheduleSelf(this, android.os.SystemClock.uptimeMillis() + delay);
    }
    @Override public boolean setVisible(boolean v, boolean restart) {
        boolean ch = super.setVisible(v, restart);
        if (!v) unscheduleSelf(this);
        else if (restart || mRunning) { mRunning = false; start(); }
        return ch;
    }

    public int getRepeatCount() { return mRepeatCount; }
    public void setRepeatCount(int r) { mRepeatCount = r; }
    public int getLoopCount(int loopCount) { return mRepeatCount == REPEAT_INFINITE ? LOOP_INFINITE : mRepeatCount + 1; }
    public void setLoopCount(int loopCount) { mRepeatCount = loopCount == LOOP_INFINITE ? REPEAT_INFINITE : Math.max(0, loopCount - 1); }
    @Override public void registerAnimationCallback(AnimationCallback cb) {}
    @Override public boolean unregisterAnimationCallback(AnimationCallback cb) { return false; }
    @Override public void clearAnimationCallbacks() {}
}
