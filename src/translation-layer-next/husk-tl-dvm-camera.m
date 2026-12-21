/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * The camera for Java apps' android.hardware.camera2 and android.hardware.Camera
 * (husk.CameraNative's natives), over AVCaptureSession.
 *
 * One session per opened camera: an AVCaptureVideoDataOutput in 32BGRA feeds the preview
 * (frames queue latest-first; the Java side draws them into the app's Surfaces and converts
 * for ImageReader), and an AVCapturePhotoOutput takes JPEG stills. The video connection is
 * oriented to portrait so frames arrive upright the way Android's sensor-orientation math
 * presents them; the reported SENSOR_ORIENTATION stays the device's (90 back, 270 front)
 * for apps that do their own rotation. Focus/exposure points, zoom and torch map onto the
 * device controls. iOS camera authorization is requested on first open; a denial surfaces
 * as a failed open, which Java turns into the SecurityException Android throws.
 */
#import <AVFoundation/AVFoundation.h>
#import <CoreMedia/CoreMedia.h>
#import <CoreVideo/CoreVideo.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-gap.h"

void tl_log_line(const char *fmt, ...);
bool tl_media_render_pixelbuffer(void *pb, jobj *bitmap);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
static jvalue I(int32_t v) { jvalue r; r.j = (uint32_t)v; return r; }
static jvalue J(int64_t v) { jvalue r; r.j = v; return r; }
static jvalue Z(bool v) { jvalue r; r.j = v; return r; }
static jvalue L(void *p) { jvalue r; r.j = 0; r.l = p; return r; }

@interface HuskFrame : NSObject
@property (nonatomic) CVPixelBufferRef pb;
@property (nonatomic) int64_t ptsUs;
@end
@implementation HuskFrame
- (void)dealloc { if (_pb) CVPixelBufferRelease(_pb); }
@end

@interface HuskCamera : NSObject <AVCaptureVideoDataOutputSampleBufferDelegate, AVCapturePhotoCaptureDelegate>
@property (nonatomic, strong) AVCaptureSession *session;
@property (nonatomic, strong) AVCaptureDevice *device;
@property (nonatomic, strong) AVCaptureDeviceInput *input;
@property (nonatomic, strong) AVCaptureVideoDataOutput *videoOut;
@property (nonatomic, strong) AVCapturePhotoOutput *photoOut;
@property (nonatomic, strong) NSMutableArray<HuskFrame *> *frames;
@property (nonatomic, strong) NSLock *lock;
@property (nonatomic, strong) dispatch_semaphore_t photoSem;
@property (nonatomic, strong) NSData *photoData;
@property (nonatomic) int photoW, photoH;
@property (nonatomic) int64_t frameCount;
@end

@implementation HuskCamera
- (void)captureOutput:(AVCaptureOutput *)output didOutputSampleBuffer:(CMSampleBufferRef)sb fromConnection:(AVCaptureConnection *)conn
{
    CVPixelBufferRef pb = CMSampleBufferGetImageBuffer(sb);
    if (!pb) return;
    HuskFrame *f = [HuskFrame new];
    f.pb = CVPixelBufferRetain(pb);
    CMTime pts = CMSampleBufferGetPresentationTimeStamp(sb);
    f.ptsUs = CMTIME_IS_VALID(pts) ? (int64_t)(CMTimeGetSeconds(pts) * 1e6) : 0;
    [self.lock lock];
    [self.frames addObject:f];
    while (self.frames.count > 3) [self.frames removeObjectAtIndex:0];
    self.frameCount++;
    [self.lock unlock];
}
- (void)captureOutput:(AVCapturePhotoOutput *)output didFinishProcessingPhoto:(AVCapturePhoto *)photo error:(NSError *)error
{
    if (!error) {
        self.photoData = [photo fileDataRepresentation];
        NSDictionary *exif = photo.metadata[(NSString *)kCGImagePropertyExifDictionary];
        self.photoW = [exif[(NSString *)kCGImagePropertyExifPixelXDimension] intValue];
        self.photoH = [exif[(NSString *)kCGImagePropertyExifPixelYDimension] intValue];
    }
    dispatch_semaphore_signal(self.photoSem);
}
@end

static HuskCamera *CAM(jvalue v) { return (__bridge HuskCamera *)(void *)(uintptr_t)v.j; }

/* ------------------------------------------------------------------ discovery */

static NSArray<AVCaptureDevice *> *cameras(void)
{
    AVCaptureDeviceDiscoverySession *s = [AVCaptureDeviceDiscoverySession
        discoverySessionWithDeviceTypes:@[ AVCaptureDeviceTypeBuiltInWideAngleCamera ]
                              mediaType:AVMediaTypeVideo
                               position:AVCaptureDevicePositionUnspecified];
    NSMutableArray *out = [NSMutableArray array];
    for (AVCaptureDevice *d in s.devices) if (d.position == AVCaptureDevicePositionBack) [out addObject:d];
    for (AVCaptureDevice *d in s.devices) if (d.position == AVCaptureDevicePositionFront) [out addObject:d];
    return out;
}

static AVCaptureDevice *device_for_id(NSString *cid)
{
    NSArray<AVCaptureDevice *> *all = cameras();
    int i = cid.intValue;
    return (i >= 0 && i < (int)all.count) ? all[i] : nil;
}

NAT(C_ids)
{
    (void)self;
    NSArray<AVCaptureDevice *> *all = cameras();
    jobj *arr = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)all.count);
    arr->cls = tl_jni_class("[Ljava/lang/String;");
    arr->refs = 1u << 30;
    for (NSUInteger i = 0; i < all.count; i++)
        arr->oarr.v[i] = tl_jni_new_string([NSString stringWithFormat:@"%lu", (unsigned long)i].UTF8String);
    *ret = L(arr);
    return true;
}

