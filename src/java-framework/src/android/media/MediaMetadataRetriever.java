package android.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import java.util.List;
import java.util.Map;

/**
 * Reads metadata and frames out of a media file or stream. The primary
 * backend is the same AVFoundation asset MediaExtractor demuxes
 * (husk.MediaExtractorNative): track formats give duration, dimensions,
 * rotation, bitrate and codec mimes; the asset's metadata items give title,
 * artist, album and the rest; AVAssetImageGenerator produces frames.
 * Sources AVFoundation cannot open (MPEG-TS, HLS) fall back to MediaExtractor
 * for the structural metadata and to a bounded MediaCodec decode for frames.
 * Still-image files are answered from BitmapFactory. Failure to open a
 * source throws IllegalArgumentException, as on Android; a missing metadata
 * value or frame reads back as null.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class MediaMetadataRetriever implements AutoCloseable {
    public static final int METADATA_KEY_CD_TRACK_NUMBER = 0;
    public static final int METADATA_KEY_ALBUM = 1;
    public static final int METADATA_KEY_ARTIST = 2;
    public static final int METADATA_KEY_AUTHOR = 3;
    public static final int METADATA_KEY_COMPOSER = 4;
    public static final int METADATA_KEY_DATE = 5;
    public static final int METADATA_KEY_GENRE = 6;
    public static final int METADATA_KEY_TITLE = 7;
    public static final int METADATA_KEY_YEAR = 8;
    public static final int METADATA_KEY_DURATION = 9;
    public static final int METADATA_KEY_NUM_TRACKS = 10;
    public static final int METADATA_KEY_WRITER = 11;
    public static final int METADATA_KEY_MIMETYPE = 12;
    public static final int METADATA_KEY_ALBUMARTIST = 13;
    public static final int METADATA_KEY_DISC_NUMBER = 14;
    public static final int METADATA_KEY_COMPILATION = 15;
    public static final int METADATA_KEY_HAS_AUDIO = 16;
    public static final int METADATA_KEY_HAS_VIDEO = 17;
    public static final int METADATA_KEY_VIDEO_WIDTH = 18;
    public static final int METADATA_KEY_VIDEO_HEIGHT = 19;
    public static final int METADATA_KEY_BITRATE = 20;
    public static final int METADATA_KEY_TIMED_TEXT_LANGUAGES = 21;
    public static final int METADATA_KEY_IS_DRM = 22;
    public static final int METADATA_KEY_LOCATION = 23;
    public static final int METADATA_KEY_VIDEO_ROTATION = 24;
    public static final int METADATA_KEY_CAPTURE_FRAMERATE = 25;
    public static final int METADATA_KEY_HAS_IMAGE = 26;
    public static final int METADATA_KEY_IMAGE_COUNT = 27;
    public static final int METADATA_KEY_IMAGE_PRIMARY = 28;
    public static final int METADATA_KEY_IMAGE_WIDTH = 29;
    public static final int METADATA_KEY_IMAGE_HEIGHT = 30;
    public static final int METADATA_KEY_IMAGE_ROTATION = 31;
    public static final int METADATA_KEY_VIDEO_FRAME_COUNT = 32;
    public static final int METADATA_KEY_EXIF_OFFSET = 33;
    public static final int METADATA_KEY_EXIF_LENGTH = 34;
    public static final int METADATA_KEY_COLOR_STANDARD = 35;
    public static final int METADATA_KEY_COLOR_TRANSFER = 36;
    public static final int METADATA_KEY_COLOR_RANGE = 37;
    public static final int METADATA_KEY_SAMPLERATE = 38;
    public static final int METADATA_KEY_BITS_PER_SAMPLE = 39;
    public static final int METADATA_KEY_VIDEO_CODEC_MIME_TYPE = 40;
    public static final int METADATA_KEY_XMP_OFFSET = 41;
    public static final int METADATA_KEY_XMP_LENGTH = 42;

    public static final int OPTION_PREVIOUS_SYNC = 0;
    public static final int OPTION_NEXT_SYNC = 1;
    public static final int OPTION_CLOSEST_SYNC = 2;
    public static final int OPTION_CLOSEST = 3;

    private static final long MAX_BUFFERED_BYTES = 512L << 20;

    private static final class Track {
        boolean video;
        int width, height, sampleRate, channels, bitrate, rotation, pcmEncoding;
        long durationUs;
        float fps;
        String mime;
    }

    private long mNative;
    private MediaExtractor mExtractor;
    private MediaExtractor mFallbackExtractor;
    private final ArrayList<Track> mTracks = new ArrayList<>();
    private long mDurationUs = -1;
    private String mPathOrUrl;
    private File mTempFile;
    private boolean mHasSource;
    private boolean mReleased;

    // still-image source
    private boolean mIsImage;
    private int mImageWidth, mImageHeight;
    private String mImageMime;
    private byte[] mImageBytes;

    public MediaMetadataRetriever() {}

    // ------------------------------------------------------------------ data sources

    private void checkUsable() {
        if (mReleased) throw new IllegalStateException("MediaMetadataRetriever is released");
    }

    private void closeSource() {
        if (mNative != 0) { husk.MediaExtractorNative.release(mNative); mNative = 0; }
        if (mExtractor != null) { mExtractor.release(); mExtractor = null; }
        if (mFallbackExtractor != null) { mFallbackExtractor.release(); mFallbackExtractor = null; }
        if (mTempFile != null) { mTempFile.delete(); mTempFile = null; }
        mTracks.clear();
        mDurationUs = -1;
        mPathOrUrl = null;
        mHasSource = false;
        mIsImage = false;
        mImageBytes = null;
        mImageMime = null;
        mImageWidth = mImageHeight = 0;
    }

    private static String packHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append(": ").append(e.getValue());
        }
        return sb.toString();
    }

    private void buildTracksNative() {
        int n = husk.MediaExtractorNative.trackCount(mNative);
        long[] nums = new long[11];
        Object[] objs = new Object[5];
        for (int i = 0; i < n; i++) {
            if (!husk.MediaExtractorNative.trackInfo(mNative, i, nums, objs)) continue;
            Track t = new Track();
            t.video = nums[0] != 0;
            t.width = (int) nums[1];
            t.height = (int) nums[2];
            t.sampleRate = (int) nums[3];
            t.channels = (int) nums[4];
            t.bitrate = (int) nums[5];
            t.rotation = (int) nums[6];
            t.pcmEncoding = (int) nums[7];
            t.durationUs = nums[9];
            t.fps = Float.intBitsToFloat((int) nums[10]);
            t.mime = (String) objs[0];
            mTracks.add(t);
        }
        mDurationUs = husk.MediaExtractorNative.duration(mNative);
        if (mDurationUs <= 0) {
            for (Track t : mTracks) if (t.durationUs > mDurationUs) mDurationUs = t.durationUs;
        }
    }

    private void buildTracksExtractor(MediaExtractor ex) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            Track t = new Track();
            t.mime = f.getString(MediaFormat.KEY_MIME);
            t.video = t.mime != null && t.mime.startsWith("video/");
            t.width = f.getInteger(MediaFormat.KEY_WIDTH, 0);
            t.height = f.getInteger(MediaFormat.KEY_HEIGHT, 0);
            t.rotation = f.getInteger(MediaFormat.KEY_ROTATION, 0);
            t.sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0);
            t.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0);
            t.bitrate = f.getInteger(MediaFormat.KEY_BIT_RATE, 0);
            t.durationUs = f.getLong(MediaFormat.KEY_DURATION, -1);
            t.fps = f.getFloat(MediaFormat.KEY_FRAME_RATE, 0f);
            mTracks.add(t);
        }
        mDurationUs = -1;
        for (Track t : mTracks) if (t.durationUs > mDurationUs) mDurationUs = t.durationUs;
        if (mDurationUs <= 0) mDurationUs = ex.getCachedDuration();
    }

    private boolean openExtractor(String pathOrUrl, Map<String, String> headers) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(pathOrUrl, headers);
            mExtractor = ex;
            buildTracksExtractor(ex);
            return !mTracks.isEmpty();
        } catch (Throwable e) {
            ex.release();
            return false;
        }
    }

    private boolean tryImageBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return false;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return false;
        mIsImage = true;
        mImageWidth = o.outWidth;
        mImageHeight = o.outHeight;
        mImageMime = o.outMimeType;
        mImageBytes = bytes;
        return true;
    }

    private boolean tryImageFile(String path) {
        try (InputStream in = new FileInputStream(path)) {
            byte[] head = new byte[65536];
            int n = in.read(head);
            if (n <= 0) return false;
            // bounds need only the header; keep the file path for the full decode
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(head, 0, n, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return false;
            mIsImage = true;
            mImageWidth = o.outWidth;
            mImageHeight = o.outHeight;
            mImageMime = o.outMimeType;
            mImageBytes = null;   // decode from mPathOrUrl on demand
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void openPathOrUrl(String pathOrUrl, Map<String, String> headers) {
        boolean http = pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://");
        if (!http && !new File(pathOrUrl).isFile())
            throw new IllegalArgumentException("Failed to open " + pathOrUrl);
        mPathOrUrl = pathOrUrl;
        if (!http || !pathOrUrl.contains(".m3u8")) {
            long h = husk.MediaExtractorNative.open(pathOrUrl, packHeaders(headers));
            if (h != 0) {
                mNative = h;
                buildTracksNative();
                if (!mTracks.isEmpty()) { mHasSource = true; return; }
                husk.MediaExtractorNative.release(mNative);
                mNative = 0;
                mTracks.clear();
            }
        }
        if (openExtractor(pathOrUrl, headers)) { mHasSource = true; return; }
        if (!http && tryImageFile(pathOrUrl)) { mHasSource = true; return; }
        throw new IllegalArgumentException("Failed to open " + pathOrUrl);
    }

    private void openBytes(byte[] bytes) {
        File tmp;
        try {
            tmp = File.createTempFile("husk-retriever", ".bin");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(bytes); }
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to buffer media: " + e.getMessage());
        }
        mTempFile = tmp;
        mPathOrUrl = tmp.getAbsolutePath();
        long h = husk.MediaExtractorNative.open(mPathOrUrl, null);
        if (h != 0) {
            mNative = h;
            buildTracksNative();
            if (!mTracks.isEmpty()) { mHasSource = true; return; }
            husk.MediaExtractorNative.release(mNative);
            mNative = 0;
            mTracks.clear();
        }
        if (openExtractor(mPathOrUrl, null)) { mHasSource = true; return; }
        if (tryImageBytes(bytes)) { mHasSource = true; return; }
        throw new IllegalArgumentException("Failed to open media bytes");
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

    private static int fdInt(FileDescriptor fd) {
        try {
            java.lang.reflect.Field f = FileDescriptor.class.getDeclaredField("descriptor");
            f.setAccessible(true);
            return f.getInt(fd);
        } catch (Exception e) { return -1; }
    }

    public void setDataSource(String path) { setDataSource(path, null); }

    public void setDataSource(String path, Map<String, String> headers) {
        checkUsable();
        if (path == null) throw new NullPointerException();
        closeSource();
        openPathOrUrl(path, headers);
    }

    public void setDataSource(FileDescriptor fd) { setDataSource(fd, 0, 0x7ffffffffffffffL); }

    public void setDataSource(FileDescriptor fd, long offset, long length) {
        checkUsable();
        if (fd == null) throw new NullPointerException();
        closeSource();
        int fdi = fdInt(fd);
        if (fdi >= 0 && offset == 0) {
            long h = husk.MediaExtractorNative.openFd(fdi, 0, length);
            if (h != 0) {
                mNative = h;
                buildTracksNative();
                if (!mTracks.isEmpty()) { mHasSource = true; return; }
                husk.MediaExtractorNative.release(mNative);
                mNative = 0;
                mTracks.clear();
            }
        }
        try (InputStream in = new FileInputStream(fd)) {
            long skip = offset;
            while (skip > 0) {
                long s = in.skip(skip);
                if (s <= 0) { if (in.read() < 0) break; s = 1; }
                skip -= s;
            }
            openBytes(readAll(in, Math.min(length, MAX_BUFFERED_BYTES)));
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read file descriptor: " + e.getMessage());
        }
    }

    public void setDataSource(Context context, Uri uri) {
        checkUsable();
        if (context == null || uri == null) throw new NullPointerException();
        closeSource();
        String scheme = uri.getScheme();
        if (scheme == null || "file".equals(scheme)) { openPathOrUrl(uri.getPath(), null); return; }
        if ("http".equals(scheme) || "https".equals(scheme)) { openPathOrUrl(uri.toString(), null); return; }
        ParcelFileDescriptor pfd = null;
        try { pfd = context.getContentResolver().openFileDescriptor(uri, "r"); }
        catch (Throwable ignored) {}
        if (pfd != null) {
            try { setDataSource(pfd.getFileDescriptor()); return; }
            finally { try { pfd.close(); } catch (IOException ignored) {} }
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalArgumentException("cannot open " + uri);
            openBytes(readAll(in, MAX_BUFFERED_BYTES));
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to open " + uri + ": " + e.getMessage());
        }
    }

    public void setDataSource(MediaDataSource dataSource) {
        checkUsable();
        if (dataSource == null) throw new NullPointerException();
        closeSource();
        try {
            long size = dataSource.getSize();
            byte[] bytes;
            if (size >= 0) {
                if (size > MAX_BUFFERED_BYTES) throw new IllegalArgumentException("MediaDataSource too large: " + size);
                bytes = new byte[(int) size];
                int off = 0;
                while (off < bytes.length) {
                    int r = dataSource.readAt(off, bytes, off, bytes.length - off);
                    if (r < 0) break;
                    off += r;
                }
                if (off < bytes.length) bytes = java.util.Arrays.copyOf(bytes, off);
            } else {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                long pos = 0;
                for (;;) {
                    int r = dataSource.readAt(pos, buf, 0, buf.length);
                    if (r < 0) break;
                    out.write(buf, 0, r);
                    pos += r;
                    if (out.size() > MAX_BUFFERED_BYTES) throw new IllegalArgumentException("MediaDataSource too large");
                }
                bytes = out.toByteArray();
            }
            openBytes(bytes);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read MediaDataSource: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ metadata

    private Track videoTrack() {
        for (Track t : mTracks) if (t.video) return t;
        return null;
    }

    private Track audioTrack() {
        for (Track t : mTracks) if (!t.video) return t;
        return null;
    }

    private String nativeMeta(String key) {
        if (mNative == 0) return null;
        try {
            String v = husk.MediaExtractorNative.metadata(mNative, key);
            return v != null && !v.isEmpty() ? v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private String containerMime() {
        Track v = videoTrack();
        Track a = audioTrack();
        String p = mPathOrUrl;
        if (p != null) {
            String s = p;
            int q = s.indexOf('?');
            if (q >= 0) s = s.substring(0, q);
            int dot = s.lastIndexOf('.');
            int slash = s.lastIndexOf('/');
            if (dot > slash && dot >= 0) {
                String ext = s.substring(dot + 1).toLowerCase(java.util.Locale.US);
                switch (ext) {
                    case "mp4": case "m4v": return v != null ? "video/mp4" : "audio/mp4";
                    case "mov": return "video/quicktime";
                    case "3gp": case "3gpp": return "video/3gpp";
                    case "m4a": return "audio/mp4";
                    case "mp3": return "audio/mpeg";
                    case "aac": return "audio/mp4a-latm";
                    case "wav": return "audio/x-wav";
                    case "flac": return "audio/flac";
                    case "ts": case "m2ts": return "video/mp2t";
                    case "mkv": return "video/x-matroska";
                    case "webm": return "video/webm";
                    case "ogg": return v != null ? "video/ogg" : "audio/ogg";
                    case "amr": return "audio/amr";
                    default: break;
                }
            }
        }
        if (v != null && v.mime != null) {
            if ("video/avc".equals(v.mime) || "video/hevc".equals(v.mime)
                    || "video/mp4v-es".equals(v.mime) || "video/av01".equals(v.mime)) return "video/mp4";
            return v.mime;
        }
        if (a != null) return a.mime;
        return null;
    }

    private long frameCountEstimate() {
        Track v = videoTrack();
        if (v == null || v.fps <= 0 || mDurationUs <= 0) return -1;
        return Math.round(mDurationUs / 1000000.0 * v.fps);
    }

    public String extractMetadata(int keyCode) {
        checkUsable();
        if (!mHasSource) return null;
        if (mIsImage) {
            switch (keyCode) {
                case METADATA_KEY_HAS_IMAGE: return "yes";
                case METADATA_KEY_IMAGE_COUNT: return "1";
                case METADATA_KEY_IMAGE_PRIMARY: return "0";
                case METADATA_KEY_IMAGE_WIDTH: return String.valueOf(mImageWidth);
                case METADATA_KEY_IMAGE_HEIGHT: return String.valueOf(mImageHeight);
                case METADATA_KEY_IMAGE_ROTATION: return "0";
                case METADATA_KEY_MIMETYPE: return mImageMime;
                case METADATA_KEY_NUM_TRACKS: return "0";
                default: return null;
            }
        }
        Track v = videoTrack();
        Track a = audioTrack();
        switch (keyCode) {
            case METADATA_KEY_DURATION:
                return mDurationUs > 0 ? String.valueOf(mDurationUs / 1000) : null;
            case METADATA_KEY_VIDEO_WIDTH:
                return v != null && v.width > 0 ? String.valueOf(v.width) : null;
            case METADATA_KEY_VIDEO_HEIGHT:
                return v != null && v.height > 0 ? String.valueOf(v.height) : null;
            case METADATA_KEY_VIDEO_ROTATION:
                return v != null ? String.valueOf(v.rotation) : null;
            case METADATA_KEY_VIDEO_CODEC_MIME_TYPE:
                return v != null ? v.mime : null;
            case METADATA_KEY_MIMETYPE:
                return containerMime();
            case METADATA_KEY_NUM_TRACKS:
                return String.valueOf(mTracks.size());
            case METADATA_KEY_HAS_VIDEO:
                return v != null ? "yes" : null;
            case METADATA_KEY_HAS_AUDIO:
                return a != null ? "yes" : null;
            case METADATA_KEY_BITRATE: {
                long sum = 0;
                for (Track t : mTracks) if (t.bitrate > 0) sum += t.bitrate;
                return sum > 0 ? String.valueOf(sum) : null;
            }
            case METADATA_KEY_CAPTURE_FRAMERATE:
                if (v == null || v.fps <= 0) return null;
                return v.fps == Math.floor(v.fps) ? String.valueOf((int) v.fps) : String.valueOf(v.fps);
            case METADATA_KEY_VIDEO_FRAME_COUNT: {
                long fc = frameCountEstimate();
                return fc > 0 ? String.valueOf(fc) : null;
            }
            case METADATA_KEY_SAMPLERATE:
                return a != null && a.sampleRate > 0 ? String.valueOf(a.sampleRate) : null;
            case METADATA_KEY_BITS_PER_SAMPLE:
                if (a == null) return null;
                switch (a.pcmEncoding) {
                    case 3: return "8";    // ENCODING_PCM_8BIT
                    case 2: return "16";   // ENCODING_PCM_16BIT
                    case 22: return "32";  // ENCODING_PCM_32BIT
                    case 4: return "32";   // ENCODING_PCM_FLOAT
                    default: return null;
                }
            case METADATA_KEY_TITLE: return nativeMeta("title");
            case METADATA_KEY_ARTIST: return nativeMeta("artist");
            case METADATA_KEY_ALBUM: return nativeMeta("album");
            case METADATA_KEY_ALBUMARTIST: return nativeMeta("albumArtist");
            case METADATA_KEY_COMPOSER: return nativeMeta("composer");
            case METADATA_KEY_AUTHOR: return nativeMeta("author");
            case METADATA_KEY_WRITER: return nativeMeta("writer");
            case METADATA_KEY_GENRE: return nativeMeta("genre");
            case METADATA_KEY_DATE: return nativeMeta("date");
            case METADATA_KEY_YEAR: {
                String year = nativeMeta("year");
                if (year != null) return year;
                String date = nativeMeta("date");
                if (date != null && date.length() >= 4) {
                    String y = date.substring(0, 4);
                    boolean digits = true;
                    for (int i = 0; i < 4; i++) if (!Character.isDigit(y.charAt(i))) digits = false;
                    if (digits) return y;
                }
                return null;
            }
            case METADATA_KEY_CD_TRACK_NUMBER: return nativeMeta("track");
            case METADATA_KEY_DISC_NUMBER: return nativeMeta("disc");
            case METADATA_KEY_COMPILATION: return nativeMeta("compilation");
            case METADATA_KEY_LOCATION: return nativeMeta("location");
            case METADATA_KEY_IS_DRM: return nativeMeta("isDrm");
            case METADATA_KEY_COLOR_STANDARD: return nativeMeta("colorStandard");
            case METADATA_KEY_COLOR_TRANSFER: return nativeMeta("colorTransfer");
            case METADATA_KEY_COLOR_RANGE: return nativeMeta("colorRange");
            default: return null;
        }
    }

    public byte[] getEmbeddedPicture() {
        checkUsable();
        if (!mHasSource || mNative == 0) return null;
        try {
            byte[] art = husk.MediaExtractorNative.artwork(mNative);
            return art != null && art.length > 0 ? art : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ frames

    private static void setActualConfig(BitmapParams params, Bitmap bmp) {
        if (params != null && bmp != null) params.setActualConfig(bmp.getConfig());
    }

    private Bitmap decodeImage() {
        try {
            if (mImageBytes != null)
                return BitmapFactory.decodeByteArray(mImageBytes, 0, mImageBytes.length);
            if (mPathOrUrl != null) return BitmapFactory.decodeFile(mPathOrUrl);
        } catch (Throwable ignored) {}
        return null;
    }

    private static Bitmap scaleToFit(Bitmap bmp, int maxW, int maxH) {
        if (bmp == null || (maxW <= 0 && maxH <= 0)) return bmp;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 0 || h <= 0) return bmp;
        double scale = 1.0;
        if (maxW > 0) scale = Math.min(scale, (double) maxW / w);
        if (maxH > 0) scale = Math.min(scale, (double) maxH / h);
        if (scale >= 1.0) return bmp;
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
        return scaled != null ? scaled : bmp;
    }

    private Bitmap nativeFrame(long timeUs, int option, int maxW, int maxH) {
        if (mNative == 0) return null;
        try {
            int[] dims = new int[2];
            int[] px = husk.MediaExtractorNative.frameAtTime(mNative, timeUs, option, maxW, maxH, dims);
            if (px == null || dims[0] <= 0 || dims[1] <= 0 || px.length < dims[0] * dims[1]) return null;
            return Bitmap.createBitmap(px, dims[0], dims[1], Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return null;
        }
    }

    private MediaExtractor fallbackExtractor() {
        if (mExtractor != null) return mExtractor;
        if (mFallbackExtractor != null) return mFallbackExtractor;
        if (mPathOrUrl == null) return null;
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(mPathOrUrl);
            mFallbackExtractor = ex;
            return ex;
        } catch (Throwable e) {
            ex.release();
            return null;
        }
    }

    private static int videoTrackIndex(MediaExtractor ex) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) return i;
        }
        return -1;
    }

    private static int clamp255(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    /** NV12 (semiplanar YUV420, BT.601 limited range) to ARGB pixels. */
    private static int[] nv12ToArgb(byte[] yuv, int w, int h, int stride, int sliceHeight) {
        int[] out = new int[w * h];
        int uvBase = stride * sliceHeight;
        for (int y = 0; y < h; y++) {
            int yRow = y * stride;
            int uvRow = uvBase + (y / 2) * stride;
            for (int x = 0; x < w; x++) {
                int yy = yuv[yRow + x] & 0xFF;
                int uv = uvRow + (x & ~1);
                int u = (uv < yuv.length ? yuv[uv] & 0xFF : 128) - 128;
                int v = (uv + 1 < yuv.length ? yuv[uv + 1] & 0xFF : 128) - 128;
                int c = 298 * (yy - 16);
                int r = clamp255((c + 409 * v + 128) >> 8);
                int g = clamp255((c - 100 * u - 208 * v + 128) >> 8);
                int b = clamp255((c + 516 * u + 128) >> 8);
                out[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    private static Bitmap rotateArgb(int[] px, int w, int h, int rotation) {
        int rot = ((rotation % 360) + 360) % 360;
        if (rot == 0) return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        if (rot == 180) {
            int[] out = new int[px.length];
            for (int i = 0; i < px.length; i++) out[px.length - 1 - i] = px[i];
            return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
        }
        int[] out = new int[px.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (rot == 90) out[x * h + (h - 1 - y)] = px[y * w + x];
                else out[(w - 1 - x) * h + y] = px[y * w + x];
            }
        }
        return Bitmap.createBitmap(out, h, w, Bitmap.Config.ARGB_8888);
    }

    private static final class DecodedFrame {
        int[] argb;
        int width, height;
        long ptsUs;
    }

    /**
     * Decodes with MediaCodec until the wanted frame appears. wantIndex >= 0
     * counts output frames from the start; otherwise targetUs/option pick the
     * frame the way getFrameAtTime's options describe. Bounded in samples and
     * wall time; any failure reads as no frame.
     */
    private DecodedFrame decodeFrame(long targetUs, int option, int wantIndex) {
        MediaExtractor ex = fallbackExtractor();
        if (ex == null) return null;
        int vtrack = videoTrackIndex(ex);
        if (vtrack < 0) return null;
        MediaFormat fmt = ex.getTrackFormat(vtrack);
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        if (mime == null) return null;
        int rotation = fmt.getInteger(MediaFormat.KEY_ROTATION, 0);
        MediaCodec codec = null;
        try {
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            ex.selectTrack(vtrack);
            if (wantIndex >= 0) {
                ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            } else {
                int mode = option == OPTION_NEXT_SYNC ? MediaExtractor.SEEK_TO_NEXT_SYNC
                        : option == OPTION_CLOSEST_SYNC ? MediaExtractor.SEEK_TO_CLOSEST_SYNC
                        : MediaExtractor.SEEK_TO_PREVIOUS_SYNC;
                ex.seekTo(Math.max(0, targetUs), mode);
            }
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            DecodedFrame prev = null;
            int framesSeen = 0;
            int samplesFed = 0;
            boolean inputEos = false;
            long deadline = System.nanoTime() + 10000000000L;   // 10s
            int sampleCap = wantIndex >= 0 ? wantIndex * 2 + 900 : 1500;
            while (System.nanoTime() < deadline) {
                if (!inputEos) {
                    int inIndex = codec.dequeueInputBuffer(5000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        int size = in != null ? ex.readSampleData(in, 0) : -1;
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEos = true;
                        } else {
                            long pts = ex.getSampleTime();
                            int flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                            codec.queueInputBuffer(inIndex, 0, size, Math.max(0, pts), flags);
                            ex.advance();
                            if (++samplesFed > sampleCap) return prev;
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 5000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue;
                if (outIndex < 0) {
                    if (inputEos) return prev;
                    continue;
                }
                DecodedFrame frame = null;
                if (info.size > 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    MediaFormat outFmt = codec.getOutputFormat();
                    int w = outFmt.getInteger(MediaFormat.KEY_WIDTH, fmt.getInteger(MediaFormat.KEY_WIDTH, 0));
                    int h = outFmt.getInteger(MediaFormat.KEY_HEIGHT, fmt.getInteger(MediaFormat.KEY_HEIGHT, 0));
                    int stride = outFmt.getInteger("stride", w);
                    int slice = outFmt.getInteger("slice-height", h);
                    if (outBuf != null && w > 0 && h > 0) {
                        byte[] yuv = new byte[info.size];
                        ByteBuffer dup = outBuf.duplicate();
                        dup.position(info.offset);
                        dup.get(yuv, 0, Math.min(info.size, dup.remaining()));
                        if (yuv.length >= stride * slice + stride * ((h + 1) / 2)) {
                            frame = new DecodedFrame();
                            frame.argb = nv12ToArgb(yuv, w, h, stride, slice);
                            frame.width = w;
                            frame.height = h;
                            frame.ptsUs = info.presentationTimeUs;
                        }
                    }
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIndex, false);
                if (frame != null) {
                    if (wantIndex >= 0) {
                        if (framesSeen == wantIndex) { frame.ptsUs = info.presentationTimeUs; return frame; }
                        framesSeen++;
                        prev = frame;
                    } else if (option == OPTION_CLOSEST) {
                        if (frame.ptsUs >= targetUs) {
                            if (prev != null && targetUs - prev.ptsUs < frame.ptsUs - targetUs) return prev;
                            return frame;
                        }
                        prev = frame;
                    } else {
                        return frame;
                    }
                }
                if (eos) return wantIndex >= 0 ? null : prev;
            }
            return wantIndex >= 0 ? null : prev;
        } catch (Throwable t) {
            return null;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
                try { codec.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private Bitmap frameBitmap(long timeUs, int option, int maxW, int maxH, BitmapParams params) {
        if (mIsImage) {
            Bitmap img = decodeImage();
            setActualConfig(params, img);
            return scaleToFit(img, maxW, maxH);
        }
        if (videoTrack() == null) return null;
        Bitmap bmp = nativeFrame(timeUs, option, maxW, maxH);
        if (bmp != null) {
            setActualConfig(params, bmp);
            return bmp;
        }
        DecodedFrame f = decodeFrame(timeUs, option, -1);
        if (f == null) return null;
        Track v = videoTrack();
        bmp = rotateArgb(f.argb, f.width, f.height, v != null ? v.rotation : 0);
        setActualConfig(params, bmp);
        return scaleToFit(bmp, maxW, maxH);
    }

    public Bitmap getFrameAtTime() { return getFrameAtTime(-1, OPTION_CLOSEST_SYNC); }

    public Bitmap getFrameAtTime(long timeUs) { return getFrameAtTime(timeUs, OPTION_CLOSEST_SYNC); }

    public Bitmap getFrameAtTime(long timeUs, int option) {
        return getFrameAtTime(timeUs, option, null);
    }

    public Bitmap getFrameAtTime(long timeUs, int option, BitmapParams params) {
        checkUsable();
        if (!mHasSource) return null;
        long t = timeUs;
        if (t < 0) t = mDurationUs > 0 ? mDurationUs / 2 : 0;
        if (mDurationUs > 0 && t > mDurationUs) t = mDurationUs;
        return frameBitmap(t, option, 0, 0, params);
    }

    public Bitmap getScaledFrameAtTime(long timeUs, int option, int dstWidth, int dstHeight) {
        return getScaledFrameAtTime(timeUs, option, dstWidth, dstHeight, null);
    }

    public Bitmap getScaledFrameAtTime(long timeUs, int option, int dstWidth, int dstHeight,
                                       BitmapParams params) {
        checkUsable();
        if (!mHasSource) return null;
        long t = timeUs;
        if (t < 0) t = mDurationUs > 0 ? mDurationUs / 2 : 0;
        if (mDurationUs > 0 && t > mDurationUs) t = mDurationUs;
        return frameBitmap(t, option, dstWidth, dstHeight, params);
    }

    public Bitmap getFrameAtIndex(int frameIndex) { return getFrameAtIndex(frameIndex, null); }

    public Bitmap getFrameAtIndex(int frameIndex, BitmapParams params) {
        checkUsable();
        if (frameIndex < 0) throw new IllegalArgumentException("frameIndex=" + frameIndex);
        if (!mHasSource) return null;
        if (mIsImage) {
            if (frameIndex != 0) return null;
            Bitmap img = decodeImage();
            setActualConfig(params, img);
            return img;
        }
        Track v = videoTrack();
        if (v == null) return null;
        long count = frameCountEstimate();
        if (count > 0 && frameIndex >= count) return null;
        if (mNative != 0 && v.fps > 0) {
            long timeUs = Math.round(frameIndex * 1000000.0 / v.fps);
            Bitmap bmp = nativeFrame(timeUs, OPTION_CLOSEST, 0, 0);
            if (bmp != null) {
                setActualConfig(params, bmp);
                return bmp;
            }
        }
        DecodedFrame f = decodeFrame(0, OPTION_CLOSEST, frameIndex);
        if (f == null) return null;
        Bitmap bmp = rotateArgb(f.argb, f.width, f.height, v.rotation);
        setActualConfig(params, bmp);
        return bmp;
    }

    public List<Bitmap> getFramesAtIndex(int startIndex, int numFrames) {
        return getFramesAtIndex(startIndex, numFrames, null);
    }

    public List<Bitmap> getFramesAtIndex(int startIndex, int numFrames, BitmapParams params) {
        checkUsable();
        if (startIndex < 0) throw new IllegalArgumentException("startIndex=" + startIndex);
        if (numFrames <= 0) throw new IllegalArgumentException("numFrames=" + numFrames);
        ArrayList<Bitmap> frames = new ArrayList<>();
        for (int i = 0; i < numFrames; i++) frames.add(getFrameAtIndex(startIndex + i, params));
        return frames;
    }

    public Bitmap getImageAtIndex(int imageIndex) { return getImageAtIndex(imageIndex, null); }

    public Bitmap getImageAtIndex(int imageIndex, BitmapParams params) {
        checkUsable();
        if (imageIndex < 0) throw new IllegalArgumentException("imageIndex=" + imageIndex);
        if (!mHasSource || !mIsImage || imageIndex != 0) return null;
        Bitmap img = decodeImage();
        setActualConfig(params, img);
        return img;
    }

    public Bitmap getPrimaryImage() { return getPrimaryImage(null); }

    public Bitmap getPrimaryImage(BitmapParams params) {
        checkUsable();
        if (!mHasSource || !mIsImage) return null;
        Bitmap img = decodeImage();
        setActualConfig(params, img);
        return img;
    }

    public Bitmap getThumbnailImageAtIndex(int imageIndex, BitmapParams params, int maxWidth, int maxHeight) {
        checkUsable();
        if (imageIndex < 0) throw new IllegalArgumentException("imageIndex=" + imageIndex);
        if (!mHasSource || !mIsImage || imageIndex != 0) return null;
        Bitmap img = decodeImage();
        setActualConfig(params, img);
        return scaleToFit(img, maxWidth, maxHeight);
    }

    // ------------------------------------------------------------------ lifecycle

    public void release() {
        if (mReleased) return;
        mReleased = true;
        closeSource();
    }

    @Override public void close() { release(); }

    @Override protected void finalize() { release(); }

    public static final class BitmapParams {
        private Bitmap.Config mPreferredConfig = Bitmap.Config.ARGB_8888;
        private Bitmap.Config mActualConfig;

        public BitmapParams() {}

        public void setPreferredConfig(Bitmap.Config config) { mPreferredConfig = config; }
        public Bitmap.Config getPreferredConfig() { return mPreferredConfig; }

        /** The config of the bitmap most recently produced with these params. */
        public Bitmap.Config getActualConfig() { return mActualConfig; }

        void setActualConfig(Bitmap.Config config) { mActualConfig = config; }
    }
}
