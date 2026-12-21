/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Demuxing for Java apps' android.media.MediaExtractor (husk.MediaExtractorNative's natives),
 * over AVFoundation's AVAssetReader in passthrough: compressed samples come out exactly as
 * the container stores them (AVCC/HVCC length-prefixed video, raw AAC/MP3 packets), which is
 * what MediaCodec is fed on Android. Track formats are translated to Android's conventions:
 * csd-0/csd-1 carry parameter sets with start codes (AVC), the concatenated VPS/SPS/PPS
 * (HEVC), the AudioSpecificConfig (AAC) or the av1C record (AV1) -- parsed out of the
 * sample-description atoms (avcC/hvcC/esds) the format description carries.
 *
 * Samples are interleaved across the selected tracks by presentation time, each track's own
 * decode order preserved. Seeking rebuilds the reader at the new position (AVAssetReader
 * cannot seek); leading non-sync video samples after a seek are dropped so the first video
 * sample a decoder sees is a sync sample. MPEG-TS and HLS are not AVFoundation-readable
 * here: the Java side routes those to its own demuxer and never opens them through this file.
 */
#import <AVFoundation/AVFoundation.h>
#import <CoreMedia/CoreMedia.h>
#import <CoreVideo/CoreVideo.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-gap.h"

void tl_log_line(const char *fmt, ...);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
static jvalue I(int32_t v) { jvalue r; r.j = (uint32_t)v; return r; }
static jvalue J(int64_t v) { jvalue r; r.j = v; return r; }
static jvalue Z(bool v) { jvalue r; r.j = v; return r; }
static jvalue L(void *p) { jvalue r; r.j = 0; r.l = p; return r; }

#define FLAG_SYNC 1
#define FLAG_ENCRYPTED 2

@interface HuskSample : NSObject
@property (nonatomic, strong) NSData *data;
@property (nonatomic) int track;
@property (nonatomic) int64_t ptsUs;
@property (nonatomic) int flags;
@end
@implementation HuskSample
@end

@interface HuskTrackInfo : NSObject
@property (nonatomic, strong) AVAssetTrack *track;
@property (nonatomic, strong) NSString *mime;
@property (nonatomic) BOOL video;
@property (nonatomic) int width, height, rate, channels, bitrate, rotation, pcmEncoding, maxInputSize;
@property (nonatomic) float fps;
@property (nonatomic) int64_t durationUs;
@property (nonatomic, strong) NSData *csd0, *csd1, *csd2;
@property (nonatomic, strong) NSString *lang;
@property (nonatomic) BOOL selected;
@property (nonatomic, strong) NSMutableArray<HuskSample *> *pending;
@property (nonatomic) BOOL eos;
@property (nonatomic) BOOL dropUntilSync;
@end
@implementation HuskTrackInfo
@end

@interface HuskExtractor : NSObject
@property (nonatomic, strong) AVURLAsset *asset;
@property (nonatomic, strong) NSMutableArray<HuskTrackInfo *> *tracks;
@property (nonatomic, strong) AVAssetReader *reader;
@property (nonatomic, strong) NSMutableDictionary<NSNumber *, AVAssetReaderTrackOutput *> *outputs;
@property (nonatomic) int64_t durationUs;
@property (nonatomic) int64_t positionUs;
@property (nonatomic) BOOL readerFailed;
@property (nonatomic) BOOL metadataLoaded;
@property (nonatomic, strong) NSArray<AVMetadataItem *> *metadataItems;
@end
@implementation HuskExtractor
@end

static HuskExtractor *EX(jvalue v) { return (__bridge HuskExtractor *)(void *)(uintptr_t)v.j; }

/* ------------------------------------------------------------------ csd parsing */

static NSData *with_start_code(const uint8_t *d, size_t n)
{
    NSMutableData *o = [NSMutableData dataWithCapacity:n + 4];
    const uint8_t sc[4] = { 0, 0, 0, 1 };
    [o appendBytes:sc length:4];
    [o appendBytes:d length:n];
    return o;
}

/* avcC: SPS/PPS lists -> csd-0 = start-code SPS, csd-1 = start-code PPS (Android's form) */
static void parse_avcc(NSData *rec, NSData **csd0, NSData **csd1)
{
    const uint8_t *d = rec.bytes; size_t n = rec.length;
    if (n < 7) return;
    size_t p = 5;
    int nsps = d[p++] & 0x1F;
    for (int i = 0; i < nsps && p + 2 <= n; i++) {
        size_t len = (d[p] << 8) | d[p + 1]; p += 2;
        if (p + len > n) return;
        if (i == 0) *csd0 = with_start_code(d + p, len);
        p += len;
    }
    if (p >= n) return;
    int npps = d[p++];
    for (int i = 0; i < npps && p + 2 <= n; i++) {
        size_t len = (d[p] << 8) | d[p + 1]; p += 2;
        if (p + len > n) return;
        if (i == 0) *csd1 = with_start_code(d + p, len);
        p += len;
    }
}

/* hvcC: VPS(32)/SPS(33)/PPS(34) arrays -> csd-0 = all three, start-code prefixed (Android's form) */
static void parse_hvcc(NSData *rec, NSData **csd0)
{
    const uint8_t *d = rec.bytes; size_t n = rec.length;
    if (n < 23) return;
    size_t p = 22;
    int narrays = d[p++];
    NSMutableData *out = [NSMutableData data];
    for (int i = 0; i < narrays && p + 3 <= n; i++) {
        int type = d[p] & 0x3F; p++;
        int nnalus = (d[p] << 8) | d[p + 1]; p += 2;
        for (int j = 0; j < nnalus && p + 2 <= n; j++) {
            size_t len = (d[p] << 8) | d[p + 1]; p += 2;
            if (p + len > n) return;
            if (j == 0 && (type == 32 || type == 33 || type == 34)) [out appendData:with_start_code(d + p, len)];
            p += len;
        }
    }
    if (out.length) *csd0 = out;
}

