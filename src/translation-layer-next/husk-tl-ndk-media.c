/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * libmediandk's image surface and libcamera2ndk, for guest code that decodes
 * images or drives the camera from C (1.0.41):
 *
 *   - AImageDecoder over husk-tl-dvm-graphics.c's ImageIO decoder -- the same
 *     decoder BitmapFactory and Java's ImageDecoder use, EXIF orientation
 *     applied as Android's ImageDecoder applies it;
 *   - AImageReader/AImage: a bounded frame queue behind a reader ANativeWindow
 *     (husk-tl-bionic-ndk.c), fed by the camera sessions below, by AMediaCodec
 *     rendering into the window, and by ANativeWindow_lock/unlockAndPost;
 *   - ACamera (manager, device, capture requests and sessions) over the
 *     pooled AVCaptureSessions in husk-tl-dvm-camera.m, shared with the Java
 *     camera2 layer: preview frames arrive as 32BGRA pixel buffers and are
 *     converted into each output reader's format, stills come from the photo
 *     output as JPEG.
 *
 * Symbols are registered in tl_tab_ndk_media (husk-tl-bionic.c's table list);
 * libmediandk.so, libcamera2ndk.so and libjnigraphics.so are already system
 * libraries there, so a guest's DT_NEEDED on them resolves here by name.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-bionic.h"
#include "husk-tl-ndk-media.h"

#include <Accelerate/Accelerate.h>
#include <CoreFoundation/CoreFoundation.h>
#include <CoreGraphics/CoreGraphics.h>
#include <CoreVideo/CoreVideo.h>
#include <ImageIO/ImageIO.h>
#include <fcntl.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

/* ------------------------------------------------------------- constants */

enum { /* media_status_t */
    AMEDIA_OK = 0,
    AMEDIA_ERROR_UNKNOWN = -10000,
    AMEDIA_ERROR_INVALID_PARAMETER = -10004,
    AMEDIA_ERROR_INVALID_OPERATION = -10005,
    AMEDIA_IMGREADER_NO_BUFFER_AVAILABLE = -30001,
    AMEDIA_IMGREADER_MAX_IMAGES_ACQUIRED = -30002,
};
enum { /* camera_status_t */
    ACAMERA_OK = 0,
    ACAMERA_ERROR_INVALID_PARAMETER = -10001,
    ACAMERA_ERROR_CAMERA_DISCONNECTED = -10002,
    ACAMERA_ERROR_NOT_ENOUGH_MEMORY = -10003,
    ACAMERA_ERROR_METADATA_NOT_FOUND = -10004,
    ACAMERA_ERROR_CAMERA_DEVICE = -10005,
    ACAMERA_ERROR_SESSION_CLOSED = -10007,
    ACAMERA_ERROR_INVALID_OPERATION = -10008,
    ACAMERA_ERROR_STREAM_CONFIGURE_FAIL = -10009,
    ACAMERA_ERROR_PERMISSION_DENIED = -10013,
};
enum { /* AIMAGE_FORMATS */
    AFMT_RGBA_8888 = 0x1, AFMT_RGBX_8888 = 0x2, AFMT_RGB_888 = 0x3, AFMT_RGB_565 = 0x4,
    AFMT_RGBA_FP16 = 0x16, AFMT_RAW16 = 0x20, AFMT_PRIVATE = 0x22, AFMT_YUV_420_888 = 0x23,
    AFMT_RAW_PRIVATE = 0x24, AFMT_JPEG = 0x100, AFMT_DEPTH16 = 0x44363159,
    AFMT_Y8 = 0x20203859, AFMT_HEIC = 0x48454946,
};
enum { /* AndroidBitmapFormat */
    ABF_RGBA_8888 = 1, ABF_RGB_565 = 4, ABF_A_8 = 8, ABF_RGBA_F16 = 9, ABF_RGBA_1010102 = 10,
};
enum { /* AImageDecoder result codes */
    AID_SUCCESS = 0, AID_INCOMPLETE = -1, AID_ERROR = -2, AID_INVALID_CONVERSION = -3,
    AID_INVALID_SCALE = -4, AID_BAD_PARAMETER = -5, AID_INVALID_INPUT = -6,
    AID_SEEK_ERROR = -7, AID_INTERNAL_ERROR = -8, AID_UNSUPPORTED_FORMAT = -9,
    AID_FINISHED = -10, AID_INVALID_STATE = -11,
};
enum { /* capture templates */
    TEMPLATE_PREVIEW = 1, TEMPLATE_STILL_CAPTURE = 2, TEMPLATE_RECORD = 3,
    TEMPLATE_VIDEO_SNAPSHOT = 4, TEMPLATE_ZERO_SHUTTER_LAG = 5, TEMPLATE_MANUAL = 6,
};
/* metadata tags (section << 16 | offset), the ones this layer reads or writes */
enum {
    TAG_CONTROL_AE_AVAILABLE_MODES = 0x10001,
    TAG_CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES = 0x10002,
    TAG_CONTROL_AF_AVAILABLE_MODES = 0x10006,
    TAG_CONTROL_AWB_AVAILABLE_MODES = 0x1000A,
    TAG_CONTROL_AE_MODE = 0x10012,
    TAG_CONTROL_AE_STATE = 0x10014,
    TAG_CONTROL_AE_TARGET_FPS_RANGE = 0x10015,
    TAG_CONTROL_AF_MODE = 0x10016,
    TAG_CONTROL_AF_STATE = 0x10018,
    TAG_CONTROL_AWB_MODE = 0x1001B,
    TAG_CONTROL_AWB_STATE = 0x1001D,
    TAG_CONTROL_CAPTURE_INTENT = 0x1001E,
    TAG_CONTROL_MODE = 0x10020,
    TAG_CONTROL_ZOOM_RATIO = 0x10028,
    TAG_FLASH_MODE = 0x40000,
    TAG_FLASH_STATE = 0x40001,
    TAG_FLASH_INFO_AVAILABLE = 0x50000,
    TAG_JPEG_ORIENTATION = 0x70003,
    TAG_JPEG_QUALITY = 0x70004,
    TAG_JPEG_MAX_SIZE = 0x70008,
    TAG_LENS_FOCUS_DISTANCE = 0x80000,
    TAG_LENS_FACING = 0x80005,
    TAG_LENS_INFO_AVAILABLE_APERTURES = 0x90000,
    TAG_LENS_INFO_AVAILABLE_FOCAL_LENGTHS = 0x90002,
    TAG_LENS_INFO_MINIMUM_FOCUS_DISTANCE = 0x90006,
    TAG_REQUEST_PARTIAL_RESULT_COUNT = 0xC0005,
    TAG_REQUEST_AVAILABLE_CAPABILITIES = 0xC0006,
    TAG_SCALER_AVAILABLE_JPEG_SIZES = 0xD0002,
    TAG_SCALER_AVAILABLE_MAX_DIGITAL_ZOOM = 0xD0003,
    TAG_SCALER_AVAILABLE_STREAM_CONFIGURATIONS = 0xD0008,
    TAG_SCALER_AVAILABLE_MIN_FRAME_DURATIONS = 0xD0009,
    TAG_SCALER_AVAILABLE_STALL_DURATIONS = 0xD000A,
    TAG_SCALER_CROP_REGION = 0xD001B,
    TAG_SENSOR_EXPOSURE_TIME = 0xE0000,
    TAG_SENSOR_FRAME_DURATION = 0xE0001,
    TAG_SENSOR_SENSITIVITY = 0xE0002,
    TAG_SENSOR_MAX_ANALOG_SENSITIVITY = 0xE000D,
    TAG_SENSOR_ORIENTATION = 0xE000E,
    TAG_SENSOR_TIMESTAMP = 0xE0010,
    TAG_SENSOR_INFO_ACTIVE_ARRAY_SIZE = 0xF0000,
    TAG_SENSOR_INFO_EXPOSURE_TIME_RANGE = 0xF0002,
    TAG_SENSOR_INFO_MAX_FRAME_DURATION = 0xF0003,
    TAG_SENSOR_INFO_PHYSICAL_SIZE = 0xF0004,
    TAG_SENSOR_INFO_PIXEL_ARRAY_SIZE = 0xF0005,
    TAG_SENSOR_INFO_TIMESTAMP_SOURCE = 0xF0007,
    TAG_SENSOR_INFO_SENSITIVITY_RANGE = 0xF000A,
    TAG_STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES = 0x120000,
    TAG_INFO_SUPPORTED_HARDWARE_LEVEL = 0x150000,
    TAG_SYNC_MAX_LATENCY = 0x170000,
    TAG_SYNC_FRAME_NUMBER = 0x170001,
};
enum { MTYPE_BYTE = 0, MTYPE_INT32 = 1, MTYPE_FLOAT = 2, MTYPE_INT64 = 3, MTYPE_DOUBLE = 4, MTYPE_RATIONAL = 5 };

static int64_t mono_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec;
}
static uint8_t clamp8(int v) { return (uint8_t)(v < 0 ? 0 : v > 255 ? 255 : v); }

/* ------------------------------------------------------- pixel plumbing */

/* A 32BGRA pixel buffer (optionally a sub-rectangle of it) scaled to w x h
 * premultiplied RGBA, malloc'd. The camera's frames and the codec's frames
 * both arrive this way. */
static uint8_t *pb_to_rgba(void *pbv, int sx, int sy, int sw, int sh, int w, int h)
{
    CVPixelBufferRef pb = pbv;
    if (!pb || w <= 0 || h <= 0) return NULL;
    size_t pw = CVPixelBufferGetWidth(pb), ph = CVPixelBufferGetHeight(pb);
    if (sx < 0) sx = 0;
    if (sy < 0) sy = 0;
    if (sw <= 0 || sx + sw > (int)pw) sw = (int)pw - sx;
    if (sh <= 0 || sy + sh > (int)ph) sh = (int)ph - sy;
    if (sw <= 0 || sh <= 0) return NULL;
    uint8_t *out = malloc((size_t)w * h * 4);
    if (!out) return NULL;
    CVPixelBufferLockBaseAddress(pb, kCVPixelBufferLock_ReadOnly);
    uint8_t *base = CVPixelBufferGetBaseAddress(pb);
    size_t stride = CVPixelBufferGetBytesPerRow(pb);
    if (!base) { CVPixelBufferUnlockBaseAddress(pb, kCVPixelBufferLock_ReadOnly); free(out); return NULL; }
    vImage_Buffer s = { base + (size_t)sy * stride + (size_t)sx * 4, (vImagePixelCount)sh, (vImagePixelCount)sw, stride };
    vImage_Buffer d = { out, (vImagePixelCount)h, (vImagePixelCount)w, (size_t)w * 4 };
    vImageScale_ARGB8888(&s, &d, NULL, kvImageHighQualityResampling);
    const uint8_t perm[4] = { 2, 1, 0, 3 };   /* BGRA -> RGBA */
    vImagePermuteChannels_ARGB8888(&d, &d, perm, kvImageNoFlags);
    CVPixelBufferUnlockBaseAddress(pb, kCVPixelBufferLock_ReadOnly);
    return out;
}

/* Packed pixels of one of the lockable formats, as premultiplied RGBA. */
static uint8_t *packed_to_rgba(const void *pixels, int w, int h, int format)
{
    if (!pixels || w <= 0 || h <= 0) return NULL;
    uint8_t *out = malloc((size_t)w * h * 4);
    if (!out) return NULL;
    const uint8_t *p = pixels;
    for (size_t i = 0; i < (size_t)w * h; i++) {
        uint8_t *o = out + i * 4;
        switch (format) {
        case AFMT_RGBA_8888: memcpy(o, p + i * 4, 4); break;
        case AFMT_RGBX_8888: memcpy(o, p + i * 4, 3); o[3] = 255; break;
        case AFMT_RGB_888: memcpy(o, p + i * 3, 3); o[3] = 255; break;
        case AFMT_RGB_565: {
            uint16_t v = ((const uint16_t *)p)[i];
            o[0] = (uint8_t)(((v >> 11) & 31) * 255 / 31);
            o[1] = (uint8_t)(((v >> 5) & 63) * 255 / 63);
            o[2] = (uint8_t)((v & 31) * 255 / 31);
            o[3] = 255;
            break;
        }
        case AFMT_RGBA_FP16: {
            const uint16_t *f = (const uint16_t *)p + i * 4;
            for (int c = 0; c < 4; c++) {
                /* half -> float, then to a byte */
                uint32_t sign = (uint32_t)(f[c] >> 15) << 31;
                uint32_t exp = (f[c] >> 10) & 31, frac = f[c] & 1023;
                float v;
                if (exp == 0) v = frac * 5.9604645e-8f;
                else if (exp == 31) v = frac ? 0 : 1;
                else { uint32_t bits = sign | ((exp + 112) << 23) | (frac << 13); memcpy(&v, &bits, 4); }
                o[c] = clamp8((int)lrintf(v * 255.0f));
            }
            break;
        }
        default: free(out); return NULL;
        }
    }
    return out;
}

/* Premultiplied RGBA to an encoded still (JPEG, or HEIC when asked and the
 * encoder accepts it). Malloc'd; NULL on failure. */
