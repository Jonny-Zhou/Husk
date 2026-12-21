/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * The NDK's own libraries: libandroid (looper, assets, windows, sensors), libmediandk,
 * and zlib. EGL and GLES are in husk-tl-egl.c.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-bionic.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <stdbool.h>
#include <time.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>
#include <mach/mach.h>
#include <mach/mach_time.h>
#include <mach/thread_policy.h>

#include "husk-tl-internal.h"
#include "husk-tl-ld.h"
#include "husk-tl-sdl.h"
#include "husk-tl-jni.h"

/* ---------------------------------------------------------------- looper */

/*
 * Android's ALooper is a per-thread event loop that other threads wake with a write
 * to a pipe. Unity's main thread polls it between frames. This one has the wake pipe
 * and nothing else registered on it: no file descriptors, no callbacks.
 */
typedef struct looper_fd { int fd, ident, events; void *callback, *data; struct looper_fd *next; } looper_fd;
typedef struct tl_looper { int wake[2]; atomic_int refs; pthread_t thread; struct tl_looper *next; pthread_mutex_t mu; looper_fd *fds; } tl_looper;
static __thread tl_looper *t_looper;

enum { ALOOPER_POLL_WAKE = -1, ALOOPER_POLL_CALLBACK = -2, ALOOPER_POLL_TIMEOUT = -3, ALOOPER_POLL_ERROR = -4 };
enum { ALOOPER_EVENT_INPUT = 1, ALOOPER_EVENT_OUTPUT = 2, ALOOPER_EVENT_ERROR = 4, ALOOPER_EVENT_HANGUP = 8 };

static tl_looper *looper_make(void)
{
    tl_looper *l = calloc(1, sizeof(*l));
    if (pipe(l->wake) == 0) {
        fcntl(l->wake[0], F_SETFL, O_NONBLOCK);
        fcntl(l->wake[1], F_SETFL, O_NONBLOCK);
    }
    atomic_init(&l->refs, 1);
    pthread_mutex_init(&l->mu, NULL);
    l->thread = pthread_self();
    return l;
}
static void *b_ALooper_prepare(int opts) { (void)opts; if (!t_looper) t_looper = looper_make(); return t_looper; }
static void *b_ALooper_forThread(void) { if (!t_looper && getenv("TL_LOOPER_TRACE")) { char nm[32] = ""; pthread_getname_np(pthread_self(), nm, sizeof(nm)); tl_log_line("looper: ALooper_forThread on '%s', which has none", nm); } return t_looper; }
static void b_ALooper_acquire(tl_looper *l) { if (l) atomic_fetch_add(&l->refs, 1); }
static void b_ALooper_release(tl_looper *l) { (void)l; }
static void b_ALooper_wake(tl_looper *l)
{
    if (!l) return;
    char c = 1;
    (void)!write(l->wake[1], &c, 1);
}

/* A file descriptor the looper watches: with a callback it is called from the polling thread; without one, its ident is returned. */
static int b_ALooper_addFd(tl_looper *l, int fd, int ident, int events, void *callback, void *data)
{
    if (!l || fd < 0) return -1;
    pthread_mutex_lock(&l->mu);
    looper_fd *f = l->fds;
    while (f && f->fd != fd) f = f->next;
    if (!f) { f = calloc(1, sizeof(*f)); f->next = l->fds; l->fds = f; }
    f->fd = fd; f->ident = ident; f->events = events; f->callback = callback; f->data = data;
    pthread_mutex_unlock(&l->mu);
    b_ALooper_wake(l);
    return 1;
}
static int b_ALooper_removeFd(tl_looper *l, int fd)
{
    if (!l) return -1;
    int found = 0;
    pthread_mutex_lock(&l->mu);
    for (looper_fd **pp = &l->fds; *pp; pp = &(*pp)->next)
        if ((*pp)->fd == fd) { looper_fd *dead = *pp; *pp = dead->next; free(dead); found = 1; break; }
    pthread_mutex_unlock(&l->mu);
    return found;
}

static int b_ALooper_pollOnce(int timeout_ms, int *out_fd, int *out_events, void **out_data)
{
    tl_looper *l = t_looper;
    if (out_fd) *out_fd = -1;
    if (out_events) *out_events = 0;
    if (out_data) *out_data = NULL;
    if (!l) return ALOOPER_POLL_ERROR;
    struct pollfd pfds[32];
    looper_fd snap[31];
    int n = 0;
    pfds[n++] = (struct pollfd){ l->wake[0], POLLIN, 0 };
    pthread_mutex_lock(&l->mu);
    for (looper_fd *f = l->fds; f && n < 32; f = f->next) {
        short ev = (short)(((f->events & ALOOPER_EVENT_INPUT) ? POLLIN : 0) | ((f->events & ALOOPER_EVENT_OUTPUT) ? POLLOUT : 0));
        snap[n - 1] = *f;
        pfds[n++] = (struct pollfd){ f->fd, ev, 0 };
    }
    pthread_mutex_unlock(&l->mu);
    { static int tr = -1; if (tr < 0) tr = getenv("TL_LOOPER_TRACE") ? 2 : 0; if (tr) { char b[200]; int k = 0; for (int i = 0; i < n && k < 180; i++) k += snprintf(b + k, sizeof(b) - (size_t)k, " %d", pfds[i].fd); tl_log_line("looper: poll(%d ms) on%s", timeout_ms, b); } }
    int r = poll(pfds, (nfds_t)n, timeout_ms);
    { static int tr = -1; if (tr < 0) tr = getenv("TL_LOOPER_TRACE") ? 2 : 0; if (tr) { char b[200]; int k = 0; for (int i = 0; i < n && k < 180; i++) if (pfds[i].revents) k += snprintf(b + k, sizeof(b) - (size_t)k, " %d:%x", pfds[i].fd, pfds[i].revents); tl_log_line("looper: poll -> %d:%s", r, b); } }
    if (r < 0) return ALOOPER_POLL_ERROR;
    if (r == 0) return ALOOPER_POLL_TIMEOUT;
    if (pfds[0].revents & POLLIN) { char buf[64]; while (read(l->wake[0], buf, sizeof(buf)) > 0) {} }
    for (int i = 1; i < n; i++) {
        if (!pfds[i].revents) continue;
        looper_fd *f = &snap[i - 1];
        int ev = ((pfds[i].revents & POLLIN) ? ALOOPER_EVENT_INPUT : 0) | ((pfds[i].revents & POLLOUT) ? ALOOPER_EVENT_OUTPUT : 0)
               | ((pfds[i].revents & POLLERR) ? ALOOPER_EVENT_ERROR : 0) | ((pfds[i].revents & POLLHUP) ? ALOOPER_EVENT_HANGUP : 0);
        if (f->callback) {
            { static int tr = -1; if (tr < 0) tr = getenv("TL_LOOPER_TRACE") ? 1 : 0; if (tr) tl_log_line("looper: callback for fd %d (%d fds watched)", f->fd, n - 1); }
            int keep = ((int (*)(int, int, void *))f->callback)(f->fd, ev, f->data);
            if (!keep) b_ALooper_removeFd(l, f->fd);
            return ALOOPER_POLL_CALLBACK;
        }
        if (out_fd) *out_fd = f->fd;
        if (out_events) *out_events = ev;
        if (out_data) *out_data = f->data;
        return f->ident;
    }
    return ALOOPER_POLL_WAKE;
}
static int b_ALooper_pollAll(int timeout_ms, int *out_fd, int *out_events, void **out_data)
{
    for (;;) {
        int r = b_ALooper_pollOnce(timeout_ms, out_fd, out_events, out_data);
        if (r != ALOOPER_POLL_CALLBACK) return r;
        timeout_ms = 0;
    }
}

/* ----------------------------------------------------------- choreographer */
/*
 * AChoreographer: frame callbacks at the display's vsync, delivered on the thread that asked, through its looper. Flutter's engine
 * times its frames with it (API 29+). One clock thread ticks at 60 Hz and pokes every choreographer that has callbacks waiting; the
 * owner thread's looper runs them with that tick's time, as Android's does.
 */
#define VSYNC_NS 16666667ll
typedef struct chcb { int kind; void *fn, *data; int64_t not_before; struct chcb *next; } chcb;    /* kind 0: frame, 1: frame64, 2: vsync */
typedef struct tl_choreo { tl_looper *looper; int pipe[2]; pthread_mutex_t mu; chcb *pending; void *rate_fn, *rate_data; struct tl_choreo *next; } tl_choreo;
static __thread tl_choreo *t_choreo;
static tl_choreo *g_choreos;
static pthread_mutex_t g_choreo_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_choreo_cv = PTHREAD_COND_INITIALIZER;
static atomic_llong g_vsync_time;
static atomic_bool g_choreo_paused;   /* the guest is backgrounded: no ticks at all (1.0.42) */

/* The host paused or resumed the guest: the vsync clock stops with it, so a
 * backgrounded app costs no 60 Hz wakeups. */
void tl_choreo_set_paused(bool paused)
{
    atomic_store(&g_choreo_paused, paused);
    pthread_mutex_lock(&g_choreo_mu);
    pthread_cond_broadcast(&g_choreo_cv);
    pthread_mutex_unlock(&g_choreo_mu);
}

static int64_t mono_ns(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec; }

/* What a vsync callback is given: one frame timeline, this vsync's. */
typedef struct { int64_t frame_time, deadline, expected_present; } tl_choreo_frame;
static int64_t b_AChoreographerFrameCallbackData_getFrameTimeNanos(const tl_choreo_frame *d) { return d->frame_time; }
static size_t b_AChoreographerFrameCallbackData_getFrameTimelinesLength(const tl_choreo_frame *d) { (void)d; return 1; }
static size_t b_AChoreographerFrameCallbackData_getPreferredFrameTimelineIndex(const tl_choreo_frame *d) { (void)d; return 0; }
static int64_t b_AChoreographerFrameCallbackData_getFrameTimelineVsyncId(const tl_choreo_frame *d, size_t i) { (void)i; return d->frame_time / VSYNC_NS; }
static int64_t b_AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos(const tl_choreo_frame *d, size_t i) { (void)i; return d->expected_present; }
static int64_t b_AChoreographerFrameCallbackData_getFrameTimelineDeadlineNanos(const tl_choreo_frame *d, size_t i) { (void)i; return d->deadline; }

static int choreo_run(int fd, int events, void *data)
{
    (void)events;
    tl_choreo *c = data;
    char buf[64];
    while (read(fd, buf, sizeof(buf)) > 0) {}
    int64_t now = atomic_load(&g_vsync_time);
    pthread_mutex_lock(&c->mu);
    chcb *due = NULL, **keep = &c->pending;
    for (chcb *cb = c->pending; cb;) {
        chcb *n = cb->next;
        if (cb->not_before <= now) { *keep = n; cb->next = due; due = cb; } else keep = &cb->next;
        cb = n;
    }
    pthread_mutex_unlock(&c->mu);
    /* in the order they were posted */
    chcb *rev = NULL;
    while (due) { chcb *n = due->next; due->next = rev; rev = due; due = n; }
    tl_choreo_frame fd_ = { now, now + VSYNC_NS - 2000000, now + 2 * VSYNC_NS };
    { static int tr = -1; if (tr < 0) tr = getenv("TL_CHOREO_TRACE") ? 1 : 0;
      if (tr) { int nd = 0; for (chcb *x = rev; x; x = x->next) nd++; tl_log_line("choreographer: deliver %d at vsync %lld (late %.2f ms)", nd, (long long)now, (mono_ns() - now) / 1e6); } }
    for (chcb *cb = rev; cb;) {
        chcb *n = cb->next;
        if (cb->kind == 0) ((void (*)(long, void *))cb->fn)((long)now, cb->data);
        else if (cb->kind == 1) ((void (*)(int64_t, void *))cb->fn)(now, cb->data);
        else ((void (*)(const tl_choreo_frame *, void *))cb->fn)(&fd_, cb->data);
        free(cb);
        cb = n;
    }
    return 1;
}

static void *choreo_clock(void *arg)
{
    (void)arg;
    pthread_setname_np("husk-vsync");
    /* On time, as a display's vsync is: a plain thread's sleep is coalesced and wakes up to half a frame late (0-8 ms, on a Mac
     * and an iPad alike). Swappy, Unity's frame pacing, keeps its own vsync clock by when these callbacks arrive and lets late ones
     * pull its idea of the frame period up, so with that jitter it runs slower and slower: a game at 60 frames a second at first
     * falls to under 20 within minutes. A time-constraint thread, as an audio or display thread is, wakes within 50 us. */
    {
        mach_timebase_info_data_t tb; mach_timebase_info(&tb);
        thread_time_constraint_policy_data_t p = {
            .period = (uint32_t)((uint64_t)VSYNC_NS * tb.denom / tb.numer), .computation = (uint32_t)(500000ull * tb.denom / tb.numer),
            .constraint = (uint32_t)(2000000ull * tb.denom / tb.numer), .preemptible = 1 };
        kern_return_t kr = thread_policy_set(pthread_mach_thread_np(pthread_self()), THREAD_TIME_CONSTRAINT_POLICY, (thread_policy_t)&p,
                                             THREAD_TIME_CONSTRAINT_POLICY_COUNT);
        if (kr != KERN_SUCCESS) tl_log_line("choreographer: the vsync clock could not have a time-constraint thread (%d); its ticks may come late", kr);
    }
    int64_t next = mono_ns();
    for (;;) {
        /* Demand-driven (1.0.42): with nothing pending anywhere, or while
         * the guest is paused, the clock sleeps on the condvar instead of
         * waking 60 times a second to find no work. choreo_post and
         * tl_choreo_set_paused signal it; the tick phase re-anchors then. */
        pthread_mutex_lock(&g_choreo_mu);
        for (;;) {
            if (!atomic_load(&g_choreo_paused)) {
                bool any = false;
                for (tl_choreo *c = g_choreos; c && !any; c = c->next) {
                    pthread_mutex_lock(&c->mu);
                    any = c->pending != NULL;
                    pthread_mutex_unlock(&c->mu);
                }
                if (any) break;
            }
            pthread_cond_wait(&g_choreo_cv, &g_choreo_mu);
            next = mono_ns();
        }
        pthread_mutex_unlock(&g_choreo_mu);
        next += VSYNC_NS;
        int64_t now = mono_ns();
        if (next > now) { struct timespec ts = { 0, (long)(next - now) }; nanosleep(&ts, NULL); } else next = now;
        atomic_store(&g_vsync_time, next);
        pthread_mutex_lock(&g_choreo_mu);
        for (tl_choreo *c = g_choreos; c; c = c->next) {
            pthread_mutex_lock(&c->mu);
            bool any = c->pending != NULL;
            pthread_mutex_unlock(&c->mu);
            if (any) { char b = 1; (void)!write(c->pipe[1], &b, 1); }
        }
        pthread_mutex_unlock(&g_choreo_mu);
    }
    return NULL;
}

static tl_choreo *b_AChoreographer_getInstance(void)
{
    if (t_choreo) return t_choreo;
    if (!t_looper) { tl_log_line("choreographer: asked for on a thread without a looper"); return NULL; }   /* as on Android */
    tl_choreo *c = calloc(1, sizeof(*c));
    c->looper = t_looper;
    pthread_mutex_init(&c->mu, NULL);
    if (pipe(c->pipe)) { free(c); return NULL; }
    fcntl(c->pipe[0], F_SETFL, O_NONBLOCK); fcntl(c->pipe[1], F_SETFL, O_NONBLOCK);
    b_ALooper_addFd(t_looper, c->pipe[0], ALOOPER_POLL_CALLBACK, ALOOPER_EVENT_INPUT, (void *)choreo_run, c);
    static pthread_t clock_thread;
    pthread_mutex_lock(&g_choreo_mu);
    c->next = g_choreos; g_choreos = c;
    pthread_mutex_unlock(&g_choreo_mu);
    if (!atomic_load(&g_vsync_time)) atomic_store(&g_vsync_time, mono_ns());
    static atomic_bool started;
    if (!atomic_exchange(&started, true)) pthread_create(&clock_thread, NULL, choreo_clock, NULL);
    t_choreo = c;
    return c;
}

static void choreo_post(tl_choreo *c, int kind, void *fn, void *data, int64_t delay_ms)
{
    static int tr = -1; if (tr < 0) tr = getenv("TL_CHOREO_TRACE") ? 1 : 0;
    if (tr) tl_log_line("choreographer: post kind %d on %p", kind, (void *)c);
    if (!c || !fn) return;
    chcb *cb = calloc(1, sizeof(*cb));
    cb->kind = kind; cb->fn = fn; cb->data = data;
    cb->not_before = delay_ms > 0 ? mono_ns() + delay_ms * 1000000ll : 0;
    pthread_mutex_lock(&c->mu);
    cb->next = c->pending; c->pending = cb;
    pthread_mutex_unlock(&c->mu);
    pthread_mutex_lock(&g_choreo_mu);
    pthread_cond_signal(&g_choreo_cv);
    pthread_mutex_unlock(&g_choreo_mu);
}
static void b_AChoreographer_postFrameCallback(tl_choreo *c, void *fn, void *data) { choreo_post(c, 0, fn, data, 0); }
static void b_AChoreographer_postFrameCallbackDelayed(tl_choreo *c, void *fn, void *data, long ms) { choreo_post(c, 0, fn, data, ms); }
static void b_AChoreographer_postFrameCallback64(tl_choreo *c, void *fn, void *data) { choreo_post(c, 1, fn, data, 0); }
static void b_AChoreographer_postFrameCallbackDelayed64(tl_choreo *c, void *fn, void *data, uint32_t ms) { choreo_post(c, 1, fn, data, ms); }
static void b_AChoreographer_postVsyncCallback(tl_choreo *c, void *fn, void *data) { choreo_post(c, 2, fn, data, 0); }
/* The refresh rate never changes: a callback is told 60 Hz once, when it registers. */
static void b_AChoreographer_registerRefreshRateCallback(tl_choreo *c, void *fn, void *data)
{
    if (!c || !fn) return;
    c->rate_fn = fn; c->rate_data = data;
    ((void (*)(int64_t, void *))fn)(VSYNC_NS, data);
}
static void b_AChoreographer_unregisterRefreshRateCallback(tl_choreo *c, void *fn, void *data) { (void)fn; (void)data; if (c) c->rate_fn = NULL; }

/* ----------------------------------------------------------- configuration */

/* AConfiguration: the phone's own language, the surface's current orientation and
 * night mode, a phone-sized device. The language and country come from the one
 * host locale (tl_host_locale, "zh-Hans-CN" -> zh/CN; a script subtag is skipped,
 * AConfiguration carries language and country only). */
typedef struct { char language[2], country[2]; int orientation, density, screen_long, screen_size, ui_mode_type, ui_mode_night; } tl_aconfig;
static void aconfig_fill(tl_aconfig *c)
{
    const char *tag = tl_host_locale();
    memcpy(c->language, "zh", 2); memcpy(c->country, "CN", 2);
    if (tag && tag[0] && tag[1]) {
        c->language[0] = tag[0]; c->language[1] = tag[1];
        /* the country is the last two-letter subtag that is all caps or after a script */
        const char *p = tag + 2;
        while (*p) {
            if (*p == '-' || *p == '_') {
                const char *s = p + 1;
                if (s[0] && s[1] && (s[2] == '-' || s[2] == '_' || !s[2])) { c->country[0] = s[0]; c->country[1] = s[1]; }
                p = s;
            } else p++;
        }
    }
    c->orientation = tl_surface_orientation();
    c->ui_mode_night = tl_surface_night();
    { float tl_surface_density(void); c->density = (int)(tl_surface_density() * 160.0f + 0.5f); }
    c->screen_long = 2; c->screen_size = 2;
    /* A leanback app hears TELEVISION here too (1.0.20), matching Configuration.uiMode. */
    { const char *apk = tl_ld_main_apk(); c->ui_mode_type = (apk && tl_manifest_is_tv(apk)) ? 4 : 1; }
}
static tl_aconfig *b_AConfiguration_new(void)
{
    tl_aconfig *c = calloc(1, sizeof(*c));
    aconfig_fill(c);
    return c;
}
static void b_AConfiguration_delete(tl_aconfig *c) { free(c); }
static void b_AConfiguration_fromAssetManager(tl_aconfig *c, void *mgr) { (void)mgr; if (c) aconfig_fill(c); }
static void b_AConfiguration_getLanguage(tl_aconfig *c, char *out) { out[0] = c->language[0]; out[1] = c->language[1]; }
static void b_AConfiguration_getCountry(tl_aconfig *c, char *out) { out[0] = c->country[0]; out[1] = c->country[1]; }
static int b_AConfiguration_getOrientation(tl_aconfig *c) { return c->orientation; }
static int b_AConfiguration_getDensity(tl_aconfig *c) { return c->density; }
static int b_AConfiguration_getScreenLong(tl_aconfig *c) { return c->screen_long; }
static int b_AConfiguration_getScreenSize(tl_aconfig *c) { return c->screen_size; }
static int b_AConfiguration_getUiModeType(tl_aconfig *c) { return c->ui_mode_type; }
static int b_AConfiguration_getUiModeNight(tl_aconfig *c) { return c->ui_mode_night; }
static int b_AConfiguration_getKeyboard(tl_aconfig *c) { (void)c; return 1; }
static int b_AConfiguration_getNavigation(tl_aconfig *c) { (void)c; return 1; }
static int b_AConfiguration_getTouchscreen(tl_aconfig *c) { (void)c; return 3; }
static int b_AConfiguration_getSdkVersion(tl_aconfig *c) { (void)c; return 34; }
static int b_AConfiguration_getScreenWidthDp(tl_aconfig *c)
{
    int px = tl_surface_width();
    int dpi = c && c->density ? c->density : 480;
    if (px <= 0) px = 1080;
    return px * 160 / dpi;
}
static int b_AConfiguration_getScreenHeightDp(tl_aconfig *c)
{
    int px = tl_surface_height();
    int dpi = c && c->density ? c->density : 480;
    if (px <= 0) px = 2400;
    return px * 160 / dpi;
}

/* SurfaceTransaction stats: the two pure queries a weak-symbol guard may still call through.
 * No latch has happened and no release fence exists, which is the defined empty answer. */
static int64_t b_ASurfaceTransactionStats_getLatchTime(void *stats) { (void)stats; return 0; }
static int b_ASurfaceTransactionStats_getPreviousReleaseFenceFd(void *stats) { (void)stats; return -1; }

/* The NDK binder face (libbinder_ndk), as vendor libraries link it: there is no service manager
 * here, so services answer "not found" and remote transactions fail cleanly, instead of the
 * unresolved-import stub returning garbage into status checks. Local binders and parcels work. */
