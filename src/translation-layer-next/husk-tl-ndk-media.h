/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Bridges shared by the NDK media surface (husk-tl-ndk-media.c: libmediandk's
 * AImageDecoder/AImageReader/AImage and libcamera2ndk's ACamera) and the
 * implementations it stands on:
 *
 *   - still-image decoding: husk-tl-dvm-graphics.c's ImageIO decoder, the same
 *     one BitmapFactory/ImageDecoder use for Java apps;
 *   - camera frames: husk-tl-dvm-camera.m's AVCapture sessions, pooled per
 *     camera id so a Java camera2 app and an NDK camera app looking at the same
 *     camera share one session and one frame queue;
 *   - ANativeWindow: husk-tl-bionic-ndk.c's windows, extended with reader
 *     windows whose producer side feeds an AImageReader.
 */
#ifndef HUSK_TL_NDK_MEDIA_H
#define HUSK_TL_NDK_MEDIA_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ------------------------------------------------------- image decoding */

/* Header facts of an encoded image (frame 0): pixel size, frame count (1 for a
 * still), whether it carries alpha, its EXIF orientation (1-8, 0 for none)
 * and its MIME type ("image/jpeg", ...). False when ImageIO cannot read the
 * header at all. Any out pointer may be NULL. */
bool tl_gfx_image_header(const uint8_t *data, size_t len, int *w, int *h,
                         int *frame_count, int *has_alpha, int *orientation,
                         char *mime, size_t mime_cap);

/* Decode one frame to premultiplied RGBA8888, rows top first, stride ow*4,
 * scaled to tw x th (either may be <= 0 for the natural size) and, when
 * orient is set, turned upright per the EXIF orientation the way Android's
 * ImageDecoder presents it. *out is malloc'd; the caller frees it. */
bool tl_gfx_image_decode_rgba(const uint8_t *data, size_t len, int frame,
                              int tw, int th, bool orient,
                              uint8_t **out, int *ow, int *oh);

/* A frame's display duration in nanoseconds (animated images), 0 when the
 * format carries none. */
int64_t tl_gfx_image_frame_duration_ns(const uint8_t *data, size_t len, int frame);

/* ------------------------------------------------------------ the camera */

typedef struct {
    int facing;             /* 0 front, 1 back */
    int sensor_orientation; /* 90 back, 270 front */
    int flash;              /* 1 when the device has a flash */
    int max_w, max_h;
    int fps_min, fps_max;
    float focal_mm;
    float max_zoom;
    float min_focus_diopters;
    char sizes[32][24];     /* "WxH", largest first */
    int nsizes;
    int fps_ranges[16][2];
    int nranges;
} tl_cam_info;

int  tl_cam_bridge_count(void);
bool tl_cam_bridge_id(int index, char *out, size_t cap);
bool tl_cam_bridge_info(const char *id, tl_cam_info *out);

/* Open (or join) the pooled session for a camera id. *err: 0 ok, 1 camera
 * authorization denied, 2 no such camera / input failed. The handle is the
 * pooled HuskCamera; pair every open with a close. */
void *tl_cam_bridge_open(const char *id, int *err);
bool  tl_cam_bridge_configure(void *h, int w, int hgt, int fps, bool want_still);
void  tl_cam_bridge_start(void *h);
void  tl_cam_bridge_stop(void *h);
/* The oldest queued preview frame as a retained CVPixelBufferRef (32BGRA,
 * upright); the caller CFReleases it. NULL when no frame is queued yet. */
void *tl_cam_bridge_next_frame(void *h, int64_t *pts_us, int *w, int *hgt);
/* A JPEG still, malloc'd (the caller frees it); flash_mode 0 off, 1 on, 2 auto. */
uint8_t *tl_cam_bridge_capture_still(void *h, int flash_mode, int *w, int *hgt, size_t *len);
void  tl_cam_bridge_set_torch(void *h, bool on);
void  tl_cam_bridge_set_zoom(void *h, float ratio);
void  tl_cam_bridge_close(void *h);

/* ------------------------------------------------------- reader windows */

/* An ANativeWindow whose producer side is an AImageReader (husk-tl-bionic-ndk.c).
 * The window holds one reference; AImageReader_getWindow hands out another. */
void *tl_nwindow_new_reader(int w, int h, int format, void *reader);
void *tl_nwindow_reader(void *window);                 /* the AImageReader, or NULL */
void  tl_nwindow_set_reader(void *window, void *reader);
void  tl_nwindow_acquire_ref(void *window);
void  tl_nwindow_release_ref(void *window);

/* Frames into a reader (husk-tl-ndk-media.c), from the codec renderer and
 * from ANativeWindow_lock/unlockAndPost on a reader window. */
void tl_ndkmedia_offer_pixelbuffer(void *reader, void *pixel_buffer, int64_t pts_ns);
void tl_ndkmedia_offer_packed(void *reader, const void *pixels, int w, int h, int format, int64_t pts_ns);

#ifdef __cplusplus
}
#endif

#endif /* HUSK_TL_NDK_MEDIA_H */