/* info(id, long[] nums, Object[] objs):
 * nums = { facing (0 front, 1 back), sensorOrientation, flash, maxW, maxH, fpsMin, fpsMax, focalBits, maxZoomBits, minFocusBits }
 * objs = { String[] previewSizes "WxH", String[] jpegSizes, int[] fpsRanges (lo,hi pairs), float[] focalLengths, float[] apertures } */
NAT(C_info)
{
    (void)self;
    const char *idc = tl_jni_string(a[0].l);
    AVCaptureDevice *dev = idc ? device_for_id(tl_nsstring(idc)) : nil;
    if (!dev) { *ret = Z(false); return true; }
    int64_t *nums = a[1].l ? (int64_t *)((jobj *)a[1].l)->arr.data : NULL;
    jobj *objs = a[2].l;
    NSMutableArray<NSString *> *sizes = [NSMutableArray array];
    NSMutableSet<NSString *> *seen = [NSMutableSet set];
    int maxW = 0, maxH = 0, fpsMin = 1000, fpsMax = 0;
    NSMutableArray<NSNumber *> *ranges = [NSMutableArray array];
    NSMutableSet<NSString *> *seenRange = [NSMutableSet set];
    float focal = 0;
    for (AVCaptureDeviceFormat *f in dev.formats) {
        CMVideoDimensions d = CMVideoFormatDescriptionGetDimensions(f.formatDescription);
        if (d.width <= 0) continue;
        NSString *s = [NSString stringWithFormat:@"%dx%d", d.width, d.height];
        if (![seen containsObject:s]) { [seen addObject:s]; [sizes addObject:s]; }
        if (d.width * d.height > maxW * maxH) { maxW = d.width; maxH = d.height; }
        for (AVFrameRateRange *r in f.videoSupportedFrameRateRanges) {
            int lo = (int)lround(r.minFrameRate), hi = (int)lround(r.maxFrameRate);
            NSString *k = [NSString stringWithFormat:@"%d-%d", lo, hi];
            if (![seenRange containsObject:k]) {
                [seenRange addObject:k];
                [ranges addObject:@(lo)]; [ranges addObject:@(hi)];
            }
            if (lo < fpsMin) fpsMin = lo;
            if (hi > fpsMax) fpsMax = hi;
        }
        if (!focal && f.videoFieldOfView > 1) {
            double fov = f.videoFieldOfView * M_PI / 180.0;
            focal = (float)(d.width / (2.0 * tan(fov / 2.0)) * 0.0056);   /* rough mm on a phone-class sensor */
        }
    }
    [sizes sortUsingComparator:^NSComparisonResult(NSString *x, NSString *y) {
        NSArray *xp = [x componentsSeparatedByString:@"x"], *yp = [y componentsSeparatedByString:@"x"];
        long xa = [xp[0] intValue] * (long)[xp[1] intValue], ya = [yp[0] intValue] * (long)[yp[1] intValue];
        return xa < ya ? NSOrderedDescending : (xa > ya ? NSOrderedAscending : NSOrderedSame);
    }];
    if (fpsMin == 1000) fpsMin = 15;
    if (!fpsMax) fpsMax = 30;
    if (nums) {
        nums[0] = dev.position == AVCaptureDevicePositionFront ? 0 : 1;
        nums[1] = dev.position == AVCaptureDevicePositionFront ? 270 : 90;
        nums[2] = dev.hasFlash ? 1 : 0;
        nums[3] = maxW; nums[4] = maxH; nums[5] = fpsMin; nums[6] = fpsMax;
        float f1 = focal > 0 ? focal : 4.0f; int32_t fb; memcpy(&fb, &f1, 4); nums[7] = fb;
        float z = (float)dev.maxAvailableVideoZoomFactor; memcpy(&fb, &z, 4); nums[8] = fb;
        float mf = 0.1f; memcpy(&fb, &mf, 4); nums[9] = fb;   /* diopters: ~10 cm minimum focus */
    }
    if (objs && objs->oarr.len >= 5) {
        jobj *sz = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)sizes.count);
        sz->cls = tl_jni_class("[Ljava/lang/String;"); sz->refs = 1u << 30;
        for (NSUInteger i = 0; i < sizes.count; i++) sz->oarr.v[i] = tl_jni_new_string(sizes[i].UTF8String);
        objs->oarr.v[0] = sz;
        objs->oarr.v[1] = sz;
        jobj *fr = tl_jni_new_prim_array('I', (uint32_t)ranges.count);
        fr->refs = 1u << 30;
        for (NSUInteger i = 0; i < ranges.count; i++) ((int32_t *)fr->arr.data)[i] = ranges[i].intValue;
        objs->oarr.v[2] = fr;
        jobj *fo = tl_jni_new_prim_array('F', 1);
        fo->refs = 1u << 30;
        ((float *)fo->arr.data)[0] = focal > 0 ? focal : 4.0f;
        objs->oarr.v[3] = fo;
        jobj *ap = tl_jni_new_prim_array('F', 1);
        ap->refs = 1u << 30;
        ((float *)ap->arr.data)[0] = 1.8f;
        objs->oarr.v[4] = ap;
    }
    *ret = Z(true);
    return true;
}

