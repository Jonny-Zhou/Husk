package husk;

/** The camera behind android.hardware.camera2 / android.hardware.Camera (husk-tl-dvm-camera.m). */
public final class CameraNative {
    private CameraNative() {}
    public static native String[] cameraIds();
    /** nums = { facing (0 front, 1 back), sensorOrientation, flash, maxW, maxH, fpsMin, fpsMax, focalBits, maxZoomBits, minFocusBits }
     *  objs = { String[] previewSizes "WxH", String[] jpegSizes, int[] fpsRanges, float[] focalLengths, float[] apertures } */
    public static native boolean cameraInfo(String id, long[] nums, Object[] objs);
    /** Session handle; 0 = no such camera / failed, -1 = camera permission denied. */
    public static native long open(String id);
    public static native boolean configure(long h, int previewW, int previewH, int fps, boolean wantStill);
    public static native void start(long h);
    public static native void stop(long h);
    /** Next preview frame handle (0: none yet); info = { ptsUs, width, height }. */
    public static native long nextFrame(long h, long[] info);
    public static native boolean renderFrame(long frame, android.graphics.Bitmap dst);
    public static native void freeFrame(long frame);
    /** JPEG still; flashMode 0 off, 1 on, 2 auto; info = { width, height }. */
    public static native byte[] captureStill(long h, int flashMode, long[] info);
    public static native void setTorch(long h, boolean on);
    public static native void setFocusPoint(long h, float x, float y);
    public static native void setZoom(long h, float ratio);
    public static native void close(long h);
}
