package android.hardware.camera2.params;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** A capture session's configuration: outputs, callback executor and state callback. */
public final class SessionConfiguration implements android.os.Parcelable {
    public static final int SESSION_REGULAR = 0;
    public static final int SESSION_HIGH_SPEED = 1;
    public static final int SESSION_SHARED = 2;
    public static final int SESSION_VENDOR_START = 32768;

    private final int mSessionType;
    private final List<OutputConfiguration> mOutputs;
    private final Executor mExecutor;
    private final CameraCaptureSession.StateCallback mCallback;
    private InputConfiguration mInput;
    private CaptureRequest mSessionParameters;
    private android.graphics.ColorSpace.Named mColorSpace;

    public SessionConfiguration(int sessionType, List<OutputConfiguration> outputs, Executor executor, CameraCaptureSession.StateCallback callback) {
        mSessionType = sessionType;
        mOutputs = outputs != null ? new ArrayList<>(outputs) : new ArrayList<>();
        mExecutor = executor;
        mCallback = callback;
    }
    public SessionConfiguration(int sessionType, List<OutputConfiguration> outputs) {
        this(sessionType, outputs, null, null);
    }
    SessionConfiguration(android.os.Parcel in) { this(SESSION_REGULAR, new ArrayList<>()); }

    public int getSessionType() { return mSessionType; }
    public List<OutputConfiguration> getOutputConfigurations() { return new ArrayList<>(mOutputs); }
    public Executor getExecutor() { return mExecutor; }
    public CameraCaptureSession.StateCallback getStateCallback() { return mCallback; }
    public void setInputConfiguration(InputConfiguration input) { mInput = input; }
    public InputConfiguration getInputConfiguration() { return mInput; }
    public void setSessionParameters(CaptureRequest params) { mSessionParameters = params; }
    public CaptureRequest getSessionParameters() { return mSessionParameters; }
    public void setColorSpace(android.graphics.ColorSpace.Named colorSpace) { mColorSpace = colorSpace; }
    public android.graphics.ColorSpace getColorSpace() { return mColorSpace != null ? android.graphics.ColorSpace.get(mColorSpace) : null; }
    public void clearColorSpace() { mColorSpace = null; }
    public int describeContents() { return 0; }
    public void writeToParcel(android.os.Parcel dest, int flags) {}
    public static final android.os.Parcelable.Creator<SessionConfiguration> CREATOR = new android.os.Parcelable.Creator<SessionConfiguration>() {
        public SessionConfiguration createFromParcel(android.os.Parcel in) { return new SessionConfiguration(in); }
        public SessionConfiguration[] newArray(int size) { return new SessionConfiguration[size]; }
    };
}