typedef struct { int status; int exception; const char *message; } tl_astatus;
static tl_astatus g_astatus_ok = { 0, 0, "" };
static tl_astatus g_astatus_err = { -1, 0, "" };
static void *b_AStatus_newOk(void) { return &g_astatus_ok; }
static void *b_AStatus_fromStatus(int s) { return s == 0 ? (void *)&g_astatus_ok : (void *)&g_astatus_err; }
static void b_AStatus_delete(void *s) { (void)s; }
static int b_AStatus_isOk(void *s) { return s == (void *)&g_astatus_ok; }
static int b_AStatus_getStatus(void *s) { return s == (void *)&g_astatus_ok ? 0 : -1; }
static int b_AStatus_getExceptionCode(void *s) { (void)s; return 0; }
static const char *b_AStatus_getMessage(void *s) { (void)s; return ""; }
static void *b_AServiceManager_checkService(const char *name) { (void)name; return NULL; }
static void *b_AServiceManager_getService(const char *name) { (void)name; return NULL; }

typedef struct { void *on_create, *on_destroy, *on_transact; } tl_aibinder_class;
typedef struct { tl_aibinder_class *cls; void *user; } tl_aibinder;
typedef struct { tl_aibinder *binder; } tl_aibinder_weak;
typedef struct { uint8_t *buf; size_t len, cap, pos; } tl_aparcel;

static tl_aparcel *aparcel_new(void) { return calloc(1, sizeof(tl_aparcel)); }
static void aparcel_put(tl_aparcel *p, const void *d, size_t n)
{
    if (p->len + n > p->cap) { size_t nc = (p->len + n) * 2 + 64; p->buf = realloc(p->buf, nc); p->cap = nc; }
    memcpy(p->buf + p->len, d, n);
    p->len += n;
}
static int aparcel_get(tl_aparcel *p, void *d, size_t n)
{
    if (!p || p->pos + n > p->len) return -1;
    memcpy(d, p->buf + p->pos, n);
    p->pos += n;
    return 0;
}
static int aparcel_write_utf8(tl_aparcel *p, const char *s, int32_t len)
{
    if (!s) { int32_t n = -1; aparcel_put(p, &n, 4); return 0; }
    size_t slen = len < 0 ? strlen(s) : (size_t)len;
    uint16_t *u = malloc((slen + 1) * 2 * sizeof(uint16_t));
    size_t un = 0;
    for (size_t i = 0; i < slen; ) {
        uint32_t cp; uint8_t c = (uint8_t)s[i];
        if (c < 0x80) { cp = c; i += 1; }
        else if ((c & 0xe0) == 0xc0 && i + 1 < slen) { cp = ((c & 0x1f) << 6) | ((uint8_t)s[i + 1] & 0x3f); i += 2; }
        else if ((c & 0xf0) == 0xe0 && i + 2 < slen) { cp = ((c & 0x0f) << 12) | (((uint8_t)s[i + 1] & 0x3f) << 6) | ((uint8_t)s[i + 2] & 0x3f); i += 3; }
        else if ((c & 0xf8) == 0xf0 && i + 3 < slen) { cp = ((c & 0x07) << 18) | (((uint8_t)s[i + 1] & 0x3f) << 12) | (((uint8_t)s[i + 2] & 0x3f) << 6) | ((uint8_t)s[i + 3] & 0x3f); i += 4; }
        else { cp = 0xfffd; i += 1; }
        if (cp >= 0x10000) { cp -= 0x10000; u[un++] = (uint16_t)(0xd800 + (cp >> 10)); u[un++] = (uint16_t)(0xdc00 + (cp & 0x3ff)); }
        else u[un++] = (uint16_t)cp;
    }
    int32_t n = (int32_t)un;
    aparcel_put(p, &n, 4);
    aparcel_put(p, u, un * 2);
    uint16_t z = 0;
    aparcel_put(p, &z, 2);
    free(u);
    return 0;
}
static int aparcel_read_utf8(tl_aparcel *p, char **out)
{
    *out = NULL;
    int32_t n;
    if (aparcel_get(p, &n, 4)) return -1;
    if (n < 0) return 0;
    uint16_t *u = malloc(((size_t)n + 1) * 2);
    if (aparcel_get(p, u, (size_t)n * 2)) { free(u); return -1; }
    uint16_t z;
    aparcel_get(p, &z, 2);
    char *tmp = malloc((size_t)n * 3 + 1);
    size_t tn = 0;
    for (int32_t i = 0; i < n; ) {
        uint32_t cp = u[i++];
        if (cp >= 0xd800 && cp < 0xdc00 && i < n) { uint32_t lo = u[i]; if (lo >= 0xdc00 && lo < 0xe000) { cp = 0x10000 + ((cp - 0xd800) << 10) + (lo - 0xdc00); i++; } }
        if (cp < 0x80) tmp[tn++] = (char)cp;
        else if (cp < 0x800) { tmp[tn++] = (char)(0xc0 | (cp >> 6)); tmp[tn++] = (char)(0x80 | (cp & 0x3f)); }
        else if (cp < 0x10000) { tmp[tn++] = (char)(0xe0 | (cp >> 12)); tmp[tn++] = (char)(0x80 | ((cp >> 6) & 0x3f)); tmp[tn++] = (char)(0x80 | (cp & 0x3f)); }
        else { tmp[tn++] = (char)(0xf0 | (cp >> 18)); tmp[tn++] = (char)(0x80 | ((cp >> 12) & 0x3f)); tmp[tn++] = (char)(0x80 | ((cp >> 6) & 0x3f)); tmp[tn++] = (char)(0x80 | (cp & 0x3f)); }
    }
    tmp[tn] = 0;
    free(u);
    *out = tmp;
    return 0;
}
static void b_AParcel_delete(void *pv) { tl_aparcel *p = pv; if (p) { free(p->buf); free(p); } }
static int b_AParcel_writeInt32(void *pv, int32_t v) { if (!pv) return -1; aparcel_put(pv, &v, 4); return 0; }
static int b_AParcel_readInt32(void *pv, int32_t *v) { return aparcel_get(pv, v, 4); }
static int b_AParcel_writeBool(void *pv, int v) { uint8_t b = v ? 1 : 0; if (!pv) return -1; aparcel_put(pv, &b, 1); return 0; }
static int b_AParcel_readBool(void *pv, int *v) { uint8_t b; if (aparcel_get(pv, &b, 1)) return -1; *v = b ? 1 : 0; return 0; }
static int b_AParcel_writeInt32Array(void *pv, const int32_t *a, int32_t n) { if (!pv) return -1; aparcel_put(pv, &n, 4); if (a && n > 0) aparcel_put(pv, a, (size_t)n * 4); return 0; }
static int b_AParcel_readInt32Array(void *pv, int32_t *a, int32_t *n)
{
    int32_t cnt;
    if (aparcel_get(pv, &cnt, 4)) return -1;
    tl_aparcel *p = pv;
    if (cnt > 0) {
        if (p->pos + (size_t)cnt * 4 > p->len) return -1;
        if (a && n && *n >= cnt) memcpy(a, p->buf + p->pos, (size_t)cnt * 4);
        p->pos += (size_t)cnt * 4;
    }
    if (n) *n = cnt;
    return 0;
}
static int b_AParcel_writeDoubleArray(void *pv, const double *a, int32_t n) { if (!pv) return -1; aparcel_put(pv, &n, 4); if (a && n > 0) aparcel_put(pv, a, (size_t)n * 8); return 0; }
static int b_AParcel_readDoubleArray(void *pv, double *a, int32_t *n)
{
    int32_t cnt;
    if (aparcel_get(pv, &cnt, 4)) return -1;
    tl_aparcel *p = pv;
    if (cnt > 0) {
        if (p->pos + (size_t)cnt * 8 > p->len) return -1;
        if (a && n && *n >= cnt) memcpy(a, p->buf + p->pos, (size_t)cnt * 8);
        p->pos += (size_t)cnt * 8;
    }
    if (n) *n = cnt;
    return 0;
}
static int b_AParcel_writeString(void *pv, const char *s, int32_t len) { if (!pv) return -1; return aparcel_write_utf8(pv, s, len); }
static int b_AParcel_readString(void *pv, char **s, void *alloc)
{
    char *tmp = NULL;
    if (aparcel_read_utf8(pv, &tmp)) return -1;
    if (s) {
        *s = NULL;
        if (tmp) {
            char *dst = alloc ? ((char *(*)(void *, int32_t))alloc)(s, (int32_t)strlen(tmp)) : NULL;
            if (dst) { memcpy(dst, tmp, strlen(tmp) + 1); *s = dst; }
        }
    }
    free(tmp);
    return 0;
}
static int b_AParcel_writeStringArray(void *pv, const char *const *a, int32_t n)
{
    if (!pv) return -1;
    aparcel_put(pv, &n, 4);
    for (int32_t i = 0; i < n; i++) aparcel_write_utf8(pv, a ? a[i] : NULL, -1);
    return 0;
}
static int b_AParcel_readStringArray(void *pv, void *array_data, void *alloc)
{
    int32_t n;
    if (aparcel_get(pv, &n, 4)) return -1;
    if (n < 0) return 0;
    typedef char *(*arr_alloc)(void *, int32_t, int32_t);
    for (int32_t i = 0; i < n; i++) {
        char *tmp = NULL;
        if (aparcel_read_utf8(pv, &tmp)) return -1;
        if (alloc) {
            char *dst = ((arr_alloc)alloc)(array_data, i, tmp ? (int32_t)strlen(tmp) : -1);
            if (dst && tmp) memcpy(dst, tmp, strlen(tmp) + 1);
        }
        free(tmp);
    }
    return 0;
}
static int b_AParcel_writeStrongBinder(void *pv, void *binder) { if (!pv) return -1; int64_t v = (int64_t)(uintptr_t)binder; aparcel_put(pv, &v, 8); return 0; }
static int b_AParcel_readStrongBinder(void *pv, void **binder) { int64_t v; if (aparcel_get(pv, &v, 8)) return -1; if (binder) *binder = (void *)(uintptr_t)v; return 0; }
static int b_AParcel_writeStatusHeader(void *pv, void *status) { (void)status; int32_t ex = 0; if (!pv) return -1; aparcel_put(pv, &ex, 4); return 0; }
static int b_AParcel_readStatusHeader(void *pv, void **status)
{
    int32_t ex;
    if (aparcel_get(pv, &ex, 4)) return -1;
    if (ex != 0) { char *tmp = NULL; aparcel_read_utf8(pv, &tmp); free(tmp); }
    if (status) *status = ex == 0 ? (void *)&g_astatus_ok : (void *)&g_astatus_err;
    return 0;
}
static void *b_AIBinder_Class_define(const char *name, void *on_create, void *on_destroy, void *on_transact)
{
    (void)name;
    tl_aibinder_class *c = calloc(1, sizeof(*c));
    c->on_create = on_create; c->on_destroy = on_destroy; c->on_transact = on_transact;
    return c;
}
static void b_AIBinder_Class_setOnDump(void *c, void *fn) { (void)c; (void)fn; }
static void b_AIBinder_associateClass(void *b, void *c) { if (b && c) ((tl_aibinder *)b)->cls = c; }
static void *b_AIBinder_new(void *cls, void *args)
{
    tl_aibinder *b = calloc(1, sizeof(*b));
    b->cls = cls;
    b->user = args;
    if (cls && ((tl_aibinder_class *)cls)->on_create) b->user = ((void *(*)(void *))((tl_aibinder_class *)cls)->on_create)(args);
    return b;
}
static void *b_AIBinder_getUserData(void *b) { return b ? ((tl_aibinder *)b)->user : NULL; }
static void b_AIBinder_incStrong(void *b) { (void)b; }
static void b_AIBinder_decStrong(void *b) { (void)b; }
static int b_AIBinder_isRemote(void *b) { (void)b; return 0; }
static void *b_AIBinder_Weak_new(void *b) { tl_aibinder_weak *w = calloc(1, sizeof(*w)); w->binder = b; return w; }
static void *b_AIBinder_Weak_promote(void *w) { return w ? (void *)((tl_aibinder_weak *)w)->binder : NULL; }
static void b_AIBinder_Weak_delete(void *w) { free(w); }
static void *b_AIBinder_DeathRecipient_new(void *fn) { (void)fn; return calloc(1, 8); }
static void b_AIBinder_DeathRecipient_delete(void *r) { free(r); }
static void *b_AIBinder_linkToDeath(void *b, void *r, void *cookie) { (void)b; (void)r; (void)cookie; return &g_astatus_ok; }
static void *b_AIBinder_unlinkToDeath(void *b, void *r, void *cookie) { (void)b; (void)r; (void)cookie; return &g_astatus_ok; }
static void *b_AIBinder_dump(void *b, int fd, const char **args, unsigned n) { (void)b; (void)fd; (void)args; (void)n; return &g_astatus_ok; }
static void b_AIBinder_markVintfStability(void *b) { (void)b; }
static void *b_AIBinder_toJavaBinder(void *env, void *b) { (void)env; (void)b; return NULL; }
static void *b_AIBinder_prepareTransaction(void *b, void **out) { (void)b; if (out) *out = aparcel_new(); return &g_astatus_ok; }
static void *b_AIBinder_transact(void *b, uint32_t code, void *in, void *out, uint32_t flags)
{
    (void)flags;
    tl_aibinder *binder = b;
    if (binder && binder->cls && binder->cls->on_transact)
        return ((void *(*)(void *, uint32_t, void *, void *))binder->cls->on_transact)(b, code, in, out);
    return &g_astatus_err;
}

/* ---------------------------------------------------------------- assets */

typedef struct { const uint8_t *data; size_t len; size_t pos; uint8_t *owned; char name[400]; } tl_asset;

static void *b_AAssetManager_fromJava(void *env, void *obj) { (void)env; (void)obj; static int mgr; return &mgr; }

static void *b_AAssetManager_open(void *mgr, const char *name, int mode)
{
    (void)mgr; (void)mode;
    char path[1024];
    snprintf(path, sizeof(path), "assets/%s", name);
    static int trace = -1;
    if (trace < 0) trace = getenv("TL_FILE_TRACE") != NULL;
    if (trace) tl_log_line("assets: open %s", name);
    /* TL_ASSET_DIR: a file of that name under this directory stands in for the one in the APK (to change a game's config while debugging) */
    if (getenv("TL_ASSET_DIR")) {
        char alt[1100];
        snprintf(alt, sizeof(alt), "%s/%s", getenv("TL_ASSET_DIR"), name);
        FILE *fp = fopen(alt, "rb");
        if (fp) {
            fseek(fp, 0, SEEK_END); long n = ftell(fp); fseek(fp, 0, SEEK_SET);
            uint8_t *buf = malloc((size_t)n + 1);
            if (buf && fread(buf, 1, (size_t)n, fp) == (size_t)n) {
                fclose(fp);
                tl_asset *a = calloc(1, sizeof(*a));
                a->data = buf; a->len = (size_t)n; a->owned = buf;
                return a;
            }
            free(buf); fclose(fp);
        }
    }
    for (int i = 0;; i++) {
        const tl_zip *z = tl_ld_apk_at(i);
        if (!z) break;
        const tl_zip_entry *e = tl_zip_find(z, path);
        if (!e) continue;
        const uint8_t *data; size_t n; bool owned; char err[160];
        if (!tl_zip_data(z, e, (size_t)2 << 30, &data, &n, &owned, err, sizeof(err))) {
            tl_log_line("assets: %s: %s", name, err);
            return NULL;
        }
        /* Unity 6's Mimalloc aborts under AOT: its arena trim munmaps huge reservations that
         * can overlap dylibs. The Dynamic Heap allocator does not. */
        if (getenv("TL_NO_XMEM") && name && strstr(name, "boot.config")
            && !memmem(data, n, "memorysetup-main-allocator-mimalloc-enabled=0", 45)) {
            static const char extra[] = "\nmemorysetup-main-allocator-mimalloc-enabled=0\n";
            uint8_t *b = malloc(n + sizeof(extra));
            if (b) {
                memcpy(b, data, n); memcpy(b + n, extra, sizeof(extra) - 1);
                if (owned) free((void *)data);
                data = b; n += sizeof(extra) - 1; owned = true;
                tl_log_line("unity: boot.config: Mimalloc disabled (JIT-less)");
            }
        }
        tl_asset *a = calloc(1, sizeof(*a));
        a->data = data; a->len = n;
        if (owned) a->owned = (uint8_t *)data;
        snprintf(a->name, sizeof(a->name), "%s", name);
        return a;
    }
    return NULL;
}
/*
 * AAudio, the way FMOD (Minecraft's audio) prefers to play: a stream whose data callback the system calls for the next burst of
 * samples. The output is always 48 kHz stereo 16-bit; a thread of ours calls the game's callback for a burst and hands the result
 * to the host audio (tl_cocos_audio_hook, which blocks until the speakers have room -- that is what paces the game's mixer).
 * Recording is not offered.
 */
extern void (*tl_cocos_audio_hook)(const int16_t *samples, int frames, int channels, int rate);

enum { AA_OK = 0, AA_UNAVAILABLE = -899, AA_TIMEOUT = -885, AA_FORMAT_I16 = 1, AA_FORMAT_FLOAT = 2, AA_STATE_OPEN = 2, AA_STATE_STARTED = 4, AA_STATE_PAUSED = 6,
       AA_STATE_FLUSHED = 8, AA_STATE_STOPPED = 10, AA_STATE_CLOSED = 12 };
#define AA_RATE 48000
#define AA_CHANNELS 2
#define AA_BURST 1024

typedef int (*aa_data_cb)(void *stream, void *user, void *data, int frames);
typedef struct aa_builder { aa_data_cb cb; void *user; int direction, per_callback, format, channels; } aa_builder;
typedef struct aa_stream {
    aa_data_cb cb; void *user;
    int burst;                                  /* frames per data callback */
    int format, channels;                       /* what the app asked for: 16-bit or float, mono or stereo */
    _Atomic int64_t frames;                     /* written to the speakers so far */
    atomic_int state, buffer_size;
    atomic_bool run;
    pthread_t thread;
    bool thread_started;
} aa_stream;

static int b_AAudio_createStreamBuilder(void **builder) { aa_builder *b = calloc(1, sizeof(*b)); *builder = b; return b ? AA_OK : AA_UNAVAILABLE; }
static int b_AAudioStreamBuilder_delete(aa_builder *b) { free(b); return AA_OK; }
static void b_AAudioStreamBuilder_setDataCallback(aa_builder *b, aa_data_cb cb, void *user) { b->cb = cb; b->user = user; }
static void b_AAudioStreamBuilder_setDirection(aa_builder *b, int d) { b->direction = d; }
static void b_AAudioStreamBuilder_ignore(aa_builder *b, int v) { (void)b; (void)v; }
static void b_AAudioStreamBuilder_setFramesPerDataCallback(aa_builder *b, int n) { b->per_callback = n; }
static void b_AAudioStreamBuilder_setFormat(aa_builder *b, int f) { b->format = f; }
static void b_AAudioStreamBuilder_setChannelCount(aa_builder *b, int n) { b->channels = n; }
static void b_AAudioStreamBuilder_setChannelMask(aa_builder *b, uint32_t m) { b->channels = __builtin_popcount(m) == 1 ? 1 : 2; }
static void b_AAudioStreamBuilder_setErrorCallback(aa_builder *b, void *cb, void *user) { (void)b; (void)cb; (void)user; }

static int b_AAudioStreamBuilder_openStream(aa_builder *b, aa_stream **out)
{
    if (b->direction != 0) return AA_UNAVAILABLE;                   /* output only */
    aa_stream *s = calloc(1, sizeof(*s));
    s->cb = b->cb; s->user = b->user;
    s->burst = b->per_callback > 0 && b->per_callback <= 8192 ? b->per_callback : AA_BURST;
    s->format = b->format == AA_FORMAT_FLOAT ? AA_FORMAT_FLOAT : AA_FORMAT_I16;
    s->channels = b->channels == 1 ? 1 : AA_CHANNELS;
    atomic_store(&s->state, AA_STATE_OPEN); atomic_store(&s->buffer_size, s->burst * 2);
    *out = s;
    tl_log_line("aaudio: stream opened (%d Hz, %d channels, %s, %s, burst %d)", AA_RATE, s->channels, s->format == AA_FORMAT_FLOAT ? "float" : "16-bit",
                s->cb ? "data callback" : "written", s->burst);
    return AA_OK;
}

/* the app's frames (its format and channel count) as 16-bit stereo for the host; out holds frames * 2 samples */
static const int16_t *aa_convert(aa_stream *s, const void *in, int frames, int16_t *out)
{
    if (s->format == AA_FORMAT_I16 && s->channels == AA_CHANNELS) return in;
    for (int i = 0; i < frames; i++)
        for (int c = 0; c < AA_CHANNELS; c++) {
            int k = i * s->channels + (s->channels == 1 ? 0 : c);
            if (s->format == AA_FORMAT_FLOAT) { float f = ((const float *)in)[k] * 32767.0f; out[i * 2 + c] = (int16_t)(f > 32767.0f ? 32767 : f < -32768.0f ? -32768 : f); }
            else out[i * 2 + c] = ((const int16_t *)in)[k];
        }
    return out;
}
static void aa_play(aa_stream *s, const void *buf, int frames)
{
    static __thread int16_t *conv; static __thread int conv_frames;
    if (frames > conv_frames) { free(conv); conv = malloc((size_t)frames * AA_CHANNELS * sizeof(int16_t)); conv_frames = conv ? frames : 0; }
    if (!conv) return;
    const int16_t *pcm = aa_convert(s, buf, frames, conv);
    if (tl_cocos_audio_hook) tl_cocos_audio_hook(pcm, frames, AA_CHANNELS, AA_RATE);
    else { struct timespec ts = { 0, (long)((double)frames * 1e9 / AA_RATE) }; nanosleep(&ts, NULL); }
}
static void *aa_pump(void *arg)
{
    aa_stream *s = arg;
    pthread_setname_np("aaudio-pump");
    int n = s->burst;
    /* sized for the app's format (Unity asks for float: a 16-bit buffer was half what it wrote) and the full buffer capacity, as Android's is */
    size_t frame_bytes = (size_t)s->channels * (s->format == AA_FORMAT_FLOAT ? 4 : 2), cap = (size_t)(n > AA_BURST * 8 ? n : AA_BURST * 8);
    uint8_t *buf = calloc(cap, frame_bytes);
    while (atomic_load(&s->run)) {
        memset(buf, 0, (size_t)n * frame_bytes);
        int r = s->cb(s, s->user, buf, n);
        if (!atomic_load(&s->run)) break;
        { static bool said; if (!said) { for (size_t i = 0; i < (size_t)n * frame_bytes; i++) if (buf[i]) { said = true; tl_log_line("aaudio: the game's first non-silent burst (byte %zu)", i); break; } } }
        aa_play(s, buf, n);
        atomic_fetch_add(&s->frames, n);
        if (r != 0) break;
    }
    free(buf);
    return NULL;
}

