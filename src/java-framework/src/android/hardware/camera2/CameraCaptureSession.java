package android.hardware.camera2;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.view.Surface;
import android.util.Size;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** A configured capture session: preview frames flow to the repeating request's targets,
 *  stills are taken on capture(). */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public abstract class CameraCaptureSession implements AutoCloseable {
    public static final int SESSION_ID_NONE = -1;

    public CameraCaptureSession() {}

    public abstract CameraDevice getDevice();
    public abstract void prepare(Surface surface) throws CameraAccessException;
    public abstract void prepare(int maxCount, Surface surface) throws CameraAccessException;
    public abstract void finalizeOutputConfigurations(List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations) throws CameraAccessException;
    public abstract int capture(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException;
    public int captureSingleRequest(CaptureRequest request, Executor executor, CaptureCallback listener) throws CameraAccessException {
        return capture(request, listener, CameraDevice.huskHandler(executor));
    }
    public abstract int captureBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException;
    public int captureBurstRequests(List<CaptureRequest> requests, Executor executor, CaptureCallback listener) throws CameraAccessException {
        return captureBurst(requests, listener, CameraDevice.huskHandler(executor));
    }
    public abstract int setRepeatingRequest(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException;
    public int setSingleRepeatingRequest(CaptureRequest request, Executor executor, CaptureCallback listener) throws CameraAccessException {
        return setRepeatingRequest(request, listener, CameraDevice.huskHandler(executor));
    }
    public abstract int setRepeatingBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException;
    public int setRepeatingBurstRequests(List<CaptureRequest> requests, Executor executor, CaptureCallback listener) throws CameraAccessException {
        return setRepeatingBurst(requests, listener, CameraDevice.huskHandler(executor));
    }
    public abstract void stopRepeating() throws CameraAccessException;
    public abstract void abortCaptures() throws CameraAccessException;
    public abstract boolean isReprocessable();
    public abstract Surface getInputSurface();
    public abstract void tearDown(Surface surface) throws CameraAccessException;
    public void updateOutputConfiguration(android.hardware.camera2.params.OutputConfiguration outputConfiguration) throws CameraAccessException {}
    public boolean supportsOfflineProcessing(Surface surface) { return false; }
    public CameraOfflineSession switchToOffline(java.util.Collection<Surface> surfaces, Executor executor, CameraOfflineSession.CameraOfflineSessionCallback callback) throws CameraAccessException { return null; }
    @Override public abstract void close();

    public static abstract class CaptureCallback {
        public static final int NO_FRAMES_CAPTURED = -1;
        public CaptureCallback() {}
        public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {}
        public void onCaptureProgressed(CameraCaptureSession session, CaptureRequest request, CaptureResult partialResult) {}
        public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {}
        public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {}
        public void onCaptureSequenceCompleted(CameraCaptureSession session, int sequenceId, long frameNumber) {}
        public void onCaptureSequenceAborted(CameraCaptureSession session, int sequenceId) {}
        public void onCaptureBufferLost(CameraCaptureSession session, CaptureRequest request, Surface target, long frameNumber) {}
    }

    public static abstract class StateCallback {
        public abstract void onConfigured(CameraCaptureSession session);
        public abstract void onConfigureFailed(CameraCaptureSession session);
        public void onReady(CameraCaptureSession session) {}
        public void onActive(CameraCaptureSession session) {}
        public void onClosed(CameraCaptureSession session) {}
        public void onSurfacePrepared(CameraCaptureSession session, Surface surface) {}
        public void onCaptureQueueEmpty(CameraCaptureSession session) {}
    }
}

final class HuskCaptureSession extends CameraCaptureSession {
    private static final class Queued {
        final CaptureRequest request; final CaptureCallback cb; final Handler handler; final int seq;
        Queued(CaptureRequest r, CaptureCallback c, Handler h, int s) { request = r; cb = c; handler = h; seq = s; }
    }
    private final HuskCameraDevice mDevice;
    private final List<Surface> mOutputs;
    private final StateCallback mStateCb;
    private final Handler mStateHandler;
    private final Object mLock = new Object();
    private final ArrayDeque<Queued> mQueue = new ArrayDeque<>();
    private Queued mRepeating;
    private int mNextSeq = 1;
    private long mFrameNumber;
    private boolean mClosed;
    private Thread mThread;
    private Bitmap mFrameBitmap;
    private final long[] mInfo = new long[3];
    private int mAfState = CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED;
    private boolean mWasActive;

    HuskCaptureSession(HuskCameraDevice device, List<Surface> outputs, StateCallback cb, Handler h) {
        mDevice = device; mOutputs = outputs; mStateCb = cb; mStateHandler = h;
        mThread = new Thread(this::runLoop, "HuskCamera");
        mThread.setDaemon(true);
        mThread.start();
    }

    @Override public CameraDevice getDevice() { return mDevice; }
    @Override public void prepare(Surface surface) { mStateHandler.post(() -> mStateCb.onSurfacePrepared(this, surface)); }
    @Override public void prepare(int maxCount, Surface surface) { prepare(surface); }
    @Override public void finalizeOutputConfigurations(List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations) {}
    @Override public boolean isReprocessable() { return false; }
    @Override public Surface getInputSurface() { return null; }
    @Override public void tearDown(Surface surface) {}

    @Override public int capture(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException {
        synchronized (mLock) {
            if (mClosed) throw new CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED);
            int seq = mNextSeq++;
            mQueue.add(new Queued(request, listener, handler != null ? handler : mStateHandler, seq));
            return seq;
        }
    }
    @Override public int captureBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException {
        int seq;
        synchronized (mLock) {
            if (mClosed) throw new CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED);
            seq = mNextSeq++;
            for (CaptureRequest r : requests) mQueue.add(new Queued(r, listener, handler != null ? handler : mStateHandler, seq));
        }
        return seq;
    }
    @Override public int setRepeatingRequest(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException {
        synchronized (mLock) {
            if (mClosed) throw new CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED);
            int seq = mNextSeq++;
            mRepeating = new Queued(request, listener, handler != null ? handler : mStateHandler, seq);
            applyRequestSettings(request);
            return seq;
        }
    }
    @Override public int setRepeatingBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException {
        if (requests == null || requests.isEmpty()) throw new IllegalArgumentException("requests was empty");
        return setRepeatingRequest(requests.get(0), listener, handler);
    }
    @Override public void stopRepeating() {
        Queued old;
        synchronized (mLock) { old = mRepeating; mRepeating = null; }
        if (old != null && old.cb != null) {
            long fn = mFrameNumber;
            old.handler.post(() -> old.cb.onCaptureSequenceCompleted(this, old.seq, fn));
        }
    }
    @Override public void abortCaptures() {
        java.util.List<Queued> dropped = new ArrayList<>();
        Queued rep;
        synchronized (mLock) {
            while (!mQueue.isEmpty()) dropped.add(mQueue.poll());
            rep = mRepeating; mRepeating = null;
        }
        java.util.Set<Integer> seqs = new java.util.HashSet<>();
        for (Queued q : dropped) seqs.add(q.seq);
        if (rep != null) seqs.add(rep.seq);
        for (Queued q : dropped) if (q.cb != null) q.handler.post(() -> q.cb.onCaptureSequenceAborted(this, q.seq));
        if (rep != null && rep.cb != null && !seqs.contains(rep.seq)) rep.handler.post(() -> rep.cb.onCaptureSequenceAborted(this, rep.seq));
        else if (rep != null && rep.cb != null) rep.handler.post(() -> rep.cb.onCaptureSequenceAborted(this, rep.seq));
    }
    @Override public void close() {
        synchronized (mLock) { if (mClosed) return; mClosed = true; }
        husk.CameraNative.stop(mDevice.huskNative());
        if (mThread != null) mThread.interrupt();
        mStateHandler.post(() -> mStateCb.onClosed(this));
    }

    private void applyRequestSettings(CaptureRequest r) {
        long h = mDevice.huskNative();
        Integer afTrigger = (Integer) r.get(CaptureRequest.CONTROL_AF_TRIGGER);
        if (afTrigger != null && afTrigger == CameraMetadata.CONTROL_AF_TRIGGER_START) {
            float[] pt = meteringCenter((android.hardware.camera2.params.MeteringRectangle[]) r.get(CaptureRequest.CONTROL_AF_REGIONS));
            husk.CameraNative.setFocusPoint(h, pt[0], pt[1]);
            mAfState = CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED;
        } else if (afTrigger != null && afTrigger == CameraMetadata.CONTROL_AF_TRIGGER_CANCEL) {
            mAfState = CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED;
        }
        Rect crop = (Rect) r.get(CaptureRequest.SCALER_CROP_REGION);
        Size full = (Size) mDevice.huskCharacteristics().get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        if (crop != null && full != null && crop.width() > 0) {
            float zoom = (float) full.getWidth() / crop.width();
            husk.CameraNative.setZoom(h, zoom);
        }
        android.util.Range<Integer> fpsRange = (android.util.Range<Integer>) r.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE);
        if (fpsRange != null && fpsRange.getUpper() > 0 && fpsRange.getUpper() != mDevice.huskFps()) {
            mDevice.huskSetFps(fpsRange.getUpper());
        }
        Integer flash = (Integer) r.get(CaptureRequest.FLASH_MODE);
        husk.CameraNative.setTorch(h, flash != null && flash == CameraMetadata.FLASH_MODE_TORCH);
    }

    private float[] meteringCenter(android.hardware.camera2.params.MeteringRectangle[] rects) {
        Size full = (Size) mDevice.huskCharacteristics().get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        if (rects == null || rects.length == 0 || full == null) return new float[] { 0.5f, 0.5f };
        Rect r = rects[0].getRect();
        return new float[] { (r.left + r.width() / 2f) / full.getWidth(), (r.top + r.height() / 2f) / full.getHeight() };
    }

    private void runLoop() {
        husk.CameraNative.start(mDevice.huskNative());
        while (true) {
            synchronized (mLock) { if (mClosed) return; }
            Queued single;
            synchronized (mLock) { single = mQueue.poll(); }
            if (single != null) {
                doCapture(single, true);
                boolean more;
                synchronized (mLock) { more = !mQueue.isEmpty() && mQueue.peek().seq == single.seq; }
                if (!more && single.cb != null) {
                    long fn = mFrameNumber;
                    single.handler.post(() -> single.cb.onCaptureSequenceCompleted(this, single.seq, fn));
                }
                continue;
            }
            Queued rep;
            synchronized (mLock) { rep = mRepeating; }
            if (rep != null) {
                doCapture(rep, false);
            } else {
                try { Thread.sleep(10); } catch (InterruptedException e) { return; }
            }
        }
    }

    private void doCapture(Queued q, boolean single) {
        long h = mDevice.huskNative();
        applyRequestSettings(q.request);
        boolean wantsStill = false;
        for (Surface s : q.request.getTargets())
            if (s.huskImageReader != null && s.huskImageReader.getImageFormat() == ImageFormat.JPEG) wantsStill = true;
        long frameNumber = ++mFrameNumber;
        long tsNs = System.nanoTime();
        if (q.cb != null) q.handler.post(() -> q.cb.onCaptureStarted(this, q.request, tsNs, frameNumber));
        if (!mWasActive) { mWasActive = true; mStateHandler.post(() -> mStateCb.onActive(this)); }
        boolean firedFlash = false;
        if (single && wantsStill) {
            int flashMode = flashModeFor(q.request);
            long[] info = new long[2];
            byte[] jpeg = husk.CameraNative.captureStill(h, flashMode, info);
            if (jpeg != null) {
                firedFlash = flashMode == 1;
                for (Surface s : q.request.getTargets())
                    if (s.huskImageReader != null && s.huskImageReader.getImageFormat() == ImageFormat.JPEG)
                        s.huskImageReader.huskOfferJpeg(jpeg, (int) info[0], (int) info[1], tsNs);
            } else if (q.cb != null) {
                q.handler.post(() -> q.cb.onCaptureFailed(this, q.request, new CaptureFailure(q.request, CaptureFailure.REASON_ERROR, false, q.seq, frameNumber, null)));
                return;
            }
        }
        long frame = husk.CameraNative.nextFrame(h, mInfo);
        if (frame != 0) {
            int w = (int) mInfo[1], ht = (int) mInfo[2];
            if (mFrameBitmap == null || mFrameBitmap.getWidth() != w || mFrameBitmap.getHeight() != ht)
                mFrameBitmap = Bitmap.createBitmap(w, ht, Bitmap.Config.ARGB_8888);
            if (husk.CameraNative.renderFrame(frame, mFrameBitmap)) {
                for (Surface s : q.request.getTargets()) deliverTo(s, mFrameBitmap, tsNs);
            }
            husk.CameraNative.freeFrame(frame);
        } else {
            try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        TotalCaptureResult result = buildResult(q.request, frameNumber, q.seq, tsNs, firedFlash);
        if (q.cb != null) q.handler.post(() -> q.cb.onCaptureCompleted(this, q.request, result));
        synchronized (mLock) {
            if (mQueue.isEmpty() && mRepeating == null) mStateHandler.post(() -> mStateCb.onCaptureQueueEmpty(this));
            if (mQueue.isEmpty() && mRepeating == null && mWasActive) { mWasActive = false; mStateHandler.post(() -> mStateCb.onReady(this)); }
        }
    }

    private int flashModeFor(CaptureRequest r) {
        Integer flash = (Integer) r.get(CaptureRequest.FLASH_MODE);
        if (flash != null && flash == CameraMetadata.FLASH_MODE_SINGLE) return 1;
        Integer ae = (Integer) r.get(CaptureRequest.CONTROL_AE_MODE);
        if (ae != null) {
            if (ae == CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH) return 1;
            if (ae == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH || ae == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE) return 2;
        }
        return 0;
    }

    private void deliverTo(Surface s, Bitmap bm, long tsNs) {
        if (s.huskImageReader != null) {
            if (s.huskImageReader.getImageFormat() != ImageFormat.JPEG) s.huskImageReader.huskOfferFrame(bm, tsNs);
            return;
        }
        Canvas c = null;
        try { c = s.lockCanvas(null); } catch (RuntimeException e) { return; }
        if (c == null) return;
        try {
            int cw = c.getWidth(), ch = c.getHeight();
            float scale = Math.max((float) cw / bm.getWidth(), (float) ch / bm.getHeight());
            int sw = (int) (cw / scale), sh = (int) (ch / scale);
            int sx = (bm.getWidth() - sw) / 2, sy = (bm.getHeight() - sh) / 2;
            c.drawBitmap(bm, new Rect(sx, sy, sx + sw, sy + sh), new Rect(0, 0, cw, ch), new Paint(Paint.FILTER_BITMAP_FLAG));
        } finally { s.unlockCanvasAndPost(c); }
    }

    private TotalCaptureResult buildResult(CaptureRequest req, long frameNumber, int seq, long tsNs, boolean firedFlash) {
        TotalCaptureResult r = new TotalCaptureResult(req, frameNumber, seq);
        r.put(CaptureResult.SENSOR_TIMESTAMP, tsNs);
        r.put(CaptureResult.CONTROL_AF_STATE, mAfState);
        r.put(CaptureResult.CONTROL_AE_STATE, CameraMetadata.CONTROL_AE_STATE_CONVERGED);
        r.put(CaptureResult.CONTROL_AWB_STATE, CameraMetadata.CONTROL_AWB_STATE_CONVERGED);
        r.put(CaptureResult.FLASH_STATE, firedFlash ? CameraMetadata.FLASH_STATE_FIRED : CameraMetadata.FLASH_STATE_READY);
        r.put(CaptureResult.SENSOR_EXPOSURE_TIME, 10000000L);
        r.put(CaptureResult.SENSOR_SENSITIVITY, 200);
        r.put(CaptureResult.SENSOR_FRAME_DURATION, 1000000000L / Math.max(1, mDevice.huskFps()));
        r.put(CaptureResult.LENS_FOCUS_DISTANCE, 0f);
        Rect crop = (Rect) req.get(CaptureRequest.SCALER_CROP_REGION);
        Size full = (Size) mDevice.huskCharacteristics().get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        r.put(CaptureResult.SCALER_CROP_REGION, crop != null ? crop : (full != null ? new Rect(0, 0, full.getWidth(), full.getHeight()) : new Rect()));
        r.put(CaptureResult.CONTROL_AF_REGIONS, req.get(CaptureRequest.CONTROL_AF_REGIONS));
        r.put(CaptureResult.CONTROL_AE_REGIONS, req.get(CaptureRequest.CONTROL_AE_REGIONS));
        r.put(CaptureResult.CONTROL_AWB_REGIONS, req.get(CaptureRequest.CONTROL_AWB_REGIONS));
        return r;
    }
}