/* esds descriptor walk: find DecoderSpecificInfo (tag 0x05) and the object type (tag 0x04, first byte) */
static size_t esds_desc_len(const uint8_t *d, size_t n, size_t *hdr)
{
    size_t len = 0, i = 0;
    while (i < n && i < 4) {
        uint8_t b = d[i++];
        len = (len << 7) | (b & 0x7F);
        if (!(b & 0x80)) break;
    }
    *hdr = i;
    return len;
}
static bool esds_find(const uint8_t *d, size_t n, uint8_t want, const uint8_t **out, size_t *outn, int depth)
{
    if (depth > 6) return false;
    size_t p = 0;
    while (p + 2 <= n) {
        uint8_t tag = d[p++];
        size_t hdr = 0, len = esds_desc_len(d + p, n - p, &hdr);
        p += hdr;
        if (p + len > n) len = n - p;
        if (tag == want) { *out = d + p; *outn = len; return true; }
        if (tag == 0x03 || tag == 0x04) {
            size_t skip = tag == 0x03 ? 3 : 13;
            if (len > skip && esds_find(d + p + skip, len - skip, want, out, outn, depth + 1)) return true;
        }
        p += len;
    }
    return false;
}
static void parse_esds(NSData *rec, NSData **dsi, int *objectType)
{
    const uint8_t *d = rec.bytes; size_t n = rec.length;
    if (n > 4 && d[0] == 0 && d[1] == 0 && d[2] == 0 && d[3] == 0) { d += 4; n -= 4; }  /* version/flags */
    const uint8_t *o = NULL; size_t on = 0;
    if (esds_find(d, n, 0x04, &o, &on, 0) && on >= 1 && objectType) *objectType = o[0];
    if (esds_find(d, n, 0x05, &o, &on, 0) && on) *dsi = [NSData dataWithBytes:o length:on];
}

/* AudioSpecificConfig synthesized for ADTS-style AAC with no esds: AAC LC at the ASBD rate */
static NSData *asc_for_rate(int rate, int channels)
{
    static const int rates[] = { 96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350 };
    int ri = 4;
    for (int i = 0; i < 13; i++) if (rates[i] == rate) { ri = i; break; }
    int ch = channels < 1 ? 2 : (channels > 7 ? 7 : channels);
    uint8_t b[2] = { (uint8_t)((2 << 3) | (ri >> 1)), (uint8_t)(((ri & 1) << 7) | (ch << 3)) };
    return [NSData dataWithBytes:b length:2];
}

static NSDictionary *atoms_of(CMFormatDescriptionRef fmt)
{
    CFDictionaryRef ext = CMFormatDescriptionGetExtensions(fmt);
    if (!ext) return nil;
    CFDictionaryRef atoms = CFDictionaryGetValue(ext, kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms);
    if (!atoms) return nil;
    return (__bridge NSDictionary *)atoms;
}
static NSData *atom_data(NSDictionary *atoms, NSString *key)
{
    id v = atoms[key];
    return [v isKindOfClass:[NSData class]] ? v : nil;
}

/* ------------------------------------------------------------------ track info */

static NSString *mime_for(FourCharCode sub, BOOL video, int objectType)
{
    if (video) {
        switch (sub) {
        case 'avc1': case 'avc3': return @"video/avc";
        case 'hvc1': case 'hev1': case 'dvh1': case 'dvhe': return @"video/hevc";
        case 'mp4v': return @"video/mp4v-es";
        case 'av01': return @"video/av01";
        case 'vp09': return @"video/x-vnd.on2.vp9";
        case 'h263': return @"video/3gpp";
        case 'jpeg': case 'mjpa': case 'mjpb': return @"video/mjpeg";
        default: return nil;
        }
    }
    switch (sub) {
    case 'mp4a':
        if (objectType == 0x69 || objectType == 0x6B) return @"audio/mpeg";
        if (objectType == 0xA5) return @"audio/ac3";
        if (objectType == 0xA6) return @"audio/eac3";
        return @"audio/mp4a-latm";
    case 'aac ': case 'aacp': return @"audio/mp4a-latm";
    case '.mp3': case 'mp3 ': return @"audio/mpeg";
    case 'ac-3': case 'sac3': return @"audio/ac3";
    case 'ec-3': return @"audio/eac3";
    case 'Opus': case 'opus': return @"audio/opus";
    case 'fLaC': case 'flac': return @"audio/flac";
    case 'alac': return @"audio/alac";
    case 'samr': return @"audio/amr";
    case 'sawb': return @"audio/amr-wb";
    case 'lpcm': case 'sowt': case 'twos': case 'in24': case 'in32': case 'fl32': case 'fl64': case 'raw ': return @"audio/raw";
    case 'ulaw': return @"audio/g711-alaw";
    case 'alaw': return @"audio/g711-alaw";
    default: return nil;
    }
}