/* ------------------------------------------------------------------ session */

/* Sessions are pooled per camera id (1.0.41): the Java camera2 layer and the
 * NDK camera layer (husk-tl-ndk-media.c) share one AVCaptureSession and one
 * frame queue per camera instead of fighting over the device input. The
 * pool holds the camera; each opener holds a count, and the session stops
 * and leaves the pool when the last count goes. */
static NSMutableDictionary<NSString *, HuskCamera *> *g_pool;
static NSMutableDictionary<NSString *, NSNumber *> *g_pool_refs;
static NSLock *g_pool_lock;

static void pool_init(void)
{
    static dispatch_once_t once;
    dispatch_once(&once, ^{
        g_pool = [NSMutableDictionary dictionary];
        g_pool_refs = [NSMutableDictionary dictionary];
        g_pool_lock = [NSLock new];
    });
}

/* err: 0 ok, 1 authorization denied, 2 no such camera / input failed */
static HuskCamera *pool_open(NSString *cid, int *err)
{
    pool_init();
    AVCaptureDevice *dev = cid ? device_for_id(cid) : nil;
    if (!dev) { if (err) *err = 2; return nil; }
    AVAuthorizationStatus st = [AVCaptureDevice authorizationStatusForMediaType:AVMediaTypeVideo];
    if (st == AVAuthorizationStatusNotDetermined) {
        dispatch_semaphore_t sem = dispatch_semaphore_create(0);
        [AVCaptureDevice requestAccessForMediaType:AVMediaTypeVideo completionHandler:^(BOOL granted) {
            dispatch_semaphore_signal(sem);
        }];
        dispatch_semaphore_wait(sem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)60 * NSEC_PER_SEC));
        st = [AVCaptureDevice authorizationStatusForMediaType:AVMediaTypeVideo];
    }
    if (st != AVAuthorizationStatusAuthorized) {
        tl_log_line("camera: authorization denied (status %ld)", (long)st);
        if (err) *err = 1;
        return nil;
    }
    [g_pool_lock lock];
    HuskCamera *cam = g_pool[cid];
    if (cam) {
        g_pool_refs[cid] = @(g_pool_refs[cid].intValue + 1);
        [g_pool_lock unlock];
        if (err) *err = 0;
        return cam;
    }
    cam = [HuskCamera new];
    cam.device = dev;
    cam.frames = [NSMutableArray array];
    cam.lock = [NSLock new];
    cam.session = [AVCaptureSession new];
    NSError *nerr = nil;
    cam.input = [AVCaptureDeviceInput deviceInputWithDevice:dev error:&nerr];
    if (!cam.input || ![cam.session canAddInput:cam.input]) {
        tl_log_line("camera: input failed: %s", nerr ? nerr.localizedDescription.UTF8String : "?");
        [g_pool_lock unlock];
        if (err) *err = 2;
        return nil;
    }
    [cam.session addInput:cam.input];
    g_pool[cid] = cam;
    g_pool_refs[cid] = @1;
    [g_pool_lock unlock];
    if (err) *err = 0;
    return cam;
}

