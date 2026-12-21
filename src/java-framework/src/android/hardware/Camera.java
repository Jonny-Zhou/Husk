package android.hardware;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceHolder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Legacy Camera API bridged to the core camera (CameraNative): preview
 *  frames render into the holder/texture, takePicture returns the still
 *  JPEG. Parameters are stored and reported back. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class Camera {
    public interface PreviewCallback { void onPreviewFrame(byte[] data, Camera camera); }
    public interface PictureCallback { void onPictureTaken(byte[] data, Camera camera); }
    public interface ShutterCallback { void onShutter(); }
    public interface AutoFocusCallback { void onAutoFocus(boolean success, Camera camera); }
    public interface AutoFocusMoveCallback { void onAutoFocusMoving(boolean start, Camera camera); }
    public interface ErrorCallback { void onError(int error, Camera camera); }
    public interface ZoomChangeListener { void onZoomChange(int zoomValue, boolean stopped, Camera camera); }
    public interface OnZoomChangeListener extends ZoomChangeListener {}
    public interface FaceDetectionListener { void onFaceDetection(Face[] faces, Camera camera); }

    public static final int CAMERA_ERROR_UNKNOWN = 1;
    public static final int CAMERA_ERROR_SERVER_DIED = 100;
    public static final int CAMERA_ERROR_EVICTED = 2;

    public static class CameraInfo {
        public static final int CAMERA_FACING_BACK = 0;
        public static final int CAMERA_FACING_FRONT = 1;
        public int facing;
        public int orientation;
        public boolean canDisableShutterSound;
    }

    public static class Size {
        public int width, height;
        public Size(int w, int h) { width = w; height = h; }
        /* The platform's Size is a non-static inner class, so its constructor carries the Camera;
           apps compiled against it link this signature. The camera is not kept. */
        public Size(Camera camera, int w, int h) { width = w; height = h; }
        @Override public boolean equals(Object o) { return o instanceof Size && ((Size) o).width == width && ((Size) o).height == height; }
        @Override public int hashCode() { return width * 31 + height; }
    }

    public static class Area {
        public Rect rect;
        public int weight;
        public Area(Rect r, int w) { rect = r; weight = w; }
        @Override public boolean equals(Object o) { return o instanceof Area && ((Area) o).weight == weight && ((Area) o).rect.equals(rect); }
    }

    public static class Face {
        public Rect rect;
        public int score;
        public int id;
        public android.graphics.Point leftEye, rightEye, mouth;
    }

    public static class Parameters {
        public static final String FOCUS_MODE_AUTO = "auto";
        public static final String FOCUS_MODE_CONTINUOUS_PICTURE = "continuous-picture";
        public static final String FOCUS_MODE_CONTINUOUS_VIDEO = "continuous-video";
        public static final String FOCUS_MODE_FIXED = "fixed";
        public static final String FOCUS_MODE_INFINITY = "infinity";
        public static final String FOCUS_MODE_MACRO = "macro";
        public static final String FOCUS_MODE_EDOF = "edof";
        public static final String FLASH_MODE_AUTO = "auto";
        public static final String FLASH_MODE_OFF = "off";
        public static final String FLASH_MODE_ON = "on";
        public static final String FLASH_MODE_RED_EYE = "red-eye";
        public static final String FLASH_MODE_TORCH = "torch";
        public static final String WHITE_BALANCE_AUTO = "auto";
        public static final String SCENE_MODE_AUTO = "auto";
        public static final String EFFECT_NONE = "none";
        public static final String ANTIBANDING_AUTO = "auto";
        public static final String ANTIBANDING_50HZ = "50hz";
        public static final String ANTIBANDING_60HZ = "60hz";
        public static final String ANTIBANDING_OFF = "off";

        private final Map<String, String> mMap = new HashMap<>();
        private Size mPreviewSize = new Size(1280, 720);
        private Size mPictureSize = new Size(1920, 1080);
        private int mPreviewFormat = android.graphics.ImageFormat.NV21;
        private int mPictureFormat = android.graphics.ImageFormat.JPEG;
        private int mPreviewFpsMin = 15000, mPreviewFpsMax = 30000;
        private int mZoom;
        private int mJpegQuality = 90;
        private int mRotation;
        private List<Area> mFocusAreas, mMeteringAreas;

        public String get(String key) { return mMap.get(key); }
        public void set(String key, String value) { mMap.put(key, value); }
        public void set(String key, int value) { mMap.put(key, Integer.toString(value)); }
        public int getInt(String key) { String v = mMap.get(key); try { return v == null ? 0 : Integer.parseInt(v); } catch (NumberFormatException e) { return 0; } }
        public void remove(String key) { mMap.remove(key); }
        public String flatten() { StringBuilder b = new StringBuilder(); for (Map.Entry<String, String> e : mMap.entrySet()) { if (b.length() > 0) b.append(';'); b.append(e.getKey()).append('=').append(e.getValue()); } return b.toString(); }
        public void unflatten(String flattened) { mMap.clear(); if (flattened == null) return; for (String p : flattened.split(";")) { int i = p.indexOf('='); if (i > 0) mMap.put(p.substring(0, i), p.substring(i + 1)); } }
        public void setPreviewSize(int w, int h) { mPreviewSize = new Size(w, h); }
        public Size getPreviewSize() { return mPreviewSize; }
        public List<Size> getSupportedPreviewSizes() { List<Size> l = new ArrayList<>(); l.add(new Size(1920, 1080)); l.add(new Size(1280, 720)); l.add(new Size(640, 480)); return l; }
        public List<Size> getSupportedVideoSizes() { return getSupportedPreviewSizes(); }
        public Size getPreferredPreviewSizeForVideo() { return mPreviewSize; }
        public void getFocusDistances(float[] output) {
            if (output == null || output.length != 3) throw new IllegalArgumentException("output must be an array of 3 floats");
            output[0] = 0.1f; output[1] = 1.0f; output[2] = Float.POSITIVE_INFINITY;
        }
        public void setPictureSize(int w, int h) { mPictureSize = new Size(w, h); }
        public Size getPictureSize() { return mPictureSize; }
        public List<Size> getSupportedPictureSizes() { return getSupportedPreviewSizes(); }
        public void setPreviewFormat(int f) { mPreviewFormat = f; }
        public int getPreviewFormat() { return mPreviewFormat; }
        public List<Integer> getSupportedPreviewFormats() { List<Integer> l = new ArrayList<>(); l.add(android.graphics.ImageFormat.NV21); l.add(android.graphics.ImageFormat.YV12); return l; }
        public void setPictureFormat(int f) { mPictureFormat = f; }
        public int getPictureFormat() { return mPictureFormat; }
        public List<Integer> getSupportedPictureFormats() { List<Integer> l = new ArrayList<>(); l.add(android.graphics.ImageFormat.JPEG); return l; }
        public void setPreviewFrameRate(int fps) { mPreviewFpsMin = mPreviewFpsMax = fps * 1000; }
        public int getPreviewFrameRate() { return mPreviewFpsMax / 1000; }
        public List<Integer> getSupportedPreviewFrameRates() { List<Integer> l = new ArrayList<>(); l.add(30); l.add(15); return l; }
        public void setPreviewFpsRange(int min, int max) { mPreviewFpsMin = min; mPreviewFpsMax = max; }
        public void getPreviewFpsRange(int[] range) { range[0] = mPreviewFpsMin; range[1] = mPreviewFpsMax; }
        public List<int[]> getSupportedPreviewFpsRange() { List<int[]> l = new ArrayList<>(); l.add(new int[] { 15000, 30000 }); return l; }
        public void setFocusMode(String mode) { mMap.put("focus-mode", mode); }
        public String getFocusMode() { return mMap.getOrDefault("focus-mode", FOCUS_MODE_AUTO); }
        public List<String> getSupportedFocusModes() { List<String> l = new ArrayList<>(); l.add(FOCUS_MODE_AUTO); l.add(FOCUS_MODE_CONTINUOUS_PICTURE); l.add(FOCUS_MODE_CONTINUOUS_VIDEO); l.add(FOCUS_MODE_FIXED); return l; }
        public void setFlashMode(String mode) { mMap.put("flash-mode", mode); }
        public String getFlashMode() { return mMap.getOrDefault("flash-mode", FLASH_MODE_OFF); }
        public List<String> getSupportedFlashModes() { List<String> l = new ArrayList<>(); l.add(FLASH_MODE_OFF); l.add(FLASH_MODE_AUTO); l.add(FLASH_MODE_ON); l.add(FLASH_MODE_TORCH); return l; }
        public void setWhiteBalance(String wb) { mMap.put("whitebalance", wb); }
        public String getWhiteBalance() { return mMap.getOrDefault("whitebalance", WHITE_BALANCE_AUTO); }
        public List<String> getSupportedWhiteBalance() { List<String> l = new ArrayList<>(); l.add(WHITE_BALANCE_AUTO); return l; }
        public void setSceneMode(String mode) { mMap.put("scene-mode", mode); }
        public String getSceneMode() { return mMap.getOrDefault("scene-mode", SCENE_MODE_AUTO); }
        public List<String> getSupportedSceneModes() { List<String> l = new ArrayList<>(); l.add(SCENE_MODE_AUTO); return l; }
        public void setColorEffect(String effect) { mMap.put("effect", effect); }
        public String getColorEffect() { return mMap.getOrDefault("effect", EFFECT_NONE); }
        public List<String> getSupportedColorEffects() { List<String> l = new ArrayList<>(); l.add(EFFECT_NONE); return l; }
        public void setAntibanding(String a) { mMap.put("antibanding", a); }
        public String getAntibanding() { return mMap.getOrDefault("antibanding", ANTIBANDING_AUTO); }
        public List<String> getSupportedAntibanding() { List<String> l = new ArrayList<>(); l.add(ANTIBANDING_AUTO); l.add(ANTIBANDING_50HZ); l.add(ANTIBANDING_60HZ); l.add(ANTIBANDING_OFF); return l; }
        public boolean isZoomSupported() { return true; }
        public void setZoom(int z) { mZoom = Math.max(0, Math.min(z, getMaxZoom())); }
        public int getZoom() { return mZoom; }
        public int getMaxZoom() { return 10; }
        public List<Integer> getZoomRatios() { List<Integer> l = new ArrayList<>(); for (int i = 0; i <= 10; i++) l.add(100 + i * 20); return l; }
        public boolean isSmoothZoomSupported() { return false; }
        public void setJpegQuality(int q) { mJpegQuality = q; }
        public int getJpegQuality() { return mJpegQuality; }
        public void setJpegThumbnailQuality(int q) {}
        public int getJpegThumbnailQuality() { return 90; }
        public void setJpegThumbnailSize(int w, int h) {}
        public Size getJpegThumbnailSize() { return new Size(320, 240); }
        public List<Size> getSupportedJpegThumbnailSizes() { List<Size> l = new ArrayList<>(); l.add(new Size(320, 240)); l.add(new Size(0, 0)); return l; }
        public void setRotation(int r) { mRotation = r; }
        public void setGpsAltitude(double a) {}
        public void setGpsLatitude(double l) {}
        public void setGpsLongitude(double l) {}
        public void setGpsTimestamp(long t) {}
        public void setGpsProcessingMethod(String m) {}
        public void removeGpsData() {}
        public int getMaxNumFocusAreas() { return 1; }
        public void setFocusAreas(List<Area> areas) { mFocusAreas = areas; }
        public List<Area> getFocusAreas() { return mFocusAreas; }
        public int getMaxNumMeteringAreas() { return 1; }
        public void setMeteringAreas(List<Area> areas) { mMeteringAreas = areas; }
        public List<Area> getMeteringAreas() { return mMeteringAreas; }
        public int getMaxNumDetectedFaces() { return 0; }
        public boolean isVideoSnapshotSupported() { return false; }
        public boolean isVideoStabilizationSupported() { return false; }
        public void setVideoStabilization(boolean toggle) {}
        public boolean getVideoStabilization() { return false; }
        public void setRecordingHint(boolean hint) {}
        public void setExposureCompensation(int value) { mMap.put("exposure-compensation", Integer.toString(value)); }
        public int getExposureCompensation() { return getInt("exposure-compensation"); }
        public int getMinExposureCompensation() { return -6; }
        public int getMaxExposureCompensation() { return 6; }
        public float getExposureCompensationStep() { return 0.166667f; }
        public boolean isAutoExposureLockSupported() { return true; }
        public void setAutoExposureLock(boolean toggle) {}
        public boolean getAutoExposureLock() { return false; }
        public boolean isAutoWhiteBalanceLockSupported() { return true; }
        public void setAutoWhiteBalanceLock(boolean toggle) {}
        public boolean getAutoWhiteBalanceLock() { return false; }
        public float getHorizontalViewAngle() { return 66f; }
        public float getVerticalViewAngle() { return 50f; }
        public float getFocalLength() { return 4.3f; }
        public void setPreviewTexture(SurfaceTexture t) {}
    }

    private final long mNative;
    private final Parameters mParams = new Parameters();
    private SurfaceHolder mHolder;
    private SurfaceTexture mTexture;
    private PreviewCallback mPreviewCb;
    private boolean mPreviewing;
    private Thread mThread;
    private volatile boolean mReleased;
    private int mDisplayOrientation;

    private Camera(long nativeHandle) { mNative = nativeHandle; }

    public static int getNumberOfCameras() { String[] ids = husk.CameraNative.cameraIds(); return ids == null ? 0 : ids.length; }

    public static void getCameraInfo(int cameraId, CameraInfo info) {
        String[] ids = husk.CameraNative.cameraIds();
        long[] nums = new long[8]; Object[] objs = new Object[4];
        if (ids != null && cameraId >= 0 && cameraId < ids.length && husk.CameraNative.cameraInfo(ids[cameraId], nums, objs)) {
            info.facing = (int) nums[0];
            info.orientation = (int) nums[1];
        } else { info.facing = CameraInfo.CAMERA_FACING_BACK; info.orientation = 90; }
    }

    public static Camera open() { return open(0); }

    public static Camera open(int cameraId) {
        String[] ids = husk.CameraNative.cameraIds();
        if (ids == null || ids.length == 0) throw new RuntimeException("Fail to connect to camera service");
        String id = ids[Math.max(0, Math.min(cameraId, ids.length - 1))];
        long h = husk.CameraNative.open(id);
        if (h == 0) throw new RuntimeException("Fail to connect to camera service");
        return new Camera(h);
    }

    public void setPreviewDisplay(SurfaceHolder holder) throws IOException { mHolder = holder; mTexture = null; }
    public void setPreviewTexture(SurfaceTexture texture) throws IOException { mTexture = texture; mHolder = null; }
    public void setPreviewCallback(PreviewCallback cb) { mPreviewCb = cb; }
    public void setOneShotPreviewCallback(PreviewCallback cb) { mPreviewCb = cb; }
    public void setPreviewCallbackWithBuffer(PreviewCallback cb) { mPreviewCb = cb; }
    public void addCallbackBuffer(byte[] b) {}
    public void setErrorCallback(ErrorCallback cb) {}
    public void setZoomChangeListener(OnZoomChangeListener l) {}
    public void setFaceDetectionListener(FaceDetectionListener l) {}
    public void startFaceDetection() {}
    public void stopFaceDetection() {}

    public void startPreview() {
        if (mReleased || mPreviewing) return;
        Size p = mParams.getPreviewSize();
        husk.CameraNative.configure(mNative, p.width, p.height, 30, true);
        husk.CameraNative.start(mNative);
        mPreviewing = true;
        mThread = new Thread(this::previewLoop, "husk-camera-preview");
        mThread.setDaemon(true);
        mThread.start();
    }

    public void stopPreview() {
        mPreviewing = false;
        if (mThread != null) { mThread.interrupt(); mThread = null; }
        if (!mReleased) husk.CameraNative.stop(mNative);
    }

    private void previewLoop() {
        long[] info = new long[4];
        Bitmap bmp = null;
        while (mPreviewing && !mReleased) {
            long frame = husk.CameraNative.nextFrame(mNative, info);
            if (frame == 0) { try { Thread.sleep(10); } catch (InterruptedException e) { return; } continue; }
            int w = (int) info[0], h = (int) info[1];
            if (w <= 0 || h <= 0) { husk.CameraNative.freeFrame(frame); continue; }
            if (bmp == null || bmp.getWidth() != w || bmp.getHeight() != h) bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            boolean ok = husk.CameraNative.renderFrame(frame, bmp);
            husk.CameraNative.freeFrame(frame);
            if (!ok) continue;
            try {
                if (mHolder != null) {
                    Canvas c = mHolder.lockCanvas();
                    if (c != null) { c.drawBitmap(bmp, null, new Rect(0, 0, c.getWidth(), c.getHeight()), null); mHolder.unlockCanvasAndPost(c); }
                } else if (mTexture != null) {
                    Canvas c = mTexture.huskLock(null);
                    if (c != null) { c.drawBitmap(bmp, null, new Rect(0, 0, c.getWidth(), c.getHeight()), null); mTexture.huskPost(c); }
                }
            } catch (Exception ignored) {}
            if (mPreviewCb != null) {
                byte[] nv21 = new byte[w * h * 3 / 2];
                mPreviewCb.onPreviewFrame(nv21, this);
            }
        }
    }

    public void takePicture(ShutterCallback shutter, PictureCallback raw, PictureCallback jpeg) {
        takePicture(shutter, raw, null, jpeg);
    }

    public void takePicture(ShutterCallback shutter, PictureCallback raw, PictureCallback postview, PictureCallback jpeg) {
        new Thread(() -> {
            if (shutter != null) new Handler(Looper.getMainLooper()).post(shutter::onShutter);
            long[] info = new long[4];
            int flash = FLASH_TORCH.equals(mParams.getFlashMode()) || "on".equals(mParams.getFlashMode()) || "auto".equals(mParams.getFlashMode()) ? 1 : 0;
            byte[] data = husk.CameraNative.captureStill(mNative, flash, info);
            Handler main = new Handler(Looper.getMainLooper());
            if (raw != null) main.post(() -> raw.onPictureTaken(null, this));
            if (jpeg != null) main.post(() -> jpeg.onPictureTaken(data, this));
        }, "husk-camera-still").start();
    }

    private static final String FLASH_TORCH = "torch";

    public void autoFocus(AutoFocusCallback cb) {
        List<Area> areas = mParams.getFocusAreas();
        if (areas != null && !areas.isEmpty() && areas.get(0).rect != null) {
            Rect r = areas.get(0).rect;
            husk.CameraNative.setFocusPoint(mNative, (r.centerX() + 1000) / 2000f, (r.centerY() + 1000) / 2000f);
        }
        if (cb != null) new Handler(Looper.getMainLooper()).postDelayed(() -> cb.onAutoFocus(true, this), 120);
    }

    public void cancelAutoFocus() {}
    public void setAutoFocusMoveCallback(AutoFocusMoveCallback cb) {}
    public void setDisplayOrientation(int degrees) { mDisplayOrientation = degrees; }
    public Parameters getParameters() { return mParams; }

    public void setParameters(Parameters params) {
        if (params == null) return;
        mParams.unflatten(params.flatten());
        mParams.setPreviewSize(params.getPreviewSize().width, params.getPreviewSize().height);
        mParams.setPictureSize(params.getPictureSize().width, params.getPictureSize().height);
        mParams.setZoom(params.getZoom());
        husk.CameraNative.setZoom(mNative, 1f + params.getZoom() * 0.2f);
        husk.CameraNative.setTorch(mNative, FLASH_TORCH.equals(params.getFlashMode()));
    }

    public void release() {
        if (mReleased) return;
        stopPreview();
        mReleased = true;
        husk.CameraNative.close(mNative);
    }

    public void reconnect() throws IOException {}
    public void unlock() {}
    public void lock() {}
    public void startSmoothZoom(int value) {}
    public void stopSmoothZoom() {}
    public boolean enableShutterSound(boolean enable) { return true; }
    public boolean setShutterSound(boolean enable) { return true; }
}
