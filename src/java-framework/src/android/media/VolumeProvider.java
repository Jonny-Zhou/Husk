package android.media;

/**
 * Remote-playback volume control for a media session. The constructor values
 * are kept, setCurrentVolume reports through the callback, and the adjust
 * hooks are concrete no-ops for subclasses to override.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public abstract class VolumeProvider {
    public static final int VOLUME_CONTROL_FIXED = 0;
    public static final int VOLUME_CONTROL_RELATIVE = 1;
    public static final int VOLUME_CONTROL_ABSOLUTE = 2;

    private final int mVolumeControl;
    private final int mMaxVolume;
    private final String mVolumeControlId;
    private int mCurrentVolume;
    private Callback mCallback;

    public VolumeProvider(int volumeControl, int maxVolume, int currentVolume) {
        this(volumeControl, maxVolume, currentVolume, null);
    }

    public VolumeProvider(int volumeControl, int maxVolume, int currentVolume, String volumeControlId) {
        mVolumeControl = volumeControl;
        mMaxVolume = maxVolume;
        mCurrentVolume = currentVolume;
        mVolumeControlId = volumeControlId;
    }

    public int getVolumeControl() { return mVolumeControl; }
    public int getMaxVolume() { return mMaxVolume; }
    public int getCurrentVolume() { return mCurrentVolume; }
    public String getVolumeControlId() { return mVolumeControlId; }

    public void setCurrentVolume(int currentVolume) {
        mCurrentVolume = currentVolume;
        Callback cb = mCallback;
        if (cb != null) {
            try { cb.onVolumeChanged(this); } catch (Throwable ignored) {}
        }
    }

    public void setCallback(Callback callback) { mCallback = callback; }

    public void onSetVolumeTo(int volume) {}
    public void onAdjustVolume(int direction) {}

    public static abstract class Callback {
        protected Callback() {}

        public abstract void onVolumeChanged(VolumeProvider volumeProvider);
    }
}
