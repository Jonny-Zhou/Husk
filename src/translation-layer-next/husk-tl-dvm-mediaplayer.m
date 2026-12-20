/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * AVPlayer under Java apps' android.media.MediaPlayer (husk.MediaPlayerNative's natives).
 *
 * MediaPlayer is how TV and video apps that do not carry ExoPlayer play: they hand it an HLS playlist or a progressive
 * URL and expect a picture. The core's old MediaPlayer downloaded the whole file and played only its sound, so every
 * such app showed nothing (a live playlist never finished downloading at all). AVPlayer does the whole chain the
 * platform way -- playlist parsing, segment fetching with the app's headers, hardware decode -- and this bridge pulls
 * its frames out as pixel buffers for the Java side to draw into the app's Surface, the same presentation path the
 * MediaCodec bridge uses. Formats AVPlayer does not play (MKV, AVI, Ogg...) report unsupported and the Java side
 * falls back to the audio decoder or says so honestly.
 */
#import <AVFoundation/AVFoundation.h>
#import <CoreMedia/CoreMedia.h>
#import <CoreVideo/CoreVideo.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-gap.h"

void tl_log_line(const char *fmt, ...);
bool tl_media_render_pixelbuffer(void *pb, jobj *bitmap);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
static jvalue I(int32_t v) { jvalue r; r.j = (uint32_t)v; return r; }
static jvalue J(int64_t v) { jvalue r; r.j = v; return r; }
static jvalue Z(bool v) { jvalue r; r.j = v; return r; }

enum { EV_NONE = 0, EV_ENDED = 1, EV_ERROR = 2, EV_SEEK_DONE = 3, EV_BUFFERING_START = 4, EV_BUFFERING_END = 5, EV_SIZE = 6, EV_FIRST_FRAME = 7 };

@interface HuskMP : NSObject
@property (nonatomic, strong) AVPlayer *player;
@property (nonatomic, strong) AVPlayerItem *item;
@property (nonatomic, strong) AVPlayerItemVideoOutput *output;
@property (nonatomic, assign) int vw, vh;
@property (nonatomic, assign) BOOL firstFrame;
@property (nonatomic, assign) CMTime lastFrameTime;
- (void)push:(int)ev;
- (int)poll;
@end

@implementation HuskMP {
    int _events[32];
    int _head, _tail;
    pthread_mutex_t _lock;
    BOOL _buffering;
}
- (instancetype)init {
    if ((self = [super init])) {
        pthread_mutex_init(&_lock, NULL);
        _lastFrameTime = kCMTimeInvalid;
    }
    return self;
}
- (void)push:(int)ev {
    pthread_mutex_lock(&_lock);
    int next = (_tail + 1) % 32;
    if (next != _head) { _events[_tail] = ev; _tail = next; }
    pthread_mutex_unlock(&_lock);
}
- (int)poll {
    pthread_mutex_lock(&_lock);
    int ev = EV_NONE;
    if (_head != _tail) { ev = _events[_head]; _head = (_head + 1) % 32; }
    pthread_mutex_unlock(&_lock);
    return ev;
}
- (void)observeValueForKeyPath:(NSString *)keyPath ofObject:(id)object change:(NSDictionary *)change context:(void *)context {
    if ([keyPath isEqualToString:@"status"]) {
        if (self.item.status == AVPlayerItemStatusFailed) {
            NSError *e = self.item.error;
            tl_log_line("mediaplayer: playback failed (%s %ld)", e ? e.domain.UTF8String : "?", e ? (long)e.code : 0L);
            [self push:EV_ERROR];
        }
    } else if ([keyPath isEqualToString:@"presentationSize"]) {
        CGSize s = self.item.presentationSize;
        int w = (int)s.width, h = (int)s.height;
        if (w > 0 && h > 0 && (w != self.vw || h != self.vh)) {
            self.vw = w; self.vh = h;
            tl_log_line("mediaplayer: video size %dx%d", w, h);
            [self push:EV_SIZE];
        }
    } else if ([keyPath isEqualToString:@"playbackBufferEmpty"]) {
        if (self.item.playbackBufferEmpty && !_buffering) { _buffering = YES; [self push:EV_BUFFERING_START]; }
    } else if ([keyPath isEqualToString:@"playbackLikelyToKeepUp"]) {
        if (self.item.playbackLikelyToKeepUp && _buffering) { _buffering = NO; [self push:EV_BUFFERING_END]; }
    }
}
- (void)ended:(NSNotification *)n { (void)n; [self push:EV_ENDED]; }
- (void)failed:(NSNotification *)n {
    NSError *e = n.userInfo[AVPlayerItemFailedToPlayToEndTimeErrorKey];
    tl_log_line("mediaplayer: failed to play to the end (%s %ld)", e ? e.domain.UTF8String : "?", e ? (long)e.code : 0L);
    [self push:EV_ERROR];
}
- (void)teardown {
    if (self.item) {
        [self.item removeObserver:self forKeyPath:@"status"];
        [self.item removeObserver:self forKeyPath:@"presentationSize"];
        [self.item removeObserver:self forKeyPath:@"playbackBufferEmpty"];
        [self.item removeObserver:self forKeyPath:@"playbackLikelyToKeepUp"];
        [[NSNotificationCenter defaultCenter] removeObserver:self name:AVPlayerItemDidPlayToEndTimeNotification object:self.item];
        [[NSNotificationCenter defaultCenter] removeObserver:self name:AVPlayerItemFailedToPlayToEndTimeNotification object:self.item];
        if (self.output) [self.item removeOutput:self.output];
    }
    [self.player pause];
    [self.player replaceCurrentItemWithPlayerItem:nil];
    self.item = nil; self.output = nil; self.player = nil;
}
@end