static HuskTrackInfo *describe_track(AVAssetTrack *t, int64_t assetDurUs)
{
    BOOL video = [t.mediaType isEqualToString:AVMediaTypeVideo];
    BOOL audio = [t.mediaType isEqualToString:AVMediaTypeAudio];
    if (!video && !audio) return nil;
    if (!t.formatDescriptions.count) return nil;
    CMFormatDescriptionRef fmt = (__bridge CMFormatDescriptionRef)t.formatDescriptions.firstObject;
    FourCharCode sub = CMFormatDescriptionGetMediaSubType(fmt);
    NSDictionary *atoms = atoms_of(fmt);
    int objectType = 0;
    NSData *dsi = nil;
    NSData *esds = atoms ? atom_data(atoms, @"esds") : nil;
    if (esds) parse_esds(esds, &dsi, &objectType);
    NSString *mime = mime_for(sub, video, objectType);
    if (!mime) return nil;
    HuskTrackInfo *ti = [HuskTrackInfo new];
    ti.track = t; ti.mime = mime; ti.video = video;
    ti.durationUs = assetDurUs;
    ti.pending = [NSMutableArray array];
    ti.bitrate = (int)t.estimatedDataRate;
    ti.lang = t.languageCode ?: @"und";
    CMTimeRange tr = t.timeRange;
    if (CMTIME_IS_VALID(tr.duration) && !CMTIME_IS_INDEFINITE(tr.duration))
        ti.durationUs = (int64_t)(CMTimeGetSeconds(tr.duration) * 1e6);
    if (video) {
        CGSize sz = t.naturalSize;
        ti.width = (int)sz.width; ti.height = (int)sz.height;
        CGAffineTransform xf = t.preferredTransform;
        double deg = atan2(xf.b, xf.a) * 180.0 / M_PI;
        int rot = (int)lround(deg);
        if (rot < 0) rot += 360;
        ti.rotation = rot;
        ti.fps = t.nominalFrameRate;
        NSData *avcc = atoms ? atom_data(atoms, @"avcC") : nil;
        NSData *hvcc = atoms ? atom_data(atoms, @"hvcC") : nil;
        NSData *av1c = atoms ? atom_data(atoms, @"av1C") : nil;
        NSData *csd0 = nil, *csd1 = nil;
        if (avcc) parse_avcc(avcc, &csd0, &csd1);
        else if (hvcc) parse_hvcc(hvcc, &csd0);
        else if (av1c) csd0 = av1c;
        else if (dsi) csd0 = dsi;               /* mp4v VOL header */
        ti.csd0 = csd0; ti.csd1 = csd1;
        ti.maxInputSize = ti.width * ti.height * 3 / 2 + (1 << 20);
    } else {
        const AudioStreamBasicDescription *asbd = CMAudioFormatDescriptionGetStreamBasicDescription(fmt);
        if (asbd) {
            ti.rate = (int)asbd->mSampleRate;
            ti.channels = (int)asbd->mChannelsPerFrame;
            if ([mime isEqualToString:@"audio/raw"]) {
                if (asbd->mFormatFlags & kAudioFormatFlagIsFloat) ti.pcmEncoding = 4;       /* ENCODING_PCM_FLOAT */
                else if (asbd->mBitsPerChannel == 8) ti.pcmEncoding = 3;                     /* ENCODING_PCM_8BIT */
                else if (asbd->mBitsPerChannel == 32) ti.pcmEncoding = 22;                   /* ENCODING_PCM_32BIT */
                else ti.pcmEncoding = 2;                                                     /* ENCODING_PCM_16BIT */
            }
        }
        if (ti.rate <= 0) ti.rate = 44100;
        if (ti.channels <= 0) ti.channels = 2;
        if ([mime isEqualToString:@"audio/mp4a-latm"]) {
            if (dsi) ti.csd0 = dsi;
            else {
                size_t cookieSize = 0;
                const void *cookie = CMAudioFormatDescriptionGetMagicCookie(fmt, &cookieSize);
                if (cookie && cookieSize) {
                    NSData *cd = [NSData dataWithBytes:cookie length:cookieSize];
                    NSData *cdsi = nil; int cot = 0;
                    parse_esds(cd, &cdsi, &cot);
                    ti.csd0 = cdsi ?: asc_for_rate(ti.rate, ti.channels);
                } else ti.csd0 = asc_for_rate(ti.rate, ti.channels);
            }
        } else if ([mime isEqualToString:@"audio/flac"]) {
            size_t cookieSize = 0;
            const void *cookie = CMAudioFormatDescriptionGetMagicCookie(fmt, &cookieSize);
            if (cookie && cookieSize) ti.csd0 = [NSData dataWithBytes:cookie length:cookieSize];
        } else if ([mime isEqualToString:@"audio/opus"]) {
            NSData *dops = atoms ? atom_data(atoms, @"dOps") : nil;
            if (dops && dops.length >= 11) {
                const uint8_t *d = dops.bytes;
                NSMutableData *head = [NSMutableData dataWithBytes:"OpusHead" length:8];
                uint8_t ver = 1, ch = d[1];
                uint16_t preskip = (d[2] << 8) | d[3];
                uint32_t rate = ((uint32_t)d[4] << 24) | ((uint32_t)d[5] << 16) | ((uint32_t)d[6] << 8) | d[7];
                int16_t gain = (int16_t)((d[8] << 8) | d[9]);
                uint8_t tail[11] = { ver, ch, (uint8_t)preskip, (uint8_t)(preskip >> 8),
                                     (uint8_t)rate, (uint8_t)(rate >> 8), (uint8_t)(rate >> 16), (uint8_t)(rate >> 24),
                                     (uint8_t)gain, (uint8_t)(gain >> 8), d[10] };
                [head appendBytes:tail length:11];
                ti.csd0 = head;
            }
        }
        ti.maxInputSize = 1 << 16;
    }
    return ti;
}

/* ------------------------------------------------------------------ reader */

