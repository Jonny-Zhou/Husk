package husk;

/** AVPlayer under android.media.MediaPlayer: HLS and progressive streams and
 * files decode in hardware (the same VideoToolbox the MediaCodec path uses),
 * frames come out as pixel buffers the player draws into its Surface. */
public class MediaPlayerNative {
    public static native long create();
    /** 0 opened; -1 the format is not one AVPlayer plays; -2 it could not be read */
    public static native int open(long h, String url, String headers);
    public static native boolean hasVideo(long h);
    public static native int videoWidth(long h);
    public static native int videoHeight(long h);
    public static native int durationMs(long h);
    public static native void play(long h);
    public static native void pause(long h);
    public static native void seek(long h, int ms);
    public static native int positionMs(long h);
    public static native int bufferedMs(long h);
    public static native void setVolume(long h, float v);
    public static native void setRate(long h, float rate);
    /** The video track's rotation in degrees (0/90/180/270); frames come out unrotated. */
    public static native int rotation(long h);
    /** A frame's natural (unrotated) pixel size. */
    public static native int frameWidth(long frame);
    public static native int frameHeight(long frame);
    /** 0 none, 1 ended, 2 error, 3 seek done, 4 buffering start, 5 buffering end, 6 size changed, 7 first frame */
    public static native int pollEvent(long h);
    public static native long nextFrame(long h);
    public static native boolean renderFrame(long frame, android.graphics.Bitmap dst);
    public static native void freeFrame(long frame);
    public static native void destroy(long h);
}
