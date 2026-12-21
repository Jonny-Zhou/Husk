/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Java apps on Husk's Dalvik runtime: the natives of Husk's Java framework (husk.Native, android.opengl.GLES20), the GL thread a
 * GLSurfaceView's renderer runs on, the touch queue, and the driver that starts an app (husk.AppRunner).
 *
 * The framework itself is Java (src/java-framework): Activity, View, Handler and the rest are classes run by the interpreter. What
 * they cannot do in Java is here.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-dvm-javaapp.h"
#include "husk-tl-dvm-gl.h"
#include "husk-tl-aosp.h"
#include "husk-tl-dvm.h"

#include <CoreFoundation/CoreFoundation.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "husk-tl-bionic.h"
#include "husk-tl-egl.h"
#include "husk-tl-internal.h"
#include "husk-tl-ld.h"

void tl_nwindow_configure(int w, int h, void *layer);
void tl_nwindow_resize(int w, int h);
void *tl_nwindow_get(void);

static struct {
    tl_javaapp_config cfg;
    char apk[1024], data[512], ext[512], pkg[200], activity[260], application[260], frame_dir[512], angle_egl[600], angle_gles[600];
    pthread_mutex_t q_lock;
    atomic_bool clean_exit;   /* the app finished its last activity (Back at the root): a clean end, not a crash */
    int32_t q[4096]; int qn;                    /* packed input events: phase, id, x bits, y bits */
    atomic_ulong frames;
    atomic_bool ended, paused, render_requested, force_present, gl_surface_recreated, app_done, gl_done;
    atomic_bool first_content;   /* a frame with actual content has been presented (1.0.29): the host's loading overlay lifts on this, not on the initial clear */
    atomic_int runtime_state;    /* 0: the Dalvik runtime is still preparing, 1: ready, 2: failed (1.0.29 prepare gate) */
    atomic_int display_rotation; /* Surface.ROTATION_* the app hears (1.0.29): set by the host as the presentation turns */
    atomic_int font_scale_milli; /* Configuration.fontScale x1000 from the host config (1.0.29); 0 = unset (1.0) */
    char fatal_reason[256];   /* set when ended: why the app's main thread died, for the host's death marker */
    jobj *gl_view, *gl_renderer;
    int gl_version;
    pthread_t gl_thread, app_thread;
    bool gl_started, app_started, gl_thread_started;   /* gl_started: the app's GLSurfaceView renderer was handed over (N_startGL) */
    jobj *content;
    char fwres[1024];
    tl_zip fwres_zip; bool fwres_tried, fwres_ok;
    pthread_mutex_t t_lock;
    char **text; int ntext, ctext;              /* typed text waiting for Native.pollText: "t<text>", "d", "e", "h" */
    int insets[5];                              /* left, top, right, bottom, keyboard */
    pthread_mutex_t pause_mu;       /* the render thread's paused wait (1.0.42) */
    pthread_cond_t pause_cv;
} A = { .q_lock = PTHREAD_MUTEX_INITIALIZER, .t_lock = PTHREAD_MUTEX_INITIALIZER, .pause_mu = PTHREAD_MUTEX_INITIALIZER, .pause_cv = PTHREAD_COND_INITIALIZER };

static jvalue L(void *p) { jvalue v; v.j = 0; v.l = p; return v; }
static jvalue I(int32_t i) { jvalue v; v.j = (uint32_t)i; return v; }
static jvalue J(int64_t j) { jvalue v; v.j = j; return v; }
static jvalue F(float f) { jvalue v; v.j = 0; v.f = f; return v; }

/* ================================================================== GL helpers for the generated natives */

void *gl_fn(const char *name) { return tl_egl_resolve(name); }

const char *gl_str(jobj *s) { return s ? tl_jni_string(s) : NULL; }

void *gl_array(jobj *arr, int32_t offset)
{
    if (!arr) return NULL;
    if (arr->kind == TL_K_PRIM_ARRAY) return (uint8_t *)arr->arr.data + (size_t)offset * arr->arr.esz;
    return NULL;
}

/* A java.nio buffer's address: a direct one's memory, or a heap one's backing array, from its position. */
void *gl_buffer(jobj *b)
{
    if (!b) return NULL;
    static dvm_field *f_addr, *f_pos, *f_shift;
    dvm_class *bc = dvm_class_of(dvm_class_named("java/nio/Buffer"));
    if (!f_addr && bc) { f_addr = dvm_find_field(bc, "address", false); f_pos = dvm_find_field(bc, "position", false); f_shift = dvm_find_field(bc, "_elementSizeShift", false); }
    if (!f_addr) return NULL;
    jvalue *s = dvm_slots(b);
    int64_t addr = s[f_addr->slot].j;
    int32_t pos = f_pos ? s[f_pos->slot].i : 0, shift = f_shift ? s[f_shift->slot].i : 0;
    if (addr) return (void *)(uintptr_t)(addr + ((int64_t)pos << shift));
    /* a heap buffer: hb (its array) and offset, on the concrete class */
    dvm_class *c = dvm_class_of(dvm_object_class(b));
    dvm_field *hb = c ? dvm_find_field(c, "hb", false) : NULL, *off = c ? dvm_find_field(c, "offset", false) : NULL;
    if (!hb) return NULL;
    jobj *arr = s[hb->slot].l;
    if (!arr || arr->kind != TL_K_PRIM_ARRAY) return NULL;
    int32_t o = off ? s[off->slot].i : 0;
    return (uint8_t *)arr->arr.data + ((int64_t)(o + pos) << shift);
}

/* ---- the GLES20 calls that hand back strings, written by hand */

static jobj *jstr(const char *s) { return dvm_new_string_utf8(s ? s : ""); }
#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)

NAT(G_glGetString)
{
    (void)self;
    const unsigned char *(*f)(uint32_t) = gl_fn("glGetString");
    const unsigned char *s = f ? f((uint32_t)a[0].i) : NULL;
    *ret = L(s ? jstr((const char *)s) : NULL);
    return true;
}
static jobj *info_log(const char *getiv, const char *getlog, int32_t obj)
{
    void (*iv)(uint32_t, uint32_t, int32_t *) = gl_fn(getiv);
    void (*lg)(uint32_t, int32_t, int32_t *, char *) = gl_fn(getlog);
    int32_t len = 0;
    if (iv) iv((uint32_t)obj, 0x8B84 /* GL_INFO_LOG_LENGTH */, &len);
    if (len <= 0 || !lg) return jstr("");
    char *buf = calloc(1, (size_t)len + 1);
    lg((uint32_t)obj, len, NULL, buf);
    jobj *r = jstr(buf);
    free(buf);
    return r;
}
NAT(G_glGetProgramInfoLog) { (void)self; *ret = L(info_log("glGetProgramiv", "glGetProgramInfoLog", a[0].i)); return true; }
NAT(G_glGetShaderInfoLog) { (void)self; *ret = L(info_log("glGetShaderiv", "glGetShaderInfoLog", a[0].i)); return true; }
NAT(G_glGetShaderSource)
{
    (void)self;
    void (*f)(uint32_t, int32_t, int32_t *, char *) = gl_fn("glGetShaderSource");
    char buf[65536] = "";
    if (f) f((uint32_t)a[0].i, sizeof(buf), NULL, buf);
    *ret = L(jstr(buf));
    return true;
}
static jobj *active(const char *fn, int32_t program, int32_t index, int32_t *size, int32_t *type)
{
    void (*f)(uint32_t, uint32_t, int32_t, int32_t *, int32_t *, uint32_t *, char *) = gl_fn(fn);
    char name[512] = ""; int32_t len = 0, sz = 0; uint32_t ty = 0;
    if (f) f((uint32_t)program, (uint32_t)index, sizeof(name), &len, &sz, &ty, name);
    if (size) *size = sz;
    if (type) *type = (int32_t)ty;
    return jstr(name);
}
NAT(G_glGetActiveAttrib6)
{
    (void)self;
    *ret = L(active("glGetActiveAttrib", a[0].i, a[1].i, gl_array(a[2].l, a[3].i), gl_array(a[4].l, a[5].i)));
    return true;
}
NAT(G_glGetActiveAttrib4) { (void)self; *ret = L(active("glGetActiveAttrib", a[0].i, a[1].i, gl_buffer(a[2].l), gl_buffer(a[3].l))); return true; }
NAT(G_glGetActiveUniform6)
{
    (void)self;
    *ret = L(active("glGetActiveUniform", a[0].i, a[1].i, gl_array(a[2].l, a[3].i), gl_array(a[4].l, a[5].i)));
    return true;
}
NAT(G_glGetActiveUniform4) { (void)self; *ret = L(active("glGetActiveUniform", a[0].i, a[1].i, gl_buffer(a[2].l), gl_buffer(a[3].l))); return true; }
static void active11(const char *fn, const jvalue *a)
{
    void (*f)(uint32_t, uint32_t, int32_t, int32_t *, int32_t *, uint32_t *, char *) = gl_fn(fn);
    if (f) f((uint32_t)a[0].i, (uint32_t)a[1].i, a[2].i, gl_array(a[3].l, a[4].i), gl_array(a[5].l, a[6].i), gl_array(a[7].l, a[8].i), gl_array(a[9].l, a[10].i));
}
NAT(G_glGetActiveAttrib11) { (void)self; (void)ret; active11("glGetActiveAttrib", a); return true; }
NAT(G_glGetActiveUniform11) { (void)self; (void)ret; active11("glGetActiveUniform", a); return true; }

NAT(G_glShaderSource)
{
    (void)self; (void)ret;
    void (*f)(uint32_t, int32_t, const char *const *, const int32_t *) = gl_fn("glShaderSource");
    const char *src = gl_str(a[1].l);
    if (f && src) f((uint32_t)a[0].i, 1, &src, NULL);
    return true;
}

static const gl_native k_gles_special[] = {
    { "glShaderSource", "(ILjava/lang/String;)V", G_glShaderSource },
    { "glGetString", "(I)Ljava/lang/String;", G_glGetString },
    { "glGetProgramInfoLog", "(I)Ljava/lang/String;", G_glGetProgramInfoLog },
    { "glGetShaderInfoLog", "(I)Ljava/lang/String;", G_glGetShaderInfoLog },
    { "glGetShaderSource", "(I)Ljava/lang/String;", G_glGetShaderSource },
    { "glGetActiveAttrib", "(II[II[II)Ljava/lang/String;", G_glGetActiveAttrib6 },
    { "glGetActiveAttrib", "(IILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)Ljava/lang/String;", G_glGetActiveAttrib4 },
    { "glGetActiveUniform", "(II[II[II)Ljava/lang/String;", G_glGetActiveUniform6 },
    { "glGetActiveUniform", "(IILjava/nio/IntBuffer;Ljava/nio/IntBuffer;)Ljava/lang/String;", G_glGetActiveUniform4 },
    { "glGetActiveAttrib", "(III[II[II[II[BI)V", G_glGetActiveAttrib11 },
    { "glGetActiveUniform", "(III[II[II[II[BI)V", G_glGetActiveUniform11 },
    { NULL, NULL, NULL },
};

/* ================================================================== husk.Native */

NAT(N_log)
{
    (void)self; (void)ret;
    static const char lv[] = "??VDIWEF";
    int p = a[0].i;
    tl_log_line("%c/%s: %s", p >= 0 && p < 8 ? lv[p] : '?', tl_jni_string(a[1].l) ? tl_jni_string(a[1].l) : "", tl_jni_string(a[2].l) ? tl_jni_string(a[2].l) : "");
    return true;
}
/* Assets: the app's APK first, then its splits and asset packs (a Play install keeps a game's data in an install-time asset pack). */
static const tl_zip_entry *asset_find(const char *n, const tl_zip **zout)
{
    /* "/lib/x.so": a file from the APK's root (openNonAssetFd), which asset names never start with */
    char path[1024]; if (n && n[0] == '/') snprintf(path, sizeof(path), "%s", n + 1); else snprintf(path, sizeof(path), "assets/%s", n ? n : "");
    for (int i = 0; i < 16; i++) {
        const tl_zip *z = tl_ld_apk_at(i);
        if (!z) { if (i == 0) continue; break; }
        const tl_zip_entry *e = tl_zip_find(z, path);
        if (e) { if (zout) *zout = z; return e; }
    }
    return NULL;
}
NAT(N_readAsset)
{
    (void)self;
    const tl_zip *z = NULL;
    const tl_zip_entry *e = asset_find(tl_jni_string(a[0].l), &z);
    if (!e) { *ret = L(NULL); return true; }
    const uint8_t *d; size_t len; bool owned; char err[160];
    if (!tl_zip_data(z, e, (size_t)1 << 30, &d, &len, &owned, err, sizeof(err))) { *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('B', (uint32_t)len);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, d, len);
    if (owned) free((void *)d);
    *ret = L(arr);
    return true;
}
NAT(N_listAssets)
{
    (void)self;
    const char *dir = tl_jni_string(a[0].l);
    char prefix[1024]; snprintf(prefix, sizeof(prefix), "assets/%s%s", dir ? dir : "", dir && *dir ? "/" : "");
    size_t pl = strlen(prefix);
    char **names = NULL; int n = 0, cap = 0;
    for (int zi = 0; zi < 16; zi++) {
        const tl_zip *z = tl_ld_apk_at(zi);
        if (!z) { if (zi == 0) continue; break; }
        for (size_t i = 0; i < z->count; i++) {
            const char *en = z->entries[i].name;
            if (strncmp(en, prefix, pl)) continue;
            const char *rest = en + pl;
            if (!*rest) continue;
            size_t l = strcspn(rest, "/");
            bool dup = false;
            for (int k = 0; k < n && !dup; k++) dup = strlen(names[k]) == l && !strncmp(names[k], rest, l);
            if (dup) continue;
            if (n == cap) { cap = cap ? cap * 2 : 32; names = realloc(names, (size_t)cap * sizeof(*names)); }
            names[n++] = strndup(rest, l);
        }
    }
    jobj *arr = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)n);
    arr->cls = tl_jni_class("[Ljava/lang/String;");
    arr->refs = 1u << 30;
    for (int i = 0; i < n; i++) { arr->oarr.v[i] = jstr(names[i]); free(names[i]); }
    free(names);
    *ret = L(arr);
    return true;
}
/* An asset stored (not compressed) can be read straight out of its APK: a file descriptor and offset, as Android gives them. */
NAT(N_assetFd)
{
    (void)self;
    const tl_zip *z = NULL;
    const tl_zip_entry *e = asset_find(tl_jni_string(a[0].l), &z);
    if (!e || e->method != 0) { *ret = J(-1); return true; }
    const uint8_t *lh = z->map + e->local_offset;
    uint64_t data = e->local_offset + 30 + (lh[26] | lh[27] << 8) + (lh[28] | lh[29] << 8);
    int fd = z == tl_ld_apk_at(0) ? open(A.apk, O_RDONLY) : dup(z->fd);
    *ret = J(fd < 0 ? -1 : ((int64_t)fd << 40) | (int64_t)data);
    return true;
}
NAT(N_assetLength) { (void)self; const tl_zip_entry *e = asset_find(tl_jni_string(a[0].l), NULL); *ret = J(e ? (int64_t)e->usize : -1); return true; }
NAT(N_dataDir) { (void)self; (void)a; *ret = L(jstr(A.data)); return true; }
NAT(N_externalDir) { (void)self; (void)a; *ret = L(jstr(A.ext)); return true; }
NAT(N_packageName) { (void)self; (void)a; *ret = L(jstr(A.pkg)); return true; }
NAT(N_screenWidth) { (void)self; (void)a; *ret = I(A.cfg.width); return true; }
NAT(N_screenHeight) { (void)self; (void)a; *ret = I(A.cfg.height); return true; }
/* The density every Java surface reports (Configuration, DisplayMetrics,
 * resource selection all read it here, so they cannot disagree). A window
 * whose host density would make it a tablet -- smallestWidth >= 600dp, the
 * sw600dp / SCREENLAYOUT_SIZE_LARGE line every tablet判定 reads -- is a
 * density/window mismatch, not a tablet, unless the window itself is
 * tablet-shaped: ES File Explorer locked its drawer open and squeezed its
 * content on exactly this. Floor the density so the smallest width stays a
 * phone's (<= 480dp). Television uiMode keeps the host's density (a TV app
 * is judged by uiMode, not by sw), and so does a genuinely tablet-shaped
 * window: squarer than 5:3 with a short side of at least 1400px (iPad-class
 * panels start at 1488px; no iPhone window's short side passes 1320px).
 * The 1.0.23 guard required the tall aspect alone, so a squarer phone
 * window -- ZC's small-window and split-screen shapes -- kept the host
 * density and ES read a tablet's 645dp there. The sw test uses the same
 * truncated dp arithmetic the Java side uses, so the guard and
 * Configuration.smallestScreenWidthDp cannot disagree at the boundary. */
