package android.hardware.camera2;

import android.os.Handler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** Opens cameras and reports their capabilities. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class CameraManager {
    private final Map<String, CameraCharacteristics> mCharacteristics = new HashMap<>();
    private final Map<String, HuskCameraDevice> mOpen = new HashMap<>();

    public CameraManager() {}

    public String[] getCameraIdList() throws CameraAccessException {
        return husk.CameraNative.cameraIds();
    }

    public CameraCharacteristics getCameraCharacteristics(String cameraId) throws CameraAccessException {
        synchronized (mCharacteristics) {
            CameraCharacteristics c = mCharacteristics.get(cameraId);
            if (c == null) {
                boolean known = false;
                for (String id : getCameraIdList()) if (id.equals(cameraId)) known = true;
                if (!known) throw new IllegalArgumentException("camera id " + cameraId + " does not exist");
                c = new CameraCharacteristics(cameraId);
                mCharacteristics.put(cameraId, c);
            }
            return c;
        }
    }

    public void openCamera(String cameraId, CameraDevice.StateCallback callback, Handler handler) throws CameraAccessException {
        openCamera(cameraId, executorOf(handler), callback);
    }

    public void openCamera(String cameraId, Executor executor, CameraDevice.StateCallback callback) throws CameraAccessException {
        if (callback == null) throw new IllegalArgumentException("callback was null");
        Handler h = CameraDevice.huskHandler(executor);
        synchronized (mOpen) {
            if (mOpen.containsKey(cameraId)) {
                h.post(() -> callback.onError(null, CameraDevice.StateCallback.ERROR_CAMERA_IN_USE));
                return;
            }
        }
        long nativeHandle = husk.CameraNative.open(cameraId);
        if (nativeHandle == -1) throw new SecurityException("Camera permission denied");
        if (nativeHandle == 0) {
            h.post(() -> callback.onError(null, CameraDevice.StateCallback.ERROR_CAMERA_DEVICE));
            return;
        }
        HuskCameraDevice device = new HuskCameraDevice(cameraId, nativeHandle, callback, h, getCameraCharacteristics(cameraId));
        synchronized (mOpen) { mOpen.put(cameraId, device); }
        device.huskOpened();
    }

    private static Executor executorOf(Handler handler) {
        Handler h = handler != null ? handler : new Handler(android.os.Looper.getMainLooper());
        return h::post;
    }

    public void registerAvailabilityCallback(AvailabilityCallback callback, Handler handler) {}
    public void registerAvailabilityCallback(Executor executor, AvailabilityCallback callback) {}
    public void unregisterAvailabilityCallback(AvailabilityCallback callback) {}
    public void registerTorchCallback(TorchCallback callback, Handler handler) {}
    public void registerTorchCallback(Executor executor, TorchCallback callback) {}
    public void unregisterTorchCallback(TorchCallback callback) {}
    public void setTorchMode(String cameraId, boolean enabled) throws CameraAccessException {
        synchronized (mOpen) {
            HuskCameraDevice d = mOpen.get(cameraId);
            if (d != null) husk.CameraNative.setTorch(d.huskNative(), enabled);
        }
    }
    public CameraCharacteristics getCameraCharacteristics(String cameraId, int deviceStateSensorOrientation) throws CameraAccessException {
        return getCameraCharacteristics(cameraId);
    }
    public java.util.Set<String> getConcurrentCameraIds() { return java.util.Collections.emptySet(); }
    public List<java.util.Set<String>> getConcurrentCameraIdsList() { return new ArrayList<>(); }
    public boolean isConcurrentSessionConfigurationSupported(java.util.Map<String, android.hardware.camera2.params.SessionConfiguration> cameraIdAndSessionConfig) { return false; }
    public CameraExtensionCharacteristics getCameraExtensionCharacteristics(String cameraId) throws CameraAccessException {
        getCameraCharacteristics(cameraId);
        return new CameraExtensionCharacteristics(husk.ContextImpl.app(), cameraId, new java.util.HashMap<>());
    }

    public static abstract class AvailabilityCallback {
        public void onCameraAvailable(String cameraId) {}
        public void onCameraUnavailable(String cameraId) {}
        public void onCameraAccessPrioritiesChanged() {}
        public void onPhysicalCameraAvailable(String cameraId, String physicalCameraId) {}
        public void onPhysicalCameraUnavailable(String cameraId, String physicalCameraId) {}
    }

    public static abstract class TorchCallback {
        public void onTorchModeUnavailable(String cameraId) {}
        public void onTorchModeChanged(String cameraId, boolean enabled) {}
        public void onTorchStrengthLevelChanged(String cameraId, int newStrengthLevel) {}
    }
}