static void pool_close(HuskCamera *cam)
{
    if (!cam) return;
    pool_init();
    [g_pool_lock lock];
    NSString *found = nil;
    for (NSString *cid in g_pool) if (g_pool[cid] == cam) { found = cid; break; }
    bool last = true;
    if (found) {
        int refs = g_pool_refs[found].intValue - 1;
        if (refs > 0) { g_pool_refs[found] = @(refs); last = false; }
        else { [g_pool removeObjectForKey:found]; [g_pool_refs removeObjectForKey:found]; }
    }
    [g_pool_lock unlock];
    if (last && cam.session.isRunning) [cam.session stopRunning];
}

NAT(C_open)
{
    (void)self;
    const char *idc = tl_jni_string(a[0].l);
    int err = 2;
    HuskCamera *cam = idc ? pool_open(tl_nsstring(idc), &err) : nil;
    if (!cam) { *ret = J(err == 1 ? -1 : 0); return true; }
    *ret = J((int64_t)(uintptr_t)(__bridge_retained void *)cam);
    return true;
}

/* configure(h, previewW, previewH, fps, wantStill) */
NAT(C_configure)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (!cam) { *ret = Z(false); return true; }
    int pw = a[1].i, ph = a[2].i, fps = a[3].i;
    bool wantStill = a[4].z;
    AVCaptureSession *s = cam.session;
    bool wasRunning = s.isRunning;
    if (wasRunning) [s stopRunning];
    [s beginConfiguration];
    if (cam.videoOut) { [s removeOutput:cam.videoOut]; cam.videoOut = nil; }
    if (cam.photoOut) { [s removeOutput:cam.photoOut]; cam.photoOut = nil; }
    /* pick the format closest to the requested preview size */
    AVCaptureDeviceFormat *best = nil;
    long bestScore = LONG_MAX;
    for (AVCaptureDeviceFormat *f in cam.device.formats) {
        CMVideoDimensions d = CMVideoFormatDescriptionGetDimensions(f.formatDescription);
        if (d.width <= 0) continue;
        long score = labs((long)d.width - pw) + labs((long)d.height - ph);
        if (fps > 0) {
            bool ok = false;
            for (AVFrameRateRange *r in f.videoSupportedFrameRateRanges) if (fps >= r.minFrameRate && fps <= r.maxFrameRate) ok = true;
            if (!ok) score += 100000;
        }
        if (score < bestScore) { bestScore = score; best = f; }
    }
    NSError *err = nil;
    if (best && [cam.device lockForConfiguration:&err]) {
        cam.device.activeFormat = best;
        if (fps > 0) {
            cam.device.activeVideoMinFrameDuration = CMTimeMake(1, fps);
            cam.device.activeVideoMaxFrameDuration = CMTimeMake(1, fps);
        }
        if ([cam.device isFocusModeSupported:AVCaptureFocusModeContinuousAutoFocus]) cam.device.focusMode = AVCaptureFocusModeContinuousAutoFocus;
        if ([cam.device isExposureModeSupported:AVCaptureExposureModeContinuousAutoExposure]) cam.device.exposureMode = AVCaptureExposureModeContinuousAutoExposure;
        [cam.device unlockForConfiguration];
    }
    AVCaptureVideoDataOutput *vo = [AVCaptureVideoDataOutput new];
    vo.videoSettings = @{ (NSString *)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_32BGRA) };
    vo.alwaysDiscardsLateVideoFrames = YES;
    [vo setSampleBufferDelegate:cam queue:dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0)];
    if ([s canAddOutput:vo]) {
        [s addOutput:vo];
        cam.videoOut = vo;
        AVCaptureConnection *conn = [vo connectionWithMediaType:AVMediaTypeVideo];
        if (@available(iOS 17.0, *)) { if ([conn isVideoRotationAngleSupported:90]) conn.videoRotationAngle = 90; }
        else if (conn.isVideoOrientationSupported) conn.videoOrientation = AVCaptureVideoOrientationPortrait;
        if (cam.device.position == AVCaptureDevicePositionFront && conn.isVideoMirroringSupported) conn.automaticallyAdjustsVideoMirroring = NO, conn.videoMirrored = YES;
    }
    if (wantStill) {
        AVCapturePhotoOutput *po = [AVCapturePhotoOutput new];
        if ([s canAddOutput:po]) { [s addOutput:po]; cam.photoOut = po; }
    }
    [s commitConfiguration];
    if (wasRunning) [s startRunning];
    *ret = Z(cam.videoOut != nil);
    return true;
}

