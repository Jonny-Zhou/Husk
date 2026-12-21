/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Android's libc (bionic) and friends, implemented over Darwin.
 *
 * Guest code binds against names, and the two ABIs agree on many of them, so the
 * symbol table has three kinds of entry:
 *
 *   DIRECT  Darwin's function used as it is: same signature, same layouts, same
 *           meaning. strlen, memcpy, sin.
 *   WRAP    ours, because something differs: a structure's layout (stat, dirent),
 *           a constant's value (O_CREAT, errno numbers, signal numbers), the size
 *           of a type the guest embeds in its own structures (pthread_mutex_t is 40
 *           bytes here and 64 there), or a calling convention (variadics).
 *   DATA    an object the guest reads or writes: __sF, _ctype_, environ.
 *
 * Nothing falls back to "whatever Darwin happens to export under that name". That
 * would hand Android code Darwin's C++ ABI and Darwin's idea of every flag.
 */
#ifndef HUSK_TL_BIONIC_H
#define HUSK_TL_BIONIC_H
#include <pthread.h>

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct tl_bionic_entry {
    const char *name;
    void *addr;
} tl_bionic_entry;

#define TL_DIRECT(fn)       { #fn, (void *)(fn) }
#define TL_WRAP(name, impl) { name, (void *)(impl) }
#define TL_DATA(name, ptr)  { name, (void *)(ptr) }
#define TL_END              { NULL, NULL }

/* The tables, one per file. Each ends with TL_END. */
extern const tl_bionic_entry tl_tab_core[];
extern const tl_bionic_entry tl_tab_str[];
extern const tl_bionic_entry tl_tab_io[];
extern const tl_bionic_entry tl_tab_net[];
extern const tl_bionic_entry tl_tab_io2[];
extern const tl_bionic_entry tl_tab_str2[];
extern const tl_bionic_entry tl_tab_pthread[];
extern const tl_bionic_entry tl_tab_ndk[];
extern const tl_bionic_entry tl_tab_ndk_media[];   /* husk-tl-ndk-media.c: libmediandk image decode/reader, libcamera2ndk */
extern const tl_bionic_entry tl_tab_egl[];
extern const tl_bionic_entry tl_tab_cxx[];
extern const tl_bionic_entry tl_tab_opensles[];
extern const tl_bionic_entry tl_tab_sys[];
extern const tl_bionic_entry tl_tab_ldbl[];
extern const tl_bionic_entry tl_tab_jvm[];
extern const tl_bionic_entry tl_tab_art[];
void *tl_egl_resolve(const char *name);   /* husk-tl-egl.c: GLES by name, through ANGLE */
void *tl_vk_resolve(const char *name);    /* husk-tl-vulkan.m: Vulkan by name, through MoltenVK */
bool tl_vk_available(void);                /* a MoltenVK was configured, so libvulkan.so can be opened */

extern void (*tl_guest_exit_hook)(int status);   /* set by an app host: exit() from guest code calls it instead of exiting */

void *tl_bionic_find(const char *name);
bool  tl_bionic_is_system_lib(const char *soname);

/* Whether the process is short of address space (an iOS app without the extended-virtual-addressing entitlement):
 * husk-tl-bionic-io.c. */
bool  tl_mm_address_space_short(void);
/* The address space mapped outside the shared system libraries; *guest (if given): the guest's own anonymous part. */
size_t tl_mm_address_space_used(size_t *guest);

/* ----------------------------------------------------------------- errno */

/*
 * The guest's errno is its own per-thread integer, holding Linux numbers. Darwin's
 * errno holds Darwin numbers, and the two diverge past 34 (EAGAIN is 11 there and
 * 35 here). A wrapper clears Darwin's errno, calls, and publishes whatever the call
 * set -- translated -- only when it set something, so success leaves the guest's
 * errno alone.
 */
