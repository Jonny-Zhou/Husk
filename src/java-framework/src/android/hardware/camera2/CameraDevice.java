package android.hardware.camera2;

import android.os.Handler;
import android.view.Surface;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/** An opened camera. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public abstract class CameraDevice implements AutoCloseable {
    public static final int TEMPLATE_PREVIEW = 1;
    public static final int TEMPLATE_STILL_CAPTURE = 2;
    public static final int TEMPLATE_RECORD = 3;
    public static final int TEMPLATE_VIDEO_SNAPSHOT = 4;
    public static final int TEMPLATE_ZERO_SHUTTER_LAG = 5;
    public static final int TEMPLATE_MANUAL = 6;
    public static final int SESSION_OPERATION_MODE_NORMAL = 0;
    public static final int SESSION_OPERATION_MODE_CONSTRAINED_HIGH_SPEED = 1;
    public static final int SESSION_OPERATION_MODE_SHARED = 2;
    public static final int SESSION_OPERATION_MODE_VENDOR_START = 32768;
    public static final int AUDIO_RESTRICTION_NONE = 0;
    public static final int AUDIO_RESTRICTION_VIBRATION = 1;
    public static final int AUDIO_RESTRICTION_VIBRATION_SOUND = 3;

    public CameraDevice() {}

    public abstract String getId();
    public abstract CaptureRequest.Builder createCaptureRequest(int templateType) throws CameraAccessException;
    public CaptureRequest.Builder createCaptureRequest(int templateType, Set<String> physicalCameraIds) throws CameraAccessException {
        return createCaptureRequest(templateType);
    }
    public abstract CaptureRequest.Builder createReprocessCaptureRequest(TotalCaptureResult inputResult) throws CameraAccessException;
    public abstract void createCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public abstract void createCaptureSessionByOutputConfigurations(List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public void createCaptureSession(android.hardware.camera2.params.SessionConfiguration config) throws CameraAccessException {
        java.util.List<Surface> surfaces = new java.util.ArrayList<>();
        for (android.hardware.camera2.params.OutputConfiguration oc : config.getOutputConfigurations())
            surfaces.addAll(oc.getSurfaces().isEmpty() ? java.util.Collections.singletonList(oc.getSurface()) : oc.getSurfaces());
        createCaptureSession(surfaces, config.getStateCallback(), huskHandler(config.getExecutor()));
    }
    public abstract void createConstrainedHighSpeedCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public abstract void createReprocessableCaptureSession(android.hardware.camera2.params.InputConfiguration inputConfig, List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public abstract void createReprocessableCaptureSessionByConfigurations(android.hardware.camera2.params.InputConfiguration inputConfig, List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public abstract void createCustomCaptureSession(android.hardware.camera2.params.InputConfiguration inputConfig, List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, int sessionMode, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException;
    public void createExtensionSession(android.hardware.camera2.params.ExtensionSessionConfiguration extensionConfiguration) throws CameraAccessException {
        throw new CameraAccessException(CameraAccessException.CAMERA_ERROR, "extensions are not supported");
    }
    public boolean isSessionConfigurationSupported(android.hardware.camera2.params.SessionConfiguration sessionConfig) { return true; }
    public int getCameraAudioRestriction() { return AUDIO_RESTRICTION_NONE; }
    @Override public abstract void close();

    static Handler huskHandler(Executor executor) {
        if (executor == null) return new Handler(android.os.Looper.getMainLooper());
        return new Handler(android.os.Looper.getMainLooper()) {
            @Override public void dispatchMessage(android.os.Message msg) {
                if (msg.getCallback() != null) executor.execute(msg.getCallback());
                else super.dispatchMessage(msg);
            }
        };
    }

    public static abstract class StateCallback {
        public static final int ERROR_CAMERA_IN_USE = 1;
        public static final int ERROR_MAX_CAMERAS_IN_USE = 2;
        public static final int ERROR_CAMERA_DISABLED = 3;
        public static final int ERROR_CAMERA_DEVICE = 4;
        public static final int ERROR_CAMERA_SERVICE = 5;
        public static final int ERROR_DO_NOT_DISTURB_ENABLED = 6;
        public abstract void onOpened(CameraDevice camera);
        public abstract void onDisconnected(CameraDevice camera);
        public abstract void onError(CameraDevice camera, int error);
        public void onClosed(CameraDevice camera) {}
        public void onCameraAccessPrioritiesChanged() {}
    }
}

/** The device behind CameraManager.openCamera: an AVCaptureSession through husk.CameraNative. */
final class HuskCameraDevice extends CameraDevice {
    private final String mId;
    private final long mNative;
    private final StateCallback mCallback;
    private final Handler mHandler;
    private final CameraCharacteristics mCharacteristics;
    private HuskCaptureSession mSession;
    private boolean mClosed;
    private int mFps = 30;