static uint8_t *rgba_encode(const uint8_t *rgba, int w, int h, bool heic, size_t *out_len)
{
    CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    CGContextRef ctx = CGBitmapContextCreate((void *)rgba, (size_t)w, (size_t)h, 8, (size_t)w * 4, cs,
                                             kCGImageAlphaPremultipliedLast | kCGBitmapByteOrder32Big);
    CGColorSpaceRelease(cs);
    if (!ctx) return NULL;
    CGImageRef img = CGBitmapContextCreateImage(ctx);
    CGContextRelease(ctx);
    if (!img) return NULL;
    CFMutableDataRef data = CFDataCreateMutable(NULL, 0);
    CGImageDestinationRef dst = CGImageDestinationCreateWithData(data, heic ? CFSTR("public.heic") : CFSTR("public.jpeg"), 1, NULL);
    if (!dst && heic) dst = CGImageDestinationCreateWithData(data, CFSTR("public.jpeg"), 1, NULL);
    if (!dst) { CGImageRelease(img); CFRelease(data); return NULL; }
    float q = 0.9f;
    CFNumberRef qn = CFNumberCreate(NULL, kCFNumberFloatType, &q);
    const void *k[] = { kCGImageDestinationLossyCompressionQuality };
    const void *v[] = { qn };
    CFDictionaryRef props = CFDictionaryCreate(NULL, k, v, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CGImageDestinationAddImage(dst, img, props);
    bool ok = CGImageDestinationFinalize(dst);
    CFRelease(props);
    CFRelease(qn);
    CFRelease(dst);
    CGImageRelease(img);
    if (!ok || !CFDataGetLength(data)) { CFRelease(data); return NULL; }
    size_t n = (size_t)CFDataGetLength(data);
    uint8_t *out = malloc(n);
    if (out) { memcpy(out, CFDataGetBytePtr(data), n); if (out_len) *out_len = n; }
    CFRelease(data);
    return out;
}

/* ------------------------------------------------------------ AImageDecoder */

typedef struct {
    uint8_t *data;          /* owned copy of the encoded image */
    size_t len;
    int src_w, src_h;       /* stored size */
    int out_w, out_h;       /* oriented size (header info reports this) */
    int frame_count;
    int has_alpha;
    char mime[32];
    int format;             /* AndroidBitmapFormat */
    int target_w, target_h; /* 0: natural */
    bool has_crop;
    int crop_l, crop_t, crop_r, crop_b;
    bool unpremul;
    int frame;
} tl_decoder;

typedef struct { int32_t left, top, right, bottom; } tl_arect;

static int abf_bpp(int format)
{
    switch (format) {
    case ABF_RGBA_8888: return 4;
    case ABF_RGB_565: return 2;
    case ABF_A_8: return 1;
    case ABF_RGBA_F16: return 8;
    case ABF_RGBA_1010102: return 4;
    default: return 0;
    }
}

static void decoder_out_size(const tl_decoder *d, int *w, int *h)
{
    int sw = d->target_w > 0 ? d->target_w : d->out_w;
    int sh = d->target_h > 0 ? d->target_h : d->out_h;
    if (d->has_crop) { sw = d->crop_r - d->crop_l; sh = d->crop_b - d->crop_t; }
    *w = sw; *h = sh;
}

static int decoder_make(const uint8_t *data, size_t len, tl_decoder **out)
{
    if (!data || !len || !out) return AID_BAD_PARAMETER;
    int w = 0, h = 0, frames = 1, alpha = 0, orient = 0;
    char mime[32] = "";
    if (!tl_gfx_image_header(data, len, &w, &h, &frames, &alpha, &orient, mime, sizeof(mime)))
        return AID_UNSUPPORTED_FORMAT;
    tl_decoder *d = calloc(1, sizeof(*d));
    if (!d) return AID_INTERNAL_ERROR;
    d->data = malloc(len);
    if (!d->data) { free(d); return AID_INTERNAL_ERROR; }
    memcpy(d->data, data, len);
    d->len = len;
    d->src_w = w; d->src_h = h;
    bool swap = orient >= 5 && orient <= 8;
    d->out_w = swap ? h : w;
    d->out_h = swap ? w : h;
    d->frame_count = frames > 0 ? frames : 1;
    d->has_alpha = alpha;
    snprintf(d->mime, sizeof(d->mime), "%s", mime[0] ? mime : "image/*");
    d->format = ABF_RGBA_8888;
    *out = d;
    return AID_SUCCESS;
}

static int b_AImageDecoder_createFromBuffer(const void *buffer, size_t length, tl_decoder **out)
{
    return decoder_make(buffer, length, out);
}

static int b_AImageDecoder_createFromFd(int fd, tl_decoder **out)
{
    if (fd < 0 || !out) return AID_BAD_PARAMETER;
    off_t cur = lseek(fd, 0, SEEK_CUR);
    off_t end = lseek(fd, 0, SEEK_END);
    if (cur < 0 || end < cur) return AID_SEEK_ERROR;
    size_t n = (size_t)(end - cur);
    if (!n || n > (size_t)512 << 20) return AID_INVALID_INPUT;
    uint8_t *buf = malloc(n);
    if (!buf) return AID_INTERNAL_ERROR;
    size_t got = 0;
    while (got < n) {
        ssize_t r = pread(fd, buf + got, n - got, cur + (off_t)got);
        if (r <= 0) { free(buf); return AID_INVALID_INPUT; }
        got += (size_t)r;
    }
    int rc = decoder_make(buf, n, out);
    free(buf);
    return rc;
}

static int b_AImageDecoder_createFromAAsset(void *asset, tl_decoder **out)
{
    if (!asset || !out) return AID_BAD_PARAMETER;
    const void *(*get_buffer)(void *) = tl_bionic_find("AAsset_getBuffer");
    long (*get_length)(void *) = tl_bionic_find("AAsset_getLength");
    if (!get_buffer || !get_length) return AID_INTERNAL_ERROR;
    const void *buf = get_buffer(asset);
    long n = get_length(asset);
    if (!buf || n <= 0) return AID_INVALID_INPUT;
    return decoder_make(buf, (size_t)n, out);
}

static void b_AImageDecoder_delete(tl_decoder *d)
{
    if (!d) return;
    free(d->data);
    free(d);
}

static const tl_decoder *b_AImageDecoder_getHeaderInfo(const tl_decoder *d) { return d; }
static int32_t b_AImageDecoderHeaderInfo_getWidth(const tl_decoder *d) { return d ? d->out_w : 0; }
static int32_t b_AImageDecoderHeaderInfo_getHeight(const tl_decoder *d) { return d ? d->out_h : 0; }
static const char *b_AImageDecoderHeaderInfo_getMimeType(const tl_decoder *d) { return d ? d->mime : NULL; }
static int32_t b_AImageDecoderHeaderInfo_getColorSpace(const tl_decoder *d) { (void)d; return 142671872; /* ADATASPACE_SRGB */ }
static int32_t b_AImageDecoderHeaderInfo_getAndroidBitmapFormat(const tl_decoder *d) { (void)d; return ABF_RGBA_8888; }
static int32_t b_AImageDecoderHeaderInfo_getAlphaFlags(const tl_decoder *d)
{
    return d && d->has_alpha ? 1 /* ANDROID_BITMAP_FLAGS_ALPHA_PREMUL */ : 0 /* _OPAQUE */;
}

static int b_AImageDecoder_setAndroidBitmapFormat(tl_decoder *d, int32_t format)
{
    if (!d) return AID_BAD_PARAMETER;
    if (!abf_bpp(format)) return AID_INVALID_CONVERSION;
    d->format = format;
    return AID_SUCCESS;
}
static int b_AImageDecoder_setTargetSize(tl_decoder *d, int32_t w, int32_t h)
{
    if (!d || w <= 0 || h <= 0) return AID_BAD_PARAMETER;
    if ((int64_t)w * h > (1ll << 28)) return AID_INVALID_SCALE;
    d->target_w = w; d->target_h = h;
    return AID_SUCCESS;
}
static int b_AImageDecoder_setCrop(tl_decoder *d, tl_arect crop)
{
    if (!d) return AID_BAD_PARAMETER;
    int sw = d->target_w > 0 ? d->target_w : d->out_w;
    int sh = d->target_h > 0 ? d->target_h : d->out_h;
    if (crop.left < 0 || crop.top < 0 || crop.right > sw || crop.bottom > sh ||
        crop.right <= crop.left || crop.bottom <= crop.top)
        return AID_BAD_PARAMETER;
    d->has_crop = true;
    d->crop_l = crop.left; d->crop_t = crop.top; d->crop_r = crop.right; d->crop_b = crop.bottom;
    return AID_SUCCESS;
}
static int b_AImageDecoder_setUnpremultipliedRequired(tl_decoder *d, bool required)
{
    if (!d) return AID_BAD_PARAMETER;
    d->unpremul = required;
    return AID_SUCCESS;
}
static int b_AImageDecoder_setDataSpace(tl_decoder *d, int32_t data_space)
{
    (void)data_space;
    return d ? AID_SUCCESS : AID_BAD_PARAMETER;
}
static size_t b_AImageDecoder_getMinimumStride(const tl_decoder *d)
{
    if (!d) return 0;
    int w, h;
    decoder_out_size(d, &w, &h);
    return (size_t)w * (size_t)abf_bpp(d->format);
}

static uint16_t float_to_half(float v)
{
    uint32_t bits;
    memcpy(&bits, &v, 4);
    uint32_t sign = (bits >> 16) & 0x8000;
    int exp = (int)((bits >> 23) & 255) - 112;
    uint32_t frac = bits & 0x7fffff;
    if (exp <= 0) return (uint16_t)sign;
    if (exp >= 31) return (uint16_t)(sign | 0x7c00);
    return (uint16_t)(sign | ((uint32_t)exp << 10) | (frac >> 13));
}

static int b_AImageDecoder_decodeImage(tl_decoder *d, void *pixels, size_t stride, size_t size)
{
    if (!d || !pixels) return AID_BAD_PARAMETER;
    int bpp = abf_bpp(d->format);
    int ow, oh;
    decoder_out_size(d, &ow, &oh);
    size_t min_stride = (size_t)ow * (size_t)bpp;
    if (stride < min_stride || stride % (size_t)bpp != 0) return AID_BAD_PARAMETER;
    if (oh > 0 && size < stride * (size_t)(oh - 1) + min_stride) return AID_BAD_PARAMETER;
    int sw = d->target_w > 0 ? d->target_w : d->out_w;
    int sh = d->target_h > 0 ? d->target_h : d->out_h;
    uint8_t *rgba = NULL;
    int dw = 0, dh = 0;
    if (!tl_gfx_image_decode_rgba(d->data, d->len, d->frame, sw, sh, true, &rgba, &dw, &dh))
        return AID_ERROR;
    int cx = d->has_crop ? d->crop_l : 0, cy = d->has_crop ? d->crop_t : 0;
    for (int y = 0; y < oh; y++) {
        const uint8_t *row = rgba + ((size_t)(cy + y) * dw + cx) * 4;
        uint8_t *dst = (uint8_t *)pixels + (size_t)y * stride;
        for (int x = 0; x < ow; x++) {
            const uint8_t *p = row + (size_t)x * 4;
            uint32_t r = p[0], g = p[1], b = p[2], a = p[3];
            if (d->unpremul && a && a != 255) {
                r = (r * 255 + a / 2) / a; g = (g * 255 + a / 2) / a; b = (b * 255 + a / 2) / a;
                if (r > 255) r = 255;
                if (g > 255) g = 255;
                if (b > 255) b = 255;
            }
            switch (d->format) {
            case ABF_RGBA_8888:
                dst[x * 4] = (uint8_t)r; dst[x * 4 + 1] = (uint8_t)g; dst[x * 4 + 2] = (uint8_t)b; dst[x * 4 + 3] = (uint8_t)a;
                break;
            case ABF_RGB_565:
                ((uint16_t *)dst)[x] = (uint16_t)(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
                break;
            case ABF_A_8:
                dst[x] = (uint8_t)a;
                break;
            case ABF_RGBA_F16: {
                uint16_t *f = (uint16_t *)dst + x * 4;
                f[0] = float_to_half(r / 255.0f); f[1] = float_to_half(g / 255.0f);
                f[2] = float_to_half(b / 255.0f); f[3] = float_to_half(a / 255.0f);
                break;
            }
            case ABF_RGBA_1010102:
                ((uint32_t *)dst)[x] = ((r * 1023 / 255) << 22) | ((g * 1023 / 255) << 12) | ((b * 1023 / 255) << 2) | (a >> 6);
                break;
            }
        }
    }
    free(rgba);
    return AID_SUCCESS;
}

static bool b_AImageDecoder_isAnimated(const tl_decoder *d) { return d && d->frame_count > 1; }
static int b_AImageDecoder_advanceFrame(tl_decoder *d)
{
    if (!d) return AID_BAD_PARAMETER;
    if (d->frame + 1 >= d->frame_count) return AID_FINISHED;
    d->frame++;
    return AID_SUCCESS;
}
static int b_AImageDecoder_rewind(tl_decoder *d)
{
    if (!d) return AID_BAD_PARAMETER;
    d->frame = 0;
    return AID_SUCCESS;
}
static int b_AImageDecoder_getRepeatCount(const tl_decoder *d)
{
    return d && d->frame_count > 1 ? INT32_MAX /* ANDROID_IMAGE_DECODER_INFINITE */ : 0;
}
static const char *b_AImageDecoder_resultToString(int result)
{
    switch (result) {
    case AID_SUCCESS: return "ANDROID_IMAGE_DECODER_SUCCESS";
    case AID_INCOMPLETE: return "ANDROID_IMAGE_DECODER_INCOMPLETE";
    case AID_ERROR: return "ANDROID_IMAGE_DECODER_ERROR";
    case AID_INVALID_CONVERSION: return "ANDROID_IMAGE_DECODER_INVALID_CONVERSION";
    case AID_INVALID_SCALE: return "ANDROID_IMAGE_DECODER_INVALID_SCALE";
    case AID_BAD_PARAMETER: return "ANDROID_IMAGE_DECODER_BAD_PARAMETER";
    case AID_INVALID_INPUT: return "ANDROID_IMAGE_DECODER_INVALID_INPUT";
    case AID_SEEK_ERROR: return "ANDROID_IMAGE_DECODER_SEEK_ERROR";
    case AID_INTERNAL_ERROR: return "ANDROID_IMAGE_DECODER_INTERNAL_ERROR";
    case AID_UNSUPPORTED_FORMAT: return "ANDROID_IMAGE_DECODER_UNSUPPORTED_FORMAT";
    case AID_FINISHED: return "ANDROID_IMAGE_DECODER_FINISHED";
    case AID_INVALID_STATE: return "ANDROID_IMAGE_DECODER_INVALID_STATE";
    default: return NULL;
    }
}

typedef struct { int64_t duration_ns; int32_t alpha_flags; } tl_frame_info;
static tl_frame_info *b_AImageDecoder_createFrameInfo(void) { return calloc(1, sizeof(tl_frame_info)); }
static void b_AImageDecoder_deleteFrameInfo(tl_frame_info *fi) { free(fi); }
static int b_AImageDecoder_getFrameInfo(tl_decoder *d, tl_frame_info *fi)
{
    if (!d || !fi) return AID_BAD_PARAMETER;
    fi->duration_ns = tl_gfx_image_frame_duration_ns(d->data, d->len, d->frame);
    fi->alpha_flags = b_AImageDecoderHeaderInfo_getAlphaFlags(d);
    return AID_SUCCESS;
}
static int64_t b_AImageDecoderFrameInfo_getDurationNs(const tl_frame_info *fi) { return fi ? fi->duration_ns : 0; }
static int32_t b_AImageDecoderFrameInfo_getAlphaFlags(const tl_frame_info *fi) { return fi ? fi->alpha_flags : 0; }

/* ------------------------------------------------------------ AImageReader */

typedef struct tl_reader tl_reader;
typedef struct tl_image {
    tl_reader *reader;
    int w, h, format;
    int64_t timestamp_ns;
    int nplanes;
    struct { uint8_t *data; int len; int row_stride; int pixel_stride; } planes[3];
    struct tl_image *next;
} tl_image;

struct tl_reader {
    atomic_int refs;
    int w, h, format, max_images;
    uint64_t usage;
    int32_t data_space;
    void *window;                       /* the reader's ANativeWindow (one reference) */
    pthread_mutex_t mu;
    tl_image *head, *tail;
    int queued, acquired;
    bool closed;
    void *listener_ctx;
    void (*listener_cb)(void *, tl_reader *);
};

static void image_free(tl_image *img)
{
    if (!img) return;
    for (int i = 0; i < 3; i++) free(img->planes[i].data);
    free(img);
}

static void reader_unref(tl_reader *r)
{
    if (!r) return;
    if (atomic_fetch_sub(&r->refs, 1) != 1) return;
    tl_image *img = r->head;
    while (img) { tl_image *n = img->next; image_free(img); img = n; }
    pthread_mutex_destroy(&r->mu);
    free(r);
}
static void reader_ref(tl_reader *r) { if (r) atomic_fetch_add(&r->refs, 1); }

/* YUV_420_888 planes (BT.601 limited, planar -- the same conversion the Java
 * ImageReader's frames use) from premultiplied RGBA of the reader's size. */
static tl_image *image_from_rgba(tl_reader *r, const uint8_t *rgba, int64_t pts_ns)
{
    int w = r->w, h = r->h;
    tl_image *img = calloc(1, sizeof(*img));
    if (!img) return NULL;
    img->reader = r;
    img->w = w; img->h = h; img->format = r->format; img->timestamp_ns = pts_ns;
    switch (r->format) {
    case AFMT_YUV_420_888: case AFMT_PRIVATE: case AFMT_RAW_PRIVATE: default: {
        int cw = (w + 1) / 2, ch = (h + 1) / 2;
        img->nplanes = 3;
        img->planes[0].data = malloc((size_t)w * h);
        img->planes[1].data = malloc((size_t)cw * ch);
        img->planes[2].data = malloc((size_t)cw * ch);
        if (!img->planes[0].data || !img->planes[1].data || !img->planes[2].data) { image_free(img); return NULL; }
        img->planes[0].len = w * h; img->planes[0].row_stride = w; img->planes[0].pixel_stride = 1;
        img->planes[1].len = cw * ch; img->planes[1].row_stride = cw; img->planes[1].pixel_stride = 1;
        img->planes[2].len = cw * ch; img->planes[2].row_stride = cw; img->planes[2].pixel_stride = 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                const uint8_t *p = rgba + ((size_t)y * w + x) * 4;
                int rr = p[0], gg = p[1], bb = p[2];
                img->planes[0].data[y * w + x] = clamp8(((66 * rr + 129 * gg + 25 * bb + 128) >> 8) + 16);
                if ((y & 1) == 0 && (x & 1) == 0) {
                    int ci = (y / 2) * cw + x / 2;
                    img->planes[1].data[ci] = clamp8(((-38 * rr - 74 * gg + 112 * bb + 128) >> 8) + 128);
                    img->planes[2].data[ci] = clamp8(((112 * rr - 94 * gg - 18 * bb + 128) >> 8) + 128);
                }
            }
        }
        break;
    }
    case AFMT_RGBA_8888: case AFMT_RGBX_8888:
        img->nplanes = 1;
        img->planes[0].data = malloc((size_t)w * h * 4);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        memcpy(img->planes[0].data, rgba, (size_t)w * h * 4);
        if (r->format == AFMT_RGBX_8888)
            for (size_t i = 3; i < (size_t)w * h * 4; i += 4) img->planes[0].data[i] = 255;
        img->planes[0].len = w * h * 4; img->planes[0].row_stride = w * 4; img->planes[0].pixel_stride = 4;
        break;
    case AFMT_RGB_888:
        img->nplanes = 1;
        img->planes[0].data = malloc((size_t)w * h * 3);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        for (size_t i = 0; i < (size_t)w * h; i++) memcpy(img->planes[0].data + i * 3, rgba + i * 4, 3);
        img->planes[0].len = w * h * 3; img->planes[0].row_stride = w * 3; img->planes[0].pixel_stride = 3;
        break;
    case AFMT_RGB_565:
        img->nplanes = 1;
        img->planes[0].data = malloc((size_t)w * h * 2);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        for (size_t i = 0; i < (size_t)w * h; i++) {
            const uint8_t *p = rgba + i * 4;
            ((uint16_t *)img->planes[0].data)[i] = (uint16_t)(((p[0] >> 3) << 11) | ((p[1] >> 2) << 5) | (p[2] >> 3));
        }
        img->planes[0].len = w * h * 2; img->planes[0].row_stride = w * 2; img->planes[0].pixel_stride = 2;
        break;
    case AFMT_RGBA_FP16:
        img->nplanes = 1;
        img->planes[0].data = malloc((size_t)w * h * 8);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        for (size_t i = 0; i < (size_t)w * h * 4; i++)
            ((uint16_t *)img->planes[0].data)[i] = float_to_half(rgba[i] / 255.0f);
        img->planes[0].len = w * h * 8; img->planes[0].row_stride = w * 8; img->planes[0].pixel_stride = 8;
        break;
    case AFMT_JPEG: case AFMT_HEIC: {
        size_t n = 0;
        uint8_t *enc = rgba_encode(rgba, w, h, r->format == AFMT_HEIC, &n);
        if (!enc) { image_free(img); return NULL; }
        img->nplanes = 1;
        img->planes[0].data = enc;
        img->planes[0].len = (int)n; img->planes[0].row_stride = (int)n; img->planes[0].pixel_stride = 1;
        break;
    }
    case AFMT_Y8:
        img->nplanes = 1;
        img->planes[0].data = malloc((size_t)w * h);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        for (size_t i = 0; i < (size_t)w * h; i++) {
            const uint8_t *p = rgba + i * 4;
            img->planes[0].data[i] = clamp8(((66 * p[0] + 129 * p[1] + 25 * p[2] + 128) >> 8) + 16);
        }
        img->planes[0].len = w * h; img->planes[0].row_stride = w; img->planes[0].pixel_stride = 1;
        break;
    case AFMT_RAW16: case AFMT_DEPTH16:
        img->nplanes = 1;
        img->planes[0].data = calloc((size_t)w * h, 2);
        if (!img->planes[0].data) { image_free(img); return NULL; }
        if (r->format == AFMT_RAW16)
            for (size_t i = 0; i < (size_t)w * h; i++) {
                const uint8_t *p = rgba + i * 4;
                ((uint16_t *)img->planes[0].data)[i] = (uint16_t)(clamp8(((66 * p[0] + 129 * p[1] + 25 * p[2] + 128) >> 8) + 16) << 8);
            }
        img->planes[0].len = w * h * 2; img->planes[0].row_stride = w * 2; img->planes[0].pixel_stride = 2;
        break;
    }
    return img;
}