int  tl_errno_to_guest(int darwin_errno);
int  tl_errno_from_guest(int guest_errno);
int *tl_guest_errno_ptr(void);
void tl_set_guest_errno(int guest_errno);

#define TL_ERRNO_BEGIN()  (errno = 0)
#define TL_ERRNO_END()    do { if (errno) tl_set_guest_errno(tl_errno_to_guest(errno)); } while (0)

/* Signal numbers: Linux <-> Darwin. 0 and negative on no equivalent. */
int tl_signal_to_darwin(int linux_sig);
int tl_signal_from_darwin(int darwin_sig);
int tl_rt_send_thread(pthread_t t, int sig, int64_t val, int code);
int tl_rt_send_process(int sig, int64_t val, int code);
void tl_rt_mark_usr1(pthread_t t);
pthread_t tl_rt_thread_by_tid(uint32_t gtid);
void tl_rt_thread_init(void);
int tl_rt_sigmask(int how, const uint64_t *set, uint64_t *old);
int tl_rt_sigwait(const uint64_t *set, void *ginfo, const struct timespec *timeout);

/* Android system properties, for __system_property_get and Java's Build. */
const char *tl_sysprop(const char *name);

/* The one device profile every identity surface reads (Pixel 8, Android 14):
 * /proc, maps, phdr, Build, properties and uname must agree, because an
 * environment check that finds two answers knows it is not on a phone. */
#define TL_KERNEL_RELEASE "5.15.119-android14-11-g1"
#define TL_KERNEL_VERSION "#1 SMP PREEMPT Fri Nov 03 00:00:00 UTC 2023"
#define TL_PROFILE_NCPU 9
#define TL_PROFILE_MEMTOTAL_KB 7719688
#define TL_APP_UID 10001
int tl_profile_ncpu(void);   /* TL_PROFILE_NCPU, or TL_NCPU when set (debugging) */

/* The guest's threads, for /proc/self/task: tids (the main thread's is the
 * pid, as on Linux), and the count /proc/self/status reports. */
int tl_thread_tids(int *out, int cap);
int tl_thread_count(void);
void tl_thread_register_current(void);

/* access(2) with the guest's path semantics, for Java's Os.access. */
int tl_guest_access(const char *path, int mode);

/* The locale Android should report, as a BCP 47 tag ("zh-Hans-CN"): the host's
 * override when it set one (ZC's launch.json `locale`), else the phone's first
 * preferred language, else zh-Hans-CN. Java's default locale, AConfiguration and
 * persist.sys.locale all read this one answer so they cannot disagree. */
const char *tl_host_locale(void);
void tl_set_locale_override(const char *tag);   /* NULL or "" clears it; call before the app starts */
/* The surface's current shape, for AConfiguration: orientation (1 portrait, 2 landscape)
 * and night (0 no, 1 yes, 2 undefined). Set at launch and on every resize. */
void tl_set_surface_config(int orientation, int night);
int tl_surface_orientation(void);
int tl_surface_night(void);
/* The surface's current pixel size, for AConfiguration's dp answers. Set at launch and on resize. */
void tl_set_surface_size(int width, int height);
int tl_surface_width(void);
int tl_surface_height(void);
/* The phone's location, when the host may use it (iOS location already
 * authorized for the host app): latitude/longitude in degrees, horizontal
 * accuracy in metres, fix time in epoch milliseconds. The host pushes fixes
 * as CoreLocation delivers them; until the first one (or when location is
 * not authorized) tl_host_location returns 0 and Android sees no fix --
 * the permission is granted, the data simply is not there. */
void tl_set_host_location(double latitude, double longitude, double accuracy, long long time_ms);
int tl_host_location(double *latitude, double *longitude, double *accuracy, long long *time_ms);

/* The log. */
void tl_log_line(const char *fmt, ...);

/* A one-line note, once per distinct text, for things that are stubbed. */
void tl_note_once(const char *what);

#ifdef __cplusplus
}
#endif

#endif /* HUSK_TL_BIONIC_H */
