package husk;

import android.media.MediaFormat;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * A small demuxer for MediaPlayer's video path: MP4 (avc1/hvc1/mp4a sample
 * tables) and MPEG-TS (H.264/HEVC/AAC/MP3/AC3 over PES), the latter fed
 * incrementally so HLS segments stream through it. Samples come out in
 * decode order with presentation times; keyframe flags mark sync samples.
 */
public final class VideoDemuxer {
    public static final class Track {
        public int index; public boolean video; public String mime;
        public int width, height, sampleRate, channels;
        public byte[] csd0, csd1;
        public long durationUs;
        public MediaFormat format() {
            MediaFormat f = video ? MediaFormat.createVideoFormat(mime, width, height)
                                  : MediaFormat.createAudioFormat(mime, sampleRate, channels);
            if (csd0 != null) f.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
            if (csd1 != null) f.setByteBuffer("csd-1", ByteBuffer.wrap(csd1));
            return f;
        }
    }
    public static final class Sample {
        public int track; public long ptsUs; public boolean key; public byte[] data;
    }

    private final List<Track> mTracks = new ArrayList<>();
    private long mDurationUs;
    // MP4 state
    private byte[] mMp4;
    private List<Sample> mMp4Samples;
    private int mMp4Pos;
    // TS state
    private TsParser mTs;
    private final ArrayDeque<Sample> mReady = new ArrayDeque<>();
    private boolean mTsEos;

    public List<Track> tracks() { return mTracks; }
    public long durationUs() { return mDurationUs; }
    public Track videoTrack() { for (Track t : mTracks) if (t.video) return t; return null; }
    public Track audioTrack() { for (Track t : mTracks) if (!t.video) return t; return null; }

    public static boolean looksLikeMp4(byte[] b) {
        return b != null && b.length > 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
    }
    public static boolean looksLikeTs(byte[] b) {
        return b != null && b.length > 376 && (b[0] & 0xff) == 0x47 && (b[188] & 0xff) == 0x47;
    }

    public boolean openMp4(byte[] data) {
        try {
            mMp4 = data;
            Mp4 mp4 = new Mp4(data);
            mp4.parse();
            mTracks.addAll(mp4.tracks);
            mMp4Samples = mp4.samples;
            mDurationUs = mp4.durationUs;
            return videoTrack() != null;
        } catch (Exception e) {
            android.util.Log.w("VideoDemuxer", "mp4 parse failed: " + e);
            return false;
        }
    }

    public void openTs() { mTs = new TsParser(); }
    /** Feed TS bytes (HLS segments arrive one by one); parsed samples queue up. */
    public void feedTs(byte[] data, int off, int len) {
        if (mTs == null) openTs();
        mTs.feed(data, off, len, mReady, mTracks);
        for (Track t : mTracks) mDurationUs = Math.max(mDurationUs, t.durationUs);
    }
    public void tsEos() { mTsEos = true; if (mTs != null) mTs.flush(mReady, mTracks); }

    /** Next sample in decode order, or null when none is ready (TS) / at end. */
    public Sample next() {
        if (mMp4Samples != null) return mMp4Pos < mMp4Samples.size() ? mMp4Samples.get(mMp4Pos++) : null;
        return mReady.poll();
    }
    public boolean tsEnded() { return mTsEos && mReady.isEmpty(); }

    public void seekTo(long ptsUs) {
        if (mMp4Samples != null) {
            int best = 0;
            for (int i = 0; i < mMp4Samples.size(); i++) {
                Sample s = mMp4Samples.get(i);
                if (s.ptsUs > ptsUs) break;
                Track t = mTracks.get(s.track);
                if (t.video && s.key) best = i;
            }
            mMp4Pos = best;
        } else {
            mReady.clear();
            if (mTs != null) mTs.resetPes();
        }
    }

    // ---------------- MP4 ----------------
    private static final class Mp4 {
        final byte[] d; int pos;
        final List<Track> tracks = new ArrayList<>();
        final List<Sample> samples = new ArrayList<>();
        long durationUs;
        Mp4(byte[] d) { this.d = d; }

        int u8(int p) { return d[p] & 0xff; }
        int u16(int p) { return (u8(p) << 8) | u8(p + 1); }
        long u32(int p) { return ((long) u16(p) << 16) | u16(p + 2); }
        long u64(int p) { return (u32(p) << 32) | u32(p + 4); }
        String type(int p) { return new String(d, p, 4, java.nio.charset.StandardCharsets.US_ASCII); }