static bool build_reader(HuskExtractor *ex, int64_t startUs)
{
    [ex.reader cancelReading];
    ex.reader = nil; ex.outputs = nil; ex.readerFailed = NO;
    NSError *err = nil;
    AVAssetReader *reader = [[AVAssetReader alloc] initWithAsset:ex.asset error:&err];
    if (!reader) { ex.readerFailed = YES; return false; }
    CMTime start = CMTimeMake(startUs, 1000000);
    CMTime dur = ex.asset.duration;
    if (CMTIME_IS_VALID(dur) && !CMTIME_IS_INDEFINITE(dur) && CMTimeCompare(start, dur) < 0)
        reader.timeRange = CMTimeRangeMake(start, CMTimeSubtract(dur, start));
    else if (startUs > 0)
        reader.timeRange = CMTimeRangeMake(start, kCMTimePositiveInfinity);
    ex.outputs = [NSMutableDictionary dictionary];
    for (NSUInteger i = 0; i < ex.tracks.count; i++) {
        HuskTrackInfo *ti = ex.tracks[i];
        [ti.pending removeAllObjects];
        ti.eos = NO;
        ti.dropUntilSync = ti.video && startUs > 0;
        if (!ti.selected) continue;
        NSDictionary *settings = nil;
        if (!ti.video && [ti.mime isEqualToString:@"audio/raw"]) {
            settings = @{ AVFormatIDKey: @(kAudioFormatLinearPCM),
                          AVLinearPCMBitDepthKey: @16,
                          AVLinearPCMIsFloatKey: @NO,
                          AVLinearPCMIsBigEndianKey: @NO,
                          AVLinearPCMIsNonInterleavedKey: @NO };
        }
        AVAssetReaderTrackOutput *out = [[AVAssetReaderTrackOutput alloc] initWithTrack:ti.track outputSettings:settings];
        out.alwaysCopiesSampleData = YES;
        if ([reader canAddOutput:out]) {
            [reader addOutput:out];
            ex.outputs[@(i)] = out;
        } else ti.eos = YES;
    }
    if (![reader startReading]) { ex.readerFailed = YES; return false; }
    ex.reader = reader;
    ex.positionUs = startUs;
    return true;
}

/* Pull one sample buffer from a track's output into its pending queue (splitting audio packets). */
static void pull_track(HuskExtractor *ex, NSUInteger idx)
{
    HuskTrackInfo *ti = ex.tracks[idx];
    AVAssetReaderTrackOutput *out = ex.outputs[@(idx)];
    if (!out) { ti.eos = YES; return; }
    CMSampleBufferRef sb = [out copyNextSampleBuffer];
    if (!sb) {
        if (ex.reader.status != AVAssetReaderStatusReading) ti.eos = YES;
        return;
    }
    CMTime pts = CMSampleBufferGetPresentationTimeStamp(sb);
    int64_t ptsUs = CMTIME_IS_VALID(pts) ? (int64_t)(CMTimeGetSeconds(pts) * 1e6) : ex.positionUs;
    int flags = 0;
    CFArrayRef atts = CMSampleBufferGetSampleAttachmentsArray(sb, false);
    bool notSync = false;
    if (atts && CFArrayGetCount(atts)) {
        CFDictionaryRef d = CFArrayGetValueAtIndex(atts, 0);
        CFBooleanRef ns = CFDictionaryGetValue(d, kCMSampleAttachmentKey_NotSync);
        if (ns && CFBooleanGetValue(ns)) notSync = true;
    }
    if (ti.video) { if (!notSync) flags |= FLAG_SYNC; }
    else flags |= FLAG_SYNC;
    CMBlockBufferRef bb = CMSampleBufferGetDataBuffer(sb);
    if (bb) {
        size_t total = CMBlockBufferGetDataLength(bb);
        if (total) {
            NSMutableData *all = [NSMutableData dataWithLength:total];
            CMBlockBufferCopyDataBytes(bb, 0, total, all.mutableBytes);
            CMItemCount nsamples = CMSampleBufferGetNumSamples(sb);
            if (!ti.video && nsamples > 1) {
                size_t sizes[64];
                CMItemCount want = nsamples < 64 ? nsamples : 64;
                if (CMSampleBufferGetSampleSizeArray(sb, want, sizes, NULL) == noErr) {
                    size_t off = 0;
                    int64_t perUs = ti.rate > 0 && [ti.mime isEqualToString:@"audio/raw"]
                        ? (int64_t)(1000000.0 * (sizes[0] / (2 * (ti.channels > 0 ? ti.channels : 2))) / ti.rate) : 0;
                    for (CMItemCount s = 0; s < want && off + sizes[s] <= total; s++) {
                        HuskSample *sm = [HuskSample new];
                        sm.data = [all subdataWithRange:NSMakeRange(off, sizes[s])];
                        sm.track = (int)idx; sm.ptsUs = ptsUs + s * perUs; sm.flags = flags;
                        [ti.pending addObject:sm];
                        off += sizes[s];
                    }
                    if (off < total && want == nsamples) { /* sizes disagreed: fall through to whole */ }
                    else { CFRelease(sb); return; }
                }
            }
            HuskSample *sm = [HuskSample new];
            sm.data = all; sm.track = (int)idx; sm.ptsUs = ptsUs; sm.flags = flags;
            [ti.pending addObject:sm];
        }
    }
    CFRelease(sb);
}

static HuskSample *next_sample(HuskExtractor *ex)
{
    if (!ex.reader && !build_reader(ex, ex.positionUs)) return nil;
    for (;;) {
        HuskSample *best = nil;
        BOOL anyAlive = NO;
        for (NSUInteger i = 0; i < ex.tracks.count; i++) {
            HuskTrackInfo *ti = ex.tracks[i];
            if (!ti.selected) continue;
            while (!ti.pending.count && !ti.eos) pull_track(ex, i);
            if (ti.pending.count) {
                HuskSample *head = ti.pending.firstObject;
                if (ti.dropUntilSync && !(head.flags & FLAG_SYNC)) { [ti.pending removeObjectAtIndex:0]; continue; }
                ti.dropUntilSync = NO;
                anyAlive = YES;
                if (!best || head.ptsUs < best.ptsUs) best = head;
            } else if (!ti.eos) anyAlive = YES;
        }
        if (best) {
            HuskTrackInfo *ti = ex.tracks[best.track];
            [ti.pending removeObjectAtIndex:0];
            ex.positionUs = best.ptsUs;
            return best;
        }
        if (!anyAlive) return nil;
        if (ex.reader.status == AVAssetReaderStatusFailed || ex.reader.status == AVAssetReaderStatusCompleted) return nil;
    }
}

/* ------------------------------------------------------------------ natives */

static jobj *byte_array(NSData *d)
{
    if (!d) return NULL;
    jobj *arr = tl_jni_new_prim_array('B', (uint32_t)d.length);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, d.bytes, d.length);
    return arr;
}