static int b_AAudioStream_requestStart(aa_stream *s)
{
    atomic_store(&s->state, AA_STATE_STARTED);
    if (!s->cb) return AA_OK;                                       /* written streams play as write() is called */
    if (atomic_exchange(&s->run, true)) return AA_OK;
    pthread_attr_t a; pthread_attr_init(&a); pthread_attr_setstacksize(&a, 1u << 20);
    s->thread_started = pthread_create(&s->thread, &a, aa_pump, s) == 0;
    pthread_attr_destroy(&a);
    return AA_OK;
}
static int aa_stop(aa_stream *s, int state)
{
    if (atomic_exchange(&s->run, false) && s->thread_started) { pthread_join(s->thread, NULL); s->thread_started = false; }
    atomic_store(&s->state, state);
    return AA_OK;
}
static int b_AAudioStream_requestStop(aa_stream *s) { return aa_stop(s, AA_STATE_STOPPED); }
static int b_AAudioStream_close(aa_stream *s) { aa_stop(s, AA_STATE_CLOSED); free(s); return AA_OK; }
static int b_AAudioStream_getSampleRate(aa_stream *s) { (void)s; return AA_RATE; }
static int b_AAudioStream_getChannelCount(aa_stream *s) { return s->channels; }
static int b_AAudioStream_getFormat(aa_stream *s) { return s->format; }
static int b_AAudioStream_getDeviceId(aa_stream *s) { (void)s; return 0; }
static int b_AAudioStream_getFramesPerBurst(aa_stream *s) { return s->burst; }
static int b_AAudioStream_getFramesPerDataCallback(aa_stream *s) { return s->burst; }
static int b_AAudioStream_getBufferCapacityInFrames(aa_stream *s) { (void)s; return AA_BURST * 8; }
static int b_AAudioStream_getBufferSizeInFrames(aa_stream *s) { return atomic_load(&s->buffer_size); }
static int b_AAudioStream_setBufferSizeInFrames(aa_stream *s, int n) { atomic_store(&s->buffer_size, n); return n; }
static int b_AAudioStream_getXRunCount(aa_stream *s) { (void)s; return 0; }
static int b_AAudioStream_getState(aa_stream *s) { return atomic_load(&s->state); }
static int b_AAudioStream_read(aa_stream *s, void *buf, int frames, long timeout) { (void)s; (void)buf; (void)frames; (void)timeout; return AA_UNAVAILABLE; }
static int b_AAudioStream_requestPause(aa_stream *s) { return aa_stop(s, AA_STATE_PAUSED); }
static int b_AAudioStream_requestFlush(aa_stream *s) { atomic_store(&s->state, AA_STATE_FLUSHED); return AA_OK; }
static int b_AAudioStream_release(aa_stream *s) { (void)s; return AA_OK; }
/* a stream without a data callback: the app pushes 16-bit stereo frames, and the host audio's blocking paces it */
static int b_AAudioStream_write(aa_stream *s, const void *buf, int frames, int64_t timeout)
{
    (void)timeout;
    if (atomic_load(&s->state) != AA_STATE_STARTED) return 0;
    aa_play(s, buf, frames);
    atomic_fetch_add(&s->frames, frames);
    return frames;
}
static int b_AAudioStream_waitForStateChange(aa_stream *s, int input, int *next, int64_t timeout_ns)
{
    for (int64_t waited = 0;; waited += 5000000) {
        int st = atomic_load(&s->state);
        if (st != input || waited >= timeout_ns) { if (next) *next = st; return st != input ? AA_OK : AA_TIMEOUT; }
        struct timespec ts = { 0, 5000000 }; nanosleep(&ts, NULL);
    }
}
static int b_AAudioStream_getTimestamp(aa_stream *s, int clockid, int64_t *pos, int64_t *ns)
{
    (void)clockid;
    struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
    if (pos) *pos = atomic_load(&s->frames);
    if (ns) *ns = (int64_t)t.tv_sec * 1000000000ll + t.tv_nsec;
    return AA_OK;
}
static int64_t b_AAudioStream_getFramesWritten(aa_stream *s) { return atomic_load(&s->frames); }
static int64_t b_AAudioStream_getFramesRead(aa_stream *s) { return atomic_load(&s->frames); }
static int b_AAudioStream_getPerformanceMode(aa_stream *s) { (void)s; return 10; }            /* NONE */
static int b_AAudioStream_getSharingMode(aa_stream *s) { (void)s; return 1; }                 /* SHARED */
static int b_AAudioStream_getUsage(aa_stream *s) { (void)s; return 14; }                      /* GAME */
static int b_AAudioStream_getContentType(aa_stream *s) { (void)s; return 2; }                 /* MUSIC */
static int b_AAudioStream_getInputPreset(aa_stream *s) { (void)s; return 6; }                 /* VOICE_RECOGNITION */
static int b_AAudioStream_getSessionId(aa_stream *s) { (void)s; return -1; }                  /* NONE */
static int b_AAudioStream_getAllowedCapturePolicy(aa_stream *s) { (void)s; return 1; }        /* ALL */
static bool b_AAudioStream_false(aa_stream *s) { (void)s; return false; }
static uint32_t b_AAudioStream_getChannelMask(aa_stream *s) { return s->channels == 1 ? 1 : 3; }   /* MONO / STEREO */
static int b_AAudioStream_getSpatializationBehavior(aa_stream *s) { (void)s; return 1; }      /* AUTO */
static int b_AAudioStream_getHardwareChannelCount(aa_stream *s) { (void)s; return AA_CHANNELS; }
static int b_AAudioStream_getHardwareSampleRate(aa_stream *s) { (void)s; return AA_RATE; }
static int b_AAudioStream_getHardwareFormat(aa_stream *s) { (void)s; return AA_FORMAT_I16; }
static const char *b_AAudio_convertResultToText(int r) { (void)r; return "AAudio is not available"; }

/* AAssetDir: the files directly under an asset directory, across the APKs */
typedef struct { char **names; size_t n, pos; } tl_assetdir;
static void *b_AAssetManager_openDir(void *mgr, const char *dir)
{
    (void)mgr;
    if (getenv("TL_FILE_TRACE")) tl_log_line("assets: openDir %s", dir);
    char prefix[1024];
    size_t pl = (size_t)snprintf(prefix, sizeof(prefix), "assets/%s%s", dir, dir[0] && dir[strlen(dir) - 1] != '/' ? "/" : "");
    tl_assetdir *d = calloc(1, sizeof(*d));
    size_t cap = 0;
    for (int i = 0;; i++) {
        const tl_zip *z = tl_ld_apk_at(i);
        if (!z) break;
        for (size_t k = 0; k < z->count; k++) {
            const char *name = z->entries[k].name;
            if (strncmp(name, prefix, pl) != 0 || !name[pl] || strchr(name + pl, '/')) continue;
            if (d->n == cap) { cap = cap ? cap * 2 : 64; d->names = realloc(d->names, cap * sizeof(char *)); }
            d->names[d->n++] = strdup(name + pl);
        }
    }
    return d;
}
static const char *b_AAssetDir_getNextFileName(tl_assetdir *d) { return d && d->pos < d->n ? d->names[d->pos++] : NULL; }
static void b_AAssetDir_close(tl_assetdir *d) { if (!d) return; for (size_t i = 0; i < d->n; i++) free(d->names[i]); free(d->names); free(d); }
static unsigned long b_deflateBound(void *strm, unsigned long n) { (void)strm; return n + (n >> 12) + (n >> 14) + (n >> 25) + 13; }

static void b_AAsset_close(tl_asset *a) { if (a) { free(a->owned); free(a); } }
static int b_AAsset_read(tl_asset *a, void *buf, size_t n)
{
    size_t left = a->len - a->pos;
    if (n > left) n = left;
    memcpy(buf, a->data + a->pos, n);
    a->pos += n;
    return (int)n;
}
static long b_AAsset_getLength(tl_asset *a) { return (long)a->len; }
static long b_AAsset_getRemainingLength(tl_asset *a) { return (long)(a->len - a->pos); }
static const void *b_AAsset_getBuffer(tl_asset *a) { return a->data; }
static long b_AAsset_seek(tl_asset *a, long off, int whence)
{
    long base = whence == 0 ? 0 : whence == 1 ? (long)a->pos : (long)a->len;
    long np = base + off;
    if (np < 0 || (size_t)np > a->len) return -1;
    a->pos = (size_t)np;
    return np;
}
static int b_AAsset_isAllocated(tl_asset *a) { return a->owned != NULL; }
/* a descriptor on the APK and the asset's place in it, for an asset stored uncompressed; -1 for a compressed one (as Android does) */
bool tl_assetstream_stored(const char *name, int *fd, int64_t *off, int64_t *len);
static int b_AAsset_openFileDescriptor64(tl_asset *a, int64_t *start, int64_t *len)
{
    int fd; int64_t o, l;
    if (!a || !a->name[0] || !tl_assetstream_stored(a->name, &fd, &o, &l)) return -1;
    if (start) *start = o;
    if (len) *len = l;
    return fd;
}
static int b_AAsset_openFileDescriptor(tl_asset *a, long *start, long *len)
{
    int64_t o = 0, l = 0; int fd = b_AAsset_openFileDescriptor64(a, &o, &l);
    if (fd >= 0) { if (start) *start = (long)o; if (len) *len = (long)l; }
    return fd;
}

/* OpenMAX AL: there is no media engine of that kind here (XA_RESULT_FEATURE_UNSUPPORTED) */
static uint32_t b_xaCreateEngine(void **engine, uint32_t n, const void *opts, uint32_t ni, const void *ids, const void *req) { (void)n; (void)opts; (void)ni; (void)ids; (void)req; if (engine) *engine = NULL; return 12; }
static uint32_t b_xaQueryNumSupportedEngineInterfaces(uint32_t *n) { if (n) *n = 0; return 0; }
static uint32_t b_xaQuerySupportedEngineInterfaces(uint32_t i, const void **id) { (void)i; (void)id; return 2; }   /* XA_RESULT_PARAMETER_INVALID */

/* ASharedMemory: an unnamed file of the size asked, as a descriptor to map (Android's is ashmem / memfd) */
/* ---- thermal state and performance hints (libandroid, API 30-35): a device that is never hot, and hint sessions that accept every
 * report. Unity's Adaptive Performance asks both; weak imports it calls without checking must not be left at zero. */
static int g_thermal_mgr, g_hint_mgr;
static void *b_AThermal_acquireManager(void) { return &g_thermal_mgr; }
static void b_AThermal_releaseManager(void *m) { (void)m; }
static int b_AThermal_getCurrentThermalStatus(void *m) { (void)m; return 0; }      /* ATHERMAL_STATUS_NONE */
static int b_AThermal_registerThermalStatusListener(void *m, void *cb, void *data) { (void)m; (void)cb; (void)data; return 0; }
static int b_AThermal_unregisterThermalStatusListener(void *m, void *cb, void *data) { (void)m; (void)cb; (void)data; return 0; }
static float b_AThermal_getThermalHeadroom(void *m, int forecastSeconds) { (void)m; (void)forecastSeconds; return 0.25f; }
static int b_AThermal_getThermalHeadroomThresholds(void *m, const void **out, size_t *n) { (void)m; if (out) *out = NULL; if (n) *n = 0; return 0; }
static void *b_APerformanceHint_getManager(void) { return &g_hint_mgr; }
static void *b_APerformanceHint_createSession(void *m, const int32_t *tids, size_t n, int64_t target) { (void)m; (void)tids; (void)n; (void)target; return calloc(1, 16); }
static int64_t b_APerformanceHint_getPreferredUpdateRateNanos(void *m) { (void)m; return 16666666; }
static int b_APerformanceHint_ok(void *s, int64_t v) { (void)s; (void)v; return 0; }
static void b_APerformanceHint_closeSession(void *s) { free(s); }
static int b_APerformanceHint_setThreads(void *s, const int32_t *tids, size_t n) { (void)s; (void)tids; (void)n; return 0; }
static int b_APerformanceHint_reportActualWorkDuration2(void *s, void *w) { (void)s; (void)w; return 0; }
static void *b_AWorkDuration_create(void) { return calloc(1, 32); }
static void b_AWorkDuration_release(void *w) { free(w); }
static void b_AWorkDuration_set(void *w, int64_t v) { (void)w; (void)v; }

static int b_ASharedMemory_create(const char *name, size_t size)
{
    (void)name;
    char path[] = "/tmp/husk-ashmem-XXXXXX";
    int fd = mkstemp(path);
    if (fd < 0) return -1;
    unlink(path);
    if (ftruncate(fd, (off_t)size)) { close(fd); return -1; }
    return fd;
}
static size_t b_ASharedMemory_getSize(int fd) { struct stat st; return fstat(fd, &st) ? 0 : (size_t)st.st_size; }
static int b_ASharedMemory_setProt(int fd, int prot) { (void)fd; (void)prot; return 0; }
static int b_ASharedMemory_dupFromJava(void *env, void *obj) { (void)env; (void)obj; return -1; }

/* ---------------------------------------------------------------- windows */

/*
 * The input queue a NativeActivity's glue attaches to its looper (Unreal Engine's does). Events are the NDK's opaque AInputEvent: here a small record the accessors
 * below read. A touch from the host is queued and a byte written to a pipe the looper watches, which is how the real queue wakes the thread that owns it.
 */
typedef struct tl_ievent {
    int type;                                   /* AINPUT_EVENT_TYPE_KEY 1, _MOTION 2 */
    int source, device, action, meta, flags, keycode, button_state, nptr;
    int pid[10]; float px[10], py[10];
    float axis[48]; bool has_axes;                /* a joystick event: every axis by Android's axis number */
    int64_t time;
    struct tl_ievent *next;
} tl_ievent;
static struct {
    int rd, wr, ident;
    bool ready, attached;
    pthread_mutex_t mu;
    tl_ievent *head, *tail;
    int nptr, pid[10]; float px[10], py[10];    /* the fingers down now, to say who else is touching when one changes */
} IQ = { .rd = -1, .wr = -1, .mu = PTHREAD_MUTEX_INITIALIZER };

static void iq_init(void)
{
    if (IQ.ready) return;
    int fds[2];
    if (pipe(fds) != 0) return;
    fcntl(fds[0], F_SETFL, O_NONBLOCK); fcntl(fds[1], F_SETFL, O_NONBLOCK);
    IQ.rd = fds[0]; IQ.wr = fds[1]; IQ.ready = true;
}
static void iq_push(tl_ievent *e)
{
    pthread_mutex_lock(&IQ.mu);
    if (IQ.tail) IQ.tail->next = e; else IQ.head = e;
    IQ.tail = e;
    pthread_mutex_unlock(&IQ.mu);
    char c = 1; (void)!write(IQ.wr, &c, 1);
}
/* A touch in surface pixels: phase 0 down, 1 move, 2 up, 3 cancel -- the same words the other engines are given. Safe from any thread. */
void tl_inq_touch(int phase, int id, float x, float y)
{
    iq_init();
    if (!IQ.ready || !IQ.attached) return;
    pthread_mutex_lock(&IQ.mu);
    int idx = -1;
    for (int i = 0; i < IQ.nptr; i++) if (IQ.pid[i] == id) idx = i;
    int action;
    if (phase == 0) {
        if (idx < 0 && IQ.nptr < 10) { idx = IQ.nptr++; IQ.pid[idx] = id; }
        if (idx < 0) { pthread_mutex_unlock(&IQ.mu); return; }
        IQ.px[idx] = x; IQ.py[idx] = y;
        action = IQ.nptr == 1 ? 0 /* DOWN */ : (5 /* POINTER_DOWN */ | (idx << 8));
    } else if (idx < 0) { pthread_mutex_unlock(&IQ.mu); return; }
    else if (phase == 1) { IQ.px[idx] = x; IQ.py[idx] = y; action = 2; }
    else if (phase == 2) { IQ.px[idx] = x; IQ.py[idx] = y; action = IQ.nptr == 1 ? 1 /* UP */ : (6 /* POINTER_UP */ | (idx << 8)); }
    else action = 3;
    tl_ievent *e = calloc(1, sizeof(*e));
    e->type = 2; e->source = 0x1002 /* touchscreen */; e->device = 1; e->action = action; e->nptr = IQ.nptr;
    for (int i = 0; i < IQ.nptr; i++) { e->pid[i] = IQ.pid[i]; e->px[i] = IQ.px[i]; e->py[i] = IQ.py[i]; }
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); e->time = (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec;
    if (phase == 2 || phase == 3) {                       /* the finger leaves the list after the event that says so */
        if (phase == 3) IQ.nptr = 0;
        else { for (int i = idx; i + 1 < IQ.nptr; i++) { IQ.pid[i] = IQ.pid[i + 1]; IQ.px[i] = IQ.px[i + 1]; IQ.py[i] = IQ.py[i + 1]; } IQ.nptr--; }
    }
    pthread_mutex_unlock(&IQ.mu);
    iq_push(e);
}

/* A controller button (action 0 down, 1 up, an Android key code) and the state of its sticks, triggers and hat (axes by Android axis number), from any thread. */
void tl_inq_key(int device, int source, int action, int keycode)
{
    iq_init();
    if (!IQ.ready || !IQ.attached) return;
    tl_ievent *e = calloc(1, sizeof(*e));
    e->type = 1; e->source = source; e->device = device; e->action = action; e->keycode = keycode;
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); e->time = (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec;
    iq_push(e);
}
void tl_inq_axes(int device, const float *axes48)
{
    iq_init();
    if (!IQ.ready || !IQ.attached) return;
    tl_ievent *e = calloc(1, sizeof(*e));
    e->type = 2; e->source = 0x01000010 /* joystick */; e->device = device; e->action = 2 /* MOVE */; e->nptr = 1; e->has_axes = true;
    memcpy(e->axis, axes48, sizeof(e->axis));
    e->px[0] = e->axis[0]; e->py[0] = e->axis[1];
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); e->time = (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec;
    iq_push(e);
}

static void b_AInputQueue_attachLooper(void *q, void *looper, int ident, void *cb, void *data)
{
    (void)q;
    iq_init();
    if (!IQ.ready || !looper) return;
    IQ.ident = ident; IQ.attached = true;
    b_ALooper_addFd(looper, IQ.rd, ident, ALOOPER_EVENT_INPUT, cb, data);
}
static void b_AInputQueue_detachLooper(void *q) { (void)q; IQ.attached = false; if (t_looper && IQ.ready) b_ALooper_removeFd(t_looper, IQ.rd); }
static int32_t b_AInputQueue_hasEvents(void *q) { (void)q; return IQ.head != NULL; }
static int32_t b_AInputQueue_getEvent(void *q, void **ev)
{
    (void)q;
    pthread_mutex_lock(&IQ.mu);
    tl_ievent *e = IQ.head;
    if (e) { IQ.head = e->next; if (!IQ.head) IQ.tail = NULL; }
    pthread_mutex_unlock(&IQ.mu);
    if (ev) *ev = e;
    if (e && IQ.ready) { char c; (void)!read(IQ.rd, &c, 1); }
    return e ? 0 : -1;
}
static int32_t b_AInputQueue_preDispatchEvent(void *q, void *ev) { (void)q; (void)ev; return 0; }
static void b_AInputQueue_finishEvent(void *q, void *ev, int handled) { (void)q; (void)handled; free(ev); }

static int32_t b_AInputEvent_getType(const tl_ievent *e) { return e->type; }
static int32_t b_AInputEvent_getSource(const tl_ievent *e) { return e->source; }
static int32_t b_AInputEvent_getDeviceId(const tl_ievent *e) { return e->device; }
static int32_t b_AMotionEvent_getAction(const tl_ievent *e) { return e->action; }
static int32_t b_AMotionEvent_getFlags(const tl_ievent *e) { return e->flags; }
static int32_t b_AMotionEvent_getMetaState(const tl_ievent *e) { return e->meta; }
static int32_t b_AMotionEvent_getButtonState(const tl_ievent *e) { return e->button_state; }
static int32_t b_AMotionEvent_getEdgeFlags(const tl_ievent *e) { (void)e; return 0; }
static int64_t b_AMotionEvent_getEventTime(const tl_ievent *e) { return e->time; }
static int64_t b_AMotionEvent_getDownTime(const tl_ievent *e) { return e->time; }
static size_t b_AMotionEvent_getPointerCount(const tl_ievent *e) { return (size_t)e->nptr; }
static int32_t b_AMotionEvent_getPointerId(const tl_ievent *e, size_t i) { return i < (size_t)e->nptr ? e->pid[i] : 0; }
static float b_AMotionEvent_getX(const tl_ievent *e, size_t i) { return i < (size_t)e->nptr ? e->px[i] : 0.0f; }
static float b_AMotionEvent_getY(const tl_ievent *e, size_t i) { return i < (size_t)e->nptr ? e->py[i] : 0.0f; }
static float b_AMotionEvent_getPressure(const tl_ievent *e, size_t i) { (void)e; (void)i; return 1.0f; }
static float b_AMotionEvent_getSize(const tl_ievent *e, size_t i) { (void)e; (void)i; return 0.1f; }
static size_t b_AMotionEvent_getHistorySize(const tl_ievent *e) { (void)e; return 0; }
static float b_AMotionEvent_getAxisValue(const tl_ievent *e, int32_t axis, size_t i)
{
    if (e->has_axes && axis >= 0 && axis < 48) return e->axis[axis];
    if (axis == 0) return b_AMotionEvent_getX(e, i);
    if (axis == 1) return b_AMotionEvent_getY(e, i);
    return 0.0f;
}
static int32_t b_AKeyEvent_getAction(const tl_ievent *e) { return e->action; }
static int32_t b_AKeyEvent_getKeyCode(const tl_ievent *e) { return e->keycode; }
static int32_t b_AKeyEvent_getFlags(const tl_ievent *e) { return e->flags; }
static int32_t b_AKeyEvent_getMetaState(const tl_ievent *e) { return e->meta; }
static int32_t b_AKeyEvent_getRepeatCount(const tl_ievent *e) { (void)e; return 0; }
static int32_t b_AKeyEvent_getScanCode(const tl_ievent *e) { (void)e; return 0; }
static void b_ANativeActivity_noop(void *a) { (void)a; }
static void b_ANativeActivity_flags(void *a, uint32_t add, uint32_t remove) { (void)a; (void)add; (void)remove; }
static void b_ANativeActivity_input(void *a, uint32_t flags) { (void)a; (void)flags; }


typedef struct tl_nwindow { atomic_int refs; int width, height, format; void *layer; jobj *texture; void *bits; void *reader; } tl_nwindow;
static tl_nwindow g_window = { 1, 1080, 2400, 1, NULL, NULL, NULL, NULL };