static tl_image *image_from_encoded(tl_reader *r, const uint8_t *bytes, size_t n, int w, int h, int64_t pts_ns)
{
    tl_image *img = calloc(1, sizeof(*img));
    if (!img) return NULL;
    img->reader = r;
    img->w = w > 0 ? w : r->w;
    img->h = h > 0 ? h : r->h;
    img->format = r->format;
    img->timestamp_ns = pts_ns;
    img->nplanes = 1;
    img->planes[0].data = malloc(n ? n : 1);
    if (!img->planes[0].data) { image_free(img); return NULL; }
    memcpy(img->planes[0].data, bytes, n);
    img->planes[0].len = (int)n;
    img->planes[0].row_stride = (int)n;
    img->planes[0].pixel_stride = 1;
    return img;
}

/* Queue an image for the guest, dropping the oldest queued frame when the
 * reader is full (as the Java reader does) and dropping the new frame when
 * every buffer is acquired. The listener fires outside the lock. */
static void reader_offer(tl_reader *r, tl_image *img)
{
    if (!r || !img) { image_free(img); return; }
    void (*cb)(void *, tl_reader *) = NULL;
    void *ctx = NULL;
    pthread_mutex_lock(&r->mu);
    if (r->closed) { pthread_mutex_unlock(&r->mu); image_free(img); return; }
    while (r->queued + r->acquired >= r->max_images && r->head) {
        tl_image *old = r->head;
        r->head = old->next;
        if (!r->head) r->tail = NULL;
        r->queued--;
        image_free(old);
    }
    if (r->queued + r->acquired >= r->max_images) { pthread_mutex_unlock(&r->mu); image_free(img); return; }
    img->next = NULL;
    if (r->tail) r->tail->next = img; else r->head = img;
    r->tail = img;
    r->queued++;
    cb = r->listener_cb;
    ctx = r->listener_ctx;
    pthread_mutex_unlock(&r->mu);
    if (cb) cb(ctx, r);
}

void tl_ndkmedia_offer_pixelbuffer(void *reader_v, void *pixel_buffer, int64_t pts_ns)
{
    tl_reader *r = reader_v;
    if (!r || !pixel_buffer) return;
    reader_ref(r);
    uint8_t *rgba = pb_to_rgba(pixel_buffer, 0, 0, 0, 0, r->w, r->h);
    if (rgba) {
        reader_offer(r, image_from_rgba(r, rgba, pts_ns));
        free(rgba);
    }
    reader_unref(r);
}

void tl_ndkmedia_offer_packed(void *reader_v, const void *pixels, int w, int h, int format, int64_t pts_ns)
{
    tl_reader *r = reader_v;
    if (!r || !pixels) return;
    reader_ref(r);
    uint8_t *rgba = packed_to_rgba(pixels, w, h, format);
    if (rgba) {
        if (w != r->w || h != r->h) {
            /* rescale through a pixel buffer would need one; nearest-sample instead */
            uint8_t *scaled = malloc((size_t)r->w * r->h * 4);
            if (scaled) {
                for (int y = 0; y < r->h; y++)
                    for (int x = 0; x < r->w; x++)
                        memcpy(scaled + ((size_t)y * r->w + x) * 4,
                               rgba + ((size_t)(y * h / r->h) * w + (x * w / r->w)) * 4, 4);
                free(rgba);
                rgba = scaled;
            }
        }
        reader_offer(r, image_from_rgba(r, rgba, pts_ns));
        free(rgba);
    }
    reader_unref(r);
}

static int reader_make(int32_t w, int32_t h, int32_t format, uint64_t usage, int32_t data_space,
                       int32_t max_images, tl_reader **out)
{
    if (!out || w <= 0 || h <= 0 || max_images <= 0 || format <= 0) return AMEDIA_ERROR_INVALID_PARAMETER;
    if ((int64_t)w * h > (1ll << 28)) return AMEDIA_ERROR_INVALID_PARAMETER;
    tl_reader *r = calloc(1, sizeof(*r));
    if (!r) return AMEDIA_ERROR_UNKNOWN;
    atomic_store(&r->refs, 1);
    r->w = w; r->h = h; r->format = format; r->max_images = max_images;
    r->usage = usage; r->data_space = data_space;
    pthread_mutex_init(&r->mu, NULL);
    r->window = tl_nwindow_new_reader(w, h, format, r);
    if (!r->window) { pthread_mutex_destroy(&r->mu); free(r); return AMEDIA_ERROR_UNKNOWN; }
    *out = r;
    tl_log_line("ndk-media: AImageReader %dx%d format %#x max %d", w, h, format, max_images);
    return AMEDIA_OK;
}

static int b_AImageReader_new(int32_t w, int32_t h, int32_t format, int32_t max_images, tl_reader **out)
{
    return reader_make(w, h, format, 0, 0, max_images, out);
}
static int b_AImageReader_newWithUsage(int32_t w, int32_t h, int32_t format, uint64_t usage, int32_t max_images, tl_reader **out)
{
    return reader_make(w, h, format, usage, 0, max_images, out);
}
/* AImageReader_newWithDataSpace takes an AHardwareBuffer format in place of
 * the AImage format (API 34). The two numbering spaces coincide for the
 * packed/YUV formats; BLOB is the JPEG carrier and the depth family maps
 * onto AImage's DEPTH16. */
static int32_t aimage_format_of_ahb(uint32_t ahb_format)
{
    switch (ahb_format) {
    case 0x21: return AFMT_JPEG;              /* BLOB */
    case 0x30: case 0x31: case 0x32: case 0x33: case 0x34: return AFMT_DEPTH16;
    case 0x35: return AFMT_Y8;                /* STENCIL8 */
    case 0x32315659: return AFMT_YUV_420_888; /* YV12 */
    default: return (int32_t)ahb_format;
    }
}
static int b_AImageReader_newWithDataSpace(int32_t w, int32_t h, uint64_t usage, int32_t max_images,
                                           uint32_t hardware_buffer_format, int32_t data_space, tl_reader **out)
{
    return reader_make(w, h, aimage_format_of_ahb(hardware_buffer_format), usage, data_space, max_images, out);
}
static int b_AImageReader_getFormat(const tl_reader *r, int32_t *format)
{
    if (!r || !format) return AMEDIA_ERROR_INVALID_PARAMETER;
    *format = r->format;
    return AMEDIA_OK;
}
static int b_AImageReader_getWidth(const tl_reader *r, int32_t *width)
{
    if (!r || !width) return AMEDIA_ERROR_INVALID_PARAMETER;
    *width = r->w;
    return AMEDIA_OK;
}
static int b_AImageReader_getHeight(const tl_reader *r, int32_t *height)
{
    if (!r || !height) return AMEDIA_ERROR_INVALID_PARAMETER;
    *height = r->h;
    return AMEDIA_OK;
}
static int b_AImageReader_getMaxImages(const tl_reader *r, int32_t *max_images)
{
    if (!r || !max_images) return AMEDIA_ERROR_INVALID_PARAMETER;
    *max_images = r->max_images;
    return AMEDIA_OK;
}
static int b_AImageReader_getWindowNativeHandle(tl_reader *r, void **handle)
{
    (void)r;
    if (handle) *handle = NULL;
    return AMEDIA_ERROR_INVALID_OPERATION;   /* no native_handle plumbing here */
}

static void b_AImageReader_delete(tl_reader *r)
{
    if (!r) return;
    pthread_mutex_lock(&r->mu);
    r->closed = true;
    r->listener_cb = NULL;
    pthread_mutex_unlock(&r->mu);
    if (r->window) {
        tl_nwindow_set_reader(r->window, NULL);
        tl_nwindow_release_ref(r->window);
        r->window = NULL;
    }
    reader_unref(r);
}

static int b_AImageReader_getWindow(tl_reader *r, void **window)
{
    if (!r || !window) return AMEDIA_ERROR_INVALID_PARAMETER;
    tl_nwindow_acquire_ref(r->window);
    *window = r->window;
    return AMEDIA_OK;
}

typedef struct { void *context; void (*on_image_available)(void *, tl_reader *); } tl_image_listener;
static int b_AImageReader_setImageListener(tl_reader *r, const tl_image_listener *listener)
{
    if (!r) return AMEDIA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&r->mu);
    r->listener_ctx = listener ? listener->context : NULL;
    r->listener_cb = listener ? listener->on_image_available : NULL;
    pthread_mutex_unlock(&r->mu);
    return AMEDIA_OK;
}

static int reader_acquire(tl_reader *r, tl_image **out, bool latest)
{
    if (!r || !out) return AMEDIA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&r->mu);
    if (r->acquired >= r->max_images) { pthread_mutex_unlock(&r->mu); return AMEDIA_IMGREADER_MAX_IMAGES_ACQUIRED; }
    tl_image *img = NULL;
    if (latest) {
        while (r->head) {
            img = r->head;
            r->head = img->next;
            r->queued--;
            if (r->head) image_free(img);
        }
        r->tail = NULL;
    } else if (r->head) {
        img = r->head;
        r->head = img->next;
        if (!r->head) r->tail = NULL;
        r->queued--;
    }
    if (!img) { pthread_mutex_unlock(&r->mu); return AMEDIA_IMGREADER_NO_BUFFER_AVAILABLE; }
    img->next = NULL;
    r->acquired++;
    reader_ref(r);
    pthread_mutex_unlock(&r->mu);
    *out = img;
    return AMEDIA_OK;
}
static int b_AImageReader_acquireNextImage(tl_reader *r, tl_image **out) { return reader_acquire(r, out, false); }
static int b_AImageReader_acquireLatestImage(tl_reader *r, tl_image **out) { return reader_acquire(r, out, true); }