enum density_guard { DG_NONE, DG_PHONE_FLOOR, DG_TELEVISION, DG_TABLET, DG_NO_SIZE };
static float density_decision(enum density_guard *why)
{
    float d = A.cfg.density > 0 ? A.cfg.density : 3.0f;
    int w = A.cfg.width, h = A.cfg.height;
    if (w <= 0 || h <= 0) { if (why) *why = DG_NO_SIZE; return d; }
    int mn = w < h ? w : h, mx = w > h ? w : h;
    int ui = A.cfg.ui_mode_type ? A.cfg.ui_mode_type : 1;
    float dd = (int)(d * 160 + 0.5f) / 160.0f;   /* the density the Java side derives from densityDpi */
    int wdp = (int)(w / dd), hdp = (int)(h / dd);
    int sw = wdp < hdp ? wdp : hdp;
    if (sw < 600) { if (why) *why = DG_NONE; return d; }
    if (ui != 1) { if (why) *why = DG_TELEVISION; return d; }
    if (mn >= 1400 && mn * 5 >= mx * 3) { if (why) *why = DG_TABLET; return d; }
    if (why) *why = DG_PHONE_FLOOR;
    return mn / 480.0f;
}
static float effective_density(void) { return density_decision(NULL); }
static void log_display(const char *when)
{
    enum density_guard why;
    float d = density_decision(&why);
    float host = A.cfg.density > 0 ? A.cfg.density : 3.0f;
    int w = A.cfg.width, h = A.cfg.height;
    int dpi = (int)(d * 160 + 0.5f);
    float dd = dpi / 160.0f;   /* the density the Java side derives from densityDpi */
    int wdp = dd > 0 ? (int)(w / dd) : 0, hdp = dd > 0 ? (int)(h / dd) : 0;
    int sw = wdp < hdp ? wdp : hdp;
    int host_wdp = (int)(w / host), host_hdp = (int)(h / host);
    int host_sw = host_wdp < host_hdp ? host_wdp : host_hdp;
    const char *size = sw >= 720 ? "xlarge" : sw >= 600 ? "large" : sw >= 320 ? "normal" : "small";
    int mn = w < h ? w : h, mx = w > h ? w : h;
    const char *lng = mx * 3 > mn * 5 ? "long" : "notlong";
    const char *guard = why == DG_PHONE_FLOOR ? "phone-floor" : why == DG_TELEVISION ? "television"
                      : why == DG_TABLET ? "tablet" : why == DG_NO_SIZE ? "no-size" : "none";
    tl_log_line("display: %s %dx%d hostDensity %.2f density %.2f (%ddpi) sw%ddp hostSw%ddp w%ddp h%ddp screenLayout %s %s uiMode %d night %d orient %s guard %s",
                when, w, h, host, d, dpi, sw, host_sw, wdp, hdp, size, lng,
                A.cfg.ui_mode_type ? A.cfg.ui_mode_type : 1, A.cfg.night_mode ? 1 : 0,
                w > h ? "land" : "port", guard);
}
NAT(N_density) { (void)self; (void)a; *ret = F(effective_density()); return true; }
NAT(N_requestRender) { (void)self; (void)a; (void)ret; atomic_store(&A.render_requested, true); return true; }
NAT(N_setContentView) { (void)self; (void)ret; A.content = a[0].l; return true; }
NAT(N_vibrate) { (void)self; (void)a; (void)ret; if (A.cfg.vibrate) A.cfg.vibrate((int)a[0].j); return true; }
NAT(N_openUrl) { (void)self; (void)ret; const char *u = tl_jni_string(a[0].l); tl_log_line("javaapp: open %s", u ? u : "?"); if (A.cfg.open_url && u) A.cfg.open_url(u); return true; }
NAT(N_exit) { (void)self; (void)a; (void)ret; tl_log_line("javaapp: the app finished"); atomic_store(&A.clean_exit, true); atomic_store(&A.ended, true); return true; }
NAT(N_uptimeNanos) { (void)self; (void)a; struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); *ret = J((int64_t)t.tv_sec * 1000000000ll + t.tv_nsec); return true; }
NAT(N_pollInput)
{
    (void)self; (void)a;
    pthread_mutex_lock(&A.q_lock);
    int n = A.qn / 4;
    if (!n) { pthread_mutex_unlock(&A.q_lock); *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('I', (uint32_t)(1 + A.qn));
    arr->refs = 1u << 30;
    int32_t *v = arr->arr.data;
    v[0] = n;
    memcpy(v + 1, A.q, (size_t)A.qn * 4);
    A.qn = 0;
    pthread_mutex_unlock(&A.q_lock);
    *ret = L(arr);
    return true;
}

/* ---- files in the APKs: 0 the app's, 1 the platform's resources, 2.. the app's splits */
static const tl_zip *apk_n(int n, const char **path)
{
    if (path) *path = NULL;
    if (n == 0) { if (path) *path = A.apk; return tl_ld_apk_at(0); }
    if (n == 1) {
        if (!A.fwres_tried) {
            A.fwres_tried = true;
            char err[160];
            if (A.fwres[0]) A.fwres_ok = tl_zip_open(&A.fwres_zip, A.fwres, err, sizeof(err));
            if (!A.fwres_ok) tl_log_line("javaapp: no platform resources (%s): %s", A.fwres[0] ? A.fwres : "none given", A.fwres[0] ? err : "-");
        }
        if (path) *path = A.fwres;
        return A.fwres_ok ? &A.fwres_zip : NULL;
    }
    return tl_ld_apk_at(n - 1);
}
const char *tl_ld_queued_split(int i);
void dvm_set_app_loader(jobj *loader);
NAT(N_setAppClassLoader) { (void)self; (void)ret; dvm_set_app_loader(a[0].l); return true; }
/* The NDK's ALooper for a Java Looper's thread: native code that asks for its UI thread's looper (ALooper_forThread) and watches
 * file descriptors on it (Unity 6, GameActivity-style code) has its callbacks run between that thread's messages */
NAT(N_looperPrepare) { (void)self; (void)a; (void)ret; void *(*prep)(int) = tl_bionic_find("ALooper_prepare"); if (prep) prep(0); return true; }
NAT(N_sessionEnded) { (void)self; (void)a; *ret = I(atomic_load(&A.ended) ? 1 : 0); return true; }
NAT(N_looperPoll)
{
    (void)self; (void)a;
    ret->j = 0;
    void *(*cur)(void) = tl_bionic_find("ALooper_forThread");
    int (*poll_all)(int, int *, int *, void **) = tl_bionic_find("ALooper_pollAll");
    if (cur && poll_all && cur()) { poll_all(0, NULL, NULL, NULL); ret->z = true; }
    return true;
}
NAT(N_splitPaths)
{
    (void)self; (void)a;
    int n = 0;
    while (n < 16 && tl_ld_queued_split(n)) n++;
    jobj *arr = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)n);
    arr->cls = tl_jni_class("[Ljava/lang/String;");
    arr->refs = 1u << 30;
    for (int i = 0; i < n; i++) arr->oarr.v[i] = jstr(tl_ld_queued_split(i));
    *ret = L(arr);
    return true;
}
NAT(N_readApkFile)
{
    (void)self;
    const char *n = tl_jni_string(a[1].l);
    const tl_zip *z = apk_n(a[0].i, NULL);
    const tl_zip_entry *e = z && n ? tl_zip_find(z, n) : NULL;
    if (!e) { *ret = L(NULL); return true; }
    const uint8_t *d; size_t len; bool owned; char err[160];
    if (!tl_zip_data(z, e, (size_t)1 << 30, &d, &len, &owned, err, sizeof(err))) { *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('B', (uint32_t)len);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, d, len);
    if (owned) free((void *)d);
    *ret = L(arr);
    return true;
}
NAT(N_apkFileFd)
{
    (void)self;
    const char *n = tl_jni_string(a[1].l), *path;
    const tl_zip *z = apk_n(a[0].i, &path);
    const tl_zip_entry *e = z && n ? tl_zip_find(z, n) : NULL;
    if (!e || e->method != 0) { *ret = J(-1); return true; }
    const uint8_t *lh = z->map + e->local_offset;
    uint64_t data = e->local_offset + 30 + (lh[26] | lh[27] << 8) + (lh[28] | lh[29] << 8);
    int fd = path && path[0] ? open(path, O_RDONLY) : dup(z->fd);
    *ret = J(fd < 0 ? -1 : ((int64_t)fd << 40) | (int64_t)data);
    return true;
}
NAT(N_apkFileLength)
{
    (void)self;
    const char *n = tl_jni_string(a[1].l);
    const tl_zip *z = apk_n(a[0].i, NULL);
    const tl_zip_entry *e = z && n ? tl_zip_find(z, n) : NULL;
    *ret = J(e ? (int64_t)e->usize : -1);
    return true;
}
NAT(N_apkPath) { (void)self; (void)a; *ret = L(jstr(A.apk)); return true; }

