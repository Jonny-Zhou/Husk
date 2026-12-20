/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * EGL and OpenGL ES for guest code, over ANGLE.
 *
 * Android's EGL is a C API like any other and ANGLE implements it over Metal, so most calls
 * go straight through. What this layer adds:
 *
 *   - the display is made as an ANGLE/Metal display, whatever the guest asked for;
 *   - the guest's window is an ANativeWindow, which becomes a CAMetalLayer on the phone and,
 *     for tests on a Mac, an off-screen buffer whose contents are saved as images;
 *   - a few GLES functions take stack arguments that AAPCS64 (the guest) and Apple's ABI (ANGLE)
 *     lay out differently; those get adapters;
 *   - GLES names are resolved through eglGetProcAddress, which is how Android apps find them.
 */
#ifndef HUSK_TL_EGL_H
#define HUSK_TL_EGL_H

#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

/*
 * Load ANGLE. `egl_path` / `gles_path` are the two libraries (gles_path may be NULL when one library
 * holds both, as on the phone). With `frame_dir` set the guest's window is off-screen and every
 * `frame_every`th presented frame is written there as a BMP.
 */
/* Describe the driver as OpenGL ES 3.1 and write the game's "#version 310 es" shaders down to 300 es (see husk-tl-egl-es31.inc) */
void tl_egl_es31_shim(bool on);
void tl_egl_offscreen_windows(bool on);     /* window surfaces are off-screen buffers: the layer belongs to another API (Vulkan) */
bool tl_egl_init(const char *egl_path, const char *gles_path, const char *frame_dir, int frame_every);

/* The address of a GLES/EGL function by name, adapters first, or NULL. */
void *tl_egl_resolve(const char *name);

/* The Java compositor's present surface: the real window surface on the
 * layer, never the composited pbuffer guest windows get (1.0.32).
 * EGL handles are void* in every translation unit here. */
void *tl_egl_create_present_surface(void *d, void *cfg, void *win);

unsigned long tl_egl_frames_presented(void);

/*
 * Bar-color sampling for the host's immersive bars (ZC Droid 1.0.18): at most
 * twice a second, the swap of the real window surface reads back two thin
 * strips of the frame it is about to present -- the first rows of app content
 * below the top (status-bar) inset and the last rows above the bottom
 * (navigation-bar) inset -- and averages each into an ARGB color. The host
 * tints its bars with the app's declared bar colors when it set any, and with
 * these sampled edge colors otherwise. Insets are surface pixels, told by the
 * host whenever they change; the sample getter returns 0 until a frame has
 * been sampled, and its sequence number advances on every new sample.
 */
void tl_egl_set_bar_sample_insets(int top_px, int bottom_px);
int tl_egl_bar_sample(unsigned *top_argb, unsigned *bottom_argb, unsigned long *seq);

/*
 * Present watchdog (1.0.28): ANGLE's Metal swap acquires the next drawable
 * from the CAMetalLayer pool (maximumDrawableCount, 3). Presented drawables
 * recycle only once CoreAnimation displays them; when the layer is not being
 * displayed (guest window visibility/scene state in the container, a stale
 * pool after a resize), the pool starves and the next swap blocks inside
 * ANGLE with no error and no timeout -- the render thread wedges, frames
 * stop, and the screen stays black (com.catgo / org.fossify.math, 2026-12-20:
 * frames stuck at 3 and 2, exactly the pool depth).
 *
 * The swap wrapper therefore times every real swap, and a watchdog thread
 * names a swap still in flight after 2 s (`egl: swap blocked ...`) and walks
 * a recovery ladder through the host callback: step 1 at 2 s (dump layer
 * state, flush the CA transaction, re-apply geometry), step 2 at 4 s (reset
 * the drawable pool), step 3 at 8 s (recovery exhausted: present failure is
 * declared, `tl_egl_present_failed()` turns true, and the host shows the
 * failure and exits cleanly so the window can be reopened -- a retryable
 * failure, never a black-screen wedge). A swap that completes after being
 * flagged reports step 0 (recovered) and clears the failure.
 *
 * The host also publishes layer presentability: while the layer is not
 * presentable (no window, app not active, view hidden) swaps are skipped
 * (counted, logged) instead of entering ANGLE, so an occluded window cannot
 * exhaust the pool in the first place.
 */
void tl_egl_set_layer_state(int attached, int visible, int w, int h);
void tl_egl_set_present_recovery(void (*cb)(int step, unsigned long swap_no, double blocked_s));
unsigned long tl_egl_swap_attempts(void);
unsigned long tl_egl_swap_completed(void);
unsigned long tl_egl_swap_skipped(void);
unsigned long tl_egl_swap_inflight_ms(void);
int tl_egl_present_failed(void);

#ifdef __cplusplus
}
#endif

#endif /* HUSK_TL_EGL_H */