void tl_nwindow_configure(int w, int h, void *layer) { g_window.width = w; g_window.height = h; g_window.layer = layer; }
void tl_nwindow_resize(int w, int h) { g_window.width = w; g_window.height = h; }
void *tl_nwindow_get(void) { atomic_fetch_add(&g_window.refs, 1); return &g_window; }

/* Reader windows (1.0.41): an AImageReader's ANativeWindow. The reader owns
 * one reference; AImageReader_getWindow hands the guest another, so the
 * guest's ANativeWindow_release balances its own. The reader pointer is
 * cleared when the reader is deleted, so a leaked window reference can
 * never reach a freed reader. */
#include "husk-tl-ndk-media.h"
void *tl_nwindow_new_reader(int w, int h, int format, void *reader)
{
    tl_nwindow *win = calloc(1, sizeof(*win));
    if (!win) return NULL;
    atomic_store(&win->refs, 1);
    win->width = w; win->height = h; win->format = format; win->reader = reader;
    return win;
}
void *tl_nwindow_reader(void *window) { return window ? ((tl_nwindow *)window)->reader : NULL; }
void tl_nwindow_set_reader(void *window, void *reader) { if (window) ((tl_nwindow *)window)->reader = reader; }
void tl_nwindow_acquire_ref(void *window) { if (window) atomic_fetch_add(&((tl_nwindow *)window)->refs, 1); }
void tl_nwindow_release_ref(void *window)
{
    tl_nwindow *w = window;
    if (!w) return;
    if (atomic_fetch_sub(&w->refs, 1) == 1 && w != &g_window) { free(w->bits); free(w); }
}
void *tl_nwindow_native(void *window) { return window ? ((tl_nwindow *)window)->layer : NULL; }
int tl_nwindow_width(void *window) { return window ? ((tl_nwindow *)window)->width : 0; }
int tl_nwindow_height(void *window) { return window ? ((tl_nwindow *)window)->height : 0; }
/* A window on a TextureView's SurfaceTexture (a Surface made on one): drawn off-screen, each frame handed to the texture. */
void *tl_nwindow_texture(void *window) { return window ? ((tl_nwindow *)window)->texture : NULL; }
/* rgba (w x h, top row first unless flip) to the texture's next frame */
void tl_nwindow_post(void *window, const void *rgba, int w, int h, bool flip)
{
    tl_nwindow *win = window;
    if (!win || !win->texture) return;
    jvalue a[4]; a[0].j = (int64_t)(uintptr_t)rgba; a[1].i = w; a[2].i = h; a[3].z = flip;
    tl_jni_call(win->texture, "huskPostRgba", "(JIIZ)V", a);
    if (tl_jni_pending()) tl_jni_clear();
}

static void b_atrace_noop(void) {}
static bool b_atrace_false(void) { return false; }
int tl_AndroidBitmap_getInfo(void *env, void *bitmap, void *info);
int tl_AndroidBitmap_lockPixels(void *env, void *bitmap, void **addr);
int tl_AndroidBitmap_unlockPixels(void *env, void *bitmap);
int32_t tl_AndroidBitmap_getDataSpace(void *env, void *bitmap);
static void *b_ANativeWindow_fromSurface(void *env, void *surface)
{
    (void)env;
    jobj *tex = surface ? tl_jni_get_field(surface, "huskTexture", "Landroid/graphics/SurfaceTexture;").l : NULL;
    if (tl_jni_pending()) { tl_jni_clear(); tex = NULL; }
    if (tex) {
        tl_nwindow *w = calloc(1, sizeof(*w));
        atomic_store(&w->refs, 1); w->format = 1; w->texture = tl_jni_ref(tex);
        jobj *sz = tl_jni_call(tex, "huskSize", "()[I", NULL).l;
        if (tl_jni_pending()) tl_jni_clear();
        if (sz && sz->arr.len >= 2) { w->width = ((int32_t *)sz->arr.data)[0]; w->height = ((int32_t *)sz->arr.data)[1]; }
        if (w->width <= 0 || w->height <= 0) { w->width = g_window.width; w->height = g_window.height; }
        tl_log_line("ndk: native window on a SurfaceTexture, %dx%d", w->width, w->height);
        return w;
    }
    atomic_fetch_add(&g_window.refs, 1); return &g_window;
}
static void b_ANativeWindow_acquire(tl_nwindow *w) { if (w) atomic_fetch_add(&w->refs, 1); }
static void b_ANativeWindow_release(tl_nwindow *w)
{
    if (!w) return;
    if (atomic_fetch_sub(&w->refs, 1) == 1 && w != &g_window) { free(w->bits); free(w); }
}
/* software drawing (ANativeWindow_lock): texture windows draw into a buffer
 * the app writes; reader windows with a packed format do the same and post
 * into their AImageReader (1.0.41). YUV/JPEG reader windows are produced by
 * the camera and the codec, never locked. */
typedef struct { int32_t width, height, stride, format; void *bits; uint32_t reserved[6]; } tl_nwbuffer;
static int nw_bpp(int format)
{
    switch (format) {
    case 1: case 2: return 4;    /* RGBA_8888 / RGBX_8888 */
    case 3: return 3;            /* RGB_888 */
    case 4: return 2;            /* RGB_565 */
    case 0x16: return 8;         /* RGBA_FP16 */
    default: return 0;
    }
}
static int b_ANativeWindow_lock(tl_nwindow *w, tl_nwbuffer *out, void *dirty)
{
    (void)dirty;
    if (!w || !out) return -22;
    if (w->reader) {
        int bpp = nw_bpp(w->format);
        if (!bpp) return -22;
        if (!w->bits) w->bits = calloc((size_t)w->width * w->height, (size_t)bpp);
        if (!w->bits) return -12;
        out->width = w->width; out->height = w->height; out->stride = w->width; out->format = w->format; out->bits = w->bits;
        return 0;
    }
    if (!w->texture) return -22;
    if (!w->bits) w->bits = calloc((size_t)w->width * w->height, 4);
    if (!w->bits) return -12;
    out->width = w->width; out->height = w->height; out->stride = w->width; out->format = 1; out->bits = w->bits;
    return 0;
}
static int b_ANativeWindow_unlockAndPost(tl_nwindow *w)
{
    if (!w || !w->bits) return -22;
    if (w->reader) {
        struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
        tl_ndkmedia_offer_packed(w->reader, w->bits, w->width, w->height, w->format,
                                 (int64_t)ts.tv_sec * 1000000000ll + ts.tv_nsec);
        return 0;
    }
    if (!w->texture) return -22;
    tl_nwindow_post(w, w->bits, w->width, w->height, false);
    return 0;
}
static int b_ANativeWindow_getWidth(tl_nwindow *w) { return w ? w->width : 0; }
static int b_ANativeWindow_getHeight(tl_nwindow *w) { return w ? w->height : 0; }
static int b_ANativeWindow_getFormat(tl_nwindow *w) { return w ? w->format : 0; }
static int b_ANativeWindow_setBuffersGeometry(tl_nwindow *w, int width, int height, int format)
{
    if (w && w != &g_window && width > 0 && height > 0 && (width != w->width || height != w->height)) { w->width = width; w->height = height; free(w->bits); w->bits = NULL; }
    if (w && w->reader && format > 0 && format != w->format) { w->format = format; free(w->bits); w->bits = NULL; }
    return 0;
}
static void *b_ANativeWindow_toSurface(void *env, void *w) { (void)env; (void)w; return NULL; }

/* ---------------------------------------------------------------- sensors */

static void *b_ASensorManager_getInstance(void) { static int m; return &m; }
static void *b_ASensorManager_getDefaultSensor(void *m, int type) { (void)m; (void)type; return NULL; }
static int b_ASensorManager_getSensorList(void *m, const void ***list) { (void)m; if (list) *list = NULL; return 0; }
static void *b_ASensorManager_createEventQueue(void *m, void *looper, int ident, void *cb, void *data)
{
    (void)m; (void)looper; (void)ident; (void)cb; (void)data;
    static int q; return &q;
}
static int b_ASensorManager_destroyEventQueue(void *m, void *q) { (void)m; (void)q; return 0; }
static int b_ASensorEventQueue_enableSensor(void *q, void *s) { (void)q; (void)s; return -1; }
static int b_ASensorEventQueue_disableSensor(void *q, void *s) { (void)q; (void)s; return -1; }
static int b_ASensorEventQueue_setEventRate(void *q, void *s, int us) { (void)q; (void)s; (void)us; return -1; }
static int b_ASensorEventQueue_hasEvents(void *q) { (void)q; return 0; }
static long b_ASensorEventQueue_getEvents(void *q, void *ev, size_t n) { (void)q; (void)ev; (void)n; return 0; }
static const char *b_ASensor_getName(void *s) { (void)s; return ""; }
static const char *b_ASensor_getVendor(void *s) { (void)s; return ""; }
static int b_ASensor_getType(void *s) { (void)s; return 0; }
static float b_ASensor_getResolution(void *s) { (void)s; return 0.f; }
static int b_ASensor_getMinDelay(void *s) { (void)s; return 0; }

/* ------------------------------------------------------------ media (AMediaCodec over VideoToolbox/AudioToolbox) */

#define MEDIA_ERR (-10000)
static void *b_media_null(void) { tl_note_once("libmediandk: media decoding is not provided (returning NULL)"); return NULL; }
static int b_media_err(void) { return MEDIA_ERR; }
static int b_media_zero(void) { return 0; }
static void b_media_noop(void) {}

#include <Accelerate/Accelerate.h>
#include <AudioToolbox/AudioToolbox.h>
#include <CoreMedia/CoreMedia.h>
#include <CoreVideo/CoreVideo.h>
#include <VideoToolbox/VideoToolbox.h>

/* AMediaFormat: a small key/value store (ints, doubles, strings, buffers) */
typedef struct mfmt_entry { char *key; int64_t i; double f; char *s; uint8_t *buf; size_t buf_len; int kind; struct mfmt_entry *next; } mfmt_entry;
typedef struct { mfmt_entry *head; } mfmt;
static mfmt_entry *mfmt_find(mfmt *m, const char *key, bool make)
{
    for (mfmt_entry *e = m->head; e; e = e->next) if (!strcmp(e->key, key)) return e;
    if (!make) return NULL;
    mfmt_entry *e = calloc(1, sizeof(*e)); e->key = strdup(key); e->next = m->head; m->head = e; return e;
}
static void *b_AMediaFormat_new(void) { return calloc(1, sizeof(mfmt)); }
static int b_AMediaFormat_delete(mfmt *m)
{
    if (!m) return MEDIA_ERR;
    for (mfmt_entry *e = m->head; e;) { mfmt_entry *n = e->next; free(e->key); free(e->s); free(e->buf); free(e); e = n; }
    free(m); return 0;
}
static void b_AMediaFormat_setInt32(mfmt *m, const char *k, int32_t v) { if (m) { mfmt_entry *e = mfmt_find(m, k, true); e->kind = 1; e->i = v; } }
static void b_AMediaFormat_setInt64(mfmt *m, const char *k, int64_t v) { if (m) { mfmt_entry *e = mfmt_find(m, k, true); e->kind = 1; e->i = v; } }
static void b_AMediaFormat_setFloat(mfmt *m, const char *k, float v) { if (m) { mfmt_entry *e = mfmt_find(m, k, true); e->kind = 2; e->f = v; } }
static void b_AMediaFormat_setDouble(mfmt *m, const char *k, double v) { if (m) { mfmt_entry *e = mfmt_find(m, k, true); e->kind = 2; e->f = v; } }
static void b_AMediaFormat_setString(mfmt *m, const char *k, const char *v) { if (m) { mfmt_entry *e = mfmt_find(m, k, true); e->kind = 3; free(e->s); e->s = v ? strdup(v) : NULL; } }
static void b_AMediaFormat_setBuffer(mfmt *m, const char *k, const void *data, size_t size)
{
    if (!m) return;
    mfmt_entry *e = mfmt_find(m, k, true); e->kind = 4; free(e->buf);
    e->buf = malloc(size ? size : 1); if (data) memcpy(e->buf, data, size); e->buf_len = size;
}
static bool b_AMediaFormat_getInt32(mfmt *m, const char *k, int32_t *out) { mfmt_entry *e = m ? mfmt_find(m, k, false) : NULL; if (!e || e->kind != 1) return false; *out = (int32_t)e->i; return true; }
static bool b_AMediaFormat_getInt64(mfmt *m, const char *k, int64_t *out) { mfmt_entry *e = m ? mfmt_find(m, k, false) : NULL; if (!e || e->kind != 1) return false; *out = e->i; return true; }
static bool b_AMediaFormat_getFloat(mfmt *m, const char *k, float *out) { mfmt_entry *e = m ? mfmt_find(m, k, false) : NULL; if (!e || e->kind != 2) return false; *out = (float)e->f; return true; }
static bool b_AMediaFormat_getString(mfmt *m, const char *k, const char **out) { mfmt_entry *e = m ? mfmt_find(m, k, false) : NULL; if (!e || e->kind != 3) return false; *out = e->s; return true; }
static bool b_AMediaFormat_getBuffer(mfmt *m, const char *k, void **data, size_t *size) { mfmt_entry *e = m ? mfmt_find(m, k, false) : NULL; if (!e || e->kind != 4) return false; *data = e->buf; *size = e->buf_len; return true; }
static const char *b_AMediaFormat_toString(mfmt *m)
{
    char buf[1024]; int n = snprintf(buf, sizeof(buf), "{");
    for (mfmt_entry *e = m ? m->head : NULL; e && n < (int)sizeof(buf) - 64; e = e->next)
        n += snprintf(buf + n, sizeof(buf) - n, "%s=%s, ", e->key, e->kind == 3 && e->s ? e->s : "...");
    snprintf(buf + n, sizeof(buf) - n, "}");
    return strdup(buf);
}

/* AMediaCodec: H.264/HEVC through VideoToolbox, AAC/MP3/AC3/EAC3 through AudioToolbox.
   Decoded video renders to the configured ANativeWindow (letterboxed); without a window
   frames come out as I420 byte buffers. */
enum { MK_AVC = 1, MK_HEVC, MK_AAC, MK_MP3, MK_AC3, MK_EAC3 };
typedef struct mframe { CVPixelBufferRef pb; uint8_t *pcm; int pcm_len; int64_t pts; int flags; struct mframe *next; } mframe;
typedef struct {
    int kind; bool started, fmt_sent, eos_in, eos_out;
    pthread_mutex_t lock; pthread_cond_t cv;
    void *window;
    int width, height, rate, channels;
    /* video */
    struct { uint8_t *d; size_t n; } vps, sps, pps; bool params_changed;
    CMVideoFormatDescriptionRef fmt; VTDecompressionSessionRef vt;
    mframe *sorted; int nsorted;
    /* audio */
    AudioConverterRef conv; AudioStreamBasicDescription ain, aout;
    const uint8_t *packet; UInt32 packet_len; AudioStreamPacketDescription desc;
    /* buffers */
    uint8_t *inbuf[4]; bool inused[4]; size_t incap;
    mframe *outq[8]; int outn;
    long failed;
} mcodec;