NAT(C_start)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (cam && !cam.session.isRunning) [cam.session startRunning];
    return true;
}

NAT(C_stop)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (cam && cam.session.isRunning) [cam.session stopRunning];
    return true;
}

/* nextFrame(h, long[] info) -> frame handle; info = { ptsUs, width, height } */
NAT(C_nextFrame)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (!cam) { *ret = J(0); return true; }
    HuskFrame *f = nil;
    [cam.lock lock];
    if (cam.frames.count) { f = cam.frames.firstObject; [cam.frames removeObjectAtIndex:0]; }
    [cam.lock unlock];
    if (!f) { *ret = J(0); return true; }
    int64_t *info = a[1].l ? (int64_t *)((jobj *)a[1].l)->arr.data : NULL;
    if (info) {
        info[0] = f.ptsUs;
        info[1] = (int64_t)CVPixelBufferGetWidth(f.pb);
        info[2] = (int64_t)CVPixelBufferGetHeight(f.pb);
    }
    *ret = J((int64_t)(uintptr_t)(__bridge_retained void *)f);
    return true;
}

NAT(C_renderFrame)
{
    (void)self;
    HuskFrame *f = (__bridge HuskFrame *)(void *)(uintptr_t)a[0].j;
    *ret = Z(f && tl_media_render_pixelbuffer(f.pb, a[1].l));
    return true;
}

NAT(C_freeFrame)
{
    (void)self;
    (void)(__bridge_transfer HuskFrame *)(void *)(uintptr_t)a[0].j;
    return true;
}