static void b_AImage_delete(tl_image *img)
{
    if (!img) return;
    tl_reader *r = img->reader;
    if (r) {
        pthread_mutex_lock(&r->mu);
        if (r->acquired > 0) r->acquired--;
        pthread_mutex_unlock(&r->mu);
    }
    image_free(img);
    reader_unref(r);
}
static int b_AImage_getWidth(const tl_image *img, int32_t *w) { if (!img || !w) return AMEDIA_ERROR_INVALID_PARAMETER; *w = img->w; return AMEDIA_OK; }
static int b_AImage_getHeight(const tl_image *img, int32_t *h) { if (!img || !h) return AMEDIA_ERROR_INVALID_PARAMETER; *h = img->h; return AMEDIA_OK; }
static int b_AImage_getFormat(const tl_image *img, int32_t *f) { if (!img || !f) return AMEDIA_ERROR_INVALID_PARAMETER; *f = img->format; return AMEDIA_OK; }
static int b_AImage_getTimestamp(const tl_image *img, int64_t *ts) { if (!img || !ts) return AMEDIA_ERROR_INVALID_PARAMETER; *ts = img->timestamp_ns; return AMEDIA_OK; }
static int b_AImage_getDataSpace(const tl_image *img, int32_t *ds) { if (!img || !ds) return AMEDIA_ERROR_INVALID_PARAMETER; *ds = img->reader ? img->reader->data_space : 0; return AMEDIA_OK; }
static int b_AImage_getNumberOfPlanes(const tl_image *img, int32_t *n) { if (!img || !n) return AMEDIA_ERROR_INVALID_PARAMETER; *n = img->nplanes; return AMEDIA_OK; }
static int b_AImage_getPlaneData(const tl_image *img, int plane, uint8_t **data, int *len)
{
    if (!img || !data || !len || plane < 0 || plane >= img->nplanes) return AMEDIA_ERROR_INVALID_PARAMETER;
    *data = img->planes[plane].data;
    *len = img->planes[plane].len;
    return AMEDIA_OK;
}
static int b_AImage_getPlaneRowStride(const tl_image *img, int plane, int32_t *stride)
{
    if (!img || !stride || plane < 0 || plane >= img->nplanes) return AMEDIA_ERROR_INVALID_PARAMETER;
    *stride = img->planes[plane].row_stride;
    return AMEDIA_OK;
}
static int b_AImage_getPlanePixelStride(const tl_image *img, int plane, int32_t *stride)
{
    if (!img || !stride || plane < 0 || plane >= img->nplanes) return AMEDIA_ERROR_INVALID_PARAMETER;
    *stride = img->planes[plane].pixel_stride;
    return AMEDIA_OK;
}
typedef struct { int32_t left, top, right, bottom; } tl_crop_rect;
static int b_AImage_getCropRect(const tl_image *img, tl_crop_rect *rect)
{
    if (!img || !rect) return AMEDIA_ERROR_INVALID_PARAMETER;
    rect->left = 0; rect->top = 0; rect->right = img->w; rect->bottom = img->h;
    return AMEDIA_OK;
}
static int b_AImage_getHardwareBuffer(const tl_image *img, void **buffer)
{
    (void)img;
    if (buffer) *buffer = NULL;
    return AMEDIA_ERROR_INVALID_OPERATION;   /* no AHardwareBuffer surface here; CPU planes are the access path */
}

/* ------------------------------------------------------- metadata store */

typedef struct {
    uint32_t tag;
    uint8_t type;
    uint32_t count;
    void *data;             /* owned */
} tl_meta_entry;

typedef struct {
    tl_meta_entry *entries;
    int n, cap;
    uint32_t *tags;
    atomic_int refs;
} tl_metadata;

typedef struct {
    uint32_t tag;
    uint8_t type;
    uint32_t count;
    union { const uint8_t *u8; const int32_t *i32; const float *f; const int64_t *i64; const double *d; const void *r; } data;
} tl_const_entry;