NAT(X_open)
{
    (void)self;
    const char *s = tl_jni_string(a[0].l);
    if (!s) { *ret = J(0); return true; }
    NSString *str = tl_nsstring(s);
    NSURL *url = nil;
    if ([str hasPrefix:@"http://"] || [str hasPrefix:@"https://"]) url = [NSURL URLWithString:str];
    else url = [NSURL fileURLWithPath:str];
    if (!url) { *ret = J(0); return true; }
    HuskExtractor *ex = [HuskExtractor new];
    NSMutableDictionary *opts = [NSMutableDictionary dictionaryWithObject:@YES forKey:AVURLAssetPreferPreciseDurationAndTimingKey];
    const char *hp = a[1].l ? tl_jni_string(a[1].l) : NULL;
    if (hp && hp[0]) {
        NSMutableDictionary *headers = [NSMutableDictionary dictionary];
        for (NSString *line in [tl_nsstring(hp) componentsSeparatedByString:@"\n"]) {
            NSRange r = [line rangeOfString:@": "];
            if (r.location != NSNotFound) headers[[line substringToIndex:r.location]] = [line substringFromIndex:r.location + 2];
        }
        if (headers.count) opts[@"AVURLAssetHTTPHeaderFieldsKey"] = headers;
    }
    ex.asset = [AVURLAsset URLAssetWithURL:url options:opts];
    dispatch_semaphore_t sem = dispatch_semaphore_create(0);
    [ex.asset loadValuesAsynchronouslyForKeys:@[ @"tracks", @"duration", @"playable" ] completionHandler:^{
        dispatch_semaphore_signal(sem);
    }];
    if (dispatch_semaphore_wait(sem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)20 * NSEC_PER_SEC)) != 0) {
        tl_log_line("extractor: asset load timed out for %s", s);
        *ret = J(0); return true;
    }
    NSError *err = nil;
    if ([ex.asset statusOfValueForKey:@"tracks" error:&err] != AVKeyValueStatusLoaded || !ex.asset.tracks.count) {
        tl_log_line("extractor: no tracks in %s (%s)", s, err ? err.localizedDescription.UTF8String : "?");
        *ret = J(0); return true;
    }
    CMTime dur = ex.asset.duration;
    ex.durationUs = (CMTIME_IS_VALID(dur) && !CMTIME_IS_INDEFINITE(dur)) ? (int64_t)(CMTimeGetSeconds(dur) * 1e6) : -1;
    ex.tracks = [NSMutableArray array];
    for (AVAssetTrack *t in ex.asset.tracks) {
        HuskTrackInfo *ti = describe_track(t, ex.durationUs);
        if (ti) [ex.tracks addObject:ti];
    }
    if (!ex.tracks.count) {
        tl_log_line("extractor: no usable tracks in %s", s);
        *ret = J(0); return true;
    }
    tl_log_line("extractor: opened %s: %lu tracks, %lld us", s, (unsigned long)ex.tracks.count, (long long)ex.durationUs);
    *ret = J((int64_t)(uintptr_t)(__bridge_retained void *)ex);
    return true;
}

NAT(X_openFd)
{
    (void)self;
    int fd = a[0].i;
    int64_t off = a[1].j;
    if (fd < 0 || off != 0) { *ret = J(0); return true; }
    char path[MAXPATHLEN];
    if (fcntl(fd, F_GETPATH, path) != 0 || !path[0]) { *ret = J(0); return true; }
    jvalue na[2]; na[0] = L(tl_jni_new_string(path)); na[1] = L(NULL);
    return X_open(self, na, ret);
}

NAT(X_trackCount)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    *ret = I(ex ? (int)ex.tracks.count : 0);
    return true;
}

/* trackInfo(h, i, long[] nums, Object[] objs):
 * nums = { video, width, height, rate, channels, bitrate, rotation, pcmEncoding, maxInputSize, durationUs, fpsBits }
 * objs = { mime, lang, csd0, csd1, csd2 } */
NAT(X_trackInfo)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    int i = a[1].i;
    if (!ex || i < 0 || i >= (int)ex.tracks.count) { *ret = Z(false); return true; }
    HuskTrackInfo *ti = ex.tracks[i];
    int64_t *nums = a[2].l ? (int64_t *)((jobj *)a[2].l)->arr.data : NULL;
    jobj *objs = a[3].l;
    if (nums) {
        nums[0] = ti.video ? 1 : 0; nums[1] = ti.width; nums[2] = ti.height;
        nums[3] = ti.rate; nums[4] = ti.channels; nums[5] = ti.bitrate;
        nums[6] = ti.rotation; nums[7] = ti.pcmEncoding; nums[8] = ti.maxInputSize;
        nums[9] = ti.durationUs;
        float f = ti.fps; int32_t fb; memcpy(&fb, &f, 4); nums[10] = fb;
    }
    if (objs && objs->oarr.len >= 5) {
        objs->oarr.v[0] = tl_jni_new_string(ti.mime.UTF8String);
        objs->oarr.v[1] = tl_jni_new_string(ti.lang.UTF8String);
        objs->oarr.v[2] = byte_array(ti.csd0);
        objs->oarr.v[3] = byte_array(ti.csd1);
        objs->oarr.v[4] = byte_array(ti.csd2);
    }
    *ret = Z(true);
    return true;
}

NAT(X_select)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    int i = a[1].i;
    if (!ex || i < 0 || i >= (int)ex.tracks.count) { *ret = Z(false); return true; }
    ex.tracks[i].selected = a[2].z;
    if (ex.reader) build_reader(ex, ex.positionUs);   /* selection changed mid-stream: rebuild at the position */
    *ret = Z(true);
    return true;
}