/* captureStill(h, flashMode 0 off 1 on 2 auto, long[] info) -> JPEG bytes; info = { width, height } */
NAT(C_captureStill)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (!cam || !cam.photoOut) { *ret = L(NULL); return true; }
    if (!cam.session.isRunning) [cam.session startRunning];
    cam.photoData = nil; cam.photoW = 0; cam.photoH = 0;
    cam.photoSem = dispatch_semaphore_create(0);
    AVCapturePhotoSettings *settings = [AVCapturePhotoSettings photoSettings];
    settings.flashMode = a[1].i == 1 ? AVCaptureFlashModeOn : (a[1].i == 2 ? AVCaptureFlashModeAuto : AVCaptureFlashModeOff);
    [cam.photoOut capturePhotoWithSettings:settings delegate:cam];
    if (dispatch_semaphore_wait(cam.photoSem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)8 * NSEC_PER_SEC)) != 0 || !cam.photoData) {
        tl_log_line("camera: still capture timed out");
        *ret = L(NULL); return true;
    }
    int64_t *info = a[2].l ? (int64_t *)((jobj *)a[2].l)->arr.data : NULL;
    if (info) { info[0] = cam.photoW; info[1] = cam.photoH; }
    jobj *arr = tl_jni_new_prim_array('B', (uint32_t)cam.photoData.length);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, cam.photoData.bytes, cam.photoData.length);
    *ret = L(arr);
    return true;
}

NAT(C_setTorch)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (cam && cam.device.hasTorch) {
        NSError *err = nil;
        if ([cam.device lockForConfiguration:&err]) {
            cam.device.torchMode = a[1].z ? AVCaptureTorchModeOn : AVCaptureTorchModeOff;
            [cam.device unlockForConfiguration];
        }
    }
    return true;
}

/* setFocusPoint(h, x, y): normalized 0..1 in the upright preview */
NAT(C_setFocusPoint)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (!cam) return true;
    float x = a[1].f, y = a[2].f;
    /* AVCapture points are in the sensor's landscape frame: (x,y) upright -> (y, 1-x) for the back camera */
    CGPoint p = cam.device.position == AVCaptureDevicePositionFront ? CGPointMake(y, x) : CGPointMake(y, 1.0f - x);
    NSError *err = nil;
    if ([cam.device lockForConfiguration:&err]) {
        if (cam.device.isFocusPointOfInterestSupported) {
            cam.device.focusPointOfInterest = p;
            if ([cam.device isFocusModeSupported:AVCaptureFocusModeAutoFocus]) cam.device.focusMode = AVCaptureFocusModeAutoFocus;
        }
        if (cam.device.isExposurePointOfInterestSupported) {
            cam.device.exposurePointOfInterest = p;
            if ([cam.device isExposureModeSupported:AVCaptureExposureModeAutoExpose]) cam.device.exposureMode = AVCaptureExposureModeAutoExpose;
        }
        [cam.device unlockForConfiguration];
    }
    return true;
}

NAT(C_setZoom)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (!cam) return true;
    float z = a[1].f;
    NSError *err = nil;
    if ([cam.device lockForConfiguration:&err]) {
        CGFloat max = cam.device.maxAvailableVideoZoomFactor;
        cam.device.videoZoomFactor = z < 1 ? 1 : (z > max ? max : z);
        [cam.device unlockForConfiguration];
    }
    return true;
}

NAT(C_close)
{
    (void)self;
    HuskCamera *cam = CAM(a[0]);
    if (cam) {
        pool_close(cam);
        (void)(__bridge_transfer HuskCamera *)(void *)(uintptr_t)a[0].j;
    }
    return true;
}

/* ------------------------------------------------- the NDK camera's bridge (1.0.41)
 * libcamera2ndk (husk-tl-ndk-media.c) drives the same pooled sessions as the
 * Java layer above, through plain C so the NDK surface can stay a .c file. */

#include "husk-tl-ndk-media.h"

int tl_cam_bridge_count(void) { return (int)cameras().count; }

bool tl_cam_bridge_id(int index, char *out, size_t cap)
{
    if (!out || !cap || index < 0 || index >= tl_cam_bridge_count()) return false;
    snprintf(out, cap, "%d", index);
    return true;
}

