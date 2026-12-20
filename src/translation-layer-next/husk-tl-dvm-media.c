/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Decoders for Java apps' android.media.MediaCodec (husk.MediaCodecNative's natives): H.264, HEVC, AV1 (where the hardware
 * decodes it) and MPEG-4 through VideoToolbox; AAC, MP3, Opus, FLAC and AC-3/E-AC-3 through AudioToolbox -- the same
 * frameworks on iOS and macOS. VP9 and Vorbis have no decoder here and are never advertised: an app asking for one gets a
 * plain refusal and can pick another rendition instead of a black picture.
 *
 * Video: MediaCodec takes Annex-B access units (start codes, parameter sets in band or as csd-0/csd-1); VideoToolbox takes
 * length-prefixed NAL units under a format description built from the parameter sets. Each queued access unit is converted and
 * decoded synchronously. VideoToolbox hands frames back in presentation order; they still pass a small buffer sorted by
 * presentation time whose holdback is the stream's own reorder depth (parsed from the SPS), so the first frame after start
 * or seek is not held behind a fixed sixteen-frame queue. A frame queued as decode-only (seek pre-roll) keeps that flag on
 * its output so the player never renders it. The Java side draws a frame into a Bitmap (renderFrame) and the Bitmap into
 * the app's Surface, waiting for the release timestamp the player asked for.
 *
 * Audio: one compressed packet per queued buffer (as MediaCodec is fed), decoded to interleaved 16-bit PCM. Output
 * timestamps follow a sample-count clock anchored on the stream's own timestamps, so a jittery container clock does not
 * walk the audio away from the video; decoder priming samples are trimmed.
 */
#define _DARWIN_C_SOURCE
#include <Accelerate/Accelerate.h>
#include <AudioToolbox/AudioToolbox.h>
#include <CoreMedia/CoreMedia.h>
#include <CoreVideo/CoreVideo.h>
#include <VideoToolbox/VideoToolbox.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-gap.h"

void tl_log_line(const char *fmt, ...);
typedef struct { uint32_t width, height, stride; int32_t format; uint32_t flags; } tl_abitmap_info;
int tl_AndroidBitmap_getInfo(void *env, void *bitmap, tl_abitmap_info *info);
int tl_AndroidBitmap_lockPixels(void *env, void *bitmap, void **addr);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
static jvalue I(int32_t v) { jvalue r; r.j = (uint32_t)v; return r; }
static jvalue J(int64_t v) { jvalue r; r.j = v; return r; }
static jvalue Z(bool v) { jvalue r; r.j = v; return r; }
static jvalue L(void *p) { jvalue r; r.j = 0; r.l = p; return r; }

enum { K_AVC = 1, K_HEVC, K_AV1, K_MPEG4, K_AAC, K_MP3, K_OPUS, K_FLAC, K_AC3, K_EAC3 };
enum { FLAG_EOS = 4, FLAG_CODEC_CONFIG = 2, FLAG_DECODE_ONLY = 32 };
/* frames held to put decode order into display order: the holdback is the
 * stream's own reorder depth (an H.264 SPS says it; HEVC gets a deep count
 * plus a time-span release), never a fixed sixteen -- a fixed deep holdback
 * is pure start/seek latency, and a frame released before its reorder
 * window closes is dropped by the player as late */
#define REORDER_MAX 16
#define REORDER_SPAN_US 750000

typedef struct frame { CVPixelBufferRef pb; int64_t pts; int flags; struct frame *next; } frame;
typedef struct pcm { uint8_t *data; int len; int64_t pts; struct pcm *next; } pcm;
typedef struct { uint8_t *d; size_t n; } blob;

typedef struct codec {
    int kind;
    pthread_mutex_t lock;
    bool trace;
    /* video */
    blob vps, sps, pps;
    blob av1c, esds;                                /* AV1 config record / MPEG-4 esds, as built */
    bool params_changed;
    CMVideoFormatDescriptionRef fmt;
    VTDecompressionSessionRef vt;
    frame *sorted; int nsorted;                     /* decoded, by presentation time */
    frame *ready, **ready_tail;                     /* in display order, for the Java side */
    int width, height;
    int reorder;                                    /* holdback depth for this stream */
    int nal_len;                                    /* length-prefix size from avcC/hvcC */
    long decoded, failed;
    /* presentation statistics, for the media: summary line */
    long submitted, presented, rebuilds, rebuilds_since_frame;
    long gaps, jitter;                              /* pts jumps / uneven frame intervals */
    int64_t last_pts, win_pts; long win_frames; double frame_dur_ema;
    int64_t newest_pts;
    /* decode-only marks by pts, matched as frames come out */
    int64_t donly_pts[64]; int donly_head, donly_count;
    /* audio */
    AudioConverterRef conv;
    AudioStreamBasicDescription in, out;
    const uint8_t *packet; UInt32 packet_len; AudioStreamPacketDescription desc;
    pcm *pcms, **pcm_tail;
    int rate, channels;
    long prime_left;                                /* decoder priming frames still to trim */
    int64_t next_pts; bool have_clock;              /* sample-count clock */
    long drift_corr; int64_t max_drift;
} codec;

static bool trace_on(void) { static int t = -1; if (t < 0) t = getenv("TL_MEDIA_TRACE") != NULL; return t; }

/* ---- video ---- */

static void blob_set(blob *b, const uint8_t *d, size_t n, bool *changed)
{
    if (b->n == n && b->d && !memcmp(b->d, d, n)) return;
    free(b->d); b->d = malloc(n); memcpy(b->d, d, n); b->n = n;
    *changed = true;
}

static void ready_push(codec *c, frame *f) { f->next = NULL; *c->ready_tail = f; c->ready_tail = &f->next; }
/* the earliest sorted frame moves to the ready queue */
static void release_sorted(codec *c, int keep)
{
    while (c->nsorted > keep) {
        frame *f = c->sorted; c->sorted = f->next; c->nsorted--;
        ready_push(c, f);
    }
    /* a stream whose reorder runs deep in frames but short in time (or the
     * reverse) still releases: no frame waits past the span */
    while (c->nsorted > 0 && c->newest_pts - c->sorted->pts > REORDER_SPAN_US) {
        frame *f = c->sorted; c->sorted = f->next; c->nsorted--;
        ready_push(c, f);
    }
}

static const char *kind_name(int k)
{
    switch (k) {
    case K_AVC: return "H.264"; case K_HEVC: return "HEVC"; case K_AV1: return "AV1"; case K_MPEG4: return "MPEG-4";
    case K_AAC: return "AAC"; case K_MP3: return "MP3"; case K_OPUS: return "Opus"; case K_FLAC: return "FLAC";
    case K_AC3: return "AC-3"; case K_EAC3: return "E-AC-3"; default: return "?";
    }
}
static bool is_video_kind(int k) { return k == K_AVC || k == K_HEVC || k == K_AV1 || k == K_MPEG4; }

/* ---- H.264 SPS: the stream's own reorder depth ---- */
typedef struct { const uint8_t *d; size_t n, bit; } bits;
static uint32_t bit_get(bits *b, int n)
{
    uint32_t v = 0;
    for (int i = 0; i < n; i++) {
        size_t byte = b->bit / 8;
        v = (v << 1) | (byte < b->n ? (b->d[byte] >> (7 - b->bit % 8)) & 1 : 0);
        b->bit++;
    }
    return v;
}
static uint32_t bit_ue(bits *b)
{
    int z = 0;
    while (z < 31 && !bit_get(b, 1)) z++;
    return z ? ((1u << z) - 1 + bit_get(b, z)) : 0;
}
static void bit_se(bits *b) { bit_ue(b); }
static void skip_scaling_list(bits *b, int size)
{
    int last = 8, next = 8;
    for (int i = 0; i < size; i++) {
        if (next) { int d = (int)bit_ue(b); d = (d & 1) ? (d + 1) / 2 : -(d / 2); next = (last + d + 256) % 256; }
        last = next ? next : last;
    }
}
/* max_num_reorder_frames from the SPS's VUI bitstream restriction; -1 when
 * the SPS does not say (the caller falls back to a safe depth) */