static tl_metadata *metadata_new(void)
{
    tl_metadata *m = calloc(1, sizeof(*m));
    if (m) atomic_store(&m->refs, 1);
    return m;
}
static void metadata_free(tl_metadata *m)
{
    if (!m) return;
    if (atomic_fetch_sub(&m->refs, 1) != 1) return;
    for (int i = 0; i < m->n; i++) free(m->entries[i].data);
    free(m->entries);
    free(m->tags);
    free(m);
}
static size_t meta_type_size(uint8_t type)
{
    switch (type) {
    case MTYPE_BYTE: return 1;
    case MTYPE_INT32: case MTYPE_FLOAT: return 4;
    case MTYPE_INT64: case MTYPE_DOUBLE: case MTYPE_RATIONAL: return 8;
    default: return 1;
    }
}
static void metadata_set(tl_metadata *m, uint32_t tag, uint8_t type, uint32_t count, const void *data)
{
    if (!m || !data || !count) return;
    tl_meta_entry *e = NULL;
    for (int i = 0; i < m->n; i++) if (m->entries[i].tag == tag) { e = &m->entries[i]; break; }
    if (!e) {
        if (m->n == m->cap) {
            m->cap = m->cap ? m->cap * 2 : 16;
            m->entries = realloc(m->entries, (size_t)m->cap * sizeof(*m->entries));
            if (!m->entries) { m->n = m->cap = 0; return; }
        }
        e = &m->entries[m->n++];
        e->data = NULL;
    }
    free(e->data);
    size_t bytes = meta_type_size(type) * count;
    e->data = malloc(bytes);
    if (e->data) memcpy(e->data, data, bytes);
    e->tag = tag; e->type = type; e->count = count;
    free(m->tags); m->tags = NULL;
}
static const tl_meta_entry *metadata_find(const tl_metadata *m, uint32_t tag)
{
    if (!m) return NULL;
    for (int i = 0; i < m->n; i++) if (m->entries[i].tag == tag) return &m->entries[i];
    return NULL;
}
static int metadata_get_entry(const tl_metadata *m, uint32_t tag, tl_const_entry *out)
{
    if (!m || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    const tl_meta_entry *e = metadata_find(m, tag);
    if (!e) return ACAMERA_ERROR_METADATA_NOT_FOUND;
    out->tag = e->tag;
    out->type = e->type;
    out->count = e->count;
    out->data.u8 = e->data;
    return ACAMERA_OK;
}
static void meta_u8(tl_metadata *m, uint32_t tag, const uint8_t *v, uint32_t n) { metadata_set(m, tag, MTYPE_BYTE, n, v); }
static void meta_i32(tl_metadata *m, uint32_t tag, const int32_t *v, uint32_t n) { metadata_set(m, tag, MTYPE_INT32, n, v); }
static void meta_i64(tl_metadata *m, uint32_t tag, const int64_t *v, uint32_t n) { metadata_set(m, tag, MTYPE_INT64, n, v); }
static void meta_f(tl_metadata *m, uint32_t tag, const float *v, uint32_t n) { metadata_set(m, tag, MTYPE_FLOAT, n, v); }

static int b_ACameraMetadata_getConstEntry(const tl_metadata *m, uint32_t tag, tl_const_entry *out)
{
    return metadata_get_entry(m, tag, out);
}
static int b_ACameraMetadata_getAllTags(tl_metadata *m, int32_t *num_tags, const uint32_t **tags)
{
    if (!m || !num_tags || !tags) return ACAMERA_ERROR_INVALID_PARAMETER;
    if (!m->tags) {
        m->tags = malloc(sizeof(uint32_t) * (size_t)(m->n ? m->n : 1));
        for (int i = 0; i < m->n; i++) m->tags[i] = m->entries[i].tag;
    }
    *num_tags = m->n;
    *tags = m->tags;
    return ACAMERA_OK;
}
static void b_ACameraMetadata_free(tl_metadata *m) { metadata_free(m); }

/* The characteristics of one camera, from the bridge's device facts. Stream
 * configurations cover the formats this layer can produce (YUV_420_888, JPEG,
 * RGBA_8888, PRIVATE) at every size the device reports. */
static tl_metadata *characteristics_for(const char *id)
{
    tl_cam_info info;
    if (!tl_cam_bridge_info(id, &info)) return NULL;
    tl_metadata *m = metadata_new();
    if (!m) return NULL;
    uint8_t facing = info.facing == 0 ? 0 /* FRONT */ : 1 /* BACK */;
    meta_u8(m, TAG_LENS_FACING, &facing, 1);
    int32_t orient = info.sensor_orientation;
    meta_i32(m, TAG_SENSOR_ORIENTATION, &orient, 1);
    int32_t pixel_array[2] = { info.max_w, info.max_h };
    meta_i32(m, TAG_SENSOR_INFO_PIXEL_ARRAY_SIZE, pixel_array, 2);
    int32_t active[4] = { 0, 0, info.max_w, info.max_h };
    meta_i32(m, TAG_SENSOR_INFO_ACTIVE_ARRAY_SIZE, active, 4);
    float phys[2] = { info.max_w * 0.00112f, info.max_h * 0.00112f };
    meta_f(m, TAG_SENSOR_INFO_PHYSICAL_SIZE, phys, 2);
    uint8_t ts_source = 1;   /* REALTIME: frame timestamps are the host clock */
    meta_u8(m, TAG_SENSOR_INFO_TIMESTAMP_SOURCE, &ts_source, 1);
    int64_t exp_range[2] = { 100000, 1000000000ll };
    meta_i64(m, TAG_SENSOR_INFO_EXPOSURE_TIME_RANGE, exp_range, 2);
    int64_t max_frame_dur = 1000000000ll;
    meta_i64(m, TAG_SENSOR_INFO_MAX_FRAME_DURATION, &max_frame_dur, 1);
    int32_t sens_range[2] = { 100, 3200 };
    meta_i32(m, TAG_SENSOR_INFO_SENSITIVITY_RANGE, sens_range, 2);
    int32_t max_analog = 1600;
    meta_i32(m, TAG_SENSOR_MAX_ANALOG_SENSITIVITY, &max_analog, 1);

    static const int32_t formats[] = { AFMT_YUV_420_888, AFMT_JPEG, AFMT_RGBA_8888, AFMT_PRIVATE };
    int nsizes = info.nsizes > 0 ? info.nsizes : 1;
    int32_t *configs = malloc(sizeof(int32_t) * (size_t)nsizes * 4 * 4);
    int64_t *min_durs = malloc(sizeof(int64_t) * (size_t)nsizes * 4 * 4);
    int64_t *stalls = malloc(sizeof(int64_t) * (size_t)nsizes * 4 * 4);
    int32_t *jpeg_sizes = malloc(sizeof(int32_t) * (size_t)nsizes * 2);
    if (configs && min_durs && stalls && jpeg_sizes) {
        int ci = 0, di = 0, si = 0, ji = 0;
        int64_t min_dur = info.fps_max > 0 ? 1000000000ll / info.fps_max : 33333333ll;
        for (int s = 0; s < nsizes; s++) {
            int w = info.max_w, h = info.max_h;
            if (info.nsizes > 0) sscanf(info.sizes[s], "%dx%d", &w, &h);
            jpeg_sizes[ji++] = w; jpeg_sizes[ji++] = h;
            for (size_t f = 0; f < sizeof(formats) / sizeof(formats[0]); f++) {
                configs[ci++] = formats[f]; configs[ci++] = w; configs[ci++] = h; configs[ci++] = 0;
                min_durs[di++] = formats[f]; min_durs[di++] = w; min_durs[di++] = h; min_durs[di++] = min_dur;
                stalls[si++] = formats[f]; stalls[si++] = w; stalls[si++] = h;
                stalls[si++] = formats[f] == AFMT_JPEG ? 100000000ll : 0;
            }
        }
        meta_i32(m, TAG_SCALER_AVAILABLE_STREAM_CONFIGURATIONS, configs, (uint32_t)ci);
        meta_i64(m, TAG_SCALER_AVAILABLE_MIN_FRAME_DURATIONS, min_durs, (uint32_t)di);
        meta_i64(m, TAG_SCALER_AVAILABLE_STALL_DURATIONS, stalls, (uint32_t)si);
        meta_i32(m, TAG_SCALER_AVAILABLE_JPEG_SIZES, jpeg_sizes, (uint32_t)ji);
    }
    free(configs); free(min_durs); free(stalls); free(jpeg_sizes);
    float max_zoom = info.max_zoom;
    meta_f(m, TAG_SCALER_AVAILABLE_MAX_DIGITAL_ZOOM, &max_zoom, 1);
    int64_t jpeg_max = (int64_t)info.max_w * info.max_h / 2;
    meta_i64(m, TAG_JPEG_MAX_SIZE, &jpeg_max, 1);

    if (info.nranges > 0) {
        int32_t ranges[32];
        int ri = 0;
        for (int i = 0; i < info.nranges && ri < 30; i++) { ranges[ri++] = info.fps_ranges[i][0]; ranges[ri++] = info.fps_ranges[i][1]; }
        meta_i32(m, TAG_CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, ranges, (uint32_t)ri);
    } else {
        int32_t ranges[2] = { info.fps_min, info.fps_max };
        meta_i32(m, TAG_CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, ranges, 2);
    }
    static const uint8_t ae_modes[] = { 0, 1 };
    meta_u8(m, TAG_CONTROL_AE_AVAILABLE_MODES, ae_modes, 2);
    static const uint8_t af_modes[] = { 0, 1, 3, 4 };
    meta_u8(m, TAG_CONTROL_AF_AVAILABLE_MODES, af_modes, 4);
    static const uint8_t awb_modes[] = { 0, 1 };
    meta_u8(m, TAG_CONTROL_AWB_AVAILABLE_MODES, awb_modes, 2);
    uint8_t flash = info.flash ? 1 : 0;
    meta_u8(m, TAG_FLASH_INFO_AVAILABLE, &flash, 1);
    meta_f(m, TAG_LENS_INFO_AVAILABLE_FOCAL_LENGTHS, &info.focal_mm, 1);
    float aperture = 1.8f;
    meta_f(m, TAG_LENS_INFO_AVAILABLE_APERTURES, &aperture, 1);
    meta_f(m, TAG_LENS_INFO_MINIMUM_FOCUS_DISTANCE, &info.min_focus_diopters, 1);
    static const uint8_t caps[] = { 0, 1, 2, 5, 6 };   /* BACKWARD_COMPATIBLE, MANUAL_SENSOR, MANUAL_POST_PROCESSING, READ_SENSOR_SETTINGS, BURST_CAPTURE */
    meta_u8(m, TAG_REQUEST_AVAILABLE_CAPABILITIES, caps, 5);
    int32_t partial = 1;
    meta_i32(m, TAG_REQUEST_PARTIAL_RESULT_COUNT, &partial, 1);
    int32_t max_latency = 1;
    meta_i32(m, TAG_SYNC_MAX_LATENCY, &max_latency, 1);
    static const uint8_t face_modes[] = { 0 };
    meta_u8(m, TAG_STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES, face_modes, 1);
    uint8_t hw_level = 1;   /* FULL */
    meta_u8(m, TAG_INFO_SUPPORTED_HARDWARE_LEVEL, &hw_level, 1);
    return m;
}

/* ------------------------------------------------------------ ACamera */

typedef struct tl_cam_device tl_cam_device;
typedef struct tl_cam_session tl_cam_session;

typedef struct { void *context; void (*on_disconnected)(void *, tl_cam_device *); void (*on_error)(void *, tl_cam_device *, int); } tl_device_callbacks;
typedef struct { void *context; void (*on_closed)(void *, tl_cam_session *); void (*on_ready)(void *, tl_cam_session *); void (*on_active)(void *, tl_cam_session *); } tl_session_callbacks;

typedef struct {
    void *context;
    void (*on_started)(void *, tl_cam_session *, const void *, int64_t);
    void (*on_progressed)(void *, tl_cam_session *, void *, const tl_metadata *);
    void (*on_completed)(void *, tl_cam_session *, void *, const tl_metadata *);
    void (*on_failed)(void *, tl_cam_session *, void *, void *);
    void (*on_seq_completed)(void *, tl_cam_session *, int, int64_t);
    void (*on_seq_aborted)(void *, tl_cam_session *, int);
    void (*on_buffer_lost)(void *, tl_cam_session *, void *, void *, int64_t);
} tl_capture_callbacks;

typedef struct {
    void *context;
    void (*on_started)(void *, tl_cam_session *, const void *, int64_t, int64_t);
    void (*on_progressed)(void *, tl_cam_session *, void *, const tl_metadata *);
    void (*on_completed)(void *, tl_cam_session *, void *, const tl_metadata *);
    void (*on_failed)(void *, tl_cam_session *, void *, void *);
    void (*on_seq_completed)(void *, tl_cam_session *, int, int64_t);
    void (*on_seq_aborted)(void *, tl_cam_session *, int);
    void (*on_buffer_lost)(void *, tl_cam_session *, void *, void *, int64_t);
} tl_capture_callbacks_v2;

typedef struct { int64_t frame_number; int reason; void *request; int sequence_id; } tl_capture_failure;

/* a capture request as the guest built it */
typedef struct {
    int template_id;
    tl_metadata *entries;
    void **targets;         /* ANativeWindow*, one reference each */
    int ntargets, cap_targets;
} tl_request;

/* a request snapshot taken at submit time, so the session thread never
 * touches guest-owned request memory */
typedef struct {
    int template_id;
    tl_metadata *entries;
    void **windows;
    int nwindows;
    void *guest_request;    /* echoed back to callbacks, never dereferenced */
    int sequence_id;
} tl_snapshot;

static void snapshot_free(tl_snapshot *s)
{
    if (!s) return;
    metadata_free(s->entries);
    for (int i = 0; i < s->nwindows; i++) tl_nwindow_release_ref(s->windows[i]);
    free(s->windows);
    free(s);
}

static tl_snapshot *snapshot_of(const tl_request *req, void *const *fallback, int nfallback, int sequence_id)
{
    tl_snapshot *s = calloc(1, sizeof(*s));
    if (!s) return NULL;
    s->template_id = req ? req->template_id : TEMPLATE_PREVIEW;
    s->guest_request = (void *)req;
    s->sequence_id = sequence_id;
    s->entries = metadata_new();
    if (req && req->entries)
        for (int i = 0; i < req->entries->n; i++) {
            tl_meta_entry *e = &req->entries->entries[i];
            metadata_set(s->entries, e->tag, e->type, e->count, e->data);
        }
    void *const *wins = req && req->ntargets > 0 ? req->targets : fallback;
    int n = req && req->ntargets > 0 ? req->ntargets : nfallback;
    s->windows = calloc((size_t)(n > 0 ? n : 1), sizeof(void *));
    for (int i = 0; i < n; i++) {
        if (!wins[i]) continue;
        tl_nwindow_acquire_ref(wins[i]);
        s->windows[s->nwindows++] = wins[i];
    }
    return s;
}

static const tl_meta_entry *snap_entry(const tl_snapshot *s, uint32_t tag)
{
    return s ? metadata_find(s->entries, tag) : NULL;
}
static int snap_u8(const tl_snapshot *s, uint32_t tag, int dflt)
{
    const tl_meta_entry *e = snap_entry(s, tag);
    return e && e->count > 0 ? ((const uint8_t *)e->data)[0] : dflt;
}

/* --------------------------------------------------------------- manager */

typedef struct { void *context; void (*on_available)(void *, const char *); void (*on_unavailable)(void *, const char *); void *on_priorities_changed; } tl_availability_callbacks;
typedef struct { tl_availability_callbacks *list; int n, cap; pthread_mutex_t mu; } tl_manager;

static tl_manager *b_ACameraManager_create(void)
{
    tl_manager *m = calloc(1, sizeof(*m));
    if (m) pthread_mutex_init(&m->mu, NULL);
    return m;
}
static void b_ACameraManager_delete(tl_manager *m)
{
    if (!m) return;
    pthread_mutex_destroy(&m->mu);
    free(m->list);
    free(m);
}

typedef struct { int num_cameras; const char **camera_ids; char *storage; } tl_id_list;
static int b_ACameraManager_getCameraIdList(tl_manager *m, tl_id_list **out)
{
    if (!m || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    int n = tl_cam_bridge_count();
    tl_id_list *list = calloc(1, sizeof(*list));
    if (!list) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    list->num_cameras = n;
    list->camera_ids = calloc((size_t)(n > 0 ? n : 1), sizeof(char *));
    list->storage = calloc((size_t)(n > 0 ? n : 1), 8);
    for (int i = 0; i < n; i++) {
        tl_cam_bridge_id(i, list->storage + (size_t)i * 8, 8);
        list->camera_ids[i] = list->storage + (size_t)i * 8;
    }
    *out = list;
    return ACAMERA_OK;
}
static void b_ACameraManager_deleteCameraIdList(tl_id_list *list)
{
    if (!list) return;
    free(list->camera_ids);
    free(list->storage);
    free(list);
}

static int b_ACameraManager_getCameraCharacteristics(tl_manager *m, const char *id, tl_metadata **out)
{
    if (!m || !id || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_metadata *meta = characteristics_for(id);
    if (!meta) return ACAMERA_ERROR_INVALID_PARAMETER;
    *out = meta;
    return ACAMERA_OK;
}

static int b_ACameraManager_registerAvailabilityCallback(tl_manager *m, const tl_availability_callbacks *cb)
{
    if (!m || !cb) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&m->mu);
    if (m->n == m->cap) {
        m->cap = m->cap ? m->cap * 2 : 4;
        m->list = realloc(m->list, (size_t)m->cap * sizeof(*m->list));
    }
    if (m->list) m->list[m->n++] = *cb;
    pthread_mutex_unlock(&m->mu);
    /* Android reports every currently available camera on registration */
    if (cb->on_available)
        for (int i = 0; i < tl_cam_bridge_count(); i++) {
            char id[8];
            if (tl_cam_bridge_id(i, id, sizeof(id))) cb->on_available(cb->context, id);
        }
    return ACAMERA_OK;
}
static int b_ACameraManager_unregisterAvailabilityCallback(tl_manager *m, const tl_availability_callbacks *cb)
{
    if (!m || !cb) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&m->mu);
    for (int i = 0; i < m->n; i++)
        if (m->list[i].context == cb->context && m->list[i].on_available == cb->on_available) {
            memmove(&m->list[i], &m->list[i + 1], sizeof(*m->list) * (size_t)(m->n - i - 1));
            m->n--;
            break;
        }
    pthread_mutex_unlock(&m->mu);
    return ACAMERA_OK;
}
/* No vendor extensions on this stack; the characteristics object still
 * exists (as on a device without extensions) and reports no keys. */
typedef struct { int unused; } tl_ext_chars;
static int b_ACameraManager_getCameraExtensionCharacteristics(tl_manager *m, const char *id, void **out)
{
    if (!m || !id || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_cam_info info;
    if (!tl_cam_bridge_info(id, &info)) return ACAMERA_ERROR_INVALID_PARAMETER;
    *out = calloc(1, sizeof(tl_ext_chars));
    return *out ? ACAMERA_OK : ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
}

/* ---------------------------------------------------------------- device */

struct tl_cam_device {
    atomic_int refs;
    char id[8];
    void *bridge;                       /* the pooled HuskCamera */
    tl_device_callbacks callbacks;
    bool closed;
    pthread_mutex_t mu;
    tl_cam_session **sessions;
    int nsessions, cap_sessions;
};

static void device_unref(tl_cam_device *d)
{
    if (!d) return;
    if (atomic_fetch_sub(&d->refs, 1) != 1) return;
    if (d->bridge) tl_cam_bridge_close(d->bridge);
    pthread_mutex_destroy(&d->mu);
    free(d->sessions);
    free(d);
}
static void device_ref(tl_cam_device *d) { if (d) atomic_fetch_add(&d->refs, 1); }

static int b_ACameraManager_openCamera(tl_manager *m, const char *id, const tl_device_callbacks *cb, tl_cam_device **out)
{
    if (!m || !id || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    int err = 0;
    void *bridge = tl_cam_bridge_open(id, &err);
    if (!bridge) return err == 1 ? ACAMERA_ERROR_PERMISSION_DENIED : ACAMERA_ERROR_INVALID_PARAMETER;
    tl_cam_device *d = calloc(1, sizeof(*d));
    if (!d) { tl_cam_bridge_close(bridge); return ACAMERA_ERROR_NOT_ENOUGH_MEMORY; }
    atomic_store(&d->refs, 1);
    snprintf(d->id, sizeof(d->id), "%s", id);
    d->bridge = bridge;
    if (cb) d->callbacks = *cb;
    pthread_mutex_init(&d->mu, NULL);
    *out = d;
    tl_log_line("ndk-media: ACamera opened camera %s", id);
    return ACAMERA_OK;
}

static int b_ACameraDevice_getId(tl_cam_device *d, const char **id)
{
    if (!d || !id) return ACAMERA_ERROR_INVALID_PARAMETER;
    *id = d->id;
    return ACAMERA_OK;
}

/* --------------------------------------------------------------- request */

static void request_defaults(tl_request *req, int template_id)
{
    tl_metadata *m = req->entries;
    uint8_t mode = 1;   /* CONTROL_MODE_AUTO */
    meta_u8(m, TAG_CONTROL_MODE, &mode, 1);
    uint8_t ae = 1;     /* CONTROL_AE_MODE_ON */
    meta_u8(m, TAG_CONTROL_AE_MODE, &ae, 1);
    uint8_t af = (template_id == TEMPLATE_STILL_CAPTURE || template_id == TEMPLATE_ZERO_SHUTTER_LAG) ? 4 : 3;
    meta_u8(m, TAG_CONTROL_AF_MODE, &af, 1);
    uint8_t awb = 1;
    meta_u8(m, TAG_CONTROL_AWB_MODE, &awb, 1);
    uint8_t intent = (uint8_t)template_id;
    meta_u8(m, TAG_CONTROL_CAPTURE_INTENT, &intent, 1);
    uint8_t flash = 0;
    meta_u8(m, TAG_FLASH_MODE, &flash, 1);
    uint8_t quality = 95;
    meta_u8(m, TAG_JPEG_QUALITY, &quality, 1);
    int32_t orient = 0;
    meta_i32(m, TAG_JPEG_ORIENTATION, &orient, 1);
    int32_t fps_range[2] = { 15, 30 };
    meta_i32(m, TAG_CONTROL_AE_TARGET_FPS_RANGE, fps_range, 2);
    if (template_id == TEMPLATE_MANUAL) {
        int64_t exp = 10000000ll;
        meta_i64(m, TAG_SENSOR_EXPOSURE_TIME, &exp, 1);
        int32_t sens = 100;
        meta_i32(m, TAG_SENSOR_SENSITIVITY, &sens, 1);
    }
}

static int b_ACameraDevice_createCaptureRequest(tl_cam_device *d, int template_id, tl_request **out)
{
    if (!d || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    if (d->closed) return ACAMERA_ERROR_CAMERA_DISCONNECTED;
    if (template_id < TEMPLATE_PREVIEW || template_id > TEMPLATE_MANUAL) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_request *req = calloc(1, sizeof(*req));
    if (!req) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    req->template_id = template_id;
    req->entries = metadata_new();
    request_defaults(req, template_id);
    *out = req;
    return ACAMERA_OK;
}

typedef struct { void *window; } tl_output_target;
static int b_ACameraOutputTarget_create(void *window, tl_output_target **out)
{
    if (!window || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_output_target *t = calloc(1, sizeof(*t));
    if (!t) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    tl_nwindow_acquire_ref(window);
    t->window = window;
    *out = t;
    return ACAMERA_OK;
}
static void b_ACameraOutputTarget_free(tl_output_target *t)
{
    if (!t) return;
    tl_nwindow_release_ref(t->window);
    free(t);
}
static int b_ACameraOutputTarget_getWindow(tl_output_target *t, void **window)
{
    if (!t || !window) return ACAMERA_ERROR_INVALID_PARAMETER;
    *window = t->window;
    return ACAMERA_OK;
}

static int b_ACaptureRequest_addTarget(tl_request *req, tl_output_target *target)
{
    if (!req || !target) return ACAMERA_ERROR_INVALID_PARAMETER;
    for (int i = 0; i < req->ntargets; i++) if (req->targets[i] == target->window) return ACAMERA_OK;
    if (req->ntargets == req->cap_targets) {
        req->cap_targets = req->cap_targets ? req->cap_targets * 2 : 4;
        req->targets = realloc(req->targets, (size_t)req->cap_targets * sizeof(void *));
        if (!req->targets) { req->ntargets = req->cap_targets = 0; return ACAMERA_ERROR_NOT_ENOUGH_MEMORY; }
    }
    tl_nwindow_acquire_ref(target->window);
    req->targets[req->ntargets++] = target->window;
    return ACAMERA_OK;
}
static int b_ACaptureRequest_removeTarget(tl_request *req, tl_output_target *target)
{
    if (!req || !target) return ACAMERA_ERROR_INVALID_PARAMETER;
    for (int i = 0; i < req->ntargets; i++)
        if (req->targets[i] == target->window) {
            tl_nwindow_release_ref(req->targets[i]);
            memmove(&req->targets[i], &req->targets[i + 1], sizeof(void *) * (size_t)(req->ntargets - i - 1));
            req->ntargets--;
            return ACAMERA_OK;
        }
    return ACAMERA_ERROR_INVALID_PARAMETER;
}
static void b_ACaptureRequest_free(tl_request *req)
{
    if (!req) return;
    metadata_free(req->entries);
    for (int i = 0; i < req->ntargets; i++) tl_nwindow_release_ref(req->targets[i]);
    free(req->targets);
    free(req);
}
static int req_set(tl_request *req, uint32_t tag, uint8_t type, uint32_t count, const void *data)
{
    if (!req || !data || !count) return ACAMERA_ERROR_INVALID_PARAMETER;
    metadata_set(req->entries, tag, type, count, data);
    return ACAMERA_OK;
}
static int b_ACaptureRequest_setEntry_u8(tl_request *r, uint32_t tag, uint32_t n, const uint8_t *v) { return req_set(r, tag, MTYPE_BYTE, n, v); }
static int b_ACaptureRequest_setEntry_i32(tl_request *r, uint32_t tag, uint32_t n, const int32_t *v) { return req_set(r, tag, MTYPE_INT32, n, v); }
static int b_ACaptureRequest_setEntry_f(tl_request *r, uint32_t tag, uint32_t n, const float *v) { return req_set(r, tag, MTYPE_FLOAT, n, v); }
static int b_ACaptureRequest_setEntry_i64(tl_request *r, uint32_t tag, uint32_t n, const int64_t *v) { return req_set(r, tag, MTYPE_INT64, n, v); }
static int b_ACaptureRequest_setEntry_d(tl_request *r, uint32_t tag, uint32_t n, const double *v) { return req_set(r, tag, MTYPE_DOUBLE, n, v); }
static int b_ACaptureRequest_setEntry_rational(tl_request *r, uint32_t tag, uint32_t n, const void *v) { return req_set(r, tag, MTYPE_RATIONAL, n, v); }
static int b_ACaptureRequest_getConstEntry(tl_request *r, uint32_t tag, tl_const_entry *out)
{
    if (!r) return ACAMERA_ERROR_INVALID_PARAMETER;
    return metadata_get_entry(r->entries, tag, out);
}
static int b_ACaptureRequest_getAllTags(tl_request *r, int32_t *num_tags, const uint32_t **tags)
{
    if (!r) return ACAMERA_ERROR_INVALID_PARAMETER;
    return b_ACameraMetadata_getAllTags(r->entries, num_tags, tags);
}

/* --------------------------------------------------------------- session */

typedef struct { void *window; } tl_session_output;
static int b_ACaptureSessionOutput_create(void *window, tl_session_output **out)
{
    if (!window || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_session_output *o = calloc(1, sizeof(*o));
    if (!o) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    tl_nwindow_acquire_ref(window);
    o->window = window;
    *out = o;
    return ACAMERA_OK;
}
static void b_ACaptureSessionOutput_free(tl_session_output *o)
{
    if (!o) return;
    tl_nwindow_release_ref(o->window);
    free(o);
}

typedef struct { void **windows; int n, cap; } tl_output_container;
static int b_ACaptureSessionOutputContainer_create(tl_output_container **out)
{
    if (!out) return ACAMERA_ERROR_INVALID_PARAMETER;
    tl_output_container *c = calloc(1, sizeof(*c));
    if (!c) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    *out = c;
    return ACAMERA_OK;
}
static int b_ACaptureSessionOutputContainer_add(tl_output_container *c, const tl_session_output *o)
{
    if (!c || !o) return ACAMERA_ERROR_INVALID_PARAMETER;
    if (c->n == c->cap) {
        c->cap = c->cap ? c->cap * 2 : 4;
        c->windows = realloc(c->windows, (size_t)c->cap * sizeof(void *));
        if (!c->windows) { c->n = c->cap = 0; return ACAMERA_ERROR_NOT_ENOUGH_MEMORY; }
    }
    tl_nwindow_acquire_ref(o->window);
    c->windows[c->n++] = o->window;
    return ACAMERA_OK;
}
static int b_ACaptureSessionOutputContainer_remove(tl_output_container *c, const tl_session_output *o)
{
    if (!c || !o) return ACAMERA_ERROR_INVALID_PARAMETER;
    for (int i = 0; i < c->n; i++)
        if (c->windows[i] == o->window) {
            tl_nwindow_release_ref(c->windows[i]);
            memmove(&c->windows[i], &c->windows[i + 1], sizeof(void *) * (size_t)(c->n - i - 1));
            c->n--;
            return ACAMERA_OK;
        }
    return ACAMERA_ERROR_INVALID_PARAMETER;
}
static void b_ACaptureSessionOutputContainer_free(tl_output_container *c)
{
    if (!c) return;
    for (int i = 0; i < c->n; i++) tl_nwindow_release_ref(c->windows[i]);
    free(c->windows);
    free(c);
}

typedef struct tl_job {
    atomic_int refs;
    tl_snapshot *snap;
    tl_capture_callbacks cb;
    bool v2;
    tl_capture_callbacks_v2 cb2;
    bool repeating;
    struct tl_job *next;
} tl_job;

struct tl_cam_session {
    atomic_int refs;
    tl_cam_device *device;
    void **outputs;
    int noutputs;
    tl_session_callbacks callbacks;
    pthread_t thread;
    bool thread_started;
    pthread_mutex_t mu;
    pthread_cond_t cv;
    bool closed;
    bool active_fired;
    tl_job *queue_head, *queue_tail;
    tl_job *repeating;
    int repeating_index;
    int next_sequence;
    int64_t frame_number;
    int configured_w, configured_h, configured_fps;
    bool configured_still;
};

/* Jobs are refcounted: the session owns one reference, the session thread
 * takes another while it runs one, so stopRepeating/abort/close can detach
 * a job the thread is mid-capture on without freeing it under the thread. */
static void job_ref(tl_job *j) { if (j) atomic_fetch_add(&j->refs, 1); }
static void job_unref(tl_job *j)
{
    if (!j) return;
    if (atomic_fetch_sub(&j->refs, 1) != 1) return;
    snapshot_free(j->snap);
    free(j);
}
static void job_chain_unref(tl_job *j)
{
    while (j) { tl_job *n = j->next; job_unref(j); j = n; }
}

static void session_unref(tl_cam_session *s)
{
    if (!s) return;
    if (atomic_fetch_sub(&s->refs, 1) != 1) return;
    for (int i = 0; i < s->noutputs; i++) tl_nwindow_release_ref(s->outputs[i]);
    free(s->outputs);
    tl_job *j = s->queue_head;
    job_chain_unref(j);
    job_chain_unref(s->repeating);
    pthread_mutex_destroy(&s->mu);
    pthread_cond_destroy(&s->cv);
    device_unref(s->device);
    free(s);
}
static void session_ref(tl_cam_session *s) { if (s) atomic_fetch_add(&s->refs, 1); }

extern void *tl_nwindow_texture(void *window);
extern void tl_nwindow_post(void *window, const void *rgba, int w, int h, bool flip);
extern int tl_nwindow_width(void *window);
extern int tl_nwindow_height(void *window);
__attribute__((weak)) void tl_javaapp_app_pixels(const void *px, int w, int h);

/* The result metadata handed to onCaptureCompleted: the frame's timestamp
 * (matching AImage timestamps and onCaptureStarted), frame number, and the
 * settled 3A states. */
static tl_metadata *result_metadata(const tl_snapshot *snap, int64_t ts_ns, int64_t frame_number)
{
    tl_metadata *m = metadata_new();
    if (!m) return NULL;
    meta_i64(m, TAG_SENSOR_TIMESTAMP, &ts_ns, 1);
    meta_i64(m, TAG_SYNC_FRAME_NUMBER, &frame_number, 1);
    int64_t exp = 10000000ll;
    const tl_meta_entry *e = snap_entry(snap, TAG_SENSOR_EXPOSURE_TIME);
    if (e && e->count > 0) exp = ((const int64_t *)e->data)[0];
    meta_i64(m, TAG_SENSOR_EXPOSURE_TIME, &exp, 1);
    int64_t dur = 33333333ll;
    e = snap_entry(snap, TAG_CONTROL_AE_TARGET_FPS_RANGE);
    if (e && e->count >= 2 && ((const int32_t *)e->data)[1] > 0) dur = 1000000000ll / ((const int32_t *)e->data)[1];
    meta_i64(m, TAG_SENSOR_FRAME_DURATION, &dur, 1);
    int32_t sens = 100;
    e = snap_entry(snap, TAG_SENSOR_SENSITIVITY);
    if (e && e->count > 0) sens = ((const int32_t *)e->data)[0];
    meta_i32(m, TAG_SENSOR_SENSITIVITY, &sens, 1);
    uint8_t ae_state = 2;    /* CONVERGED */
    meta_u8(m, TAG_CONTROL_AE_STATE, &ae_state, 1);
    uint8_t af_state = 4;    /* PASSIVE_FOCUSED */
    meta_u8(m, TAG_CONTROL_AF_STATE, &af_state, 1);
    uint8_t awb_state = 2;   /* CONVERGED */
    meta_u8(m, TAG_CONTROL_AWB_STATE, &awb_state, 1);
    uint8_t ae_mode = (uint8_t)snap_u8(snap, TAG_CONTROL_AE_MODE, 1);
    meta_u8(m, TAG_CONTROL_AE_MODE, &ae_mode, 1);
    uint8_t af_mode = (uint8_t)snap_u8(snap, TAG_CONTROL_AF_MODE, 4);
    meta_u8(m, TAG_CONTROL_AF_MODE, &af_mode, 1);
    uint8_t flash_state = 0;
    meta_u8(m, TAG_FLASH_STATE, &flash_state, 1);
    float focus = 0;
    meta_f(m, TAG_LENS_FOCUS_DISTANCE, &focus, 1);
    int32_t jpeg_orient = 0;
    e = snap_entry(snap, TAG_JPEG_ORIENTATION);
    if (e && e->count > 0) jpeg_orient = ((const int32_t *)e->data)[0];
    meta_i32(m, TAG_JPEG_ORIENTATION, &jpeg_orient, 1);
    return m;
}

/* Apply the request entries the bridge can honor: torch for FLASH_MODE_TORCH,
 * zoom ratio, and the AE frame-rate ceiling (reconfiguring only on change). */
static void session_apply_entries(tl_cam_session *s, const tl_snapshot *snap)
{
    void *bridge = s->device->bridge;
    int flash = snap_u8(snap, TAG_FLASH_MODE, 0);
    tl_cam_bridge_set_torch(bridge, flash == 2);
    const tl_meta_entry *e = snap_entry(snap, TAG_CONTROL_ZOOM_RATIO);
    if (e && e->count > 0) tl_cam_bridge_set_zoom(bridge, ((const float *)e->data)[0]);
    e = snap_entry(snap, TAG_CONTROL_AE_TARGET_FPS_RANGE);
    if (e && e->count >= 2) {
        int fps = ((const int32_t *)e->data)[1];
        if (fps > 0 && fps != s->configured_fps) {
            s->configured_fps = fps;
            tl_cam_bridge_configure(bridge, s->configured_w, s->configured_h, fps, s->configured_still);
            tl_cam_bridge_start(bridge);
        }
    }
}

/* One frame to every target of a snapshot. still_bytes (a JPEG from the
 * photo output) feeds JPEG readers when present; preview frames feed the
 * rest, JPEG readers encoding the preview frame when no still was taken. */
static void session_dispatch(tl_cam_session *s, const tl_snapshot *snap, void *pb, int64_t ts_ns,
                             const uint8_t *still_bytes, size_t still_len, int still_w, int still_h)
{
    /* crop region, mapped proportionally from the active array into the
     * upright frame (the sensor's axes are swapped by the 90-degree
     * rotation the bridge already applied) */
    int cx = 0, cy = 0, cw = 0, ch = 0;
    const tl_meta_entry *crop = snap_entry(snap, TAG_SCALER_CROP_REGION);
    if (crop && crop->count >= 4 && pb) {
        const int32_t *c = crop->data;
        int pw = (int)CVPixelBufferGetWidth(pb), ph = (int)CVPixelBufferGetHeight(pb);
        tl_cam_info info;
        if (tl_cam_bridge_info(s->device->id, &info) && info.max_w > 0) {
            bool swap = info.sensor_orientation == 90 || info.sensor_orientation == 270;
            int aw = swap ? info.max_h : info.max_w, ah = swap ? info.max_w : info.max_h;
            int l = swap ? c[1] : c[0], t = swap ? c[0] : c[1], r = swap ? c[3] : c[2], b = swap ? c[2] : c[3];
            if (r > l && b > t && aw > 0 && ah > 0) {
                cx = l * pw / aw; cy = t * ph / ah;
                cw = (r - l) * pw / aw; ch = (b - t) * ph / ah;
            }
        }
    }
    for (int i = 0; i < snap->nwindows; i++) {
        void *window = snap->windows[i];
        tl_reader *reader = tl_nwindow_reader(window);
        if (reader) {
            reader_ref(reader);
            if (reader->format == AFMT_JPEG && still_bytes) {
                reader_offer(reader, image_from_encoded(reader, still_bytes, still_len, still_w, still_h, ts_ns));
            } else if (pb) {
                uint8_t *rgba = pb_to_rgba(pb, cx, cy, cw, ch, reader->w, reader->h);
                if (rgba) {
                    reader_offer(reader, image_from_rgba(reader, rgba, ts_ns));
                    free(rgba);
                }
            }
            reader_unref(reader);
        } else if (pb && tl_nwindow_texture(window)) {
            int w = tl_nwindow_width(window), h = tl_nwindow_height(window);
            uint8_t *rgba = pb_to_rgba(pb, cx, cy, cw, ch, w, h);
            if (rgba) { tl_nwindow_post(window, rgba, w, h, false); free(rgba); }
        } else if (pb) {
            /* the main window: preview to the screen, bottom-up rows as the
             * compositor takes them (the codec renderer's path) */
            int w = tl_nwindow_width(window), h = tl_nwindow_height(window);
            if (w <= 0 || h <= 0) { w = (int)CVPixelBufferGetWidth(pb); h = (int)CVPixelBufferGetHeight(pb); }
            uint8_t *rgba = pb_to_rgba(pb, cx, cy, cw, ch, w, h);
            if (rgba && tl_javaapp_app_pixels) {
                uint8_t *flip = malloc((size_t)w * h * 4);
                if (flip) {
                    for (int y = 0; y < h; y++)
                        memcpy(flip + (size_t)y * w * 4, rgba + (size_t)(h - 1 - y) * w * 4, (size_t)w * 4);
                    tl_javaapp_app_pixels(flip, w, h);
                    free(flip);
                }
            }
            free(rgba);
        }
    }
}

static bool snapshot_wants_still(const tl_snapshot *snap)
{
    if (snap->template_id == TEMPLATE_STILL_CAPTURE) return true;
    for (int i = 0; i < snap->nwindows; i++) {
        tl_reader *r = tl_nwindow_reader(snap->windows[i]);
        if (r && r->format == AFMT_JPEG) return true;
    }
    return false;
}

static void job_callbacks_started(tl_job *j, tl_cam_session *s, int64_t ts_ns, int64_t frame_number)
{
    if (j->v2) { if (j->cb2.on_started) j->cb2.on_started(j->cb2.context, s, j->snap->guest_request, ts_ns, frame_number); }
    else if (j->cb.on_started) j->cb.on_started(j->cb.context, s, j->snap->guest_request, ts_ns);
}
static void job_callbacks_completed(tl_job *j, tl_cam_session *s, tl_metadata *result)
{
    if (j->v2) { if (j->cb2.on_completed) j->cb2.on_completed(j->cb2.context, s, j->snap->guest_request, result); }
    else if (j->cb.on_completed) j->cb.on_completed(j->cb.context, s, j->snap->guest_request, result);
}
static void job_callbacks_failed(tl_job *j, tl_cam_session *s, int64_t frame_number)
{
    tl_capture_failure failure = { frame_number, 0 /* ERROR */, j->snap->guest_request, j->snap->sequence_id };
    if (j->v2) { if (j->cb2.on_failed) j->cb2.on_failed(j->cb2.context, s, j->snap->guest_request, &failure); }
    else if (j->cb.on_failed) j->cb.on_failed(j->cb.context, s, j->snap->guest_request, &failure);
}
static void job_callbacks_seq_completed(tl_job *j, tl_cam_session *s, int64_t frame_number)
{
    if (j->v2) { if (j->cb2.on_seq_completed) j->cb2.on_seq_completed(j->cb2.context, s, j->snap->sequence_id, frame_number); }
    else if (j->cb.on_seq_completed) j->cb.on_seq_completed(j->cb.context, s, j->snap->sequence_id, frame_number);
}
static void job_callbacks_seq_aborted(tl_job *j, tl_cam_session *s)
{
    if (j->v2) { if (j->cb2.on_seq_aborted) j->cb2.on_seq_aborted(j->cb2.context, s, j->snap->sequence_id); }
    else if (j->cb.on_seq_aborted) j->cb.on_seq_aborted(j->cb.context, s, j->snap->sequence_id);
}

/* Run one job against the next frame (or a still). Returns false when no
 * frame arrived in time and the job should stay queued (repeating only). */
static bool session_run_job(tl_cam_session *s, tl_job *j, bool wait_frame)
{
    void *bridge = s->device->bridge;
    session_apply_entries(s, j->snap);
    bool still = snapshot_wants_still(j->snap) && !j->repeating;
    void *pb = NULL;
    int64_t pts_us = 0;
    uint8_t *still_bytes = NULL;
    size_t still_len = 0;
    int still_w = 0, still_h = 0;
    int64_t deadline = mono_ns() + (wait_frame ? 500000000ll : 0);
    for (;;) {
        int w = 0, h = 0;
        pb = tl_cam_bridge_next_frame(bridge, &pts_us, &w, &h);
        if (pb || mono_ns() >= deadline) break;
        struct timespec ts = { 0, 2000000 };
        nanosleep(&ts, NULL);
    }
    if (still) {
        int flash = snap_u8(j->snap, TAG_FLASH_MODE, 0);
        /* FLASH_MODE: 0 off, 1 single, 2 torch; the bridge takes 0 off / 1 on / 2 auto */
        still_bytes = tl_cam_bridge_capture_still(bridge, flash ? 1 : 0, &still_w, &still_h, &still_len);
    }
    if (!pb && !still_bytes) {
        if (j->repeating) return false;
        pthread_mutex_lock(&s->mu);
        int64_t fn = ++s->frame_number;
        pthread_mutex_unlock(&s->mu);
        job_callbacks_failed(j, s, fn);
        job_callbacks_seq_completed(j, s, fn);
        return true;
    }
    int64_t ts_ns = pts_us ? pts_us * 1000 : mono_ns();
    pthread_mutex_lock(&s->mu);
    int64_t frame_number = ++s->frame_number;
    bool first = !s->active_fired;
    s->active_fired = true;
    pthread_mutex_unlock(&s->mu);
    if (first && s->callbacks.on_active) s->callbacks.on_active(s->callbacks.context, s);
    job_callbacks_started(j, s, ts_ns, frame_number);
    session_dispatch(s, j->snap, pb, ts_ns, still_bytes, still_len, still_w, still_h);
    tl_metadata *result = result_metadata(j->snap, ts_ns, frame_number);
    job_callbacks_completed(j, s, result);
    metadata_free(result);
    if (!j->repeating) job_callbacks_seq_completed(j, s, frame_number);
    if (pb) CFRelease(pb);
    free(still_bytes);
    return true;
}

static void *session_thread(void *arg)
{
    tl_cam_session *s = arg;
#if defined(__APPLE__)
    pthread_setname_np("ndk-camera");
#endif
    if (s->callbacks.on_ready) s->callbacks.on_ready(s->callbacks.context, s);
    for (;;) {
        pthread_mutex_lock(&s->mu);
        while (!s->closed && !s->queue_head && !s->repeating)
            pthread_cond_wait(&s->cv, &s->mu);
        if (s->closed) { pthread_mutex_unlock(&s->mu); break; }
        tl_job *single = s->queue_head;
        if (single) {
            s->queue_head = single->next;
            if (!s->queue_head) s->queue_tail = NULL;
            single->next = NULL;
            job_ref(single);
        }
        /* a repeating burst cycles its requests frame by frame */
        tl_job *rep = NULL;
        if (!single && s->repeating) {
            int len = 0;
            for (tl_job *j = s->repeating; j; j = j->next) len++;
            rep = s->repeating;
            for (int i = 0; i < s->repeating_index % len; i++) rep = rep->next;
            s->repeating_index++;
            job_ref(rep);
        }
        pthread_mutex_unlock(&s->mu);
        if (single) {
            session_run_job(s, single, true);
            job_unref(single);   /* the thread's reference */
            job_unref(single);   /* the queue's reference */
        } else if (rep) {
            if (!session_run_job(s, rep, false)) {
                struct timespec ts = { 0, 2000000 };
                nanosleep(&ts, NULL);
            }
            job_unref(rep);
        }
    }
    return NULL;
}

static int session_create(tl_cam_device *d, const tl_output_container *outputs, const tl_session_callbacks *cb, tl_cam_session **out)
{
    if (!d || !outputs || !cb || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    if (d->closed) return ACAMERA_ERROR_CAMERA_DISCONNECTED;
    if (outputs->n == 0) return ACAMERA_ERROR_STREAM_CONFIGURE_FAIL;
    tl_cam_session *s = calloc(1, sizeof(*s));
    if (!s) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    atomic_store(&s->refs, 1);
    device_ref(d);
    s->device = d;
    s->callbacks = *cb;
    s->next_sequence = 1;
    pthread_mutex_init(&s->mu, NULL);
    pthread_cond_init(&s->cv, NULL);
    s->outputs = calloc((size_t)outputs->n, sizeof(void *));
    int max_w = 0, max_h = 0;
    bool want_still = false;
    for (int i = 0; i < outputs->n; i++) {
        void *window = outputs->windows[i];
        tl_nwindow_acquire_ref(window);
        s->outputs[s->noutputs++] = window;
        tl_reader *r = tl_nwindow_reader(window);
        int w = r ? r->w : tl_nwindow_width(window);
        int h = r ? r->h : tl_nwindow_height(window);
        if (w * h > max_w * max_h) { max_w = w; max_h = h; }
        if (r && r->format == AFMT_JPEG) want_still = true;
    }
    if (max_w <= 0 || max_h <= 0) { max_w = 1280; max_h = 720; }
    s->configured_w = max_w;
    s->configured_h = max_h;
    s->configured_fps = 30;
    s->configured_still = want_still;
    if (!tl_cam_bridge_configure(d->bridge, max_w, max_h, 30, want_still)) {
        session_unref(s);
        return ACAMERA_ERROR_STREAM_CONFIGURE_FAIL;
    }
    tl_cam_bridge_start(d->bridge);
    /* the thread first: a session that cannot run must not reach the
     * device's list (the device close would fire onClosed for a session
     * the guest never received) */
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 1u << 20);
    s->thread_started = pthread_create(&s->thread, &attr, session_thread, s) == 0;
    pthread_attr_destroy(&attr);
    if (!s->thread_started) { session_unref(s); return ACAMERA_ERROR_CAMERA_DEVICE; }
    pthread_mutex_lock(&d->mu);
    if (d->nsessions == d->cap_sessions) {
        d->cap_sessions = d->cap_sessions ? d->cap_sessions * 2 : 4;
        d->sessions = realloc(d->sessions, (size_t)d->cap_sessions * sizeof(void *));
    }
    if (d->sessions) { session_ref(s); d->sessions[d->nsessions++] = s; }
    pthread_mutex_unlock(&d->mu);
    *out = s;
    tl_log_line("ndk-media: capture session on camera %s, %d outputs, %dx%d", d->id, s->noutputs, max_w, max_h);
    return ACAMERA_OK;
}

static int b_ACameraDevice_createCaptureSession(tl_cam_device *d, const tl_output_container *outputs, const tl_session_callbacks *cb, tl_cam_session **out)
{
    return session_create(d, outputs, cb, out);
}
static int b_ACameraDevice_createCaptureSessionWithSessionParameters(tl_cam_device *d, const tl_output_container *outputs, const tl_request *params, const tl_session_callbacks *cb, tl_cam_session **out)
{
    int rc = session_create(d, outputs, cb, out);
    if (rc == ACAMERA_OK && params) {
        /* session parameters are the initial request values (fps range above
         * all); apply them the way a submitted request's entries apply */
        tl_snapshot *snap = snapshot_of(params, (*out)->outputs, (*out)->noutputs, 0);
        if (snap) { session_apply_entries(*out, snap); snapshot_free(snap); }
    }
    return rc;
}
static int b_ACameraDevice_createReprocessableCaptureSession(tl_cam_device *d, const tl_output_container *outputs, const void *input, const tl_session_callbacks *cb, tl_cam_session **out)
{
    (void)d; (void)outputs; (void)input; (void)cb;
    if (out) *out = NULL;
    return ACAMERA_ERROR_INVALID_OPERATION;   /* reprocessing has no input surface here */
}
static int b_ACameraDevice_isSessionConfigurationSupported(tl_cam_device *d, const void *config, bool *supported)
{
    (void)config;
    if (!d || !supported) return ACAMERA_ERROR_INVALID_PARAMETER;
    *supported = !d->closed;
    return ACAMERA_OK;
}

static void session_close_internal(tl_cam_session *s)
{
    pthread_mutex_lock(&s->mu);
    if (s->closed) { pthread_mutex_unlock(&s->mu); return; }
    s->closed = true;
    tl_job *rep = s->repeating;
    s->repeating = NULL;
    tl_job *queue = s->queue_head;
    s->queue_head = s->queue_tail = NULL;
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->mu);
    if (s->thread_started) pthread_join(s->thread, NULL);
    s->thread_started = false;
    while (queue) { tl_job *n = queue->next; job_callbacks_seq_aborted(queue, s); job_unref(queue); queue = n; }
    if (rep) { job_callbacks_seq_aborted(rep, s); job_chain_unref(rep); }
    tl_cam_device *d = s->device;
    pthread_mutex_lock(&d->mu);
    for (int i = 0; i < d->nsessions; i++)
        if (d->sessions[i] == s) {
            memmove(&d->sessions[i], &d->sessions[i + 1], sizeof(void *) * (size_t)(d->nsessions - i - 1));
            d->nsessions--;
            session_unref(s);
            break;
        }
    pthread_mutex_unlock(&d->mu);
    if (s->callbacks.on_closed) s->callbacks.on_closed(s->callbacks.context, s);
}

static void b_ACameraCaptureSession_close(tl_cam_session *s)
{
    if (!s) return;
    session_close_internal(s);
    session_unref(s);
}

static int b_ACameraDevice_close(tl_cam_device *d)
{
    if (!d) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&d->mu);
    d->closed = true;
    int n = d->nsessions;
    tl_cam_session **sessions = calloc((size_t)(n > 0 ? n : 1), sizeof(void *));
    for (int i = 0; i < n; i++) { sessions[i] = d->sessions[i]; session_ref(sessions[i]); }
    pthread_mutex_unlock(&d->mu);
    for (int i = 0; i < n; i++) { session_close_internal(sessions[i]); session_unref(sessions[i]); }
    free(sessions);
    device_unref(d);
    return ACAMERA_OK;
}

static int b_ACameraCaptureSession_getDevice(tl_cam_session *s, tl_cam_device **out)
{
    if (!s || !out) return ACAMERA_ERROR_INVALID_PARAMETER;
    *out = s->device;
    return ACAMERA_OK;
}

static int session_submit(tl_cam_session *s, const void *cb, bool v2, int num_requests, tl_request *const *requests, int *sequence_id, bool repeating)
{
    if (!s || !cb || num_requests <= 0 || !requests) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&s->mu);
    if (s->closed) { pthread_mutex_unlock(&s->mu); return ACAMERA_ERROR_SESSION_CLOSED; }
    int seq = s->next_sequence++;
    if (repeating) {
        tl_job *old = s->repeating;
        s->repeating = NULL;
        int64_t last_frame = s->frame_number;
        pthread_mutex_unlock(&s->mu);
        if (old) { job_callbacks_seq_completed(old, s, last_frame); job_chain_unref(old); }
        pthread_mutex_lock(&s->mu);
        if (s->closed) { pthread_mutex_unlock(&s->mu); return ACAMERA_ERROR_SESSION_CLOSED; }
    }
    int submitted = 0;
    for (int i = 0; i < num_requests; i++) {
        if (!requests[i]) continue;
        submitted++;
        tl_job *j = calloc(1, sizeof(*j));
        if (!j) continue;
        atomic_store(&j->refs, 1);
        j->snap = snapshot_of(requests[i], s->outputs, s->noutputs, seq);
        j->v2 = v2;
        j->repeating = repeating;
        if (v2) j->cb2 = *(const tl_capture_callbacks_v2 *)cb;
        else j->cb = *(const tl_capture_callbacks *)cb;
        if (repeating) {
            /* a repeating burst cycles its requests frame by frame; the
             * session keeps the first as the cycle head and queues the rest
             * behind it through the single-capture queue each cycle is too
             * much machinery for one cycle list: keep all of them chained */
            if (!s->repeating) s->repeating = j;
            else {
                tl_job *tail = s->repeating;
                while (tail->next) tail = tail->next;
                tail->next = j;
            }
        } else {
            if (s->queue_tail) s->queue_tail->next = j; else s->queue_head = j;
            s->queue_tail = j;
        }
    }
    pthread_cond_broadcast(&s->cv);
    pthread_mutex_unlock(&s->mu);
    if (!submitted) return ACAMERA_ERROR_INVALID_PARAMETER;
    if (sequence_id) *sequence_id = seq;
    return ACAMERA_OK;
}

static int b_ACameraCaptureSession_capture(tl_cam_session *s, const tl_capture_callbacks *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, false, n, reqs, seq, false);
}
static int b_ACameraCaptureSession_captureV2(tl_cam_session *s, const tl_capture_callbacks_v2 *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, true, n, reqs, seq, false);
}
static int b_ACameraCaptureSession_setRepeatingRequest(tl_cam_session *s, const tl_capture_callbacks *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, false, n, reqs, seq, true);
}
static int b_ACameraCaptureSession_setRepeatingRequestV2(tl_cam_session *s, const tl_capture_callbacks_v2 *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, true, n, reqs, seq, true);
}
static int b_ACameraCaptureSession_logicalCamera_capture(tl_cam_session *s, const tl_capture_callbacks *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, false, n, reqs, seq, false);
}
static int b_ACameraCaptureSession_logicalCamera_setRepeatingRequest(tl_cam_session *s, const tl_capture_callbacks *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, false, n, reqs, seq, true);
}