/* nextSample(h, long[] meta) -> byte[]; meta = { track, ptsUs, flags, size } */
NAT(X_nextSample)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    if (!ex) { *ret = L(NULL); return true; }
    HuskSample *sm = next_sample(ex);
    if (!sm) { *ret = L(NULL); return true; }
    int64_t *meta = a[1].l ? (int64_t *)((jobj *)a[1].l)->arr.data : NULL;
    if (meta) { meta[0] = sm.track; meta[1] = sm.ptsUs; meta[2] = sm.flags; meta[3] = (int64_t)sm.data.length; }
    *ret = L(byte_array(sm.data));
    return true;
}

NAT(X_seekTo)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    if (!ex) { *ret = Z(false); return true; }
    int64_t t = a[1].j;
    if (t < 0) t = 0;
    *ret = Z(build_reader(ex, t));
    return true;
}

NAT(X_duration)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    *ret = J(ex ? ex.durationUs : -1);
    return true;
}

NAT(X_release)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    if (ex) {
        [ex.reader cancelReading];
        (void)(__bridge_transfer HuskExtractor *)(void *)(uintptr_t)a[0].j;
    }
    return true;
}

/* ------------------------------------------------------------------ retriever support
 *
 * MediaMetadataRetriever rides the same asset handle: metadata strings come
 * from the asset's AVMetadataItems (common, iTunes, ID3 and QuickTime
 * spaces), artwork from the cover-art item, and frames from
 * AVAssetImageGenerator with the track transform applied so they come out
 * upright, as Android's retriever returns them.
 */

static void ensure_metadata(HuskExtractor *ex)
{
    if (ex.metadataLoaded) return;
    ex.metadataLoaded = YES;
    dispatch_semaphore_t sem = dispatch_semaphore_create(0);
    [ex.asset loadValuesAsynchronouslyForKeys:@[ @"metadata", @"commonMetadata", @"availableMetadataFormats", @"hasProtectedContent" ]
                            completionHandler:^{ dispatch_semaphore_signal(sem); }];
    dispatch_semaphore_wait(sem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)10 * NSEC_PER_SEC));
    NSMutableArray<AVMetadataItem *> *items = [NSMutableArray array];
    if (ex.asset.commonMetadata) [items addObjectsFromArray:ex.asset.commonMetadata];
    for (NSString *fmt in ex.asset.availableMetadataFormats) {
        NSArray *arr = [ex.asset metadataForFormat:fmt];
        if (arr) [items addObjectsFromArray:arr];
    }
    ex.metadataItems = items;
    if (items.count) {
        dispatch_group_t group = dispatch_group_create();
        for (AVMetadataItem *item in items) {
            dispatch_group_enter(group);
            [item loadValuesAsynchronouslyForKeys:@[ @"value" ]
                                completionHandler:^{ dispatch_group_leave(group); }];
        }
        dispatch_group_wait(group, dispatch_time(DISPATCH_TIME_NOW, (int64_t)5 * NSEC_PER_SEC));
    }
}

static AVMetadataItem *find_item(NSArray<AVMetadataItem *> *items, NSArray<NSString *> *identifiers)
{
    for (NSString *ident in identifiers) {
        NSArray *found = [AVMetadataItem metadataItemsFromArray:items filteredByIdentifier:ident];
        if (found.count) return found.firstObject;
    }
    return nil;
}

static NSString *string_value(AVMetadataItem *item)
{
    if (!item) return nil;
    NSString *s = item.stringValue;
    if (s.length) return s;
    id v = item.value;
    if ([v isKindOfClass:[NSString class]] && [(NSString *)v length]) return v;
    return nil;
}

static NSArray<NSString *> *identifiers_for_key(NSString *key)
{
    if ([key isEqualToString:@"title"])
        return @[ AVMetadataIdentifierCommonTitle, AVMetadataIdentifieriTunesMetadataSongName,
                  AVMetadataIdentifierID3MetadataTitleDescription, AVMetadataIdentifierQuickTimeMetadataTitle ];
    if ([key isEqualToString:@"artist"])
        return @[ AVMetadataIdentifierCommonArtist, AVMetadataIdentifieriTunesMetadataArtist,
                  AVMetadataIdentifierID3MetadataLeadPerformer, AVMetadataIdentifierQuickTimeMetadataArtist ];
    if ([key isEqualToString:@"album"])
        return @[ AVMetadataIdentifierCommonAlbumName, AVMetadataIdentifieriTunesMetadataAlbum,
                  AVMetadataIdentifierID3MetadataAlbumTitle, AVMetadataIdentifierQuickTimeMetadataAlbum ];
    if ([key isEqualToString:@"albumArtist"])
        return @[ AVMetadataIdentifieriTunesMetadataAlbumArtist, AVMetadataIdentifierID3MetadataBand ];
    if ([key isEqualToString:@"composer"])
        return @[ AVMetadataIdentifieriTunesMetadataComposer, AVMetadataIdentifierID3MetadataComposer,
                  AVMetadataIdentifierQuickTimeMetadataComposer ];
    if ([key isEqualToString:@"author"])
        return @[ AVMetadataIdentifierCommonCreator ];
    if ([key isEqualToString:@"writer"])
        return @[ AVMetadataIdentifierID3MetadataWriter, AVMetadataIdentifierCommonCreator ];
    if ([key isEqualToString:@"genre"])
        return @[ AVMetadataIdentifieriTunesMetadataUserGenre, AVMetadataIdentifierID3MetadataContentType ];
    if ([key isEqualToString:@"year"])
        return @[ AVMetadataIdentifierID3MetadataYear ];
    if ([key isEqualToString:@"location"])
        return @[ AVMetadataIdentifierQuickTimeMetadataLocationISO6709 ];
    return nil;
}

static NSString *date_metadata(HuskExtractor *ex)
{
    AVMetadataItem *item = find_item(ex.metadataItems,
        @[ AVMetadataIdentifierCommonCreationDate, AVMetadataIdentifieriTunesMetadataReleaseDate,
           AVMetadataIdentifierID3MetadataRecordingTime, AVMetadataIdentifierID3MetadataYear,
           AVMetadataIdentifierQuickTimeMetadataCreationDate ]);
    if (!item) return nil;
    NSDate *date = item.dateValue;
    if (date) {
        NSDateFormatter *df = [[NSDateFormatter alloc] init];
        df.locale = [NSLocale localeWithLocaleIdentifier:@"en_US_POSIX"];
        df.timeZone = [NSTimeZone timeZoneWithAbbreviation:@"UTC"];
        df.dateFormat = @"yyyy-MM-dd'T'HH:mm:ss.SSS'Z'";
        return [df stringFromDate:date];
    }
    return string_value(item);
}