/* ---- the host keyboard, clipboard, share sheet, orientation, insets */
static void text_push(const char *kind, const char *utf8)
{
    pthread_mutex_lock(&A.t_lock);
    if (A.ntext == A.ctext) { A.ctext = A.ctext ? A.ctext * 2 : 16; A.text = realloc(A.text, (size_t)A.ctext * sizeof(*A.text)); }
    size_t l = strlen(kind) + (utf8 ? strlen(utf8) : 0) + 1;
    char *e = malloc(l);
    snprintf(e, l, "%s%s", kind, utf8 ? utf8 : "");
    A.text[A.ntext++] = e;
    pthread_mutex_unlock(&A.t_lock);
    tl_javaapp_touch(7, 0, 0, 0);
}
void tl_javaapp_text(const char *utf8) { if (utf8 && *utf8) text_push("t", utf8); }
void tl_javaapp_text_delete(void) { text_push("d", NULL); }
void tl_javaapp_text_action(void) { text_push("e", NULL); }
void tl_javaapp_keyboard_closed(void) { text_push("h", NULL); }
void tl_javaapp_documents_picked(const char *const *paths, int n)
{
    for (int i = 0; i < n; i++) if (paths[i] && *paths[i]) text_push("f", paths[i]);
    text_push("F", NULL);
}
void tl_javaapp_set_insets(int l, int t, int r, int b, int ime)
{
    A.insets[0] = l; A.insets[1] = t; A.insets[2] = r; A.insets[3] = b; A.insets[4] = ime;
    tl_javaapp_touch(8, 0, 0, 0);
}
void tl_javaapp_resize(int w, int h)
{
    if (w <= 0 || h <= 0) return;
    if (A.cfg.width == w && A.cfg.height == h) return;
    tl_log_line("javaapp: surface resized %dx%d -> %dx%d", A.cfg.width, A.cfg.height, w, h);
    A.cfg.width = w; A.cfg.height = h;
    log_display("resize");
    /* The EGL window surface must follow: without this the drawable keeps
       the launch size while the viewport and the Java bitmap take the new
       one, and a rotated app draws into the bottom strip of the old
       framebuffer with its right side clipped (2048, 1.0.12). Flutter's
       resize already did this; the Java path never did. */
    tl_nwindow_resize(w, h);
    tl_set_surface_config(w > h ? 2 : 1, A.cfg.night_mode ? 1 : 0);
    tl_javaapp_touch(8, 0, 0, 0);   /* wake the main thread: ViewRoot sees the new size next frame */
}
void tl_javaapp_set_night_mode(bool night)
{
    if (A.cfg.night_mode == night) return;
    A.cfg.night_mode = night;
    tl_set_surface_config(A.cfg.width > A.cfg.height ? 2 : 1, night ? 1 : 0);
    tl_javaapp_touch(8, 0, 0, 0);
}
NAT(N_pollText)
{
    (void)self; (void)a;
    pthread_mutex_lock(&A.t_lock);
    int n = A.ntext;
    if (!n) { pthread_mutex_unlock(&A.t_lock); *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), (uint32_t)n);
    arr->cls = tl_jni_class("[Ljava/lang/String;");
    arr->refs = 1u << 30;
    for (int i = 0; i < n; i++) { arr->oarr.v[i] = jstr(A.text[i]); free(A.text[i]); }
    A.ntext = 0;
    pthread_mutex_unlock(&A.t_lock);
    *ret = L(arr);
    return true;
}
NAT(N_showKeyboard) { (void)self; (void)ret; if (A.cfg.show_keyboard) A.cfg.show_keyboard(a[0].i != 0, a[1].i, a[2].i); else tl_log_line("javaapp: the app asked for the keyboard (%s)", a[0].i ? "show" : "hide"); return true; }
NAT(N_setClipboard) { (void)self; (void)ret; const char *t = tl_jni_string(a[0].l); if (A.cfg.set_clipboard) A.cfg.set_clipboard(t ? t : ""); return true; }
NAT(N_getClipboard)
{
    (void)self; (void)a;
    char *t = A.cfg.get_clipboard ? A.cfg.get_clipboard() : NULL;
    *ret = L(t ? jstr(t) : NULL);
    free(t);
    return true;
}
NAT(N_share) { (void)self; (void)ret; const char *t = tl_jni_string(a[0].l); tl_log_line("javaapp: share %.80s", t ? t : ""); if (A.cfg.share && t) A.cfg.share(t); return true; }
NAT(N_reportBarColors) { (void)self; (void)ret; if (A.cfg.bar_colors) A.cfg.bar_colors(a[0].i, a[1].i, a[2].z, a[3].z, a[4].z, a[5].z, a[6].z, a[7].z); return true; }
NAT(N_pickDocuments)
{
    (void)self; (void)ret;
    const char *t = tl_jni_string(a[0].l);
    tl_log_line("javaapp: file picker for %s%s", t ? t : "*/*", a[1].i ? " (several)" : "");
    if (A.cfg.pick_documents) A.cfg.pick_documents(t ? t : "*/*", a[1].i != 0);
    else tl_javaapp_documents_picked(NULL, 0);     /* no picker here (host tests): the user backed out */
    return true;
}
NAT(N_setOrientation) { (void)self; (void)ret; if (A.cfg.set_orientation) A.cfg.set_orientation(a[0].i); return true; }
NAT(N_setBarsHidden) { (void)self; (void)ret; if (A.cfg.set_bars_hidden) A.cfg.set_bars_hidden(a[0].z ? 1 : 0); return true; }
NAT(N_nightMode) { (void)self; (void)a; jvalue v; v.j = A.cfg.night_mode ? 1 : 0; *ret = v; return true; }
NAT(N_hostLocale) { (void)self; (void)a; *ret = L(jstr(tl_host_locale())); return true; }
NAT(N_uiModeType) { (void)self; (void)a; *ret = I(A.cfg.ui_mode_type ? A.cfg.ui_mode_type : 1); return true; }
/* The phone's location for LocationManager: {latitude, longitude, accuracy metres,
   fix time epoch ms} as doubles, or null when the host has no authorized fix. */
NAT(N_hostLocation)
{
    (void)self; (void)a;
    double lat, lon, acc; long long t;
    if (!tl_host_location(&lat, &lon, &acc, &t)) { *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('D', 4);
    arr->refs = 1u << 30;
    double v[4] = { lat, lon, acc, (double)t };
    memcpy(arr->arr.data, v, sizeof(v));
    *ret = L(arr);
    return true;
}
void tl_javaapp_set_rotation(int rotation) { atomic_store(&A.display_rotation, rotation & 3); }
NAT(N_displayRotation) { (void)self; (void)a; *ret = I(atomic_load(&A.display_rotation)); return true; }
void tl_javaapp_set_font_scale(float scale)
{
    if (!(scale > 0)) scale = 1.0f;
    if (scale < 0.5f) scale = 0.5f;
    if (scale > 2.0f) scale = 2.0f;
    atomic_store(&A.font_scale_milli, (int)(scale * 1000.0f + 0.5f));
}
NAT(N_fontScale)
{
    (void)self; (void)a;
    int m = atomic_load(&A.font_scale_milli);
    jvalue v; v.f = m > 0 ? m / 1000.0f : 1.0f; *ret = v; return true;
}

/* Cross-app launch (1.0.29): one process runs one APK, so starting
 * another installed APK is a host switch. The request lands in
 * launch-request.json beside launch.json (the ZCDroid folder, found by
 * walking up from this app's data dir); the Java side then exits
 * cleanly and the host spawns a fresh core process for the requested
 * package, exactly as it does for a user-tapped switch. */
NAT(N_requestAppSwitch)
{
    (void)self; (void)ret;
    const char *pkg = tl_jni_string(a[0].l);
    const char *comp = tl_jni_string(a[1].l);
    if (!pkg || !pkg[0]) return true;
    char dir[1100];
    snprintf(dir, sizeof(dir), "%s", A.data);
    bool found = false;
    for (int i = 0; i < 6; i++) {
        char *slash = strrchr(dir, '/');
        if (!slash) break;
        *slash = 0;
        const char *base = strrchr(dir, '/');
        if (base && !strcmp(base + 1, "ZCDroid")) { found = true; break; }
    }
    if (!found) { tl_log_line("javaapp: app switch to %s requested but the ZCDroid folder was not found from %s", pkg, A.data); return true; }
    char path[1200];
    snprintf(path, sizeof(path), "%s/launch-request.json", dir);
    FILE *f = fopen(path, "w");
    if (!f) { tl_log_line("javaapp: cannot write %s for the app switch to %s", path, pkg); return true; }
    fprintf(f, "{\"package\":\"%s\",\"component\":\"%s\",\"from\":\"%s\"}\n", pkg, comp ? comp : "", A.pkg);
    fclose(f);
    tl_log_line("javaapp: app switch requested: %s -> %s (%s)", A.pkg, pkg, comp ? comp : "");
    return true;
}

/* A system Settings screen (1.0.32): android.settings.* intents open
 * the core's own settings page, the same page the host's ZCDroid
 * settings entry opens (launch.json mode "settings"). The request
 * rides launch-request.json like an app switch; the Java side exits
 * cleanly after asking, and the host opens a fresh core process in
 * settings mode. Before this, the intent was swallowed as a system
 * screen Husk has none of -- an app whose whole job is opening
 * Settings (com.example.real_android_settings) finished its only
 * activity and exited, which read as a crash. */
NAT(N_openSystemSettings)
{
    (void)self; (void)ret;
    const char *action = tl_jni_string(a[0].l);
    char dir[1100];
    snprintf(dir, sizeof(dir), "%s", A.data);
    bool found = false;
    for (int i = 0; i < 6; i++) {
        char *slash = strrchr(dir, '/');
        if (!slash) break;
        *slash = 0;
        const char *base = strrchr(dir, '/');
        if (base && !strcmp(base + 1, "ZCDroid")) { found = true; break; }
    }
    if (!found) { tl_log_line("javaapp: system settings requested but the ZCDroid folder was not found from %s", A.data); return true; }
    char path[1200];
    snprintf(path, sizeof(path), "%s/launch-request.json", dir);
    FILE *f = fopen(path, "w");
    if (!f) { tl_log_line("javaapp: cannot write %s for the system settings request", path); return true; }
    fprintf(f, "{\"mode\":\"settings\",\"action\":\"%s\",\"from\":\"%s\"}\n", action ? action : "", A.pkg);
    fclose(f);
    tl_log_line("javaapp: system settings requested: %s -> settings page (%s)", A.pkg, action ? action : "");
    return true;
}

/* 24-hour time as the phone's region and Settings > General > Date & Time choose it: the locale's hour pattern ("j") has no am/pm */
NAT(N_is24Hour)
{
    (void)self; (void)a;
    bool h24 = true;
    CFLocaleRef loc = CFLocaleCopyCurrent();
    CFStringRef f = loc ? CFDateFormatterCreateDateFormatFromTemplate(NULL, CFSTR("j"), 0, loc) : NULL;
    if (f) { h24 = CFStringFind(f, CFSTR("a"), 0).location == kCFNotFound; CFRelease(f); }
    if (loc) CFRelease(loc);
    jvalue v; v.j = h24; *ret = v;
    return true;
}
NAT(N_insets)
{
    (void)self; (void)a;
    jobj *arr = tl_jni_new_prim_array('I', 5);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, A.insets, sizeof(A.insets));
    *ret = L(arr);
    return true;
}

static void *gl_main(void *arg);
NAT(N_startGL)
{
    void tl_thread_altstack(void); tl_thread_altstack();
    (void)self; (void)ret;
    if (A.gl_started && A.gl_view == a[0].l) { atomic_store(&A.gl_surface_recreated, true); return true; }   /* same view, surface back after a host background spell */
    /* A different view (1.0.29): the activity was recreated (rotation
     * does this), and the old view/renderer belong to a destroyed
     * activity. Keeping them meant the render thread kept calling a
     * dead renderer -- after a few rotations the garbage collector
     * reclaimed it under the native pointer and the app crashed. The
     * new view takes over; the render thread sees the renderer change,
     * rebuilds the app context, and gives the new renderer its
     * onSurfaceCreated. */
    if (A.gl_started) tl_log_line("javaapp: GL view replaced (activity recreated); the new renderer takes over");
    A.gl_version = a[2].i; A.gl_view = a[0].l;
    A.gl_started = true;
    /* the render thread picks it up; released after the version and view, so it never sees the renderer without them */
    __atomic_store_n(&A.gl_renderer, a[1].l, __ATOMIC_RELEASE);
    return true;
}
NAT(N_stopGL)
{
    (void)self; (void)ret;
    if (A.gl_view == a[0].l) {
        /* The view's surface is gone: stop calling its renderer. The
         * render thread destroys the app context when it sees none. */
        __atomic_store_n(&A.gl_renderer, NULL, __ATOMIC_RELEASE);
        A.gl_view = NULL;
        A.gl_started = false;
        tl_log_line("javaapp: GL view stopped (surface destroyed)");
    }
    return true;
}

/* The file natives behind Os.stat/lstat/readlink/symlink/link/chmod and
 * ParcelFileDescriptor's pipes: the host's real answers, in guest terms. Paths resolve
 * through the same mapping the bionic layer uses, a link's target is shown as the guest
 * names it, and ownership is the app's (root's for the system's files), as the bionic
 * stat reports -- a file manager acting on invented modes or owners corrupts what it
 * touches. */
const char *tl_path_resolve(const char *path, char *buf, size_t n);
const char *tl_guest_path(const char *host, char *buf, size_t n);
int tl_synth_open(const char *path);
static bool mt128_path_is_system(const char *p)
{
    if (!p) return false;
    if (!strncmp(p, "/proc/self", 10)) return false;
    return !strncmp(p, "/system/", 8) || !strcmp(p, "/system") || !strncmp(p, "/apex/", 6) || !strncmp(p, "/vendor/", 8) ||
           !strncmp(p, "/proc/", 6) || !strncmp(p, "/sys/", 5) || !strncmp(p, "/dev/", 5) || !strncmp(p, "/data/app/", 10);
}
NAT(N_fileStat)
{
    (void)self;
    const char *path = tl_jni_string(a[0].l);
    bool follow = a[1].z != 0;
    jobj *arr = tl_jni_new_prim_array('J', 17);
    arr->refs = 1u << 30;
    int64_t *v = (int64_t *)arr->arr.data;
    memset(v, 0, 17 * sizeof(int64_t));
    if (!path) { v[0] = 2; *ret = L(arr); return true; }   /* ENOENT */
    char b[1024];
    struct stat st;
    int r = follow ? stat(tl_path_resolve(path, b, sizeof(b)), &st) : lstat(tl_path_resolve(path, b, sizeof(b)), &st);
    int e = errno;
    if (r != 0) {
        /* a file Husk synthesizes (/proc, /sys): its stat is the synthesized file's */
        int sfd = tl_synth_open(path);
        if (sfd >= 0) { r = fstat(sfd, &st); e = errno; close(sfd); }
    }
    if (r != 0) {
        v[0] = tl_errno_to_guest(e);
        tl_log_line("mt128: fileStat %s (%s) -> errno %lld", path, follow ? "stat" : "lstat", (long long)v[0]);
        *ret = L(arr);
        return true;
    }
    bool sys = mt128_path_is_system(path);
    v[1] = (int64_t)st.st_dev; v[2] = (int64_t)st.st_ino; v[3] = st.st_mode; v[4] = st.st_nlink;
    v[5] = sys ? 0 : TL_APP_UID; v[6] = sys ? 0 : TL_APP_UID;
    v[7] = (int64_t)st.st_rdev; v[8] = st.st_size;
    v[9] = st.st_atimespec.tv_sec; v[10] = st.st_atimespec.tv_nsec;
    v[11] = st.st_mtimespec.tv_sec; v[12] = st.st_mtimespec.tv_nsec;
    v[13] = st.st_ctimespec.tv_sec; v[14] = st.st_ctimespec.tv_nsec;
    v[15] = st.st_blksize; v[16] = st.st_blocks;
    static int stat_logs;
    if (stat_logs < 20) { stat_logs++; tl_log_line("mt128: fileStat %s -> mode %#o size %lld", path, (unsigned)st.st_mode, (long long)st.st_size); }
    *ret = L(arr);
    return true;
}
NAT(N_fileReadlink)
{
    (void)self;
    const char *path = tl_jni_string(a[0].l);
    if (!path) { *ret = L(NULL); return true; }
    if (!strcmp(path, "/proc/self/exe")) { *ret = L(jstr("/system/bin/app_process64")); return true; }
    char b[1024], tmp[1024];
    ssize_t r = readlink(tl_path_resolve(path, b, sizeof(b)), tmp, sizeof(tmp) - 1);
    if (r < 0) {
        tl_log_line("mt128: fileReadlink %s -> errno %d", path, tl_errno_to_guest(errno));
        *ret = L(NULL);
        return true;
    }
    tmp[r] = 0;
    char g[1024];
    const char *shown = tmp[0] == '/' ? tl_guest_path(tmp, g, sizeof(g)) : tmp;
    *ret = L(jstr(shown));
    return true;
}
NAT(N_fileSymlink)
{
    (void)self;
    const char *target = tl_jni_string(a[0].l), *linkpath = tl_jni_string(a[1].l);
    if (!target || !linkpath) { *ret = I(22); return true; }   /* EINVAL */
    char x[1024], y[1024];
    const char *t = target[0] == '/' ? tl_path_resolve(target, x, sizeof(x)) : target;
    int r = symlink(t, tl_path_resolve(linkpath, y, sizeof(y)));
    int e = r == 0 ? 0 : tl_errno_to_guest(errno);
    tl_log_line("mt128: fileSymlink %s -> %s : errno %d", linkpath, target, e);
    *ret = I(e);
    return true;
}
NAT(N_fileLink)
{
    (void)self;
    const char *oldpath = tl_jni_string(a[0].l), *newpath = tl_jni_string(a[1].l);
    if (!oldpath || !newpath) { *ret = I(22); return true; }
    char x[1024], y[1024];
    int r = link(tl_path_resolve(oldpath, x, sizeof(x)), tl_path_resolve(newpath, y, sizeof(y)));
    int e = r == 0 ? 0 : tl_errno_to_guest(errno);
    tl_log_line("mt128: fileLink %s -> %s : errno %d", newpath, oldpath, e);
    *ret = I(e);
    return true;
}
NAT(N_fileChmod)
{
    (void)self;
    const char *path = tl_jni_string(a[0].l);
    if (!path) { *ret = I(22); return true; }
    char b[1024];
    int r = chmod(tl_path_resolve(path, b, sizeof(b)), (mode_t)(a[1].i & 07777));
    int e = r == 0 ? 0 : tl_errno_to_guest(errno);
    tl_log_line("mt128: fileChmod %s mode %#o : errno %d", path, (unsigned)(a[1].i & 07777), e);
    *ret = I(e);
    return true;
}
NAT(N_pipePair)
{
    (void)self; (void)a;
    int fds[2];
    if (pipe(fds) != 0) { tl_log_line("mt128: pipePair -> errno %d", tl_errno_to_guest(errno)); *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('I', 2);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, fds, sizeof(fds));
    *ret = L(arr);
    return true;
}
NAT(N_socketPair)
{
    (void)self; (void)a;
    int fds[2];
    if (socketpair(AF_UNIX, SOCK_STREAM, 0, fds) != 0) { tl_log_line("mt128: socketPair -> errno %d", tl_errno_to_guest(errno)); *ret = L(NULL); return true; }
    jobj *arr = tl_jni_new_prim_array('I', 2);
    arr->refs = 1u << 30;
    memcpy(arr->arr.data, fds, sizeof(fds));
    *ret = L(arr);
    return true;
}