static HuskMP *MP(jvalue v) { return (__bridge HuskMP *)(void *)(uintptr_t)v.j; }

NAT(P_create)
{
    (void)self; (void)a;
    HuskMP *mp = [[HuskMP alloc] init];
    *ret = J((int64_t)(uintptr_t)(__bridge_retained void *)mp);
    return true;
}

static NSDictionary *parse_headers(const char *h)
{
    if (!h || !*h) return nil;
    NSMutableDictionary *d = [NSMutableDictionary dictionary];
    NSString *s = [NSString stringWithUTF8String:h];
    for (NSString *line in [s componentsSeparatedByString:@"\n"]) {
        NSRange c = [line rangeOfString:@":"];
        if (c.location == NSNotFound) continue;
        NSString *k = [[line substringToIndex:c.location] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet];
        NSString *v = [[line substringFromIndex:c.location + 1] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet];
        if (k.length) d[k] = v;
    }
    return d.count ? d : nil;
}

NAT(P_open)
{
    (void)self;
    HuskMP *mp = MP(a[0]);
    const char *url = tl_jni_string(a[1].l);
    const char *headers = tl_jni_string(a[2].l);
    if (!mp || !url) { *ret = I(-2); return true; }
    NSString *us = [NSString stringWithUTF8String:url];
    NSURL *u = [us hasPrefix:@"http://"] || [us hasPrefix:@"https://"] ? [NSURL URLWithString:us] : [NSURL fileURLWithPath:us];
    if (!u) { *ret = I(-2); return true; }
    NSDictionary *hd = parse_headers(headers);
    NSDictionary *opts = hd ? @{ @"AVURLAssetHTTPHeaderFieldsKey": hd } : nil;
    AVURLAsset *asset = [AVURLAsset URLAssetWithURL:u options:opts];
    /* AVPlayer's own chain does the playlist and segment work; what the log
     * needs is whether the source answered and whether its format plays */
    __block int result = -2;
    dispatch_semaphore_t sem = dispatch_semaphore_create(0);
    [asset loadValuesAsynchronouslyForKeys:@[ @"tracks", @"duration", @"playable" ] completionHandler:^{
        NSError *err = nil;
        AVKeyValueStatus st = [asset statusOfValueForKey:@"tracks" error:&err];
        if (st == AVKeyValueStatusLoaded && asset.playable) result = 0;
        else if (err && ([err.domain isEqualToString:AVFoundationErrorDomain] && (err.code == AVErrorFileFormatNotRecognized || err.code == AVErrorFileFailedToParse || err.code == AVErrorNoCompatibleAlternatesForExternalDisplay))) result = -1;
        else if (st == AVKeyValueStatusLoaded && !asset.playable) result = -1;
        if (result != 0 && err) tl_log_line("mediaplayer: %s refused (%s %ld)", url, err.domain.UTF8String, (long)err.code);
        dispatch_semaphore_signal(sem);
    }];
    if (dispatch_semaphore_wait(sem, dispatch_time(DISPATCH_TIME_NOW, 15 * NSEC_PER_SEC)) != 0) {
        tl_log_line("mediaplayer: %s did not answer in 15s", url);
        *ret = I(-2);
        return true;
    }
    if (result != 0) {
        if (result == -1) tl_gap_note("codec", "mediaplayer format AVPlayer cannot play", 0);
        *ret = I(result);
        return true;
    }
    AVPlayerItem *item = [AVPlayerItem playerItemWithAsset:asset];
    NSDictionary *vattrs = @{ (NSString *)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_32BGRA) };
    AVPlayerItemVideoOutput *out = [[AVPlayerItemVideoOutput alloc] initWithPixelBufferAttributes:vattrs];
    [item addOutput:out];
    mp.item = item;
    mp.output = out;
    mp.vw = 0; mp.vh = 0; mp.firstFrame = NO; mp.lastFrameTime = kCMTimeInvalid;
    [item addObserver:mp forKeyPath:@"status" options:0 context:NULL];
    [item addObserver:mp forKeyPath:@"presentationSize" options:0 context:NULL];
    [item addObserver:mp forKeyPath:@"playbackBufferEmpty" options:0 context:NULL];
    [item addObserver:mp forKeyPath:@"playbackLikelyToKeepUp" options:0 context:NULL];
    [[NSNotificationCenter defaultCenter] addObserver:mp selector:@selector(ended:) name:AVPlayerItemDidPlayToEndTimeNotification object:item];
    [[NSNotificationCenter defaultCenter] addObserver:mp selector:@selector(failed:) name:AVPlayerItemFailedToPlayToEndTimeNotification object:item];
    if (!mp.player) mp.player = [AVPlayer playerWithPlayerItem:item];
    else [mp.player replaceCurrentItemWithPlayerItem:item];
    /* the item may already know its size */
    CGSize ps = item.presentationSize;
    if (ps.width > 0 && ps.height > 0) { mp.vw = (int)ps.width; mp.vh = (int)ps.height; }
    int dur = CMTIME_IS_INDEFINITE(asset.duration) ? -1 : (int)(CMTimeGetSeconds(asset.duration) * 1000);
    tl_log_line("mediaplayer: opened %s (video %dx%d, duration %dms)", url, mp.vw, mp.vh, dur);
    *ret = I(0);
    return true;
}