static NSString *track_number_metadata(HuskExtractor *ex, NSString *key)
{
    BOOL isTrack = [key isEqualToString:@"track"];
    AVMetadataItem *item = find_item(ex.metadataItems, isTrack
        ? @[ AVMetadataIdentifieriTunesMetadataTrackNumber, AVMetadataIdentifierID3MetadataTrackNumber ]
        : @[ AVMetadataIdentifieriTunesMetadataDiscNumber, AVMetadataIdentifierID3MetadataPartOfASet ]);
    if (!item) return nil;
    id v = item.value;
    if ([v isKindOfClass:[NSData class]]) {
        NSData *d = v;
        if (d.length >= 4) {
            const uint8_t *b = d.bytes;
            int n = (b[2] << 8) | b[3];
            int total = d.length >= 6 ? ((b[4] << 8) | b[5]) : 0;
            if (n > 0)
                return total > 0 ? [NSString stringWithFormat:@"%d/%d", n, total]
                                 : [NSString stringWithFormat:@"%d", n];
        }
        return nil;
    }
    return string_value(item);
}

static NSString *color_metadata(HuskExtractor *ex, NSString *key)
{
    HuskTrackInfo *vt = nil;
    for (HuskTrackInfo *ti in ex.tracks) if (ti.video) { vt = ti; break; }
    if (!vt || !vt.track.formatDescriptions.count) return nil;
    CMFormatDescriptionRef fmt = (__bridge CMFormatDescriptionRef)vt.track.formatDescriptions.firstObject;
    CFDictionaryRef ext = CMFormatDescriptionGetExtensions(fmt);
    if (!ext) return nil;
    if ([key isEqualToString:@"colorStandard"]) {
        CFStringRef p = CFDictionaryGetValue(ext, kCMFormatDescriptionExtension_ColorPrimaries);
        if (!p) return nil;
        if (CFEqual(p, kCVImageBufferColorPrimaries_ITU_R_709_2)) return @"1";   /* COLOR_STANDARD_BT709 */
        if (CFEqual(p, kCVImageBufferColorPrimaries_EBU_3213)) return @"2";      /* COLOR_STANDARD_BT601_PAL */
        if (CFEqual(p, kCVImageBufferColorPrimaries_SMPTE_C)) return @"4";       /* COLOR_STANDARD_BT601_NTSC */
        if (CFEqual(p, kCVImageBufferColorPrimaries_ITU_R_2020)) return @"6";    /* COLOR_STANDARD_BT2020 */
        return nil;
    }
    if ([key isEqualToString:@"colorTransfer"]) {
        CFStringRef t = CFDictionaryGetValue(ext, kCMFormatDescriptionExtension_TransferFunction);
        if (!t) return nil;
        if (CFEqual(t, kCVImageBufferTransferFunction_ITU_R_709_2)) return @"2";       /* COLOR_TRANSFER_SMPTE_170M */
        if (CFEqual(t, kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ)) return @"7";  /* COLOR_TRANSFER_ST2084 */
        if (CFEqual(t, kCVImageBufferTransferFunction_ITU_R_2100_HLG)) return @"6";    /* COLOR_TRANSFER_HLG */
        if (CFEqual(t, kCVImageBufferTransferFunction_SMPTE_240M_1995)) return @"4";   /* COLOR_TRANSFER_SMPTE_240 */
        if (CFEqual(t, kCVImageBufferTransferFunction_Linear)) return @"0";            /* COLOR_TRANSFER_LINEAR */
        if (CFEqual(t, kCVImageBufferTransferFunction_sRGB)) return @"1";              /* COLOR_TRANSFER_SRGB */
        return nil;
    }
    CFBooleanRef full = CFDictionaryGetValue(ext, kCMFormatDescriptionExtension_FullRangeVideo);
    if (!full) return nil;
    return CFBooleanGetValue(full) ? @"1" : @"2";   /* COLOR_RANGE_FULL / COLOR_RANGE_LIMITED */
}

/* metadata(h, key) -> String: one metadata value by the Java side's key name, null when absent */
NAT(X_metadata)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    const char *k = a[1].l ? tl_jni_string(a[1].l) : NULL;
    if (!ex || !k) { *ret = L(NULL); return true; }
    ensure_metadata(ex);
    NSString *key = tl_nsstring(k);
    NSString *result = nil;
    if ([key isEqualToString:@"isDrm"]) {
        result = ex.asset.hasProtectedContent ? @"yes" : nil;
    } else if ([key isEqualToString:@"colorStandard"] || [key isEqualToString:@"colorTransfer"]
               || [key isEqualToString:@"colorRange"]) {
        result = color_metadata(ex, key);
    } else if ([key isEqualToString:@"track"] || [key isEqualToString:@"disc"]) {
        result = track_number_metadata(ex, key);
    } else if ([key isEqualToString:@"date"]) {
        result = date_metadata(ex);
    } else if ([key isEqualToString:@"compilation"]) {
        AVMetadataItem *item = find_item(ex.metadataItems, @[ AVMetadataIdentifieriTunesMetadataCompilation ]);
        if (item) {
            id v = item.value;
            BOOL comp = NO;
            if ([v isKindOfClass:[NSNumber class]]) comp = [v boolValue];
            else if ([v isKindOfClass:[NSData class]] && [(NSData *)v length])
                comp = ((const uint8_t *)[v bytes])[0] != 0;
            result = comp ? @"1" : nil;
        }
    } else {
        NSArray *idents = identifiers_for_key(key);
        if (idents) result = string_value(find_item(ex.metadataItems, idents));
    }
    *ret = L(result ? tl_jni_new_string(result.UTF8String) : NULL);
    return true;
}

