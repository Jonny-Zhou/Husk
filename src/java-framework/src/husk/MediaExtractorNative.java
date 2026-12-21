package husk;

/** Demuxing behind android.media.MediaExtractor (husk-tl-dvm-extractor.m): AVAssetReader passthrough. */
public final class MediaExtractorNative {
    private MediaExtractorNative() {}
    /** urlOrPath: http(s) URL or a filesystem path. headers: "Name: value" lines, or null. */
    public static native long open(String urlOrPath, String headers);
    /** Regular-file fd at offset 0 (F_GETPATH); 0 when the fd has no path -- the caller copies the bytes instead. */
    public static native long openFd(int fd, long offset, long length);
    public static native int trackCount(long h);
    /** nums = { video, width, height, rate, channels, bitrate, rotation, pcmEncoding, maxInputSize, durationUs, fpsBits }
     *  objs = { mime, lang, csd0, csd1, csd2 } */
    public static native boolean trackInfo(long h, int index, long[] nums, Object[] objs);
    public static native boolean select(long h, int index, boolean on);
    /** Next sample's bytes, null at end of stream; meta = { track, ptsUs, flags, size }. */
    public static native byte[] nextSample(long h, long[] meta);
    public static native boolean seekTo(long h, long timeUs, int mode);
    public static native long duration(long h);
    public static native void release(long h);

    /* ---- MediaMetadataRetriever support (same handle, same asset) ---- */

    /** One metadata string by key ("title", "artist", "album", "albumArtist", "composer",
     *  "author", "genre", "date", "track", "disc", "compilation", "location", "isDrm",
     *  "colorStandard", "colorTransfer", "colorRange"), or null when the asset has none. */
    public static native String metadata(long h, String key);
    /** The embedded artwork's image bytes, or null. */
    public static native byte[] artwork(long h);
    /** A decoded video frame as ARGB pixels (row-major, upright); dims = {width, height}.
     *  option is MediaMetadataRetriever's OPTION_*; maxW/maxH bound the size (0 = full).
     *  Null when the asset has no video frame at that time. */
    public static native int[] frameAtTime(long h, long timeUs, int option, int maxW, int maxH, int[] dims);
}
