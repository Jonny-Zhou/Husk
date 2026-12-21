package android.media;

import android.graphics.ImageFormat;
import android.os.Handler;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/** A bounded queue of camera frames behind a Surface: the camera session produces into it,
 *  the app acquires images out of it. JPEG readers get stills; YUV_420_888 readers get
 *  preview frames converted from the preview bitmap. */
public class ImageReader implements AutoCloseable {
    public interface OnImageAvailableListener { void onImageAvailable(ImageReader reader); }

    private final int mWidth, mHeight, mFormat, mMaxImages;
    private final long mUsage;
    private final ArrayDeque<Image> mQueue = new ArrayDeque<>();
    private int mAcquired;
    private boolean mClosed;
    private Surface mSurface;
    private OnImageAvailableListener mListener;
    private Handler mHandler;
    private java.util.concurrent.Executor mExecutor;

    private ImageReader(int w, int h, int format, int maxImages, long usage) {
        mWidth = w; mHeight = h; mFormat = format; mMaxImages = Math.max(1, maxImages); mUsage = usage;
    }
    protected ImageReader() { this(0, 0, 0, 1, 0); }

    public static ImageReader newInstance(int width, int height, int format, int maxImages) {
        return new ImageReader(width, height, format, maxImages, 0);
    }
    public static ImageReader newInstance(int width, int height, int format, int maxImages, long usage) {
        return new ImageReader(width, height, format, maxImages, usage);
    }
    public static ImageReader newInstance(int width, int height, int format, int maxImages, android.hardware.camera2.MultiResolutionImageReader multi) {
        return new ImageReader(width, height, format, maxImages, 0);
    }

    public Surface getSurface() {
        synchronized (this) {
            if (mSurface == null) { mSurface = new Surface(); mSurface.huskImageReader = this; }
            return mSurface;
        }
    }
    public int getWidth() { return mWidth; }
    public int getHeight() { return mHeight; }
    public int getImageFormat() { return mFormat; }
    public int getMaxImages() { return mMaxImages; }
    public long getUsage() { return mUsage; }
    public int getDataSpace() { return 0; }
    public int getHardwareBufferFormat() { return mFormat; }
    public void discardFreeBuffers() {}
    public void detachImage(Image image) {}

    public void setOnImageAvailableListener(OnImageAvailableListener listener, Handler handler) {
        mListener = listener; mHandler = handler; mExecutor = null;
    }
    public void setOnImageAvailableListenerWithExecutor(OnImageAvailableListener listener, java.util.concurrent.Executor executor) {
        mListener = listener; mExecutor = executor; mHandler = null;
    }

    public Image acquireNextImage() {
        synchronized (this) {
            if (mClosed) throw new IllegalStateException("ImageReader is closed");
            Image img = mQueue.poll();
            if (img != null) mAcquired++;
            return img;
        }
    }
    public Image acquireLatestImage() {
        synchronized (this) {
            if (mClosed) throw new IllegalStateException("ImageReader is closed");
            Image img = null;
            while (!mQueue.isEmpty()) img = mQueue.poll();
            if (img != null) mAcquired++;
            return img;
        }
    }
    public Image acquireNextImageNoThrowISE() {
        synchronized (this) {
            if (mClosed) return null;
            Image img = mQueue.poll();
            if (img != null) mAcquired++;
            return img;
        }
    }

    @Override public void close() {
        synchronized (this) { mClosed = true; mQueue.clear(); }
    }

    void huskImageClosed(Image img) {
        synchronized (this) { if (mAcquired > 0) mAcquired--; }
    }

    /** A JPEG still from the camera session. */
    public void huskOfferJpeg(byte[] jpeg, int w, int h, long tsNs) {
        ByteBuffer b = ByteBuffer.allocateDirect(jpeg.length);
        b.put(jpeg); b.position(0);
        offer(new Image.HuskImage(w, h, ImageFormat.JPEG, tsNs, new Image.Plane[] { new Image.HuskPlane(b, jpeg.length, 1) }, this));
    }

    /** A preview frame for YUV/PRIVATE readers. */
    public void huskOfferFrame(android.graphics.Bitmap bm, long tsNs) {
        int fmt = mFormat == ImageFormat.JPEG ? ImageFormat.YUV_420_888 : mFormat;
        offer(new Image.HuskImage(bm.getWidth(), bm.getHeight(), fmt, tsNs, Image.yuvPlanesFromBitmap(bm), this));
    }

    private void offer(Image img) {
        OnImageAvailableListener l;
        synchronized (this) {
            if (mClosed) return;
            while (mQueue.size() + mAcquired >= mMaxImages && !mQueue.isEmpty()) mQueue.poll();
            if (mQueue.size() + mAcquired >= mMaxImages) return;   /* all buffers with the app: drop, as Android stalls the producer */
            mQueue.add(img);
            l = mListener;
        }
        if (l != null) {
            if (mExecutor != null) mExecutor.execute(() -> l.onImageAvailable(this));
            else if (mHandler != null) mHandler.post(() -> l.onImageAvailable(this));
            else l.onImageAvailable(this);
        }
    }

    public static final class Builder {
        private final int mW, mH;
        private int mFormat = ImageFormat.YUV_420_888, mMaxImages = 1;
        private long mUsage;
        public Builder(int width, int height) { mW = width; mH = height; }
        public Builder setImageFormat(int format) { mFormat = format; return this; }
        public Builder setMaxImages(int maxImages) { mMaxImages = maxImages; return this; }
        public Builder setUsage(long usage) { mUsage = usage; return this; }
        public Builder setDataSpace(int dataSpace) { return this; }
        public Builder setDefaultHardwareBufferFormat(int format) { return this; }
        public ImageReader build() { return new ImageReader(mW, mH, mFormat, mMaxImages, mUsage); }
    }
}
