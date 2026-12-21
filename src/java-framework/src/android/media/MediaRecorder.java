package android.media;

import android.content.Context;
import android.view.Surface;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;

/** MediaRecorder state machine: audio captured via AudioRecord into the
 *  output file; video source accepted with preview surface passthrough
 *  (frames are not muxed yet). State errors throw IllegalStateException
 *  like the platform. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class MediaRecorder {
    public static class AudioSource {
        public static final int DEFAULT = 0;
        public static final int MIC = 1;
        public static final int VOICE_UPLINK = 2;
        public static final int VOICE_DOWNLINK = 3;
        public static final int VOICE_CALL = 4;
        public static final int CAMCORDER = 5;
        public static final int VOICE_RECOGNITION = 6;
        public static final int VOICE_COMMUNICATION = 7;
        public static final int REMOTE_SUBMIX = 8;
        public static final int UNPROCESSED = 9;
        public static final int VOICE_PERFORMANCE = 10;
    }

    public static class VideoSource {
        public static final int DEFAULT = 0;
        public static final int CAMERA = 1;
        public static final int SURFACE = 2;
    }

    public static class OutputFormat {
        public static final int DEFAULT = 0;
        public static final int THREE_GPP = 1;
        public static final int MPEG_4 = 2;
        public static final int AMR_NB = 3;
        public static final int AMR_WB = 4;
        public static final int AAC_ADTS = 6;
        public static final int MPEG_2_TS = 8;
        public static final int WEBM = 9;
        public static final int OGG = 11;
    }

    public static class AudioEncoder {
        public static final int DEFAULT = 0;
        public static final int AMR_NB = 1;
        public static final int AMR_WB = 2;
        public static final int AAC = 3;
        public static final int HE_AAC = 4;
        public static final int AAC_ELD = 5;
        public static final int VORBIS = 6;
        public static final int OPUS = 7;
    }

    public static class VideoEncoder {
        public static final int DEFAULT = 0;
        public static final int H263 = 1;
        public static final int H264 = 2;
        public static final int MPEG_4_SP = 3;
        public static final int VP8 = 4;
        public static final int HEVC = 5;
        public static final int AV1 = 6;
    }

    public interface OnErrorListener { void onError(MediaRecorder mr, int what, int extra); }
    public interface OnInfoListener { void onInfo(MediaRecorder mr, int what, int extra); }

    public static final int MEDIA_RECORDER_ERROR_UNKNOWN = 1;
    public static final int MEDIA_ERROR_SERVER_DIED = 100;
    public static final int MEDIA_RECORDER_INFO_UNKNOWN = 1;
    public static final int MEDIA_RECORDER_INFO_MAX_DURATION_REACHED = 800;
    public static final int MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED = 801;
    public static final int MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING = 802;
    public static final int MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED = 803;

    private static final int S_IDLE = 0, S_INITIALIZED = 1, S_PREPARED = 2, S_RECORDING = 3, S_RELEASED = 4;

    private int mState = S_IDLE;
    private int mAudioSource = -1, mVideoSource = -1, mOutputFormat = -1;
    private int mAudioEncoder = -1, mVideoEncoder = -1;
    private String mOutputPath;
    private FileDescriptor mOutputFd;
    private int mSampleRate = 44100, mChannels = 1, mAudioBitRate = 96000;
    private int mVideoWidth = 1280, mVideoHeight = 720, mVideoFrameRate = 30, mVideoBitRate = 8000000;
    private int mMaxDurationMs, mMaxFileSize;
    private int mOrientationHint;
    private Surface mSurface;
    private AudioRecord mRecord;
    private Thread mThread;
    private volatile boolean mRecording;
    private long mStartNs;
    private int mMaxAmplitude;
    private OnErrorListener mErrorListener;
    private OnInfoListener mInfoListener;

    public MediaRecorder() {}
    public MediaRecorder(Context context) {}

    private void require(int... states) {
        for (int s : states) if (mState == s) return;
        throw new IllegalStateException("MediaRecorder in wrong state " + mState);
    }

    public void setAudioSource(int source) { require(S_IDLE); mAudioSource = source; mState = S_INITIALIZED; }
    public void setVideoSource(int source) { require(S_IDLE, S_INITIALIZED); mVideoSource = source; mState = S_INITIALIZED; }
    public void setOutputFormat(int format) { require(S_INITIALIZED); mOutputFormat = format; }
    public void setAudioEncoder(int encoder) { require(S_INITIALIZED); mAudioEncoder = encoder; }
    public void setVideoEncoder(int encoder) { require(S_INITIALIZED); mVideoEncoder = encoder; }
    public void setOutputFile(String path) { require(S_INITIALIZED); mOutputPath = path; }
    public void setOutputFile(File file) { require(S_INITIALIZED); mOutputPath = file.getPath(); }
    public void setOutputFile(FileDescriptor fd) { require(S_INITIALIZED); mOutputFd = fd; }
    public void setNextOutputFile(String path) {}
    public void setNextOutputFile(File file) {}
    public void setNextOutputFile(FileDescriptor fd) {}
    public void setAudioSamplingRate(int rate) { require(S_INITIALIZED); mSampleRate = rate; }
    public void setAudioChannels(int channels) { require(S_INITIALIZED); mChannels = channels; }
    public void setAudioEncodingBitRate(int rate) { require(S_INITIALIZED); mAudioBitRate = rate; }
    public void setVideoSize(int w, int h) { require(S_INITIALIZED); mVideoWidth = w; mVideoHeight = h; }
    public void setVideoFrameRate(int rate) { require(S_INITIALIZED); mVideoFrameRate = rate; }
    public void setVideoEncodingBitRate(int rate) { require(S_INITIALIZED); mVideoBitRate = rate; }
    public void setCaptureRate(double fps) { mVideoFrameRate = (int) fps; }
    public void setMaxDuration(int maxMs) { mMaxDurationMs = maxMs; }
    public void setMaxFileSize(long bytes) { mMaxFileSize = (int) Math.min(bytes, Integer.MAX_VALUE); }
    public void setOrientationHint(int degrees) { mOrientationHint = degrees; }
    public void setPreviewDisplay(Surface surface) { mSurface = surface; }
    public Surface getSurface() { return mSurface; }
    public void setCamera(android.hardware.Camera camera) {}
    public void setLocation(float latitude, float longitude) {}
    public void setInputSurface(Surface surface) { mSurface = surface; }
    public void setProfile(CamcorderProfile profile) {
        if (profile == null) return;
        mOutputFormat = profile.fileFormat; mVideoEncoder = profile.videoCodec; mAudioEncoder = profile.audioCodec;
        mVideoWidth = profile.videoFrameWidth; mVideoHeight = profile.videoFrameHeight;
        mVideoFrameRate = profile.videoFrameRate; mVideoBitRate = profile.videoBitRate;
        mSampleRate = profile.audioSampleRate; mChannels = profile.audioChannels; mAudioBitRate = profile.audioBitRate;
    }
    public void setOnErrorListener(OnErrorListener l) { mErrorListener = l; }
    public void setOnInfoListener(OnInfoListener l) { mInfoListener = l; }
    public void setAudioDevice(AudioDeviceInfo device) { return; }
    public void setPreferredDevice(AudioDeviceInfo device) { return; }
    public void setPrivacySensitive(boolean sensitive) {}

    public void prepare() throws IOException {
        require(S_INITIALIZED);
        if (mOutputPath == null && mOutputFd == null) throw new IllegalStateException("No output file");
        if (mAudioSource >= 0) {
            int mask = mChannels >= 2 ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
            int min = AudioRecord.getMinBufferSize(mSampleRate, mask, AudioFormat.ENCODING_PCM_16BIT);
            mRecord = new AudioRecord(mAudioSource, mSampleRate, mask, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        }
        mState = S_PREPARED;
    }

    public void start() {
        require(S_PREPARED);
        mRecording = true;
        mStartNs = System.nanoTime();
        mState = S_RECORDING;
        if (mRecord != null) {
            mRecord.startRecording();
            mThread = new Thread(this::recordLoop, "husk-recorder");
            mThread.setDaemon(true);
            mThread.start();
        }
    }

    private void recordLoop() {
        FileOutputStream out = null;
        try {
            out = mOutputPath != null ? new FileOutputStream(mOutputPath) : new FileOutputStream(mOutputFd);
            byte[] buf = new byte[4096];
            long written = 0;
            while (mRecording) {
                int n = mRecord.read(buf, 0, buf.length);
                if (n <= 0) continue;
                int amp = 0;
                for (int i = 0; i + 1 < n; i += 2) { int v = Math.abs((short) ((buf[i + 1] << 8) | (buf[i] & 0xff))); if (v > amp) amp = v; }
                if (amp > mMaxAmplitude) mMaxAmplitude = amp;
                out.write(buf, 0, n);
                written += n;
                if (mMaxFileSize > 0 && written >= mMaxFileSize) { notifyInfo(MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED); break; }
                if (mMaxDurationMs > 0 && (System.nanoTime() - mStartNs) / 1000000 >= mMaxDurationMs) { notifyInfo(MEDIA_RECORDER_INFO_MAX_DURATION_REACHED); break; }
            }
            out.flush();
        } catch (Exception e) {
            if (mErrorListener != null) mErrorListener.onError(this, MEDIA_RECORDER_ERROR_UNKNOWN, 0);
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
        }
    }

    private void notifyInfo(int what) { if (mInfoListener != null) mInfoListener.onInfo(this, what, 0); }

    public void stop() {
        require(S_RECORDING);
        mRecording = false;
        if (mRecord != null) mRecord.stop();
        if (mThread != null) { try { mThread.join(1000); } catch (InterruptedException ignored) {} mThread = null; }
        mState = S_IDLE;
    }

    public void pause() { require(S_RECORDING); }
    public void resume() { require(S_RECORDING); }

    public void reset() {
        if (mState == S_RECORDING) { mRecording = false; if (mRecord != null) mRecord.stop(); }
        if (mRecord != null) { mRecord.release(); mRecord = null; }
        mAudioSource = mVideoSource = mOutputFormat = mAudioEncoder = mVideoEncoder = -1;
        mOutputPath = null; mOutputFd = null; mMaxAmplitude = 0;
        if (mState != S_RELEASED) mState = S_IDLE;
    }

    public void release() {
        if (mState == S_RELEASED) return;
        reset();
        mState = S_RELEASED;
    }

    public int getMaxAmplitude() { int a = mMaxAmplitude; mMaxAmplitude = 0; return a; }
}