    HuskCameraDevice(String id, long nativeHandle, StateCallback cb, Handler h, CameraCharacteristics ch) {
        mId = id; mNative = nativeHandle; mCallback = cb; mHandler = h; mCharacteristics = ch;
    }
    void huskOpened() { mHandler.post(() -> mCallback.onOpened(this)); }
    long huskNative() { return mNative; }
    CameraCharacteristics huskCharacteristics() { return mCharacteristics; }
    int huskFps() { return mFps; }
    void huskSetFps(int fps) { mFps = fps; }
    boolean huskClosed() { return mClosed; }

    @Override public String getId() { return mId; }

    @Override public CaptureRequest.Builder createCaptureRequest(int templateType) {
        CaptureRequest.Builder b = new CaptureRequest.Builder(templateType);
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AF_MODE, templateType == TEMPLATE_RECORD || templateType == TEMPLATE_VIDEO_SNAPSHOT
            ? CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO : CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_CAPTURE_INTENT, templateType == TEMPLATE_STILL_CAPTURE ? CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE
            : templateType == TEMPLATE_RECORD ? CameraMetadata.CONTROL_CAPTURE_INTENT_VIDEO_RECORD
            : templateType == TEMPLATE_VIDEO_SNAPSHOT ? CameraMetadata.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT
            : CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW);
        b.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
        return b;
    }

    @Override public CaptureRequest.Builder createReprocessCaptureRequest(TotalCaptureResult inputResult) {
        return createCaptureRequest(TEMPLATE_STILL_CAPTURE);
    }

    @Override public void createCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        if (mClosed) throw new CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED);
        Handler h = handler != null ? handler : new Handler(android.os.Looper.getMainLooper());
        if (outputs == null || outputs.isEmpty()) {
            h.post(() -> callback.onConfigureFailed(null));
            return;
        }
        if (mSession != null) { mSession.close(); mSession = null; }
        int pw = 1280, ph = 720;
        boolean wantStill = false;
        for (Surface s : outputs) {
            if (s.huskImageReader != null) {
                if (s.huskImageReader.getImageFormat() == android.graphics.ImageFormat.JPEG) wantStill = true;
                else { pw = Math.max(pw, s.huskImageReader.getWidth()); ph = Math.max(ph, s.huskImageReader.getHeight()); }
            } else if (s.huskTexture != null) {
                int[] sz = s.huskTexture.huskSize();
                if (sz[0] > 0) { pw = Math.max(pw, sz[0]); ph = Math.max(ph, sz[1]); }
            } else if (s.huskView != null) {
                pw = Math.max(pw, s.huskView.getWidth()); ph = Math.max(ph, s.huskView.getHeight());
            }
        }
        if (pw <= 0) pw = 1280;
        if (ph <= 0) ph = 720;
        if (!husk.CameraNative.configure(mNative, pw, ph, mFps, wantStill)) {
            h.post(() -> callback.onConfigureFailed(null));
            return;
        }
        HuskCaptureSession session = new HuskCaptureSession(this, outputs, callback, h);
        mSession = session;
        h.post(() -> callback.onConfigured(session));
    }

    @Override public void createCaptureSessionByOutputConfigurations(List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        java.util.List<Surface> surfaces = new java.util.ArrayList<>();
        for (android.hardware.camera2.params.OutputConfiguration oc : outputConfigurations) surfaces.add(oc.getSurface());
        createCaptureSession(surfaces, callback, handler);
    }

    @Override public void createConstrainedHighSpeedCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        createCaptureSession(outputs, callback, handler);
    }

    @Override public void createReprocessableCaptureSession(android.hardware.camera2.params.InputConfiguration inputConfig, List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        createCaptureSession(outputs, callback, handler);
    }

    @Override public void createReprocessableCaptureSessionByConfigurations(android.hardware.camera2.params.InputConfiguration inputConfig, List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        createCaptureSessionByOutputConfigurations(outputConfigurations, callback, handler);
    }

    @Override public void createCustomCaptureSession(android.hardware.camera2.params.InputConfiguration inputConfig, List<android.hardware.camera2.params.OutputConfiguration> outputConfigurations, int sessionMode, CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
        createCaptureSessionByOutputConfigurations(outputConfigurations, callback, handler);
    }

    @Override public void close() {
        if (mClosed) return;
        mClosed = true;
        if (mSession != null) { mSession.close(); mSession = null; }
        husk.CameraNative.close(mNative);
        mHandler.post(() -> mCallback.onClosed(this));
    }
}