static int b_ACameraCaptureSession_stopRepeating(tl_cam_session *s)
{
    if (!s) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&s->mu);
    if (s->closed) { pthread_mutex_unlock(&s->mu); return ACAMERA_ERROR_SESSION_CLOSED; }
    tl_job *rep = s->repeating;
    s->repeating = NULL;
    int64_t fn = s->frame_number;
    pthread_mutex_unlock(&s->mu);
    if (rep) {
        job_callbacks_seq_completed(rep, s, fn);
        job_chain_unref(rep);
    }
    return ACAMERA_OK;
}
static int b_ACameraCaptureSession_logicalCamera_captureV2(tl_cam_session *s, const tl_capture_callbacks_v2 *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, true, n, reqs, seq, false);
}
static int b_ACameraCaptureSession_logicalCamera_setRepeatingRequestV2(tl_cam_session *s, const tl_capture_callbacks_v2 *cb, int n, tl_request *const *reqs, int *seq)
{
    return session_submit(s, cb, true, n, reqs, seq, true);
}
static int b_ACameraCaptureSession_getInputSurface(tl_cam_session *s, void **surface)
{
    (void)s;
    if (surface) *surface = NULL;
    return ACAMERA_ERROR_INVALID_OPERATION;   /* no reprocessing input here */
}
static int b_ACameraDevice_createCaptureRequest_withPhysicalIds(tl_cam_device *d, int template_id, const tl_id_list *ids, tl_request **out)
{
    (void)ids;   /* one physical camera per id here; the logical id is the physical one */
    return b_ACameraDevice_createCaptureRequest(d, template_id, out);
}
static int b_ACaptureRequest_getPhysicalCameraId(tl_request *r, tl_output_target *target, const char **id)
{
    (void)r; (void)target;
    if (id) *id = NULL;
    return ACAMERA_ERROR_INVALID_PARAMETER;
}
static int b_ACaptureSessionOutput_createWithPhysicalCameraId(void *window, const char *physical_id, tl_session_output **out)
{
    (void)physical_id;
    return b_ACaptureSessionOutput_create(window, out);
}
static void b_ACameraExtensionCharacteristics_free(void *ext) { free(ext); }
static int b_ACameraExtensionCharacteristics_getExtensionKeys(void *ext, int32_t *num_keys, const uint32_t **keys)
{
    if (!ext || !num_keys || !keys) return ACAMERA_ERROR_INVALID_PARAMETER;
    *num_keys = 0;
    *keys = NULL;
    return ACAMERA_OK;
}