static int mkind_of(const char *mime)
{
    if (!mime) return 0;
    if (!strcasecmp(mime, "video/avc")) return MK_AVC;
    if (!strcasecmp(mime, "video/hevc")) return MK_HEVC;
    if (!strcasecmp(mime, "audio/mp4a-latm")) return MK_AAC;
    if (!strcasecmp(mime, "audio/mpeg")) return MK_MP3;
    if (!strcasecmp(mime, "audio/ac3")) return MK_AC3;
    if (!strcasecmp(mime, "audio/eac3")) return MK_EAC3;
    return 0;
}
static void *b_AMediaCodec_createDecoderByType(const char *mime)
{
    int k = mkind_of(mime);
    if (!k) { tl_note_once("AMediaCodec: no decoder for this mime"); return NULL; }
    mcodec *c = calloc(1, sizeof(*c));
    c->kind = k; c->rate = 44100; c->channels = 2;
    pthread_mutex_init(&c->lock, NULL); pthread_cond_init(&c->cv, NULL);
    c->incap = (k == MK_AVC || k == MK_HEVC) ? (1 << 20) : (1 << 16);
    for (int i = 0; i < 4; i++) c->inbuf[i] = malloc(c->incap);
    tl_log_line("amediacodec: decoder for %s", mime);
    return c;
}
static void *b_AMediaCodec_createEncoderByType(const char *mime)
{
    (void)mime;
    tl_note_once("AMediaCodec: no encoder here");
    return NULL;
}
static void *b_AMediaCodec_createCodecByName(const char *name)
{
    if (!name) return NULL;
    if (strcasestr(name, "avc") || strcasestr(name, "h264")) return b_AMediaCodec_createDecoderByType("video/avc");
    if (strcasestr(name, "hevc") || strcasestr(name, "h265")) return b_AMediaCodec_createDecoderByType("video/hevc");
    if (strcasestr(name, "aac")) return b_AMediaCodec_createDecoderByType("audio/mp4a-latm");
    if (strcasestr(name, "mp3") || strcasestr(name, "mpeg")) return b_AMediaCodec_createDecoderByType("audio/mpeg");
    if (strcasestr(name, "ac3")) return b_AMediaCodec_createDecoderByType("audio/ac3");
    return NULL;
}
static void mblob_set(void *blobv, const uint8_t *d, size_t n, bool *changed)
{
    struct { uint8_t *d; size_t n; } *b = blobv;
    if (b->n == n && b->d && !memcmp(b->d, d, n)) return;
    free(b->d); b->d = malloc(n); memcpy(b->d, d, n); b->n = n; *changed = true;
}
static bool msession_make(mcodec *c)
{
    if (c->fmt) { CFRelease(c->fmt); c->fmt = NULL; }
    OSStatus st;
    if (c->kind == MK_AVC) {
        if (!c->sps.n || !c->pps.n) return false;
        const uint8_t *ps[2] = { c->sps.d, c->pps.d }; size_t sz[2] = { c->sps.n, c->pps.n };
        st = CMVideoFormatDescriptionCreateFromH264ParameterSets(NULL, 2, ps, sz, 4, &c->fmt);
    } else {
        if (!c->vps.n || !c->sps.n || !c->pps.n) return false;
        const uint8_t *ps[3] = { c->vps.d, c->sps.d, c->pps.d }; size_t sz[3] = { c->vps.n, c->sps.n, c->pps.n };
        st = CMVideoFormatDescriptionCreateFromHEVCParameterSets(NULL, 3, ps, sz, 4, NULL, &c->fmt);
    }
    if (st != noErr) { c->fmt = NULL; return false; }
    CGSize dims = CMVideoFormatDescriptionGetPresentationDimensions(c->fmt, true, false);
    c->width = (int)dims.width; c->height = (int)dims.height;
    if (c->vt && VTDecompressionSessionCanAcceptFormatDescription(c->vt, c->fmt)) return true;
    if (c->vt) { VTDecompressionSessionInvalidate(c->vt); CFRelease(c->vt); c->vt = NULL; }
    int pf = kCVPixelFormatType_32BGRA;
    CFNumberRef num = CFNumberCreate(NULL, kCFNumberIntType, &pf);
    const void *k[] = { kCVPixelBufferPixelFormatTypeKey }, *v[] = { num };
    CFDictionaryRef dest = CFDictionaryCreate(NULL, k, v, 1, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    extern void mamc_vt_out(void *, void *, OSStatus, VTDecodeInfoFlags, CVImageBufferRef, CMTime, CMTime);
    VTDecompressionOutputCallbackRecord cb = { mamc_vt_out, c };
    st = VTDecompressionSessionCreate(NULL, c->fmt, NULL, dest, &cb, &c->vt);
    CFRelease(dest); CFRelease(num);
    if (st != noErr) { c->vt = NULL; return false; }
    tl_log_line("amediacodec: %s decoder for %dx%d", c->kind == MK_AVC ? "H.264" : "HEVC", c->width, c->height);
    return true;
}
static void mout_push(mcodec *c, mframe *f)
{
    pthread_mutex_lock(&c->lock);
    if (c->outn < 8) c->outq[c->outn++] = f;
    else { if (f->pb) CFRelease(f->pb); free(f->pcm); free(f); }
    pthread_cond_broadcast(&c->cv);
    pthread_mutex_unlock(&c->lock);
}
void mamc_vt_out(void *ref, void *src, OSStatus st, VTDecodeInfoFlags fl, CVImageBufferRef img, CMTime pts, CMTime dur)
{
    (void)src; (void)fl; (void)dur;
    mcodec *c = ref;
    if (st != noErr || !img) { c->failed++; if (c->failed < 4) tl_log_line("amediacodec: frame not decoded (%d)", (int)st); return; }
    mframe *f = calloc(1, sizeof(*f));
    f->pb = CVPixelBufferRetain(img);
    f->pts = CMTIME_IS_VALID(pts) ? CMTimeConvertScale(pts, 1000000, kCMTimeRoundingMethod_Default).value : 0;
    pthread_mutex_lock(&c->lock);
    mframe **p = &c->sorted;
    while (*p && (*p)->pts <= f->pts) p = &(*p)->next;
    f->next = *p; *p = f; c->nsorted++;
    while (c->nsorted > 2) {
        mframe *o = c->sorted; c->sorted = o->next; c->nsorted--;
        if (c->outn < 8) c->outq[c->outn++] = o; else { CFRelease(o->pb); free(o); }
    }
    pthread_cond_broadcast(&c->cv);
    pthread_mutex_unlock(&c->lock);
}
static void mvideo_drain(mcodec *c)
{
    if (c->vt) { VTDecompressionSessionFinishDelayedFrames(c->vt); VTDecompressionSessionWaitForAsynchronousFrames(c->vt); }
    pthread_mutex_lock(&c->lock);
    while (c->sorted) { mframe *o = c->sorted; c->sorted = o->next; c->nsorted--; if (c->outn < 8) c->outq[c->outn++] = o; else { CFRelease(o->pb); free(o); } }
    pthread_cond_broadcast(&c->cv);
    pthread_mutex_unlock(&c->lock);
}
typedef struct { mcodec *c; uint8_t *out; size_t len, cap; } mnal_walk;
static void mtake_nal(void *arg, const uint8_t *nal, size_t n)
{
    mnal_walk *w = arg; mcodec *c = w->c;
    if (!n) return;
    int t = c->kind == MK_AVC ? (nal[0] & 0x1f) : ((nal[0] >> 1) & 0x3f);
    if (c->kind == MK_AVC) {
        if (t == 7) { mblob_set(&c->sps, nal, n, &c->params_changed); return; }
        if (t == 8) { mblob_set(&c->pps, nal, n, &c->params_changed); return; }
        if (t == 9) return;
    } else {
        if (t == 32) { mblob_set(&c->vps, nal, n, &c->params_changed); return; }
        if (t == 33) { mblob_set(&c->sps, nal, n, &c->params_changed); return; }
        if (t == 34) { mblob_set(&c->pps, nal, n, &c->params_changed); return; }
        if (t == 35) return;
    }
    if (w->len + n + 4 > w->cap) { w->cap = (w->len + n + 4) * 2; w->out = realloc(w->out, w->cap); }
    w->out[w->len++] = (uint8_t)(n >> 24); w->out[w->len++] = (uint8_t)(n >> 16); w->out[w->len++] = (uint8_t)(n >> 8); w->out[w->len++] = (uint8_t)n;
    memcpy(w->out + w->len, nal, n); w->len += n;
}
static bool meach_config(mcodec *c, const uint8_t *d, size_t n, mnal_walk *w)
{
    if (n < 7 || d[0] != 1) return false;
    if (c->kind == MK_AVC) {
        if ((d[4] & 0xfc) != 0xfc) return false;
        size_t i = 5; int nsps = d[i++] & 0x1f;
        for (int k = 0; k < nsps; k++) { if (i + 2 > n) return true; size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2; if (i + len > n) return true; mtake_nal(w, d + i, len); i += len; }
        if (i >= n) return true;
        int npps = d[i++];
        for (int k = 0; k < npps; k++) { if (i + 2 > n) return true; size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2; if (i + len > n) return true; mtake_nal(w, d + i, len); i += len; }
        return true;
    }
    if (n < 23) return false;
    size_t i = 22; int narrays = d[i++];
    for (int k = 0; k < narrays; k++) {
        if (i + 3 > n) return true;
        i++; int count = (int)d[i] << 8 | d[i + 1]; i += 2;
        for (int j = 0; j < count; j++) { if (i + 2 > n) return true; size_t len = (size_t)d[i] << 8 | d[i + 1]; i += 2; if (i + len > n) return true; mtake_nal(w, d + i, len); i += len; }
    }
    return true;
}
static void meach_nal(mcodec *c, const uint8_t *d, size_t n, mnal_walk *w)
{
    if (meach_config(c, d, n, w)) return;
    bool annexb = n >= 3 && d[0] == 0 && d[1] == 0 && (d[2] == 1 || (n >= 4 && d[2] == 0 && d[3] == 1));
    if (!annexb) {
        size_t i = 0;
        while (i + 4 <= n) {
            uint32_t len = (uint32_t)d[i] << 24 | (uint32_t)d[i + 1] << 16 | (uint32_t)d[i + 2] << 8 | d[i + 3];
            i += 4;
            if (!len || len > n - i) break;
            mtake_nal(w, d + i, len); i += len;
        }
        return;
    }
    size_t i = 0, start = (size_t)-1;
    while (i + 3 <= n) {
        if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
            if (start != (size_t)-1) { size_t end = i; while (end > start && d[end - 1] == 0) end--; if (end > start) mtake_nal(w, d + start, end - start); }
            i += 3; start = i;
        } else i++;
    }
    if (start != (size_t)-1 && start < n) mtake_nal(w, d + start, n - start);
}
static void mvideo_decode(mcodec *c, const uint8_t *d, size_t n, int64_t pts)
{
    mnal_walk w = { c, NULL, 0, 0 };
    meach_nal(c, d, n, &w);
    if (c->params_changed) { c->params_changed = false; if (c->vt) mvideo_drain(c); msession_make(c); }
    if (w.len && c->vt) {
        CMBlockBufferRef bb = NULL; CMSampleBufferRef sb = NULL;
        OSStatus st = CMBlockBufferCreateWithMemoryBlock(NULL, NULL, w.len, NULL, NULL, 0, w.len, kCMBlockBufferAssureMemoryNowFlag, &bb);
        if (st == noErr) st = CMBlockBufferReplaceDataBytes(w.out, bb, 0, w.len);
        CMSampleTimingInfo tm = { kCMTimeInvalid, CMTimeMake(pts, 1000000), kCMTimeInvalid };
        size_t ss = w.len;
        if (st == noErr) st = CMSampleBufferCreateReady(NULL, bb, c->fmt, 1, 1, &tm, 1, &ss, &sb);
        if (st == noErr) {
            VTDecodeInfoFlags info = 0;
            st = VTDecompressionSessionDecodeFrame(c->vt, sb, 0, NULL, &info);
            if (st != noErr) { c->failed++; if (c->failed < 4) tl_log_line("amediacodec: decode refused (%d)", (int)st); }
        }
        if (sb) CFRelease(sb);
        if (bb) CFRelease(bb);
    } else if (w.len) {
        c->failed++;
        if (c->failed < 4) tl_log_line("amediacodec: frame dropped, no decoder session");
    }
    free(w.out);
}
static size_t mesds_from_asc(const uint8_t *asc, size_t n, uint8_t *out)
{
    size_t i = 0;
    out[i++] = 0x03; out[i++] = (uint8_t)(23 + n); out[i++] = 0; out[i++] = 0; out[i++] = 0;
    out[i++] = 0x04; out[i++] = (uint8_t)(15 + n); out[i++] = 0x40; out[i++] = 0x15;
    out[i++] = 0; out[i++] = 0; out[i++] = 0;
    for (int k = 0; k < 8; k++) out[i++] = 0;
    out[i++] = 0x05; out[i++] = (uint8_t)n; memcpy(out + i, asc, n); i += n;
    out[i++] = 0x06; out[i++] = 1; out[i++] = 2;
    return i;
}
static bool maudio_open(mcodec *c, const uint8_t *asc, size_t asc_n)
{
    memset(&c->ain, 0, sizeof(c->ain));
    uint8_t esds[64]; size_t esds_n = 0;
    if (c->kind == MK_AAC) {
        if (asc && asc_n) {
            esds_n = mesds_from_asc(asc, asc_n, esds);
            UInt32 sz = sizeof(c->ain);
            if (AudioFormatGetProperty(kAudioFormatProperty_ASBDFromESDS, (UInt32)esds_n, esds, &sz, &c->ain) != noErr) memset(&c->ain, 0, sizeof(c->ain));
        }
        if (!c->ain.mFormatID) { c->ain.mFormatID = kAudioFormatMPEG4AAC; c->ain.mSampleRate = c->rate; c->ain.mChannelsPerFrame = (UInt32)c->channels; c->ain.mFramesPerPacket = 1024; }
    } else if (c->kind == MK_AC3 || c->kind == MK_EAC3) {
        c->ain.mFormatID = c->kind == MK_AC3 ? kAudioFormatAC3 : kAudioFormatEnhancedAC3;
        c->ain.mSampleRate = c->rate > 0 ? c->rate : 48000; c->ain.mChannelsPerFrame = (UInt32)c->channels; c->ain.mFramesPerPacket = 1536;
    } else {
        c->ain.mFormatID = kAudioFormatMPEGLayer3; c->ain.mSampleRate = c->rate; c->ain.mChannelsPerFrame = (UInt32)c->channels; c->ain.mFramesPerPacket = 1152;
    }
    c->rate = (int)c->ain.mSampleRate; c->channels = (int)c->ain.mChannelsPerFrame;
    c->aout = (AudioStreamBasicDescription){ .mSampleRate = c->ain.mSampleRate, .mFormatID = kAudioFormatLinearPCM,
        .mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked, .mBytesPerPacket = 2 * c->ain.mChannelsPerFrame,
        .mFramesPerPacket = 1, .mBytesPerFrame = 2 * c->ain.mChannelsPerFrame, .mChannelsPerFrame = c->ain.mChannelsPerFrame, .mBitsPerChannel = 16 };
    if (c->conv) { AudioConverterDispose(c->conv); c->conv = NULL; }
    OSStatus st = AudioConverterNew(&c->ain, &c->aout, &c->conv);
    if (st != noErr) { c->conv = NULL; return false; }
    if (esds_n) AudioConverterSetProperty(c->conv, kAudioConverterDecompressionMagicCookie, (UInt32)esds_n, esds);
    return true;
}
static OSStatus maudio_feed(AudioConverterRef conv, UInt32 *npk, AudioBufferList *bl, AudioStreamPacketDescription **desc, void *arg)
{
    (void)conv;
    mcodec *c = arg;
    if (!c->packet) { *npk = 0; return 1; }
    bl->mNumberBuffers = 1;
    bl->mBuffers[0].mData = (void *)c->packet; bl->mBuffers[0].mDataByteSize = c->packet_len; bl->mBuffers[0].mNumberChannels = c->ain.mChannelsPerFrame;
    c->desc = (AudioStreamPacketDescription){ 0, 0, c->packet_len };
    if (desc) *desc = &c->desc;
    *npk = 1; c->packet = NULL;
    return noErr;
}
static void maudio_decode(mcodec *c, const uint8_t *d, size_t n, int64_t pts)
{
    if (!c->conv && !maudio_open(c, NULL, 0)) return;
    if (!n) return;
    c->packet = d; c->packet_len = (UInt32)n;
    UInt32 frames = 4096, bytes = frames * c->aout.mBytesPerFrame;
    uint8_t *buf = malloc(bytes);
    AudioBufferList bl = { 1, { { c->aout.mChannelsPerFrame, bytes, buf } } };
    OSStatus st = AudioConverterFillComplexBuffer(c->conv, maudio_feed, c, &frames, &bl, NULL);
    c->packet = NULL;
    if ((st != noErr && st != 1) || !frames) { free(buf); return; }
    mframe *f = calloc(1, sizeof(*f));
    f->pcm = buf; f->pcm_len = (int)(frames * c->aout.mBytesPerFrame); f->pts = pts;
    mout_push(c, f);
}
static int b_AMediaCodec_configure(mcodec *c, mfmt *fmt, void *window, void *crypto, uint32_t flags)
{
    (void)crypto;
    if (!c) return MEDIA_ERR;
    if (flags & 1) return MEDIA_ERR;   /* CONFIGURE_FLAG_ENCODE: no encoders */
    c->window = window;
    int32_t v;
    if (fmt) {
        if (b_AMediaFormat_getInt32(fmt, "width", &v)) c->width = v;
        if (b_AMediaFormat_getInt32(fmt, "height", &v)) c->height = v;
        if (b_AMediaFormat_getInt32(fmt, "sample-rate", &v)) c->rate = v;
        if (b_AMediaFormat_getInt32(fmt, "channel-count", &v)) c->channels = v;
    }
    if (c->kind == MK_AVC || c->kind == MK_HEVC) {
        bool haveCsd = false;
        for (int i = 0; i < 3; i++) {
            char key[8]; snprintf(key, sizeof(key), "csd-%d", i);
            void *data; size_t size;
            if (fmt && b_AMediaFormat_getBuffer(fmt, key, &data, &size)) {
                haveCsd = true;
                mnal_walk w = { c, NULL, 0, 0 };
                meach_nal(c, data, size, &w);
                free(w.out);
            }
        }
        if (c->params_changed) { c->params_changed = false; msession_make(c); }
        if (haveCsd && !c->vt) { tl_log_line("amediacodec: configure refused: parameter sets did not form a decoder"); return MEDIA_ERR; }
    } else {
        void *data = NULL; size_t size = 0;
        if (fmt) b_AMediaFormat_getBuffer(fmt, "csd-0", &data, &size);
        if (!maudio_open(c, data, size)) return MEDIA_ERR;
    }
    return 0;
}
static int b_AMediaCodec_start(mcodec *c) { if (!c) return MEDIA_ERR; c->started = true; return 0; }
static int b_AMediaCodec_stop(mcodec *c) { if (!c) return MEDIA_ERR; c->started = false; return 0; }
static int b_AMediaCodec_flush(mcodec *c)
{
    if (!c) return MEDIA_ERR;
    pthread_mutex_lock(&c->lock);
    for (int i = 0; i < c->outn; i++) { if (c->outq[i]->pb) CFRelease(c->outq[i]->pb); free(c->outq[i]->pcm); free(c->outq[i]); }
    c->outn = 0;
    while (c->sorted) { mframe *o = c->sorted; c->sorted = o->next; CFRelease(o->pb); free(o); }
    c->nsorted = 0;
    for (int i = 0; i < 4; i++) c->inused[i] = false;
    c->eos_in = false; c->eos_out = false;
    pthread_mutex_unlock(&c->lock);
    return 0;
}
static int b_AMediaCodec_delete(mcodec *c)
{
    if (!c) return MEDIA_ERR;
    b_AMediaCodec_flush(c);
    if (c->vt) { VTDecompressionSessionInvalidate(c->vt); CFRelease(c->vt); }
    if (c->fmt) CFRelease(c->fmt);
    if (c->conv) AudioConverterDispose(c->conv);
    free(c->vps.d); free(c->sps.d); free(c->pps.d);
    for (int i = 0; i < 4; i++) free(c->inbuf[i]);
    free(c);
    return 0;
}
static int64_t b_AMediaCodec_dequeueInputBuffer(mcodec *c, int64_t timeoutUs)
{
    if (!c || !c->started) return MEDIA_ERR;
    struct timespec deadline; clock_gettime(CLOCK_REALTIME, &deadline);
    deadline.tv_sec += timeoutUs / 1000000; deadline.tv_nsec += (timeoutUs % 1000000) * 1000;
    if (deadline.tv_nsec >= 1000000000) { deadline.tv_sec++; deadline.tv_nsec -= 1000000000; }
    pthread_mutex_lock(&c->lock);
    for (;;) {
        for (int i = 0; i < 4; i++) if (!c->inused[i]) { c->inused[i] = true; pthread_mutex_unlock(&c->lock); return i; }
        if (timeoutUs <= 0 || pthread_cond_timedwait(&c->cv, &c->lock, &deadline)) { pthread_mutex_unlock(&c->lock); return -1; }
    }
}
static uint8_t *b_AMediaCodec_getInputBuffer(mcodec *c, size_t idx, size_t *outSize)
{
    if (!c || idx >= 4) return NULL;
    if (outSize) *outSize = c->incap;
    return c->inbuf[idx];
}
static int b_AMediaCodec_queueInputBuffer(mcodec *c, size_t idx, size_t offset, size_t size, uint64_t ptsUs, uint32_t flags)
{
    if (!c || idx >= 4) return MEDIA_ERR;
    const uint8_t *d = c->inbuf[idx] + offset;
    if (offset + size > c->incap) size = c->incap - offset;
    if (flags & 2) {   /* CODEC_CONFIG */
        if (c->kind == MK_AVC || c->kind == MK_HEVC) { mnal_walk w = { c, NULL, 0, 0 }; meach_nal(c, d, size, &w); free(w.out); if (c->params_changed) { c->params_changed = false; msession_make(c); } }
        else maudio_open(c, d, size);
    } else if (size) {
        if (c->kind == MK_AVC || c->kind == MK_HEVC) mvideo_decode(c, d, size, (int64_t)ptsUs);
        else maudio_decode(c, d, size, (int64_t)ptsUs);
    }
    pthread_mutex_lock(&c->lock);
    c->inused[idx] = false;
    pthread_cond_broadcast(&c->cv);
    pthread_mutex_unlock(&c->lock);
    if (flags & 4) {   /* END_OF_STREAM */
        if (c->kind == MK_AVC || c->kind == MK_HEVC) mvideo_drain(c);
        mframe *f = calloc(1, sizeof(*f)); f->flags = 4; f->pts = (int64_t)ptsUs;
        mout_push(c, f);
        c->eos_in = true;
    }
    return 0;
}
typedef struct { int32_t offset; int32_t size; int64_t presentationTimeUs; uint32_t flags; } mbufinfo;
static int64_t b_AMediaCodec_dequeueOutputBuffer(mcodec *c, mbufinfo *info, int64_t timeoutUs)
{
    if (!c || !c->started) return MEDIA_ERR;
    struct timespec deadline; clock_gettime(CLOCK_REALTIME, &deadline);
    deadline.tv_sec += timeoutUs / 1000000; deadline.tv_nsec += (timeoutUs % 1000000) * 1000;
    if (deadline.tv_nsec >= 1000000000) { deadline.tv_sec++; deadline.tv_nsec -= 1000000000; }
    pthread_mutex_lock(&c->lock);
    for (;;) {
        if (c->outn > 0) {
            mframe *f = c->outq[0];
            if (info) {
                info->offset = 0;
                info->size = f->pcm ? f->pcm_len : (f->pb ? (int32_t)(CVPixelBufferGetWidth(f->pb) * CVPixelBufferGetHeight(f->pb) * 3 / 2) : 0);
                info->presentationTimeUs = f->pts;
                info->flags = (uint32_t)f->flags;
            }
            pthread_mutex_unlock(&c->lock);
            return 0;   /* head of the queue is index 0; release pops it */
        }
        if (!c->fmt_sent) { c->fmt_sent = true; pthread_mutex_unlock(&c->lock); return -2; }   /* OUTPUT_FORMAT_CHANGED */
        if (timeoutUs <= 0 || pthread_cond_timedwait(&c->cv, &c->lock, &deadline)) { pthread_mutex_unlock(&c->lock); return -1; }
    }
}
static uint8_t *b_AMediaCodec_getOutputBuffer(mcodec *c, size_t idx, size_t *outSize)
{
    if (!c || idx != 0) return NULL;
    pthread_mutex_lock(&c->lock);
    mframe *f = c->outn > 0 ? c->outq[0] : NULL;
    pthread_mutex_unlock(&c->lock);
    if (!f) return NULL;
    if (f->pcm) { if (outSize) *outSize = (size_t)f->pcm_len; return f->pcm; }
    if (!f->pb) return NULL;
    /* byte-buffer mode: I420 (BT.601 limited) */
    size_t w = CVPixelBufferGetWidth(f->pb), h = CVPixelBufferGetHeight(f->pb);
    static __thread uint8_t *buf; static __thread size_t cap;
    size_t need = w * h * 3 / 2;
    if (need > cap) { free(buf); buf = malloc(need); cap = buf ? need : 0; }
    if (!buf) return NULL;
    CVPixelBufferLockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    const uint8_t *src = CVPixelBufferGetBaseAddress(f->pb);
    size_t stride = CVPixelBufferGetBytesPerRow(f->pb);
    uint8_t *yp = buf, *up = buf + w * h, *vp = up + w * h / 4;
    for (size_t y = 0; y < h; y++) {
        const uint8_t *row = src + y * stride;
        for (size_t x = 0; x < w; x++) {
            int b = row[x * 4], g = row[x * 4 + 1], r = row[x * 4 + 2];
            yp[y * w + x] = (uint8_t)(16 + ((66 * r + 129 * g + 25 * b + 128) >> 8));
            if ((x & 1) == 0 && (y & 1) == 0) {
                size_t ci = (y / 2) * (w / 2) + x / 2;
                up[ci] = (uint8_t)(128 + ((-38 * r - 74 * g + 112 * b + 128) >> 8));
                vp[ci] = (uint8_t)(128 + ((112 * r - 94 * g - 18 * b + 128) >> 8));
            }
        }
    }
    CVPixelBufferUnlockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    if (outSize) *outSize = need;
    return buf;
}
__attribute__((weak)) void tl_javaapp_app_pixels(const void *px, int w, int h);
static void mrender(mcodec *c, mframe *f)
{
    if (!f->pb || !c->window) return;
    /* a codec rendering into an AImageReader's window feeds the reader (1.0.41) */
    if (tl_nwindow_reader(c->window)) {
        tl_ndkmedia_offer_pixelbuffer(tl_nwindow_reader(c->window), f->pb, f->pts * 1000);
        return;
    }
    size_t sw = CVPixelBufferGetWidth(f->pb), sh = CVPixelBufferGetHeight(f->pb);
    int dw = tl_nwindow_width(c->window), dh = tl_nwindow_height(c->window);
    if (dw <= 0 || dh <= 0) { dw = (int)sw; dh = (int)sh; }
    static __thread uint8_t *rgba; static __thread size_t rcap;
    size_t need = (size_t)dw * dh * 4;
    if (need > rcap) { free(rgba); rgba = malloc(need); rcap = rgba ? need : 0; }
    if (!rgba) return;
    memset(rgba, 0, need);
    float sc = fminf((float)dw / sw, (float)dh / sh);
    int ow = (int)(sw * sc), oh = (int)(sh * sc), ox = (dw - ow) / 2, oy = (dh - oh) / 2;
    CVPixelBufferLockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    const uint8_t *src = CVPixelBufferGetBaseAddress(f->pb);
    size_t stride = CVPixelBufferGetBytesPerRow(f->pb);
    vImage_Buffer sbuf = { (void *)src, (vImagePixelCount)sh, (vImagePixelCount)sw, stride };
    vImage_Buffer dbuf = { rgba + ((size_t)oy * dw + ox) * 4, (vImagePixelCount)oh, (vImagePixelCount)ow, (size_t)dw * 4 };
    const uint8_t perm[4] = { 2, 1, 0, 3 };
    vImageScale_ARGB8888(&sbuf, &dbuf, NULL, kvImageHighQualityResampling);
    vImagePermuteChannels_ARGB8888(&dbuf, &dbuf, perm, kvImageNoFlags);
    CVPixelBufferUnlockBaseAddress(f->pb, kCVPixelBufferLock_ReadOnly);
    for (size_t i = 3; i < need; i += 4) rgba[i] = 255;
    if (tl_nwindow_texture(c->window)) {
        tl_nwindow_post(c->window, rgba, dw, dh, false);
    } else if (tl_javaapp_app_pixels) {
        /* the compositor takes bottom-up rows */
        static __thread uint8_t *flip; static __thread size_t fcap;
        if (need > fcap) { free(flip); flip = malloc(need); fcap = flip ? need : 0; }
        if (!flip) return;
        for (int y = 0; y < dh; y++) memcpy(flip + (size_t)y * dw * 4, rgba + (size_t)(dh - 1 - y) * dw * 4, (size_t)dw * 4);
        tl_javaapp_app_pixels(flip, dw, dh);
    }
}
static int b_AMediaCodec_releaseOutputBuffer(mcodec *c, size_t idx, bool render)
{
    if (!c || idx != 0) return MEDIA_ERR;
    pthread_mutex_lock(&c->lock);
    mframe *f = c->outn > 0 ? c->outq[0] : NULL;
    if (f) { memmove(&c->outq[0], &c->outq[1], sizeof(mframe *) * (c->outn - 1)); c->outn--; }
    pthread_cond_broadcast(&c->cv);
    pthread_mutex_unlock(&c->lock);
    if (!f) return MEDIA_ERR;
    if (render) mrender(c, f);
    if (f->pb) CFRelease(f->pb);
    free(f->pcm); free(f);
    return 0;
}
static int b_AMediaCodec_releaseOutputBufferAtTime(mcodec *c, size_t idx, int64_t timestampNs)
{
    (void)timestampNs;   /* players pace releases themselves; render now */
    return b_AMediaCodec_releaseOutputBuffer(c, idx, true);
}
static void *b_AMediaCodec_getOutputFormat(mcodec *c)
{
    if (!c) return NULL;
    mfmt *m = b_AMediaFormat_new();
    if (c->kind == MK_AVC || c->kind == MK_HEVC) {
        b_AMediaFormat_setString(m, "mime", c->kind == MK_AVC ? "video/avc" : "video/hevc");
        b_AMediaFormat_setInt32(m, "width", c->width);
        b_AMediaFormat_setInt32(m, "height", c->height);
        b_AMediaFormat_setInt32(m, "crop-left", 0); b_AMediaFormat_setInt32(m, "crop-top", 0);
        b_AMediaFormat_setInt32(m, "crop-right", c->width - 1); b_AMediaFormat_setInt32(m, "crop-bottom", c->height - 1);
        b_AMediaFormat_setInt32(m, "stride", c->width); b_AMediaFormat_setInt32(m, "slice-height", c->height);
        b_AMediaFormat_setInt32(m, "color-format", c->window ? 2130708361 : 21);
    } else {
        b_AMediaFormat_setString(m, "mime", "audio/raw");
        b_AMediaFormat_setInt32(m, "sample-rate", c->rate);
        b_AMediaFormat_setInt32(m, "channel-count", c->channels);
        b_AMediaFormat_setInt32(m, "pcm-encoding", 2);
    }
    return m;
}
static int b_AMediaCodec_getName(mcodec *c, const char **outName)
{
    if (!c || !outName) return MEDIA_ERR;
    *outName = c->kind == MK_AVC ? "c2.husk.avc.decoder" : c->kind == MK_HEVC ? "c2.husk.hevc.decoder" : "c2.husk.audio.decoder";
    return 0;
}
static int b_AMediaCodec_setOutputSurface(mcodec *c, void *window)
{
    if (!c) return MEDIA_ERR;
    c->window = window;
    return 0;
}