static int avc_reorder_depth(const uint8_t *sps, size_t n)
{
    uint8_t rbsp[512]; size_t rn = 0;
    for (size_t i = 1; i < n && rn < sizeof(rbsp); i++) {           /* skip the NAL header, strip emulation prevention */
        if (i + 2 < n && sps[i] == 0 && sps[i + 1] == 0 && sps[i + 2] == 3) { rbsp[rn++] = 0; rbsp[rn++] = 0; i += 2; continue; }
        rbsp[rn++] = sps[i];
    }
    bits b = { rbsp, rn, 0 };
    uint32_t profile = bit_get(&b, 8);
    bit_get(&b, 8); bit_get(&b, 8);                                 /* constraint flags, level */
    bit_ue(&b);                                                     /* sps id */
    uint32_t chroma = 1;
    if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83 || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134 || profile == 135) {
        chroma = bit_ue(&b);
        if (chroma == 3) bit_get(&b, 1);
        bit_ue(&b); bit_ue(&b); bit_get(&b, 1);
        if (bit_get(&b, 1)) {                                       /* seq scaling matrix present */
            int count = chroma != 3 ? 8 : 12;
            for (int i = 0; i < count; i++) if (bit_get(&b, 1)) skip_scaling_list(&b, i < 6 ? 16 : 64);
        }
    }
    bit_ue(&b);                                                     /* log2 max frame num */
    uint32_t poc_type = bit_ue(&b);
    if (poc_type == 0) bit_ue(&b);
    else if (poc_type == 1) { bit_get(&b, 1); bit_se(&b); bit_se(&b); uint32_t cyc = bit_ue(&b); for (uint32_t i = 0; i < cyc && i < 255; i++) bit_se(&b); }
    uint32_t max_ref = bit_ue(&b);                                  /* max num ref frames */
    bit_get(&b, 1);                                                 /* gaps allowed */
    bit_ue(&b); bit_ue(&b);                                         /* width/height in macroblocks */
    if (!bit_get(&b, 1)) bit_get(&b, 1);                            /* frame_mbs_only, else mb_adaptive */
    bit_get(&b, 1);                                                 /* direct 8x8 */
    if (bit_get(&b, 1)) { bit_ue(&b); bit_ue(&b); bit_ue(&b); bit_ue(&b); }   /* frame crop */
    if (!bit_get(&b, 1)) return -1;                                 /* no VUI */
    if (bit_get(&b, 1)) {                                           /* aspect ratio */
        if (bit_get(&b, 8) == 255) { bit_get(&b, 16); bit_get(&b, 16); }
    }
    if (bit_get(&b, 1)) bit_get(&b, 1);                             /* overscan */
    if (bit_get(&b, 1)) {                                           /* video signal type */
        bit_get(&b, 3); bit_get(&b, 1);
        if (bit_get(&b, 1)) { bit_get(&b, 8); bit_get(&b, 8); bit_get(&b, 8); }
    }
    if (bit_get(&b, 1)) { bit_ue(&b); bit_ue(&b); }                 /* chroma loc */
    if (bit_get(&b, 1)) { bit_get(&b, 32); bit_get(&b, 32); bit_get(&b, 1); }  /* timing info */
    uint32_t nal_hrd = bit_get(&b, 1), vcl_hrd = bit_get(&b, 1);
    for (int h = 0; h < 2; h++) {
        if (!(h ? vcl_hrd : nal_hrd)) continue;
        uint32_t cpb = bit_ue(&b) + 1;
        bit_get(&b, 4); bit_get(&b, 4);
        for (uint32_t i = 0; i < cpb && i < 32; i++) { bit_ue(&b); bit_ue(&b); bit_get(&b, 1); }
        bit_get(&b, 5); bit_get(&b, 5); bit_get(&b, 5); bit_get(&b, 5);
    }
    if (nal_hrd || vcl_hrd) bit_get(&b, 1);                         /* low delay hrd */
    bit_get(&b, 1);                                                 /* pic struct present */
    if (!bit_get(&b, 1)) return -1;                                 /* no bitstream restriction */
    bit_get(&b, 1);                                                 /* motion vectors over pic boundaries */
    bit_ue(&b); bit_ue(&b); bit_ue(&b);                             /* max bytes/mb denom, max bits/mb, log2 max mv length horiz */
    bit_ue(&b);                                                     /* log2 max mv length vertical */
    uint32_t reorder = bit_ue(&b);                                  /* max_num_reorder_frames */
    (void)max_ref;
    return reorder > REORDER_MAX ? REORDER_MAX : (int)reorder;
}

static void vt_out(void *ref, void *src, OSStatus st, VTDecodeInfoFlags fl, CVImageBufferRef img, CMTime pts, CMTime dur)
{
    (void)src; (void)fl; (void)dur;
    codec *c = ref;
    if (st != noErr || !img) { c->failed++; if (c->trace || c->failed < 4) tl_log_line("media: frame not decoded (%d)", (int)st); return; }
    frame *f = calloc(1, sizeof(*f));
    f->pb = CVPixelBufferRetain(img);
    f->pts = CMTIME_IS_VALID(pts) ? CMTimeConvertScale(pts, 1000000, kCMTimeRoundingMethod_Default).value : 0;
    pthread_mutex_lock(&c->lock);
    /* a decode-only submission keeps its flag on the frame it produced */
    for (int i = 0; i < c->donly_count; i++) {
        int idx = (c->donly_head + i) % 64;
        if (c->donly_pts[idx] == f->pts) {
            f->flags |= FLAG_DECODE_ONLY;
            for (int j = i; j + 1 < c->donly_count; j++) c->donly_pts[(c->donly_head + j) % 64] = c->donly_pts[(c->donly_head + j + 1) % 64];
            c->donly_count--;
            break;
        }
    }
    frame **p = &c->sorted;
    while (*p && (*p)->pts <= f->pts) p = &(*p)->next;
    f->next = *p; *p = f; c->nsorted++;
    if (f->pts > c->newest_pts) c->newest_pts = f->pts;
    release_sorted(c, c->reorder);
    c->decoded++; c->rebuilds_since_frame = 0;
    /* stream cadence: a pts jump past two frame durations is a missing
     * frame in the stream; uneven intervals are what the eye sees as judder */
    if (c->decoded > 1 && f->pts > c->last_pts) {
        double d = (double)(f->pts - c->last_pts);
        if (c->frame_dur_ema > 0) {
            if (d > 2.5 * c->frame_dur_ema) c->gaps++;
            else if (d < 0.6 * c->frame_dur_ema || d > 1.5 * c->frame_dur_ema) c->jitter++;
            c->frame_dur_ema = c->frame_dur_ema * 0.9 + d * 0.1;
        } else c->frame_dur_ema = d;
    }
    c->last_pts = f->pts;
    if (c->decoded == 1) { c->win_pts = f->pts; tl_log_line("media: first frame %dx%d pts %lld reorder %d", c->width, c->height, (long long)f->pts, c->reorder); }
    else if (c->decoded % 300 == 0) {
        double fps = f->pts > c->win_pts ? 300.0 * 1000000.0 / (double)(f->pts - c->win_pts) : 0;
        tl_log_line("media: %s %dx%d fps=%.2f decoded=%ld presented=%ld gaps=%ld jitter=%ld failed=%ld rebuilds=%ld reorder=%d",
            kind_name(c->kind), c->width, c->height, fps, c->decoded, c->presented, c->gaps, c->jitter, c->failed, c->rebuilds, c->reorder);
        c->win_pts = f->pts;
    }
    pthread_mutex_unlock(&c->lock);
}

static void session_drop(codec *c)
{
    if (c->vt) { VTDecompressionSessionWaitForAsynchronousFrames(c->vt); VTDecompressionSessionInvalidate(c->vt); CFRelease(c->vt); c->vt = NULL; }
}

