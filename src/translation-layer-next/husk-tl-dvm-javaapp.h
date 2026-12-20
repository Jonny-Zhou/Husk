/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * A Java app (no engine library of its own to drive, or one driven from Java, such as libGDX) run on Husk's Dalvik runtime with
 * Husk's Java framework: the launcher activity is created and its lifecycle run by husk.AppRunner, a GLSurfaceView's renderer draws
 * on Husk's GL thread into the app's CAMetalLayer through ANGLE, and touches are queued here for the app's main thread.
 * The runtime must already be started (tl_dvm_start + tl_dvm_load_natives) with husk-framework.dex on the boot class path.
 */
#ifndef HUSK_TL_DVM_JAVAAPP_H
#define HUSK_TL_DVM_JAVAAPP_H

#include <stdbool.h>
#include <stddef.h>

typedef struct tl_javaapp_config {
    const char *apk_path;
    const char *data_dir;            /* the app's private folder */
    const char *package_name;        /* NULL: the manifest's */
    int width, height;               /* the screen, in pixels */
    float density;                   /* pixels per dp */
    void *metal_layer;
    const char *angle_egl, *angle_gles;
    const char *frame_dir;           /* host tests: frames written here */
    int frame_every;
    void (*vibrate)(int ms);
    void (*open_url)(const char *url);
    const char *framework_res;       /* the platform's resources (framework-res.apk): its resources.arsc, layouts, drawables */
    /* the host's side of the views: its keyboard for a focused text field (input type and IME options as EditorInfo has them),
       the clipboard (get returns a malloc'd string or NULL), the share sheet, the screen orientation the activity asks for */
    void (*show_keyboard)(int show, int input_type, int ime_options);
    void (*set_clipboard)(const char *utf8);
    char *(*get_clipboard)(void);
    void (*share)(const char *utf8);
    void (*set_orientation)(int android_orientation);
    void (*set_bars_hidden)(int hidden);   /* the app hid/showed the system bars: the host hides its own chrome */
    /* the system's file picker: MIME types comma-separated, as the intent gives them (any type, images, "application/pdf"); the host shows its document
       picker, copies what was picked into the app's folder and answers with tl_javaapp_documents_picked */
    void (*pick_documents)(const char *mime_types, int multiple);
    void (*bar_colors)(int status_color, int nav_color, int light_status, int light_nav, int status_visible, int nav_visible, int status_set, int nav_set);
    int insets[4];                   /* left, top, right, bottom: the screen's notch and home indicator, in pixels */
    bool night_mode;                 /* the phone is in dark mode: the app's configuration says UI_MODE_NIGHT_YES */
    int ui_mode_type;                /* Configuration UI_MODE_TYPE_*: 1 normal, 4 television (a leanback app) */
} tl_javaapp_config;

bool tl_javaapp_manifest(const char *apk, char *pkg, size_t pn, char *activity, size_t an, char *application, size_t apn);
bool tl_javaapp_start(const tl_javaapp_config *cfg);
void tl_javaapp_touch(int phase, int id, float x, float y);    /* surface pixels; phase 0 down, 1 move, 2 up, 3 cancel */
void tl_javaapp_key(int android_keycode, bool down);
void tl_javaapp_back(void);
void tl_javaapp_set_paused(bool paused);
/* The host keyboard's typing, to the focused text field: text, one delete before the cursor, the editor action (return), the
   keyboard closed by the host. */
void tl_javaapp_text(const char *utf8);
void tl_javaapp_text_delete(void);
void tl_javaapp_text_action(void);
void tl_javaapp_keyboard_closed(void);
/* The file picker closed: the copies of the n picked files (n = 0: the user cancelled). */
void tl_javaapp_documents_picked(const char *const *paths, int n);
/* The screen's insets changed (rotation), or the keyboard now covers ime_bottom pixels of it. */
void tl_javaapp_set_insets(int left, int top, int right, int bottom, int ime_bottom);
/* The surface changed size (the window resized, or the app turned landscape and the
 * host presents a swapped surface): the new size in pixels. The Java side relayouts
 * and hears onConfigurationChanged (or is recreated, as Android does). */
void tl_javaapp_resize(int width, int height);
/* Night mode flipped on the phone: the app's configuration follows. */
void tl_javaapp_set_night_mode(bool night);
unsigned long tl_javaapp_frames(void);
/* True once a frame with actual content has been presented (1.0.29). */
bool tl_javaapp_first_frame(void);
/* The runtime-ready gate (1.0.29): 0 preparing, 1 ready, 2 failed. The
 * app thread waits for 1 before running app code. */
void tl_javaapp_set_runtime_state(int state);
/* The display rotation the app hears (Surface.ROTATION_* 0..3, 1.0.29). */
void tl_javaapp_set_rotation(int rotation);
/* Configuration.fontScale from the host config (1.0.29), clamped 0.5..2. */
void tl_javaapp_set_font_scale(float scale);
bool tl_javaapp_ended(void);
bool tl_javaapp_clean_exit(void);
/* Why the app ended fatally (uncaught exception on its main thread); valid once tl_javaapp_ended(). */
const char *tl_javaapp_fatal_reason(void);
/* End the current Java app: the looper returns, the GL thread joins. Call before loading another. */
bool tl_javaapp_stop(void);   /* false: a thread is stuck in guest code; the process must restart for a fresh session */

#endif