/* artwork(h) -> byte[]: the embedded cover art's image bytes, null when there is none */
NAT(X_artwork)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    if (!ex) { *ret = L(NULL); return true; }
    ensure_metadata(ex);
    AVMetadataItem *item = find_item(ex.metadataItems,
        @[ AVMetadataIdentifierCommonArtwork, AVMetadataIdentifieriTunesMetadataCoverArt,
           AVMetadataIdentifierID3MetadataAttachedPicture ]);
    NSData *data = nil;
    if (item) {
        data = item.dataValue;
        if (!data) {
            id v = item.value;
            if ([v isKindOfClass:[NSData class]]) data = v;
            else if ([v isKindOfClass:[NSDictionary class]]) {
                id inner = [(NSDictionary *)v objectForKey:@"data"];
                if ([inner isKindOfClass:[NSData class]]) data = inner;
            }
        }
    }
    *ret = L(byte_array(data));
    return true;
}

/* frameAtTime(h, timeUs, option, maxW, maxH, dims) -> int[] ARGB pixels, dims = {width, height} */
NAT(X_frameAtTime)
{
    (void)self;
    HuskExtractor *ex = EX(a[0]);
    if (!ex) { *ret = L(NULL); return true; }
    int64_t timeUs = a[1].j;
    int option = a[2].i;
    int maxW = a[3].i, maxH = a[4].i;
    HuskTrackInfo *vt = nil;
    for (HuskTrackInfo *ti in ex.tracks) if (ti.video) { vt = ti; break; }
    if (!vt) { *ret = L(NULL); return true; }
    AVAssetImageGenerator *gen = [AVAssetImageGenerator assetImageGeneratorWithAsset:ex.asset];
    gen.appliesPreferredTrackTransform = YES;
    switch (option) {
    case 0: /* OPTION_PREVIOUS_SYNC */
        gen.requestedTimeToleranceBefore = kCMTimePositiveInfinity;
        gen.requestedTimeToleranceAfter = kCMTimeZero;
        break;
    case 1: /* OPTION_NEXT_SYNC */
        gen.requestedTimeToleranceBefore = kCMTimeZero;
        gen.requestedTimeToleranceAfter = kCMTimePositiveInfinity;
        break;
    case 3: /* OPTION_CLOSEST */
        gen.requestedTimeToleranceBefore = kCMTimeZero;
        gen.requestedTimeToleranceAfter = kCMTimeZero;
        break;
    default: /* OPTION_CLOSEST_SYNC */
        gen.requestedTimeToleranceBefore = kCMTimePositiveInfinity;
        gen.requestedTimeToleranceAfter = kCMTimePositiveInfinity;
        break;
    }
    if (maxW > 0 && maxH > 0) gen.maximumSize = CGSizeMake(maxW, maxH);
    NSError *err = nil;
    CGImageRef img = [gen copyCGImageAtTime:CMTimeMake(timeUs, 1000000) actualTime:NULL error:&err];
    if (!img) { *ret = L(NULL); return true; }
    size_t w = CGImageGetWidth(img), h = CGImageGetHeight(img);
    if (!w || !h) { CGImageRelease(img); *ret = L(NULL); return true; }
    size_t bytesPerRow = w * 4;
    uint8_t *buf = malloc(bytesPerRow * h);
    CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
    CGContextRef ctx = CGBitmapContextCreate(buf, w, h, 8, bytesPerRow, cs,
                                             kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big);
    CGColorSpaceRelease(cs);
    if (!ctx) { free(buf); CGImageRelease(img); *ret = L(NULL); return true; }
    CGContextDrawImage(ctx, CGRectMake(0, 0, w, h), img);
    CGContextRelease(ctx);
    CGImageRelease(img);
    jobj *arr = tl_jni_new_prim_array('I', (uint32_t)(w * h));
    arr->refs = 1u << 30;
    int32_t *px = (int32_t *)arr->arr.data;
    for (size_t i = 0; i < w * h; i++) {
        const uint8_t *p = buf + i * 4;
        px[i] = (int32_t)(((uint32_t)p[3] << 24) | ((uint32_t)p[0] << 16) | ((uint32_t)p[1] << 8) | p[2]);
    }
    free(buf);
    int32_t *dims = a[5].l ? (int32_t *)((jobj *)a[5].l)->arr.data : NULL;
    if (dims) { dims[0] = (int32_t)w; dims[1] = (int32_t)h; }
    *ret = L(arr);
    return true;
}

static const struct { const char *name, *sig; dvm_native_fn fn; } k_extractor[] = {
    { "open", "(Ljava/lang/String;Ljava/lang/String;)J", X_open },
    { "openFd", "(IJJ)J", X_openFd },
    { "trackCount", "(J)I", X_trackCount },
    { "trackInfo", "(JI[J[Ljava/lang/Object;)Z", X_trackInfo },
    { "select", "(JIZ)Z", X_select },
    { "nextSample", "(J[J)[B", X_nextSample },
    { "seekTo", "(JJI)Z", X_seekTo },
    { "duration", "(J)J", X_duration },
    { "release", "(J)V", X_release },
    { "metadata", "(JLjava/lang/String;)Ljava/lang/String;", X_metadata },
    { "artwork", "(J)[B", X_artwork },
    { "frameAtTime", "(JJIII[I)[I", X_frameAtTime },
    { NULL, NULL, NULL },
};

dvm_native_fn tl_extractor_native(const char *name, const char *sig);
dvm_native_fn tl_extractor_native(const char *name, const char *sig)
{
    for (int i = 0; k_extractor[i].name; i++) if (!strcmp(k_extractor[i].name, name) && !strcmp(k_extractor[i].sig, sig)) return k_extractor[i].fn;
    return NULL;
}