/* a format description carrying one sample-description atom (av1C, esds) */
static CMVideoFormatDescriptionRef fmt_with_atom(CMVideoCodecType type, int w, int h, const char *atom, const uint8_t *d, size_t n)
{
    CFStringRef key = CFStringCreateWithCString(NULL, atom, kCFStringEncodingASCII);
    CFDataRef data = CFDataCreate(NULL, d, (CFIndex)n);
    const void *ak[] = { key }, *av[] = { data };
    CFDictionaryRef atoms = CFDictionaryCreate(NULL, ak, av, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    const void *ek[] = { kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms }, *ev[] = { atoms };
    CFDictionaryRef ext = CFDictionaryCreate(NULL, ek, ev, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CMVideoFormatDescriptionRef fmt = NULL;
    OSStatus st = CMVideoFormatDescriptionCreate(NULL, type, w, h, ext, &fmt);
    CFRelease(ext); CFRelease(atoms); CFRelease(data); CFRelease(key);
    if (st != noErr) { tl_log_line("media: format description refused (%d)", (int)st); return NULL; }
    return fmt;
}

static bool session_make(codec *c)
{
    /* build the new format and session first; only swap them in when both
     * exist, so a refused parameter set never leaves the codec with a NULL
     * format under a live session (the next sample buffer would be built
     * against nothing) */
    CMVideoFormatDescriptionRef newfmt = NULL;
    OSStatus st = noErr;
    if (c->kind == K_AVC) {
        if (!c->sps.n || !c->pps.n) return false;
        const uint8_t *ps[2] = { c->sps.d, c->pps.d }; size_t sz[2] = { c->sps.n, c->pps.n };
        st = CMVideoFormatDescriptionCreateFromH264ParameterSets(NULL, 2, ps, sz, 4, &newfmt);
        int depth = avc_reorder_depth(c->sps.d, c->sps.n);
        c->reorder = depth >= 0 ? depth : 4;
    } else if (c->kind == K_HEVC) {
        if (!c->vps.n || !c->sps.n || !c->pps.n) return false;
        const uint8_t *ps[3] = { c->vps.d, c->sps.d, c->pps.d }; size_t sz[3] = { c->vps.n, c->sps.n, c->pps.n };
        st = CMVideoFormatDescriptionCreateFromHEVCParameterSets(NULL, 3, ps, sz, 4, NULL, &newfmt);
        c->reorder = 8;
    } else if (c->kind == K_AV1) {
        if (!c->av1c.n || c->width <= 0 || c->height <= 0) return false;
        newfmt = fmt_with_atom((CMVideoCodecType)'av01', c->width, c->height, "av1C", c->av1c.d, c->av1c.n);
        if (!newfmt) return false;
        c->reorder = 2;
    } else {                                                        /* MPEG-4 */
        if (!c->esds.n || c->width <= 0 || c->height <= 0) return false;
        newfmt = fmt_with_atom(kCMVideoCodecType_MPEG4Video, c->width, c->height, "esds", c->esds.d, c->esds.n);
        if (!newfmt) return false;
        c->reorder = 2;
    }
    if (st != noErr) { tl_log_line("media: the stream's parameter sets were refused (%d)", (int)st); return false; }
    CGSize dims = CMVideoFormatDescriptionGetPresentationDimensions(newfmt, true, false);
    if (c->vt && VTDecompressionSessionCanAcceptFormatDescription(c->vt, newfmt)) {
        if (c->fmt) CFRelease(c->fmt);
        c->fmt = newfmt;
        c->width = (int)dims.width; c->height = (int)dims.height;
        return true;
    }
    int fmt = kCVPixelFormatType_32BGRA;
    CFNumberRef n = CFNumberCreate(NULL, kCFNumberIntType, &fmt);
    const void *k[] = { kCVPixelBufferPixelFormatTypeKey }, *v[] = { n };
    CFDictionaryRef dest = CFDictionaryCreate(NULL, k, v, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    VTDecompressionOutputCallbackRecord cb = { vt_out, c };
    VTDecompressionSessionRef newvt = NULL;
    st = VTDecompressionSessionCreate(NULL, newfmt, NULL, dest, &cb, &newvt);
    CFRelease(dest); CFRelease(n);
    if (st != noErr) { tl_log_line("media: no decoder session (%d)", (int)st); CFRelease(newfmt); return false; }
    session_drop(c);
    if (c->fmt) CFRelease(c->fmt);
    c->fmt = newfmt;
    c->vt = newvt;
    c->width = (int)dims.width; c->height = (int)dims.height;
    tl_log_line("media: %s decoder for %dx%d reorder %d", kind_name(c->kind), c->width, c->height, c->reorder);
    return true;
}

static int nal_type(const codec *c, const uint8_t *n) { return c->kind == K_AVC ? (n[0] & 0x1f) : ((n[0] >> 1) & 0x3f); }

/* Annex-B (start codes) or already length-prefixed units: each NAL unit to fn.
 * The length-prefix size comes from the avcC/hvcC record (usually 4, but a
 * record may say 1-3; reading those samples as 4-byte lengths loses every
 * unit after the first). */
static void each_nal_len(const uint8_t *d, size_t n, int nal_len, void (*fn)(void *, const uint8_t *, size_t), void *arg)
{
    bool annexb = n >= 3 && d[0] == 0 && d[1] == 0 && (d[2] == 1 || (n >= 4 && d[2] == 0 && d[3] == 1));
    if (!annexb) {
        size_t i = 0;
        int found = 0;
        if (nal_len < 1 || nal_len > 4) nal_len = 4;
        while (i + (size_t)nal_len <= n) {
            uint32_t len = 0;
            for (int k = 0; k < nal_len; k++) len = (len << 8) | d[i + k];
            i += (size_t)nal_len;
            if (len == 0 || len > n - i) break;
            fn(arg, d + i, len); i += len; found++;
        }
        /* a bare NAL unit (csd-0 handed over with neither start code nor
         * length prefix): the length parse above reads its header bytes as
         * a length and drops it, and the decoder never gets its parameters */
        if (!found && n > 0) fn(arg, d, n);
        return;
    }
    size_t i = 0, start = (size_t)-1;
    while (i + 3 <= n) {
        if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
            if (start != (size_t)-1) {
                size_t end = i; while (end > start && d[end - 1] == 0) end--;     /* the zero before a 4-byte start code */
                if (end > start) fn(arg, d + start, end - start);
            }
            i += 3; start = i;
        } else i++;
    }
    if (start != (size_t)-1 && start < n) fn(arg, d + start, n - start);
}

typedef struct { codec *c; uint8_t *out; size_t len, cap; } nal_walk;
static void take_nal(void *arg, const uint8_t *nal, size_t n)
{
    nal_walk *w = arg; codec *c = w->c;
    if (n == 0) return;
    int t = nal_type(c, nal);
    if (c->kind == K_AVC) {
        if (t == 7) { blob_set(&c->sps, nal, n, &c->params_changed); return; }
        if (t == 8) { blob_set(&c->pps, nal, n, &c->params_changed); return; }
        if (t == 9) return;                                         /* access unit delimiter */
    } else {
        if (t == 32) { blob_set(&c->vps, nal, n, &c->params_changed); return; }
        if (t == 33) { blob_set(&c->sps, nal, n, &c->params_changed); return; }
        if (t == 34) { blob_set(&c->pps, nal, n, &c->params_changed); return; }
        if (t == 35) return;
    }
    if (w->len + n + 4 > w->cap) { w->cap = (w->len + n + 4) * 2; w->out = realloc(w->out, w->cap); }
    w->out[w->len++] = (uint8_t)(n >> 24); w->out[w->len++] = (uint8_t)(n >> 16); w->out[w->len++] = (uint8_t)(n >> 8); w->out[w->len++] = (uint8_t)n;
    memcpy(w->out + w->len, nal, n); w->len += n;
}

/* csd-0 as an AVCC/HVCC decoder configuration record (some extractors hand
 * the record itself over instead of Annex-B parameter sets): walk it and
 * take the parameter sets. Returns true when the record parsed. */
static bool take_config_record(codec *c, const uint8_t *d, size_t n)
{
    if (n < 7 || d[0] != 1) return false;
    nal_walk w = { c, NULL, 0, 0 };
    if (c->kind == K_AVC) {
        c->nal_len = (d[4] & 3) + 1;
        size_t i = 5;
        int nsps = d[i++] & 0x1f;
        if (!nsps) return false;
        for (int s = 0; s < nsps; s++) {
            if (i + 2 > n) return false;
            size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2;
            if (i + len > n) return false;
            take_nal(&w, d + i, len); i += len;
        }
        if (i >= n) return false;
        int npps = d[i++];
        for (int s = 0; s < npps; s++) {
            if (i + 2 > n) return false;
            size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2;
            if (i + len > n) return false;
            take_nal(&w, d + i, len); i += len;
        }
        free(w.out);
        return c->sps.n && c->pps.n;
    }
    if (n < 23) return false;
    c->nal_len = (d[21] & 3) + 1;
    size_t i = 22;
    int narrays = d[i++];
    for (int a = 0; a < narrays; a++) {
        if (i + 3 > n) return false;
        i++;                                            /* array type */
        int nn = (int)d[i] << 8 | d[i + 1]; i += 2;
        for (int s = 0; s < nn; s++) {
            if (i + 2 > n) return false;
            size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2;
            if (i + len > n) return false;
            take_nal(&w, d + i, len); i += len;
        }
    }
    free(w.out);
    return c->vps.n && c->sps.n && c->pps.n;
}

/* ---- AV1: sequence header OBU -> av1C record ---- */
static size_t leb128(const uint8_t *d, size_t n, uint64_t *v)
{
    *v = 0;
    for (size_t i = 0; i < n && i < 8; i++) {
        *v |= (uint64_t)(d[i] & 0x7f) << (7 * i);
        if (!(d[i] & 0x80)) return i + 1;
    }
    return 0;
}
/* walk OBUs; returns the sequence header OBU (header included) or NULL */
static const uint8_t *av1_find_sh(const uint8_t *d, size_t n, size_t *sh_n)
{
    size_t i = 0;
    while (i < n) {
        uint8_t h = d[i];
        if (h & 0x80) return NULL;                                  /* forbidden bit */
        int type = (h >> 3) & 0xf;
        bool ext = (h >> 2) & 1, has_size = (h >> 1) & 1;
        size_t j = i + 1 + (ext ? 1 : 0);
        if (j > n) return NULL;
        uint64_t payload = n - j;
        if (has_size) {
            size_t used = leb128(d + j, n - j, &payload);
            if (!used) return NULL;
            j += used;
        }
        if (j + payload > n) return NULL;
        if (type == 1) { *sh_n = (j - i) + (size_t)payload; return d + i; }
        i = j + (size_t)payload;
    }
    return NULL;
}
/* build the av1C record VideoToolbox wants from a sequence header OBU */
static bool av1c_from_sh(codec *c, const uint8_t *obu, size_t obu_n)
{
    uint8_t h = obu[0];
    size_t j = 1 + (((h >> 2) & 1) ? 1 : 0);
    if ((h >> 1) & 1) { uint64_t v; size_t u = leb128(obu + j, obu_n - j, &v); if (!u) return false; j += u; }
    if (j >= obu_n) return false;
    bits b = { obu + j, obu_n - j, 0 };
    uint32_t profile = bit_get(&b, 3);
    bit_get(&b, 1);                                                 /* still picture */
    uint32_t reduced = bit_get(&b, 1);
    uint32_t level = 0, tier = 0;
    if (reduced) {
        level = bit_get(&b, 5);
    } else {
        uint32_t dec_model = 0, buf_len = 0;
        if (bit_get(&b, 1)) {                                       /* timing info present */
            bit_get(&b, 32); bit_get(&b, 32);
            if (bit_get(&b, 1)) {                                   /* equal picture count: uvlc ticks */
                int lead = 0;
                while (lead < 32 && !bit_get(&b, 1)) lead++;
                if (lead) bit_get(&b, lead);
            }
            dec_model = bit_get(&b, 1);
            if (dec_model) { buf_len = bit_get(&b, 5) + 1; bit_get(&b, 32); bit_get(&b, 5); bit_get(&b, 5); }
        }
        uint32_t iddp = bit_get(&b, 1);                             /* initial display delay present */
        uint32_t op_cnt = bit_get(&b, 5) + 1;
        for (uint32_t i = 0; i < op_cnt; i++) {
            bit_get(&b, 12);                                        /* operating point idc */
            uint32_t lv = bit_get(&b, 5);
            uint32_t tr = lv > 7 ? bit_get(&b, 1) : 0;
            if (i == 0) { level = lv; tier = tr; }
            if (dec_model && bit_get(&b, 1)) {                      /* decoder model for this op */
                bit_get(&b, (int)buf_len); bit_get(&b, (int)buf_len); bit_get(&b, 1);
            }
            if (iddp && bit_get(&b, 1)) bit_get(&b, 4);
        }
    }
    uint32_t fw_bits = bit_get(&b, 4) + 1, fh_bits = bit_get(&b, 4) + 1;
    uint32_t max_w = bit_get(&b, (int)fw_bits) + 1, max_h = bit_get(&b, (int)fh_bits) + 1;
    if (!reduced && bit_get(&b, 1)) {                               /* frame id numbers present */
        bit_get(&b, 4); bit_get(&b, 3);
    }
    bit_get(&b, 1); bit_get(&b, 1); bit_get(&b, 1);                 /* 128x128 superblock, filter intra, intra edge filter */
    if (!reduced) {
        bit_get(&b, 1); bit_get(&b, 1); bit_get(&b, 1); bit_get(&b, 1);   /* interintra, masked, warped, dual filter */
        uint32_t order_hint = bit_get(&b, 1);
        if (order_hint) { bit_get(&b, 1); bit_get(&b, 1); }         /* jnt comp, ref frame mvs */
        uint32_t force_sct = 1;
        if (!bit_get(&b, 1)) force_sct = bit_get(&b, 1);            /* choose screen content tools, else force */
        if (force_sct > 0 && !bit_get(&b, 1)) bit_get(&b, 1);       /* choose integer mv, else force */
        if (order_hint) bit_get(&b, 3);                             /* order hint bits */
        bit_get(&b, 1); bit_get(&b, 1); bit_get(&b, 1);             /* superres, cdef, restoration */
    }
    /* color_config */
    uint32_t high_bd = bit_get(&b, 1), twelve = 0, mono = 0, sub_x = 0, sub_y = 0, csp = 0;
    if (profile == 2 && high_bd) twelve = bit_get(&b, 1);
    if (profile != 1) mono = bit_get(&b, 1);
    uint32_t cp = 2, tc = 2, mc = 2;                                /* unspecified */
    if (bit_get(&b, 1)) { cp = bit_get(&b, 8); tc = bit_get(&b, 8); mc = bit_get(&b, 8); }
    if (mono) { sub_x = 1; sub_y = 1; }
    else if (cp == 1 && tc == 13 && mc == 0) { sub_x = 0; sub_y = 0; }   /* sRGB: full range 4:4:4, no range bit */
    else {
        bit_get(&b, 1);                                             /* color range */
        if (profile == 0) { sub_x = 1; sub_y = 1; }
        else if (profile == 1) { sub_x = 0; sub_y = 0; }
        else if (twelve) { sub_x = bit_get(&b, 1); sub_y = sub_x ? bit_get(&b, 1) : 0; }
        else { sub_x = 1; sub_y = 0; }
        if (sub_x && sub_y) csp = bit_get(&b, 2);
    }
    uint8_t rec[4 + 1024];
    if (obu_n > 1024) return false;
    rec[0] = 0x81;
    rec[1] = (uint8_t)((profile << 5) | level);
    rec[2] = (uint8_t)((tier << 7) | (high_bd << 6) | (twelve << 5) | (mono << 4) | (sub_x << 3) | (sub_y << 2) | csp);
    rec[3] = 0;
    memcpy(rec + 4, obu, obu_n);
    bool changed = false;
    blob_set(&c->av1c, rec, 4 + obu_n, &changed);
    if (changed || c->width <= 0) c->width = (int)max_w;
    if (changed || c->height <= 0) c->height = (int)max_h;
    if (changed) c->params_changed = true;
    return true;
}
/* csd-0 for AV1 is the av1C record itself (MP4/WebM) or a bare sequence
 * header OBU; take either */
static bool av1_take_csd(codec *c, const uint8_t *d, size_t n)
{
    if (n >= 4 && (d[0] & 0x80) && (d[0] & 0x7f) == 1) {
        bool changed = false;
        blob_set(&c->av1c, d, n, &changed);
        if (changed) c->params_changed = true;
        return true;
    }
    size_t sh_n = 0;
    const uint8_t *sh = av1_find_sh(d, n, &sh_n);
    return sh && av1c_from_sh(c, sh, sh_n);
}

/* ---- MPEG-4: csd-0 (VOL header or esds) -> esds atom ---- */
static bool mpeg4_take_csd(codec *c, const uint8_t *d, size_t n)
{
    if (!n) return false;
    bool changed = false;
    if (d[0] == 0x03) {                                             /* already an ES descriptor */
        blob_set(&c->esds, d, n, &changed);
    } else {
        uint8_t out[512];
        if (n > 480) return false;
        size_t i = 0;
        out[i++] = 0x03; out[i++] = (uint8_t)(23 + n); out[i++] = 0; out[i++] = 1; out[i++] = 0;
        out[i++] = 0x04; out[i++] = (uint8_t)(15 + n); out[i++] = 0x20; out[i++] = 0x11;
        out[i++] = 0; out[i++] = 0; out[i++] = 0;
        for (int k = 0; k < 8; k++) out[i++] = 0;
        out[i++] = 0x05; out[i++] = (uint8_t)n; memcpy(out + i, d, n); i += n;
        out[i++] = 0x06; out[i++] = 1; out[i++] = 2;
        blob_set(&c->esds, out, i, &changed);
    }
    if (changed) c->params_changed = true;
    return c->esds.n > 0;
}

static void video_drain(codec *c)
{
    if (c->vt) { VTDecompressionSessionFinishDelayedFrames(c->vt); VTDecompressionSessionWaitForAsynchronousFrames(c->vt); }
    pthread_mutex_lock(&c->lock); release_sorted(c, 0); pthread_mutex_unlock(&c->lock);
}

static OSStatus video_decode_once(codec *c, const uint8_t *out, size_t len, int64_t pts)
{
    CMBlockBufferRef bb = NULL; CMSampleBufferRef sb = NULL;
    OSStatus st = CMBlockBufferCreateWithMemoryBlock(NULL, NULL, len, NULL, NULL, 0, len, kCMBlockBufferAssureMemoryNowFlag, &bb);
    if (st == noErr) st = CMBlockBufferReplaceDataBytes(out, bb, 0, len);
    CMSampleTimingInfo tm = { kCMTimeInvalid, CMTimeMake(pts, 1000000), kCMTimeInvalid };
    size_t ss = len;
    if (st == noErr) st = CMSampleBufferCreateReady(NULL, bb, c->fmt, 1, 1, &tm, 1, &ss, &sb);
    if (st == noErr) {
        VTDecodeInfoFlags info = 0;
        st = VTDecompressionSessionDecodeFrame(c->vt, sb, 0, NULL, &info);
    }
    if (sb) CFRelease(sb);
    if (bb) CFRelease(bb);
    return st;
}

/* returns 0 decoded (or nothing to decode), 1 this access unit refused,
 * 2 the decoder is dead (session rebuilds keep failing): the Java side
 * turns 2 into a CodecException instead of waiting for output forever */
static int video_decode(codec *c, const uint8_t *d, size_t n, int64_t pts, int flags)
{
    const uint8_t *sample = d;
    size_t sample_len = n;
    nal_walk w = { c, NULL, 0, 0 };
    if (c->kind == K_AVC || c->kind == K_HEVC) {
        each_nal_len(d, n, c->nal_len, take_nal, &w);
        if ((flags & FLAG_CODEC_CONFIG) && !c->params_changed && !(c->sps.n && c->pps.n)) {
            if (take_config_record(c, d, n)) tl_log_line("media: parameters from a configuration record");
        }
        sample = w.out; sample_len = w.len;
    } else if (c->kind == K_AV1) {
        if (flags & FLAG_CODEC_CONFIG) av1_take_csd(c, d, n);
        else { size_t sh_n = 0; const uint8_t *sh = av1_find_sh(d, n, &sh_n); if (sh) av1c_from_sh(c, sh, sh_n); }
    } else {                                                        /* MPEG-4 */
        if (flags & FLAG_CODEC_CONFIG) mpeg4_take_csd(c, d, n);
    }
    if (c->params_changed) {
        c->params_changed = false;
        if (c->vt) video_drain(c);
        session_make(c);
    }
    int rc = 0;
    if (c->kind == K_AVC || c->kind == K_HEVC) {
        if (!sample_len && !(flags & FLAG_CODEC_CONFIG) && n > 0) {
            /* an access unit with no picture NALs in it: say what its head bytes
             * were, once, instead of dropping it in silence */
            static int said;
            if (said++ < 3) tl_log_line("media: access unit with no picture NALs (%zu bytes, head %02x %02x %02x %02x)", n, d[0], n > 1 ? d[1] : 0, n > 2 ? d[2] : 0, n > 3 ? d[3] : 0);
            tl_gap_note("codec", c->kind == K_AVC ? "avc access unit without picture NALs" : "hevc access unit without picture NALs", 0);
        }
    }
    /* AVC/HEVC samples here are picture NALs only (parameter sets were
     * stripped into the session), so a config buffer carrying a picture
     * still decodes; AV1/MPEG-4 config bytes are not pictures */
    if (sample_len && ((c->kind == K_AVC || c->kind == K_HEVC) || !(flags & FLAG_CODEC_CONFIG))) {
        if (!c->vt) {
            static int said;
            if (said++ < 3) tl_log_line("media: picture data before a decoder session (parameters %s)", c->sps.n || c->av1c.n || c->esds.n ? "incomplete" : "missing");
            rc = 1;
        } else {
            if (flags & FLAG_DECODE_ONLY) {
                pthread_mutex_lock(&c->lock);
                if (c->donly_count < 64) { c->donly_pts[(c->donly_head + c->donly_count) % 64] = pts; c->donly_count++; }
                pthread_mutex_unlock(&c->lock);
            }
            c->submitted++;
            OSStatus st = video_decode_once(c, sample, sample_len, pts);
            if (st == kVTInvalidSessionErr || st == kVTVideoDecoderMalfunctionErr) {
                /* the session died under us: rebuild and give this frame its
                 * second chance instead of losing it */
                c->rebuilds++; c->rebuilds_since_frame++;
                session_drop(c);
                if (session_make(c) && c->vt) st = video_decode_once(c, sample, sample_len, pts);
                if (st != noErr && c->rebuilds_since_frame >= 3) rc = 2;
            }
            if (st != noErr) { c->failed++; if (rc == 0) rc = 1; if (c->failed < 4 || c->trace) tl_log_line("media: decode refused (%d)", (int)st); }
        }
    }
    free(w.out);
    if (flags & FLAG_EOS) video_drain(c);
    return rc;
}

/* ---- audio ---- */

/* AudioToolbox wants AAC's AudioSpecificConfig inside an ES descriptor (the 'esds' magic cookie) */
static size_t esds_from_asc(const uint8_t *asc, size_t n, uint8_t *out)
{
    size_t i = 0;
    out[i++] = 0x03; out[i++] = (uint8_t)(23 + n); out[i++] = 0; out[i++] = 0; out[i++] = 0;     /* ES_Descriptor, ES_ID, flags */
    out[i++] = 0x04; out[i++] = (uint8_t)(15 + n); out[i++] = 0x40; out[i++] = 0x15;             /* DecoderConfigDescriptor: AAC, audio stream */
    out[i++] = 0; out[i++] = 0; out[i++] = 0;                                                     /* buffer size */
    for (int k = 0; k < 8; k++) out[i++] = 0;                                                     /* max and average bitrate */
    out[i++] = 0x05; out[i++] = (uint8_t)n; memcpy(out + i, asc, n); i += n;                      /* DecoderSpecificInfo */
    out[i++] = 0x06; out[i++] = 1; out[i++] = 2;                                                  /* SLConfigDescriptor */
    return i;
}

static bool audio_open(codec *c, const uint8_t *asc, size_t asc_n, int rate, int channels)
{
    memset(&c->in, 0, sizeof(c->in));
    uint8_t esds[128]; size_t esds_n = 0;
    const uint8_t *cookie = NULL; size_t cookie_n = 0;
    uint8_t opus_head[19];
    if (c->kind == K_AAC) {
        if (asc && asc_n && asc_n < 64) {
            esds_n = esds_from_asc(asc, asc_n, esds);
            UInt32 sz = sizeof(c->in);
            if (AudioFormatGetProperty(kAudioFormatProperty_ASBDFromESDS, (UInt32)esds_n, esds, &sz, &c->in) != noErr) memset(&c->in, 0, sizeof(c->in));
        }
        if (!c->in.mFormatID) {
            c->in.mFormatID = kAudioFormatMPEG4AAC; c->in.mSampleRate = rate > 0 ? rate : 44100;
            c->in.mChannelsPerFrame = channels > 0 ? (UInt32)channels : 2; c->in.mFramesPerPacket = 1024;
        }
        cookie = esds; cookie_n = esds_n;
    } else if (c->kind == K_MP3) {
        c->in.mFormatID = kAudioFormatMPEGLayer3; c->in.mSampleRate = rate > 0 ? rate : 44100;
        c->in.mChannelsPerFrame = channels > 0 ? (UInt32)channels : 2; c->in.mFramesPerPacket = 1152;
    } else if (c->kind == K_OPUS) {
        /* Opus always decodes at 48 kHz; the cookie is the OpusHead */
        c->in.mFormatID = kAudioFormatOpus; c->in.mSampleRate = 48000;
        c->in.mChannelsPerFrame = channels > 0 ? (UInt32)channels : 2; c->in.mFramesPerPacket = 960;
        if (asc && asc_n >= 19 && !memcmp(asc, "OpusHead", 8)) {
            memcpy(opus_head, asc, 19); cookie = opus_head; cookie_n = 19;
            c->in.mChannelsPerFrame = asc[9] ? asc[9] : c->in.mChannelsPerFrame;
        }
    } else if (c->kind == K_FLAC) {
        /* cookie: the 34-byte STREAMINFO (csd-0 may carry the fLaC marker) */
        const uint8_t *si = asc; size_t si_n = asc_n;
        if (si && si_n >= 4 && !memcmp(si, "fLaC", 4)) { si += 4; si_n -= 4; if (si_n >= 4 && (si[0] & 0x7f) == 0) { si += 4; si_n -= 4; } }
        c->in.mFormatID = kAudioFormatFLAC;
        c->in.mSampleRate = rate > 0 ? rate : 44100;
        c->in.mChannelsPerFrame = channels > 0 ? (UInt32)channels : 2;
        c->in.mFramesPerPacket = 4096;
        if (si && si_n >= 34) {
            c->in.mFramesPerPacket = ((UInt32)si[2] << 8) | si[3];          /* max blocksize */
            if (!c->in.mFramesPerPacket) c->in.mFramesPerPacket = 4096;
            c->in.mSampleRate = ((UInt32)si[10] << 12) | ((UInt32)si[11] << 4) | (si[12] >> 4);
            c->in.mChannelsPerFrame = ((si[12] >> 1) & 7) + 1;
            cookie = si; cookie_n = 34;
        }
    } else {                                                        /* AC-3 / E-AC-3: syncframes describe themselves */
        c->in.mFormatID = c->kind == K_AC3 ? kAudioFormatAC3 : kAudioFormatEnhancedAC3;
        c->in.mSampleRate = rate > 0 ? rate : 48000;
        c->in.mChannelsPerFrame = channels > 0 ? (UInt32)channels : 6; c->in.mFramesPerPacket = 1536;
    }
    c->rate = (int)c->in.mSampleRate; c->channels = (int)c->in.mChannelsPerFrame;
    c->out = (AudioStreamBasicDescription){ .mSampleRate = c->in.mSampleRate, .mFormatID = kAudioFormatLinearPCM,
        .mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked, .mBytesPerPacket = 2 * c->in.mChannelsPerFrame,
        .mFramesPerPacket = 1, .mBytesPerFrame = 2 * c->in.mChannelsPerFrame, .mChannelsPerFrame = c->in.mChannelsPerFrame, .mBitsPerChannel = 16 };
    if (c->conv) { AudioConverterDispose(c->conv); c->conv = NULL; }
    OSStatus st = AudioConverterNew(&c->in, &c->out, &c->conv);
    if (st != noErr) { tl_log_line("media: no %s decoder (%d)", kind_name(c->kind), (int)st); c->conv = NULL; return false; }
    if (cookie_n) AudioConverterSetProperty(c->conv, kAudioConverterDecompressionMagicCookie, (UInt32)cookie_n, cookie);
    /* HE-AAC decodes to twice the core rate (and PS to stereo): the
     * converter's own output description is the truth the player must hear,
     * or it plays the stream at half speed against the video */
    {
        AudioStreamBasicDescription actual; UInt32 sz = sizeof(actual);
        if (AudioConverterGetProperty(c->conv, kAudioConverterPropertyCurrentOutputStreamDescription, &sz, &actual) == noErr
            && actual.mSampleRate > 0 && ((int)actual.mSampleRate != c->rate || (int)actual.mChannelsPerFrame != c->channels)) {
            AudioConverterDispose(c->conv); c->conv = NULL;
            c->rate = (int)actual.mSampleRate; c->channels = (int)actual.mChannelsPerFrame;
            c->out.mSampleRate = actual.mSampleRate; c->out.mChannelsPerFrame = actual.mChannelsPerFrame;
            c->out.mBytesPerPacket = c->out.mBytesPerFrame = 2 * actual.mChannelsPerFrame;
            st = AudioConverterNew(&c->in, &c->out, &c->conv);
            if (st != noErr) { tl_log_line("media: no %s decoder at its real output rate (%d)", kind_name(c->kind), (int)st); c->conv = NULL; return false; }
            if (cookie_n) AudioConverterSetProperty(c->conv, kAudioConverterDecompressionMagicCookie, (UInt32)cookie_n, cookie);
        }
    }
    /* priming: the filterbank's leading samples are not part of the stream;
     * left in, every start and seek begins a frame late against the video */
    c->prime_left = 0;
    {
        AudioConverterPrimeInfo pi; UInt32 sz = sizeof(pi);
        if (AudioConverterGetProperty(c->conv, kAudioConverterPropertyPrimeInfo, &sz, &pi) == noErr) c->prime_left = pi.leadingFrames;
    }
    c->have_clock = false;
    tl_log_line("media: %s decoder, %d Hz, %d channels, priming %ld frames", kind_name(c->kind), c->rate, c->channels, c->prime_left);
    return true;
}

/* can this build decode the format at all? a real converter is made and
 * dropped, so the codec list never advertises a format that then refuses */
static bool audio_probe(int kind)
{
    static int cache[16];
    if (cache[kind]) return cache[kind] > 0;
    AudioStreamBasicDescription in = { 0 }, out;
    in.mSampleRate = 48000; in.mChannelsPerFrame = 2;
    switch (kind) {
    case K_OPUS: in.mFormatID = kAudioFormatOpus; in.mFramesPerPacket = 960; break;
    case K_FLAC: in.mFormatID = kAudioFormatFLAC; in.mFramesPerPacket = 4096; break;
    case K_AC3: in.mFormatID = kAudioFormatAC3; in.mChannelsPerFrame = 6; in.mFramesPerPacket = 1536; break;
    case K_EAC3: in.mFormatID = kAudioFormatEnhancedAC3; in.mChannelsPerFrame = 6; in.mFramesPerPacket = 1536; break;
    default: return true;
    }
    out = (AudioStreamBasicDescription){ .mSampleRate = 48000, .mFormatID = kAudioFormatLinearPCM,
        .mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked, .mBytesPerPacket = 2 * in.mChannelsPerFrame,
        .mFramesPerPacket = 1, .mBytesPerFrame = 2 * in.mChannelsPerFrame, .mChannelsPerFrame = in.mChannelsPerFrame, .mBitsPerChannel = 16 };
    AudioConverterRef conv = NULL;
    bool ok = AudioConverterNew(&in, &out, &conv) == noErr && conv;
    if (conv) AudioConverterDispose(conv);
    cache[kind] = ok ? 1 : -1;
    return ok;
}

static OSStatus audio_feed(AudioConverterRef conv, UInt32 *npk, AudioBufferList *bl, AudioStreamPacketDescription **desc, void *arg)
{
    (void)conv;
    codec *c = arg;
    if (!c->packet) { *npk = 0; return 1; }                         /* no more input for this call: AudioConverter returns what it has */
    bl->mNumberBuffers = 1;
    bl->mBuffers[0].mData = (void *)c->packet; bl->mBuffers[0].mDataByteSize = c->packet_len; bl->mBuffers[0].mNumberChannels = c->in.mChannelsPerFrame;
    c->desc = (AudioStreamPacketDescription){ 0, 0, c->packet_len };
    if (desc) *desc = &c->desc;
    *npk = 1; c->packet = NULL;
    return noErr;
}

/* ADTS framing (some extractors hand the header over with the frame):
 * strip it, and take the stream description from it when none was given */
static const uint8_t *adts_strip(codec *c, const uint8_t *d, size_t *n)
{
    if (*n < 7 || d[0] != 0xff || (d[1] & 0xf6) != 0xf0) return d;
    static const int rates[16] = { 96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350, 0, 0, 0 };
    int profile = ((d[2] >> 6) & 3) + 1, rate_idx = (d[2] >> 2) & 0xf, channels = ((d[2] & 1) << 2) | (d[3] >> 6);
    size_t head = (d[1] & 1) ? 7 : 9;                               /* protection absent? */
    if (*n <= head) return d;
    if (!c->conv && rates[rate_idx]) {
        uint8_t asc[2] = { (uint8_t)((profile << 3) | (rate_idx >> 1)), (uint8_t)(((rate_idx & 1) << 7) | (channels << 3)) };
        audio_open(c, asc, 2, rates[rate_idx], channels);
    }
    *n -= head;
    return d + head;
}

static int audio_decode(codec *c, const uint8_t *d, size_t n, int64_t pts)
{
    if (c->kind == K_AAC) d = adts_strip(c, d, &n);
    if (!c->conv && !audio_open(c, NULL, 0, 0, 0)) return 2;
    if (!n) return 0;
    c->packet = d; c->packet_len = (UInt32)n;
    UInt32 frames = 8192, bytes = frames * c->out.mBytesPerFrame;
    uint8_t *buf = malloc(bytes);
    AudioBufferList bl = { 1, { { c->out.mChannelsPerFrame, bytes, buf } } };
    OSStatus st = AudioConverterFillComplexBuffer(c->conv, audio_feed, c, &frames, &bl, NULL);
    c->packet = NULL;
    if ((st != noErr && st != 1) || frames == 0) { free(buf); if (st != noErr && st != 1) { c->failed++; if (c->failed < 4) tl_log_line("media: audio packet not decoded (%d)", (int)st); return 1; } return 0; }
    /* trim decoder priming off the head; the pts moves with it */
    uint8_t *data = buf;
    if (c->prime_left > 0) {
        long skip = c->prime_left < (long)frames ? c->prime_left : (long)frames;
        data += skip * c->out.mBytesPerFrame; frames -= (UInt32)skip; c->prime_left -= skip;
        pts += skip * 1000000 / c->rate;
        if (!frames) { free(buf); return 0; }
    }
    /* the sample-count clock: container timestamps jitter by a frame or
     * two; trusting each one walks the audio against the video. Within
     * 40 ms of the counted position, the counted position wins; beyond
     * that the stream really moved (seek, gap) and the clock re-anchors. */
    int64_t out_pts = pts;
    if (c->have_clock) {
        int64_t drift = pts - c->next_pts;
        if (drift >= -40000 && drift <= 40000) {
            out_pts = c->next_pts;
            if (drift) { c->drift_corr++; if (drift > c->max_drift) c->max_drift = drift; if (-drift > c->max_drift) c->max_drift = -drift; }
        }
    }
    c->next_pts = out_pts + (int64_t)frames * 1000000 / c->rate;
    c->have_clock = true;
    pcm *p = calloc(1, sizeof(*p));
    p->len = (int)(frames * c->out.mBytesPerFrame);
    p->data = malloc((size_t)p->len); memcpy(p->data, data, (size_t)p->len);
    p->pts = out_pts;
    free(buf);
    pthread_mutex_lock(&c->lock); *c->pcm_tail = p; c->pcm_tail = &p->next; c->decoded++; pthread_mutex_unlock(&c->lock);
    if (c->decoded % 300 == 0) tl_log_line("media: %s %d Hz %d ch packets=%ld drift_corr=%ld max_drift=%lldus failed=%ld",
        kind_name(c->kind), c->rate, c->channels, c->decoded, c->drift_corr, (long long)c->max_drift, c->failed);
    return 0;
}

/* ---- natives ---- */

static int kind_of(const char *mime)
{
    if (!mime) return 0;
    if (!strcasecmp(mime, "video/avc")) return K_AVC;
    if (!strcasecmp(mime, "video/hevc")) return K_HEVC;
    if (!strcasecmp(mime, "video/av01")) return K_AV1;
    if (!strcasecmp(mime, "video/mp4v-es")) return K_MPEG4;
    if (!strcasecmp(mime, "audio/mp4a-latm")) return K_AAC;
    if (!strcasecmp(mime, "audio/mpeg")) return K_MP3;
    if (!strcasecmp(mime, "audio/opus")) return K_OPUS;
    if (!strcasecmp(mime, "audio/flac")) return K_FLAC;
    if (!strcasecmp(mime, "audio/ac3")) return K_AC3;
    if (!strcasecmp(mime, "audio/eac3") || !strcasecmp(mime, "audio/eac3-joc")) return K_EAC3;
    return 0;
}
#define C ((codec *)(uintptr_t)a[0].j)

NAT(M_supported)
{
    (void)self;
    const char *mime = tl_jni_string(a[0].l);
    int k = kind_of(mime);
    bool ok = k == K_AVC || k == K_MPEG4 || k == K_AAC || k == K_MP3;
    if (k == K_HEVC) {
        if (__builtin_available(macOS 10.13, iOS 11.0, *)) ok = VTIsHardwareDecodeSupported(kCMVideoCodecType_HEVC);
    } else if (k == K_AV1) {
        /* AV1 hardware decode is A17 Pro and later; without it there is no
         * honest AV1 here, and the app must hear so before it picks the
         * AV1 rendition over an H.264 one that would have played */
        if (__builtin_available(macOS 14.0, iOS 17.0, *)) ok = VTIsHardwareDecodeSupported((CMVideoCodecType)'av01');
    } else if (k == K_OPUS || k == K_FLAC || k == K_AC3 || k == K_EAC3) {
        ok = audio_probe(k);
    }
    if (!ok && mime) tl_gap_note("codec", mime, 0);
    *ret = Z(ok);
    return true;
}
NAT(M_create)
{
    (void)self;
    int k = kind_of(tl_jni_string(a[0].l));
    if (!k) { *ret = J(0); return true; }
    codec *c = calloc(1, sizeof(*c));
    c->kind = k; c->trace = trace_on();
    c->reorder = k == K_HEVC ? 8 : 4;
    c->nal_len = 4;
    pthread_mutex_init(&c->lock, NULL);
    c->ready_tail = &c->ready; c->pcm_tail = &c->pcms;
    *ret = J((int64_t)(uintptr_t)c);
    return true;
}
/* configure(h, width, height, rate, channels, csd0, csd1, csd2): codec-specific data as the format carries it */
NAT(M_configure)
{
    (void)self;
    codec *c = C;
    jobj *csd[3] = { a[5].l, a[6].l, a[7].l };
    if (is_video_kind(c->kind)) {
        c->width = a[1].i; c->height = a[2].i;
        if (c->kind == K_AVC || c->kind == K_HEVC) {
            for (int i = 0; i < 3; i++) if (csd[i] && csd[i]->arr.len) { nal_walk w = { c, NULL, 0, 0 }; each_nal_len(csd[i]->arr.data, csd[i]->arr.len, c->nal_len, take_nal, &w); free(w.out); }
            if (!c->params_changed && csd[0] && take_config_record(c, csd[0]->arr.data, csd[0]->arr.len))
                tl_log_line("media: parameters from a configuration record");
        } else if (c->kind == K_AV1) {
            if (csd[0] && csd[0]->arr.len) { av1_take_csd(c, csd[0]->arr.data, csd[0]->arr.len); }
        } else {
            if (csd[0] && csd[0]->arr.len) { mpeg4_take_csd(c, csd[0]->arr.data, csd[0]->arr.len); }
        }
        bool made = true;
        if (c->params_changed) { c->params_changed = false; made = session_make(c); }
        /* complete parameters were handed over and the decoder refused
         * them: say so now, at configure, where the player can still
         * choose another decoder -- not after minutes of silently dropped
         * frames. Incomplete parameters (an SPS whose PPS arrives in
         * band) are fine: the session forms when they complete. */
        bool complete = c->kind == K_AVC ? (c->sps.n && c->pps.n)
                      : c->kind == K_HEVC ? (c->vps.n && c->sps.n && c->pps.n)
                      : c->kind == K_AV1 ? c->av1c.n > 0 : c->esds.n > 0;
        *ret = Z(!complete || made);
    } else {
        *ret = Z(audio_open(c, csd[0] ? csd[0]->arr.data : NULL, csd[0] ? csd[0]->arr.len : 0, a[3].i, a[4].i));
    }
    return true;
}
/* decode(h, data, len, ptsUs, flags): one access unit or packet; csd (BUFFER_FLAG_CODEC_CONFIG) goes through here too */
NAT(M_decode)
{
    (void)self;
    codec *c = C;
    jobj *b = a[1].l;
    size_t n = b ? (size_t)a[2].i : 0;
    if (b && n > b->arr.len) n = b->arr.len;
    const uint8_t *d = b ? b->arr.data : NULL;
    int rc;
    if (is_video_kind(c->kind)) rc = video_decode(c, d, n, a[3].j, a[4].i);
    else if (a[4].i & FLAG_CODEC_CONFIG) rc = audio_open(c, d, n, c->rate, c->channels) ? 0 : 2;   /* codec config */
    else rc = audio_decode(c, d, n, a[3].j);
    *ret = I(rc);
    return true;
}
/* nextFrame(h, info) -> a frame handle (0: none yet); info = { ptsUs, width, height, flags } */
NAT(M_nextFrame)
{
    (void)self;
    codec *c = C;
    pthread_mutex_lock(&c->lock);
    frame *f = c->ready;
    if (f) { c->ready = f->next; if (!c->ready) c->ready_tail = &c->ready; c->presented++; }
    pthread_mutex_unlock(&c->lock);
    if (!f) { *ret = J(0); return true; }
    int64_t *info = a[1].l ? (int64_t *)((jobj *)a[1].l)->arr.data : NULL;
    if (info) {
        CGRect r = CVImageBufferGetCleanRect(f->pb);
        int w = (int)r.size.width, h = (int)r.size.height;
        if (w <= 0 || h <= 0) { w = (int)CVPixelBufferGetWidth(f->pb); h = (int)CVPixelBufferGetHeight(f->pb); }
        info[0] = f->pts; info[1] = w; info[2] = h; info[3] = f->flags;
    }
    *ret = J((int64_t)(uintptr_t)f);
    return true;
}
/* nextPcm(h, info) -> 16-bit PCM bytes (null: none yet); info = { ptsUs, rate, channels } */
NAT(M_nextPcm)
{
    (void)self;
    codec *c = C;
    pthread_mutex_lock(&c->lock);
    pcm *p = c->pcms;
    if (p) { c->pcms = p->next; if (!c->pcms) c->pcm_tail = &c->pcms; }
    pthread_mutex_unlock(&c->lock);
    if (!p) { *ret = L(NULL); return true; }
    int64_t *info = a[1].l ? (int64_t *)((jobj *)a[1].l)->arr.data : NULL;
    if (info) { info[0] = p->pts; info[1] = c->rate; info[2] = c->channels; }
    jobj *arr = tl_jni_new_prim_array('B', (uint32_t)p->len);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, p->data, (size_t)p->len);
    free(p->data); free(p);
    *ret = L(arr);
    return true;
}
/* A decoded picture (32BGRA) into a Bitmap of its size (RGBA): shared with
 * the MediaPlayer bridge, whose frames come from AVPlayer. */
bool tl_media_render_pixelbuffer(void *pbv, jobj *bitmap)
{
    CVPixelBufferRef pb = pbv;
    tl_abitmap_info bi; void *px = NULL;
    if (!pb || !bitmap || tl_AndroidBitmap_getInfo(NULL, bitmap, &bi) || tl_AndroidBitmap_lockPixels(NULL, bitmap, &px) || !px) return false;
    CVPixelBufferLockBaseAddress(pb, kCVPixelBufferLock_ReadOnly);
    uint8_t *base = CVPixelBufferGetBaseAddress(pb);
    size_t stride = CVPixelBufferGetBytesPerRow(pb);
    CGRect r = CVImageBufferGetCleanRect(pb);
    size_t x0 = (size_t)r.origin.x, y0 = (size_t)r.origin.y;
    size_t w = bi.width, h = bi.height;
    if (w > CVPixelBufferGetWidth(pb) - x0) w = CVPixelBufferGetWidth(pb) - x0;
    if (h > CVPixelBufferGetHeight(pb) - y0) h = CVPixelBufferGetHeight(pb) - y0;
    bool ok = false;
    if (base) {
        vImage_Buffer s = { base + y0 * stride + x0 * 4, h, w, stride }, d = { px, h, w, bi.stride };
        const uint8_t map[4] = { 2, 1, 0, 3 };                     /* BGRA -> RGBA */
        ok = vImagePermuteChannels_ARGB8888(&s, &d, map, kvImageNoFlags) == kvImageNoError;
    }
    CVPixelBufferUnlockBaseAddress(pb, kCVPixelBufferLock_ReadOnly);
    return ok;
}
/* renderFrame(frame, bitmap): the frame's picture into a Bitmap of its size (RGBA) */
NAT(M_renderFrame)
{
    (void)self;
    frame *f = (frame *)(uintptr_t)a[0].j;
    *ret = Z(f && tl_media_render_pixelbuffer(f->pb, a[1].l));
    return true;
}
/* renderFrameYuv(frame, out): the frame as NV12 (COLOR_FormatYUV420SemiPlanar,
 * limited range, BT.709 for HD and BT.601 for SD) for a codec with no
 * Surface: ByteBuffer-mode apps read getOutputBuffer and got null before.
 * Returns bytes written. */
NAT(M_renderFrameYuv)
{
    (void)self;
    frame *f = (frame *)(uintptr_t)a[0].j;
    jobj *dst = a[1].l;
    if (!f || !dst) { *ret = I(0); return true; }
    CVPixelBufferLockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    uint8_t *base = CVPixelBufferGetBaseAddress(f->pb);
    size_t stride = CVPixelBufferGetBytesPerRow(f->pb);
    CGRect r = CVImageBufferGetCleanRect(f->pb);
    size_t x0 = (size_t)r.origin.x, y0 = (size_t)r.origin.y;
    size_t w = (size_t)r.size.width, h = (size_t)r.size.height;
    size_t cw = (w + 1) / 2, ch = (h + 1) / 2;
    size_t need = w * h + 2 * cw * ch;
    if (!base || (size_t)dst->arr.len < need) { CVPixelBufferUnlockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly); *ret = I(0); return true; }
    uint8_t *out = dst->arr.data;
    /* HD pictures are BT.709, SD BT.601: converting everything as 601
     * shifts reds and greens on exactly the content ByteBuffer-mode
     * players show most */
    bool hd = h > 576;
    int yr_c = hd ? 47 : 66, yg_c = hd ? 157 : 129, yb_c = hd ? 16 : 25;
    int ur_c = hd ? -26 : -38, ug_c = hd ? -87 : -74, ub_c = hd ? 112 : 112;
    int vr_c = hd ? 112 : 112, vg_c = hd ? -102 : -94, vb_c = hd ? -10 : -18;
    for (size_t y = 0; y < h; y++) {
        const uint8_t *row = base + (y0 + y) * stride + x0 * 4;
        uint8_t *yr = out + y * w;
        for (size_t x = 0; x < w; x++) {
            int b = row[x * 4], g = row[x * 4 + 1], rr = row[x * 4 + 2];
            int yy = (yr_c * rr + yg_c * g + yb_c * b + 128) >> 8;
            yr[x] = (uint8_t)(yy + 16);
        }
    }
    uint8_t *uv = out + w * h;
    for (size_t y = 0; y < ch; y++) {
        const uint8_t *row = base + (y0 + y * 2) * stride + x0 * 4;
        uint8_t *ur = uv + y * cw * 2;
        for (size_t x = 0; x < cw; x++) {
            const uint8_t *px = row + x * 8;
            int b = px[0], g = px[1], rr = px[2];
            int u = ((ur_c * rr + ug_c * g + ub_c * b + 128) >> 8) + 128;
            int v = ((vr_c * rr + vg_c * g + vb_c * b + 128) >> 8) + 128;
            ur[x * 2] = (uint8_t)(u < 0 ? 0 : u > 255 ? 255 : u);
            ur[x * 2 + 1] = (uint8_t)(v < 0 ? 0 : v > 255 ? 255 : v);
        }
    }
    CVPixelBufferUnlockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    *ret = I((int32_t)need);
    return true;
}
NAT(M_freeFrame) { (void)self; (void)ret; frame *f = (frame *)(uintptr_t)a[0].j; if (f) { CVPixelBufferRelease(f->pb); free(f); } return true; }
static void drop_outputs(codec *c)
{
    pthread_mutex_lock(&c->lock);
    for (frame *f = c->sorted, *n; f; f = n) { n = f->next; CVPixelBufferRelease(f->pb); free(f); }
    for (frame *f = c->ready, *n; f; f = n) { n = f->next; CVPixelBufferRelease(f->pb); free(f); }
    c->sorted = NULL; c->nsorted = 0; c->ready = NULL; c->ready_tail = &c->ready;
    for (pcm *p = c->pcms, *n; p; p = n) { n = p->next; free(p->data); free(p); }
    c->pcms = NULL; c->pcm_tail = &c->pcms;
    pthread_mutex_unlock(&c->lock);
}
NAT(M_flush)
{
    (void)self; (void)ret;
    codec *c = C;
    /* a flush is a seek: the reference pictures of the old position must
     * not decode the new one. VideoToolbox has no DPB-clear call, so the
     * session is rebuilt -- the same reset Android's flush promises. */
    if (c->vt) {
        session_drop(c);
        c->rebuilds++;
        if (!session_make(c)) tl_log_line("media: %s session not rebuilt after flush", kind_name(c->kind));
    }
    if (c->conv) {
        AudioConverterReset(c->conv);
        c->prime_left = 0;
        AudioConverterPrimeInfo pi; UInt32 sz = sizeof(pi);
        if (AudioConverterGetProperty(c->conv, kAudioConverterPropertyPrimeInfo, &sz, &pi) == noErr) c->prime_left = pi.leadingFrames;
    }
    drop_outputs(c);
    pthread_mutex_lock(&c->lock);
    c->donly_count = 0; c->donly_head = 0;
    c->newest_pts = 0; c->last_pts = 0; c->frame_dur_ema = 0; c->win_pts = 0;
    c->have_clock = false;
    pthread_mutex_unlock(&c->lock);
    return true;
}
NAT(M_destroy)
{
    (void)self; (void)ret;
    codec *c = C;
    if (!c) return true;
    session_drop(c);
    drop_outputs(c);
    if (c->fmt) CFRelease(c->fmt);
    if (c->conv) AudioConverterDispose(c->conv);
    free(c->vps.d); free(c->sps.d); free(c->pps.d); free(c->av1c.d); free(c->esds.d);
    if (is_video_kind(c->kind))
        tl_log_line("media: %s closed: submitted=%ld decoded=%ld presented=%ld gaps=%ld jitter=%ld failed=%ld rebuilds=%ld",
            kind_name(c->kind), c->submitted, c->decoded, c->presented, c->gaps, c->jitter, c->failed, c->rebuilds);
    else
        tl_log_line("media: %s closed: packets=%ld drift_corr=%ld max_drift=%lldus failed=%ld",
            kind_name(c->kind), c->decoded, c->drift_corr, (long long)c->max_drift, c->failed);
    pthread_mutex_destroy(&c->lock);
    free(c);
    return true;
}
NAT(M_size) { (void)self; codec *c = C; *ret = I(c->width << 16 | (c->height & 0xffff)); return true; }

static const struct { const char *name, *sig; dvm_native_fn fn; } k_media[] = {
    { "supported", "(Ljava/lang/String;)Z", M_supported },
    { "create", "(Ljava/lang/String;)J", M_create },
    { "configure", "(JIIII[B[B[B)Z", M_configure },
    { "decode", "(J[BIJI)I", M_decode },
    { "nextFrame", "(J[J)J", M_nextFrame },
    { "nextPcm", "(J[J)[B", M_nextPcm },
    { "renderFrame", "(JLandroid/graphics/Bitmap;)Z", M_renderFrame },
    { "renderFrameYuv", "(J[B)I", M_renderFrameYuv },
    { "freeFrame", "(J)V", M_freeFrame },
    { "flush", "(J)V", M_flush },
    { "destroy", "(J)V", M_destroy },
    { "size", "(J)I", M_size },
    { NULL, NULL, NULL },
};
dvm_native_fn tl_media_native(const char *name, const char *sig);
dvm_native_fn tl_media_native(const char *name, const char *sig)
{
    for (int i = 0; k_media[i].name; i++) if (!strcmp(k_media[i].name, name) && !strcmp(k_media[i].sig, sig)) return k_media[i].fn;
    return NULL;
}
