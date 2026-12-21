package android.hardware.camera2.params;

import android.graphics.SurfaceTexture;
import android.util.Size;
import android.view.Surface;
import java.util.ArrayList;
import java.util.List;

/** One output stream of a capture session. */
public final class OutputConfiguration implements android.os.Parcelable {
    public static final int SURFACE_GROUP_ID_NONE = -1;
    public static final int ROTATION_0 = 0, ROTATION_90 = 1, ROTATION_180 = 2, ROTATION_270 = 3;
    public static final int MIRROR_MODE_AUTO = 0, MIRROR_MODE_NONE = 1, MIRROR_MODE_H = 2, MIRROR_MODE_V = 3;
    public static final int TIMESTAMP_BASE_DEFAULT = 0, TIMESTAMP_BASE_SENSOR = 1, TIMESTAMP_BASE_MONOTONIC = 2,
        TIMESTAMP_BASE_REALTIME = 3, TIMESTAMP_BASE_CHOREOGRAPHER_SYNCED = 4, TIMESTAMP_BASE_READOUT_SENSOR = 5;

    private final int mSurfaceGroupId;
    private final List<Surface> mSurfaces = new ArrayList<>();
    private final Size mDeferredSize;
    private final Class<?> mDeferredClass;
    private int mMirrorMode = MIRROR_MODE_AUTO;
    private int mRotation = ROTATION_0;
    private int mTimestampBase = TIMESTAMP_BASE_DEFAULT;
    private long mStreamUseCase;
    private long mDynamicRangeProfile = 1L;   /* DynamicRangeProfiles.STANDARD */

    public OutputConfiguration(Surface surface) { this(SURFACE_GROUP_ID_NONE, surface); }
    public OutputConfiguration(int surfaceGroupId, Surface surface) {
        if (surface == null) throw new IllegalArgumentException("surface was null");
        mSurfaceGroupId = surfaceGroupId; mDeferredSize = null; mDeferredClass = null;
        mSurfaces.add(surface);
    }
    public OutputConfiguration(Size surfaceSize, Class<?> klass) { this(SURFACE_GROUP_ID_NONE, surfaceSize, klass); }
    public OutputConfiguration(int surfaceGroupId, Size surfaceSize, Class<?> klass) {
        mSurfaceGroupId = surfaceGroupId; mDeferredSize = surfaceSize; mDeferredClass = klass;
    }
    OutputConfiguration(android.os.Parcel in) { mSurfaceGroupId = SURFACE_GROUP_ID_NONE; mDeferredSize = null; mDeferredClass = null; }

    public Surface getSurface() {
        if (!mSurfaces.isEmpty()) return mSurfaces.get(0);
        if (mDeferredSize != null) {
            SurfaceTexture t = new SurfaceTexture(0);
            t.setDefaultBufferSize(mDeferredSize.getWidth(), mDeferredSize.getHeight());
            Surface s = new Surface(t);
            mSurfaces.add(s);
            return s;
        }
        return null;
    }
    public List<Surface> getSurfaces() { return new ArrayList<>(mSurfaces); }
    public void addSurface(Surface surface) { if (surface != null && !mSurfaces.contains(surface)) mSurfaces.add(surface); }
    public void removeSurface(Surface surface) { mSurfaces.remove(surface); }
    public int getSurfaceGroupId() { return mSurfaceGroupId; }
    public Size getDeferredSize() { return mDeferredSize; }
    public Class<?> getDeferredClass() { return mDeferredClass; }
    public void enableSurfaceSharing() {}
    public boolean isSurfaceSharingEnabled() { return false; }
    public void setMirrorMode(int mirrorMode) { mMirrorMode = mirrorMode; }
    public int getMirrorMode() { return mMirrorMode; }
    public void setRotation(int rotation) { mRotation = rotation; }
    public int getRotation() { return mRotation; }
    public void setTimestampBase(int timestampBase) { mTimestampBase = timestampBase; }
    public int getTimestampBase() { return mTimestampBase; }
    public void setStreamUseCase(long streamUseCase) { mStreamUseCase = streamUseCase; }
    public long getStreamUseCase() { return mStreamUseCase; }
    public void setDynamicRangeProfile(long dynamicRangeProfile) { mDynamicRangeProfile = dynamicRangeProfile; }
    public long getDynamicRangeProfile() { return mDynamicRangeProfile; }
    public int getMaxSharedSurfaceCount() { return 1; }
    public void setPhysicalCameraId(String physicalCameraId) {}
    public String getPhysicalCameraId() { return null; }
    public void setDataSpace(int dataSpace) {}
    public int getDataSpace() { return 0; }
    public int describeContents() { return 0; }
    public void writeToParcel(android.os.Parcel dest, int flags) {}
    public static final android.os.Parcelable.Creator<OutputConfiguration> CREATOR = new android.os.Parcelable.Creator<OutputConfiguration>() {
        public OutputConfiguration createFromParcel(android.os.Parcel in) { return new OutputConfiguration(in); }
        public OutputConfiguration[] newArray(int size) { return new OutputConfiguration[size]; }
    };
}