NAT(P_hasVideo) { (void)self; HuskMP *mp = MP(a[0]); *ret = Z(mp && [mp.item.asset tracksWithMediaType:AVMediaTypeVideo].count > 0); return true; }
NAT(P_videoWidth) { (void)self; HuskMP *mp = MP(a[0]); *ret = I(mp ? mp.vw : 0); return true; }
NAT(P_videoHeight) { (void)self; HuskMP *mp = MP(a[0]); *ret = I(mp ? mp.vh : 0); return true; }
NAT(P_durationMs)
{
    (void)self; HuskMP *mp = MP(a[0]);
    if (!mp || !mp.item) { *ret = I(-1); return true; }
    CMTime d = mp.item.duration;
    *ret = I(CMTIME_IS_INDEFINITE(d) || !CMTIME_IS_VALID(d) ? -1 : (int)(CMTimeGetSeconds(d) * 1000));
    return true;
}
NAT(P_play) { (void)self; (void)ret; HuskMP *mp = MP(a[0]); if (mp) [mp.player play]; return true; }
NAT(P_pause) { (void)self; (void)ret; HuskMP *mp = MP(a[0]); if (mp) [mp.player pause]; return true; }
NAT(P_seek)
{
    (void)self; (void)ret; HuskMP *mp = MP(a[0]);
    if (mp) {
        CMTime t = CMTimeMake(a[1].i, 1000);
        [mp.player seekToTime:t toleranceBefore:kCMTimeZero toleranceAfter:kCMTimeZero completionHandler:^(BOOL done) { if (done) [mp push:EV_SEEK_DONE]; }];
    }
    return true;
}
NAT(P_positionMs)
{
    (void)self; HuskMP *mp = MP(a[0]);
    if (!mp || !mp.item) { *ret = I(0); return true; }
    CMTime t = [mp.item currentTime];
    *ret = I(CMTIME_IS_VALID(t) ? (int)(CMTimeGetSeconds(t) * 1000) : 0);
    return true;
}
NAT(P_bufferedMs)
{
    (void)self; HuskMP *mp = MP(a[0]);
    if (!mp || !mp.item) { *ret = I(0); return true; }
    int end = 0;
    for (NSValue *v in mp.item.loadedTimeRanges) {
        CMTimeRange r = [v CMTimeRangeValue];
        int e = (int)(CMTimeGetSeconds(CMTimeAdd(r.start, r.duration)) * 1000);
        if (e > end) end = e;
    }
    *ret = I(end);
    return true;
}
NAT(P_setVolume) { (void)self; (void)ret; HuskMP *mp = MP(a[0]); if (mp) mp.player.volume = a[1].f; return true; }
NAT(P_pollEvent) { (void)self; HuskMP *mp = MP(a[0]); *ret = I(mp ? [mp poll] : EV_NONE); return true; }
NAT(P_nextFrame)
{
    (void)self; HuskMP *mp = MP(a[0]);
    if (!mp || !mp.item || !mp.output || mp.item.status != AVPlayerItemStatusReadyToPlay) { *ret = J(0); return true; }
    CMTime t = [mp.item currentTime];
    if (CMTIME_IS_VALID(mp.lastFrameTime) && CMTimeCompare(t, mp.lastFrameTime) == 0) { *ret = J(0); return true; }
    CVPixelBufferRef pb = [mp.output copyPixelBufferForItemTime:t itemTimeForDisplay:NULL];
    if (!pb) { *ret = J(0); return true; }
    mp.lastFrameTime = t;
    if (!mp.firstFrame) { mp.firstFrame = YES; [mp push:EV_FIRST_FRAME]; tl_log_line("mediaplayer: first frame at %lldms", (long long)(CMTimeGetSeconds(t) * 1000)); }
    *ret = J((int64_t)(uintptr_t)pb);
    return true;
}
NAT(P_renderFrame)
{
    (void)self;
    *ret = Z(tl_media_render_pixelbuffer((void *)(uintptr_t)a[0].j, a[1].l));
    return true;
}
NAT(P_freeFrame)
{
    (void)self; (void)ret;
    CVPixelBufferRef pb = (CVPixelBufferRef)(uintptr_t)a[0].j;
    if (pb) CVPixelBufferRelease(pb);
    return true;
}
NAT(P_destroy)
{
    (void)self; (void)ret;
    HuskMP *mp = MP(a[0]);
    if (mp) {
        [mp teardown];
        (void)(__bridge_transfer HuskMP *)(void *)(uintptr_t)a[0].j;
    }
    return true;
}

