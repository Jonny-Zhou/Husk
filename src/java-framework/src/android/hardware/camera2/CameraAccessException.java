package android.hardware.camera2;

/** A camera could not be opened or used. */
public class CameraAccessException extends android.util.AndroidException {
    public static final int CAMERA_DISABLED = 1;
    public static final int CAMERA_DISCONNECTED = 2;
    public static final int CAMERA_ERROR = 3;
    public static final int CAMERA_IN_USE = 4;
    public static final int MAX_CAMERAS_IN_USE = 5;

    private final int mReason;
    public CameraAccessException(int reason) { super("Camera access failed: " + reason); mReason = reason; }
    public CameraAccessException(int reason, String message) { super(message); mReason = reason; }
    public CameraAccessException(int reason, String message, Throwable cause) { super(message, cause); mReason = reason; }
    public int getReason() { return mReason; }
}