bool tl_cam_bridge_info(const char *cid, tl_cam_info *out)
{
    if (!cid || !out) return false;
    AVCaptureDevice *dev = device_for_id(tl_nsstring(cid));
    if (!dev) return false;
    memset(out, 0, sizeof(*out));
    out->facing = dev.position == AVCaptureDevicePositionFront ? 0 : 1;
    out->sensor_orientation = dev.position == AVCaptureDevicePositionFront ? 270 : 90;
    out->flash = dev.hasFlash ? 1 : 0;
    NSMutableArray<NSString *> *sizes = [NSMutableArray array];
    NSMutableSet<NSString *> *seen = [NSMutableSet set];
    NSMutableSet<NSString *> *seenRange = [NSMutableSet set];
    out->fps_min = 1000;
    for (AVCaptureDeviceFormat *f in dev.formats) {
        CMVideoDimensions d = CMVideoFormatDescriptionGetDimensions(f.formatDescription);
        if (d.width <= 0) continue;
        NSString *s = [NSString stringWithFormat:@"%dx%d", d.width, d.height];
        if (![seen containsObject:s]) { [seen addObject:s]; [sizes addObject:s]; }
        if (d.width * d.height > out->max_w * out->max_h) { out->max_w = d.width; out->max_h = d.height; }
        for (AVFrameRateRange *r in f.videoSupportedFrameRateRanges) {
            int lo = (int)lround(r.minFrameRate), hi = (int)lround(r.maxFrameRate);
            NSString *k = [NSString stringWithFormat:@"%d-%d", lo, hi];
            if (![seenRange containsObject:k] && out->nranges < 16) {
                [seenRange addObject:k];
                out->fps_ranges[out->nranges][0] = lo;
                out->fps_ranges[out->nranges][1] = hi;
                out->nranges++;
            }
            if (lo < out->fps_min) out->fps_min = lo;
            if (hi > out->fps_max) out->fps_max = hi;
        }
        if (!out->focal_mm && f.videoFieldOfView > 1) {
            double fov = f.videoFieldOfView * M_PI / 180.0;
            out->focal_mm = (float)(d.width / (2.0 * tan(fov / 2.0)) * 0.0056);
        }
    }
    [sizes sortUsingComparator:^NSComparisonResult(NSString *x, NSString *y) {
        NSArray *xp = [x componentsSeparatedByString:@"x"], *yp = [y componentsSeparatedByString:@"x"];
        long xa = [xp[0] intValue] * (long)[xp[1] intValue], ya = [yp[0] intValue] * (long)[yp[1] intValue];
        return xa < ya ? NSOrderedDescending : (xa > ya ? NSOrderedAscending : NSOrderedSame);
    }];
    for (NSString *s in sizes) {
        if (out->nsizes >= 32) break;
        snprintf(out->sizes[out->nsizes++], sizeof(out->sizes[0]), "%s", s.UTF8String);
    }
    if (out->fps_min == 1000) out->fps_min = 15;
    if (!out->fps_max) out->fps_max = 30;
    if (!out->focal_mm) out->focal_mm = 4.0f;
    out->max_zoom = (float)dev.maxAvailableVideoZoomFactor;
    if (out->max_zoom < 1) out->max_zoom = 1;
    out->min_focus_diopters = 0.1f;
    return true;
}

void *tl_cam_bridge_open(const char *cid, int *err)
{
    HuskCamera *cam = cid ? pool_open(tl_nsstring(cid), err) : nil;
    if (!cam && err && !*err) *err = 2;
    return cam ? (__bridge_retained void *)cam : NULL;
}

bool tl_cam_bridge_configure(void *h, int w, int hgt, int fps, bool want_still)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (!cam) return false;
    jvalue a[5];
    a[0].j = (int64_t)(uintptr_t)h;
    a[1].i = w; a[2].i = hgt; a[3].i = fps; a[4].z = want_still;
    jvalue ret;
    return C_configure(NULL, a, &ret) && ret.z;
}

void tl_cam_bridge_start(void *h)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (cam && !cam.session.isRunning) [cam.session startRunning];
}

void tl_cam_bridge_stop(void *h)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (cam && cam.session.isRunning) [cam.session stopRunning];
}