/* signalEndOfInputStream: queue an EOS input buffer, waiting for a free slot like dequeueInputBuffer. */
static int b_AMediaCodec_signalEndOfInputStream(mcodec *c)
{
    if (!c) return MEDIA_ERR;
    pthread_mutex_lock(&c->lock);
    int slot = -1;
    for (int i = 0; i < 4; i++) if (!c->inused[i]) { slot = i; c->inused[i] = true; break; }
    pthread_mutex_unlock(&c->lock);
    if (slot < 0) slot = 0;
    return b_AMediaCodec_queueInputBuffer(c, (size_t)slot, 0, 0, 0, 4 /* END_OF_STREAM */);
}

/* createInputSurface: hand back a window over a fresh SurfaceTexture. There is no encoder behind it
 * (createEncoderByType returns NULL), so frames posted here are dropped; the surface exists so
 * recorder setup code that only needs a valid window proceeds instead of failing on a missing symbol. */
static int b_AMediaCodec_createInputSurface(mcodec *c, void **outWindow)
{
    if (!c || !outWindow) return MEDIA_ERR;
    tl_jclass *cls = tl_jni_class("android/graphics/SurfaceTexture");
    jobj *tex = cls ? tl_jni_new_object(cls) : NULL;
    if (tex) {
        jvalue a[1]; a[0].i = 0;
        tl_jni_call(tex, "<init>", "(I)V", a);
        if (tl_jni_pending()) { tl_jni_clear(); tex = NULL; }
    }
    if (!tex) return MEDIA_ERR;
    tl_nwindow *w = calloc(1, sizeof(*w));
    atomic_store(&w->refs, 1); w->format = 1; w->texture = tl_jni_ref(tex);
    w->width = c->width > 0 ? c->width : 1280; w->height = c->height > 0 ? c->height : 720;
    *outWindow = w;
    return 0;
}

/* ---------------------------------------------------------------- ASurfaceTexture (NDK) */

typedef struct { jobj *tex; } tl_ast;
static void *b_ASurfaceTexture_fromSurfaceTexture(void *env, void *texObj)
{
    (void)env;
    if (!texObj) return NULL;
    tl_ast *a = calloc(1, sizeof(*a));
    a->tex = tl_jni_ref((jobj *)texObj);
    return a;
}
static void b_ASurfaceTexture_release(tl_ast *a) { if (!a) return; if (a->tex) tl_jni_unref(a->tex); free(a); }
static void b_ASurfaceTexture_updateTexImage(tl_ast *a) { if (a && a->tex) { tl_jni_call(a->tex, "updateTexImage", "()V", NULL); if (tl_jni_pending()) tl_jni_clear(); } }
static int64_t b_ASurfaceTexture_getTimestamp(tl_ast *a)
{
    if (!a || !a->tex) return 0;
    int64_t ts = tl_jni_call(a->tex, "getTimestamp", "()J", NULL).j;
    if (tl_jni_pending()) { tl_jni_clear(); return 0; }
    return ts;
}
static void b_ASurfaceTexture_attachToGLContext(tl_ast *a, uint32_t texName)
{
    if (!a || !a->tex) return;
    jvalue v[1]; v[0].i = (int32_t)texName;
    tl_jni_call(a->tex, "attachToGLContext", "(I)V", v);
    if (tl_jni_pending()) tl_jni_clear();
}
static void b_ASurfaceTexture_detachFromGLContext(tl_ast *a) { if (a && a->tex) { tl_jni_call(a->tex, "detachFromGLContext", "()V", NULL); if (tl_jni_pending()) tl_jni_clear(); } }

/* ---------------------------------------------------------------- AMediaMuxer (NDK): minimal MP4 writer */

typedef struct { uint8_t *d; size_t n; int64_t pts; uint32_t flags; } mmux_sample;
typedef struct {
    bool is_video;
    int width, height, sample_rate, channels;
    uint8_t *csd; size_t csd_len;         /* csd-0 (AVC SPS/PPS Annex-B or AAC AudioSpecificConfig) */
    mmux_sample *samples; size_t nsamples, cap;
} mmux_track;
typedef struct {
    int fd; bool started;
    mmux_track tracks[4]; int ntracks;
} mmux;

static void *b_AMediaMuxer_new(int fd, int format)
{
    (void)format;   /* 0 = MPEG_4; the only container written here */
    if (fd < 0) return NULL;
    mmux *m = calloc(1, sizeof(*m));
    m->fd = dup(fd);
    return m;
}
static int b_AMediaMuxer_addTrack(mmux *m, mfmt *fmt)
{
    if (!m || !fmt || m->ntracks >= 4) return -1;
    mmux_track *t = &m->tracks[m->ntracks];
    const char *mime = NULL;
    b_AMediaFormat_getString(fmt, "mime", &mime);
    t->is_video = mime && strstr(mime, "video") != NULL;
    int32_t v;
    if (b_AMediaFormat_getInt32(fmt, "width", &v)) t->width = v;
    if (b_AMediaFormat_getInt32(fmt, "height", &v)) t->height = v;
    if (b_AMediaFormat_getInt32(fmt, "sample-rate", &v)) t->sample_rate = v;
    if (b_AMediaFormat_getInt32(fmt, "channel-count", &v)) t->channels = v;
    void *csd; size_t csd_len;
    if (b_AMediaFormat_getBuffer(fmt, "csd-0", &csd, &csd_len)) { t->csd = malloc(csd_len); memcpy(t->csd, csd, csd_len); t->csd_len = csd_len; }
    return m->ntracks++;
}
static int b_AMediaMuxer_start(mmux *m) { if (!m) return MEDIA_ERR; m->started = true; return 0; }
static int b_AMediaMuxer_writeSampleData(mmux *m, size_t trackIdx, const uint8_t *data, mbufinfo *info)
{
    if (!m || !data || !info || trackIdx >= (size_t)m->ntracks) return MEDIA_ERR;
    mmux_track *t = &m->tracks[trackIdx];
    if (t->nsamples == t->cap) { t->cap = t->cap ? t->cap * 2 : 64; t->samples = realloc(t->samples, t->cap * sizeof(*t->samples)); }
    mmux_sample *s = &t->samples[t->nsamples++];
    s->n = (size_t)info->size; s->d = malloc(s->n ? s->n : 1); memcpy(s->d, data + info->offset, s->n);
    s->pts = info->presentationTimeUs; s->flags = info->flags;
    return 0;
}

static void mmux_put32(uint8_t **p, uint32_t v) { (*p)[0] = v >> 24; (*p)[1] = v >> 16; (*p)[2] = v >> 8; (*p)[3] = v; *p += 4; }
static void mmux_put16(uint8_t **p, uint16_t v) { (*p)[0] = v >> 8; (*p)[1] = v; *p += 2; }
static void mmux_puttag(uint8_t **p, const char *tag) { memcpy(*p, tag, 4); *p += 4; }
static void mmux_putbytes(uint8_t **p, const void *d, size_t n) { memcpy(*p, d, n); *p += n; }

/* Annex-B -> length-prefixed, returns new buffer (caller frees); SPS/PPS extraction for avcC. */
static uint8_t *mmux_annexb_to_avcc(const uint8_t *d, size_t n, size_t *out_n)
{
    uint8_t *out = malloc(n + 4 * 64); size_t o = 0, i = 0;
    while (i + 3 < n) {
        size_t sc = 0;
        if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) sc = 3;
        else if (i + 4 < n && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1) sc = 4;
        if (!sc) { i++; continue; }
        size_t start = i + sc, end = start;
        while (end + 3 < n && !(d[end] == 0 && d[end + 1] == 0 && (d[end + 2] == 1 || (end + 4 < n && d[end + 2] == 0 && d[end + 3] == 1)))) end++;
        if (end + 3 >= n) end = n;
        uint32_t len = (uint32_t)(end - start);
        out[o++] = len >> 24; out[o++] = len >> 16; out[o++] = len >> 8; out[o++] = len;
        memcpy(out + o, d + start, len); o += len;
        i = end;
    }
    *out_n = o;
    return out;
}
static bool mmux_find_nal(const uint8_t *d, size_t n, int type, const uint8_t **out, size_t *out_n)
{
    size_t i = 0;
    while (i + 3 < n) {
        size_t sc = 0;
        if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) sc = 3;
        else if (i + 4 < n && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1) sc = 4;
        if (!sc) { i++; continue; }
        size_t start = i + sc, end = start;
        while (end + 3 < n && !(d[end] == 0 && d[end + 1] == 0 && (d[end + 2] == 1 || (end + 4 < n && d[end + 2] == 0 && d[end + 3] == 1)))) end++;
        if (end + 3 >= n) end = n;
        if (start < end && (d[start] & 0x1f) == type) { *out = d + start; *out_n = end - start; return true; }
        i = end;
    }
    return false;
}

static int b_AMediaMuxer_stop(mmux *m)
{
    if (!m || !m->started) return MEDIA_ERR;
    m->started = false;
    /* Convert video samples to length-prefixed form and note keyframes. */
    for (int t = 0; t < m->ntracks; t++) {
        mmux_track *tr = &m->tracks[t];
        if (!tr->is_video) continue;
        for (size_t i = 0; i < tr->nsamples; i++) {
            size_t nn; uint8_t *conv = mmux_annexb_to_avcc(tr->samples[i].d, tr->samples[i].n, &nn);
            if (nn > 0) { free(tr->samples[i].d); tr->samples[i].d = conv; tr->samples[i].n = nn; } else free(conv);
        }
    }
    /* Layout: ftyp, mdat (samples interleaved by pts), moov. */
    uint64_t ftyp_len = 32;
    uint64_t mdat_header = 8;
    uint64_t total_samples = 0;
    for (int t = 0; t < m->ntracks; t++) for (size_t i = 0; i < m->tracks[t].nsamples; i++) total_samples += m->tracks[t].samples[i].n;
    uint64_t mdat_start = ftyp_len + mdat_header;
    /* Per-track sample offsets in interleaved order. */
    uint64_t *offsets[4] = {0};
    for (int t = 0; t < m->ntracks; t++) offsets[t] = calloc(m->tracks[t].nsamples ? m->tracks[t].nsamples : 1, sizeof(uint64_t));
    size_t idx[4] = {0};
    uint64_t pos = mdat_start;
    for (;;) {
        int best = -1; int64_t best_pts = INT64_MAX;
        for (int t = 0; t < m->ntracks; t++) if (idx[t] < m->tracks[t].nsamples && m->tracks[t].samples[idx[t]].pts < best_pts) { best_pts = m->tracks[t].samples[idx[t]].pts; best = t; }
        if (best < 0) break;
        offsets[best][idx[best]] = pos;
        pos += m->tracks[best].samples[idx[best]].n;
        idx[best]++;
    }
    uint64_t moov_start = pos;
    /* Build moov in memory (bounded: sample tables only). */
    size_t moov_cap = 1 << 20;
    for (int t = 0; t < m->ntracks; t++) moov_cap += m->tracks[t].nsamples * 24 + 4096;
    uint8_t *moov = malloc(moov_cap); uint8_t *p = moov + 8;   /* size+tag patched later */
    mmux_put32(&p, 108); mmux_puttag(&p, "mvhd"); mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0);
    mmux_put32(&p, 1000);   /* timescale */
    int64_t max_dur_ms = 0;
    for (int t = 0; t < m->ntracks; t++) { mmux_track *tr = &m->tracks[t]; if (tr->nsamples) { int64_t d = tr->samples[tr->nsamples - 1].pts / 1000 + 33; if (d > max_dur_ms) max_dur_ms = d; } }
    mmux_put32(&p, (uint32_t)max_dur_ms);
    mmux_put32(&p, 0x00010000); mmux_put16(&p, 0x0100); mmux_put16(&p, 0);
    mmux_put32(&p, 0); mmux_put32(&p, 0);
    mmux_put32(&p, 0x00010000); mmux_put32(&p, 0); mmux_put32(&p, 0);
    mmux_put32(&p, 0); mmux_put32(&p, 0x00010000); mmux_put32(&p, 0);
    mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0x40000000);
    for (int i = 0; i < 6; i++) mmux_put32(&p, 0);
    mmux_put32(&p, (uint32_t)m->ntracks + 1);
    for (int t = 0; t < m->ntracks; t++) {
        mmux_track *tr = &m->tracks[t];
        int timescale = tr->is_video ? 90000 : (tr->sample_rate > 0 ? tr->sample_rate : 44100);
        int64_t dur = 0;
        if (tr->nsamples) {
            int64_t last = tr->samples[tr->nsamples - 1].pts;
            int64_t step = tr->nsamples > 1 ? (last - tr->samples[0].pts) / (int64_t)(tr->nsamples - 1) : 33333;
            dur = (last + step) * timescale / 1000000;
        }
        uint8_t *trak = p; p += 8;
        mmux_put32(&p, 92); mmux_puttag(&p, "tkhd"); mmux_put32(&p, 0x00000003); mmux_put32(&p, 0); mmux_put32(&p, 0);
        mmux_put32(&p, (uint32_t)t + 1); mmux_put32(&p, 0); mmux_put32(&p, (uint32_t)(dur * 1000 / timescale));
        mmux_put32(&p, 0); mmux_put32(&p, 0);
        mmux_put16(&p, 0); mmux_put16(&p, 0); mmux_put16(&p, tr->is_video ? 0 : 0x0100); mmux_put16(&p, 0);
        mmux_put32(&p, 0x00010000); mmux_put32(&p, 0); mmux_put32(&p, 0);
        mmux_put32(&p, 0); mmux_put32(&p, 0x00010000); mmux_put32(&p, 0);
        mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0x40000000);
        mmux_put32(&p, (uint32_t)(tr->width << 16)); mmux_put32(&p, (uint32_t)(tr->height << 16));
        uint8_t *mdia = p; p += 8;
        mmux_put32(&p, 32); mmux_puttag(&p, "mdhd"); mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0);
        mmux_put32(&p, (uint32_t)timescale); mmux_put32(&p, (uint32_t)dur);
        mmux_put16(&p, 0x55c4); mmux_put16(&p, 0);
        { const char *hn0 = tr->is_video ? "VideoHandle" : "SoundHandle"; mmux_put32(&p, (uint32_t)(33 + strlen(hn0))); } mmux_puttag(&p, "hdlr"); mmux_put32(&p, 0); mmux_put32(&p, 0);
        mmux_puttag(&p, tr->is_video ? "vide" : "soun");
        mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0);
        const char *hn = tr->is_video ? "VideoHandle" : "SoundHandle";
        mmux_putbytes(&p, hn, strlen(hn) + 1);
        uint8_t *minf = p; p += 8;
        if (tr->is_video) { mmux_put32(&p, 20); mmux_puttag(&p, "vmhd"); mmux_put32(&p, 1); mmux_put16(&p, 0); mmux_put16(&p, 0); mmux_put16(&p, 0); mmux_put16(&p, 0); }
        else { mmux_put32(&p, 16); mmux_puttag(&p, "smhd"); mmux_put32(&p, 0); mmux_put16(&p, 0); mmux_put16(&p, 0); }
        mmux_put32(&p, 36); mmux_puttag(&p, "dinf"); mmux_put32(&p, 28); mmux_puttag(&p, "dref"); mmux_put32(&p, 0); mmux_put32(&p, 1);
        mmux_put32(&p, 12); mmux_puttag(&p, "url "); mmux_put32(&p, 1);
        uint8_t *stbl = p; p += 8;
        /* stsd */
        uint8_t *stsd = p; p += 8;
        mmux_put32(&p, 0); mmux_put32(&p, 1);
        if (tr->is_video) {
            uint8_t *avc1 = p; p += 8;
            for (int i = 0; i < 6; i++) *p++ = 0; mmux_put16(&p, 1);
            mmux_put16(&p, 0); mmux_put16(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0);
            mmux_put16(&p, (uint16_t)tr->width); mmux_put16(&p, (uint16_t)tr->height);
            mmux_put32(&p, 0x00480000); mmux_put32(&p, 0x00480000); mmux_put32(&p, 0);
            mmux_put16(&p, 1); for (int i = 0; i < 32; i++) *p++ = 0; mmux_put16(&p, 0x0018); mmux_put16(&p, 0xffff);
            const uint8_t *sps = NULL, *pps = NULL; size_t sps_n = 0, pps_n = 0;
            if (tr->csd) { mmux_find_nal(tr->csd, tr->csd_len, 7, &sps, &sps_n); mmux_find_nal(tr->csd, tr->csd_len, 8, &pps, &pps_n); }
            uint8_t *avcc = p; p += 8;
            *p++ = 1; *p++ = sps_n > 1 ? sps[1] : 0x64; *p++ = sps_n > 2 ? sps[2] : 0; *p++ = sps_n > 3 ? sps[3] : 0x1f;
            *p++ = 0xff; *p++ = 0xe1;
            mmux_put16(&p, (uint16_t)sps_n); if (sps) mmux_putbytes(&p, sps, sps_n);
            *p++ = 1; mmux_put16(&p, (uint16_t)pps_n); if (pps) mmux_putbytes(&p, pps, pps_n);
            uint8_t *q = avcc; mmux_put32(&q, (uint32_t)(p - avcc)); mmux_puttag(&q, "avcC");
            q = avc1; mmux_put32(&q, (uint32_t)(p - avc1)); mmux_puttag(&q, "avc1");
        } else {
            uint8_t *mp4a = p; p += 8;
            for (int i = 0; i < 6; i++) *p++ = 0; mmux_put16(&p, 1);
            mmux_put32(&p, 0); mmux_put32(&p, 0);
            mmux_put16(&p, (uint16_t)(tr->channels > 0 ? tr->channels : 2)); mmux_put16(&p, 16);
            mmux_put16(&p, 0); mmux_put16(&p, 0);
            mmux_put32(&p, (uint32_t)((tr->sample_rate > 0 ? tr->sample_rate : 44100) << 16));
            uint8_t *esds = p; p += 8;
            mmux_put32(&p, 0);
            *p++ = 0x03; *p++ = 0x19; mmux_put16(&p, 0); *p++ = 0;
            *p++ = 0x04; *p++ = 0x11; *p++ = 0x40; *p++ = 0x15;
            mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, 0);
            *p++ = 0x05; *p++ = (uint8_t)(tr->csd_len > 0 ? tr->csd_len : 2);
            if (tr->csd) mmux_putbytes(&p, tr->csd, tr->csd_len); else { *p++ = 0x12; *p++ = 0x10; }
            *p++ = 0x06; *p++ = 0x01; *p++ = 0x02;
            uint8_t *q = esds; mmux_put32(&q, (uint32_t)(p - esds)); mmux_puttag(&q, "esds");
            q = mp4a; mmux_put32(&q, (uint32_t)(p - mp4a)); mmux_puttag(&q, "mp4a");
        }
        { uint8_t *q = stsd; mmux_put32(&q, (uint32_t)(p - stsd)); mmux_puttag(&q, "stsd"); }
        /* stts */
        uint8_t *stts = p; p += 8; mmux_put32(&p, 0);
        uint32_t nentries = 0; uint8_t *count_at = p; p += 4;
        for (size_t i = 0; i < tr->nsamples;) {
            int64_t delta;
            if (i + 1 < tr->nsamples) delta = (tr->samples[i + 1].pts - tr->samples[i].pts) * timescale / 1000000;
            else delta = tr->nsamples > 1 ? (tr->samples[i].pts - tr->samples[i - 1].pts) * timescale / 1000000 : timescale / 30;
            if (delta <= 0) delta = 1;
            size_t j = i + 1;
            while (j < tr->nsamples) {
                int64_t d2 = j + 1 < tr->nsamples ? (tr->samples[j + 1].pts - tr->samples[j].pts) * timescale / 1000000 : delta;
                if (d2 != delta) break;
                j++;
            }
            mmux_put32(&p, (uint32_t)(j - i)); mmux_put32(&p, (uint32_t)delta); nentries++;
            i = j;
        }
        { uint8_t *q = count_at; mmux_put32(&q, nentries); q = stts; mmux_put32(&q, (uint32_t)(p - stts)); mmux_puttag(&q, "stts"); }
        /* stss (video keyframes) */
        if (tr->is_video) {
            uint8_t *stss = p; p += 8; mmux_put32(&p, 0);
            uint8_t *cnt = p; p += 4; uint32_t nk = 0;
            for (size_t i = 0; i < tr->nsamples; i++) if (tr->samples[i].flags & 1) { mmux_put32(&p, (uint32_t)i + 1); nk++; }
            if (nk == 0 && tr->nsamples) { mmux_put32(&p, 1); nk = 1; }
            uint8_t *q = cnt; mmux_put32(&q, nk); q = stss; mmux_put32(&q, (uint32_t)(p - stss)); mmux_puttag(&q, "stss");
        }
        /* stsc: one chunk per sample */
        { uint8_t *stsc = p; p += 8; mmux_put32(&p, 0); mmux_put32(&p, 1); mmux_put32(&p, 1); mmux_put32(&p, 1); mmux_put32(&p, 1);
          uint8_t *q = stsc; mmux_put32(&q, (uint32_t)(p - stsc)); mmux_puttag(&q, "stsc"); }
        /* stsz */
        { uint8_t *stsz = p; p += 8; mmux_put32(&p, 0); mmux_put32(&p, 0); mmux_put32(&p, (uint32_t)tr->nsamples);
          for (size_t i = 0; i < tr->nsamples; i++) mmux_put32(&p, (uint32_t)tr->samples[i].n);
          uint8_t *q = stsz; mmux_put32(&q, (uint32_t)(p - stsz)); mmux_puttag(&q, "stsz"); }
        /* stco */
        { uint8_t *stco = p; p += 8; mmux_put32(&p, 0); mmux_put32(&p, (uint32_t)tr->nsamples);
          for (size_t i = 0; i < tr->nsamples; i++) mmux_put32(&p, (uint32_t)offsets[t][i]);
          uint8_t *q = stco; mmux_put32(&q, (uint32_t)(p - stco)); mmux_puttag(&q, "stco"); }
        { uint8_t *q = stbl; mmux_put32(&q, (uint32_t)(p - stbl)); mmux_puttag(&q, "stbl"); }
        { uint8_t *q = minf; mmux_put32(&q, (uint32_t)(p - minf)); mmux_puttag(&q, "minf"); }
        { uint8_t *q = mdia; mmux_put32(&q, (uint32_t)(p - mdia)); mmux_puttag(&q, "mdia"); }
        { uint8_t *q = trak; mmux_put32(&q, (uint32_t)(p - trak)); mmux_puttag(&q, "trak"); }
    }
    size_t moov_len = (size_t)(p - moov);
    { uint8_t *q = moov; mmux_put32(&q, (uint32_t)moov_len); mmux_puttag(&q, "moov"); }
    /* Write out. */
    uint8_t ftyp[32]; uint8_t *fp = ftyp;
    mmux_put32(&fp, 32); mmux_puttag(&fp, "ftyp"); mmux_puttag(&fp, "isom"); mmux_put32(&fp, 0x200);
    mmux_puttag(&fp, "isom"); mmux_puttag(&fp, "iso2"); mmux_puttag(&fp, "avc1"); mmux_puttag(&fp, "mp41");
    int rc = 0;
    if (write(m->fd, ftyp, 32) != 32) rc = MEDIA_ERR;
    uint8_t mh[8]; uint8_t *mp = mh; mmux_put32(&mp, (uint32_t)(mdat_header + total_samples)); mmux_puttag(&mp, "mdat");
    if (write(m->fd, mh, 8) != 8) rc = MEDIA_ERR;
    size_t widx[4] = {0};
    for (;;) {
        int best = -1; int64_t best_pts = INT64_MAX;
        for (int t = 0; t < m->ntracks; t++) if (widx[t] < m->tracks[t].nsamples && m->tracks[t].samples[widx[t]].pts < best_pts) { best_pts = m->tracks[t].samples[widx[t]].pts; best = t; }
        if (best < 0) break;
        mmux_sample *s = &m->tracks[best].samples[widx[best]++];
        if (write(m->fd, s->d, s->n) != (ssize_t)s->n) rc = MEDIA_ERR;
    }
    if (write(m->fd, moov, moov_len) != (ssize_t)moov_len) rc = MEDIA_ERR;
    (void)moov_start;
    free(moov);
    for (int t = 0; t < m->ntracks; t++) free(offsets[t]);
    return rc;
}
static int b_AMediaMuxer_delete(mmux *m)
{
    if (!m) return MEDIA_ERR;
    if (m->started) b_AMediaMuxer_stop(m);
    for (int t = 0; t < m->ntracks; t++) {
        free(m->tracks[t].csd);
        for (size_t i = 0; i < m->tracks[t].nsamples; i++) free(m->tracks[t].samples[i].d);
        free(m->tracks[t].samples);
    }
    close(m->fd);
    free(m);
    return 0;
}

