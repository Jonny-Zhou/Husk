package android.graphics;

/** GIF playback over the native frame decoder (1.0.40): frames are decoded once,
 *  setTime picks the frame, draw blits it. Was a null-returning stub. */
public class Movie {
    private long mGif;
    private int mW, mH, mDuration, mTime;
    private Bitmap mFrame;

    private Movie(long gif) {
        mGif = gif;
        int[] info = new int[4];
        husk.Gfx.gifInfo(gif, info);
        mW = info[0]; mH = info[1]; mDuration = info[3];
    }

    public static Movie decodeByteArray(byte[] d, int off, int len) {
        if (d == null) return null;
        long g = husk.Gfx.gifOpen(d, off, len);
        return g != 0 ? new Movie(g) : null;
    }
    public static Movie decodeStream(java.io.InputStream in) {
        if (in == null) return null;
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
            byte[] d = out.toByteArray();
            return decodeByteArray(d, 0, d.length);
        } catch (java.io.IOException e) { return null; }
    }
    public static Movie decodeFile(String path) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(path)) { return decodeStream(in); }
        catch (java.io.IOException e) { return null; }
    }

    public int width() { return mW; }
    public int height() { return mH; }
    public int duration() { return mDuration; }
    public boolean isOpaque() { return false; }

    public boolean setTime(int ms) {
        if (mGif == 0) return false;
        mTime = ms;
        long f = husk.Gfx.gifFrameAt(mGif, ms);
        if (f == 0) return false;
        // borrowed frame: the wrapper is never recycled, the gif owns the pixels
        mFrame = new Bitmap(f, mW, mH, Bitmap.Config.ARGB_8888, false);
        return true;
    }
    public void draw(Canvas c, float x, float y) { draw(c, x, y, null); }
    public void draw(Canvas c, float x, float y, Paint p) {
        if (mFrame == null) setTime(mTime);
        if (mFrame != null) c.drawBitmap(mFrame, x, y, p);
    }
}