static const struct { const char *name, *sig; dvm_native_fn fn; } k_native[] = {
    { "log", "(ILjava/lang/String;Ljava/lang/String;)V", N_log },
    { "readAsset", "(Ljava/lang/String;)[B", N_readAsset },
    { "listAssets", "(Ljava/lang/String;)[Ljava/lang/String;", N_listAssets },
    { "assetFd", "(Ljava/lang/String;)J", N_assetFd },
    { "assetLength", "(Ljava/lang/String;)J", N_assetLength },
    { "dataDir", "()Ljava/lang/String;", N_dataDir },
    { "externalDir", "()Ljava/lang/String;", N_externalDir },
    { "packageName", "()Ljava/lang/String;", N_packageName },
    { "screenWidth", "()I", N_screenWidth },
    { "screenHeight", "()I", N_screenHeight },
    { "density", "()F", N_density },
    { "startGL", "(Ljava/lang/Object;Ljava/lang/Object;I)V", N_startGL },
    { "stopGL", "(Ljava/lang/Object;)V", N_stopGL },
    { "requestRender", "()V", N_requestRender },
    { "setContentView", "(Ljava/lang/Object;)V", N_setContentView },
    { "pollInput", "()[I", N_pollInput },
    { "vibrate", "(J)V", N_vibrate },
    { "openUrl", "(Ljava/lang/String;)V", N_openUrl },
    { "exit", "()V", N_exit },
    { "uptimeNanos", "()J", N_uptimeNanos },
    { "readApkFile", "(ILjava/lang/String;)[B", N_readApkFile },
    { "splitPaths", "()[Ljava/lang/String;", N_splitPaths },
    { "nativeLooperPrepare", "()V", N_looperPrepare },
    { "nativeLooperPoll", "()Z", N_looperPoll },
    { "sessionEnded", "()Z", N_sessionEnded },
    { "setAppClassLoader", "(Ljava/lang/ClassLoader;)V", N_setAppClassLoader },
    { "apkFileFd", "(ILjava/lang/String;)J", N_apkFileFd },
    { "apkFileLength", "(ILjava/lang/String;)J", N_apkFileLength },
    { "apkPath", "()Ljava/lang/String;", N_apkPath },
    { "pollText", "()[Ljava/lang/String;", N_pollText },
    { "showKeyboard", "(ZII)V", N_showKeyboard },
    { "setClipboard", "(Ljava/lang/String;)V", N_setClipboard },
    { "getClipboard", "()Ljava/lang/String;", N_getClipboard },
    { "share", "(Ljava/lang/String;)V", N_share },
    { "reportBarColors", "(IIZZZZZZ)V", N_reportBarColors },
    { "pickDocuments", "(Ljava/lang/String;Z)V", N_pickDocuments },
    { "setOrientation", "(I)V", N_setOrientation },
    { "setBarsHidden", "(Z)V", N_setBarsHidden },
    { "insets", "()[I", N_insets },
    { "nightMode", "()Z", N_nightMode },
    { "hostLocale", "()Ljava/lang/String;", N_hostLocale },
    { "uiModeType", "()I", N_uiModeType },
    { "hostLocale", "()Ljava/lang/String;", N_hostLocale },
    { "hostLocation", "()[D", N_hostLocation },
    { "uiModeType", "()I", N_uiModeType },
    { "displayRotation", "()I", N_displayRotation },
    { "requestAppSwitch", "(Ljava/lang/String;Ljava/lang/String;)V", N_requestAppSwitch },
    { "openSystemSettings", "(Ljava/lang/String;)V", N_openSystemSettings },
    { "fontScale", "()F", N_fontScale },
    { "is24Hour", "()Z", N_is24Hour },
    { "fileStat", "(Ljava/lang/String;Z)[J", N_fileStat },
    { "fileReadlink", "(Ljava/lang/String;)Ljava/lang/String;", N_fileReadlink },
    { "fileSymlink", "(Ljava/lang/String;Ljava/lang/String;)I", N_fileSymlink },
    { "fileLink", "(Ljava/lang/String;Ljava/lang/String;)I", N_fileLink },
    { "fileChmod", "(Ljava/lang/String;I)I", N_fileChmod },
    { "pipePair", "()[I", N_pipePair },
    { "socketPair", "()[I", N_socketPair },
    { NULL, NULL, NULL },
};

static dvm_native_fn egl_native_lookup(const char *name, const char *sig);
dvm_native_fn dvm_android_native(const char *cls, const char *name, const char *sig);
dvm_native_fn tl_gfx_native(const char *name, const char *sig);
dvm_native_fn tl_audio_native(const char *name, const char *sig);
dvm_native_fn tl_sensors_native(const char *name, const char *sig);
dvm_native_fn tl_sqlite_native(const char *name, const char *sig);
dvm_native_fn tl_media_native(const char *name, const char *sig);
dvm_native_fn tl_extractor_native(const char *name, const char *sig);
dvm_native_fn tl_notify_native(const char *name, const char *sig);
dvm_native_fn tl_camera_native(const char *name, const char *sig);
dvm_native_fn tl_web_native(const char *name, const char *sig);
bool tl_web_any_visible(void);
dvm_native_fn dvm_android_native(const char *cls, const char *name, const char *sig)
{
    if (!strcmp(cls, "husk/Sqlite")) return tl_sqlite_native(name, sig);
    if (!strcmp(cls, "husk/MediaCodecNative")) return tl_media_native(name, sig);
    if (!strcmp(cls, "husk/MediaExtractorNative")) return tl_extractor_native(name, sig);
    if (!strcmp(cls, "husk/NotifyNative")) return tl_notify_native(name, sig);
    if (!strcmp(cls, "husk/CameraNative")) return tl_camera_native(name, sig);
    if (!strcmp(cls, "husk/MediaPlayerNative")) { dvm_native_fn tl_mediaplayer_native(const char *, const char *); return tl_mediaplayer_native(name, sig); }
    if (!strcmp(cls, "husk/Web")) return tl_web_native(name, sig);
    if (!strcmp(cls, "husk/Sensors")) return tl_sensors_native(name, sig);
    if (!strcmp(cls, "husk/Gfx")) return tl_gfx_native(name, sig);
    if (!strcmp(cls, "husk/Audio")) return tl_audio_native(name, sig);
    if (!strcmp(cls, "husk/EGLNative")) {
        return egl_native_lookup(name, sig);
    }
    if (!strcmp(cls, "husk/Native")) {
        for (int i = 0; k_native[i].name; i++) if (!strcmp(k_native[i].name, name) && !strcmp(k_native[i].sig, sig)) return k_native[i].fn;
    } else if (!strcmp(cls, "android/opengl/GLES20")) {
        for (int i = 0; k_gles_special[i].name; i++) if (!strcmp(k_gles_special[i].name, name) && !strcmp(k_gles_special[i].sig, sig)) return k_gles_special[i].fn;
        for (int i = 0; k_gles20[i].name; i++) if (!strcmp(k_gles20[i].name, name) && !strcmp(k_gles20[i].sig, sig)) return k_gles20[i].fn;
    } else if (!strncmp(cls, "android/opengl/GLES3", 20) || !strncmp(cls, "android/opengl/GLES1", 20)) {
        const char *v = cls + 19;
        const gl_native *t = !strcmp(v, "30") ? k_gles30 : !strcmp(v, "31") ? k_gles31 : !strcmp(v, "32") ? k_gles32 : !strcmp(v, "10") ? k_gles10
                           : !strcmp(v, "10Ext") ? k_gles10ext : !strcmp(v, "11") ? k_gles11 : !strcmp(v, "11Ext") ? k_gles11ext : NULL;
        for (int i = 0; t && t[i].name; i++) if (!strcmp(t[i].name, name) && !strcmp(t[i].sig, sig)) return t[i].fn;
    }
    return NULL;
}

/* ================================================================== the GL thread */

typedef void *EGLDisplay, *EGLSurface, *EGLContext, *EGLConfig;
typedef int32_t EGLint;
#define EGL_NONE 0x3038

static int64_t now_ns(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec; }

static void log_pending(const char *where)
{
    char buf[600];
    if (tl_dvm_describe_pending(buf, sizeof(buf))) tl_log_line("javaapp: %s threw %s", where, buf);
    tl_jni_clear();
}

/* ---- the view system's frame, drawn over whatever the app's GL drew (its own context, so the app's GL state is never touched) */

bool tl_ui_frame_take(const uint8_t **px, int *w, int *h, bool *any);
void tl_ui_frame_done(void);
bool tl_ui_has_frame(void);

typedef struct {
    uint32_t prog, tex, vbo;
    int tw, th;
} overlay;

static uint32_t ov_shader(uint32_t kind, const char *src)
{
    uint32_t (*create)(uint32_t) = gl_fn("glCreateShader");
    void (*source)(uint32_t, int32_t, const char *const *, const int32_t *) = gl_fn("glShaderSource");
    void (*compile)(uint32_t) = gl_fn("glCompileShader");
    uint32_t sh = create(kind);
    source(sh, 1, &src, NULL);
    compile(sh);
    return sh;
}

static void ov_init_flip(overlay *o, bool bottom_up)
{
    static const char *vs_top = "attribute vec2 p; varying vec2 t; void main() { t = vec2((p.x + 1.0) * 0.5, (1.0 - p.y) * 0.5); gl_Position = vec4(p, 0.0, 1.0); }";
    static const char *vs_bottom = "attribute vec2 p; varying vec2 t; void main() { t = vec2((p.x + 1.0) * 0.5, (1.0 + p.y) * 0.5); gl_Position = vec4(p, 0.0, 1.0); }";
    const char *vs = bottom_up ? vs_bottom : vs_top;
    static const char *fs = "precision mediump float; uniform sampler2D s; varying vec2 t; void main() { gl_FragColor = texture2D(s, t); }";
    uint32_t (*createProgram)(void) = gl_fn("glCreateProgram");
    void (*attach)(uint32_t, uint32_t) = gl_fn("glAttachShader");
    void (*bindAttrib)(uint32_t, uint32_t, const char *) = gl_fn("glBindAttribLocation");
    void (*link)(uint32_t) = gl_fn("glLinkProgram");
    void (*genTex)(int32_t, uint32_t *) = gl_fn("glGenTextures");
    void (*genBuf)(int32_t, uint32_t *) = gl_fn("glGenBuffers");
    void (*bindBuf)(uint32_t, uint32_t) = gl_fn("glBindBuffer");
    void (*bufData)(uint32_t, intptr_t, const void *, uint32_t) = gl_fn("glBufferData");
    o->prog = createProgram();
    attach(o->prog, ov_shader(0x8B31, vs));
    attach(o->prog, ov_shader(0x8B30, fs));
    bindAttrib(o->prog, 0, "p");
    link(o->prog);
    genTex(1, &o->tex);
    static const float quad[] = { -1, -1, 1, -1, -1, 1, 1, 1 };
    genBuf(1, &o->vbo);
    bindBuf(0x8892, o->vbo);
    bufData(0x8892, sizeof(quad), quad, 0x88E4);
}
static void ov_init(overlay *o) { ov_init_flip(o, false); }

static void ov_upload(overlay *o, const uint8_t *px, int w, int h)
{
    void (*bindTex)(uint32_t, uint32_t) = gl_fn("glBindTexture");
    void (*texParam)(uint32_t, uint32_t, int32_t) = gl_fn("glTexParameteri");
    void (*texImage)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *) = gl_fn("glTexImage2D");
    void (*texSub)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, const void *) = gl_fn("glTexSubImage2D");
    void (*activeTex)(uint32_t) = gl_fn("glActiveTexture");
    void (*pixelStore)(uint32_t, int32_t) = gl_fn("glPixelStorei");
    activeTex(0x84C0);
    bindTex(0x0DE1, o->tex);
    pixelStore(0x0CF5, 4);
    if (o->tw != w || o->th != h) {
        texParam(0x0DE1, 0x2801, 0x2601); texParam(0x0DE1, 0x2800, 0x2601);
        texParam(0x0DE1, 0x2802, 0x812F); texParam(0x0DE1, 0x2803, 0x812F);
        texImage(0x0DE1, 0, 0x1908, w, h, 0, 0x1908, 0x1401, px);
        o->tw = w; o->th = h;
    } else texSub(0x0DE1, 0, 0, 0, w, h, 0x1908, 0x1401, px);
}