#define KEY(sym, text) static const char *g_##sym = text;
KEY(AMEDIAFORMAT_KEY_CHANNEL_COUNT, "channel-count") KEY(AMEDIAFORMAT_KEY_COLOR_FORMAT, "color-format")
KEY(AMEDIAFORMAT_KEY_COLOR_RANGE, "color-range") KEY(AMEDIAFORMAT_KEY_COLOR_STANDARD, "color-standard")
KEY(AMEDIAFORMAT_KEY_DURATION, "durationUs") KEY(AMEDIAFORMAT_KEY_ENCODER_DELAY, "encoder-delay")
KEY(AMEDIAFORMAT_KEY_FRAME_RATE, "frame-rate") KEY(AMEDIAFORMAT_KEY_HEIGHT, "height")
KEY(AMEDIAFORMAT_KEY_LANGUAGE, "language") KEY(AMEDIAFORMAT_KEY_MIME, "mime")
KEY(AMEDIAFORMAT_KEY_ROTATION, "rotation-degrees") KEY(AMEDIAFORMAT_KEY_SAMPLE_RATE, "sample-rate")
KEY(AMEDIAFORMAT_KEY_SLICE_HEIGHT, "slice-height") KEY(AMEDIAFORMAT_KEY_STRIDE, "stride")
KEY(AMEDIAFORMAT_KEY_WIDTH, "width")
KEY(AMEDIAFORMAT_KEY_BIT_RATE, "bitrate")
KEY(AMEDIAFORMAT_KEY_I_FRAME_INTERVAL, "i-frame-interval")
KEY(AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, "max-input-size")
KEY(AMEDIAFORMAT_KEY_PROFILE, "profile")
KEY(AMEDIAFORMAT_KEY_LEVEL, "level")
KEY(AMEDIAFORMAT_KEY_BITRATE_MODE, "bitrate-mode")
KEY(AMEDIAFORMAT_KEY_AAC_PROFILE, "aac-profile")

/* ---------------------------------------------------------------- system fonts (API 29) */

/*
 * ASystemFontIterator lists the system's font files and AFontMatcher picks one for a run of text. Firefox calls them straight
 * (behind __builtin_available(android 29)), so a missing one is a call to address 0 from its font thread. The fonts are the ones
 * the app carries as /system/fonts; an AFont's path is that guest path, which file calls resolve. Weight and style come from the
 * file name (Roboto-BoldItalic.ttf), which is how Android's own fonts are named.
 */
typedef struct { char path[300]; uint16_t weight; bool italic; } tl_afont;
typedef struct { char **names; int n, at; } tl_afont_iter;
typedef struct { uint16_t weight; bool italic; } tl_afont_matcher;

const char *tl_path_resolve(const char *path, char *buf, size_t n);

static bool font_file(const char *n)
{
    size_t l = strlen(n);
    return l > 4 && (!strcasecmp(n + l - 4, ".ttf") || !strcasecmp(n + l - 4, ".otf") || !strcasecmp(n + l - 4, ".ttc"));
}
static tl_afont *afont_new(const char *name)
{
    tl_afont *f = calloc(1, sizeof(*f));
    if (!f) return NULL;
    snprintf(f->path, sizeof(f->path), "/system/fonts/%s", name);
    static const struct { const char *w; uint16_t v; } weights[] = {
        { "Thin", 100 }, { "ExtraLight", 200 }, { "Light", 300 }, { "Medium", 500 }, { "SemiBold", 600 },
        { "ExtraBold", 800 }, { "Bold", 700 }, { "Black", 900 } };
    f->weight = 400;
    for (size_t i = 0; i < sizeof(weights) / sizeof(weights[0]); i++) if (strstr(name, weights[i].w)) { f->weight = weights[i].v; break; }
    f->italic = strstr(name, "Italic") != NULL;
    return f;
}
static void *b_ASystemFontIterator_open(void)
{
    char buf[1100];
    const char *dir = tl_path_resolve("/system/fonts", buf, sizeof(buf));
    DIR *d = opendir(dir);
    if (!d) return NULL;
    tl_afont_iter *it = calloc(1, sizeof(*it));
    struct dirent *e;
    int cap = 0;
    while (it && (e = readdir(d))) {
        if (!font_file(e->d_name)) continue;
        if (it->n == cap) { cap = cap ? cap * 2 : 64; char **nn = realloc(it->names, (size_t)cap * sizeof(char *)); if (!nn) break; it->names = nn; }
        it->names[it->n++] = strdup(e->d_name);
    }
    closedir(d);
    return it;
}
static void *b_ASystemFontIterator_next(tl_afont_iter *it) { return it && it->at < it->n ? afont_new(it->names[it->at++]) : NULL; }
static void b_ASystemFontIterator_close(tl_afont_iter *it)
{
    if (!it) return;
    for (int i = 0; i < it->n; i++) free(it->names[i]);
    free(it->names); free(it);
}
static void b_AFont_close(tl_afont *f) { free(f); }
static const char *b_AFont_getFontFilePath(const tl_afont *f) { return f ? f->path : NULL; }
static uint16_t b_AFont_getWeight(const tl_afont *f) { return f ? f->weight : 400; }
static bool b_AFont_isItalic(const tl_afont *f) { return f && f->italic; }
static const char *b_AFont_getLocale(const tl_afont *f) { (void)f; return NULL; }
static size_t b_AFont_getCollectionIndex(const tl_afont *f) { (void)f; return 0; }
static size_t b_AFont_getAxisCount(const tl_afont *f) { (void)f; return 0; }
static uint32_t b_AFont_getAxisTag(const tl_afont *f, uint32_t i) { (void)f; (void)i; return 0; }
static float b_AFont_getAxisValue(const tl_afont *f, uint32_t i) { (void)f; (void)i; return 0; }
static void *b_AFontMatcher_create(void) { tl_afont_matcher *m = calloc(1, sizeof(*m)); if (m) m->weight = 400; return m; }
static void b_AFontMatcher_destroy(tl_afont_matcher *m) { free(m); }
static void b_AFontMatcher_setStyle(tl_afont_matcher *m, uint16_t weight, bool italic) { if (m) { m->weight = weight; m->italic = italic; } }
static void b_AFontMatcher_setLocales(tl_afont_matcher *m, const char *l) { (void)m; (void)l; }
static void b_AFontMatcher_setFamilyVariant(tl_afont_matcher *m, uint32_t v) { (void)m; (void)v; }
/* the whole run in Roboto, in the weight and style asked for when the bundle has it */
static void *b_AFontMatcher_match(const tl_afont_matcher *m, const char *family, const uint16_t *text, uint32_t len, uint32_t *run)
{
    (void)family; (void)text;
    if (run) *run = len;
    bool bold = m && m->weight >= 600, italic = m && m->italic;
    const char *name = bold ? (italic ? "Roboto-BoldItalic.ttf" : "Roboto-Bold.ttf") : (italic ? "Roboto-Italic.ttf" : "Roboto-Regular.ttf");
    char guest[300], buf[1100];
    snprintf(guest, sizeof(guest), "/system/fonts/%s", name);
    if (access(tl_path_resolve(guest, buf, sizeof(buf)), F_OK) != 0) name = "Roboto-Regular.ttf";
    return afont_new(name);
}

#define MEDIA_NULL(n)  TL_WRAP(n, b_media_null)
#define MEDIA_ERRF(n)  TL_WRAP(n, b_media_err)
#define MEDIA_DATA(n)  TL_DATA(#n, &g_##n)