static const struct { const char *name, *sig; dvm_native_fn fn; } k_mp[] = {
    { "create", "()J", P_create },
    { "open", "(JLjava/lang/String;Ljava/lang/String;)I", P_open },
    { "hasVideo", "(J)Z", P_hasVideo },
    { "videoWidth", "(J)I", P_videoWidth },
    { "videoHeight", "(J)I", P_videoHeight },
    { "durationMs", "(J)I", P_durationMs },
    { "play", "(J)V", P_play },
    { "pause", "(J)V", P_pause },
    { "seek", "(JI)V", P_seek },
    { "positionMs", "(J)I", P_positionMs },
    { "bufferedMs", "(J)I", P_bufferedMs },
    { "setVolume", "(JF)V", P_setVolume },
    { "pollEvent", "(J)I", P_pollEvent },
    { "nextFrame", "(J)J", P_nextFrame },
    { "renderFrame", "(JLandroid/graphics/Bitmap;)Z", P_renderFrame },
    { "freeFrame", "(J)V", P_freeFrame },
    { "destroy", "(J)V", P_destroy },
    { NULL, NULL, NULL },
};
dvm_native_fn tl_mediaplayer_native(const char *name, const char *sig)
{
    for (int i = 0; k_mp[i].name; i++) if (!strcmp(k_mp[i].name, name) && !strcmp(k_mp[i].sig, sig)) return k_mp[i].fn;
    return NULL;
}