static void ov_draw(overlay *o, int vw, int vh)
{
    void (*viewport)(int32_t, int32_t, int32_t, int32_t) = gl_fn("glViewport");
    void (*useProgram)(uint32_t) = gl_fn("glUseProgram");
    void (*enable)(uint32_t) = gl_fn("glEnable");
    void (*disable)(uint32_t) = gl_fn("glDisable");
    void (*blendFunc)(uint32_t, uint32_t) = gl_fn("glBlendFunc");
    void (*bindTex)(uint32_t, uint32_t) = gl_fn("glBindTexture");
    void (*bindBuf)(uint32_t, uint32_t) = gl_fn("glBindBuffer");
    void (*attrPtr)(uint32_t, int32_t, uint32_t, uint8_t, int32_t, const void *) = gl_fn("glVertexAttribPointer");
    void (*enableAttr)(uint32_t) = gl_fn("glEnableVertexAttribArray");
    void (*draw)(uint32_t, int32_t, int32_t) = gl_fn("glDrawArrays");
    void (*activeTex)(uint32_t) = gl_fn("glActiveTexture");
    if (!o->tw) return;
    viewport(0, 0, vw, vh);
    disable(0x0B71); disable(0x0B44); disable(0x0C11); disable(0x0B90);    /* depth, cull, scissor, stencil */
    enable(0x0BE2);
    blendFunc(1, 0x0303);                                                  /* premultiplied: ONE, ONE_MINUS_SRC_ALPHA */
    useProgram(o->prog);
    activeTex(0x84C0);
    bindTex(0x0DE1, o->tex);
    bindBuf(0x8892, o->vbo);
    attrPtr(0, 2, 0x1406, 0, 0, NULL);
    enableAttr(0);
    draw(0x0005, 0, 4);
}

/* ---- EGL for the app's own threads (a GLSurfaceView copied into the app, an engine's GL thread, EGL14 users)
 *
 * The app's contexts are real ANGLE contexts made on its threads, sharing the render thread's objects. A window surface is a pbuffer
 * the size of the SurfaceView; eglSwapBuffers copies it into a texture (two, in turn) and hands that to the render thread, which
 * draws it where the SurfaceView is, under the window's views. A context that cannot share (ANGLE refuses some pairs) reads its
 * frame back into memory instead. */
typedef struct { EGLContext c; int version; bool readback; } app_ctx;
typedef struct { EGLSurface pb; int w, h; uint32_t tex[2]; int tw[2], th[2]; int cur; uint8_t *px; } app_surf;
static struct {
    pthread_mutex_t lk;
    pthread_cond_t cv;
    EGLDisplay dpy; EGLConfig cfg; EGLContext ui; bool es3, ready;
    /* the frame to show: a shared texture, or pixels (bottom row first) */
    uint32_t tex; uint8_t *px; int pw, ph; int x, y, w, h; uint64_t seq; bool on;
} E2 = { PTHREAD_MUTEX_INITIALIZER, PTHREAD_COND_INITIALIZER };

static bool e2_wait_ready(void)
{
    pthread_mutex_lock(&E2.lk);
    struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts); ts.tv_sec += 5;
    while (!E2.ready) if (pthread_cond_timedwait(&E2.cv, &E2.lk, &ts)) break;
    bool r = E2.ready;
    pthread_mutex_unlock(&E2.lk);
    return r;
}

NAT(EN_createContext)
{
    (void)self;
    ret->j = 0;
    if (!e2_wait_ready()) return true;
    EGLContext (*createContext)(EGLDisplay, EGLConfig, EGLContext, const EGLint *) = tl_egl_resolve("eglCreateContext");
    int v = a[0].i <= 1 ? 1 : a[0].i >= 3 && E2.es3 ? 3 : 2;
    app_ctx *share = (app_ctx *)(uintptr_t)a[1].j;
    app_ctx *c = calloc(1, sizeof(*c));
    for (int tries = 0; tries < 2 && !c->c; tries++) {
        const EGLint attr[] = { 0x3098, v, EGL_NONE };
        c->c = createContext(E2.dpy, E2.cfg, share && share->c ? share->c : E2.ui, attr);
        if (!c->c) { c->c = createContext(E2.dpy, E2.cfg, share && share->c ? share->c : NULL, attr); c->readback = c->c != NULL; }
        if (!c->c && v == 1) v = 2;
    }
    if (!c->c) { tl_log_line("egl: no ES %d context for the app's thread", v); free(c); return true; }
    c->version = v;
    tl_log_line("egl: the app made an ES %d context on its own thread%s", v, c->readback ? " (frames read back)" : "");
    ret->j = (int64_t)(uintptr_t)c;
    return true;
}
NAT(EN_destroyContext)
{
    (void)self; (void)ret;
    app_ctx *c = (app_ctx *)(uintptr_t)a[0].j;
    if (!c) return true;
    unsigned (*destroy)(EGLDisplay, EGLContext) = tl_egl_resolve("eglDestroyContext");
    if (destroy) destroy(E2.dpy, c->c);
    free(c);
    return true;
}
NAT(EN_createSurface)
{
    (void)self;
    ret->j = 0;
    if (!e2_wait_ready()) return true;
    EGLSurface (*createPbuffer)(EGLDisplay, EGLConfig, const EGLint *) = tl_egl_resolve("eglCreatePbufferSurface");
    /* A 0 size means the view has not been sized yet: refuse (the caller
       retries on surfaceChanged) instead of building a 1x1 surface whose
       frame then poisons the compositor. */
    if (a[0].i <= 0 || a[1].i <= 0) { tl_log_line("egl: surface asked at %dx%d before sizing; refused", a[0].i, a[1].i); return true; }
    int w = a[0].i, h = a[1].i;
    const EGLint attr[] = { 0x3057, w, 0x3056, h, EGL_NONE };
    EGLSurface pb = createPbuffer ? createPbuffer(E2.dpy, E2.cfg, attr) : NULL;
    if (!pb) { tl_log_line("egl: no %dx%d surface for the app", w, h); return true; }
    app_surf *s = calloc(1, sizeof(*s));
    s->pb = pb; s->w = w; s->h = h;
    ret->j = (int64_t)(uintptr_t)s;
    return true;
}
NAT(EN_destroySurface)
{
    (void)self; (void)ret;
    app_surf *s = (app_surf *)(uintptr_t)a[0].j;
    if (!s) return true;
    unsigned (*destroy)(EGLDisplay, EGLSurface) = tl_egl_resolve("eglDestroySurface");
    pthread_mutex_lock(&E2.lk);
    if (E2.on && (E2.tex == s->tex[0] || E2.tex == s->tex[1])) { E2.on = false; E2.seq++; }
    pthread_mutex_unlock(&E2.lk);
    if (destroy) destroy(E2.dpy, s->pb);
    free(s->px);
    free(s);
    return true;
}
/* makeCurrent(surface, context): no context releases the thread's */
NAT(EN_makeCurrent)
{
    (void)self;
    unsigned (*makeCurrent)(EGLDisplay, EGLSurface, EGLSurface, EGLContext) = tl_egl_resolve("eglMakeCurrent");
    app_surf *s = (app_surf *)(uintptr_t)a[0].j;
    app_ctx *c = (app_ctx *)(uintptr_t)a[1].j;
    ret->j = 0;
    if (!E2.ready) { ret->z = !c; return true; }
    if (!c) { ret->z = makeCurrent(E2.dpy, NULL, NULL, NULL) != 0; return true; }
    EGLSurface surf = s ? s->pb : NULL;
    if (!surf) {
        /* a context with no surface: a small pbuffer per thread when the display cannot go surfaceless */
        static __thread EGLSurface tiny;
        if (makeCurrent(E2.dpy, NULL, NULL, c->c)) { ret->z = true; return true; }
        if (!tiny) { EGLSurface (*createPbuffer)(EGLDisplay, EGLConfig, const EGLint *) = tl_egl_resolve("eglCreatePbufferSurface"); const EGLint at[] = { 0x3057, 1, 0x3056, 1, EGL_NONE }; tiny = createPbuffer(E2.dpy, E2.cfg, at); }
        surf = tiny;
    }
    ret->z = makeCurrent(E2.dpy, surf, surf, c->c) != 0;
    if (!ret->z) tl_log_line("egl: makeCurrent failed for the app's thread");
    return true;
}
/* swap(surface, context, x, y, w, h): the frame the app drew goes on screen at the view's place */
NAT(EN_swap)
{
    (void)self;
    app_surf *s = (app_surf *)(uintptr_t)a[0].j;
    app_ctx *c = (app_ctx *)(uintptr_t)a[1].j;
    ret->j = 0;
    if (!s || !c) return true;
    void (*getIntegerv)(uint32_t, int32_t *) = gl_fn("glGetIntegerv");
    void (*bindTex)(uint32_t, uint32_t) = gl_fn("glBindTexture");
    void (*activeTex)(uint32_t) = gl_fn("glActiveTexture");
    void (*genTex)(int32_t, uint32_t *) = gl_fn("glGenTextures");
    void (*texParam)(uint32_t, uint32_t, int32_t) = gl_fn("glTexParameteri");
    void (*copyTex)(uint32_t, int32_t, uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t) = gl_fn("glCopyTexImage2D");
    void (*copyTexSub)(uint32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t, int32_t) = gl_fn("glCopyTexSubImage2D");
    void (*bindFb)(uint32_t, uint32_t) = gl_fn("glBindFramebuffer");
    void (*readPixels)(int32_t, int32_t, int32_t, int32_t, uint32_t, uint32_t, void *) = gl_fn("glReadPixels");
    void (*pixelStore)(uint32_t, int32_t) = gl_fn("glPixelStorei");
    void (*finish)(void) = gl_fn("glFinish");
    int32_t fb = 0, active = 0x84C0, tex = 0, pack = 4;
    if (c->version >= 2) getIntegerv(0x8CA6, &fb);                /* the app's framebuffer: the frame is the surface's own */
    getIntegerv(0x84E0, &active);
    if (fb && bindFb) bindFb(0x8D40, 0);
    if (c->readback) {
        getIntegerv(0x0D05, &pack);
        s->px = realloc(s->px, (size_t)s->w * s->h * 4);
        pixelStore(0x0D05, 4);
        readPixels(0, 0, s->w, s->h, 0x1908, 0x1401, s->px);
        pixelStore(0x0D05, pack);
        pthread_mutex_lock(&E2.lk);
        E2.px = realloc(E2.px, (size_t)s->w * s->h * 4);
        memcpy(E2.px, s->px, (size_t)s->w * s->h * 4);
        E2.pw = s->w; E2.ph = s->h; E2.tex = 0;
    } else {
        activeTex(0x84C0);
        getIntegerv(0x8069, &tex);
        int k = s->cur;
        if (!s->tex[k]) genTex(1, &s->tex[k]);
        bindTex(0x0DE1, s->tex[k]);
        if (s->tw[k] != s->w || s->th[k] != s->h) {
            texParam(0x0DE1, 0x2801, 0x2601); texParam(0x0DE1, 0x2800, 0x2601);
            texParam(0x0DE1, 0x2802, 0x812F); texParam(0x0DE1, 0x2803, 0x812F);
            copyTex(0x0DE1, 0, 0x1908, 0, 0, s->w, s->h, 0);
            s->tw[k] = s->w; s->th[k] = s->h;
        } else copyTexSub(0x0DE1, 0, 0, 0, 0, 0, s->w, s->h);
        bindTex(0x0DE1, (uint32_t)tex);
        activeTex((uint32_t)active);
        finish();
        s->cur ^= 1;
        pthread_mutex_lock(&E2.lk);
        E2.tex = s->tex[k]; E2.pw = s->w; E2.ph = s->h;
    }
    E2.x = a[2].i; E2.y = a[3].i; E2.w = a[4].i > 0 ? a[4].i : s->w; E2.h = a[5].i > 0 ? a[5].i : s->h;
    E2.on = true; E2.seq++;
    pthread_mutex_unlock(&E2.lk);
    if (fb && bindFb) bindFb(0x8D40, (uint32_t)fb);
    ret->z = true;
    return true;
}
/* the GL thread Husk drives GLSurfaceView from: there EGL10 answers for the context it made */
static pthread_t g_render_thread;
NAT(EN_isRenderThread) { (void)self; (void)a; ret->j = 0; ret->z = pthread_equal(pthread_self(), g_render_thread) != 0; return true; }
NAT(EN_hide) { (void)self; (void)a; (void)ret; pthread_mutex_lock(&E2.lk); E2.on = false; E2.seq++; pthread_mutex_unlock(&E2.lk); return true; }
static const struct { const char *name, *sig; dvm_native_fn fn; } k_eglnative[] = {
    { "createContext", "(IJ)J", EN_createContext }, { "destroyContext", "(J)V", EN_destroyContext },
    { "createSurface", "(II)J", EN_createSurface }, { "destroySurface", "(J)V", EN_destroySurface },
    { "makeCurrent", "(JJ)Z", EN_makeCurrent }, { "swap", "(JJIIII)Z", EN_swap },
    { "isRenderThread", "()Z", EN_isRenderThread }, { "hide", "()V", EN_hide },
    { NULL, NULL, NULL },
};
static dvm_native_fn egl_native_lookup(const char *name, const char *sig)
{
    for (int i = 0; k_eglnative[i].name; i++) if (!strcmp(k_eglnative[i].name, name) && !strcmp(k_eglnative[i].sig, sig)) return k_eglnative[i].fn;
    return NULL;
}

