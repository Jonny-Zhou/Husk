package android.media;

import android.graphics.Rect;
import java.nio.ByteBuffer;

/** One camera frame: JPEG bytes in a single plane, or YUV_420_888 in three. */
public abstract class Image implements AutoCloseable {
    protected Image() {}
    public abstract int getWidth();
    public abstract int getHeight();
    public abstract int getFormat();
    public abstract long getTimestamp();
    public abstract Plane[] getPlanes();
    public abstract void close();

    private Rect mCropRect;
    public Rect getCropRect() { return mCropRect != null ? mCropRect : new Rect(0, 0, getWidth(), getHeight()); }
    public void setCropRect(Rect cropRect) { mCropRect = cropRect; }
    public int getScalingMode() { return 0; }
    public int getTransform() { return 0; }
    public int getDataSpace() { return 0; }
    public void setDataSpace(int dataSpace) {}
    public void setTimestamp(long timestamp) {}
    public android.hardware.SyncFence getFence() { return null; }
    public void setFence(android.hardware.SyncFence fence) {}
    public android.hardware.HardwareBuffer getHardwareBuffer() { return null; }
    public int getPlaneCount() { Plane[] p = getPlanes(); return p != null ? p.length : 0; }
    public boolean isAttachable() { return false; }

    public static abstract class Plane {
        protected Plane() {}
        public abstract int getRowStride();
        public abstract int getPixelStride();
        public abstract ByteBuffer getBuffer();
    }

    static final class HuskPlane extends Plane {
        private final ByteBuffer mBuffer;
        private final int mRowStride, mPixelStride;
        HuskPlane(ByteBuffer b, int rowStride, int pixelStride) { mBuffer = b; mRowStride = rowStride; mPixelStride = pixelStride; }
        @Override public int getRowStride() { return mRowStride; }
        @Override public int getPixelStride() { return mPixelStride; }
        @Override public ByteBuffer getBuffer() { return mBuffer; }
    }

    static final class HuskImage extends Image {
        private final int mW, mH, mFormat;
        private final long mTimestamp;
        private final Plane[] mPlanes;
        private final ImageReader mReader;
        private boolean mClosed;
        HuskImage(int w, int h, int format, long ts, Plane[] planes, ImageReader reader) {
            mW = w; mH = h; mFormat = format; mTimestamp = ts; mPlanes = planes; mReader = reader;
        }
        @Override public int getWidth() { return mW; }
        @Override public int getHeight() { return mH; }
        @Override public int getFormat() { return mFormat; }
        @Override public long getTimestamp() { return mTimestamp; }
        @Override public Plane[] getPlanes() { return mPlanes; }
        @Override public void close() {
            if (mClosed) return;
            mClosed = true;
            if (mReader != null) mReader.huskImageClosed(this);
        }
    }

    /** YUV_420_888 planes from an ARGB bitmap (BT.601 limited range, planar). */
    static Plane[] yuvPlanesFromBitmap(android.graphics.Bitmap bm) {
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        ByteBuffer y = ByteBuffer.allocateDirect(w * h);
        ByteBuffer u = ByteBuffer.allocateDirect((w / 2) * (h / 2));
        ByteBuffer v = ByteBuffer.allocateDirect((w / 2) * (h / 2));
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int p = px[row * w + col];
                int r = (p >> 16) & 0xff, g = (p >> 8) & 0xff, b = p & 0xff;
                int yy = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                y.put(row * w + col, (byte) clamp(yy));
                if ((row & 1) == 0 && (col & 1) == 0) {
                    int uu = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int vv = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int idx = (row / 2) * (w / 2) + (col / 2);
                    u.put(idx, (byte) clamp(uu));
                    v.put(idx, (byte) clamp(vv));
                }
            }
        }
        y.position(0); u.position(0); v.position(0);
        return new Plane[] { new HuskPlane(y, w, 1), new HuskPlane(u, w / 2, 1), new HuskPlane(v, w / 2, 1) };
    }
    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }
}
