package android.hardware.camera2.params;

import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaRecorder;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;
import java.util.ArrayList;
import java.util.List;

/** The sizes and rates a camera can output, from the native format list. */
public final class StreamConfigurationMap {
    private final List<Size> mSizes;
    private final Range<Integer>[] mFpsRanges;
    private final int mMaxFps;

    public StreamConfigurationMap(List<Size> sizes, Range<Integer>[] fpsRanges, int maxFps) {
        mSizes = sizes; mFpsRanges = fpsRanges; mMaxFps = maxFps;
    }

    public Size[] getOutputSizes(Class<?> klass) {
        if (klass == SurfaceTexture.class || klass == SurfaceHolder.class || klass == Surface.class
                || klass == MediaRecorder.class || klass == MediaCodec.class
                || klass == android.media.ImageReader.class) {
            return mSizes.toArray(new Size[0]);
        }
        return null;
    }
    public Size[] getOutputSizes(int format) {
        switch (format) {
            case ImageFormat.JPEG: case ImageFormat.YUV_420_888: case ImageFormat.PRIVATE:
            case ImageFormat.NV21: case ImageFormat.YV12:
                return mSizes.toArray(new Size[0]);
            default:
                return null;
        }
    }
    public int[] getOutputFormats() { return new int[] { ImageFormat.JPEG, ImageFormat.YUV_420_888, ImageFormat.PRIVATE }; }
    public int[] getInputFormats() { return new int[] { ImageFormat.YUV_420_888 }; }
    public Size[] getInputSizes(int format) {
        if (format == ImageFormat.YUV_420_888 || format == ImageFormat.PRIVATE) return mSizes.toArray(new Size[0]);
        return null;
    }
    public int[] getValidOutputFormatsForInput(int inputFormat) {
        if (inputFormat == ImageFormat.YUV_420_888) return new int[] { ImageFormat.YUV_420_888, ImageFormat.JPEG };
        if (inputFormat == ImageFormat.PRIVATE) return new int[] { ImageFormat.PRIVATE };
        throw new IllegalArgumentException("input format " + inputFormat + " is not supported");
    }
    public boolean isInputSupportedFor(int format) { return getInputSizes(format) != null; }
    public Class<?>[] getOutputClasses() {
        return new Class<?>[] { SurfaceTexture.class, SurfaceHolder.class, android.media.ImageReader.class, MediaCodec.class, MediaRecorder.class };
    }
    public long getOutputMinFrameDuration(Class<?> klass, Size size) {
        return mMaxFps > 0 ? 1000000000L / mMaxFps : 33333333L;
    }
    public long getOutputMinFrameDuration(int format, Size size) { return getOutputMinFrameDuration(null, size); }
    public long getOutputStallDuration(Class<?> klass, Size size) { return 0; }
    public long getOutputStallDuration(int format, Size size) { return 0; }
    public Size[] getHighResolutionOutputSizes(int format) { return getOutputSizes(format); }
    public Size[] getHighSpeedVideoSizes() { return new Size[0]; }
    public Range<Integer>[] getHighSpeedVideoFpsRanges() { return new Range[0]; }
    public Range<Integer>[] getHighSpeedVideoFpsRangesFor(Size size) { return new Range[0]; }
    public boolean isOutputSupportedFor(Class<?> klass) { return getOutputSizes(klass) != null; }
    public boolean isOutputSupportedFor(int format) { return getOutputSizes(format) != null; }
    public boolean isOutputSupportedFor(android.view.Surface surface) { return surface != null; }
    public Range<Integer>[] getFpsRanges() { return mFpsRanges; }
}