/* drawing the app's frame on the render thread: a quad at the view's place, the frame's bottom row first */
static void app_frame_draw(overlay *o, overlay *up, int vw, int vh)
{
    pthread_mutex_lock(&E2.lk);
    bool on = E2.on; uint32_t tex = E2.tex; int x = E2.x, y = E2.y, w = E2.w, h = E2.h;
    if (on && !tex && E2.px) { ov_upload(up, E2.px, E2.pw, E2.ph); }
    pthread_mutex_unlock(&E2.lk);
    if (!on) return;
    void (*viewport)(int32_t, int32_t, int32_t, int32_t) = gl_fn("glViewport");
    void (*useProgram)(uint32_t) = gl_fn("glUseProgram");
    void (*disable)(uint32_t) = gl_fn("glDisable");
    void (*bindTex)(uint32_t, uint32_t) = gl_fn("glBindTexture");
    void (*bindBuf)(uint32_t, uint32_t) = gl_fn("glBindBuffer");
    void (*attrPtr)(uint32_t, int32_t, uint32_t, uint8_t, int32_t, const void *) = gl_fn("glVertexAttribPointer");
    void (*enableAttr)(uint32_t) = gl_fn("glEnableVertexAttribArray");
    void (*draw)(uint32_t, int32_t, int32_t) = gl_fn("glDrawArrays");
    void (*activeTex)(uint32_t) = gl_fn("glActiveTexture");
    viewport(x, vh - y - h, w, h);
    disable(0x0B71); disable(0x0B44); disable(0x0C11); disable(0x0B90); disable(0x0BE2);
    useProgram(o->prog);
    activeTex(0x84C0);
    bindTex(0x0DE1, tex ? tex : up->tex);
    bindBuf(0x8892, o->vbo);
    attrPtr(0, 2, 0x1406, 0, 0, NULL);
    enableAttr(0);
    draw(0x0005, 0, 4);
    viewport(0, 0, vw, vh);
}
/* For EGL: whether this runtime's compositor holds the screen, and an app's own EGL window's frame for it (NULL: no longer shown) */
bool tl_javaapp_compositing(void) { pthread_mutex_lock(&E2.lk); bool r = E2.ready; pthread_mutex_unlock(&E2.lk); return r; }
/* A Java session is running (its app thread started): native EGL window
   surfaces must wait for the compositor instead of racing it. */
bool tl_javaapp_session_started(void) { return A.app_started; }
bool tl_javaapp_wait_compositing(void) { return e2_wait_ready(); }
void tl_javaapp_app_pixels(const void *px, int w, int h)
{
    pthread_mutex_lock(&E2.lk);
    if (!px) { E2.on = false; E2.seq++; pthread_mutex_unlock(&E2.lk); return; }
    size_t n = (size_t)w * h * 4;
    if (E2.pw != w || E2.ph != h || !E2.px) E2.px = realloc(E2.px, n);
    if (E2.px) memcpy(E2.px, px, n);
    E2.pw = w; E2.ph = h; E2.tex = 0;
    E2.x = 0; E2.y = 0; E2.w = A.cfg.width; E2.h = A.cfg.height;
    E2.on = true; E2.seq++;
    pthread_mutex_unlock(&E2.lk);
}
static uint64_t app_frame_seq(void) { pthread_mutex_lock(&E2.lk); uint64_t q = E2.seq; pthread_mutex_unlock(&E2.lk); return q; }
static bool app_frame_on(void) { pthread_mutex_lock(&E2.lk); bool q = E2.on; pthread_mutex_unlock(&E2.lk); return q; }

/*
 * The render thread: one EGL surface on the app's screen, and on it, each frame, what the app's GLSurfaceView renderer draws (in
 * the app's own context) with the window's views over it (in Husk's). An app without GL still gets this thread for its views.
 */
static void *gl_main(void *arg)
{
    (void)arg;
    pthread_setname_np("GLThread");
    EGLDisplay (*getDisplay)(void *) = tl_egl_resolve("eglGetDisplay");
    unsigned (*initialize)(EGLDisplay, EGLint *, EGLint *) = tl_egl_resolve("eglInitialize");
    unsigned (*bindAPI)(unsigned) = tl_egl_resolve("eglBindAPI");
    unsigned (*chooseConfig)(EGLDisplay, const EGLint *, EGLConfig *, EGLint, EGLint *) = tl_egl_resolve("eglChooseConfig");
    EGLContext (*createContext)(EGLDisplay, EGLConfig, EGLContext, const EGLint *) = tl_egl_resolve("eglCreateContext");
    EGLSurface (*createWindowSurface)(EGLDisplay, EGLConfig, void *, const EGLint *) = tl_egl_resolve("eglCreateWindowSurface");
    unsigned (*makeCurrent)(EGLDisplay, EGLSurface, EGLSurface, EGLContext) = tl_egl_resolve("eglMakeCurrent");
    unsigned (*swapBuffers)(EGLDisplay, EGLSurface) = tl_egl_resolve("eglSwapBuffers");
    unsigned (*swapInterval)(EGLDisplay, EGLint) = tl_egl_resolve("eglSwapInterval");
    unsigned (*destroySurface)(EGLDisplay, EGLSurface) = tl_egl_resolve("eglDestroySurface");
    unsigned (*destroyContext)(EGLDisplay, EGLContext) = tl_egl_resolve("eglDestroyContext");
    EGLint (*getError)(void) = tl_egl_resolve("eglGetError");
    if (!getDisplay || !createWindowSurface || !swapBuffers) { tl_log_line("javaapp: EGL is not available"); atomic_store(&A.gl_done, true); return NULL; }
    EGLDisplay dpy = getDisplay(NULL);
    EGLint major = 0, minor = 0;
    initialize(dpy, &major, &minor);
    bindAPI(0x30A0);
    EGLConfig cfg = NULL; EGLint ncfg = 0;
    /* Prefer a config renderable by ES1 as well as ES2/ES3 (1.0.32):
       an ES3-only config makes ES1 context creation fail and the
       app silently falls back to ES2, where its fixed-function
       calls no-op (Cows Vs Aliens black). */
    const EGLint wantAll[] = { 0x3040, 0x45, 0x3033, 0x5, 0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3025, 24, 0x3026, 8, EGL_NONE };
    const EGLint want3[] = { 0x3040, 0x40, 0x3033, 0x5, 0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3025, 24, 0x3026, 8, EGL_NONE };
    const EGLint want2[] = { 0x3040, 0x4, 0x3033, 0x5, 0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3025, 24, 0x3026, 8, EGL_NONE };
    bool es3 = chooseConfig(dpy, wantAll, &cfg, 1, &ncfg) && ncfg >= 1;
    if (!es3) es3 = chooseConfig(dpy, want3, &cfg, 1, &ncfg) && ncfg >= 1;
    if (!es3 && (!chooseConfig(dpy, want2, &cfg, 1, &ncfg) || ncfg < 1)) { tl_log_line("javaapp: no EGL config"); atomic_store(&A.gl_done, true); return NULL; }
    {
        unsigned (*getConfigAttrib)(EGLDisplay, EGLConfig, EGLint, EGLint *) = tl_egl_resolve("eglGetConfigAttrib");
        EGLint rend = 0;
        if (getConfigAttrib) getConfigAttrib(dpy, cfg, 0x3040, &rend);
        tl_log_line("javaapp: app config renderable=%#x es=%d", rend, es3 ? 3 : 2);
    }
    const EGLint ui_attr[] = { 0x3098, 2, EGL_NONE };
    EGLContext ui = createContext(dpy, cfg, NULL, ui_attr), app = NULL;
    EGLSurface surf = tl_egl_create_present_surface(dpy, cfg, tl_nwindow_get());
    if (!ui || !surf || !makeCurrent(dpy, surf, surf, ui)) { tl_log_line("javaapp: no GL context"); atomic_store(&A.gl_done, true); return NULL; }
    if (swapInterval) swapInterval(dpy, 0);   /* the loop below paces itself to 60 Hz, so ANGLE need not also wait on display timing inside the swap (that wait holds a drawable out of the pool) (1.0.28 present-stall fix) */
    overlay ov = { 0 }, appov = { 0 }, appup = { 0 };
    ov_init(&ov);
    ov_init_flip(&appov, true);
    ov_init_flip(&appup, true);
    g_render_thread = pthread_self();
    pthread_mutex_lock(&E2.lk);
    E2.dpy = dpy; E2.cfg = cfg; E2.ui = ui; E2.es3 = es3; E2.ready = true;
    pthread_cond_broadcast(&E2.cv);
    pthread_mutex_unlock(&E2.lk);
    uint64_t app_seq = 0;
    void (*clearColor)(float, float, float, float) = gl_fn("glClearColor");
    void (*clear)(uint32_t) = gl_fn("glClear");
    tl_log_line("javaapp: render thread ready (ES %d available), %dx%d", es3 ? 3 : 2, A.cfg.width, A.cfg.height);

    jobj *gl10 = NULL;
    jvalue p1[1];
    int64_t next = now_ns();
    jobj *app_renderer = NULL;   /* the renderer the app context was created for */
    int surf_w = A.cfg.width, surf_h = A.cfg.height, surf_recreations = 0;
    int idle_ticks = 0;             /* consecutive ticks with nothing to present (1.0.42 idle backoff) */
    while (!atomic_load(&A.ended)) {
        if (atomic_load(&A.paused)) {
            /* Block until resumed (1.0.42) instead of polling 50x/s in the background */
            pthread_mutex_lock(&A.pause_mu);
            while (atomic_load(&A.paused) && !atomic_load(&A.ended)) pthread_cond_wait(&A.pause_cv, &A.pause_mu);
            pthread_mutex_unlock(&A.pause_mu);
            next = now_ns(); idle_ticks = 0;
            continue;
        }
        bool drew = false;
        /* Rotation stability (1.0.29): the window surface follows the
         * size at a frame boundary, on this thread, with no swap in
         * flight -- the drawable pool resets cleanly instead of the
         * layer resizing under an in-flight present. The renderer
         * hears onSurfaceCreated again through the recreated flag. */
        if (A.cfg.width != surf_w || A.cfg.height != surf_h) {
            surf_w = A.cfg.width; surf_h = A.cfg.height;
            makeCurrent(dpy, NULL, NULL, NULL);
            if (destroySurface) destroySurface(dpy, surf);
            surf = tl_egl_create_present_surface(dpy, cfg, tl_nwindow_get());
            surf_recreations++;
            if (!surf || !makeCurrent(dpy, surf, surf, ui)) { tl_log_line("javaapp: EGL surface recreation on resize failed; render thread ends"); break; }
            if (app && !makeCurrent(dpy, surf, surf, app)) {
                tl_log_line("javaapp: app GL context lost on resize; recreating it");
                if (destroyContext) destroyContext(dpy, app);
                app = NULL; app_renderer = NULL;
            }
            makeCurrent(dpy, surf, surf, ui);
            atomic_store(&A.gl_surface_recreated, true);
            atomic_store(&A.force_present, true);
            tl_log_line("javaapp: EGL surface recreated for %dx%d (recreation #%d)", surf_w, surf_h, surf_recreations);
        }
        /* The renderer changed under the app context (activity recreated
         * on rotation, or the view stopped): the old context belongs to
         * a dead renderer. Destroy it; the creation branch below builds
         * a fresh one and gives the new renderer its onSurfaceCreated.
         * Calling the old renderer was the repeat-rotation crash. */
        {
            jobj *cur = __atomic_load_n(&A.gl_renderer, __ATOMIC_ACQUIRE);
            if (app && cur != app_renderer) {
                tl_log_line("javaapp: GL renderer %s; rebuilding the app context", cur ? "replaced" : "stopped");
                makeCurrent(dpy, NULL, NULL, NULL);
                if (destroyContext) destroyContext(dpy, app);
                app = NULL; app_renderer = NULL;
                makeCurrent(dpy, surf, surf, ui);
            }
        }
        /* the app's renderer, once its GLSurfaceView is on screen */
        if (__atomic_load_n(&A.gl_renderer, __ATOMIC_ACQUIRE) && !app) {
            /* GLSurfaceView's default is OpenGL ES 1 (fixed function, through ANGLE's ES1 front end); 2 and 3 as asked */
            int es = A.gl_version >= 3 && es3 ? 3 : A.gl_version <= 1 ? 1 : 2;
            const EGLint attr[] = { 0x3098, es, EGL_NONE };
            app = createContext(dpy, cfg, NULL, attr);
            if (!app && es == 1) {
                tl_log_line("javaapp: no GL ES 1 context; the app gets ES 2");
                es = 2;
                const EGLint attr2[] = { 0x3098, 2, EGL_NONE };
                app = createContext(dpy, cfg, NULL, attr2);
            }
            if (!app || !makeCurrent(dpy, surf, surf, app)) {
                /* Do not clear the renderer (1.0.32): one transient
                   failure used to mean no GL for the life of the
                   view. Retry on a later frame. */
                static int gl_retry_wait;
                if (gl_retry_wait <= 0) { tl_log_line("javaapp: no GL ES %d context for the app (err %#x); retrying", es, getError ? getError() : 0); gl_retry_wait = 60; }
                else gl_retry_wait--;
                if (app && destroyContext) destroyContext(dpy, app);
                app = NULL;
                makeCurrent(dpy, surf, surf, ui);
            }
            else {
                app_renderer = __atomic_load_n(&A.gl_renderer, __ATOMIC_ACQUIRE);
                tl_log_line("javaapp: the app's GL ES %d context is ready", es);
                gl10 = dvm_new_object(dvm_class_named("android/opengl/HuskGL10"));
                dvm_slots(gl10);
                tl_jclass *cfgc = dvm_class_named("javax/microedition/khronos/egl/HuskEGL$Config");
                jobj *eglcfg = cfgc ? dvm_new_object(cfgc) : NULL;
                if (eglcfg) dvm_slots(eglcfg);
                jvalue p2[2] = { L(gl10), L(eglcfg) };
                tl_jni_call(A.gl_renderer, "onSurfaceCreated", "(Ljavax/microedition/khronos/opengles/GL10;Ljavax/microedition/khronos/egl/EGLConfig;)V", p2);
                if (tl_jni_pending()) log_pending("onSurfaceCreated");
                jvalue p3[3] = { L(gl10), I(A.cfg.width), I(A.cfg.height) };
                tl_jni_call(A.gl_renderer, "onSurfaceChanged", "(Ljavax/microedition/khronos/opengles/GL10;II)V", p3);
                if (tl_jni_pending()) log_pending("onSurfaceChanged");
                p1[0] = L(gl10);
            }
        }
        const uint8_t *px; int fw, fh; bool any;
        bool fresh = tl_ui_frame_take(&px, &fw, &fh, &any);
        if (fresh) {
            makeCurrent(dpy, surf, surf, ui);
            if (any) ov_upload(&ov, px, fw, fh);
            else ov.tw = ov.th = 0;
            tl_ui_frame_done();
        }
        if (app) {
            makeCurrent(dpy, surf, surf, app);
            jvalue draw = tl_jni_call(A.gl_view, "huskBeginFrame", "()Z", NULL);
            if (tl_jni_pending()) log_pending("a queued GL event");
            /* the view's surface changed size (laid out again: the app hid the bars, or turned): onSurfaceChanged again, as GLThread does */
            jvalue rs = tl_jni_call(A.gl_view, "huskTakeResize", "()J", NULL);
            if (tl_jni_pending()) log_pending("huskTakeResize");
            if (rs.j) {
                jvalue p3[3] = { L(gl10), I((int)(rs.j >> 32)), I((int)(rs.j & 0xffffffff)) };
                tl_log_line("javaapp: the GL view is now %dx%d", (int)(rs.j >> 32), (int)(rs.j & 0xffffffff));
                tl_jni_call(A.gl_renderer, "onSurfaceChanged", "(Ljavax/microedition/khronos/opengles/GL10;II)V", p3);
                if (tl_jni_pending()) log_pending("onSurfaceChanged");
                draw.z = true;
            }
            /* a new frame of views needs the scene under it again: what was swapped is gone */
            if (draw.z || fresh || atomic_exchange(&A.render_requested, false)) {
                tl_jni_call(A.gl_renderer, "onDrawFrame", "(Ljavax/microedition/khronos/opengles/GL10;)V", p1);
                if (tl_jni_pending()) log_pending("onDrawFrame");
                drew = true;
            }
        }
        if (app && atomic_exchange(&A.gl_surface_recreated, false)) {
            /* the surface came back after a host background spell: the renderer rebuilds, as on Android */
            makeCurrent(dpy, surf, surf, app);
            jvalue p2[2] = { L(gl10), NULL };
            tl_jclass *cfgc = dvm_class_named("javax/microedition/khronos/egl/HuskEGL$Config");
            jobj *eglcfg = cfgc ? dvm_new_object(cfgc) : NULL;
            if (eglcfg) dvm_slots(eglcfg);
            p2[1] = L(eglcfg);
            tl_jni_call(A.gl_renderer, "onSurfaceCreated", "(Ljavax/microedition/khronos/opengles/GL10;Ljavax/microedition/khronos/egl/EGLConfig;)V", p2);
            if (tl_jni_pending()) log_pending("onSurfaceCreated (recreated)");
            jvalue p3[3] = { L(gl10), I(A.cfg.width), I(A.cfg.height) };
            tl_jni_call(A.gl_renderer, "onSurfaceChanged", "(Ljavax/microedition/khronos/opengles/GL10;II)V", p3);
            if (tl_jni_pending()) log_pending("onSurfaceChanged (recreated)");
            atomic_store(&A.force_present, true);
            tl_log_line("javaapp: GL surface recreated; renderer told");
        }
        uint64_t q = app_frame_seq();
        bool app_fresh = q != app_seq;
        app_seq = q;
        /* Content vs the initial clear (1.0.29): the render thread presents
         * a clear frame immediately (force_present at start) so the surface
         * is live from the first tick, but only a frame carrying actual
         * content counts as a frame -- the host's loading overlay and the
         * no-first-frame watchdog key off content, not the clear.
         * A visible web view is content too (1.0.30): web content presents
         * through its own host view under the GL surface, so a WebView-
         * first app (a loading page, a web main screen) produced no GL
         * content signal and the loading overlay never lifted. */
        bool content = drew || fresh || app_fresh || tl_web_any_visible();
        if (content || atomic_exchange(&A.force_present, false)) {
            makeCurrent(dpy, surf, surf, ui);
            if (!app) { clearColor(0, 0, 0, tl_web_any_visible() && !app_frame_on() ? 0 : 1); clear(0x4000); }     /* web views show through from under the screen */
            if (!app) app_frame_draw(&appov, &appup, A.cfg.width, A.cfg.height);
            if (tl_ui_has_frame()) ov_draw(&ov, A.cfg.width, A.cfg.height);
            if (!swapBuffers(dpy, surf)) {
                /* a stale EGL surface (backgrounding took the drawable): rebuild it, and the app context if it went too */
                tl_log_line("javaapp: swap failed (egl error 0x%x); recreating the EGL surface", getError ? (unsigned)getError() : 0);
                makeCurrent(dpy, NULL, NULL, NULL);
                if (destroySurface) destroySurface(dpy, surf);
                surf = tl_egl_create_present_surface(dpy, cfg, tl_nwindow_get());
                if (!surf || !makeCurrent(dpy, surf, surf, ui)) { tl_log_line("javaapp: EGL surface recreation failed; render thread ends"); break; }
                if (app && !makeCurrent(dpy, surf, surf, app)) {
                    tl_log_line("javaapp: app GL context lost; recreating it");
                    if (destroyContext) destroyContext(dpy, app);
                    app = NULL; app_renderer = NULL;
                    atomic_store(&A.gl_surface_recreated, true);
                }
                makeCurrent(dpy, surf, surf, ui);
                if (tl_ui_has_frame()) ov_draw(&ov, A.cfg.width, A.cfg.height);
                swapBuffers(dpy, surf);
            }
            if (content) {
                atomic_fetch_add(&A.frames, 1);
                if (!atomic_exchange(&A.first_content, true)) {
                    long tl_boot_elapsed_ms(void);
                    tl_log_line("boot: stage=first-frame t=%ldms", tl_boot_elapsed_ms());
                }
            }
        }
        /* Idle backoff (1.0.42): a static screen (a chat list, a paused
         * video) needs no 60 Hz polling -- after half a second without
         * content the loop checks at 20 Hz, so wakeups and JNI polls drop
         * by two thirds; the first new frame is at most 50 ms late, and
         * any content restores the 60 Hz pace at once. */
        if (content || drew || fresh) idle_ticks = 0; else idle_ticks++;
        next += idle_ticks > 30 ? 1000000000ll / 20 : 1000000000ll / 60;
        int64_t late = now_ns() - next;
        if (late > 100000000ll) next = now_ns();
        else if (late < 0) { struct timespec ts = { 0, (long)(-late) }; nanosleep(&ts, NULL); }
    }
    atomic_store(&A.gl_done, true);
    return NULL;
}