static int b_ACameraCaptureSession_abortCaptures(tl_cam_session *s)
{
    if (!s) return ACAMERA_ERROR_INVALID_PARAMETER;
    pthread_mutex_lock(&s->mu);
    if (s->closed) { pthread_mutex_unlock(&s->mu); return ACAMERA_ERROR_SESSION_CLOSED; }
    tl_job *queue = s->queue_head;
    s->queue_head = s->queue_tail = NULL;
    tl_job *rep = s->repeating;
    s->repeating = NULL;
    pthread_mutex_unlock(&s->mu);
    while (queue) { tl_job *n = queue->next; job_callbacks_seq_aborted(queue, s); job_unref(queue); queue = n; }
    if (rep) {
        job_callbacks_seq_aborted(rep, s);
        job_chain_unref(rep);
    }
    return ACAMERA_OK;
}

/* ------------------------------------------------------------- the table */

const tl_bionic_entry tl_tab_ndk_media[] = {
    /* AImageDecoder (libjnigraphics) */
    TL_WRAP("AImageDecoder_createFromBuffer", b_AImageDecoder_createFromBuffer),
    TL_WRAP("AImageDecoder_createFromFd", b_AImageDecoder_createFromFd),
    TL_WRAP("AImageDecoder_createFromAAsset", b_AImageDecoder_createFromAAsset),
    TL_WRAP("AImageDecoder_delete", b_AImageDecoder_delete),
    TL_WRAP("AImageDecoder_getHeaderInfo", b_AImageDecoder_getHeaderInfo),
    TL_WRAP("AImageDecoderHeaderInfo_getWidth", b_AImageDecoderHeaderInfo_getWidth),
    TL_WRAP("AImageDecoderHeaderInfo_getHeight", b_AImageDecoderHeaderInfo_getHeight),
    TL_WRAP("AImageDecoderHeaderInfo_getMimeType", b_AImageDecoderHeaderInfo_getMimeType),
    TL_WRAP("AImageDecoderHeaderInfo_getColorSpace", b_AImageDecoderHeaderInfo_getColorSpace),
    TL_WRAP("AImageDecoderHeaderInfo_getAndroidBitmapFormat", b_AImageDecoderHeaderInfo_getAndroidBitmapFormat),
    TL_WRAP("AImageDecoderHeaderInfo_getAlphaFlags", b_AImageDecoderHeaderInfo_getAlphaFlags),
    TL_WRAP("AImageDecoder_setAndroidBitmapFormat", b_AImageDecoder_setAndroidBitmapFormat),
    TL_WRAP("AImageDecoder_setTargetSize", b_AImageDecoder_setTargetSize),
    TL_WRAP("AImageDecoder_setCrop", b_AImageDecoder_setCrop),
    TL_WRAP("AImageDecoder_setUnpremultipliedRequired", b_AImageDecoder_setUnpremultipliedRequired),
    TL_WRAP("AImageDecoder_setDataSpace", b_AImageDecoder_setDataSpace),
    TL_WRAP("AImageDecoder_getMinimumStride", b_AImageDecoder_getMinimumStride),
    TL_WRAP("AImageDecoder_decodeImage", b_AImageDecoder_decodeImage),
    TL_WRAP("AImageDecoder_isAnimated", b_AImageDecoder_isAnimated),
    TL_WRAP("AImageDecoder_advanceFrame", b_AImageDecoder_advanceFrame),
    TL_WRAP("AImageDecoder_rewind", b_AImageDecoder_rewind),
    TL_WRAP("AImageDecoder_getRepeatCount", b_AImageDecoder_getRepeatCount),
    TL_WRAP("AImageDecoder_resultToString", b_AImageDecoder_resultToString),
    TL_WRAP("AImageDecoder_createFrameInfo", b_AImageDecoder_createFrameInfo),
    TL_WRAP("AImageDecoder_deleteFrameInfo", b_AImageDecoder_deleteFrameInfo),
    TL_WRAP("AImageDecoder_getFrameInfo", b_AImageDecoder_getFrameInfo),
    TL_WRAP("AImageDecoderFrameInfo_getDurationNs", b_AImageDecoderFrameInfo_getDurationNs),
    TL_WRAP("AImageDecoderFrameInfo_getAlphaFlags", b_AImageDecoderFrameInfo_getAlphaFlags),
    /* AImageReader / AImage (libmediandk) */
    TL_WRAP("AImageReader_new", b_AImageReader_new),
    TL_WRAP("AImageReader_newWithUsage", b_AImageReader_newWithUsage),
    TL_WRAP("AImageReader_newWithDataSpace", b_AImageReader_newWithDataSpace),
    TL_WRAP("AImageReader_delete", b_AImageReader_delete),
    TL_WRAP("AImageReader_getWindow", b_AImageReader_getWindow),
    TL_WRAP("AImageReader_getFormat", b_AImageReader_getFormat),
    TL_WRAP("AImageReader_getWidth", b_AImageReader_getWidth),
    TL_WRAP("AImageReader_getHeight", b_AImageReader_getHeight),
    TL_WRAP("AImageReader_getMaxImages", b_AImageReader_getMaxImages),
    TL_WRAP("AImageReader_getWindowNativeHandle", b_AImageReader_getWindowNativeHandle),
    TL_WRAP("AImageReader_setImageListener", b_AImageReader_setImageListener),
    TL_WRAP("AImageReader_acquireNextImage", b_AImageReader_acquireNextImage),
    TL_WRAP("AImageReader_acquireLatestImage", b_AImageReader_acquireLatestImage),
    TL_WRAP("AImage_delete", b_AImage_delete),
    TL_WRAP("AImage_getWidth", b_AImage_getWidth),
    TL_WRAP("AImage_getHeight", b_AImage_getHeight),
    TL_WRAP("AImage_getFormat", b_AImage_getFormat),
    TL_WRAP("AImage_getTimestamp", b_AImage_getTimestamp),
    TL_WRAP("AImage_getDataSpace", b_AImage_getDataSpace),
    TL_WRAP("AImage_getNumberOfPlanes", b_AImage_getNumberOfPlanes),
    TL_WRAP("AImage_getPlaneData", b_AImage_getPlaneData),
    TL_WRAP("AImage_getPlaneRowStride", b_AImage_getPlaneRowStride),
    TL_WRAP("AImage_getPlanePixelStride", b_AImage_getPlanePixelStride),
    TL_WRAP("AImage_getCropRect", b_AImage_getCropRect),
    TL_WRAP("AImage_getHardwareBuffer", b_AImage_getHardwareBuffer),
    /* ACamera manager and metadata (libcamera2ndk) */
    TL_WRAP("ACameraManager_create", b_ACameraManager_create),
    TL_WRAP("ACameraManager_delete", b_ACameraManager_delete),
    TL_WRAP("ACameraManager_getCameraIdList", b_ACameraManager_getCameraIdList),
    TL_WRAP("ACameraManager_deleteCameraIdList", b_ACameraManager_deleteCameraIdList),
    TL_WRAP("ACameraManager_getCameraCharacteristics", b_ACameraManager_getCameraCharacteristics),
    TL_WRAP("ACameraManager_openCamera", b_ACameraManager_openCamera),
    TL_WRAP("ACameraManager_registerAvailabilityCallback", b_ACameraManager_registerAvailabilityCallback),
    TL_WRAP("ACameraManager_unregisterAvailabilityCallback", b_ACameraManager_unregisterAvailabilityCallback),
    TL_WRAP("ACameraManager_getCameraExtensionCharacteristics", b_ACameraManager_getCameraExtensionCharacteristics),
    TL_WRAP("ACameraMetadata_getConstEntry", b_ACameraMetadata_getConstEntry),
    TL_WRAP("ACameraMetadata_getAllTags", b_ACameraMetadata_getAllTags),
    TL_WRAP("ACameraMetadata_free", b_ACameraMetadata_free),
    /* ACamera device, requests, targets */
    TL_WRAP("ACameraDevice_close", b_ACameraDevice_close),
    TL_WRAP("ACameraDevice_getId", b_ACameraDevice_getId),
    TL_WRAP("ACameraDevice_createCaptureRequest", b_ACameraDevice_createCaptureRequest),
    TL_WRAP("ACameraDevice_createCaptureSession", b_ACameraDevice_createCaptureSession),
    TL_WRAP("ACameraDevice_createCaptureSessionWithSessionParameters", b_ACameraDevice_createCaptureSessionWithSessionParameters),
    TL_WRAP("ACameraDevice_createReprocessableCaptureSession", b_ACameraDevice_createReprocessableCaptureSession),
    TL_WRAP("ACameraDevice_isSessionConfigurationSupported", b_ACameraDevice_isSessionConfigurationSupported),
    TL_WRAP("ACameraOutputTarget_create", b_ACameraOutputTarget_create),
    TL_WRAP("ACameraOutputTarget_free", b_ACameraOutputTarget_free),
    TL_WRAP("ACameraOutputTarget_getWindow", b_ACameraOutputTarget_getWindow),
    TL_WRAP("ACaptureRequest_addTarget", b_ACaptureRequest_addTarget),
    TL_WRAP("ACaptureRequest_removeTarget", b_ACaptureRequest_removeTarget),
    TL_WRAP("ACaptureRequest_free", b_ACaptureRequest_free),
    TL_WRAP("ACaptureRequest_setEntry_u8", b_ACaptureRequest_setEntry_u8),
    TL_WRAP("ACaptureRequest_setEntry_i32", b_ACaptureRequest_setEntry_i32),
    TL_WRAP("ACaptureRequest_setEntry_f", b_ACaptureRequest_setEntry_f),
    TL_WRAP("ACaptureRequest_setEntry_i64", b_ACaptureRequest_setEntry_i64),
    TL_WRAP("ACaptureRequest_setEntry_d", b_ACaptureRequest_setEntry_d),
    TL_WRAP("ACaptureRequest_setEntry_rational", b_ACaptureRequest_setEntry_rational),
    TL_WRAP("ACaptureRequest_getConstEntry", b_ACaptureRequest_getConstEntry),
    TL_WRAP("ACaptureRequest_getAllTags", b_ACaptureRequest_getAllTags),
    /* ACamera capture session */
    TL_WRAP("ACaptureSessionOutput_create", b_ACaptureSessionOutput_create),
    TL_WRAP("ACaptureSessionOutput_free", b_ACaptureSessionOutput_free),
    TL_WRAP("ACaptureSessionOutputContainer_create", b_ACaptureSessionOutputContainer_create),
    TL_WRAP("ACaptureSessionOutputContainer_add", b_ACaptureSessionOutputContainer_add),
    TL_WRAP("ACaptureSessionOutputContainer_remove", b_ACaptureSessionOutputContainer_remove),
    TL_WRAP("ACaptureSessionOutputContainer_free", b_ACaptureSessionOutputContainer_free),
    TL_WRAP("ACameraCaptureSession_close", b_ACameraCaptureSession_close),
    TL_WRAP("ACameraCaptureSession_getDevice", b_ACameraCaptureSession_getDevice),
    TL_WRAP("ACameraCaptureSession_capture", b_ACameraCaptureSession_capture),
    TL_WRAP("ACameraCaptureSession_captureV2", b_ACameraCaptureSession_captureV2),
    TL_WRAP("ACameraCaptureSession_setRepeatingRequest", b_ACameraCaptureSession_setRepeatingRequest),
    TL_WRAP("ACameraCaptureSession_setRepeatingRequestV2", b_ACameraCaptureSession_setRepeatingRequestV2),
    TL_WRAP("ACameraCaptureSession_logicalCamera_capture", b_ACameraCaptureSession_logicalCamera_capture),
    TL_WRAP("ACameraCaptureSession_logicalCamera_setRepeatingRequest", b_ACameraCaptureSession_logicalCamera_setRepeatingRequest),
    TL_WRAP("ACameraCaptureSession_stopRepeating", b_ACameraCaptureSession_stopRepeating),
    TL_WRAP("ACameraCaptureSession_abortCaptures", b_ACameraCaptureSession_abortCaptures),
    TL_WRAP("ACameraCaptureSession_logicalCamera_captureV2", b_ACameraCaptureSession_logicalCamera_captureV2),
    TL_WRAP("ACameraCaptureSession_logicalCamera_setRepeatingRequestV2", b_ACameraCaptureSession_logicalCamera_setRepeatingRequestV2),
    TL_WRAP("ACameraCaptureSession_getInputSurface", b_ACameraCaptureSession_getInputSurface),
    TL_WRAP("ACameraDevice_createCaptureRequest_withPhysicalIds", b_ACameraDevice_createCaptureRequest_withPhysicalIds),
    TL_WRAP("ACaptureRequest_getPhysicalCameraId", b_ACaptureRequest_getPhysicalCameraId),
    TL_WRAP("ACaptureSessionOutput_createWithPhysicalCameraId", b_ACaptureSessionOutput_createWithPhysicalCameraId),
    TL_WRAP("ACameraExtensionCharacteristics_free", b_ACameraExtensionCharacteristics_free),
    TL_WRAP("ACameraExtensionCharacteristics_getExtensionKeys", b_ACameraExtensionCharacteristics_getExtensionKeys),
    TL_END
};