void *tl_cam_bridge_next_frame(void *h, int64_t *pts_us, int *w, int *hgt)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (!cam) return NULL;
    HuskFrame *f = nil;
    [cam.lock lock];
    if (cam.frames.count) { f = cam.frames.firstObject; [cam.frames removeObjectAtIndex:0]; }
    [cam.lock unlock];
    if (!f) return NULL;
    if (pts_us) *pts_us = f.ptsUs;
    if (w) *w = (int)CVPixelBufferGetWidth(f.pb);
    if (hgt) *hgt = (int)CVPixelBufferGetHeight(f.pb);
    return CVPixelBufferRetain(f.pb);
}

uint8_t *tl_cam_bridge_capture_still(void *h, int flash_mode, int *w, int *hgt, size_t *len)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (!cam || !cam.photoOut) return NULL;
    if (!cam.session.isRunning) [cam.session startRunning];
    cam.photoData = nil; cam.photoW = 0; cam.photoH = 0;
    cam.photoSem = dispatch_semaphore_create(0);
    AVCapturePhotoSettings *settings = [AVCapturePhotoSettings photoSettings];
    settings.flashMode = flash_mode == 1 ? AVCaptureFlashModeOn : (flash_mode == 2 ? AVCaptureFlashModeAuto : AVCaptureFlashModeOff);
    [cam.photoOut capturePhotoWithSettings:settings delegate:cam];
    if (dispatch_semaphore_wait(cam.photoSem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)8 * NSEC_PER_SEC)) != 0 || !cam.photoData) {
        tl_log_line("camera: still capture timed out");
        return NULL;
    }
    if (w) *w = cam.photoW;
    if (hgt) *hgt = cam.photoH;
    if (len) *len = cam.photoData.length;
    uint8_t *out = malloc(cam.photoData.length ? cam.photoData.length : 1);
    if (out) memcpy(out, cam.photoData.bytes, cam.photoData.length);
    return out;
}

void tl_cam_bridge_set_torch(void *h, bool on)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (cam && cam.device.hasTorch) {
        NSError *err = nil;
        if ([cam.device lockForConfiguration:&err]) {
            cam.device.torchMode = on ? AVCaptureTorchModeOn : AVCaptureTorchModeOff;
            [cam.device unlockForConfiguration];
        }
    }
}

void tl_cam_bridge_set_zoom(void *h, float ratio)
{
    HuskCamera *cam = (__bridge HuskCamera *)h;
    if (!cam) return;
    NSError *err = nil;
    if ([cam.device lockForConfiguration:&err]) {
        CGFloat max = cam.device.maxAvailableVideoZoomFactor;
        cam.device.videoZoomFactor = ratio < 1 ? 1 : (ratio > max ? max : ratio);
        [cam.device unlockForConfiguration];
    }
}

void tl_cam_bridge_close(void *h)
{
    if (!h) return;
    pool_close((__bridge HuskCamera *)h);
    (void)(__bridge_transfer HuskCamera *)h;
}

static const struct { const char *name, *sig; dvm_native_fn fn; } k_camera[] = {
    { "cameraIds", "()[Ljava/lang/String;", C_ids },
    { "cameraInfo", "(Ljava/lang/String;[J[Ljava/lang/Object;)Z", C_info },
    { "open", "(Ljava/lang/String;)J", C_open },
    { "configure", "(JIIIZ)Z", C_configure },
    { "start", "(J)V", C_start },
    { "stop", "(J)V", C_stop },
    { "nextFrame", "(J[J)J", C_nextFrame },
    { "renderFrame", "(JLandroid/graphics/Bitmap;)Z", C_renderFrame },
    { "freeFrame", "(J)V", C_freeFrame },
    { "captureStill", "(JI[J)[B", C_captureStill },
    { "setTorch", "(JZ)V", C_setTorch },
    { "setFocusPoint", "(JFF)V", C_setFocusPoint },
    { "setZoom", "(JF)V", C_setZoom },
    { "close", "(J)V", C_close },
    { NULL, NULL, NULL },
};

dvm_native_fn tl_camera_native(const char *name, const char *sig);
dvm_native_fn tl_camera_native(const char *name, const char *sig)
{
    for (int i = 0; k_camera[i].name; i++) if (!strcmp(k_camera[i].name, name) && !strcmp(k_camera[i].sig, sig)) return k_camera[i].fn;
    return NULL;
}