/* ================================================================== the driver */

static uint32_t rd32le(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }
static uint16_t rd16le(const uint8_t *p) { return (uint16_t)(p[0] | p[1] << 8); }
static bool pool_str(const uint8_t *pool, size_t sz, uint32_t idx, char *out, size_t n)
{
    uint32_t count = rd32le(pool + 8), flags = rd32le(pool + 16), strings = rd32le(pool + 20);
    if (idx >= count) return false;
    uint32_t off = rd32le(pool + 28 + 4 * idx);
    const uint8_t *p = pool + strings + off;
    if (p >= pool + sz) return false;
    if (flags & 0x100) {                                       /* UTF-8 */
        if (*p & 0x80) p += 2; else p++;
        size_t len = *p; if (*p & 0x80) { len = ((size_t)(p[0] & 0x7f) << 8) | p[1]; p += 2; } else p++;
        snprintf(out, n, "%.*s", (int)len, (const char *)p);
    } else {
        size_t len = rd16le(p); p += 2;
        size_t k = 0;
        for (size_t i = 0; i < len && k + 1 < n; i++) { uint16_t c = rd16le(p + 2 * i); out[k++] = c < 0x80 ? (char)c : '?'; }
        out[k] = 0;
    }
    return true;
}

/* The launcher activity and package, from the binary manifest. */
bool tl_javaapp_manifest(const char *apk, char *pkg, size_t pn, char *activity, size_t an, char *application, size_t apn)
{
    tl_zip z; char err[160];
    if (!tl_zip_open(&z, apk, err, sizeof(err))) return false;
    bool ok = false;
    const tl_zip_entry *e = tl_zip_find(&z, "AndroidManifest.xml");
    const uint8_t *d; size_t len; bool owned = false;
    char act[260] = "", found[260] = "", app[260] = "";
    if (application && apn) application[0] = 0;
    if (e && tl_zip_data(&z, e, 8u << 20, &d, &len, &owned, err, sizeof(err)) && len > 8 && rd16le(d) == 0x0003) {
        const uint8_t *pool = NULL; size_t psz = 0;
        const uint8_t *resmap = NULL; uint32_t nres = 0;              /* string index -> attribute resource id */
        for (size_t off = rd16le(d + 2); off + 8 <= len; ) {
            uint16_t type = rd16le(d + off); uint32_t size = rd32le(d + off + 4);
            if (size < 8 || off + size > len) break;
            if (type == 0x0001) { pool = d + off; psz = size; }
            else if (type == 0x0180) { resmap = d + off + rd16le(d + off + 2); nres = (size - rd16le(d + off + 2)) / 4; }
            else if (type == 0x0102 && pool && size >= 36) {
                const uint8_t *el = d + off;
                char name[64] = "";
                pool_str(pool, psz, rd32le(el + 20), name, sizeof(name));
                uint16_t astart = rd16le(el + 24), asize = rd16le(el + 26), acount = rd16le(el + 28);
                for (unsigned i = 0; i < acount; i++) {
                    const uint8_t *at = el + 16 + astart + (size_t)i * asize;
                    char an2[64] = "", av[260] = "";
                    uint32_t ni = rd32le(at + 4);
                    if (!pool_str(pool, psz, ni, an2, sizeof(an2))) continue;
                    /* a shrunk manifest keeps only the attribute's resource id (PayPal's): name and targetActivity by id */
                    if (!an2[0] && resmap && ni < nres) {
                        uint32_t id = rd32le(resmap + 4 * ni);
                        if (id == 0x01010003) snprintf(an2, sizeof(an2), "name"); else if (id == 0x01010202) snprintf(an2, sizeof(an2), "targetActivity");
                    }
                    if (rd32le(at + 8) != 0xFFFFFFFFu) pool_str(pool, psz, rd32le(at + 8), av, sizeof(av));
                    if (!strcmp(name, "manifest") && !strcmp(an2, "package")) snprintf(pkg, pn, "%s", av);
                    if (!strcmp(name, "application") && !strcmp(an2, "name")) snprintf(app, sizeof(app), "%s", av);
                    if ((!strcmp(name, "activity") || !strcmp(name, "activity-alias")) && !strcmp(an2, "name")) snprintf(act, sizeof(act), "%s", av);
                    if (!strcmp(name, "activity-alias") && !strcmp(an2, "targetActivity")) snprintf(act, sizeof(act), "%s", av);
                    if (!strcmp(name, "category") && !strcmp(an2, "name") && !strcmp(av, "android.intent.category.LAUNCHER") && act[0] && !found[0]) snprintf(found, sizeof(found), "%s", act);
                }
            }
            off += size;
        }
    }
    if (found[0]) {
        if (found[0] == '.') snprintf(activity, an, "%s%s", pkg, found);
        else if (!strchr(found, '.')) snprintf(activity, an, "%s.%s", pkg, found);
        else snprintf(activity, an, "%s", found);
        ok = true;
    }
    /* the app's Application subclass, created and its onCreate run before any activity */
    if (app[0] && application && apn) {
        if (app[0] == '.') snprintf(application, apn, "%s%s", pkg, app);
        else if (!strchr(app, '.')) snprintf(application, apn, "%s.%s", pkg, app);
        else snprintf(application, apn, "%s", app);
    }
    if (owned) free((void *)d);
    tl_zip_close(&z);
    return ok;
}

/* The pending exception's stack trace, through android.util.Log, line by line; the exception is cleared. */
static void log_pending_stack(void)
{
    jobj *e = tl_jni_pending_object();
    if (!e) return;
    tl_jni_clear();
    jvalue a[1] = { L(e) }, r;
    if (!tl_dvm_call_static("android/util/Log", "getStackTraceString", "(Ljava/lang/Throwable;)Ljava/lang/String;", a, &r)) { tl_jni_clear(); return; }
    const char *t = tl_jni_string(r.l);
    while (t && *t) {
        const char *nl = strchr(t, '\n');
        int len = nl ? (int)(nl - t) : (int)strlen(t);
        tl_log_line("javaapp:   %.*s", len, t);
        t = nl ? nl + 1 : NULL;
    }
}

/* The runtime-ready gate (1.0.29): the runtime prepares on its own
 * thread (husk_java_prepare) while this driver parses the manifest,
 * brings EGL up and loads resources; the app's main thread waits here
 * for the natives instead of the whole launch serialising on them. */
void tl_javaapp_set_runtime_state(int state) { atomic_store(&A.runtime_state, state); }
bool tl_javaapp_clean_exit(void) { return atomic_load(&A.clean_exit); }
static void *app_main(void *arg)
{
    void tl_thread_altstack(void); tl_thread_altstack();
    (void)arg;
    pthread_setname_np("main");
    {
        long tl_boot_elapsed_ms(void);
        void tl_stall_wait_begin(const char *);
        void tl_stall_wait_end(void);
        long from = tl_boot_elapsed_ms();
        /* named wait (1.0.30): the 1.0.29 device log showed frames=0
         * with no stall lines at all while this gate and the prepare
         * thread's JIT wait parked invisibly */
        tl_stall_wait_begin("runtime-ready gate");
        while (atomic_load(&A.runtime_state) == 0 && tl_boot_elapsed_ms() - from < 60000) usleep(2000);
        tl_stall_wait_end();
        if (atomic_load(&A.runtime_state) != 1) {
            tl_log_line("javaapp: the Dalvik runtime did not become ready (state=%d after %ldms)", atomic_load(&A.runtime_state), tl_boot_elapsed_ms() - from);
            snprintf(A.fatal_reason, sizeof(A.fatal_reason), "java runtime failed to start");
            atomic_store(&A.ended, true);
            atomic_store(&A.app_done, true);
            return NULL;
        }
        if (tl_boot_elapsed_ms() - from >= 100)
            tl_log_line("boot: stage=runtime-waited t=%ldms waited=%ldms", tl_boot_elapsed_ms(), tl_boot_elapsed_ms() - from);
    }
    jvalue r;
    bool ok = false;
    if (tl_dvm_defines_class("husk/AppRunner")) {
        jvalue a[2] = { L(dvm_new_string_utf8(A.activity)), L(A.application[0] ? dvm_new_string_utf8(A.application) : NULL) };
        ok = tl_dvm_call_static("husk/AppRunner", "run", "(Ljava/lang/String;Ljava/lang/String;)V", a, &r);
    } else if (tl_dvm_defines_class("android/app/ActivityThread")) {
        tl_log_line("javaapp: AOSP ActivityThread on the boot path");
        jobj *args = tl_jni_new_obj_array(tl_jni_class("java/lang/String"), 0);
        jvalue a[1] = { L(args) };
        ok = tl_dvm_call_static("android/app/ActivityThread", "main", "([Ljava/lang/String;)V", a, &r);
    } else {
        tl_log_line("javaapp: no AppRunner and no ActivityThread on the boot path");
    }
    if (!ok) {
        char buf[800];
        tl_log_line("javaapp: the app's main thread ended with %s", tl_dvm_describe_pending(buf, sizeof(buf)) ? buf : "?");
        snprintf(A.fatal_reason, sizeof(A.fatal_reason), "java %s", buf);
        log_pending_stack();
        atomic_store(&A.ended, true);
    }
    atomic_store(&A.app_done, true);
    return NULL;
}