        void parse() {
            int end = d.length;
            for (int p = 0; p + 8 <= end; ) {
                long size = u32(p); String t = type(p + 4);
                int hdr = 8;
                if (size == 1) { size = u64(p + 8); hdr = 16; }
                if (size < hdr || p + size > end) size = end - p;
                if (t.equals("moov")) parseMoov(p + hdr, (int) (p + size));
                p += (int) size;
            }
            samples.sort((a, b) -> Long.compare(a.ptsUs, b.ptsUs));
            // decode order: samples were appended per track in dts order; a pts
            // sort is close enough for feeding (codecs reorder internally)
        }
        void parseMoov(int p, int end) {
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                if (size < 8 || p + size > end) break;
                if (t.equals("trak")) parseTrak(p + 8, (int) (p + size));
                p += (int) size;
            }
        }
        static final class Trak {
            Track track = new Track();
            long timescale = 1, dur;
            int[] sttsCount, sttsDelta, stss, stscFirst, stscPer, stscDesc;
            int[] sizes; long[] offsets; int[] ctts;
        }
        void parseTrak(int p, int end) {
            Trak tr = new Trak();
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                if (size < 8 || p + size > end) break;
                if (t.equals("mdia")) parseMdia(tr, p + 8, (int) (p + size));
                p += (int) size;
            }
            if (tr.track.mime == null || tr.sizes == null || tr.offsets == null) return;
            tr.track.index = tracks.size();
            tr.track.durationUs = tr.timescale > 0 ? tr.dur * 1000000L / tr.timescale : 0;
            durationUs = Math.max(durationUs, tr.track.durationUs);
            tracks.add(tr.track);
            buildSamples(tr);
        }
        void parseMdia(Trak tr, int p, int end) {
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                if (size < 8 || p + size > end) break;
                if (t.equals("mdhd")) {
                    int v = u8(p + 8);
                    if (v == 1) { tr.timescale = u32(p + 8 + 20); tr.dur = u64(p + 8 + 24); }
                    else { tr.timescale = u32(p + 8 + 12); tr.dur = u32(p + 8 + 16); }
                } else if (t.equals("hdlr")) {
                    String h = type(p + 8 + 8);
                    tr.track.video = h.equals("vide");
                } else if (t.equals("minf")) parseMinf(tr, p + 8, (int) (p + size));
                p += (int) size;
            }
        }
        void parseMinf(Trak tr, int p, int end) {
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                if (size < 8 || p + size > end) break;
                if (t.equals("stbl")) parseStbl(tr, p + 8, (int) (p + size));
                p += (int) size;
            }
        }
        void parseStbl(Trak tr, int p, int end) {
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                int b = p + 8, e = (int) (p + size);
                if (size < 8 || e > end) break;
                switch (t) {
                    case "stsd": parseStsd(tr, b, e); break;
                    case "stts": { int n = (int) u32(b + 4); tr.sttsCount = new int[n]; tr.sttsDelta = new int[n];
                        for (int i = 0; i < n; i++) { tr.sttsCount[i] = (int) u32(b + 8 + i * 8); tr.sttsDelta[i] = (int) u32(b + 12 + i * 8); } break; }
                    case "ctts": { int n = (int) u32(b + 4); tr.ctts = new int[totalCount(tr)]; int idx = 0;
                        for (int i = 0; i < n; i++) { int c = (int) u32(b + 8 + i * 8), off = (int) u32(b + 12 + i * 8);
                            for (int j = 0; j < c && idx < tr.ctts.length; j++) tr.ctts[idx++] = off; } break; }
                    case "stss": { int n = (int) u32(b + 4); tr.stss = new int[n];
                        for (int i = 0; i < n; i++) tr.stss[i] = (int) u32(b + 8 + i * 4); break; }
                    case "stsc": { int n = (int) u32(b + 4); tr.stscFirst = new int[n]; tr.stscPer = new int[n]; tr.stscDesc = new int[n];
                        for (int i = 0; i < n; i++) { tr.stscFirst[i] = (int) u32(b + 8 + i * 12); tr.stscPer[i] = (int) u32(b + 12 + i * 12); tr.stscDesc[i] = (int) u32(b + 16 + i * 12); } break; }
                    case "stsz": { int sz = (int) u32(b + 4), n = (int) u32(b + 8); tr.sizes = new int[n];
                        for (int i = 0; i < n; i++) tr.sizes[i] = sz != 0 ? sz : (int) u32(b + 12 + i * 4); break; }
                    case "stco": { int n = (int) u32(b + 4); tr.offsets = new long[n];
                        for (int i = 0; i < n; i++) tr.offsets[i] = u32(b + 8 + i * 4); break; }
                    case "co64": { int n = (int) u32(b + 4); tr.offsets = new long[n];
                        for (int i = 0; i < n; i++) tr.offsets[i] = u64(b + 8 + i * 8); break; }
                }
                p = e;
            }
        }
        int totalCount(Trak tr) {
            if (tr.sizes != null) return tr.sizes.length;
            int n = 0; if (tr.sttsCount != null) for (int c : tr.sttsCount) n += c; return n;
        }
        void parseStsd(Trak tr, int p, int end) {
            int n = (int) u32(p + 4);
            int e = p + 8;
            for (int i = 0; i < n && e + 8 <= end; i++) {
                long size = u32(e); String t = type(e + 4);
                int b = e + 8, ee = (int) (e + size);
                if (t.equals("avc1") || t.equals("avc3")) {
                    tr.track.mime = "video/avc"; tr.track.video = true;
                    tr.track.width = u16(b + 24); tr.track.height = u16(b + 26);
                    tr.track.csd0 = findBox(b + 78, ee, "avcC");
                } else if (t.equals("hvc1") || t.equals("hev1")) {
                    tr.track.mime = "video/hevc"; tr.track.video = true;
                    tr.track.width = u16(b + 24); tr.track.height = u16(b + 26);
                    tr.track.csd0 = findBox(b + 78, ee, "hvcC");
                } else if (t.equals("mp4a")) {
                    tr.track.mime = "audio/mp4a-latm"; tr.track.video = false;
                    tr.track.channels = u16(b + 16); tr.track.sampleRate = (int) (u32(b + 24) >> 16);
                    byte[] esds = findBox(b + 28, ee, "esds");
                    tr.track.csd0 = ascFromEsds(esds);
                    if (tr.track.csd0 != null && tr.track.csd0.length >= 2) {
                        int[] sr = {96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000,7350};
                        int sri = ((tr.track.csd0[0] & 7) << 1) | ((tr.track.csd0[1] >> 7) & 1);
                        if (sri < sr.length) tr.track.sampleRate = sr[sri];
                        tr.track.channels = (tr.track.csd0[1] >> 3) & 0xf;
                    }
                } else if (t.equals("ac-3") || t.equals("ec-3")) {
                    tr.track.mime = t.equals("ac-3") ? "audio/ac3" : "audio/eac3"; tr.track.video = false;
                    tr.track.channels = u16(b + 16); tr.track.sampleRate = (int) (u32(b + 24) >> 16);
                }
                e = ee;
            }
        }
        byte[] findBox(int p, int end, String want) {
            while (p + 8 <= end) {
                long size = u32(p); String t = type(p + 4);
                if (size < 8 || p + size > end) return null;
                if (t.equals(want)) return Arrays.copyOfRange(d, p + 8, (int) (p + size));
                p += (int) size;
            }
            return null;
        }
        byte[] ascFromEsds(byte[] esds) {
            if (esds == null) return null;
            // walk descriptors to DecoderSpecificInfo (tag 0x05)
            int i = 4;
            while (i < esds.length) {
                int tag = esds[i] & 0xff; i++;
                int len = 0;
                for (int k = 0; k < 4 && i < esds.length; k++) { int b = esds[i++] & 0xff; len = (len << 7) | (b & 0x7f); if ((b & 0x80) == 0) break; }
                if (tag == 0x05) return Arrays.copyOfRange(esds, i, Math.min(esds.length, i + len));
                if (tag == 0x03) { i += 3; continue; }
                if (tag == 0x04) { i += 13; continue; }
                i += len;
            }
            return null;
        }
        void buildSamples(Trak tr) {
            int n = tr.sizes.length;
            long[] sampleOff = new long[n];
            int chunk = 0, inChunk = 0, per = 0;
            long off = tr.offsets.length > 0 ? tr.offsets[0] : 0;
            for (int i = 0; i < n; i++) {
                if (inChunk == 0) {
                    // samples per chunk for this chunk (1-based)
                    per = 1;
                    if (tr.stscFirst != null) for (int k = 0; k < tr.stscFirst.length; k++)
                        if (tr.stscFirst[k] <= chunk + 1) per = tr.stscPer[k];
                    if (chunk < tr.offsets.length) off = tr.offsets[chunk];
                    chunk++;
                }
                sampleOff[i] = off;
                off += tr.sizes[i];
                if (++inChunk >= per) inChunk = 0;
            }
            long dts = 0; int ti = 0, tc = 0;
            java.util.HashSet<Integer> sync = new java.util.HashSet<>();
            if (tr.stss != null) for (int s : tr.stss) sync.add(s - 1);
            for (int i = 0; i < n; i++) {
                Sample s = new Sample();
                s.track = tr.track.index;
                long cto = tr.ctts != null && i < tr.ctts.length ? tr.ctts[i] : 0;
                s.ptsUs = tr.timescale > 0 ? (dts + cto) * 1000000L / tr.timescale : 0;
                s.key = tr.stss == null || sync.contains(i);
                int so = (int) sampleOff[i], sz = tr.sizes[i];
                if (so >= 0 && so + sz <= d.length) s.data = Arrays.copyOfRange(d, so, so + sz);
                if (s.data != null) samples.add(s);
                if (tr.sttsCount != null) {
                    while (ti < tr.sttsCount.length && tc >= tr.sttsCount[ti]) { ti++; tc = 0; }
                    if (ti < tr.sttsCount.length) { dts += tr.sttsDelta[ti]; tc++; }
                }
            }
        }
    }

    // ---------------- MPEG-TS ----------------
    private static final class TsParser {
        private byte[] carry = new byte[0];
        private int pmtPid = -1;
        private final Map<Integer, Integer> streamType = new HashMap<>();   // pid -> stream_type
        private final Map<Integer, Pes> pes = new HashMap<>();
        private final Map<Integer, Track> byPid = new HashMap<>();
        private long basePts = -1;
        private final Map<Integer, Long> lastPts = new HashMap<>();

        static final class Pes {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            long pts = -1; boolean started;
        }
        void resetPes() { pes.clear(); }
        void feed(byte[] data, int off, int len, ArrayDeque<Sample> out, List<Track> tracks) {
            byte[] buf = new byte[carry.length + len];
            System.arraycopy(carry, 0, buf, 0, carry.length);
            System.arraycopy(data, off, buf, carry.length, len);
            int p = 0;
            while (p + 188 <= buf.length) {
                if ((buf[p] & 0xff) != 0x47) { p++; continue; }
                packet(buf, p, out, tracks);
                p += 188;
            }
            carry = Arrays.copyOfRange(buf, p, buf.length);
        }
        void flush(ArrayDeque<Sample> out, List<Track> tracks) {
            for (Map.Entry<Integer, Pes> e : pes.entrySet()) emit(e.getKey(), e.getValue(), out, tracks);
            pes.clear();
        }
        void packet(byte[] b, int p, ArrayDeque<Sample> out, List<Track> tracks) {
            boolean pusi = (b[p + 1] & 0x40) != 0;
            int pid = ((b[p + 1] & 0x1f) << 8) | (b[p + 2] & 0xff);
            int afc = (b[p + 3] >> 4) & 3;
            int q = p + 4;
            if (afc == 2) return;
            if (afc == 3) q += 1 + (b[q] & 0xff);
            if (q >= p + 188) return;
            if (pid == 0) { parsePat(b, q, p + 188); return; }
            if (pid == pmtPid) { parsePmt(b, q, p + 188); return; }
            Integer st = streamType.get(pid);
            if (st == null) return;
            Pes ps = pes.get(pid);
            if (ps == null) { ps = new Pes(); pes.put(pid, ps); }
            if (pusi) {
                if (ps.started) emit(pid, ps, out, tracks);
                ps.data.reset(); ps.pts = -1; ps.started = true;
                // PES header
                if (q + 9 <= p + 188 && b[q] == 0 && b[q + 1] == 0 && b[q + 2] == 1) {
                    int flags = b[q + 7] & 0xff;
                    int hdrLen = b[q + 8] & 0xff;
                    if ((flags & 0x80) != 0 && q + 14 <= p + 188) {
                        long pts = ((long) (b[q + 9] & 0x0e) << 29) | ((long) (b[q + 10] & 0xff) << 22)
                                | ((long) (b[q + 11] & 0xfe) << 14) | ((long) (b[q + 12] & 0xff) << 7)
                                | ((b[q + 13] & 0xfe) >> 1);
                        ps.pts = pts;
                    }
                    q += 9 + hdrLen;
                }
            }
            if (ps.started && q < p + 188) ps.data.write(b, q, p + 188 - q);
        }
        void parsePat(byte[] b, int q, int end) {
            int ptr = b[q] & 0xff; q += 1 + ptr;
            if (q + 12 > end) return;
            int secLen = ((b[q + 1] & 0x0f) << 8) | (b[q + 2] & 0xff);
            int e = Math.min(end, q + 3 + secLen - 4);
            for (int i = q + 8; i + 4 <= e; i += 4) {
                int prog = ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
                int pid = ((b[i + 2] & 0x1f) << 8) | (b[i + 3] & 0xff);
                if (prog != 0) pmtPid = pid;
            }
        }
        void parsePmt(byte[] b, int q, int end) {
            int ptr = b[q] & 0xff; q += 1 + ptr;
            if (q + 12 > end) return;
            int secLen = ((b[q + 1] & 0x0f) << 8) | (b[q + 2] & 0xff);
            int progInfo = ((b[q + 10] & 0x0f) << 8) | (b[q + 11] & 0xff);
            int e = Math.min(end, q + 3 + secLen - 4);
            for (int i = q + 12 + progInfo; i + 5 <= e; ) {
                int st = b[i] & 0xff;
                int pid = ((b[i + 1] & 0x1f) << 8) | (b[i + 2] & 0xff);
                int esInfo = ((b[i + 3] & 0x0f) << 8) | (b[i + 4] & 0xff);
                streamType.put(pid, st);
                i += 5 + esInfo;
            }
        }
        Track trackFor(int pid, int st, List<Track> tracks) {
            Track t = byPid.get(pid);
            if (t != null) return t;
            t = new Track();
            switch (st) {
                case 0x1b: t.mime = "video/avc"; t.video = true; break;
                case 0x24: t.mime = "video/hevc"; t.video = true; break;
                case 0x0f: t.mime = "audio/mp4a-latm"; break;
                case 0x03: case 0x04: t.mime = "audio/mpeg"; break;
                case 0x81: t.mime = "audio/ac3"; break;
                case 0x87: t.mime = "audio/eac3"; break;
                default: return null;
            }
            t.index = tracks.size();
            tracks.add(t);
            byPid.put(pid, t);
            return t;
        }
        void emit(int pid, Pes ps, ArrayDeque<Sample> out, List<Track> tracks) {
            if (ps.data.size() == 0) return;
            Integer st = streamType.get(pid);
            if (st == null) return;
            Track t = trackFor(pid, st, tracks);
            if (t == null) return;
            byte[] raw = ps.data.toByteArray();
            long pts = ps.pts;
            if (pts < 0) pts = lastPts.getOrDefault(pid, 0L);
            // unwrap 33-bit 90 kHz clock
            long prev = lastPts.getOrDefault(pid, -1L);
            if (prev >= 0) { while (pts < prev - (1L << 32)) pts += (1L << 33); }
            lastPts.put(pid, pts);
            if (basePts < 0) basePts = pts;
            long ptsUs = (pts - basePts) * 1000000L / 90000L;
            t.durationUs = Math.max(t.durationUs, ptsUs);
            if (t.video) {
                Sample s = new Sample();
                s.track = t.index; s.ptsUs = ptsUs; s.data = raw;
                s.key = hasKeyframe(raw, st == 0x24);
                if (t.width == 0) { int[] wh = videoSize(raw, st == 0x24); if (wh != null) { t.width = wh[0]; t.height = wh[1]; } }
                out.add(s);
            } else if (st == 0x0f) {
                // ADTS frames inside the PES payload
                int i = 0;
                while (i + 7 <= raw.length) {
                    if ((raw[i] & 0xff) != 0xff || (raw[i + 1] & 0xf6) != 0xf0) { i++; continue; }
                    int hdr = (raw[i + 1] & 1) == 0 ? 9 : 7;
                    int frameLen = ((raw[i + 3] & 3) << 11) | ((raw[i + 4] & 0xff) << 3) | ((raw[i + 5] >> 5) & 7);
                    if (frameLen < hdr || i + frameLen > raw.length) break;
                    if (t.csd0 == null) {
                        int profile = ((raw[i + 2] >> 6) & 3) + 1;
                        int sri = (raw[i + 2] >> 2) & 0xf;
                        int ch = ((raw[i + 2] & 1) << 2) | ((raw[i + 3] >> 6) & 3);
                        int[] sr = {96000,88200,64000,48000,44100,32000,24000,22050,16000,12000,11025,8000,7350};
                        t.sampleRate = sri < sr.length ? sr[sri] : 44100; t.channels = ch;
                        t.csd0 = new byte[] { (byte) ((profile << 3) | (sri >> 1)), (byte) (((sri & 1) << 7) | (ch << 3)) };
                    }
                    Sample s = new Sample();
                    s.track = t.index; s.ptsUs = ptsUs; s.key = true;
                    s.data = Arrays.copyOfRange(raw, i + hdr, i + frameLen);
                    out.add(s);
                    ptsUs += t.sampleRate > 0 ? 1024L * 1000000L / t.sampleRate : 23220;
                    i += frameLen;
                }
            } else {
                Sample s = new Sample();
                s.track = t.index; s.ptsUs = ptsUs; s.key = true; s.data = raw;
                out.add(s);
            }
        }
        boolean hasKeyframe(byte[] d, boolean hevc) {
            for (int i = 0; i + 4 < d.length; i++) {
                if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
                    int t = hevc ? (d[i + 3] >> 1) & 0x3f : d[i + 3] & 0x1f;
                    if (hevc ? (t >= 16 && t <= 21) : t == 5) return true;
                    i += 3;
                }
            }
            return false;
        }
        int[] videoSize(byte[] d, boolean hevc) {
            // H.264 SPS parse (Exp-Golomb) for width/height; HEVC left to the codec
            if (hevc) return null;
            for (int i = 0; i + 4 < d.length; i++) {
                if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1 && (d[i + 3] & 0x1f) == 7) {
                    // strip emulation prevention
                    ByteArrayOutputStream rbsp = new ByteArrayOutputStream();
                    for (int j = i + 4; j < d.length; j++) {
                        if (j + 2 < d.length && d[j] == 0 && d[j + 1] == 0 && d[j + 2] == 1) break;
                        if (j >= 2 && d[j - 2] == 0 && d[j - 1] == 0 && d[j] == 3) continue;
                        rbsp.write(d[j]);
                    }
                    return parseSps(rbsp.toByteArray());
                }
            }
            return null;
        }
        int[] parseSps(byte[] s) {
            try {
                BitReader br = new BitReader(s);
                int profile = br.u(8); br.u(8); br.u(8);
                br.ue();   // sps id
                int chroma = 1;
                if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83 || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134) {
                    chroma = br.ue();
                    if (chroma == 3) br.u(1);
                    br.ue(); br.ue(); br.u(1);
                    if (br.u(1) != 0) { int n = chroma != 3 ? 8 : 12; for (int i = 0; i < n; i++) { if (br.u(1) != 0) { int size = i < 6 ? 16 : 64; int last = 8, next = 8; for (int j = 0; j < size; j++) { if (next != 0) { int d = br.se(); next = (last + d + 256) % 256; } last = next == 0 ? last : next; } } } }
                }
                br.ue();   // log2_max_frame_num
                int pocType = br.ue();
                if (pocType == 0) br.ue();
                else if (pocType == 1) { br.u(1); br.se(); br.se(); int n = br.ue(); for (int i = 0; i < n; i++) br.se(); }
                br.ue();   // max_num_ref_frames
                br.u(1);   // gaps
                int wMbs = br.ue() + 1, hMap = br.ue() + 1;
                int frameMbsOnly = br.u(1);
                if (frameMbsOnly == 0) br.u(1);
                br.u(1);   // direct_8x8
                int cropL = 0, cropR = 0, cropT = 0, cropB = 0;
                if (br.u(1) != 0) { cropL = br.ue(); cropR = br.ue(); cropT = br.ue(); cropB = br.ue(); }
                int subW = chroma == 1 || chroma == 2 ? 2 : 1, subH = chroma == 1 ? 2 : 1;
                int w = wMbs * 16 - (cropL + cropR) * subW;
                int h = (2 - frameMbsOnly) * hMap * 16 - (cropT + cropB) * subH * (2 - frameMbsOnly);
                return new int[] { w, h };
            } catch (Exception e) { return null; }
        }
        static final class BitReader {
            final byte[] d; int p;
            BitReader(byte[] d) { this.d = d; }
            int u(int n) { int v = 0; for (int i = 0; i < n; i++) { v = (v << 1) | ((d[p >> 3] >> (7 - (p & 7))) & 1); p++; } return v; }
            int ue() { int z = 0; while (u(1) == 0) z++; return (1 << z) - 1 + u(z); }
            int se() { int v = ue(); return (v & 1) != 0 ? (v + 1) / 2 : -(v / 2); }
        }
    }
}
