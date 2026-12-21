package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Demuxes a media file or stream into compressed samples for MediaCodec.
 * Two backends: AVFoundation (husk.MediaExtractorNative) for MP4/MOV/M4A/MP3/WAV/FLAC/AAC
 * and progressive HTTP, and the Java demuxer (husk.VideoDemuxer) for MPEG-TS and HLS
 * playlists, which AVFoundation will not read as files. Sample flags, track formats
 * (csd included) and seek modes follow Android's extractor contract.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaExtractor {
    public static final int SAMPLE_FLAG_SYNC = 1;
    public static final int SAMPLE_FLAG_ENCRYPTED = 2;
    public static final int SAMPLE_FLAG_PARTIAL_FRAME = 4;
    public static final int SEEK_TO_PREVIOUS_SYNC = 0;
    public static final int SEEK_TO_NEXT_SYNC = 1;
    public static final int SEEK_TO_CLOSEST_SYNC = 2;

    private long mNative;
    private husk.VideoDemuxer mDemux;
    private final List<MediaFormat> mFormats = new ArrayList<>();
    private final boolean[] mSelected = new boolean[64];
    private boolean mHasSource, mReleased;
    private byte[] mCurrent;
    private int mCurTrack = -1, mCurFlags;
    private long mCurPtsUs = -1;
    private boolean mEos;
    private final long[] mMeta = new long[4];
    private android.media.metrics.LogSessionId mLogSessionId;

    public MediaExtractor() {}

    // ------------------------------------------------------------------ data sources

    private void checkNoSource() {
        if (mReleased) throw new IllegalStateException("released");
        if (mHasSource) throw new IllegalStateException("setDataSource called twice");
    }

    private void openNative(String pathOrUrl, Map<String, String> headers) throws IOException {
        String packed = null;
        if (headers != null && !headers.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(e.getKey()).append(": ").append(e.getValue());
            }
            packed = sb.toString();
        }
        mNative = husk.MediaExtractorNative.open(pathOrUrl, packed);
        if (mNative == 0) throw new IOException("Failed to open " + pathOrUrl);
        buildFormatsFromNative();
    }

    private void openDemuxBytes(byte[] bytes) throws IOException {
        husk.VideoDemuxer dm = new husk.VideoDemuxer();
        boolean ok = false;
        if (husk.VideoDemuxer.looksLikeMp4(bytes)) ok = dm.openMp4(bytes);
        else if (husk.VideoDemuxer.looksLikeTs(bytes)) { dm.openTs(); dm.feedTs(bytes, 0, bytes.length); dm.tsEos(); ok = !dm.tracks().isEmpty(); }
        if (!ok) throw new IOException("unsupported container");
        mDemux = dm;
        for (husk.VideoDemuxer.Track t : dm.tracks()) {
            MediaFormat f = t.format();
            if (t.durationUs > 0) f.setLong(MediaFormat.KEY_DURATION, t.durationUs);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, t.video ? Math.max(1 << 20, t.width * t.height * 3 / 2) : 1 << 16);
            mFormats.add(f);
        }
        mHasSource = true;
    }

    private static byte[] readAll(InputStream in, long cap) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
            if (out.size() > cap) throw new IOException("media too large to buffer");
        }
        return out.toByteArray();
    }

    private void openBytes(byte[] bytes) throws IOException {
        if (husk.VideoDemuxer.looksLikeTs(bytes)) { openDemuxBytes(bytes); return; }
        File tmp = File.createTempFile("husk-extractor", ".bin");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(bytes); }
        try { openNative(tmp.getAbsolutePath(), null); }
        catch (IOException e) { openDemuxBytes(bytes); }
    }

    public void setDataSource(String path) throws IOException { setDataSource(path, null); }

    public void setDataSource(String path, Map<String, String> headers) throws IOException {
        checkNoSource();
        if (path == null) throw new NullPointerException();
        if (path.startsWith("http://") || path.startsWith("https://")) {
            if (path.contains(".m3u8")) { openHls(path, headers); return; }
            try { openNative(path, headers); return; }
            catch (IOException e) { /* fall through to a buffered fetch */ }
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(path).openConnection();
            if (headers != null) for (Map.Entry<String, String> en : headers.entrySet()) c.setRequestProperty(en.getKey(), en.getValue());
            try (InputStream in = c.getInputStream()) { openBytes(readAll(in, 256L << 20)); }
            return;
        }
        File f = new File(path);
        if (!f.isFile()) throw new IOException("no such file: " + path);
        byte[] head = new byte[400];
        try (InputStream in = new FileInputStream(f)) { int r = in.read(head); if (r < head.length) head = java.util.Arrays.copyOf(head, Math.max(r, 0)); }
        if (husk.VideoDemuxer.looksLikeTs(head)) {
            try (InputStream in = new FileInputStream(f)) { openDemuxBytes(readAll(in, 512L << 20)); }
            return;
        }
        try { openNative(path, headers); }
        catch (IOException e) {
            try (InputStream in = new FileInputStream(f)) { openDemuxBytes(readAll(in, 512L << 20)); }
        }
    }

    /** HLS VOD: fetch the playlist, take the first variant, download its segments into the TS demuxer. */
    private void openHls(String url, Map<String, String> headers) throws IOException {
        String playlist = fetchText(url, headers);
        String media = null;
        List<String> segments = new ArrayList<>();
        String base = url.substring(0, url.lastIndexOf('/') + 1);
        for (String line : playlist.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String abs = line.startsWith("http") ? line : base + line;
            if (line.contains(".m3u8") && media == null) media = abs;
            else segments.add(abs);
        }
        if (segments.isEmpty() && media != null) {
            playlist = fetchText(media, headers);
            base = media.substring(0, media.lastIndexOf('/') + 1);
            for (String line : playlist.split("\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                segments.add(line.startsWith("http") ? line : base + line);
            }
        }
        if (segments.isEmpty()) throw new IOException("empty HLS playlist");
        husk.VideoDemuxer dm = new husk.VideoDemuxer();
        dm.openTs();
        long total = 0;
        for (String seg : segments) {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(seg).openConnection();
            if (headers != null) for (Map.Entry<String, String> en : headers.entrySet()) c.setRequestProperty(en.getKey(), en.getValue());
            try (InputStream in = c.getInputStream()) {
                byte[] b = readAll(in, 64L << 20);
                total += b.length;
                if (total > (512L << 20)) throw new IOException("HLS stream too large to buffer");
                dm.feedTs(b, 0, b.length);
            }
        }
        dm.tsEos();
        if (dm.tracks().isEmpty()) throw new IOException("no tracks in HLS stream");
        mDemux = dm;
        for (husk.VideoDemuxer.Track t : dm.tracks()) {
            MediaFormat f = t.format();
            if (t.durationUs > 0) f.setLong(MediaFormat.KEY_DURATION, t.durationUs);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, t.video ? Math.max(1 << 20, t.width * t.height * 3 / 2) : 1 << 16);
            mFormats.add(f);
        }
        mHasSource = true;
    }

    private static String fetchText(String url, Map<String, String> headers) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        if (headers != null) for (Map.Entry<String, String> en : headers.entrySet()) c.setRequestProperty(en.getKey(), en.getValue());
        try (InputStream in = c.getInputStream()) { return new String(readAll(in, 4L << 20), "UTF-8"); }
    }

    private static int fdInt(FileDescriptor fd) {
        try {
            java.lang.reflect.Field f = FileDescriptor.class.getDeclaredField("descriptor");
            f.setAccessible(true);
            return f.getInt(fd);
        } catch (Exception e) { return -1; }
    }

    public void setDataSource(FileDescriptor fd) throws IOException { setDataSource(fd, 0, 0x7ffffffffffffffL); }

    public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException {
        checkNoSource();
        int fdi = fdInt(fd);
        if (fdi >= 0 && offset == 0) {
            mNative = husk.MediaExtractorNative.openFd(fdi, 0, length);
            if (mNative != 0) { buildFormatsFromNative(); return; }
        }
        try (InputStream in = new FileInputStream(fd)) {
            if (offset > 0) skipFully(in, offset);
            openBytes(readAll(in, Math.min(length, 512L << 20)));
        }
    }

    private void buildFormatsFromNative() throws IOException {
        int n = husk.MediaExtractorNative.trackCount(mNative);
        long[] nums = new long[11];
        Object[] objs = new Object[5];
        for (int i = 0; i < n; i++) {
            if (!husk.MediaExtractorNative.trackInfo(mNative, i, nums, objs)) continue;
            String mime = (String) objs[0];
            boolean video = nums[0] != 0;
            MediaFormat f = video ? MediaFormat.createVideoFormat(mime, (int) nums[1], (int) nums[2])
                                  : MediaFormat.createAudioFormat(mime, (int) nums[3], (int) nums[4]);
            if (nums[5] > 0) f.setInteger(MediaFormat.KEY_BIT_RATE, (int) nums[5]);
            if (nums[6] != 0) f.setInteger(MediaFormat.KEY_ROTATION, (int) nums[6]);
            if (nums[7] != 0) f.setInteger(MediaFormat.KEY_PCM_ENCODING, (int) nums[7]);
            if (nums[8] > 0) f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, (int) nums[8]);
            if (nums[9] > 0) f.setLong(MediaFormat.KEY_DURATION, nums[9]);
            float fps = Float.intBitsToFloat((int) nums[10]);
            if (video && fps > 0) f.setFloat(MediaFormat.KEY_FRAME_RATE, fps);
            if (objs[1] != null) f.setString(MediaFormat.KEY_LANGUAGE, (String) objs[1]);
            for (int c = 0; c < 3; c++) if (objs[2 + c] != null) f.setByteBuffer("csd-" + c, ByteBuffer.wrap((byte[]) objs[2 + c]));
            mFormats.add(f);
        }
        if (mFormats.isEmpty()) { husk.MediaExtractorNative.release(mNative); mNative = 0; throw new IOException("no tracks"); }
        mHasSource = true;
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) { long s = in.skip(n); if (s <= 0) { if (in.read() < 0) break; s = 1; } n -= s; }
    }

    public void setDataSource(MediaDataSource source) throws IOException {
        checkNoSource();
        if (source == null) throw new NullPointerException();
        long size = source.getSize();
        if (size < 0 || size > (512L << 20)) throw new IOException("MediaDataSource size " + size);
        byte[] bytes = new byte[(int) size];
        int off = 0;
        while (off < bytes.length) {
            int r = source.readAt(off, bytes, off, bytes.length - off);
            if (r < 0) break;
            off += r;
        }
        openBytes(off == bytes.length ? bytes : java.util.Arrays.copyOf(bytes, off));
    }

    public void setDataSource(AssetFileDescriptor afd) throws IOException {
        checkNoSource();
        if (afd == null) throw new NullPointerException();
        setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
    }

    public void setDataSource(Context context, Uri uri, Map<String, String> headers) throws IOException {
        checkNoSource();
        if (context == null || uri == null) throw new NullPointerException();
        String scheme = uri.getScheme();
        if (scheme == null || "file".equals(scheme)) { setDataSource(uri.getPath(), headers); return; }
        if ("http".equals(scheme) || "https".equals(scheme)) { setDataSource(uri.toString(), headers); return; }
        ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r");
        if (pfd != null) {
            try { setDataSource(pfd.getFileDescriptor()); return; }
            finally { try { pfd.close(); } catch (IOException ignored) {} }
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("cannot open " + uri);
            openBytes(readAll(in, 512L << 20));
        }
    }

    // ------------------------------------------------------------------ tracks & samples

    public int getTrackCount() { return mFormats.size(); }

    public MediaFormat getTrackFormat(int index) {
        if (index < 0 || index >= mFormats.size()) throw new IllegalArgumentException("track " + index);
        return new MediaFormat(mFormats.get(index));
    }

    public void selectTrack(int index) {
        if (index < 0 || index >= mFormats.size()) throw new IllegalArgumentException("track " + index);
        mSelected[index] = true;
        if (mNative != 0) husk.MediaExtractorNative.select(mNative, index, true);
    }

    public void unselectTrack(int index) {
        if (index < 0 || index >= mFormats.size()) throw new IllegalArgumentException("track " + index);
        mSelected[index] = false;
        if (mNative != 0) husk.MediaExtractorNative.select(mNative, index, false);
    }

    private boolean ensureCurrent() {
        if (mCurrent != null) return true;
        if (mEos || !mHasSource) return false;
        if (mNative != 0) {
            byte[] b = husk.MediaExtractorNative.nextSample(mNative, mMeta);
            if (b == null) { mEos = true; return false; }
            mCurrent = b; mCurTrack = (int) mMeta[0]; mCurPtsUs = mMeta[1]; mCurFlags = (int) mMeta[2];
            return true;
        }
        if (mDemux != null) {
            husk.VideoDemuxer.Sample s;
            while ((s = mDemux.next()) != null) {
                if (!mSelected[s.track]) continue;
                mCurrent = s.data; mCurTrack = s.track; mCurPtsUs = s.ptsUs;
                mCurFlags = s.key ? SAMPLE_FLAG_SYNC : 0;
                return true;
            }
            mEos = true;
            return false;
        }
        return false;
    }

    public int readSampleData(ByteBuffer buffer, int offset) {
        if (buffer == null) throw new NullPointerException();
        if (!ensureCurrent()) return -1;
        if (offset < 0 || offset > buffer.capacity()) throw new IllegalArgumentException("offset " + offset);
        int n = Math.min(mCurrent.length, buffer.capacity() - offset);
        ByteBuffer dst = buffer.duplicate();
        dst.position(offset);
        dst.put(mCurrent, 0, n);
        return n;
    }

    public long getSampleSize() { return ensureCurrent() ? mCurrent.length : -1; }
    public long getSampleTime() { return ensureCurrent() ? mCurPtsUs : -1; }
    public int getSampleTrackIndex() { return ensureCurrent() ? mCurTrack : -1; }
    public int getSampleFlags() { return ensureCurrent() ? mCurFlags : 0; }

    public boolean advance() {
        mCurrent = null;
        return ensureCurrent();
    }

    public void seekTo(long timeUs, int mode) {
        if (!mHasSource) return;
        mCurrent = null; mEos = false;
        if (mNative != 0) husk.MediaExtractorNative.seekTo(mNative, timeUs, mode);
        else if (mDemux != null) mDemux.seekTo(timeUs);
    }

    public long getCachedDuration() {
        if (mNative != 0) return husk.MediaExtractorNative.duration(mNative);
        return mDemux != null ? mDemux.durationUs() : -1;
    }

    public boolean hasCacheReachedEndOfStream() { return mEos; }

    public Map<UUID, byte[]> getPsshInfo() { return new HashMap<>(); }
    public DrmInitData getDrmInitData() { return null; }
    public CasInfo getCasInfo(int trackIndex) { return null; }
    public boolean getSampleCryptoInfo(MediaCodec.CryptoInfo info) { return false; }
    public List<AudioPresentation> getAudioPresentations(int trackIndex) { return new ArrayList<>(); }
    public android.os.PersistableBundle getMetrics() { return new android.os.PersistableBundle(); }
    public void setLogSessionId(android.media.metrics.LogSessionId id) { mLogSessionId = id; }
    public android.media.metrics.LogSessionId getLogSessionId() { return mLogSessionId; }
    public void setMediaCas(MediaCas cas) {}

    public void release() {
        if (mNative != 0) { husk.MediaExtractorNative.release(mNative); mNative = 0; }
        mDemux = null; mCurrent = null; mReleased = true;
    }

    protected void finalize() { release(); }

    public static final class CasInfo {
        protected CasInfo() {}
        public int getSystemId() { return 0; }
        public byte[] getPrivateData() { return null; }
        public MediaCas.Session getSession() { return null; }
    }

    public static final class MetricsConstants {
        public static final String FORMAT = "android.media.mediaextractor.fmt";
        public static final String MIME_TYPE = "android.media.mediaextractor.mime";
        public static final String TRACKS = "android.media.mediaextractor.ntrk";
        private MetricsConstants() {}
    }
}