/* An empty file in the native library directory for each library the APKs carry: ClassLoader.findLibrary() and File.exists() checks
 * find it (Unity asks the class loader where libil2cpp is), while loading still takes the library from the APK by its name. */
/* The hygiene pass below opens and reads every non-empty library file on
   every start (220 stat/open/read rounds for a big app, all before the
   app thread exists). A marker records the APK identity the pass last
   verified; while it matches, existing files are trusted and only
   missing stand-ins are created. */
static bool g_stub_hygiene_fresh;
static void stub_lib(const char *name, uint64_t size, void *dir)
{
    char p[1400]; snprintf(p, sizeof(p), "%s/%s", (const char *)dir, name);
    struct stat st;
    bool have = stat(p, &st) == 0;
    /* The file carries the APK's real bytes (1.0.44), as Android's
       installer extraction would leave it: file-graph loaders (WeChat's
       cso) parse these files, and the empty stand-ins written before
       parsed as nothing. A size mismatch against the APK entry is the
       tell -- it also heals stand-ins older cores left behind, which
       the hygiene marker alone trusted forever. */
    if (!have || st.st_size != (off_t)size) {
        if (tl_ld_extract_lib(name, p)) return;
        if (!have) { int fd = open(p, O_CREAT | O_WRONLY, 0755); if (fd >= 0) close(fd); }
        return;
    }
    if (g_stub_hygiene_fresh) return;
    /* Hygiene (1.0.33): a stale 32-bit copy from an earlier
       universal-package install must not sit where findLibrary
       points while the APK carries the arm64 library. Replace it
       with the APK's bytes, as Android's installer extraction
       would. Guest code that reads the file itself (hash checks)
       then also sees the right library. */
    if (st.st_size > 0) {
        int fd = open(p, O_RDONLY);
        uint8_t hdr[20]; ssize_t hn = fd >= 0 ? read(fd, hdr, sizeof(hdr)) : 0;
        if (fd >= 0) close(fd);
        bool elf32 = hn == (ssize_t)sizeof(hdr) && !memcmp(hdr, "\x7f" "ELF", 4) && hdr[4] == 1 && (hdr[18] | (hdr[19] << 8)) == 40;
        if (elf32 && tl_ld_extract_lib(name, p))
            tl_log_line("javaapp: %s in the library directory was a stale 32-bit copy; replaced with the APK's arm64-v8a copy", name);
    }
}

bool tl_javaapp_start(const tl_javaapp_config *cfg)
{
    atomic_store(&A.app_done, false); atomic_store(&A.gl_done, false);
    atomic_store(&A.ended, false);
    atomic_store(&A.clean_exit, false);
    atomic_store(&A.paused, false);
    atomic_store(&A.frames, 0);
    atomic_store(&A.first_content, false);
    atomic_store(&A.force_present, true);   /* present a clear frame at once; the host overlay covers it until first content (1.0.29) */
    A.qn = 0; A.gl_view = NULL; A.gl_renderer = NULL; A.content = NULL; A.gl_started = false;
    /* stores into a library's executable view (data sharing a page with its code, as Unity's does) go through the writable one */
    { void tl_codewrite_enable(void); tl_codewrite_enable(); }
    A.cfg = *cfg;
    log_display("start");
    tl_set_surface_config(cfg->width > cfg->height ? 2 : 1, cfg->night_mode ? 1 : 0);
    snprintf(A.apk, sizeof(A.apk), "%s", cfg->apk_path);
    /* JIT-less mode: LuaJIT (LÖVE games) runs its interpreter, as the SDL driver already has it do */
    if (getenv("TL_NO_XMEM")) { void tl_luajit_interpreter_only(void); tl_luajit_interpreter_only(); }
    /* an app whose manifest needs OpenGL ES 3.1 or 3.2 is told the driver has it (ANGLE over Metal stops at 3.0; the shim writes
       its 310/320 es shaders down), as it would otherwise refuse to start */
    { int tl_manifest_gles(const char *); void tl_egl_es3_claim(int); int gv = tl_manifest_gles(cfg->apk_path);
      if (gv >= 0x30001) { tl_egl_es3_claim(gv & 0xffff); tl_log_line("egl: the manifest asks for OpenGL ES 3.%d: the driver is described so", gv & 0xffff); } }
    /* the data folder as its canonical path: apps check where a file lands with getCanonicalPath() against getFilesDir() or
       getExternalFilesDir() (Sims FreePlay's zip-slip guard refused all its game data), and on iOS the container is /var/...,
       which is /private/var/... once resolved */
    mkdir(cfg->data_dir, 0755);
    /* ...unless that path has a space, which an Android data path never has: Qt splits its library list on them (a Mac volume
       name has one) */
    { char canon[PATH_MAX]; snprintf(A.data, sizeof(A.data), "%s", realpath(cfg->data_dir, canon) && !strchr(canon, ' ') ? canon : cfg->data_dir); }
    snprintf(A.ext, sizeof(A.ext), "%s/sdcard", A.data);
    snprintf(A.fwres, sizeof(A.fwres), "%s", cfg->framework_res ? cfg->framework_res : "");
    for (int i = 0; i < 4; i++) A.insets[i] = cfg->insets[i];
    mkdir(A.data, 0755); mkdir(A.ext, 0755);
    if (!tl_javaapp_manifest(cfg->apk_path, A.pkg, sizeof(A.pkg), A.activity, sizeof(A.activity), A.application, sizeof(A.application))) {
        /* a feature split can declare the launcher (Chromium's: the "chrome" split has the Main alias) */
        const char *tl_ld_queued_split(int i);
        bool got = false;
        for (int i = 0; !got && tl_ld_queued_split(i); i++) {
            char spkg[260] = "";
            got = tl_javaapp_manifest(tl_ld_queued_split(i), spkg, sizeof(spkg), A.activity, sizeof(A.activity), NULL, 0);
            if (got && !A.pkg[0]) snprintf(A.pkg, sizeof(A.pkg), "%s", spkg);
        }
        if (!got) { tl_log_line("javaapp: the manifest names no launcher activity"); return false; }
    }
    if (cfg->package_name && cfg->package_name[0]) snprintf(A.pkg, sizeof(A.pkg), "%s", cfg->package_name);
    { void tl_set_process_name(const char *n); tl_set_process_name(A.pkg); }
    husk_aosp_set_session(A.pkg, cfg->width, cfg->height);
    tl_log_line("javaapp: %s, launcher %s, application %s", A.pkg, A.activity, A.application[0] ? A.application : "(none)");
    tl_nwindow_configure(cfg->width, cfg->height, cfg->metal_layer);
    if (cfg->angle_egl && !tl_egl_init(cfg->angle_egl, cfg->angle_gles, cfg->frame_dir, cfg->frame_every)) return false;
    { void tl_set_data_dir(const char *dir); tl_set_data_dir(A.data); }
    /* the environment every Android process starts with (TrustedCertificateStore builds paths from ANDROID_DATA) */
    setenv("ANDROID_DATA", "/data", 0); setenv("ANDROID_ROOT", "/system", 0); setenv("ANDROID_STORAGE", "/storage", 0);
    setenv("EXTERNAL_STORAGE", "/sdcard", 0); setenv("ANDROID_ASSETS", "/system/app", 0); setenv("BOOTCLASSPATH", "", 0);
    if (!tl_ld_add_apk(cfg->apk_path)) return false;
    if (!tl_dvm_add_apk(cfg->apk_path)) return false;
    { char lib[1100]; snprintf(lib, sizeof(lib), "%s/lib", A.data); mkdir(lib, 0755); snprintf(lib, sizeof(lib), "%s/lib/arm64", A.data); mkdir(lib, 0755);
      char mark[1200]; snprintf(mark, sizeof(mark), "%s/.hygiene", lib);
      struct stat ast; char want[128] = "";
      if (stat(A.apk, &ast) == 0) snprintf(want, sizeof(want), "%lld:%lld", (long long)ast.st_size, (long long)ast.st_mtime);
      char have[128] = ""; FILE *mf = fopen(mark, "r");
      if (mf) { if (!fgets(have, sizeof(have), mf)) have[0] = 0; fclose(mf); }
      g_stub_hygiene_fresh = want[0] && !strcmp(have, want);
      tl_ld_apk_libs(stub_lib, lib);
      /* system-library stubs as files in the app's lib dir (1.0.42): file-graph loaders (WeChat's cso) find liblog.so there */
      { void tl_materialize_system_lib_stubs(const char *dir); tl_materialize_system_lib_stubs(lib); }
      if (!g_stub_hygiene_fresh && want[0]) { mf = fopen(mark, "w"); if (mf) { fputs(want, mf); fclose(mf); } }
      g_stub_hygiene_fresh = false; }
    { pthread_attr_t rt; pthread_attr_init(&rt); pthread_attr_setstacksize(&rt, 64u << 20); A.gl_thread_started = pthread_create(&A.gl_thread, &rt, gl_main, NULL) == 0; }
    pthread_attr_t at; pthread_attr_init(&at); pthread_attr_setstacksize(&at, 256u << 20);
    A.app_started = pthread_create(&A.app_thread, &at, app_main, NULL) == 0;
    return A.app_started;
}

static bool join_bounded(pthread_t t, atomic_bool *done, const char *what)
{
    for (int i = 0; i < 300 && !atomic_load(done); i++) usleep(10000);
    if (atomic_load(done)) { pthread_join(t, NULL); return true; }
    tl_log_line("javaapp: %s thread did not stop in 3s (stuck guest code); the session cannot be reused", what);
    return false;
}
bool tl_javaapp_stop(void)
{
    atomic_store(&A.ended, true);
    pthread_mutex_lock(&A.pause_mu);
    pthread_cond_broadcast(&A.pause_cv);   /* a paused render thread must wake to see ended */
    pthread_mutex_unlock(&A.pause_mu);
    bool ok = true;
    if (A.app_started) { ok = join_bounded(A.app_thread, &A.app_done, "app") && ok; A.app_started = false; }
    if (A.gl_thread_started) { ok = join_bounded(A.gl_thread, &A.gl_done, "GL") && ok; A.gl_thread_started = false; }
    A.gl_started = false;
    A.gl_view = NULL; A.gl_renderer = NULL; A.content = NULL;
    pthread_mutex_lock(&A.q_lock); A.qn = 0; pthread_mutex_unlock(&A.q_lock);
    /* resetSession runs Java on this thread: only when the guest threads
     * actually stopped. Against a wedged guest (blocked swap, stuck native)
     * it could block on the locks that guest holds and wedge teardown too. */
    jvalue r;
    if (ok && tl_dvm_defines_class("husk/AppRunner")) tl_dvm_call_static("husk/AppRunner", "resetSession", "()V", NULL, &r);
    atomic_store(&A.ended, false);
    atomic_store(&A.paused, false);
    atomic_store(&A.frames, 0);
    return ok;
}

void tl_javaapp_touch(int phase, int id, float x, float y)
{
    union { float f; int32_t i; } fx, fy; fx.f = x; fy.f = y;
    pthread_mutex_lock(&A.q_lock);
    /* A dropped UP/CANCEL strands a pointer in the Java table and
       every later tap becomes a POINTER_DOWN with no DOWN -- dead
       touch until reopen (1.0.32). MOVEs are expendable: when the
       queue is full, compact them out to make room for anything
       that is not a MOVE; a MOVE that finds no room is dropped. */
    if (A.qn + 4 > 4096 && phase != 1) {
        int w = 0;
        for (int r = 0; r + 4 <= A.qn; r += 4) {
            if (A.q[r] == 1) continue;
            A.q[w] = A.q[r]; A.q[w + 1] = A.q[r + 1]; A.q[w + 2] = A.q[r + 2]; A.q[w + 3] = A.q[r + 3];
            w += 4;
        }
        A.qn = w;
    }
    if (A.qn + 4 <= 4096) { A.q[A.qn++] = phase; A.q[A.qn++] = id; A.q[A.qn++] = fx.i; A.q[A.qn++] = fy.i; }
    pthread_mutex_unlock(&A.q_lock);
}
void tl_javaapp_key(int code, bool down) { tl_javaapp_touch(4, code, down ? 1e-45f : 0.0f, 0); }
void tl_javaapp_back(void) { tl_javaapp_touch(5, 0, 0, 0); }
void tl_javaapp_set_paused(bool p)
{
    if (atomic_exchange(&A.paused, p) != p) tl_javaapp_touch(6, p ? 1 : 0, 0, 0);     /* the activity pauses and resumes with the host */
    { void tl_choreo_set_paused(bool); tl_choreo_set_paused(p); }                        /* the vsync clock stops with the guest (1.0.42) */
    pthread_mutex_lock(&A.pause_mu);
    pthread_cond_broadcast(&A.pause_cv);                                                /* wake the render thread's paused wait */
    pthread_mutex_unlock(&A.pause_mu);
    if (!p) { atomic_store(&A.force_present, true); atomic_store(&A.render_requested, true); }   /* the Metal drawable does not survive backgrounding: present again at once */
}
unsigned long tl_javaapp_frames(void) { return atomic_load(&A.frames); }
bool tl_javaapp_first_frame(void) { return atomic_load(&A.first_content); }
bool tl_javaapp_ended(void) { return atomic_load(&A.ended); }
const char *tl_javaapp_fatal_reason(void) { return A.fatal_reason[0] ? A.fatal_reason : "java main thread ended"; }