const tl_bionic_entry tl_tab_ndk[] = {
    /* zlib */
    TL_DIRECT(deflate), TL_DIRECT(deflateEnd), TL_DIRECT(deflateInit2_), TL_DIRECT(deflateInit_),
    TL_DIRECT(inflate), TL_DIRECT(inflateEnd), TL_DIRECT(inflateInit2_), TL_DIRECT(inflateInit_), TL_DIRECT(zError),
    TL_DIRECT(compressBound), TL_DIRECT(zlibVersion), TL_DIRECT(compress), TL_DIRECT(compress2), TL_DIRECT(uncompress), TL_DIRECT(crc32), TL_DIRECT(adler32),
    TL_DIRECT(inflateReset), TL_DIRECT(inflateReset2), TL_DIRECT(deflateReset), TL_DIRECT(inflateSync), TL_DIRECT(deflateParams), TL_DIRECT(deflateSetDictionary), TL_DIRECT(inflateSetDictionary),
    TL_DIRECT(get_crc_table), TL_DIRECT(zlibCompileFlags), TL_DIRECT(deflateSetHeader),
    /* system fonts */
    TL_WRAP("ASystemFontIterator_open", b_ASystemFontIterator_open), TL_WRAP("ASystemFontIterator_next", b_ASystemFontIterator_next),
    TL_WRAP("ASystemFontIterator_close", b_ASystemFontIterator_close), TL_WRAP("AFont_close", b_AFont_close),
    TL_WRAP("AFont_getFontFilePath", b_AFont_getFontFilePath), TL_WRAP("AFont_getWeight", b_AFont_getWeight),
    TL_WRAP("AFont_isItalic", b_AFont_isItalic), TL_WRAP("AFont_getLocale", b_AFont_getLocale),
    TL_WRAP("AFont_getCollectionIndex", b_AFont_getCollectionIndex), TL_WRAP("AFont_getAxisCount", b_AFont_getAxisCount),
    TL_WRAP("AFont_getAxisTag", b_AFont_getAxisTag), TL_WRAP("AFont_getAxisValue", b_AFont_getAxisValue),
    TL_WRAP("AFontMatcher_create", b_AFontMatcher_create), TL_WRAP("AFontMatcher_destroy", b_AFontMatcher_destroy),
    TL_WRAP("AFontMatcher_setStyle", b_AFontMatcher_setStyle), TL_WRAP("AFontMatcher_setLocales", b_AFontMatcher_setLocales),
    TL_WRAP("AFontMatcher_setFamilyVariant", b_AFontMatcher_setFamilyVariant), TL_WRAP("AFontMatcher_match", b_AFontMatcher_match),
    /* looper */
    TL_WRAP("ALooper_prepare", b_ALooper_prepare), TL_WRAP("ALooper_forThread", b_ALooper_forThread),
    TL_WRAP("ALooper_acquire", b_ALooper_acquire), TL_WRAP("ALooper_release", b_ALooper_release),
    TL_WRAP("ALooper_wake", b_ALooper_wake), TL_WRAP("ALooper_pollOnce", b_ALooper_pollOnce), TL_WRAP("ALooper_pollAll", b_ALooper_pollAll),
    TL_WRAP("ALooper_addFd", b_ALooper_addFd), TL_WRAP("ALooper_removeFd", b_ALooper_removeFd),
    TL_WRAP("AChoreographer_getInstance", b_AChoreographer_getInstance),
    TL_WRAP("AChoreographer_postFrameCallback", b_AChoreographer_postFrameCallback),
    TL_WRAP("AChoreographer_postFrameCallbackDelayed", b_AChoreographer_postFrameCallbackDelayed),
    TL_WRAP("AChoreographer_postFrameCallback64", b_AChoreographer_postFrameCallback64),
    TL_WRAP("AChoreographer_postFrameCallbackDelayed64", b_AChoreographer_postFrameCallbackDelayed64),
    TL_WRAP("AChoreographer_postVsyncCallback", b_AChoreographer_postVsyncCallback),
    TL_WRAP("AChoreographer_registerRefreshRateCallback", b_AChoreographer_registerRefreshRateCallback),
    TL_WRAP("AChoreographer_unregisterRefreshRateCallback", b_AChoreographer_unregisterRefreshRateCallback),
    TL_WRAP("AChoreographerFrameCallbackData_getFrameTimeNanos", b_AChoreographerFrameCallbackData_getFrameTimeNanos),
    TL_WRAP("AChoreographerFrameCallbackData_getFrameTimelinesLength", b_AChoreographerFrameCallbackData_getFrameTimelinesLength),
    TL_WRAP("AChoreographerFrameCallbackData_getPreferredFrameTimelineIndex", b_AChoreographerFrameCallbackData_getPreferredFrameTimelineIndex),
    TL_WRAP("AChoreographerFrameCallbackData_getFrameTimelineVsyncId", b_AChoreographerFrameCallbackData_getFrameTimelineVsyncId),
    TL_WRAP("AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos", b_AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos),
    TL_WRAP("AChoreographerFrameCallbackData_getFrameTimelineDeadlineNanos", b_AChoreographerFrameCallbackData_getFrameTimelineDeadlineNanos),
    /* configuration */
    TL_WRAP("AConfiguration_new", b_AConfiguration_new), TL_WRAP("AConfiguration_delete", b_AConfiguration_delete),
    TL_WRAP("AConfiguration_fromAssetManager", b_AConfiguration_fromAssetManager), TL_WRAP("AConfiguration_getLanguage", b_AConfiguration_getLanguage),
    TL_WRAP("AConfiguration_getCountry", b_AConfiguration_getCountry), TL_WRAP("AConfiguration_getOrientation", b_AConfiguration_getOrientation),
    TL_WRAP("AConfiguration_getDensity", b_AConfiguration_getDensity), TL_WRAP("AConfiguration_getScreenLong", b_AConfiguration_getScreenLong),
    TL_WRAP("AConfiguration_getScreenSize", b_AConfiguration_getScreenSize), TL_WRAP("AConfiguration_getUiModeType", b_AConfiguration_getUiModeType),
    TL_WRAP("AConfiguration_getUiModeNight", b_AConfiguration_getUiModeNight), TL_WRAP("AConfiguration_getKeyboard", b_AConfiguration_getKeyboard),
    TL_WRAP("AConfiguration_getNavigation", b_AConfiguration_getNavigation), TL_WRAP("AConfiguration_getTouchscreen", b_AConfiguration_getTouchscreen),
    TL_WRAP("AConfiguration_getSdkVersion", b_AConfiguration_getSdkVersion),
    TL_WRAP("AConfiguration_getScreenWidthDp", b_AConfiguration_getScreenWidthDp), TL_WRAP("AConfiguration_getScreenHeightDp", b_AConfiguration_getScreenHeightDp),
    TL_WRAP("ASurfaceTransactionStats_getLatchTime", b_ASurfaceTransactionStats_getLatchTime), TL_WRAP("ASurfaceTransactionStats_getPreviousReleaseFenceFd", b_ASurfaceTransactionStats_getPreviousReleaseFenceFd),
    TL_WRAP("AStatus_newOk", b_AStatus_newOk), TL_WRAP("AStatus_fromStatus", b_AStatus_fromStatus), TL_WRAP("AStatus_delete", b_AStatus_delete),
    TL_WRAP("AStatus_isOk", b_AStatus_isOk), TL_WRAP("AStatus_getStatus", b_AStatus_getStatus), TL_WRAP("AStatus_getExceptionCode", b_AStatus_getExceptionCode), TL_WRAP("AStatus_getMessage", b_AStatus_getMessage),
    TL_WRAP("AServiceManager_checkService", b_AServiceManager_checkService), TL_WRAP("AServiceManager_getService", b_AServiceManager_getService),
    TL_WRAP("AParcel_delete", b_AParcel_delete), TL_WRAP("AParcel_writeInt32", b_AParcel_writeInt32), TL_WRAP("AParcel_readInt32", b_AParcel_readInt32),
    TL_WRAP("AParcel_writeBool", b_AParcel_writeBool), TL_WRAP("AParcel_readBool", b_AParcel_readBool),
    TL_WRAP("AParcel_writeInt32Array", b_AParcel_writeInt32Array), TL_WRAP("AParcel_readInt32Array", b_AParcel_readInt32Array),
    TL_WRAP("AParcel_writeDoubleArray", b_AParcel_writeDoubleArray), TL_WRAP("AParcel_readDoubleArray", b_AParcel_readDoubleArray),
    TL_WRAP("AParcel_writeString", b_AParcel_writeString), TL_WRAP("AParcel_readString", b_AParcel_readString),
    TL_WRAP("AParcel_writeStringArray", b_AParcel_writeStringArray), TL_WRAP("AParcel_readStringArray", b_AParcel_readStringArray),
    TL_WRAP("AParcel_writeStrongBinder", b_AParcel_writeStrongBinder), TL_WRAP("AParcel_readStrongBinder", b_AParcel_readStrongBinder),
    TL_WRAP("AParcel_writeStatusHeader", b_AParcel_writeStatusHeader), TL_WRAP("AParcel_readStatusHeader", b_AParcel_readStatusHeader),
    TL_WRAP("AIBinder_Class_define", b_AIBinder_Class_define), TL_WRAP("AIBinder_Class_setOnDump", b_AIBinder_Class_setOnDump), TL_WRAP("AIBinder_associateClass", b_AIBinder_associateClass),
    TL_WRAP("AIBinder_new", b_AIBinder_new), TL_WRAP("AIBinder_getUserData", b_AIBinder_getUserData),
    TL_WRAP("AIBinder_incStrong", b_AIBinder_incStrong), TL_WRAP("AIBinder_decStrong", b_AIBinder_decStrong), TL_WRAP("AIBinder_isRemote", b_AIBinder_isRemote),
    TL_WRAP("AIBinder_Weak_new", b_AIBinder_Weak_new), TL_WRAP("AIBinder_Weak_promote", b_AIBinder_Weak_promote), TL_WRAP("AIBinder_Weak_delete", b_AIBinder_Weak_delete),
    TL_WRAP("AIBinder_DeathRecipient_new", b_AIBinder_DeathRecipient_new), TL_WRAP("AIBinder_DeathRecipient_delete", b_AIBinder_DeathRecipient_delete),
    TL_WRAP("AIBinder_linkToDeath", b_AIBinder_linkToDeath), TL_WRAP("AIBinder_unlinkToDeath", b_AIBinder_unlinkToDeath),
    TL_WRAP("AIBinder_dump", b_AIBinder_dump), TL_WRAP("AIBinder_markVintfStability", b_AIBinder_markVintfStability), TL_WRAP("AIBinder_toJavaBinder", b_AIBinder_toJavaBinder),
    TL_WRAP("AIBinder_prepareTransaction", b_AIBinder_prepareTransaction), TL_WRAP("AIBinder_transact", b_AIBinder_transact),
    /* assets */
    TL_WRAP("AAudio_createStreamBuilder", b_AAudio_createStreamBuilder), TL_WRAP("AAudio_convertResultToText", b_AAudio_convertResultToText),
    TL_WRAP("AAudioStreamBuilder_delete", b_AAudioStreamBuilder_delete), TL_WRAP("AAudioStreamBuilder_setDataCallback", b_AAudioStreamBuilder_setDataCallback),
    TL_WRAP("AAudioStreamBuilder_setDirection", b_AAudioStreamBuilder_setDirection), TL_WRAP("AAudioStreamBuilder_setErrorCallback", b_AAudioStreamBuilder_setErrorCallback),
    TL_WRAP("AAudioStreamBuilder_openStream", b_AAudioStreamBuilder_openStream), TL_WRAP("AAudioStreamBuilder_setDeviceId", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setBufferCapacityInFrames", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setInputPreset", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setPerformanceMode", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setUsage", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setSampleRate", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setChannelCount", b_AAudioStreamBuilder_setChannelCount),
    TL_WRAP("AAudioStreamBuilder_setFormat", b_AAudioStreamBuilder_setFormat), TL_WRAP("AAudioStreamBuilder_setSharingMode", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStream_requestStart", b_AAudioStream_requestStart), TL_WRAP("AAudioStream_requestStop", b_AAudioStream_requestStop),
    TL_WRAP("AAudioStream_close", b_AAudioStream_close), TL_WRAP("AAudioStream_getSampleRate", b_AAudioStream_getSampleRate),
    TL_WRAP("AAudioStream_getChannelCount", b_AAudioStream_getChannelCount), TL_WRAP("AAudioStream_getFormat", b_AAudioStream_getFormat),
    TL_WRAP("AAudioStream_getDeviceId", b_AAudioStream_getDeviceId), TL_WRAP("AAudioStream_getFramesPerBurst", b_AAudioStream_getFramesPerBurst), TL_WRAP("AAudioStream_getFramesPerDataCallback", b_AAudioStream_getFramesPerDataCallback),
    TL_WRAP("AAudioStream_getBufferCapacityInFrames", b_AAudioStream_getBufferCapacityInFrames), TL_WRAP("AAudioStream_getBufferSizeInFrames", b_AAudioStream_getBufferSizeInFrames),
    TL_WRAP("AAudioStream_setBufferSizeInFrames", b_AAudioStream_setBufferSizeInFrames), TL_WRAP("AAudioStream_getXRunCount", b_AAudioStream_getXRunCount),
    TL_WRAP("AAudioStream_getState", b_AAudioStream_getState), TL_WRAP("AAudioStream_read", b_AAudioStream_read),
    TL_WRAP("AAudioStreamBuilder_setFramesPerDataCallback", b_AAudioStreamBuilder_setFramesPerDataCallback),
    TL_WRAP("AAudioStreamBuilder_setContentType", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setSessionId", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setAllowedCapturePolicy", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setPrivacySensitive", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setPackageName", b_AAudioStreamBuilder_ignore), TL_WRAP("AAudioStreamBuilder_setAttributionTag", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setChannelMask", b_AAudioStreamBuilder_setChannelMask), TL_WRAP("AAudioStreamBuilder_setIsContentSpatialized", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStreamBuilder_setSpatializationBehavior", b_AAudioStreamBuilder_ignore),
    TL_WRAP("AAudioStream_write", b_AAudioStream_write), TL_WRAP("AAudioStream_waitForStateChange", b_AAudioStream_waitForStateChange),
    TL_WRAP("AAudioStream_getTimestamp", b_AAudioStream_getTimestamp), TL_WRAP("AAudioStream_release", b_AAudioStream_release),
    TL_WRAP("AAudioStream_getFramesRead", b_AAudioStream_getFramesRead), TL_WRAP("AAudioStream_getFramesWritten", b_AAudioStream_getFramesWritten),
    TL_WRAP("AAudioStream_getPerformanceMode", b_AAudioStream_getPerformanceMode), TL_WRAP("AAudioStream_getSharingMode", b_AAudioStream_getSharingMode),
    TL_WRAP("AAudioStream_requestPause", b_AAudioStream_requestPause), TL_WRAP("AAudioStream_requestFlush", b_AAudioStream_requestFlush),
    TL_WRAP("AAudioStream_getUsage", b_AAudioStream_getUsage), TL_WRAP("AAudioStream_getContentType", b_AAudioStream_getContentType),
    TL_WRAP("AAudioStream_getInputPreset", b_AAudioStream_getInputPreset), TL_WRAP("AAudioStream_getSessionId", b_AAudioStream_getSessionId),
    TL_WRAP("AAudioStream_getAllowedCapturePolicy", b_AAudioStream_getAllowedCapturePolicy), TL_WRAP("AAudioStream_isPrivacySensitive", b_AAudioStream_false),
    TL_WRAP("AAudioStream_getChannelMask", b_AAudioStream_getChannelMask), TL_WRAP("AAudioStream_isContentSpatialized", b_AAudioStream_false),
    TL_WRAP("AAudioStream_getSpatializationBehavior", b_AAudioStream_getSpatializationBehavior),
    TL_WRAP("AAudioStream_getHardwareChannelCount", b_AAudioStream_getHardwareChannelCount), TL_WRAP("AAudioStream_getHardwareSampleRate", b_AAudioStream_getHardwareSampleRate),
    TL_WRAP("AAudioStream_getHardwareFormat", b_AAudioStream_getHardwareFormat),
    TL_WRAP("AAssetManager_openDir", b_AAssetManager_openDir), TL_WRAP("AAssetDir_getNextFileName", b_AAssetDir_getNextFileName),
    TL_WRAP("AAssetDir_close", b_AAssetDir_close), TL_WRAP("deflateBound", b_deflateBound),
    TL_WRAP("AAssetManager_fromJava", b_AAssetManager_fromJava), TL_WRAP("AAssetManager_open", b_AAssetManager_open),
    TL_WRAP("AAsset_close", b_AAsset_close), TL_WRAP("AAsset_read", b_AAsset_read), TL_WRAP("AAsset_getLength", b_AAsset_getLength),
    TL_WRAP("AAsset_getLength64", b_AAsset_getLength), TL_WRAP("AAsset_getRemainingLength", b_AAsset_getRemainingLength),
    TL_WRAP("AAsset_getRemainingLength64", b_AAsset_getRemainingLength), TL_WRAP("AAsset_getBuffer", b_AAsset_getBuffer),
    TL_WRAP("AAsset_seek", b_AAsset_seek), TL_WRAP("AAsset_seek64", b_AAsset_seek), TL_WRAP("AAsset_isAllocated", b_AAsset_isAllocated),
    TL_WRAP("xaCreateEngine", b_xaCreateEngine), TL_WRAP("xaQueryNumSupportedEngineInterfaces", b_xaQueryNumSupportedEngineInterfaces),
    TL_WRAP("xaQuerySupportedEngineInterfaces", b_xaQuerySupportedEngineInterfaces),
    TL_WRAP("AThermal_acquireManager", b_AThermal_acquireManager), TL_WRAP("AThermal_releaseManager", b_AThermal_releaseManager),
    TL_WRAP("AThermal_getCurrentThermalStatus", b_AThermal_getCurrentThermalStatus), TL_WRAP("AThermal_getThermalHeadroom", b_AThermal_getThermalHeadroom),
    TL_WRAP("AThermal_registerThermalStatusListener", b_AThermal_registerThermalStatusListener),
    TL_WRAP("AThermal_unregisterThermalStatusListener", b_AThermal_unregisterThermalStatusListener),
    TL_WRAP("AThermal_getThermalHeadroomThresholds", b_AThermal_getThermalHeadroomThresholds),
    TL_WRAP("APerformanceHint_getManager", b_APerformanceHint_getManager), TL_WRAP("APerformanceHint_createSession", b_APerformanceHint_createSession),
    TL_WRAP("APerformanceHint_getPreferredUpdateRateNanos", b_APerformanceHint_getPreferredUpdateRateNanos),
    TL_WRAP("APerformanceHint_updateTargetWorkDuration", b_APerformanceHint_ok), TL_WRAP("APerformanceHint_reportActualWorkDuration", b_APerformanceHint_ok),
    TL_WRAP("APerformanceHint_sendHint", b_APerformanceHint_ok), TL_WRAP("APerformanceHint_setPreferPowerEfficiency", b_APerformanceHint_ok),
    TL_WRAP("APerformanceHint_closeSession", b_APerformanceHint_closeSession), TL_WRAP("APerformanceHint_setThreads", b_APerformanceHint_setThreads),
    TL_WRAP("APerformanceHint_reportActualWorkDuration2", b_APerformanceHint_reportActualWorkDuration2),
    TL_WRAP("AWorkDuration_create", b_AWorkDuration_create), TL_WRAP("AWorkDuration_release", b_AWorkDuration_release),
    TL_WRAP("AWorkDuration_setWorkPeriodStartTimestampNanos", b_AWorkDuration_set), TL_WRAP("AWorkDuration_setActualTotalDurationNanos", b_AWorkDuration_set),
    TL_WRAP("AWorkDuration_setActualCpuDurationNanos", b_AWorkDuration_set), TL_WRAP("AWorkDuration_setActualGpuDurationNanos", b_AWorkDuration_set),
    TL_WRAP("ASharedMemory_create", b_ASharedMemory_create), TL_WRAP("ASharedMemory_getSize", b_ASharedMemory_getSize),
    TL_WRAP("ASharedMemory_setProt", b_ASharedMemory_setProt), TL_WRAP("ASharedMemory_dupFromJava", b_ASharedMemory_dupFromJava),
    TL_WRAP("AAsset_openFileDescriptor", b_AAsset_openFileDescriptor), TL_WRAP("AAsset_openFileDescriptor64", b_AAsset_openFileDescriptor64),
    /* systrace (libandroid): nothing records traces here */
    TL_WRAP("ATrace_beginSection", b_atrace_noop), TL_WRAP("ATrace_endSection", b_atrace_noop), TL_WRAP("ATrace_isEnabled", b_atrace_false),
    TL_WRAP("ATrace_beginAsyncSection", b_atrace_noop), TL_WRAP("ATrace_endAsyncSection", b_atrace_noop), TL_WRAP("ATrace_setCounter", b_atrace_noop),
    /* bitmaps (libjnigraphics) */
    TL_WRAP("AndroidBitmap_getInfo", tl_AndroidBitmap_getInfo), TL_WRAP("AndroidBitmap_lockPixels", tl_AndroidBitmap_lockPixels),
    TL_WRAP("AndroidBitmap_unlockPixels", tl_AndroidBitmap_unlockPixels), TL_WRAP("AndroidBitmap_getDataSpace", tl_AndroidBitmap_getDataSpace),
    /* windows */
    TL_WRAP("ANativeWindow_fromSurface", b_ANativeWindow_fromSurface), TL_WRAP("ANativeWindow_acquire", b_ANativeWindow_acquire),
    TL_WRAP("ANativeWindow_release", b_ANativeWindow_release), TL_WRAP("ANativeWindow_getWidth", b_ANativeWindow_getWidth),
    TL_WRAP("ANativeWindow_getHeight", b_ANativeWindow_getHeight), TL_WRAP("ANativeWindow_getFormat", b_ANativeWindow_getFormat),
    TL_WRAP("ANativeWindow_setBuffersGeometry", b_ANativeWindow_setBuffersGeometry),
    TL_WRAP("ANativeWindow_toSurface", b_ANativeWindow_toSurface), TL_WRAP("ANativeWindow_lock", b_ANativeWindow_lock),
    TL_WRAP("ANativeWindow_unlockAndPost", b_ANativeWindow_unlockAndPost),
    TL_WRAP("AInputQueue_attachLooper", b_AInputQueue_attachLooper), TL_WRAP("AInputQueue_detachLooper", b_AInputQueue_detachLooper),
    TL_WRAP("AInputQueue_hasEvents", b_AInputQueue_hasEvents), TL_WRAP("AInputQueue_getEvent", b_AInputQueue_getEvent),
    TL_WRAP("AInputQueue_preDispatchEvent", b_AInputQueue_preDispatchEvent), TL_WRAP("AInputQueue_finishEvent", b_AInputQueue_finishEvent),
    TL_WRAP("AInputEvent_getType", b_AInputEvent_getType), TL_WRAP("AInputEvent_getSource", b_AInputEvent_getSource), TL_WRAP("AInputEvent_getDeviceId", b_AInputEvent_getDeviceId),
    TL_WRAP("AMotionEvent_getAction", b_AMotionEvent_getAction), TL_WRAP("AMotionEvent_getFlags", b_AMotionEvent_getFlags), TL_WRAP("AMotionEvent_getMetaState", b_AMotionEvent_getMetaState),
    TL_WRAP("AMotionEvent_getButtonState", b_AMotionEvent_getButtonState), TL_WRAP("AMotionEvent_getEdgeFlags", b_AMotionEvent_getEdgeFlags),
    TL_WRAP("AMotionEvent_getEventTime", b_AMotionEvent_getEventTime), TL_WRAP("AMotionEvent_getDownTime", b_AMotionEvent_getDownTime),
    TL_WRAP("AMotionEvent_getPointerCount", b_AMotionEvent_getPointerCount), TL_WRAP("AMotionEvent_getPointerId", b_AMotionEvent_getPointerId),
    TL_WRAP("AMotionEvent_getX", b_AMotionEvent_getX), TL_WRAP("AMotionEvent_getY", b_AMotionEvent_getY), TL_WRAP("AMotionEvent_getRawX", b_AMotionEvent_getX), TL_WRAP("AMotionEvent_getRawY", b_AMotionEvent_getY), TL_WRAP("AMotionEvent_getPressure", b_AMotionEvent_getPressure),
    TL_WRAP("AMotionEvent_getSize", b_AMotionEvent_getSize), TL_WRAP("AMotionEvent_getHistorySize", b_AMotionEvent_getHistorySize), TL_WRAP("AMotionEvent_getAxisValue", b_AMotionEvent_getAxisValue),
    TL_WRAP("AKeyEvent_getAction", b_AKeyEvent_getAction), TL_WRAP("AKeyEvent_getKeyCode", b_AKeyEvent_getKeyCode), TL_WRAP("AKeyEvent_getFlags", b_AKeyEvent_getFlags),
    TL_WRAP("AKeyEvent_getMetaState", b_AKeyEvent_getMetaState), TL_WRAP("AKeyEvent_getRepeatCount", b_AKeyEvent_getRepeatCount), TL_WRAP("AKeyEvent_getScanCode", b_AKeyEvent_getScanCode),
    TL_WRAP("ANativeActivity_finish", b_ANativeActivity_noop), TL_WRAP("ANativeActivity_setWindowFormat", b_ANativeActivity_input), TL_WRAP("ANativeActivity_setWindowFlags", b_ANativeActivity_flags),
    TL_WRAP("ANativeActivity_showSoftInput", b_ANativeActivity_input), TL_WRAP("ANativeActivity_hideSoftInput", b_ANativeActivity_input),
    /* sensors */
    TL_WRAP("ASensorManager_getInstance", b_ASensorManager_getInstance), TL_WRAP("ASensorManager_getInstanceForPackage", b_ASensorManager_getInstance), TL_WRAP("ASensorManager_getDefaultSensor", b_ASensorManager_getDefaultSensor),
    TL_WRAP("ASensorManager_getSensorList", b_ASensorManager_getSensorList), TL_WRAP("ASensorManager_createEventQueue", b_ASensorManager_createEventQueue),
    TL_WRAP("ASensorManager_destroyEventQueue", b_ASensorManager_destroyEventQueue), TL_WRAP("ASensorEventQueue_enableSensor", b_ASensorEventQueue_enableSensor),
    TL_WRAP("ASensorEventQueue_disableSensor", b_ASensorEventQueue_disableSensor), TL_WRAP("ASensorEventQueue_setEventRate", b_ASensorEventQueue_setEventRate),
    TL_WRAP("ASensorEventQueue_hasEvents", b_ASensorEventQueue_hasEvents), TL_WRAP("ASensorEventQueue_getEvents", b_ASensorEventQueue_getEvents),
    TL_WRAP("ASensor_getName", b_ASensor_getName), TL_WRAP("ASensor_getVendor", b_ASensor_getVendor), TL_WRAP("ASensor_getType", b_ASensor_getType),
    TL_WRAP("ASensor_getResolution", b_ASensor_getResolution), TL_WRAP("ASensor_getMinDelay", b_ASensor_getMinDelay),
    /* media */
    TL_WRAP("AMediaCodec_createDecoderByType", b_AMediaCodec_createDecoderByType), TL_WRAP("AMediaCodec_createEncoderByType", b_AMediaCodec_createEncoderByType), MEDIA_NULL("AMediaExtractor_new"), TL_WRAP("AMediaCodec_getOutputFormat", b_AMediaCodec_getOutputFormat),
    MEDIA_NULL("AMediaExtractor_getTrackFormat"), TL_WRAP("AMediaCodec_getInputBuffer", b_AMediaCodec_getInputBuffer), TL_WRAP("AMediaCodec_getOutputBuffer", b_AMediaCodec_getOutputBuffer),
    TL_WRAP("AMediaCodec_configure", b_AMediaCodec_configure), TL_WRAP("AMediaCodec_start", b_AMediaCodec_start), TL_WRAP("AMediaCodec_stop", b_AMediaCodec_stop), TL_WRAP("AMediaCodec_flush", b_AMediaCodec_flush),
    TL_WRAP("AMediaCodec_delete", b_AMediaCodec_delete), TL_WRAP("AMediaCodec_dequeueInputBuffer", b_AMediaCodec_dequeueInputBuffer), TL_WRAP("AMediaCodec_dequeueOutputBuffer", b_AMediaCodec_dequeueOutputBuffer),
    TL_WRAP("AMediaCodec_queueInputBuffer", b_AMediaCodec_queueInputBuffer), TL_WRAP("AMediaCodec_releaseOutputBuffer", b_AMediaCodec_releaseOutputBuffer),
    MEDIA_ERRF("AMediaExtractor_setDataSource"), MEDIA_ERRF("AMediaExtractor_setDataSourceFd"), MEDIA_ERRF("AMediaExtractor_selectTrack"),
    MEDIA_ERRF("AMediaExtractor_seekTo"), MEDIA_ERRF("AMediaExtractor_delete"), MEDIA_ERRF("AMediaExtractor_advance"),
    MEDIA_ERRF("AMediaExtractor_readSampleData"), MEDIA_ERRF("AMediaExtractor_getSampleTime"), MEDIA_ERRF("AMediaExtractor_getSampleTrackIndex"),
    TL_WRAP("AMediaExtractor_getTrackCount", b_media_zero), TL_WRAP("AMediaFormat_delete", b_AMediaFormat_delete), TL_WRAP("AMediaFormat_getFloat", b_AMediaFormat_getFloat),
    TL_WRAP("AMediaFormat_getInt32", b_AMediaFormat_getInt32), TL_WRAP("AMediaFormat_getInt64", b_AMediaFormat_getInt64), TL_WRAP("AMediaFormat_getString", b_AMediaFormat_getString),
    TL_WRAP("AMediaFormat_setInt32", b_AMediaFormat_setInt32), TL_WRAP("AMediaFormat_new", b_AMediaFormat_new), TL_WRAP("AMediaFormat_setInt64", b_AMediaFormat_setInt64),
    TL_WRAP("AMediaFormat_setFloat", b_AMediaFormat_setFloat), TL_WRAP("AMediaFormat_setDouble", b_AMediaFormat_setDouble), TL_WRAP("AMediaFormat_setString", b_AMediaFormat_setString),
    TL_WRAP("AMediaFormat_setBuffer", b_AMediaFormat_setBuffer), TL_WRAP("AMediaFormat_setSize", b_media_noop),
    TL_WRAP("AMediaCodec_createCodecByName", b_AMediaCodec_createCodecByName), TL_WRAP("AMediaCodec_releaseOutputBufferAtTime", b_AMediaCodec_releaseOutputBufferAtTime),
    TL_WRAP("AMediaCodec_signalEndOfInputStream", b_AMediaCodec_signalEndOfInputStream), TL_WRAP("AMediaCodec_createInputSurface", b_AMediaCodec_createInputSurface),
    TL_WRAP("AMediaExtractor_getSampleFlags", b_media_zero),
    TL_WRAP("AMediaMuxer_new", b_AMediaMuxer_new), TL_WRAP("AMediaMuxer_addTrack", b_AMediaMuxer_addTrack), TL_WRAP("AMediaMuxer_start", b_AMediaMuxer_start),
    TL_WRAP("AMediaMuxer_stop", b_AMediaMuxer_stop), TL_WRAP("AMediaMuxer_delete", b_AMediaMuxer_delete), TL_WRAP("AMediaMuxer_writeSampleData", b_AMediaMuxer_writeSampleData),
    TL_WRAP("ASurfaceTexture_fromSurfaceTexture", b_ASurfaceTexture_fromSurfaceTexture), TL_WRAP("ASurfaceTexture_release", b_ASurfaceTexture_release),
    TL_WRAP("ASurfaceTexture_updateTexImage", b_ASurfaceTexture_updateTexImage), TL_WRAP("ASurfaceTexture_getTimestamp", b_ASurfaceTexture_getTimestamp),
    TL_WRAP("ASurfaceTexture_attachToGLContext", b_ASurfaceTexture_attachToGLContext), TL_WRAP("ASurfaceTexture_detachFromGLContext", b_ASurfaceTexture_detachFromGLContext),
    TL_WRAP("AMediaCodec_getName", b_AMediaCodec_getName), TL_WRAP("AMediaCodec_setOutputSurface", b_AMediaCodec_setOutputSurface),
    TL_WRAP("AMediaFormat_getBuffer", b_AMediaFormat_getBuffer), TL_WRAP("AMediaFormat_toString", b_AMediaFormat_toString),
    MEDIA_DATA(AMEDIAFORMAT_KEY_BIT_RATE), MEDIA_DATA(AMEDIAFORMAT_KEY_I_FRAME_INTERVAL), MEDIA_DATA(AMEDIAFORMAT_KEY_MAX_INPUT_SIZE),
    MEDIA_DATA(AMEDIAFORMAT_KEY_PROFILE), MEDIA_DATA(AMEDIAFORMAT_KEY_LEVEL), MEDIA_DATA(AMEDIAFORMAT_KEY_BITRATE_MODE), MEDIA_DATA(AMEDIAFORMAT_KEY_AAC_PROFILE),
    MEDIA_DATA(AMEDIAFORMAT_KEY_CHANNEL_COUNT), MEDIA_DATA(AMEDIAFORMAT_KEY_COLOR_FORMAT), MEDIA_DATA(AMEDIAFORMAT_KEY_COLOR_RANGE),
    MEDIA_DATA(AMEDIAFORMAT_KEY_COLOR_STANDARD), MEDIA_DATA(AMEDIAFORMAT_KEY_DURATION), MEDIA_DATA(AMEDIAFORMAT_KEY_ENCODER_DELAY),
    MEDIA_DATA(AMEDIAFORMAT_KEY_FRAME_RATE), MEDIA_DATA(AMEDIAFORMAT_KEY_HEIGHT), MEDIA_DATA(AMEDIAFORMAT_KEY_LANGUAGE),
    MEDIA_DATA(AMEDIAFORMAT_KEY_MIME), MEDIA_DATA(AMEDIAFORMAT_KEY_ROTATION), MEDIA_DATA(AMEDIAFORMAT_KEY_SAMPLE_RATE),
    MEDIA_DATA(AMEDIAFORMAT_KEY_SLICE_HEIGHT), MEDIA_DATA(AMEDIAFORMAT_KEY_STRIDE), MEDIA_DATA(AMEDIAFORMAT_KEY_WIDTH),
    TL_END
};
