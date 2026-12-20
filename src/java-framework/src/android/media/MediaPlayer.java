package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.io.FileDescriptor;
import java.util.Map;

/**
 * Music, long sounds and video. Streams and files AVPlayer plays (HLS, MP4, MOV, MP3, AAC...) go through it: hardware
 * decode, the app's headers on its requests, frames drawn into the app's Surface. What AVPlayer cannot play (Ogg and
 * friends) falls back to husk.Audio's decoder into Husk's mixer, from a thread of the player's own.
 */
public class MediaPlayer implements AudioRouting {
    public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
    public interface OnPreparedListener { void onPrepared(MediaPlayer mp); }
    public interface OnErrorListener { boolean onError(MediaPlayer mp, int what, int extra); }
    public interface OnSeekCompleteListener { void onSeekComplete(MediaPlayer mp); }
    public interface OnInfoListener { boolean onInfo(MediaPlayer mp, int what, int extra); }
    public interface OnBufferingUpdateListener { void onBufferingUpdate(MediaPlayer mp, int percent); }
    public interface OnVideoSizeChangedListener { void onVideoSizeChanged(MediaPlayer mp, int w, int h); }
    public interface OnTimedTextListener { void onTimedText(MediaPlayer mp, TimedText text); }
    public static final int MEDIA_ERROR_UNKNOWN = 1, MEDIA_ERROR_SERVER_DIED = 100, MEDIA_ERROR_NOT_VALID_FOR_PROGRESSIVE_PLAYBACK = 200, MEDIA_ERROR_IO = -1004, MEDIA_ERROR_MALFORMED = -1007, MEDIA_ERROR_UNSUPPORTED = -1010, MEDIA_ERROR_TIMED_OUT = -110;
    public static final int MEDIA_INFO_UNKNOWN = 1, MEDIA_INFO_VIDEO_RENDERING_START = 3, MEDIA_INFO_BUFFERING_START = 701, MEDIA_INFO_BUFFERING_END = 702, MEDIA_INFO_NOT_SEEKABLE = 801;
    public static final int SEEK_PREVIOUS_SYNC = 0, SEEK_NEXT_SYNC = 1, SEEK_CLOSEST_SYNC = 2, SEEK_CLOSEST = 3;
    public static final int VIDEO_SCALING_MODE_SCALE_TO_FIT = 1, VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING = 2;
    private static final int IDLE = 0, INITIALIZED = 1, PREPARING = 2, PREPARED = 3, STARTED = 4, PAUSED = 5, COMPLETED = 6, STOPPED = 7, ERROR = 8, END = 9;
    private final Object mLock = new Object();
    private final Handler mMain;
    private int mState = IDLE;
    private byte[] mBytes; private int mFd = -1; private long mFdOff, mFdLen;
    private long mDec; private int mRate, mChannels, mDuration;
    private int mTrack = -1;
    private Thread mThread;
    private volatile boolean mLooping, mStopThread;
    private volatile int mSeekTo = -1;
    private long mPosBase; private int mPosBaseMs;
    private float mL = 1, mR = 1;
    private int mSession;
    private OnCompletionListener mOnCompletion; private OnPreparedListener mOnPrepared; private OnErrorListener mOnError; private OnSeekCompleteListener mOnSeek; private OnInfoListener mOnInfo; private MediaPlayer mNext;
    private OnBufferingUpdateListener mOnBuffering; private OnVideoSizeChangedListener mOnVideoSize;
    /* the AVPlayer path */
    private long mNative; private String mUrl; private String mHeaders; private String mTempFile;
    private java.io.FileDescriptor mFdObj;
    private boolean mHasVideo; private int mVWidth, mVHeight;
    private android.view.Surface mSurface; private int mScalingMode = VIDEO_SCALING_MODE_SCALE_TO_FIT;
    private Thread mVideoThread; private android.graphics.Bitmap mFrame;
    // demuxer fallback (AVPlayer refused the format: raw TS, HLS it would not take, MP4 with codecs it lacks)
    private husk.VideoDemuxer mDemux;
    private MediaCodec mVCodec, mACodec;
    private volatile long mClockBaseNs; private volatile long mClockBaseUs;
    private boolean mFirstFrame, mWasStarted;
    private Thread mFeedThread;
    private volatile int mSeekVideoTo = -1;
    private volatile boolean mVEos, mAEos;
    private HlsSource mHlsSource;
    private java.io.InputStream mTsStream;
    private final android.graphics.Paint mPaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    public MediaPlayer() { Looper l = Looper.myLooper(); mMain = new Handler(l != null ? l : Looper.getMainLooper()); }
    public MediaPlayer(Context c) { this(); }
    public static MediaPlayer create(Context c, int resId) { return create(c, resId, null, 0); }
    public static MediaPlayer create(Context c, int resId, AudioAttributes a, int session) {
        try { MediaPlayer mp = new MediaPlayer(); try (java.io.InputStream in = c.getResources().openRawResource(resId)) { mp.mBytes = husk.Audio.readAll(in); } mp.mState = INITIALIZED; mp.prepare(); return mp; }
        catch (Exception e) { android.util.Log.w("MediaPlayer", "create failed for resource " + resId + ": " + e); return null; }
    }
    public static MediaPlayer create(Context c, Uri u) { return create(c, u, null); }
    public static MediaPlayer create(Context c, Uri u, android.view.SurfaceHolder h) { return create(c, u, h, null, 0); }
    public static MediaPlayer create(Context c, Uri u, android.view.SurfaceHolder h, AudioAttributes a, int session) {
        try { MediaPlayer mp = new MediaPlayer(); mp.setDataSource(c, u); mp.prepare(); return mp; }
        catch (Exception e) { android.util.Log.w("MediaPlayer", "create failed for " + u + ": " + e); return null; }
    }
    private void checkIdle() { if (mState != IDLE) throw new IllegalStateException("setDataSource called in state " + mState); }
    public void setDataSource(String path) throws java.io.IOException {
        checkIdle();
        /* a stream is played as a stream: downloading it whole first (the old
         * way) meant a live playlist never started and no video ever showed */
        if (path.startsWith("http://") || path.startsWith("https://")) mUrl = path;
        else if (path.startsWith("file://")) mUrl = path.substring(7);
        else mUrl = path;
        mState = INITIALIZED;
    }
    public void setDataSource(String path, Map<String, String> headers) throws java.io.IOException {
        setDataSource(path);
        if (headers != null && !headers.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : headers.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            mHeaders = sb.toString();
        }
    }
    public void setDataSource(Context c, Uri u) throws java.io.IOException {
        checkIdle();
        String s = u.getScheme();
        if (s == null || "file".equals(s)) { setDataSource(u.getPath()); return; }
        if ("http".equals(s) || "https".equals(s)) { setDataSource(u.toString()); return; }
        mBytes = husk.Audio.bytesOf(c, u);
        mState = INITIALIZED;
    }
    public void setDataSource(Context c, Uri u, Map<String, String> headers) throws java.io.IOException {
        setDataSource(c, u);
        if (headers != null && !headers.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : headers.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            mHeaders = sb.toString();
        }
    }
    public void setDataSource(Context c, Uri u, Map<String, String> headers, java.util.List<?> cookies) throws java.io.IOException { setDataSource(c, u); }
    public void setDataSource(FileDescriptor fd) throws java.io.IOException { setDataSource(fd, 0, -1); }
    public void setDataSource(FileDescriptor fd, long offset, long length) throws java.io.IOException {
        checkIdle();
        int n = husk.Audio.fdOf(fd);
        if (n < 0) throw new java.io.IOException("not a file descriptor Husk can read");
        mFd = n; mFdObj = fd; mFdOff = offset; mFdLen = length; mState = INITIALIZED;
    }
    public void setDataSource(AssetFileDescriptor afd) throws java.io.IOException {
        if (afd.getFileDescriptor() != null && husk.Audio.fdOf(afd.getFileDescriptor()) >= 0) setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
        else if (afd.huskAssetName() != null) { checkIdle(); mBytes = husk.Native.readAsset(afd.huskAssetName()); if (mBytes == null) throw new java.io.IOException("no asset " + afd.huskAssetName()); mState = INITIALIZED; }
        else throw new java.io.IOException("unreadable AssetFileDescriptor");
    }
    public void setDataSource(MediaDataSource ds) throws java.io.IOException {
        checkIdle();
        long size = ds.getSize();
        if (size <= 0 || size > (256 << 20)) throw new java.io.IOException("media data source of unknown size");
        mBytes = new byte[(int) size];
        int off = 0;
        while (off < size) { int r = ds.readAt(off, mBytes, off, (int) size - off); if (r <= 0) break; off += r; }
        mState = INITIALIZED;
    }
    public void prepare() throws java.io.IOException {
        if (mState != INITIALIZED && mState != STOPPED) throw new IllegalStateException("prepare called in state " + mState);
        open();
    }
    private int mNativeResult;
    private static boolean looksLikeVideo(String name, byte[] head) {
        String u = name != null ? name.toLowerCase() : "";
        for (String ext : new String[] { ".mkv", ".webm", ".flv", ".avi", ".wmv", ".rmvb", ".mpg", ".mpeg", ".ts", ".m2ts", ".mov", ".mp4", ".m4v", ".3gp", ".m3u8" })
            if (u.contains(ext)) return true;
        if (head != null && head.length >= 12) {
            if ((head[0] & 0xff) == 0x1a && (head[1] & 0xff) == 0x45 && (head[2] & 0xff) == 0xdf && (head[3] & 0xff) == 0xa3) return true;   /* EBML: MKV/WebM */
            if (head[0] == 'F' && head[1] == 'L' && head[2] == 'V') return true;
            if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F' && head[8] == 'A' && head[9] == 'V' && head[10] == 'I') return true;
            if (head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') return true;
        }
        return false;
    }
    private void open() throws java.io.IOException {
        if (mNative != 0) { husk.MediaPlayerNative.destroy(mNative); mNative = 0; }
        if (mUrl != null) {
            if (openNative(mUrl)) return;
            /* AVPlayer refused the format itself (not the network) and the
             * app gave us a Surface to draw video on: playing only the
             * sound over a black picture would be a fake success. Fail
             * where the app can react (another player, an error page). */
            if (mNativeResult == -1 && mSurface != null && looksLikeVideo(mUrl, null)) {
                /* AVPlayer cannot take it (a raw TS stream, an HLS variant it
                   rejects): the demuxer+MediaCodec path can */
                if (openDemuxUrl()) return;
                mState = ERROR;
                android.util.Log.d("MediaPlayer", "refusing audio-only fallback for video source " + mUrl);
                throw new java.io.IOException("Prepare failed.: status=0x1");
            }
            /* AVPlayer would not take it: an audio file over http still plays
             * the old way (downloaded, then decoded); a playlist has no old way */
            if (mUrl.startsWith("http")) {
                String u = mUrl.toLowerCase();
                if (u.contains(".m3u8")) { if (openDemuxUrl()) return; mState = ERROR; throw new java.io.IOException("Prepare failed.: status=0x1"); }
                try (java.io.InputStream in = new java.net.URL(mUrl).openStream()) { mBytes = husk.Audio.readAll(in); }
            } else {
                try (java.io.FileInputStream in = new java.io.FileInputStream(mUrl)) { mBytes = husk.Audio.readAll(in); }
            }
        }
        if (mBytes != null || mFd >= 0) {
            String tmp = writeTempFile();
            if (tmp != null) {
                if (openNative(tmp)) { mTempFile = tmp; return; }
                new java.io.File(tmp).delete();
                if (mNativeResult == -1 && mSurface != null && looksLikeVideo(tmp, mBytes)) {
                    if (openDemuxBytes()) return;
                    mState = ERROR;
                    android.util.Log.d("MediaPlayer", "refusing audio-only fallback for video bytes");
                    throw new java.io.IOException("Prepare failed.: status=0x1");
                }
            }
        }
        openAudio();
    }
    private boolean openNative(String url) {
        long h = husk.MediaPlayerNative.create();
        int r = husk.MediaPlayerNative.open(h, url, mHeaders);
        mNativeResult = r;
        if (r != 0) {
            husk.MediaPlayerNative.destroy(h);
            android.util.Log.d("MediaPlayer", "AVPlayer refused " + url + " (" + (r == -1 ? "format unsupported" : "unreadable") + ")");
            return false;
        }
        synchronized (mLock) {
            mNative = h;
            mHasVideo = husk.MediaPlayerNative.hasVideo(h);
            mVWidth = husk.MediaPlayerNative.videoWidth(h); mVHeight = husk.MediaPlayerNative.videoHeight(h);
            mDuration = husk.MediaPlayerNative.durationMs(h);
            mState = PREPARED; mPosBase = 0; mPosBaseMs = 0;
        }
        husk.MediaPlayerNative.setVolume(h, (mL + mR) / 2);
        if (mParams.getSpeed() != 1f) husk.MediaPlayerNative.setRate(h, mParams.getSpeed());
        return true;
    }
    private String writeTempFile() {
        try {
            byte[] bytes = mBytes;
            if (bytes == null && mFdObj != null) {
                java.io.FileInputStream in = new java.io.FileInputStream(mFdObj);
                if (mFdOff > 0) in.skip(mFdOff);
                bytes = husk.Audio.readAll(in);
                if (mFdLen > 0 && bytes.length > mFdLen) bytes = java.util.Arrays.copyOf(bytes, (int) mFdLen);
            }
            if (bytes == null) return null;
            /* AVPlayer decides what a local file is largely by its name:
             * an MP4 written to a ".media" file is refused as unknown.
             * Name the temp file for what its bytes actually are. */
            String ext = ".media";
            if (bytes.length >= 12) {
                if (bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p') ext = bytes[8] == 'q' && bytes[9] == 't' ? ".mov" : ".mp4";
                else if ((bytes[0] & 0xff) == 0x1a && (bytes[1] & 0xff) == 0x45 && (bytes[2] & 0xff) == 0xdf && (bytes[3] & 0xff) == 0xa3) ext = ".mkv";
                else if (bytes[0] == 'F' && bytes[1] == 'L' && bytes[2] == 'V') ext = ".flv";
                else if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F') ext = bytes[8] == 'A' && bytes[9] == 'V' && bytes[10] == 'I' ? ".avi" : ".wav";
                else if (bytes[0] == 'f' && bytes[1] == 'L' && bytes[2] == 'a' && bytes[3] == 'C') ext = ".flac";
                else if (bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') ext = ".ogg";
                else if (bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3' || (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xe0) == 0xe0) ext = ".mp3";
                else if ((bytes[0] & 0xff) == 0x47 && bytes.length > 188 && (bytes[188] & 0xff) == 0x47) ext = ".ts";
            }
            java.io.File dir = new java.io.File(husk.Native.dataDir(), "cache");
            dir.mkdirs();
            java.io.File f = java.io.File.createTempFile("mp-", ext, dir);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) { out.write(bytes); }
            return f.getPath();
        } catch (Exception e) {
            return null;
        }
    }
    private void openAudio() throws java.io.IOException {
        long d = mBytes != null ? husk.Audio.decOpen(mBytes) : mFd >= 0 ? husk.Audio.decOpenFd(mFd, mFdOff, mFdLen) : 0;
        if (d == 0) { mState = ERROR; throw new java.io.IOException("Prepare failed.: status=0x1"); }
        int[] info = new int[3];
        husk.Audio.decInfo(d, info);
        synchronized (mLock) { mDec = d; mRate = info[0]; mChannels = info[1]; mDuration = info[2]; mState = PREPARED; mPosBase = 0; mPosBaseMs = 0; }
    }

    // ---- demuxer fallback pipeline (husk.VideoDemuxer -> MediaCodec) ----
    private boolean openDemuxUrl() {
        try {
            String u = mUrl.toLowerCase();
            husk.VideoDemuxer dm = new husk.VideoDemuxer();
            if (u.contains(".m3u8")) {
                mHlsSource = new HlsSource(mUrl);
                mHlsSource.loadPlaylist();
                dm.openTs();
                mHlsSource.feedNext(dm);
            } else {
                java.io.InputStream in = new java.net.URL(mUrl).openStream();
                byte[] head = new byte[4096];
                int hn = 0;
                while (hn < head.length) { int r = in.read(head, hn, head.length - hn); if (r < 0) break; hn += r; }
                byte[] h = java.util.Arrays.copyOf(head, hn);
                if (husk.VideoDemuxer.looksLikeTs(h)) {
                    dm.openTs();
                    dm.feedTs(h, 0, h.length);
                    mTsStream = in;
                } else {
                    byte[] rest = husk.Audio.readAll(in);
                    byte[] all = new byte[h.length + rest.length];
                    System.arraycopy(h, 0, all, 0, h.length);
                    System.arraycopy(rest, 0, all, h.length, rest.length);
                    if (!dm.openMp4(all)) return false;
                }
            }
            if (dm.videoTrack() == null) return false;
            mDemux = dm;
            finishVideoOpen();
            return true;
        } catch (Exception e) {
            android.util.Log.d("MediaPlayer", "demuxer fallback failed: " + e);
            return false;
        }
    }
    private boolean openDemuxBytes() {
        byte[] bytes = mBytes;
        if (bytes == null && mFdObj != null) {
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(mFdObj);
                if (mFdOff > 0) in.skip(mFdOff);
                bytes = husk.Audio.readAll(in);
                if (mFdLen > 0 && bytes.length > mFdLen) bytes = java.util.Arrays.copyOf(bytes, (int) mFdLen);
            } catch (Exception e) { return false; }
        }
        if (bytes == null) return false;
        husk.VideoDemuxer dm = new husk.VideoDemuxer();
        boolean ok;
        if (husk.VideoDemuxer.looksLikeMp4(bytes)) ok = dm.openMp4(bytes);
        else if (husk.VideoDemuxer.looksLikeTs(bytes)) { dm.openTs(); dm.feedTs(bytes, 0, bytes.length); dm.tsEos(); ok = dm.videoTrack() != null; }
        else return false;
        if (!ok) return false;
        mDemux = dm;
        finishVideoOpen();
        return true;
    }
    private void finishVideoOpen() {
        husk.VideoDemuxer.Track vt = mDemux.videoTrack();
        husk.VideoDemuxer.Track at = mDemux.audioTrack();
        synchronized (mLock) {
            mHasVideo = vt != null;
            mVWidth = vt != null ? vt.width : 0; mVHeight = vt != null ? vt.height : 0;
            mRate = at != null ? at.sampleRate : 0; mChannels = at != null ? Math.max(1, at.channels) : 0;
            mDuration = (int) (mDemux.durationUs() / 1000);
            mState = PREPARED; mPosBase = 0; mPosBaseMs = 0; mFirstFrame = false;
        }
        if (mVWidth > 0) mMain.post(() -> { if (mOnVideoSize != null) mOnVideoSize.onVideoSizeChanged(this, mVWidth, mVHeight); });
    }
    private void startVideoLocked() {
        if (mTrack < 0 && mRate > 0) { mTrack = husk.Audio.trackOpen(mRate, mChannels); husk.Audio.trackVolume(mTrack, mL, mR); }
        if (mTrack >= 0) husk.Audio.trackPlay(mTrack, true);
        if (mVCodec == null) createVideoCodec();
        if (mACodec == null && mDemux.audioTrack() != null) {
            try {
                mACodec = MediaCodec.createDecoderByType(mDemux.audioTrack().mime);
                mACodec.configure(mDemux.audioTrack().format(), null, null, 0);
                mACodec.start();
            } catch (Exception e) { android.util.Log.w("MediaPlayer", "audio codec failed: " + e); mACodec = null; }
        }
        mClockBaseNs = System.nanoTime();
        mClockBaseUs = getCurrentPosition() * 1000L;
        mPosBase = mTrack >= 0 ? husk.Audio.trackPosition(mTrack) : 0;
        if (mFeedThread == null) {
            mStopThread = false;
            mFeedThread = new Thread(this::pumpVideo, "MediaPlayerVideo");
            mFeedThread.setDaemon(true);
            mFeedThread.start();
        }
    }
    private void createVideoCodec() {
        husk.VideoDemuxer.Track vt = mDemux.videoTrack();
        if (vt == null) return;
        try {
            mVCodec = MediaCodec.createDecoderByType(vt.mime);
            mVCodec.configure(vt.format(), mSurface, null, 0);
            mVCodec.setVideoScalingMode(mScalingMode);
            mVCodec.start();
            MediaFormat out = mVCodec.getOutputFormat();
            int w = out.getInteger(MediaFormat.KEY_WIDTH, vt.width), h = out.getInteger(MediaFormat.KEY_HEIGHT, vt.height);
            if (w > 0 && (w != mVWidth || h != mVHeight)) {
                mVWidth = w; mVHeight = h;
                mMain.post(() -> { if (mOnVideoSize != null) mOnVideoSize.onVideoSizeChanged(this, w, h); });
            }
        } catch (Exception e) { android.util.Log.w("MediaPlayer", "video codec failed: " + e); mVCodec = null; }
    }
    private void seekVideoLocked(int ms) {
        if (mHlsSource != null) mHlsSource.seekTo(mDemux, ms * 1000L);
        else mDemux.seekTo(ms * 1000L);
        if (mVCodec != null) try { mVCodec.flush(); } catch (Exception ignored) {}
        if (mACodec != null) try { mACodec.flush(); } catch (Exception ignored) {}
        if (mTrack >= 0) husk.Audio.trackFlush(mTrack);
        mClockBaseNs = System.nanoTime(); mClockBaseUs = ms * 1000L;
        mPosBase = mTrack >= 0 ? husk.Audio.trackPosition(mTrack) : 0;
        mVEos = false; mAEos = false;
        mPosBaseMs = ms;
    }
    private void pumpVideo() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean eosQueued = false;
        husk.VideoDemuxer.Sample pending = null;
        byte[] tsBuf = new byte[64 * 1024];
        for (;;) {
            synchronized (mLock) {
                while (!mStopThread && mState != STARTED) { try { mLock.wait(); } catch (InterruptedException e) { return; } }
                if (mStopThread) return;
                if (mSeekVideoTo >= 0) {
                    seekVideoLocked(mSeekVideoTo); mSeekVideoTo = -1; eosQueued = false; pending = null;
                    mMain.post(() -> { if (mOnSeek != null) mOnSeek.onSeekComplete(this); });
                }
                if (mState == STARTED && !mWasStarted) { mClockBaseNs = System.nanoTime(); mClockBaseUs = videoPositionUs(); }
                mWasStarted = mState == STARTED;
            }
            if (!eosQueued) {
                if (pending == null) {
                    pending = mDemux.next();
                    if (pending == null && mHlsSource != null) {
                        if (!mHlsSource.feedNext(mDemux)) mDemux.tsEos();
                        pending = mDemux.next();
                    }
                    if (pending == null && mTsStream != null) {
                        try {
                            int r = mTsStream.read(tsBuf);
                            if (r < 0) { mDemux.tsEos(); mTsStream = null; }
                            else mDemux.feedTs(tsBuf, 0, r);
                        } catch (Exception e) { mDemux.tsEos(); mTsStream = null; }
                        pending = mDemux.next();
                    }
                    if (pending == null && mDemux.tsEnded() || pending == null && mHlsSource == null && mTsStream == null && mDemux.next() == null && eosReady()) {
                        queueEos(mVCodec); queueEos(mACodec); eosQueued = true;
                    }
                }
                if (pending != null) {
                    husk.VideoDemuxer.Track t = mDemux.tracks().get(pending.track);
                    MediaCodec codec = t.video ? mVCodec : mACodec;
                    if (codec == null) pending = null;
                    else {
                        int idx = codec.dequeueInputBuffer(5000);
                        if (idx >= 0) {
                            java.nio.ByteBuffer in = codec.getInputBuffer(idx);
                            in.clear();
                            int n = Math.min(pending.data.length, in.capacity());
                            in.put(pending.data, 0, n);
                            codec.queueInputBuffer(idx, 0, n, pending.ptsUs, pending.key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                            pending = null;
                        }
                    }
                }
            }
            boolean progressed = drainAudio(info);
            progressed |= drainVideo(info);
            if (eosQueued && (mVCodec == null || mVEos) && (mACodec == null || mAEos)) {
                if (mLooping) { synchronized (mLock) { seekVideoLocked(0); } eosQueued = false; continue; }
                synchronized (mLock) { if (mState == STARTED) mState = COMPLETED; mFeedThread = null; }
                mMain.post(() -> {
                    if (mNext != null) { try { mNext.start(); } catch (IllegalStateException e) {} }
                    if (mOnCompletion != null) mOnCompletion.onCompletion(this);
                });
                return;
            }
            if (!progressed) { try { Thread.sleep(5); } catch (InterruptedException e) { return; } }
        }
    }
    private boolean eosReady() { return mHlsSource == null && mTsStream == null; }
    private void queueEos(MediaCodec c) {
        if (c == null) return;
        try {
            int idx = c.dequeueInputBuffer(20000);
            if (idx >= 0) c.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        } catch (Exception ignored) {}
    }
    private boolean drainVideo(MediaCodec.BufferInfo info) {
        if (mVCodec == null) return false;
        int idx = mVCodec.dequeueOutputBuffer(info, 0);
        if (idx < 0) return false;
        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { mVEos = true; mVCodec.releaseOutputBuffer(idx, false); return true; }
        long whenNs = mClockBaseNs + (info.presentationTimeUs - mClockBaseUs) * 1000L;
        mVCodec.releaseOutputBuffer(idx, whenNs);
        if (!mFirstFrame) {
            mFirstFrame = true;
            mMain.post(() -> { if (mOnInfo != null) mOnInfo.onInfo(this, MEDIA_INFO_VIDEO_RENDERING_START, 0); });
        }
        return true;
    }
    private boolean drainAudio(MediaCodec.BufferInfo info) {
        if (mACodec == null) return false;
        int idx = mACodec.dequeueOutputBuffer(info, 0);
        if (idx < 0) return false;
        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { mAEos = true; mACodec.releaseOutputBuffer(idx, false); return true; }
        java.nio.ByteBuffer out = mACodec.getOutputBuffer(idx);
        if (out != null && mTrack >= 0 && info.size > 0) {
            out.position(info.offset); out.limit(info.offset + info.size);
            short[] pcm = new short[info.size / 2];
            out.asShortBuffer().get(pcm);
            int off = 0;
            while (off < pcm.length && !mStopThread && mState == STARTED) {
                int w = husk.Audio.trackWrite(mTrack, pcm, off, pcm.length - off, true);
                if (w <= 0) break;
                off += w;
            }
        }
        mACodec.releaseOutputBuffer(idx, false);
        return true;
    }
    private long videoPositionUs() {
        if (mRate > 0 && mTrack >= 0) return mClockBaseUs + (husk.Audio.trackPosition(mTrack) - mPosBase) * 1000000L / mRate;
        return mClockBaseUs + (System.nanoTime() - mClockBaseNs) / 1000L;
    }
    private void stopVideoLocked() {
        if (mVCodec != null) { try { mVCodec.stop(); mVCodec.release(); } catch (Exception ignored) {} mVCodec = null; }
        if (mACodec != null) { try { mACodec.stop(); mACodec.release(); } catch (Exception ignored) {} mACodec = null; }
        mFeedThread = null; mVEos = false; mAEos = false;
        if (mTsStream != null) { try { mTsStream.close(); } catch (Exception ignored) {} mTsStream = null; }
    }
    /** HLS: master/media playlists, segments fed into the TS demuxer in order. */
    private static final class HlsSource {
        private final String base;
        private String mediaUrl;
        private final java.util.List<String> segments = new java.util.ArrayList<>();
        private final java.util.List<Double> durations = new java.util.ArrayList<>();
        private int nextSeg;
        private boolean live;
        private long lastLoadMs;
        HlsSource(String url) { base = url; }
        void loadPlaylist() throws java.io.IOException {
            String text = fetch(base);
            mediaUrl = base;
            if (text.contains("#EXT-X-STREAM-INF")) {
                String[] lines = text.split("\n");
                for (int i = 0; i < lines.length; i++)
                    if (lines[i].startsWith("#EXT-X-STREAM-INF") && i + 1 < lines.length) { mediaUrl = resolve(base, lines[i + 1].trim()); break; }
                text = fetch(mediaUrl);
            }
            parseMedia(text);
            lastLoadMs = System.currentTimeMillis();
        }
        private void parseMedia(String text) {
            segments.clear(); durations.clear();
            live = !text.contains("#EXT-X-ENDLIST");
            double dur = 0;
            for (String line : text.split("\n")) {
                line = line.trim();
                if (line.startsWith("#EXTINF:")) {
                    String v = line.substring(8); int comma = v.indexOf(',');
                    try { dur = Double.parseDouble(comma >= 0 ? v.substring(0, comma) : v); } catch (Exception e) { dur = 0; }
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    segments.add(resolve(mediaUrl, line)); durations.add(dur); dur = 0;
                }
            }
        }
        boolean feedNext(husk.VideoDemuxer dm) {
            if (nextSeg >= segments.size()) {
                if (!live) return false;
                if (System.currentTimeMillis() - lastLoadMs < 2000) return true;
                try {
                    String before = segments.isEmpty() ? null : segments.get(segments.size() - 1);
                    parseMedia(fetch(mediaUrl));
                    lastLoadMs = System.currentTimeMillis();
                    int idx = before != null ? segments.indexOf(before) : -1;
                    nextSeg = idx >= 0 ? idx + 1 : Math.max(0, segments.size() - 3);
                    if (nextSeg >= segments.size()) return true;
                } catch (Exception e) { return true; }
            }
            try {
                byte[] seg = fetchBytes(segments.get(nextSeg++));
                dm.feedTs(seg, 0, seg.length);
                return true;
            } catch (Exception e) {
                android.util.Log.w("MediaPlayer", "HLS segment failed: " + e);
                return nextSeg < segments.size();
            }
        }
        void seekTo(husk.VideoDemuxer dm, long ptsUs) {
            if (live) return;
            double acc = 0; int idx = 0;
            for (int i = 0; i < durations.size(); i++) { if (acc + durations.get(i) > ptsUs / 1000000.0) { idx = i; break; } acc += durations.get(i); idx = i; }
            nextSeg = idx;
            dm.seekTo(ptsUs);
        }
        private static String resolve(String base, String rel) {
            try { return new java.net.URL(new java.net.URL(base), rel).toString(); } catch (Exception e) { return rel; }
        }
        private static String fetch(String url) throws java.io.IOException {
            try (java.io.InputStream in = new java.net.URL(url).openStream()) {
                return new String(husk.Audio.readAll(in), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        private static byte[] fetchBytes(String url) throws java.io.IOException {
            try (java.io.InputStream in = new java.net.URL(url).openStream()) { return husk.Audio.readAll(in); }
        }
    }
    public void prepareAsync() {
        if (mState != INITIALIZED && mState != STOPPED) throw new IllegalStateException("prepareAsync called in state " + mState);
        mState = PREPARING;
        new Thread(() -> {
            try { open(); mMain.post(() -> { if (mOnPrepared != null) mOnPrepared.onPrepared(this); }); }
            catch (java.io.IOException e) { mMain.post(() -> fail(MEDIA_ERROR_UNKNOWN, MEDIA_ERROR_IO)); }
        }, "MediaPlayer prepare").start();
    }
    private void fail(int what, int extra) {
        mState = ERROR;
        boolean handled = mOnError != null && mOnError.onError(this, what, extra);
        if (!handled && mOnCompletion != null) mOnCompletion.onCompletion(this);
    }
    public void start() {
        synchronized (mLock) {
            if (mState != PREPARED && mState != PAUSED && mState != COMPLETED && mState != STARTED) throw new IllegalStateException("start called in state " + mState);
            if (mDemux != null) {
                if (mState == COMPLETED) seekVideoLocked(0);
                startVideoLocked();
                mState = STARTED;
                mLock.notifyAll();
                return;
            }
            if (mNative != 0) {
                if (mState == COMPLETED) husk.MediaPlayerNative.seek(mNative, 0);
                husk.MediaPlayerNative.play(mNative);
                mState = STARTED;
                if (mVideoThread == null) {
                    mStopThread = false;
                    mVideoThread = new Thread(this::videoPump, "MediaPlayer video");
                    mVideoThread.setDaemon(true);
                    mVideoThread.start();
                }
                return;
            }
            if (mState == COMPLETED) { husk.Audio.decSeek(mDec, 0); resetPosition(0); }
            if (mTrack < 0) { mTrack = husk.Audio.trackOpen(mRate, mChannels); husk.Audio.trackVolume(mTrack, mL, mR); }
            husk.Audio.trackPlay(mTrack, true);
            mState = STARTED;
            if (mThread == null) {
                mStopThread = false;
                mThread = new Thread(this::pump, "MediaPlayer");
                mThread.setDaemon(true);
                mThread.start();
            }
            mLock.notifyAll();
        }
    }
    /** The AVPlayer thread: its events become the player's callbacks, its frames the Surface's picture. */
    private void videoPump() {
        int lastPct = -1;
        while (!mStopThread) {
            int ev;
            while ((ev = husk.MediaPlayerNative.pollEvent(mNative)) != 0) handleNativeEvent(ev);
            /* a paused player still shows the frame it seeked to */
            boolean drew = (mState == STARTED || mState == PAUSED) && mHasVideo && drawFrame();
            if (mOnBuffering != null && mDuration > 0) {
                int pct = (int) Math.min(100, husk.MediaPlayerNative.bufferedMs(mNative) * 100L / mDuration);
                if (pct != lastPct) {
                    lastPct = pct;
                    final int p = pct;
                    mMain.post(() -> { if (mOnBuffering != null) mOnBuffering.onBufferingUpdate(this, p); });
                }
            }
            /* poll fast right after a frame (the next may be due in a few
             * ms at 60/120 fps), slow when nothing is arriving: a fixed
             * 16 ms cadence plus draw time caps the picture well under
             * the stream's own frame rate */
            try { Thread.sleep(drew ? 4 : 12); } catch (InterruptedException e) { return; }
        }
    }
    private void handleNativeEvent(int ev) {
        switch (ev) {
            case 1: /* ended */
                if (mLooping) { husk.MediaPlayerNative.seek(mNative, 0); husk.MediaPlayerNative.play(mNative); }
                else {
                    synchronized (mLock) { if (mState == STARTED) mState = COMPLETED; }
                    mMain.post(() -> {
                        if (mNext != null) { try { mNext.start(); } catch (IllegalStateException e) {} }
                        if (mOnCompletion != null) mOnCompletion.onCompletion(this);
                    });
                }
                break;
            case 2: mMain.post(() -> fail(MEDIA_ERROR_UNKNOWN, MEDIA_ERROR_IO)); break;
            case 3: mMain.post(() -> { if (mOnSeek != null) mOnSeek.onSeekComplete(this); }); break;
            case 4: mMain.post(() -> { if (mOnInfo != null) mOnInfo.onInfo(this, MEDIA_INFO_BUFFERING_START, 0); }); break;
            case 5: mMain.post(() -> { if (mOnInfo != null) mOnInfo.onInfo(this, MEDIA_INFO_BUFFERING_END, 0); }); break;
            case 6:
                synchronized (mLock) { mVWidth = husk.MediaPlayerNative.videoWidth(mNative); mVHeight = husk.MediaPlayerNative.videoHeight(mNative); }
                mMain.post(() -> { if (mOnVideoSize != null) mOnVideoSize.onVideoSizeChanged(this, mVWidth, mVHeight); });
                break;
            case 7: mMain.post(() -> { if (mOnInfo != null) mOnInfo.onInfo(this, MEDIA_INFO_VIDEO_RENDERING_START, 0); }); break;
        }
    }
    private boolean drawFrame() {
        long f = husk.MediaPlayerNative.nextFrame(mNative);
        if (f == 0) return false;
        try {
            android.view.Surface s = mSurface;
            if (s == null || !s.isValid()) return false;
            int w = mVWidth, h = mVHeight;
            if (w <= 0 || h <= 0) {
                w = husk.MediaPlayerNative.videoWidth(mNative); h = husk.MediaPlayerNative.videoHeight(mNative);
                if (w <= 0 || h <= 0) return false;
                synchronized (mLock) { mVWidth = w; mVHeight = h; }
            }
            /* frames arrive unrotated at their natural size; the display
             * size (w x h) already accounts for the track's rotation.
             * Rendering a landscape frame into a portrait bitmap clips
             * it, so the bitmap is natural-sized and rotation happens
             * in the draw, as on the MediaCodec path. */
            int nw = husk.MediaPlayerNative.frameWidth(f), nh = husk.MediaPlayerNative.frameHeight(f);
            if (nw <= 0 || nh <= 0) { nw = w; nh = h; }
            int rotation = husk.MediaPlayerNative.rotation(mNative);
            if (mFrame == null || mFrame.getWidth() != nw || mFrame.getHeight() != nh)
                mFrame = android.graphics.Bitmap.createBitmap(nw, nh, android.graphics.Bitmap.Config.ARGB_8888);
            if (!husk.MediaPlayerNative.renderFrame(f, mFrame)) return false;
            android.graphics.Canvas c;
            try { c = s.lockCanvas(null); } catch (RuntimeException e) { return false; }
            if (c == null) return false;
            try {
                int cw = c.getWidth(), ch = c.getHeight();
                c.drawColor(0xFF000000);
                if (rotation == 90 || rotation == 270 || rotation == 180) {
                    c.save();
                    c.translate(cw / 2f, ch / 2f);
                    c.rotate(rotation);
                    int dw = rotation == 180 ? cw : ch, dh = rotation == 180 ? ch : cw;
                    float sc = mScalingMode == VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                            ? Math.max((float) dw / nw, (float) dh / nh)
                            : Math.min((float) dw / nw, (float) dh / nh);
                    int sw = Math.round(nw * sc), sh = Math.round(nh * sc);
                    android.graphics.Rect dst = new android.graphics.Rect(-sw / 2, -sh / 2, sw / 2, sh / 2);
                    c.drawBitmap(mFrame, null, dst, mPaint);
                    c.restore();
                } else {
                    float sc = mScalingMode == VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                            ? Math.max((float) cw / nw, (float) ch / nh)
                            : Math.min((float) cw / nw, (float) ch / nh);
                    int dw = Math.round(nw * sc), dh = Math.round(nh * sc);
                    android.graphics.Rect dst = new android.graphics.Rect((cw - dw) / 2, (ch - dh) / 2, (cw + dw) / 2, (ch + dh) / 2);
                    c.drawBitmap(mFrame, null, dst, mPaint);
                }
            } finally { s.unlockCanvasAndPost(c); }
            return true;
        } finally { husk.MediaPlayerNative.freeFrame(f); }
    }
    /** The player's thread: decode, write (paced by the mixer), loop or finish. */
    private void pump() {
        short[] buf = new short[4096 * Math.max(1, mChannels)];
        for (;;) {
            long dec; int track;
            synchronized (mLock) {
                while (!mStopThread && mState != STARTED) { try { mLock.wait(); } catch (InterruptedException e) { return; } }
                if (mStopThread) return;
                if (mSeekTo >= 0) { husk.Audio.trackFlush(mTrack); husk.Audio.decSeek(mDec, mSeekTo); resetPosition(mSeekTo); final int ms = mSeekTo; mSeekTo = -1; mMain.post(() -> { if (mOnSeek != null) mOnSeek.onSeekComplete(this); }); }
                dec = mDec; track = mTrack;
            }
            int n = husk.Audio.decRead(dec, buf);
            if (n <= 0) {
                if (mLooping) { synchronized (mLock) { husk.Audio.decSeek(mDec, 0); } continue; }
                // let what is queued play out, then finish
                while (husk.Audio.trackPending(track) > 0 && !mStopThread && mState == STARTED) { try { Thread.sleep(20); } catch (InterruptedException e) { return; } }
                synchronized (mLock) { if (mState == STARTED) mState = COMPLETED; mThread = null; }
                mMain.post(() -> {
                    if (mNext != null) { try { mNext.start(); } catch (IllegalStateException e) {} }
                    if (mOnCompletion != null) mOnCompletion.onCompletion(this);
                });
                return;
            }
            int off = 0;
            while (off < n && !mStopThread) {
                int w = husk.Audio.trackWrite(track, buf, off, n - off, true);
                if (w <= 0) { if (mState != STARTED) { synchronized (mLock) { while (!mStopThread && mState != STARTED && mSeekTo < 0) { try { mLock.wait(); } catch (InterruptedException e) { return; } } } if (mSeekTo >= 0) break; continue; } break; }
                off += w;
            }
        }
    }
    private void resetPosition(int ms) { mPosBase = mTrack >= 0 ? husk.Audio.trackPosition(mTrack) : 0; mPosBaseMs = ms; }
    public void pause() { synchronized (mLock) { if (mState == STARTED) { mState = PAUSED; if (mNative != 0) husk.MediaPlayerNative.pause(mNative); else if (mTrack >= 0) husk.Audio.trackPlay(mTrack, false); } } }
    public void stop() {
        synchronized (mLock) {
            if (mState == IDLE || mState == END || mState == ERROR) return;
            mStopThread = true; mLock.notifyAll();
            if (mDemux != null) stopVideoLocked();
            if (mNative != 0) husk.MediaPlayerNative.pause(mNative);
            if (mTrack >= 0) { husk.Audio.trackFlush(mTrack); husk.Audio.trackPlay(mTrack, false); }
            if (mDec != 0) { husk.Audio.decClose(mDec); mDec = 0; }
            mThread = null; mVideoThread = null;
            mState = STOPPED;
        }
    }
    public void reset() {
        stop();
        synchronized (mLock) {
            if (mTrack >= 0) { husk.Audio.trackClose(mTrack); mTrack = -1; }
            if (mNative != 0) { husk.MediaPlayerNative.destroy(mNative); mNative = 0; }
            if (mTempFile != null) { new java.io.File(mTempFile).delete(); mTempFile = null; }
            mBytes = null; mFd = -1; mFdObj = null; mUrl = null; mHeaders = null;
            mDemux = null; mHlsSource = null; mTsStream = null; mSeekVideoTo = -1;
            mHasVideo = false; mVWidth = 0; mVHeight = 0;
            mState = IDLE; mSeekTo = -1;
        }
    }
    public void release() { reset(); mState = END; mOnCompletion = null; mOnPrepared = null; mOnError = null; mOnSeek = null; }
    public boolean isPlaying() { return mState == STARTED; }
    public boolean isLooping() { return mLooping; }
    public void setLooping(boolean l) { mLooping = l; }
    public void setNextMediaPlayer(MediaPlayer next) { mNext = next; }
    public void setVolume(float l, float r) { mL = Math.max(0, Math.min(1, l)); mR = Math.max(0, Math.min(1, r)); if (mNative != 0) husk.MediaPlayerNative.setVolume(mNative, (mL + mR) / 2); else if (mTrack >= 0) husk.Audio.trackVolume(mTrack, mL, mR); }
    public void setVolume(float v) { setVolume(v, v); }
    public void seekTo(int ms) {
        synchronized (mLock) {
            if (mDemux != null) {
                ms = Math.max(0, mDuration > 0 ? Math.min(ms, mDuration) : ms);
                if (mFeedThread != null) { mSeekVideoTo = ms; mLock.notifyAll(); }
                else { seekVideoLocked(ms); mMain.post(() -> { if (mOnSeek != null) mOnSeek.onSeekComplete(this); }); }
                if (mState == COMPLETED) mState = PAUSED;
                return;
            }
            if (mNative != 0) {
                ms = Math.max(0, mDuration > 0 ? Math.min(ms, mDuration) : ms);
                husk.MediaPlayerNative.seek(mNative, ms);
                if (mState == COMPLETED) mState = PAUSED;
                return;
            }
            if (mDec == 0) return;
            ms = Math.max(0, mDuration > 0 ? Math.min(ms, mDuration) : ms);
            if (mState == STARTED || mThread != null) { mSeekTo = ms; mLock.notifyAll(); }
            else { husk.Audio.decSeek(mDec, ms); if (mTrack >= 0) husk.Audio.trackFlush(mTrack); resetPosition(ms); final int done = ms; mMain.post(() -> { if (mOnSeek != null) mOnSeek.onSeekComplete(this); }); }
            if (mState == COMPLETED) mState = PAUSED;
        }
    }
    public void seekTo(long ms, int mode) { seekTo((int) ms); }
    public int getCurrentPosition() {
        synchronized (mLock) {
            if (mDemux != null) {
                if (mSeekVideoTo >= 0) return mSeekVideoTo;
                if (mState == COMPLETED) return mDuration;
                long us = videoPositionUs();
                return (int) Math.max(0, mDuration > 0 ? Math.min(us / 1000, mDuration) : us / 1000);
            }
            if (mNative != 0) return mState == COMPLETED && mDuration > 0 ? mDuration : husk.MediaPlayerNative.positionMs(mNative);
            if (mSeekTo >= 0) return mSeekTo;
            if (mState == COMPLETED) return mDuration;
            if (mTrack < 0 || mRate <= 0) return mPosBaseMs;
            long frames = husk.Audio.trackPosition(mTrack) - mPosBase;
            return (int) Math.min(mDuration > 0 ? mDuration : Integer.MAX_VALUE, mPosBaseMs + frames * 1000L / mRate);
        }
    }
    public int getDuration() { return mState == IDLE || mState == INITIALIZED || mState == ERROR ? -1 : mDuration; }
    public int getVideoWidth() { return mVWidth; }
    public int getVideoHeight() { return mVHeight; }
    public void setDisplay(android.view.SurfaceHolder h) { setSurface(h != null ? h.getSurface() : null); }
    public void setSurface(android.view.Surface s) {
        synchronized (mLock) {
            if (s == mSurface) return;
            mSurface = s;
            if (mDemux != null && mVCodec != null) {
                try { mVCodec.stop(); mVCodec.release(); } catch (Exception ignored) {}
                mVCodec = null;
                if (mState == STARTED || mState == PAUSED) { seekVideoLocked(getCurrentPosition()); createVideoCodec(); }
            }
        }
    }
    public void setVideoScalingMode(int m) { mScalingMode = m; if (mVCodec != null) mVCodec.setVideoScalingMode(m); }
    public void setScreenOnWhilePlaying(boolean b) {}
    public void setWakeMode(Context c, int mode) {}
    @Deprecated public void setAudioStreamType(int t) {}
    public void setAudioAttributes(AudioAttributes a) {}
    public void setAudioSessionId(int id) { mSession = id; }
    public int getAudioSessionId() { return mSession; }
    public void setAuxEffectSendLevel(float l) {}
    public void attachAuxEffect(int id) {}
    private PlaybackParams mParams = new PlaybackParams();
    public void setPlaybackParams(PlaybackParams p) {
        if (p == null) return;
        mParams = p;
        /* speed is the part players actually drive (0.5x-2x buttons);
         * AVPlayer keeps audio and video locked at the new rate */
        if (mNative != 0) husk.MediaPlayerNative.setRate(mNative, p.getSpeed());
    }
    public PlaybackParams getPlaybackParams() { return mParams; }
    public MediaTimestamp getTimestamp() { return new MediaTimestamp(getCurrentPosition() * 1000L, System.nanoTime(), isPlaying() ? 1f : 0f); }
    public TrackInfo[] getTrackInfo() {
        if (mNative != 0 && mHasVideo) return new TrackInfo[] { new TrackInfo(TrackInfo.MEDIA_TRACK_TYPE_VIDEO, MediaFormat.createVideoFormat("video/avc", mVWidth, mVHeight)), new TrackInfo(TrackInfo.MEDIA_TRACK_TYPE_AUDIO, null) };
        return new TrackInfo[] { new TrackInfo() };
    }
    public void selectTrack(int i) {} public void deselectTrack(int i) {}
    public void addTimedTextSource(String path, String mime) {}
    public void setOnCompletionListener(OnCompletionListener l) { mOnCompletion = l; }
    public void setOnPreparedListener(OnPreparedListener l) { mOnPrepared = l; }
    public void setOnErrorListener(OnErrorListener l) { mOnError = l; }
    public void setOnSeekCompleteListener(OnSeekCompleteListener l) { mOnSeek = l; }
    public void setOnInfoListener(OnInfoListener l) { mOnInfo = l; }
    public void setOnBufferingUpdateListener(OnBufferingUpdateListener l) { mOnBuffering = l; }
    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener l) { mOnVideoSize = l; }
    public void setOnTimedTextListener(OnTimedTextListener l) {}
    public AudioDeviceInfo getRoutedDevice() { return AudioDeviceInfo.huskSpeaker(); }
    public boolean setPreferredDevice(AudioDeviceInfo d) { return true; }
    public AudioDeviceInfo getPreferredDevice() { return null; }
    public void addOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener l, android.os.Handler h) {}
    public void removeOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener l) {}
    @Override protected void finalize() throws Throwable { try { if (mState != END) release(); } finally { super.finalize(); } }
    public static class TrackInfo { public static final int MEDIA_TRACK_TYPE_UNKNOWN = 0, MEDIA_TRACK_TYPE_VIDEO = 1, MEDIA_TRACK_TYPE_AUDIO = 2, MEDIA_TRACK_TYPE_TIMEDTEXT = 3, MEDIA_TRACK_TYPE_SUBTITLE = 4; private final int mType; private final MediaFormat mFormat; public TrackInfo() { this(MEDIA_TRACK_TYPE_AUDIO, null); } TrackInfo(int type, MediaFormat f) { mType = type; mFormat = f; } public int getTrackType() { return mType; } public String getLanguage() { return "und"; } public MediaFormat getFormat() { return mFormat; }
        // ---- generated by tools/compat/fillmembers.py (TrackInfo): the platform's members this class does not write (signatures only)
        public static final int MEDIA_TRACK_TYPE_METADATA = 5;
        public int describeContents() { return 0; }
        public boolean hasHapticChannels() { return false; }
        public void writeToParcel(android.os.Parcel p0, int p1) {}
        // ---- end of generated members (TrackInfo)
    }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    private final java.util.HashMap<String, Object> huskFill = new java.util.HashMap<>();
    public static final boolean APPLY_METADATA_FILTER = true;
    public static final boolean BYPASS_METADATA_FILTER = false;
    public static final int MEDIA_ERROR_SYSTEM = -2147483648;
    public static final int MEDIA_INFO_AUDIO_NOT_PLAYING = 804;
    public static final int MEDIA_INFO_BAD_INTERLEAVING = 800;
    public static final int MEDIA_INFO_EXTERNAL_METADATA_UPDATE = 803;
    public static final int MEDIA_INFO_METADATA_UPDATE = 802;
    public static final int MEDIA_INFO_NETWORK_BANDWIDTH = 703;
    public static final int MEDIA_INFO_STARTED_AS_NEXT = 2;
    public static final int MEDIA_INFO_SUBTITLE_TIMED_OUT = 902;
    public static final int MEDIA_INFO_TIMED_TEXT_ERROR = 900;
    public static final int MEDIA_INFO_UNSUPPORTED_SUBTITLE = 901;
    public static final int MEDIA_INFO_VIDEO_NOT_PLAYING = 805;
    public static final int MEDIA_INFO_VIDEO_TRACK_LAGGING = 700;
    public static final java.lang.String MEDIA_MIMETYPE_TEXT_CEA_608 = "text/cea-608";
    public static final java.lang.String MEDIA_MIMETYPE_TEXT_CEA_708 = "text/cea-708";
    public static final java.lang.String MEDIA_MIMETYPE_TEXT_SUBRIP = "application/x-subrip";
    public static final java.lang.String MEDIA_MIMETYPE_TEXT_VTT = "text/vtt";
    public static final boolean METADATA_ALL = false;
    public static final boolean METADATA_UPDATE_ONLY = true;
    public static final int PLAYBACK_RATE_AUDIO_MODE_DEFAULT = 0;
    public static final int PLAYBACK_RATE_AUDIO_MODE_RESAMPLE = 2;
    public static final int PLAYBACK_RATE_AUDIO_MODE_STRETCH = 1;
    public static final int PREPARE_DRM_STATUS_PREPARATION_ERROR = 3;
    public static final int PREPARE_DRM_STATUS_PROVISIONING_NETWORK_ERROR = 1;
    public static final int PREPARE_DRM_STATUS_PROVISIONING_SERVER_ERROR = 2;
    public static final int PREPARE_DRM_STATUS_SUCCESS = 0;
    public static int native_pullBatteryData(android.os.Parcel p0) { return 0; }
    public void addSubtitleSource(java.io.InputStream p0, android.media.MediaFormat p1) {}
    public void addTimedTextSource(android.content.Context p0, android.net.Uri p1, java.lang.String p2) {}
    public void addTimedTextSource(java.io.FileDescriptor p0, long p1, long p2, java.lang.String p3) {}
    public void addTimedTextSource(java.io.FileDescriptor p0, java.lang.String p1) {}
    public void clearOnMediaTimeDiscontinuityListener() {}
    public void clearOnSubtitleDataListener() {}
    public android.media.VolumeShaper createVolumeShaper(android.media.VolumeShaper.Configuration p0) { return null; }
    public android.media.PlaybackParams easyPlaybackParams(float p0, int p1) { return null; }
    public android.media.MediaPlayer.DrmInfo getDrmInfo() { return null; }
    public java.lang.String getDrmPropertyString(java.lang.String p0) { return null; }
    public android.media.MediaDrm.KeyRequest getKeyRequest(byte[] p0, byte[] p1, java.lang.String p2, int p3, java.util.Map p4) { return null; }
    public android.os.PersistableBundle getMetrics() { return null; }
    public java.util.List getRoutedDevices() { return new java.util.ArrayList(); }
    public int getSelectedTrack(int p0) { return 0; }
    public android.media.SyncParams getSyncParams() { return (android.media.SyncParams) huskFill.get("SyncParams"); }
    public void invoke(android.os.Parcel p0, android.os.Parcel p1) {}
    public android.os.Parcel newRequest() { return null; }
    public void notifyAt(long p0) {}
    public void prepareDrm(java.util.UUID p0) {}
    public byte[] provideKeyResponse(byte[] p0, byte[] p1) { return null; }
    public void releaseDrm() {}
    public void restoreKeys(byte[] p0) {}
    public void setDrmPropertyString(java.lang.String p0, java.lang.String p1) {}
    public int setMetadataFilter(java.util.Set p0, java.util.Set p1) { return 0; }
    public void setOnDrmConfigHelper(android.media.MediaPlayer.OnDrmConfigHelper p0) {}
    public void setOnDrmInfoListener(android.media.MediaPlayer.OnDrmInfoListener p0) {}
    public void setOnDrmInfoListener(android.media.MediaPlayer.OnDrmInfoListener p0, android.os.Handler p1) {}
    public void setOnDrmPreparedListener(android.media.MediaPlayer.OnDrmPreparedListener p0) {}
    public void setOnDrmPreparedListener(android.media.MediaPlayer.OnDrmPreparedListener p0, android.os.Handler p1) {}
    public void setOnMediaTimeDiscontinuityListener(android.media.MediaPlayer.OnMediaTimeDiscontinuityListener p0) {}
    public void setOnMediaTimeDiscontinuityListener(android.media.MediaPlayer.OnMediaTimeDiscontinuityListener p0, android.os.Handler p1) {}
    public void setOnRtpRxNoticeListener(android.content.Context p0, java.util.concurrent.Executor p1, android.media.MediaPlayer.OnRtpRxNoticeListener p2) {}
    public void setOnSubtitleDataListener(android.media.MediaPlayer.OnSubtitleDataListener p0) {}
    public void setOnSubtitleDataListener(android.media.MediaPlayer.OnSubtitleDataListener p0, android.os.Handler p1) {}
    public void setOnTimedMetaDataAvailableListener(android.media.MediaPlayer.OnTimedMetaDataAvailableListener p0) {}
    public void setRetransmitEndpoint(java.net.InetSocketAddress p0) {}
    public void setSyncParams(android.media.SyncParams p0) { huskFill.put("SyncParams", p0); }
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static final class DrmInfo {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public java.util.Map getPssh() { return (huskProps.get("Pssh") != null ? (java.util.Map) huskProps.get("Pssh") : new java.util.HashMap()); }
        public java.util.UUID[] getSupportedSchemes() { return (java.util.UUID[]) huskProps.get("SupportedSchemes"); }
        protected DrmInfo() {}
    }
    public static final class MetricsConstants {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static final java.lang.String CODEC_AUDIO = "android.media.mediaplayer.audio.codec";
        public static final java.lang.String CODEC_VIDEO = "android.media.mediaplayer.video.codec";
        public static final java.lang.String DURATION = "android.media.mediaplayer.durationMs";
        public static final java.lang.String ERRORS = "android.media.mediaplayer.err";
        public static final java.lang.String ERROR_CODE = "android.media.mediaplayer.errcode";
        public static final java.lang.String FRAMES = "android.media.mediaplayer.frames";
        public static final java.lang.String FRAMES_DROPPED = "android.media.mediaplayer.dropped";
        public static final java.lang.String HEIGHT = "android.media.mediaplayer.height";
        public static final java.lang.String MIME_TYPE_AUDIO = "android.media.mediaplayer.audio.mime";
        public static final java.lang.String MIME_TYPE_VIDEO = "android.media.mediaplayer.video.mime";
        public static final java.lang.String PLAYING = "android.media.mediaplayer.playingMs";
        public static final java.lang.String WIDTH = "android.media.mediaplayer.width";
        protected MetricsConstants() {}
    }
    public static final class NoDrmSchemeException extends android.media.MediaDrmException {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public NoDrmSchemeException(java.lang.String p0) { super(p0); }
        NoDrmSchemeException() { this((java.lang.String) null); }
    }
    public interface OnDrmConfigHelper {
        void onDrmConfig(android.media.MediaPlayer p0);
    }
    public interface OnDrmInfoListener {
        void onDrmInfo(android.media.MediaPlayer p0, android.media.MediaPlayer.DrmInfo p1);
    }
    public interface OnDrmPreparedListener {
        void onDrmPrepared(android.media.MediaPlayer p0, int p1);
    }
    public interface OnMediaTimeDiscontinuityListener {
        void onMediaTimeDiscontinuity(android.media.MediaPlayer p0, android.media.MediaTimestamp p1);
    }
    public interface OnRtpRxNoticeListener {
        void onRtpRxNotice(android.media.MediaPlayer p0, int p1, int[] p2);
    }
    public interface OnSubtitleDataListener {
        void onSubtitleData(android.media.MediaPlayer p0, android.media.SubtitleData p1);
    }
    public interface OnTimedMetaDataAvailableListener {
        void onTimedMetaDataAvailable(android.media.MediaPlayer p0, android.media.TimedMetaData p1);
    }
    public static final class ProvisioningNetworkErrorException extends android.media.MediaDrmException {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public ProvisioningNetworkErrorException(java.lang.String p0) { super(p0); }
        ProvisioningNetworkErrorException() { this((java.lang.String) null); }
    }
    public static final class ProvisioningServerErrorException extends android.media.MediaDrmException {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public ProvisioningServerErrorException(java.lang.String p0) { super(p0); }
        ProvisioningServerErrorException() { this((java.lang.String) null); }
    }
    // ---- end of generated nested classes
}
