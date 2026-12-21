/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * Files, directories, memory mapping, time, signals, polling, sockets.
 *
 * Everything here crosses a boundary where Linux and Darwin disagree about a number or
 * a layout: open flags, the shape of struct stat and struct dirent, mmap flags, clock
 * ids, signal numbers, errno values. Each wrapper translates in and out and publishes
 * errno in the guest's own numbering.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-bionic.h"
#include "husk-tl-art.h"
const char *tl_ld_main_apk(void);
bool tl_ld_aot_contains(const void *addr);
bool tl_ld_covers(const void *addr, size_t bytes);
#include "husk-tl-internal.h"
#include "husk-tl-codewrite.h"
#include "husk-tl-xmem.h"
#include "husk-tl-binder.h"

#include <ctype.h>
#include <dirent.h>
#include <malloc/malloc.h>
#include <errno.h>
#include <execinfo.h>
#include <TargetConditionals.h>
#include <stdbool.h>
#include <stdatomic.h>
#include <fcntl.h>
#include <limits.h>
#include <arpa/inet.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <xlocale.h>
#include <sys/mman.h>
#include <sys/mount.h>
#include <sys/select.h>
#include <sys/stat.h>
#include <sys/xattr.h>
#include <sys/time.h>
#include <sys/uio.h>
#include <mach/mach.h>
#include <time.h>
#include <search.h>
#include <dlfcn.h>
#include <libkern/OSCacheControl.h>
#include <unistd.h>
#include <utime.h>
#include <zlib.h>

/* ------------------------------------------------------------ path mapping */

/*
 * Android paths the guest expects, mapped to somewhere that exists. The data
 * directory is wherever the host set aside for this app; /proc files that apps read
 * to learn about the device are synthesised into unlinked temporary files.
 */
static char g_data_dir[512];
/* New files a game never finished, because Husk was ended while it wrote them (tl_atomic_open): the old files beside them are whole. */
static void drop_unfinished(const char *dir, int depth)
{
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *e;
    while ((e = readdir(d))) {
        if (e->d_name[0] == '.' && (!e->d_name[1] || (e->d_name[1] == '.' && !e->d_name[2]))) continue;
        char p[1100];
        snprintf(p, sizeof(p), "%s/%s", dir, e->d_name);
        size_t n = strlen(e->d_name);
        if (e->d_type == DT_DIR) { if (depth < 12) drop_unfinished(p, depth + 1); }
        else if (n > 9 && !strcmp(e->d_name + n - 9, ".husk-new") && unlink(p) == 0) tl_log_line("file: dropped %s, a save never finished", p);
    }
    closedir(d);
}
void tl_set_data_dir(const char *dir)
{
    snprintf(g_data_dir, sizeof(g_data_dir), "%s", dir ? dir : "");
    if (g_data_dir[0]) drop_unfinished(g_data_dir, 0);
}
const char *tl_data_dir(void) { return g_data_dir[0] ? g_data_dir : "/tmp"; }

/* A file holding `content`, already unlinked. Where it can be made depends on the host: iOS gives an app no /tmp. */
static int synth_file_n(const void *content, size_t n);
static int synth_file(const char *content) { return synth_file_n(content, strlen(content)); }
static int synth_file_n(const void *content, size_t n)
{
    const char *dirs[3] = { g_data_dir[0] ? g_data_dir : NULL, getenv("TMPDIR"), "/tmp" };
    char tmpl[1100];
    int fd = -1;
    for (int i = 0; i < 3 && fd < 0; i++) {
        if (!dirs[i]) continue;
        snprintf(tmpl, sizeof(tmpl), "%s/husk-synth-XXXXXX", dirs[i]);
        fd = mkstemp(tmpl);
    }
    if (fd < 0) { tl_log_line("bionic: no writable directory for a synthetic file (%s)", strerror(errno)); return -1; }
    unlink(tmpl);
    if (write(fd, content, n) != (ssize_t)n) { close(fd); return -1; }
    lseek(fd, 0, SEEK_SET);
    return fd;
}

/* memfd_create: an anonymous file the guest can mmap and share by descriptor -- an unlinked
 * temporary in the app's own folder, as the synthetic files above are made. */
static int b_memfd_create(const char *name, unsigned flags)
{
    (void)name;
    int fd = synth_file_n("", 0);
    if (fd < 0) { tl_set_guest_errno(24); return -1; }
    if (flags & 1u /* MFD_CLOEXEC */) {
        int fl = fcntl(fd, F_GETFD);
        if (fl >= 0) fcntl(fd, F_SETFD, fl | FD_CLOEXEC);
    }
    return fd;
}
static int b_readahead(int fd, int64_t offset, size_t count) { (void)fd; (void)offset; (void)count; return 0; }

/* The guest process's name (its package), as /proc reports it. Apps read /proc/<pid>/cmdline to learn
 * which process they are (Wandoujia's AFU log class splits it in <clinit>; WeChat and Woodbox gate
 * main-process init on it): with no cmdline file the read fails, the name comes back null, and the
 * first split/equals on it kills the app before its first frame. */
static char g_proc_name[256] = "app_process64";
void tl_set_process_name(const char *n) { if (n && n[0]) snprintf(g_proc_name, sizeof(g_proc_name), "%s", n); }
const char *tl_process_name(void) { return g_proc_name; }
static bool is_proc_leaf(const char *path, const char *leaf)
{
    if (!path || strncmp(path, "/proc/", 6)) return false;
    const char *p = path + 6;
    if (!strncmp(p, "self/", 5)) return !strcmp(p + 5, leaf);
    if (!isdigit((unsigned char)*p)) return false;
    while (isdigit((unsigned char)*p)) p++;
    return *p == '/' && !strcmp(p + 1, leaf);
}

static const char *synth_content(const char *path, char *buf, size_t n)
{
    if (is_proc_leaf(path, "cmdline")) { snprintf(buf, n, "%s", g_proc_name); return buf; }
    if (is_proc_leaf(path, "comm")) { snprintf(buf, n, "%.15s\n", g_proc_name); return buf; }
    if (is_proc_leaf(path, "stat")) {
        int pid = getpid();
        snprintf(buf, n, "%d (%.15s) R 1 %d %d 0 -1 4194304 1000 0 0 0 10 5 0 0 20 0 8 0 100 800000000 300000 18446744073709551615 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0\n", pid, g_proc_name, pid, pid);
        return buf;
    }
    if (is_proc_leaf(path, "statm")) { snprintf(buf, n, "200000 75000 10000 5000 0 100000 0\n"); return buf; }
    if (is_proc_leaf(path, "schedstat")) { snprintf(buf, n, "1000000 500000 100\n"); return buf; }
    if (is_proc_leaf(path, "cgroup")) { snprintf(buf, n, "0::/\n"); return buf; }
    if (is_proc_leaf(path, "oom_adj")) { snprintf(buf, n, "0\n"); return buf; }
    if (is_proc_leaf(path, "attr/current")) { snprintf(buf, n, "u:r:untrusted_app:s0:c512,c768\n"); return buf; }
    if (is_proc_leaf(path, "smaps")) {
        size_t tl_ld_maps(char *buf, size_t n, const char *libdir);
        char dir[1024]; snprintf(dir, sizeof(dir), "%s/lib", tl_data_dir());
        tl_ld_maps(buf, n, dir);
        return buf;
    }
    if (!strcmp(path, "/proc/version")) { snprintf(buf, n, "Linux version %s (android-build@abfarm-release) (clang version 17.0.2) %s\n", TL_KERNEL_RELEASE, TL_KERNEL_VERSION); return buf; }
    if (!strcmp(path, "/proc/loadavg")) { snprintf(buf, n, "0.10 0.05 0.01 1/100 %d\n", getpid()); return buf; }
    if (!strcmp(path, "/proc/stat")) {
        long ncpu = tl_profile_ncpu();
        size_t l = (size_t)snprintf(buf, n, "cpu  1000 0 1000 90000 100 0 0 0 0 0\n");
        for (long i = 0; i < ncpu && l < n; i++) l += (size_t)snprintf(buf + l, n - l, "cpu%ld 200 0 200 15000 20 0 0 0 0 0\n", i);
        if (l < n) snprintf(buf + l, n - l, "intr 0\nctxt 100000\nbtime 1700000000\nprocesses 1000\nprocs_running 1\nprocs_blocked 0\n");
        return buf;
    }
    if (!strcmp(path, "/proc/mounts")) { snprintf(buf, n, "rootfs / rootfs ro 0 0\n/dev/block/dm-0 /system ext4 ro 0 0\n/dev/block/dm-1 /data ext4 rw 0 0\n"); return buf; }
    if (!strcmp(path, "/proc/net/xt_qtaguid/stats")) { snprintf(buf, n, "idx iface acct_tag_hex uid_tag_int cnt_set rx_bytes rx_packets tx_bytes tx_packets rx_tcp_bytes rx_tcp_packets rx_udp_bytes rx_udp_packets rx_other_bytes rx_other_packets tx_tcp_bytes tx_tcp_packets tx_udp_bytes tx_udp_packets tx_other_bytes tx_other_packets\n"); return buf; }
    if (!strcmp(path, "/proc/tty/drivers")) { snprintf(buf, n, "/dev/tty /dev/tty 5 0 system:/dev/tty\n/dev/console /dev/console 5 1 system:console\n"); return buf; }
    if (!strcmp(path, "/sys/fs/selinux/enforce")) { snprintf(buf, n, "1\n"); return buf; }
    if (!strcmp(path, "/proc/cpuinfo")) {
        /* Tensor G3: one Cortex-X3, four Cortex-A715, four Cortex-A510 */
        buf[0] = 0;
        long ncpu = tl_profile_ncpu();
        for (long i = 0; i < ncpu; i++) {
            size_t l = strlen(buf);
            const char *part = i == 0 ? "0xd4c" : i < 5 ? "0xd4d" : "0xd46";
            snprintf(buf + l, n - l, "processor\t: %ld\nBogoMIPS\t: 48.00\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp ssbs\n"
                     "CPU implementer\t: 0x41\nCPU architecture: 8\nCPU variant\t: 0x0\nCPU part\t: %s\nCPU revision\t: 0\n\n", i, part);
        }
        size_t l = strlen(buf);
        snprintf(buf + l, n - l, "Hardware\t: Google Tensor G3\n");
        return buf;
    }
    if (!strcmp(path, "/proc/meminfo")) {
        snprintf(buf, n, "MemTotal:        %d kB\nMemFree:         1900000 kB\nMemAvailable:    4900000 kB\nBuffers:           10000 kB\nCached:          2100000 kB\nSwapTotal:             0 kB\nSwapFree:              0 kB\n", TL_PROFILE_MEMTOTAL_KB);
        return buf;
    }
    if (!strncmp(path, "/sys/devices/system/cpu/", 24) && (strstr(path, "/present") || strstr(path, "/possible") || strstr(path, "/online"))) {
        snprintf(buf, n, "0-%d\n", tl_profile_ncpu() - 1);
        return buf;
    }
    if (!strcmp(path, "/proc/self/maps") || (!strncmp(path, "/proc/", 6) && strstr(path, "/maps") && !strcmp(strstr(path, "/maps"), "/maps"))) {
        size_t tl_ld_maps(char *buf, size_t n, const char *libdir);
        char dir[1024]; snprintf(dir, sizeof(dir), "%s/lib", tl_data_dir());
        tl_ld_maps(buf, n, dir);
        return buf;
    }
    if (is_proc_leaf(path, "status")) {
        snprintf(buf, n, "Name:\t%.15s\nUmask:\t0077\nState:\tR (running)\nTgid:\t%d\nNgid:\t0\nPid:\t%d\nPPid:\t1\nTracerPid:\t0\nUid:\t%d\t%d\t%d\t%d\nGid:\t%d\t%d\t%d\t%d\nFDSize:\t256\nGroups:\t%d 3003 9997\nVmPeak:\t  800000 kB\nVmSize:\t  800000 kB\nVmRSS:\t  300000 kB\nVmData:\t  200000 kB\nVmStk:\t    8192 kB\nThreads:\t%d\nSigQ:\t0/10000\nSigPnd:\t0000000000000000\nSigBlk:\t0000000000000000\nSigIgn:\t0000000000000000\nSigCgt:\t0000000000000000\nCapInh:\t0000000000000000\nCapPrm:\t0000000000000000\nCapEff:\t0000000000000000\nCapBnd:\t0000000000000000\nCapAmb:\t0000000000000000\nNoNewPrivs:\t1\nSeccomp:\t0\n", g_proc_name, getpid(), getpid(), TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, TL_APP_UID, tl_thread_count());
        return buf;
    }
    /* /proc/self/task/<tid>/stat and comm: the thread registry's entries */
    {
        const char *task = NULL;
        if (!strncmp(path, "/proc/self/task/", 16)) task = path + 16;
        else if (!strncmp(path, "/proc/", 6) && isdigit((unsigned char)path[6])) {
            const char *p = path + 6;
            while (isdigit((unsigned char)*p)) p++;
            if (!strncmp(p, "/task/", 6)) task = p + 6;
        }
        if (task && isdigit((unsigned char)*task)) {
            long tid = strtol(task, (char **)&task, 10);
            int tids[520];
            int nt = tl_thread_tids(tids, 520);
            bool known = false;
            for (int i = 0; i < nt; i++) if (tids[i] == tid) known = true;
            if (known && !strcmp(task, "/stat")) {
                int pid = getpid();
                snprintf(buf, n, "%ld (%.15s) R %d %d %d 0 -1 4194304 100 0 0 0 1 0 0 0 20 0 1 0 100 800000000 100000 18446744073709551615 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0\n", tid, g_proc_name, pid, pid, pid);
                return buf;
            }
            if (known && !strcmp(task, "/comm")) { snprintf(buf, n, "%.15s\n", g_proc_name); return buf; }
        }
    }
    return NULL;
}

/* A file for a path whose contents are made up (/proc/cpuinfo ...), or -1 when the path is real. */
int tl_synth_open(const char *path)
{
    /* the auxiliary vector, as the kernel gives it (Go's runtime in a library reads its page size here): the values getauxval answers */
    if (!strcmp(path, "/proc/self/auxv") || (!strncmp(path, "/proc/", 6) && strstr(path, "/auxv") && !strcmp(strstr(path, "/auxv"), "/auxv"))) {
        unsigned long tl_bionic_getauxval(unsigned long type);
        static uint8_t random16[16]; static int made; if (!made) { arc4random_buf(random16, 16); made = 1; }
        uint64_t v[] = { 6, 16384, 16, tl_bionic_getauxval(16), 26, tl_bionic_getauxval(26), 17, 100, 25, (uint64_t)(uintptr_t)random16,
                         23, 0, 51, 4096, 0, 0 };
        return synth_file_n(v, sizeof(v));
    }
    if (is_proc_leaf(path, "cmdline")) return synth_file_n(g_proc_name, strlen(g_proc_name) + 1);
    static __thread char content[65536];
    const char *s = synth_content(path, content, sizeof(content));
    return s ? synth_file(s) : -1;
}

static char g_shared_storage[1024];
void tl_set_shared_storage(const char *dir) { snprintf(g_shared_storage, sizeof(g_shared_storage), "%s", dir ? dir : ""); }

/* The trusted root certificates (one PEM file per certificate, named by subject hash), where Android keeps them: TLS libraries that
 * read them from there (Dart's, in Flutter apps) find the copy the app carries. */
static char g_cacerts[1024];
void tl_set_cacerts_dir(const char *dir) { snprintf(g_cacerts, sizeof(g_cacerts), "%s", dir ? dir : ""); }

/* The system's fonts (/system/fonts) and their list (/system/etc/fonts.xml, font_fallback.xml), which text engines read to find a
 * typeface (Skia, in Flutter apps): a copy the app carries, laid out as fonts/ and etc/ under one directory. */
static char g_sysfonts[1024];
void tl_set_system_fonts_dir(const char *dir) { snprintf(g_sysfonts, sizeof(g_sysfonts), "%s", dir ? dir : ""); }
/* Fonts the app downloaded later (the Chinese, Japanese and Korean ones the bundle leaves out, #95): a /system/fonts file the bundle
 * does not have is looked for here too, and fonts.xml already names them. */
static char g_extrafonts[1024];
void tl_set_extra_fonts_dir(const char *dir) { snprintf(g_extrafonts, sizeof(g_extrafonts), "%s", dir ? dir : ""); }

/* A system library as a regular file, for loaders that parse files:
 * SoLoader's MinElf and WeChat's cso graph builder list dependencies
 * from it, and libnpth_dl resolves symbols from its sections. The file
 * is the loader's own system image (1.0.44: sections and dynsym, the
 * same render as the memory at the library's base); the 272-byte
 * SONAME-only stub it replaces parsed as empty to section walkers. The
 * file is never mapped as code -- dlopen and the loader answer system
 * sonames from Husk's own tables. Returns whether a non-empty file is
 * in place afterwards. */
bool tl_write_system_lib_stub(const char *path, const char *soname)
{
    bool tl_ld_write_system_image(const char *path, const char *soname);
    if (!tl_ld_write_system_image(path, soname)) return false;
    struct stat st;
    return stat(path, &st) == 0 && st.st_size > 0;
}

/* Lay the system-library stubs into the app's native library directory
 * (1.0.42): loaders whose load paths are only that directory (WeChat's
 * cso) then find liblog.so and friends as regular files. A file the app
 * itself placed there is never overwritten; an empty stand-in is (it
 * can only be one of ours). Writes are verified (1.0.44): the count
 * used to report attempts, so a failed lay looked like success. */
void tl_materialize_system_lib_stubs(const char *dir)
{
    if (!dir || !dir[0]) return;
    static const char *const libs[] = {
        "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libEGL.so", "libGLESv1_CM.so",
        "libGLESv2.so", "libGLESv3.so", "libz.so", "libmediandk.so", "libOpenSLES.so", "libaaudio.so",
        "libvulkan.so", "libnativewindow.so", "libjnigraphics.so", "libcamera2ndk.so", "libstdc++.so",
        "libOpenMAXAL.so", "libneuralnetworks.so", "libbinder_ndk.so", "libsync.so", "libamidi.so", NULL };
    mkdir(dir, 0777);
    int made = 0, failed = 0;
    for (int i = 0; libs[i]; i++) {
        char p[1100];
        snprintf(p, sizeof(p), "%s/%s", dir, libs[i]);
        struct stat st;
        /* a real library the app placed is never this small; a pre-1.0.44
           stub is 272 bytes and parses as empty to section walkers */
        if (stat(p, &st) == 0 && st.st_size >= 2048) continue;
        if (tl_write_system_lib_stub(p, libs[i])) made++;
        else { failed++; tl_log_line("ld: system-library stub %s could not be laid (%s)", p, strerror(errno)); }
    }
    if (made) tl_log_line("ld: %d system-library stubs laid into %s", made, dir);
    if (failed) tl_log_line("ld: %d system-library stubs FAILED to lay into %s", failed, dir);
    /* and flat in the parent lib dir (1.0.43): loaders spelling the search
       path data/lib/<soname> find the same stubs */
    size_t dl = strlen(dir);
    if (dl > 6 && !strcmp(dir + dl - 6, "/arm64")) {
        char parent[1100];
        snprintf(parent, sizeof(parent), "%.*s", (int)(dl - 6), dir);
        int flat = 0;
        for (int i = 0; libs[i]; i++) {
            char p[1100];
            snprintf(p, sizeof(p), "%s/%s", parent, libs[i]);
            struct stat st;
            if (stat(p, &st) == 0 && st.st_size >= 2048) continue;
            if (tl_write_system_lib_stub(p, libs[i])) flat++;
        }
        if (flat) tl_log_line("ld: %d system-library stubs laid into %s", flat, parent);
    }
}

/* A system soname reached through a guest path, logged once per
 * (soname, route) pair (1.0.44): the next device log must show which
 * spelling a file-graph loader actually used, and that it landed. */
static void stub_hit(const char *soname, const char *route)
{
    static pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;
    static char seen[64][80];
    static int nseen;
    char key[80];
    snprintf(key, sizeof(key), "%s|%s", soname, route);
    pthread_mutex_lock(&m);
    bool again = false;
    for (int i = 0; i < nseen; i++) if (!strcmp(seen[i], key)) again = true;
    if (!again && nseen < 64) snprintf(seen[nseen++], sizeof(seen[0]), "%s", key);
    pthread_mutex_unlock(&m);
    if (!again) tl_log_line("ld: stub hit %s via %s", soname, route);
}

const char *tl_path_resolve(const char *path, char *buf, size_t n)
{
    if (!path) return path;
    /* ART's library: the core's synthesized libart.so (see husk-tl-art.c) */
    if (!strcmp(path, "/apex/com.android.art/lib64/libart.so") || !strcmp(path, "/apex/com.android.art/lib/libart.so") ||
        !strcmp(path, "/system/lib64/libart.so") || !strcmp(path, "/system/lib/libart.so")) {
        const char *h = tl_art_libart_host_path();
        if (h) return h;
    }
    if (!strcmp(path, "/apex/com.android.art/lib64/libdexfile.so") || !strcmp(path, "/apex/com.android.art/lib/libdexfile.so") ||
        !strcmp(path, "/system/lib64/libdexfile.so") || !strcmp(path, "/system/lib/libdexfile.so")) {
        const char *h = tl_art_libdexfile_host_path();
        if (h) return h;
    }
    if (g_sysfonts[0]) {
        const char *font_suffix = NULL;
        if (!strncmp(path, "/system/fonts", 13) && (path[13] == 0 || path[13] == '/'))
            font_suffix = path + 13;
        /* Java uses its writable data directory as ANDROID_ROOT. Skia joins that
         * root with /fonts; route just that subtree through the same system and
         * downloaded-font lookup, without changing Java's environment or data paths. */
        const char *root = getenv("ANDROID_ROOT");
        size_t root_len = root ? strlen(root) : 0;
        if (!font_suffix && root_len && !strncmp(path, root, root_len) &&
            !strncmp(path + root_len, "/fonts", 6) &&
            (path[root_len + 6] == 0 || path[root_len + 6] == '/'))
            font_suffix = path + root_len + 6;
        if (font_suffix) {
            snprintf(buf, n, "%s/fonts%s", g_sysfonts, font_suffix);
            if (g_extrafonts[0] && font_suffix[0] == '/' && access(buf, F_OK) != 0) {
                char extra[1100];
                snprintf(extra, sizeof(extra), "%s%s", g_extrafonts, font_suffix);
                if (access(extra, F_OK) == 0) snprintf(buf, n, "%s", extra);
            }
            return buf;
        }
        if (!strcmp(path, "/system/etc/fonts.xml") || !strcmp(path, "/system/etc/font_fallback.xml")) { snprintf(buf, n, "%s/etc%s", g_sysfonts, path + 11); return buf; }
    }
    if (g_cacerts[0]) {
        static const char *const roots[] = { "/system/etc/security/cacerts", "/apex/com.android.conscrypt/cacerts" };
        for (int i = 0; i < 2; i++) {
            size_t l = strlen(roots[i]);
            if (!strncmp(path, roots[i], l) && (path[l] == 0 || path[l] == '/')) { snprintf(buf, n, "%s%s", g_cacerts, path + l); return buf; }
        }
    }
    /* /system/lib64/libdl.so and the like: the libraries Husk provides itself are files there, as on a phone, so loaders that look
     * for a dependency on disk before loading it (Facebook's SoLoader, in React Native apps; WeChat's cso loader, which builds its
     * dependency graph from files and gave up on liblog.so, 1.0.42) find them. Each is a small ELF stub carrying its own SONAME;
     * loading it by that path loads Husk's own. */
    {
        static const char *const libdirs[] = { "/system/lib64/", "/System/lib64/", "/vendor/lib64/", "/system/lib/" };
        bool tl_bionic_is_system_lib(const char *soname);
        const char *soname = NULL;
        for (int i = 0; i < 4 && !soname; i++) {
            size_t l = strlen(libdirs[i]);
            if (!strncmp(path, libdirs[i], l) && !strchr(path + l, '/') && tl_bionic_is_system_lib(path + l)) soname = path + l;
        }
        if (!soname && !strncmp(path, "/apex/", 6)) {
            const char *base = strrchr(path, '/');
            if (base && strstr(path, "/lib64/") && tl_bionic_is_system_lib(base + 1)) soname = base + 1;
        }
        if (soname) {
            snprintf(buf, n, "%s/.husk-sys-%s", tl_data_dir(), soname);
            struct stat st;
            if (stat(buf, &st) != 0 || st.st_size < 2048) tl_write_system_lib_stub(buf, soname);
            stub_hit(soname, !strncmp(path, "/apex/", 6) ? "apex path" : "system path");
            return buf;
        }
    }
    /* /data/user/0/<package> and /data/data/<package>: the app's own folder, as Android names it -- short, where the real one on a
       phone is ~150 characters (p4a's launcher allows its script path 128) */
    {
        static const char *const roots[] = { "/data/user/0/", "/data/data/" };
        for (int i = 0; i < 2; i++) {
            size_t l = strlen(roots[i]);
            if (strncmp(path, roots[i], l) || !path[l] || path[l] == '/') continue;
            const char *rest = strchr(path + l, '/');
            if (rest && (!strcmp(rest, "/lib/arm64") || !strncmp(rest, "/lib/arm64/", 11) ||
                         !strcmp(rest, "/lib/arm64-v8a") || !strncmp(rest, "/lib/arm64-v8a/", 15))) {
                /* the extracted libraries and the system stubs live in
                   data/lib/arm64 (1.0.43: this used to drop the arm64
                   component, so file-graph loaders -- WeChat's cso --
                   looked one directory above the stubs; 1.0.44 also
                   accepts the arm64-v8a spelling some loaders use) */
                const char *tail = !strncmp(rest, "/lib/arm64-v8a", 14) ? rest + 14 : rest + 10;
                snprintf(buf, n, "%s/lib/arm64%s", tl_data_dir(), tail);
                { bool tl_bionic_is_system_lib(const char *soname);
                  const char *leaf = strrchr(rest, '/');
                  if (leaf && tl_bionic_is_system_lib(leaf + 1)) stub_hit(leaf + 1, "data/user lib path"); }
            }
            else
                snprintf(buf, n, "%s%s", tl_data_dir(), rest ? rest : "");
            return buf;
        }
    }
    /* /data/local/tmp: the world-writable scratch folder (JNA unpacks itself there): a folder of the app's own */
    if (!strncmp(path, "/data/local/tmp", 15) && (path[15] == 0 || path[15] == '/')) {
        snprintf(buf, n, "%s/cache/local-tmp", tl_data_dir());
        mkdir(buf, 0777);
        snprintf(buf, n, "%s/cache/local-tmp%s", tl_data_dir(), path + 15);
        return buf;
    }
    const char *pkg = "/data/data/";
    if (!strncmp(path, pkg, strlen(pkg))) {
        const char *rest = strchr(path + strlen(pkg), '/');
        snprintf(buf, n, "%s%s", tl_data_dir(), rest ? rest : "");
        return buf;
    }
    if (!strncmp(path, "/data/user/0/", 13)) {
        const char *rest = strchr(path + 13, '/');
        snprintf(buf, n, "%s%s", tl_data_dir(), rest ? rest : "");
        return buf;
    }
    if (!strncmp(path, "/sdcard", 7) || !strncmp(path, "/storage/emulated/0", 19) ||
        (!strncmp(path, "/storage/self/primary", 21) && (path[21] == 0 || path[21] == '/'))) {
        const char *rest = !strncmp(path, "/sdcard", 7) ? path + 7 : !strncmp(path, "/storage/emulated/0", 19) ? path + 19 : path + 21;
        /* Shared storage (anything but an app's own Android/data and Android/obb) is one folder for every game when the app gave one,
         * which the player can fill from Files: a game whose data lives in a folder of its own on /sdcard finds it there. What a game
         * already keeps in its private copy stays found. */
        if (g_shared_storage[0] && strncmp(rest, "/Android/data", 13) && strncmp(rest, "/Android/obb", 12)) {
            char own[1024]; struct stat st;
            snprintf(own, sizeof(own), "%s/sdcard%s", tl_data_dir(), rest);
            if (rest[0] && rest[1] && stat(own, &st) == 0) { snprintf(buf, n, "%s", own); return buf; }
            snprintf(buf, n, "%s%s", g_shared_storage, rest);
            return buf;
        }
        snprintf(buf, n, "%s/sdcard%s", tl_data_dir(), rest);
        /* An expansion file (Android/obb/<package>/main.<version>.<package>.obb) not in the app's data: the one Husk's store
         * downloaded with the app, kept beside its APKs in obb/ */
        if (!strncmp(rest, "/Android/obb/", 13)) {
            struct stat st;
            const char *apk = tl_ld_main_apk(), *file = strrchr(rest, '/');
            if (stat(buf, &st) != 0 && apk && file && file[1]) {
                char beside[1024];
                const char *slash = strrchr(apk, '/');
                snprintf(beside, sizeof(beside), "%.*s/obb%s", slash ? (int)(slash - apk) : 0, apk, file);
                if (stat(beside, &st) == 0) snprintf(buf, n, "%s", beside);
            }
        }
        return buf;
    }
    /* /data/app: where installed packages live, each in a folder of its own (the Apps
       folder the data dir sits in). A package folder may carry the install hash after a
       dash (com.example-1a2b3c), which names the same folder. */
    if (!strncmp(path, "/data/app", 9) && (path[9] == 0 || path[9] == '/')) {
        const char *dd = tl_data_dir();
        const char *apps = strstr(dd, "/Apps/");
        if (apps) {
            size_t al = (size_t)(apps - dd) + 5;   /* through "/Apps" */
            const char *rest = path + 9;
            if (!rest[0] || !rest[1]) { snprintf(buf, n, "%.*s", (int)al, dd); return buf; }
            const char *pkg = rest + 1;
            const char *slash = strchr(pkg, '/');
            size_t plen = slash ? (size_t)(slash - pkg) : strlen(pkg);
            const char *dash = memchr(pkg, '-', plen);
            if (dash) plen = (size_t)(dash - pkg);
            /* the running app's extracted libraries: /data/app/<pkg>/lib/arm64/<soname>
               (the path maps and dl_iterate_phdr report) is the library directory's file;
               the legacy /data/app/lib/arm64/<soname> spelling (the nativeLibraryDir
               cores before 1.0.43 reported) lands in the same place */
            if (slash && plen == 3 && !strncmp(pkg, "lib", 3)
                && (!strcmp(slash, "/arm64") || !strncmp(slash, "/arm64/", 7))) {
                snprintf(buf, n, "%s/lib%s", dd, slash);
                { bool tl_bionic_is_system_lib(const char *soname);
                  const char *leaf = strrchr(slash, '/');
                  if (leaf && tl_bionic_is_system_lib(leaf + 1)) stub_hit(leaf + 1, "legacy /data/app/lib path"); }
                return buf;
            }
            if (slash && g_proc_name[0] && plen == strlen(g_proc_name) && !strncmp(pkg, g_proc_name, plen)
                && (!strcmp(slash, "/lib") || !strcmp(slash, "/lib/arm64") || !strncmp(slash, "/lib/", 5))) {
                if (!strncmp(slash, "/lib/arm64/", 11) || !strcmp(slash, "/lib/arm64"))
                    snprintf(buf, n, "%s/lib/arm64%s", dd, slash + 10);
                else if (!strncmp(slash, "/lib/arm64-v8a/", 15) || !strcmp(slash, "/lib/arm64-v8a"))
                    snprintf(buf, n, "%s/lib/arm64%s", dd, slash + 14);
                else
                    snprintf(buf, n, "%s%s", dd, slash);
                { bool tl_bionic_is_system_lib(const char *soname);
                  const char *leaf = strrchr(slash, '/');
                  if (leaf && tl_bionic_is_system_lib(leaf + 1)) stub_hit(leaf + 1, "data/app lib path"); }
                return buf;
            }
            snprintf(buf, n, "%.*s/%.*s%s", (int)al, dd, (int)plen, pkg, slash ? slash : "");
            /* the running app's own base.apk, when the folder's copy is not there: the APK this process runs from */
            if (slash && !strcmp(slash, "/base.apk") && g_proc_name[0] && plen == strlen(g_proc_name) && !strncmp(pkg, g_proc_name, plen)) {
                struct stat st;
                if (stat(buf, &st) != 0) { const char *apk = tl_ld_main_apk(); if (apk) return apk; }
            }
            return buf;
        }
    }
    return path;
}

/* The reverse of tl_path_resolve: a host path the guest is shown (realpath, getcwd, a
 * symlink's target, /proc/self/fd) in guest terms, so the two directions agree and a
 * file manager never sees the container's own layout. A path under none of the mapped
 * roots passes through unchanged (and reports unmatched, for getcwd). */
static const char *guest_path_impl(const char *host, char *buf, size_t n, bool *matched)
{
    if (matched) *matched = false;
    if (!host) return host;
    char norm[1024], ddn[1024];
    if (!strncmp(host, "/private/var/", 13)) { snprintf(norm, sizeof(norm), "%s", host + 8); host = norm; }
    const char *dd = tl_data_dir();
    if (!strncmp(dd, "/private/var/", 13)) { snprintf(ddn, sizeof(ddn), "%s", dd + 8); dd = ddn; }
    size_t dl = strlen(dd);
    if (!strncmp(host, dd, dl) && (host[dl] == 0 || host[dl] == '/')) {
        const char *rest = host + dl;
        if (matched) *matched = true;
        if (!strncmp(rest, "/cache/local-tmp", 16) && (rest[16] == 0 || rest[16] == '/')) { snprintf(buf, n, "/data/local/tmp%s", rest + 16); return buf; }
        if (!strncmp(rest, "/sdcard", 7) && (rest[7] == 0 || rest[7] == '/')) { snprintf(buf, n, "/storage/emulated/0%s", rest + 7); return buf; }
        snprintf(buf, n, "/data/data/%s%s", g_proc_name, rest);
        return buf;
    }
    if (g_shared_storage[0]) {
        size_t sl = strlen(g_shared_storage);
        if (!strncmp(host, g_shared_storage, sl) && (host[sl] == 0 || host[sl] == '/')) {
            if (matched) *matched = true;
            snprintf(buf, n, "/storage/emulated/0%s", host + sl);
            return buf;
        }
    }
    {
        const char *apps = strstr(dd, "/Apps/");
        if (apps) {
            size_t al = (size_t)(apps - dd) + 5;   /* through "/Apps" */
            if (!strncmp(host, dd, al) && (host[al] == 0 || host[al] == '/')) {
                if (matched) *matched = true;
                snprintf(buf, n, "/data/app%s", host + al);
                return buf;
            }
        }
    }
    if (g_cacerts[0]) {
        size_t cl = strlen(g_cacerts);
        if (!strncmp(host, g_cacerts, cl) && (host[cl] == 0 || host[cl] == '/')) {
            if (matched) *matched = true;
            snprintf(buf, n, "/system/etc/security/cacerts%s", host + cl);
            return buf;
        }
    }
    if (g_sysfonts[0]) {
        size_t fl = strlen(g_sysfonts);
        if (!strncmp(host, g_sysfonts, fl) && (host[fl] == 0 || host[fl] == '/')) {
            const char *rest = host + fl;
            if (matched) *matched = true;
            if (!strncmp(rest, "/fonts", 6)) { snprintf(buf, n, "/system/fonts%s", rest + 6); return buf; }
            if (!strncmp(rest, "/etc", 4)) { snprintf(buf, n, "/system/etc%s", rest + 4); return buf; }
            snprintf(buf, n, "/system%s", rest);
            return buf;
        }
    }
    if (g_extrafonts[0]) {
        size_t el = strlen(g_extrafonts);
        if (!strncmp(host, g_extrafonts, el) && (host[el] == 0 || host[el] == '/')) {
            if (matched) *matched = true;
            snprintf(buf, n, "/system/fonts%s", host + el);
            return buf;
        }
    }
    snprintf(buf, n, "%s", host);
    return buf;
}
const char *tl_guest_path(const char *host, char *buf, size_t n) { return guest_path_impl(host, buf, n, NULL); }


/* ------------------------------------------------------------ virtual files */

/*
 * A file that is really a stretch of another: Unreal Engine games keep their data in an OBB, which a repackaged APK may carry inside itself (ARK's is 2 GB
 * stored in the APK). It is shown to the game under its usual name, and reads go to the right place in the APK, so nothing is unpacked. Matching is by file name.
 */
typedef struct { char name[160]; char host[1024]; uint64_t off, size; } vfile;
/* A virtual file's state is shared by every fd dup()ed from it, as the file offset is: a dup that lost the
 * mapping would read the host file (the APK) from its start instead of the entry. */
typedef struct { uint64_t off, size, pos; int refs; } vfd;
static vfile g_vfiles[8];
static int g_nvfiles;
static vfd *g_vfd[4096];

static void vfd_attach(int fd, uint64_t off, uint64_t size)
{
    if (fd < 0 || fd >= 4096) return;
    vfd *v = calloc(1, sizeof(*v));
    if (!v) return;
    v->off = off; v->size = size; v->refs = 1;
    g_vfd[fd] = v;
}
static void vfd_release(int fd)
{
    if (fd < 0 || fd >= 4096 || !g_vfd[fd]) return;
    if (--g_vfd[fd]->refs <= 0) free(g_vfd[fd]);
    g_vfd[fd] = NULL;
}
static void vfd_dup_to(int from, int to)
{
    if (from < 0 || from >= 4096 || to < 0 || to >= 4096 || from == to) return;
    vfd_release(to);
    if (g_vfd[from]) { g_vfd[from]->refs++; g_vfd[to] = g_vfd[from]; }
}

void tl_vfile_add(const char *guest_name, const char *host_path, uint64_t off, uint64_t size)
{
    if (g_nvfiles >= 8) return;
    snprintf(g_vfiles[g_nvfiles].name, sizeof(g_vfiles[0].name), "%s", guest_name);
    snprintf(g_vfiles[g_nvfiles].host, sizeof(g_vfiles[0].host), "%s", host_path);
    g_vfiles[g_nvfiles].off = off; g_vfiles[g_nvfiles].size = size;
    g_nvfiles++;
}

static const vfile *vfile_find(const char *path)
{
    if (!g_nvfiles || !path) return NULL;
    const char *base = strrchr(path, '/');
    base = base ? base + 1 : path;
    for (int i = 0; i < g_nvfiles; i++) if (!strcmp(base, g_vfiles[i].name)) return &g_vfiles[i];
    return NULL;
}
static bool vfd_is(int fd) { return fd >= 0 && fd < 4096 && g_vfd[fd] != NULL; }

static void ftrace_open_jar(const char *path, int fd)
{
    static int tr = -1;
    if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0;
    if (tr) tl_log_line("file: open(%s) -> %d (inside the APK)", path, fd);
}

/* ------------------------------------------------------------ files inside an APK */

/*
 * "jar:file:///data/app/.../base.apk!/assets/aa/Android/catalog.json": how Java's JarURLConnection, and Unity's Addressables
 * after it, name a file inside the APK. On a phone the platform reads those; here the guest hands such a path straight to
 * stat() and open(), sometimes with its current directory glued in front. So: a stored entry is served in place, as a stretch
 * of the APK (the virtual-file machinery above), and a compressed one is inflated once into the data folder and opened from
 * there. Subway Surfers keeps its whole Addressables catalogue -- its sounds among it -- behind paths like these.
 */
typedef struct { bool found, dir; char apk[1024]; uint64_t off, size; uint16_t method; char entry[512]; } jar_entry;
static pthread_mutex_t g_jar_lock = PTHREAD_MUTEX_INITIALIZER;
static tl_zip g_jar_zip;
static char g_jar_apk[1024];

static bool jar_lookup(const char *p, jar_entry *out);
/* The native library folder holds an empty stand-in for each library the APKs carry (so File.exists() and findLibrary() find
 * them); opened or looked at, one is the APK's entry -- Unity copies its symbol file (libil2cpp.usym.so) out of there. */
static bool lib_standin(const char *p, jar_entry *out)
{
    const char *dd = tl_data_dir();
    /* iOS names the app's container both /var/mobile/... and /private/var/mobile/... (realpath, Qt's plugin scan): either is it */
    if (dd && !strncmp(p, "/private/var/", 13) && !strncmp(dd, "/var/", 5)) p += 8;
    else if (dd && !strncmp(p, "/var/", 5) && !strncmp(dd, "/private/var/", 13)) dd += 8;
    size_t dl = dd ? strlen(dd) : 0;
    if (!dl || strncmp(p, dd, dl) || strncmp(p + dl, "/lib/", 5) || strchr(p + dl + 5, '/')) return false;
    const char *name = p + dl + 5;
    size_t nl = strlen(name);
    if (nl < 4 || strcmp(name + nl - 3, ".so")) return false;
    struct stat st;
    if (stat(p, &st) != 0 || st.st_size != 0) return false;
    const char *tl_ld_lib_apk(const char *name);
    const char *apk = tl_ld_lib_apk(name);
    if (!apk) return false;
    char jar[1400]; snprintf(jar, sizeof(jar), "jar:file://%s!/lib/arm64-v8a/%s", apk, name);
    return jar_lookup(jar, out) && out->found;
}
static bool jar_lookup(const char *p, jar_entry *out)
{
    if (p && p[0] == '/' && lib_standin(p, out)) return true;
    memset(out, 0, sizeof(*out));
    const char *q = p ? strstr(p, "jar:file:") : NULL;
    if (!q) return false;
    q += 9;
    while (q[0] == '/' && q[1] == '/') q++;
    const char *bang = strstr(q, "!/");
    if (!bang || (size_t)(bang - q) >= sizeof(out->apk)) return true;          /* a jar path, but not one that names an entry */
    size_t n = 0;
    for (const char *c = q; c < bang && n + 1 < sizeof(out->apk); c++) {        /* percent-decoding, as a URL needs */
        if (c[0] == '%' && c + 2 < bang && isxdigit((unsigned char)c[1]) && isxdigit((unsigned char)c[2])) {
            char hex[3] = { c[1], c[2], 0 }; out->apk[n++] = (char)strtol(hex, NULL, 16); c += 2;
        } else out->apk[n++] = *c;
    }
    out->apk[n] = 0;
    snprintf(out->entry, sizeof(out->entry), "%s", bang + 2);
    pthread_mutex_lock(&g_jar_lock);
    if (strcmp(g_jar_apk, out->apk) != 0) {
        if (g_jar_apk[0]) tl_zip_close(&g_jar_zip);
        g_jar_apk[0] = 0;
        char err[160];
        if (tl_zip_open(&g_jar_zip, out->apk, err, sizeof(err))) snprintf(g_jar_apk, sizeof(g_jar_apk), "%s", out->apk);
    }
    const tl_zip_entry *e = g_jar_apk[0] ? tl_zip_find(&g_jar_zip, out->entry) : NULL;
    if (e && e->local_offset + 30 <= g_jar_zip.size) {
        const uint8_t *l = g_jar_zip.map + e->local_offset;
        uint64_t data = e->local_offset + 30ull + (uint64_t)(l[26] | (l[27] << 8)) + (uint64_t)(l[28] | (l[29] << 8));
        out->found = true; out->off = data; out->size = e->usize; out->method = e->method;
    } else if (g_jar_apk[0]) {
        /* No entry by that name: a folder, if any entry lies under it (zips seldom list folders themselves). */
        size_t len = strlen(out->entry);
        while (len && out->entry[len - 1] == '/') out->entry[--len] = 0;
        for (size_t i = 0; len && i < g_jar_zip.count; i++) {
            const char *name = g_jar_zip.entries[i].name;
            if (!strncmp(name, out->entry, len) && name[len] == '/') { out->found = out->dir = true; break; }
        }
    }
    pthread_mutex_unlock(&g_jar_lock);
    return true;
}

/* A compressed entry, inflated once into <data>/.jar-cache: the path to open instead, or NULL. */
static const char *jar_inflated(const jar_entry *j, char *buf, size_t n)
{
    char name[512]; size_t k = 0;
    for (const char *c = j->entry; *c && k + 1 < sizeof(name); c++) name[k++] = (*c == '/') ? '_' : *c;
    name[k] = 0;
    char dir[1100];
    snprintf(dir, sizeof(dir), "%s/.jar-cache", tl_data_dir());
    mkdir(dir, 0755);
    snprintf(buf, n, "%s/%s", dir, name);
    struct stat st;
    if (stat(buf, &st) == 0 && (uint64_t)st.st_size == j->size) return buf;
    pthread_mutex_lock(&g_jar_lock);
    const tl_zip_entry *e = tl_zip_find(&g_jar_zip, j->entry);
    const uint8_t *data = NULL; size_t len = 0; bool owned = false; char err[160];
    bool ok = e && tl_zip_data(&g_jar_zip, e, 1u << 30, &data, &len, &owned, err, sizeof(err));
    pthread_mutex_unlock(&g_jar_lock);
    if (!ok) return NULL;
    char tmp[1200];
    snprintf(tmp, sizeof(tmp), "%s.part", buf);
    FILE *f = fopen(tmp, "wb");
    bool wrote = f && fwrite(data, 1, len, f) == len;
    if (f) fclose(f);
    if (owned) free((void *)data);
    if (!wrote || rename(tmp, buf) != 0) { unlink(tmp); return NULL; }
    return buf;
}

/* ----------------------------------------------------------- open & friends */

/* Linux arm64 open flags -> Darwin. */
static int oflags_to_darwin(int f)
{
    int d = f & 3;                                       /* O_RDONLY / O_WRONLY / O_RDWR agree */
    if (f & 0x40)      d |= O_CREAT;
    if (f & 0x80)      d |= O_EXCL;
    if (f & 0x100)     d |= O_NOCTTY;
    if (f & 0x200)     d |= O_TRUNC;
    if (f & 0x400)     d |= O_APPEND;
    if (f & 0x800)     d |= O_NONBLOCK;
    if (f & 0x101000)  d |= O_SYNC;
    if (f & 0x4000)    d |= O_DIRECTORY;
    if (f & 0x8000)    d |= O_NOFOLLOW;
    if (f & 0x80000)   d |= O_CLOEXEC;
    return d;
}
static int oflags_from_darwin(int d)
{
    int f = d & 3;
    if (d & O_APPEND) f |= 0x400;
    if (d & O_NONBLOCK) f |= 0x800;
    return f;
}

/* --------------------------------------------------------- crash-safe saves */

/*
 * A game rewrites a save by opening it with O_TRUNC and writing it again, so for a moment the file is empty. iOS ends an app
 * whenever it likes (swiped away, out of memory, a crash in another thread), and an app ended in that moment keeps an empty
 * save. Minecraft Dungeons then waits forever on its title screen for an empty GlobalSave.sav it cannot read. So a file that
 * already has contents and lives in the game's own data is not truncated: the game writes a new file beside it, which takes
 * the old one's name when the game closes it. Ended halfway, the old save is still there, whole.
 */
static char *g_atomic[4096];                 /* fd -> the path the new file becomes on close */
static pthread_mutex_t g_atomic_lock = PTHREAD_MUTEX_INITIALIZER;

int tl_atomic_open(const char *real, int dflags, unsigned mode)
{
    if (!(dflags & O_TRUNC) || (dflags & O_ACCMODE) == O_RDONLY || (dflags & (O_APPEND | O_EXCL))) return -2;
    const char *data = tl_data_dir();
    size_t dn = strlen(data);
    if (strncmp(real, data, dn) || real[dn] != '/') return -2;
    struct stat st;
    if (stat(real, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size == 0) return -2;
    char tmp[1100];
    if (snprintf(tmp, sizeof(tmp), "%s.husk-new", real) >= (int)sizeof(tmp)) return -2;
    (void)mode;
    int fd = open(tmp, (dflags & ~O_EXCL) | O_CREAT | O_TRUNC, st.st_mode & 0777);
    if (fd < 0) return -2;                   /* the plain way, then */
    if (fd >= 4096) { close(fd); unlink(tmp); return -2; }
    pthread_mutex_lock(&g_atomic_lock);
    free(g_atomic[fd]);
    g_atomic[fd] = strdup(real);
    pthread_mutex_unlock(&g_atomic_lock);
    return fd;
}

/* A new file that will not be finished (it could not be opened as a stream): drop it, and the old one stays as it was. */
void tl_atomic_abandon(int fd)
{
    if (fd < 0 || fd >= 4096) return;
    pthread_mutex_lock(&g_atomic_lock);
    char *real = g_atomic[fd];
    g_atomic[fd] = NULL;
    pthread_mutex_unlock(&g_atomic_lock);
    if (!real) return;
    char tmp[1100];
    snprintf(tmp, sizeof(tmp), "%s.husk-new", real);
    unlink(tmp);
    free(real);
}

/* After fd was closed: give a new file the name of the one it replaces. */
void tl_atomic_closed(int fd)
{
    if (fd < 0 || fd >= 4096) return;
    pthread_mutex_lock(&g_atomic_lock);
    char *real = g_atomic[fd];
    g_atomic[fd] = NULL;
    pthread_mutex_unlock(&g_atomic_lock);
    if (!real) return;
    char tmp[1100];
    snprintf(tmp, sizeof(tmp), "%s.husk-new", real);
    if (rename(tmp, real) != 0) tl_log_line("file: could not put the new %s in place (%s)", real, strerror(errno));
    free(real);
}

/* A game's expansion file (Android/obb/<package>/main.<version>.<package>.obb) that is not there: said once, for the app's
 * diagnosis ("Missing game data") -- the store installs APKs and splits, not expansion files. */
void tl_note_missing_file(const char *path)
{
    static bool said;
    if (said || !path) return;
    const char *dot = strrchr(path, '.');
    if (strstr(path, "/obb/") && dot && !strcmp(dot, ".obb")) { said = true; tl_log_line("husk: the app's expansion file (OBB) is missing: %s", path); }
}
/* The native library directory holds empty stand-ins for the APK's libraries; one opened to be read gets the library's real
 * bytes first (host path). Not on a plain stat: Unity looks at libil2cpp's (100 MB) without reading it. */
static void fill_lib_standin(const char *real)
{
    /* the data folder as given, or as a path a guest made canonical (Qt's plugin loader; /var is /private/var on iOS) */
    static __thread char given[PATH_MAX], canon[PATH_MAX];
    const char *data = tl_data_dir();
    if (strcmp(given, data)) { snprintf(given, sizeof(given), "%s", data); if (!realpath(data, canon)) canon[0] = 0; }
    if (canon[0] && !strncmp(real, canon, strlen(canon)) && strncmp(real, data, strlen(data))) data = canon;
    size_t dl = strlen(data); const char *nm = strrchr(real, '/');
    if (!nm || strncmp(real, data, dl) || strncmp(real + dl, "/lib/", 5)) return;
    if (real + dl + 4 != nm && !(real + dl + 10 == nm && !strncmp(real + dl, "/lib/arm64/", 11))) return;
    if (strlen(nm) <= 4 || strcmp(nm + strlen(nm) - 3, ".so")) return;
    bool tl_ld_has_lib(const char *name); bool tl_ld_extract_lib(const char *name, const char *dest);
    if (!tl_ld_has_lib(nm + 1)) return;
    /* protectors stat and hash their own .so at startup: a 0-byte stand-in reads as a
       tampered library and the app aborts itself. Fill the canonical lib/<name> and,
       when the guest spelled it lib/arm64/<name>, that path too. */
    char dest[1400]; snprintf(dest, sizeof(dest), "%s/lib/%s", data, nm + 1);
    struct stat lst;
    if (stat(dest, &lst) != 0 || lst.st_size == 0) tl_ld_extract_lib(nm + 1, dest);
    if (strcmp(real, dest) && (stat(real, &lst) != 0 || lst.st_size == 0)) tl_ld_extract_lib(nm + 1, real);
}
/* The same for a name relative to a directory descriptor. */
static void fill_lib_standin_at(int dirfd, const char *name)
{
    char dir[PATH_MAX], full[PATH_MAX + 256];
    if (!name || name[0] == '/' || fcntl(dirfd, F_GETPATH, dir) != 0) return;
    snprintf(full, sizeof(full), "%s/%s", dir, name);
    fill_lib_standin(full);
}
static int b_open(const char *path, int flags, unsigned mode)
{
    if (husk_binder_is_path(path)) return husk_binder_open();
    char buf[1024]; static __thread char content[32768];
    jar_entry jar;
    if (jar_lookup(path, &jar)) {
        if (!jar.found || jar.dir || (flags & 3) != 0) { tl_set_guest_errno(jar.dir ? 21 : 2); ftrace_open_jar(path, -1); return -1; }
        int fd;
        if (jar.method == 0) {
            TL_ERRNO_BEGIN(); fd = open(jar.apk, O_RDONLY); TL_ERRNO_END();
            vfd_attach(fd, jar.off, jar.size);
        } else {
            char inflated[1200];
            const char *real = jar_inflated(&jar, inflated, sizeof(inflated));
            TL_ERRNO_BEGIN(); fd = real ? open(real, O_RDONLY) : -1; TL_ERRNO_END();
        }
        ftrace_open_jar(path, fd);
        return fd;
    }
    const char *real = tl_path_resolve(path, buf, sizeof(buf));
    if (real && (flags & 3) == 0) fill_lib_standin(real);
    if (strstr(path, "/auxv")) { int afd = tl_synth_open(path); if (afd >= 0) return afd; }   /* binary, not text */
    if (is_proc_leaf(path, "cmdline")) { int cfd = synth_file_n(g_proc_name, strlen(g_proc_name) + 1); if (cfd >= 0) return cfd; }   /* argv[0] NUL-terminated, as the kernel gives it */
    const char *s = synth_content(path, content, sizeof(content));
    if (s) {
        int fd = synth_file(s);
        if (fd < 0) tl_set_guest_errno(2);
        return fd;
    }
    const vfile *vf = (flags & 3) == 0 ? vfile_find(path) : NULL;
    if (vf) {
        TL_ERRNO_BEGIN();
        int fd = open(vf->host, O_RDONLY);
        int e = errno;
        TL_ERRNO_END();
        vfd_attach(fd, vf->off, vf->size);
        { static int tr = -1; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr) tl_log_line("file: open(%s) -> %d (virtual: %llu bytes at %llu of %s)%s", path, fd, (unsigned long long)vf->size, (unsigned long long)vf->off, vf->host, fd < 0 ? (e == ENOENT ? " ENOENT" : " error") : ""); }
        return fd;
    }
    TL_ERRNO_BEGIN();
    int fd = tl_atomic_open(real, oflags_to_darwin(flags), mode);
    if (fd == -2) fd = open(real, oflags_to_darwin(flags), mode);
    int e = errno;
    TL_ERRNO_END();
    { static int tr = -1; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr) tl_log_line("file: open(%s, %#x) -> %d%s", path, flags, fd, fd < 0 ? (e == ENOENT ? " ENOENT" : " error") : ""); }
    if (fd < 0 && e == ENOENT) tl_note_missing_file(path);
    return fd;
}
static int b___open_2(const char *path, int flags) { return b_open(path, flags, 0); }
static bool net_trace_fd(int fd);
/* eventfds are pipes whose read end is the descriptor the guest holds: writes to it go to the other end, and closing it closes both */
static int g_evfd_peer[1024];
void tl_eventfd_register(int rd, int wr) { if (rd >= 0 && rd < 1024) g_evfd_peer[rd] = wr + 1; }
static int evfd_peer(int fd) { return fd >= 0 && fd < 1024 ? g_evfd_peer[fd] - 1 : -1; }
static void dents_release(int fd);
static bool dents_seek(int fd, long off, int whence);
static int b_close(int fd) {
    dents_release(fd);
    if (husk_binder_is_fd(fd)) husk_binder_close(fd);
    if (evfd_peer(fd) >= 0) { close(evfd_peer(fd)); g_evfd_peer[fd] = 0; }
    vfd_release(fd);
    bool sock = net_trace_fd(fd);
    TL_ERRNO_BEGIN(); int r = close(fd); tl_atomic_closed(fd); TL_ERRNO_END();
    if (sock) tl_log_line("net: close(fd %d)", fd);
    return r;
}
/* close() as the guest calls it (for other shims that close on its behalf: fdsan's close_with_tag) */
int tl_guest_close(int fd) { return b_close(fd); }
static bool net_trace_fd(int fd)
{
    static int on = -1;
    if (on < 0) on = getenv("TL_NET_TRACE") ? 1 : 0;
    if (!on) return false;
    struct stat st;
    return fstat(fd, &st) == 0 && S_ISSOCK(st.st_mode);
}
static long b_read(int fd, void *p, size_t n)
{
    if (vfd_is(fd)) {
        vfd *v = g_vfd[fd];
        if (v->pos >= v->size) return 0;
        if (n > v->size - v->pos) n = (size_t)(v->size - v->pos);
        { static int tr = -1, said; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr && said++ < (tr > 1 ? 4000000 : 400)) tl_log_line("file: read(fd %d, %zu bytes at %llu of the virtual file)", fd, n, (unsigned long long)v->pos); }
        TL_ERRNO_BEGIN(); long r = pread(fd, p, n, (off_t)(v->off + v->pos)); TL_ERRNO_END();
        if (r > 0) v->pos += (uint64_t)r;
        return r;
    }
    TL_ERRNO_BEGIN(); long r = read(fd, p, n); int e = errno; TL_ERRNO_END();
    { static int tr = -1; if (tr < 0) tr = getenv("TL_TIMERFD_TRACE") ? 1 : 0;
      bool tl_timerfd_is(int fd);
      if (tr && tl_timerfd_is(fd)) { char nm[32] = ""; pthread_getname_np(pthread_self(), nm, sizeof(nm)); tl_log_line("timerfd[%s]: read fd %d -> %ld errno %d", nm, fd, r, r < 0 ? e : 0); } }
    if (net_trace_fd(fd)) tl_log_line("net: read(fd %d, %zu) -> %ld errno %d", fd, n, r, r < 0 ? e : 0);
    { static int tr = -1, said; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr && n == 32 && said++ < 20) tl_log_line("file: read(fd %d, 32) -> %ld errno %d", fd, r, r < 0 ? e : 0); }
    return r;
}
static long b___read_chk(int fd, void *p, size_t n, size_t bufsz)
{
    if (n > bufsz) { tl_log_line("bionic: __read_chk overflow"); abort(); }
    return b_read(fd, p, n);
}
static long b_write(int fd, const void *p, size_t n)
{
    if (evfd_peer(fd) >= 0) fd = evfd_peer(fd);
    if ((fd == 1 || fd == 2) && p && n > 0 && n < 2000) {
        static int said;
        if (said < 24) {
            char buf[2004];
            memcpy(buf, p, n); buf[n] = 0;
            for (size_t i = 0; i < n; i++) if ((unsigned char)buf[i] < 9) { buf[0] = 0; break; }
            if (buf[0]) { said++; tl_log_line("guest %s: %s", fd == 2 ? "stderr" : "stdout", buf); }
        }
    }
    TL_ERRNO_BEGIN(); long r = write(fd, p, n); int e = errno; TL_ERRNO_END();
    if (net_trace_fd(fd)) tl_log_line("net: write(fd %d, %zu) -> %ld errno %d", fd, n, r, r < 0 ? e : 0);
    return r;
}
/* eventfd's helpers, over the pipe an eventfd is here */
static int b_eventfd_write(int fd, uint64_t v) { return b_write(fd, &v, sizeof(v)) == (long)sizeof(v) ? 0 : -1; }
static int b_eventfd_read(int fd, uint64_t *v) { return b_read(fd, v, sizeof(*v)) == (long)sizeof(*v) ? 0 : -1; }
/* mount tables (libopenjdk's FileStore): there are none to list */
static void *b_setmntent(const char *path, const char *mode) { (void)path; (void)mode; tl_set_guest_errno(2); return NULL; }
static void *b_getmntent(void *f) { (void)f; return NULL; }
static void *b_getmntent_r(void *f, void *ent, char *buf, int n) { (void)f; (void)ent; (void)buf; (void)n; return NULL; }
static int b_endmntent(void *f) { (void)f; return 1; }
/* write() with the buffer's size checked first, as bionic's FORTIFY does */
static long b___write_chk(int fd, const void *p, size_t n, size_t bufsize) { if (n > bufsize) abort(); return b_write(fd, p, n); }
static long b_writev(int fd, const struct iovec *v, int n) { TL_ERRNO_BEGIN(); long r = writev(fd, v, n); TL_ERRNO_END(); return r; }
static long b_pread64(int fd, void *p, size_t n, long off)
{
    if (vfd_is(fd)) {
        const vfd *v = g_vfd[fd];
        if (off < 0) { tl_set_guest_errno(22); return -1; }
        if ((uint64_t)off >= v->size) return 0;
        if (n > v->size - (uint64_t)off) n = (size_t)(v->size - (uint64_t)off);
        { static int tr = -1, said; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr && said++ < (tr > 1 ? 4000000 : 400)) tl_log_line("file: pread(fd %d, %zu bytes at %ld of the virtual file)", fd, n, off); }
        off += (long)v->off;
    }
    TL_ERRNO_BEGIN(); long r = pread(fd, p, n, off); TL_ERRNO_END(); return r;
}
static long b_pwrite64(int fd, const void *p, size_t n, long off) { TL_ERRNO_BEGIN(); long r = pwrite(fd, p, n, off); TL_ERRNO_END(); return r; }
static long b___pwrite64_chk(int fd, const void *p, size_t n, long off, size_t bufsz)
{
    if (n > bufsz) { tl_log_line("bionic: __pwrite64_chk overflow"); abort(); }
    return b_pwrite64(fd, p, n, off);
}
static long b___pread64_chk(int fd, void *p, size_t n, long off, size_t bufsz)
{
    if (n > bufsz) { tl_log_line("bionic: __pread64_chk overflow"); abort(); }
    return b_pread64(fd, p, n, off);
}
static long b_lseek(int fd, long off, int whence)
{
    if (dents_seek(fd, off, whence)) return off;
    if (vfd_is(fd)) {
        vfd *v = g_vfd[fd];
        int64_t np = whence == 0 ? off : whence == 1 ? (int64_t)v->pos + off : (int64_t)v->size + off;
        if (np < 0) { tl_set_guest_errno(22); return -1; }
        v->pos = (uint64_t)np;
        return np;
    }
    TL_ERRNO_BEGIN(); long r = lseek(fd, off, whence); TL_ERRNO_END(); return r;
}
static int b_dup(int fd) { TL_ERRNO_BEGIN(); int r = dup(fd); TL_ERRNO_END(); if (r >= 0) vfd_dup_to(fd, r); return r; }
/* The host's stdin/stdout/stderr stay the host's: apps that send stdout/stderr to logcat dup2 a pipe over them (Waze), which
 * would swallow Husk's own log. The redirect is reported done; their pipe simply stays empty. */
static int b_dup2(int a, int b) { if (b >= 0 && b <= 2 && a != b) return b; TL_ERRNO_BEGIN(); int r = dup2(a, b); if (r >= 0 && a != b) tl_atomic_closed(b); TL_ERRNO_END(); if (r >= 0) vfd_dup_to(a, b); return r; }
static int b_pipe(int fds[2]) { TL_ERRNO_BEGIN(); int r = pipe(fds); TL_ERRNO_END(); return r; }
static int b_fsync(int fd) { TL_ERRNO_BEGIN(); int r = fsync(fd); TL_ERRNO_END(); return r; }
static int b_ftruncate(int fd, long n) { TL_ERRNO_BEGIN(); int r = ftruncate(fd, n); TL_ERRNO_END(); return r; }
static int b_truncate(const char *p, long n) { char b[1024]; TL_ERRNO_BEGIN(); int r = truncate(tl_path_resolve(p, b, sizeof(b)), n); TL_ERRNO_END(); return r; }
static int b_isatty(int fd) { int r = isatty(fd); if (!r) tl_set_guest_errno(25); return r; }
static int b_flock(int fd, int op) { TL_ERRNO_BEGIN(); int r = flock(fd, op); TL_ERRNO_END(); return r; }

#define PATH1(rt, name, call) \
    static rt b_##name(const char *p) { char b[1024]; TL_ERRNO_BEGIN(); rt r = call(tl_path_resolve(p, b, sizeof(b))); TL_ERRNO_END(); return r; }
PATH1(int, unlink, unlink)
PATH1(int, rmdir, rmdir)
static int b_mkdir(const char *p, unsigned mode) { char b[1024]; TL_ERRNO_BEGIN(); int r = mkdir(tl_path_resolve(p, b, sizeof(b)), (mode_t)mode); TL_ERRNO_END(); return r; }
/* FIFOs (Realm signals between its threads through one in its .realm.temp folder); other device nodes are refused, as for an app */
static int b_mkfifo(const char *p, unsigned mode) { char b[1024]; TL_ERRNO_BEGIN(); int r = mkfifo(tl_path_resolve(p, b, sizeof(b)), (mode_t)(mode & 0777)); TL_ERRNO_END(); return r; }
static int b_mknod(const char *p, unsigned mode, unsigned long dev)
{
    (void)dev;
    if ((mode & 0170000) == 0010000) return b_mkfifo(p, mode);
    tl_set_guest_errno(1 /* EPERM */); return -1;
}
static int b_mknodat(int dirfd, const char *p, unsigned mode, unsigned long dev)
{
    if (dirfd != -100 /* AT_FDCWD */ && p && p[0] != '/') { tl_set_guest_errno(95 /* EOPNOTSUPP */); return -1; }
    return b_mknod(p, mode, dev);
}
static int b_mkfifoat(int dirfd, const char *p, unsigned mode) { return b_mknodat(dirfd, p, (mode & 0777) | 0010000, 0); }
static bool proc_dir_kind(const char *p, int *fd_out);
/* TL_FILE_TRACE also says what is asked of the file system without opening anything: which paths a game probes for, and whether they are there. */
static void ftrace(const char *what, const char *path, int r, int e)
{
    static int tr = -1;
    if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0;
    if (tr) tl_log_line("file: %s(%s) -> %d%s", what, path ? path : "(null)", r, r < 0 ? (e == ENOENT ? " ENOENT" : " error") : "");
}
static int b_access(const char *p, int m) { char b[1024]; jar_entry jar; if (jar_lookup(p, &jar)) { if (!jar.found) { tl_set_guest_errno(2); return -1; } if (m & 2) { tl_set_guest_errno(13); return -1; } return 0; } if (vfile_find(p)) { if (m & 2) { tl_set_guest_errno(13); return -1; } return 0; }
    /* the made-up /proc files exist, as b_stat says (Mono's runtime exits with "Mono requires /proc to be mounted" without /proc/self/maps) */
    if (p && (!strncmp(p, "/proc/", 6) || !strncmp(p, "/sys/", 5))) { static __thread char c[65536]; int pfd = -1; if (proc_dir_kind(p, &pfd) || strstr(p, "/auxv") || synth_content(p, c, sizeof(c))) { if (m & 2) { tl_set_guest_errno(13); return -1; } return 0; } } TL_ERRNO_BEGIN(); int r = access(tl_path_resolve(p, b, sizeof(b)), m); int e = errno; TL_ERRNO_END(); ftrace("access", p, r, e); return r; }

/* access() in guest terms, for android.system.Os.access: the made-up /proc
 * files exist and are readable, everything else goes through path
 * translation to the host. Mode bits are Linux's, which Darwin shares
 * (F_OK 0, X_OK 1, W_OK 2, R_OK 4). */
int tl_guest_access(const char *p, int m)
{
    if (!p) return -1;
    if (!strncmp(p, "/proc/", 6) || !strncmp(p, "/sys/", 5)) {
        static __thread char c[65536];
        int pfd = -1;
        if (proc_dir_kind(p, &pfd) || strstr(p, "/auxv") || synth_content(p, c, sizeof(c)))
            return (m & 2) ? -1 : 0;
    }
    char b[1024];
    return access(tl_path_resolve(p, b, sizeof(b)), m);
}
static int b_chmod(const char *p, unsigned m) { char b[1024]; TL_ERRNO_BEGIN(); int r = chmod(tl_path_resolve(p, b, sizeof(b)), (mode_t)m); TL_ERRNO_END(); return r; }
static int b_fchmod(int fd, unsigned m) { TL_ERRNO_BEGIN(); int r = fchmod(fd, (mode_t)m); TL_ERRNO_END(); return r; }
static int b_link(const char *a, const char *b2) { char x[1024], y[1024]; TL_ERRNO_BEGIN(); int r = link(tl_path_resolve(a, x, sizeof(x)), tl_path_resolve(b2, y, sizeof(y))); TL_ERRNO_END(); return r; }
static int b_symlink(const char *a, const char *b2) { char x[1024], y[1024]; const char *t = (a && a[0] == '/') ? tl_path_resolve(a, x, sizeof(x)) : a; TL_ERRNO_BEGIN(); int r = symlink(t, tl_path_resolve(b2, y, sizeof(y))); TL_ERRNO_END(); return r; }
static bool is_proc_exe(const char *p) { return p && (!strcmp(p, "/proc/self/exe") || (!strncmp(p, "/proc/", 6) && strstr(p, "/exe") && strlen(strstr(p, "/exe")) == 4)); }
static long b_readlink(const char *p, char *buf, size_t n)
{
    /* An Android app's executable is the zygote's app_process. The host has no /proc, and code that sizes a string with the result (DXVK's
     * exe-name lookup) throws when it gets -1. */
    if (is_proc_exe(p)) {
        static const char exe[] = "/system/bin/app_process64";
        size_t l = strlen(exe) < n ? strlen(exe) : n;
        memcpy(buf, exe, l);
        return (long)l;
    }
    /* /proc/self/fd/<n>: where the descriptor points, in guest terms */
    {
        int fd = -1;
        if (proc_dir_kind(p, &fd) && fd >= 0) {
            char target[1024];
            if (fcntl(fd, F_GETPATH, target) == 0) {
                char guest[1200];
                tl_guest_path(target, guest, sizeof(guest));
                size_t l = strlen(guest) < n ? strlen(guest) : n;
                memcpy(buf, guest, l);
                return (long)l;
            }
            struct stat st;
            if (fstat(fd, &st) == 0) {
                char synth[64];
                snprintf(synth, sizeof(synth), S_ISSOCK(st.st_mode) ? "socket:[%d]" : "pipe:[%d]", 100000 + fd);
                size_t l = strlen(synth) < n ? strlen(synth) : n;
                memcpy(buf, synth, l);
                return (long)l;
            }
            tl_set_guest_errno(2);
            return -1;
        }
    }
    char b[1024], tmp[1024];
    TL_ERRNO_BEGIN(); long r = readlink(tl_path_resolve(p, b, sizeof(b)), tmp, sizeof(tmp) - 1); TL_ERRNO_END();
    if (r < 0) return r;
    tmp[r] = 0;
    const char *shown = tmp;
    char g[1024];
    if (tmp[0] == '/') shown = tl_guest_path(tmp, g, sizeof(g));   /* a link's target is shown in guest terms, as realpath shows it */
    size_t l = strlen(shown) < n ? strlen(shown) : n;
    memcpy(buf, shown, l);
    return (long)l;
}
static char *b_realpath(const char *p, char *out)
{
    if (is_proc_exe(p)) {
        static const char exe[] = "/system/bin/app_process64";
        if (out) { snprintf(out, 1024, "%s", exe); return out; }
        return strdup(exe);
    }
    char b[1024];
    TL_ERRNO_BEGIN(); char *r = realpath(tl_path_resolve(p, b, sizeof(b)), NULL); TL_ERRNO_END();
    if (!r) {
        /* a file Husk synthesizes (/proc, /sys) has no host path; its guest path is its real one */
        char c[8192];
        if (p && synth_content(p, c, sizeof(c))) {
            if (out) { snprintf(out, 1024, "%s", p); return out; }
            return strdup(p);
        }
        return NULL;
    }
    char g[1024];
    tl_guest_path(r, g, sizeof(g));
    free(r);
    if (out) { snprintf(out, 1024, "%s", g); return out; }
    return strdup(g);
}
static char *b_getcwd(char *buf, size_t n)
{
    char host[1024];
    TL_ERRNO_BEGIN(); char *r = getcwd(host, sizeof(host)); TL_ERRNO_END();
    if (!r) return NULL;
    char g[1024]; bool matched = false;
    guest_path_impl(host, g, sizeof(g), &matched);
    if (!matched) snprintf(g, sizeof(g), "/");   /* the host's cwd is the container's own; the guest's is the root */
    if (!buf) return strdup(g);
    if (strlen(g) >= n) { tl_set_guest_errno(34); return NULL; }   /* ERANGE */
    snprintf(buf, n, "%s", g);
    return buf;
}
static char *b___getcwd_chk(char *buf, size_t n, size_t bl) { (void)bl; return b_getcwd(buf, n); }
static int b_utimes(const char *p, const struct timeval tv[2]) { char b[1024]; TL_ERRNO_BEGIN(); int r = utimes(tl_path_resolve(p, b, sizeof(b)), tv); TL_ERRNO_END(); return r; }
static int b_utime(const char *p, const struct utimbuf *t) { char b[1024]; TL_ERRNO_BEGIN(); int r = utime(tl_path_resolve(p, b, sizeof(b)), t); TL_ERRNO_END(); return r; }
static int b_futimens(int fd, const struct timespec ts[2]) { TL_ERRNO_BEGIN(); int r = futimens(fd, ts); TL_ERRNO_END(); return r; }
static unsigned b___umask_chk(unsigned m) { return umask((mode_t)m); }

/* sendfile: Linux's (out, in, off*, count) emulated with read/write. */
static long b_sendfile(int out, int in, long *off, size_t count)
{
    char buf[16384]; long total = 0;
    while ((size_t)total < count) {
        size_t chunk = count - (size_t)total < sizeof(buf) ? count - (size_t)total : sizeof(buf);
        long n = off ? pread(in, buf, chunk, *off) : read(in, buf, chunk);
        if (n <= 0) break;
        long w = write(out, buf, (size_t)n);
        if (w <= 0) break;
        total += w;
        if (off) *off += w;
    }
    return total;
}

/* --- stat: bionic arm64's 128-byte layout --- */

typedef struct {
    uint64_t st_dev, st_ino; uint32_t st_mode, st_nlink, st_uid, st_gid; uint64_t st_rdev, pad1;
    int64_t st_size; int32_t st_blksize, pad2; int64_t st_blocks;
    int64_t atime, atime_ns, mtime, mtime_ns, ctime, ctime_ns; uint32_t unused4, unused5;
} guest_stat;

static void fill_stat(guest_stat *g, const struct stat *s)
{
    memset(g, 0, sizeof(*g));
    g->st_dev = (uint64_t)s->st_dev; g->st_ino = s->st_ino; g->st_mode = s->st_mode; g->st_nlink = s->st_nlink;
    g->st_uid = TL_APP_UID; g->st_gid = TL_APP_UID;   /* the app's files are the app's, as getuid and /proc/self/status agree */
    g->st_rdev = (uint64_t)s->st_rdev; g->st_size = s->st_size;
    g->st_blksize = s->st_blksize; g->st_blocks = s->st_blocks;
    g->atime = s->st_atimespec.tv_sec; g->atime_ns = s->st_atimespec.tv_nsec;
    g->mtime = s->st_mtimespec.tv_sec; g->mtime_ns = s->st_mtimespec.tv_nsec;
    g->ctime = s->st_ctimespec.tv_sec; g->ctime_ns = s->st_ctimespec.tv_nsec;
}
static int b_fstat(int fd, guest_stat *g);
#define fstat_guest_fd b_fstat
/* The system's files are root's; the app's are the app's (fill_stat's
 * default). A stat that disagreed with /proc/self/status's Uid would be
 * exactly the cross-surface contradiction environment checks look for. */
static bool path_is_system(const char *p)
{
    if (!p) return false;
    if (!strncmp(p, "/proc/self", 10)) return false;
    return !strncmp(p, "/system/", 8) || !strcmp(p, "/system") || !strncmp(p, "/apex/", 6) || !strncmp(p, "/vendor/", 8) ||
           !strncmp(p, "/proc/", 6) || !strncmp(p, "/sys/", 5) || !strncmp(p, "/dev/", 5) || !strncmp(p, "/data/app/", 10);
}
static int b_stat(const char *p, guest_stat *g)
{
    char b[1024], c[8192]; struct stat s;
    { int pfd = -1;
      if (proc_dir_kind(p, &pfd)) { memset(g, 0, sizeof(*g)); g->st_mode = (pfd >= 0 ? S_IFLNK | 0777 : S_IFDIR | 0555); g->st_nlink = 1; g->st_uid = TL_APP_UID; g->st_gid = TL_APP_UID; return 0; } }
    if (synth_content(p, c, sizeof(c))) { memset(g, 0, sizeof(*g)); g->st_mode = S_IFREG | 0444; g->st_nlink = 1; g->st_uid = path_is_system(p) ? 0 : TL_APP_UID; g->st_gid = g->st_uid; return 0; }
    jar_entry jar;
    if (jar_lookup(p, &jar)) {
        ftrace("stat", p, jar.found ? 0 : -1, jar.found ? 0 : ENOENT);
        if (!jar.found || stat(jar.apk, &s) != 0) { tl_set_guest_errno(2); return -1; }
        fill_stat(g, &s);
        if (jar.dir) { g->st_mode = S_IFDIR | 0555; g->st_size = 4096; g->st_blocks = 8; }
        else { g->st_size = (int64_t)jar.size; g->st_mode = S_IFREG | 0444; g->st_blocks = (int64_t)((jar.size + 511) / 512); }
        return 0;
    }
    const vfile *vf = vfile_find(p);
    if (vf) {
        TL_ERRNO_BEGIN(); int vr = stat(vf->host, &s); int ve = errno; TL_ERRNO_END();
        ftrace("stat", p, vr, ve);
        if (vr == 0) { fill_stat(g, &s); g->st_size = (int64_t)vf->size; g->st_mode = S_IFREG | 0444; }
        return vr;
    }
    { const char *rp = tl_path_resolve(p, b, sizeof(b)); fill_lib_standin(rp); TL_ERRNO_BEGIN(); int r = stat(rp, &s); int e = errno; TL_ERRNO_END();
    ftrace("stat", p, r, e);
    if (r != 0 && e == ENOENT) tl_note_missing_file(p);
    if (r == 0) { fill_stat(g, &s); if (path_is_system(p)) { g->st_uid = 0; g->st_gid = 0; } }
    return r; }
}
static int b_lstat(const char *p, guest_stat *g)
{
    char b[1024]; struct stat s;
    if (p && strstr(p, "jar:file:")) return b_stat(p, g);
    /* /proc/self/exe is a link (to app_process64, as readlink says): Dart finds its own executable through it, and its code assumes a link */
    if (is_proc_exe(p)) {
        memset(g, 0, sizeof(*g));
        g->st_mode = S_IFLNK | 0777; g->st_nlink = 1; g->st_size = 25;
        return 0;
    }
    { int pfd = -1;
      if (proc_dir_kind(p, &pfd)) { memset(g, 0, sizeof(*g)); g->st_mode = (pfd >= 0 ? S_IFLNK | 0777 : S_IFDIR | 0555); g->st_nlink = 1; g->st_uid = TL_APP_UID; g->st_gid = TL_APP_UID; return 0; } }
    { const char *rp = tl_path_resolve(p, b, sizeof(b)); fill_lib_standin(rp); TL_ERRNO_BEGIN(); int r = lstat(rp, &s); TL_ERRNO_END();
    if (r == 0) fill_stat(g, &s);
    return r; }
}
/* fstatat: Android's AT_FDCWD is -100 and AT_SYMLINK_NOFOLLOW is 0x100 (macOS: -2 and 0x20). */
static int b_fstatat(int dirfd, const char *p, guest_stat *g, int flags)
{
    if (!p[0] && (flags & 0x1000 /* AT_EMPTY_PATH */)) return fstat_guest_fd(dirfd, g);
    if (p[0] == '/' || dirfd == -100) return (flags & 0x100) ? b_lstat(p, g) : b_stat(p, g);
    struct stat s;
    fill_lib_standin_at(dirfd, p);     /* .NET for Android sizes its assembly store this way before mapping it */
    TL_ERRNO_BEGIN(); int r = fstatat(dirfd, p, &s, (flags & 0x100) ? AT_SYMLINK_NOFOLLOW : 0); TL_ERRNO_END();
    if (r == 0) fill_stat(g, &s);
    return r;
}
static int b_fstat(int fd, guest_stat *g)
{
    struct stat s;
    TL_ERRNO_BEGIN(); int r = fstat(fd, &s); TL_ERRNO_END();
    if (r == 0) { fill_stat(g, &s); if (vfd_is(fd)) g->st_size = (int64_t)g_vfd[fd]->size; }
    return r;
}

typedef struct { int64_t f_type, f_bsize, f_blocks, f_bfree, f_bavail, f_files, f_ffree; int32_t fsid[2]; int64_t f_namelen, f_frsize, f_flags, spare[4]; } guest_statfs;
static int b_statfs(const char *p, guest_statfs *g)
{
    char b[1024]; struct statfs s;
    TL_ERRNO_BEGIN(); int r = statfs(tl_path_resolve(p, b, sizeof(b)), &s); TL_ERRNO_END();
    if (r == 0) {
        memset(g, 0, sizeof(*g));
        g->f_type = 0xEF53; g->f_bsize = s.f_bsize; g->f_blocks = s.f_blocks; g->f_bfree = s.f_bfree;
        g->f_bavail = s.f_bavail; g->f_files = s.f_files; g->f_ffree = s.f_ffree; g->f_namelen = 255; g->f_frsize = s.f_bsize;
    }
    return r;
}

static int b_fstatfs(int fd, guest_statfs *g)
{
    struct statfs s;
    TL_ERRNO_BEGIN(); int r = fstatfs(fd, &s); TL_ERRNO_END();
    if (r == 0) {
        memset(g, 0, sizeof(*g));
        g->f_type = 0xEF53; g->f_bsize = s.f_bsize; g->f_blocks = s.f_blocks; g->f_bfree = s.f_bfree;
        g->f_bavail = s.f_bavail; g->f_files = s.f_files; g->f_ffree = s.f_ffree; g->f_namelen = 255; g->f_frsize = s.f_bsize;
    }
    return r;
}

/* fcntl / ioctl */
typedef struct { int16_t l_type, l_whence; int pad; int64_t l_start, l_len; int32_t l_pid; } guest_flock;

static int b_fcntl(int fd, int cmd, long arg)
{
    int r;
    TL_ERRNO_BEGIN();
    switch (cmd) {
    case 0:    r = fcntl(fd, F_DUPFD, (int)arg); break;
    case 1:    r = fcntl(fd, F_GETFD); break;
    case 2:    r = fcntl(fd, F_SETFD, (int)arg); break;
    case 3:    r = fcntl(fd, F_GETFL); if (r >= 0) r = oflags_from_darwin(r); break;
    case 4:    r = fcntl(fd, F_SETFL, oflags_to_darwin((int)arg) & ~3); break;
    case 1030: r = fcntl(fd, F_DUPFD_CLOEXEC, (int)arg); break;
    case 5: case 6: case 7: {                               /* F_GETLK, F_SETLK, F_SETLKW */
        guest_flock *g = (guest_flock *)arg;
        struct flock f = { .l_start = g->l_start, .l_len = g->l_len, .l_pid = g->l_pid,
                           .l_type = g->l_type == 0 ? F_RDLCK : g->l_type == 1 ? F_WRLCK : F_UNLCK, .l_whence = g->l_whence };
        r = fcntl(fd, cmd == 5 ? F_GETLK : cmd == 6 ? F_SETLK : F_SETLKW, &f);
        if (cmd == 5 && r == 0) { g->l_type = f.l_type == F_RDLCK ? 0 : f.l_type == F_WRLCK ? 1 : 2; g->l_pid = f.l_pid; }
        break;
    }
    default: errno = EINVAL; r = -1; break;
    }
    TL_ERRNO_END();
    if (r >= 0 && (cmd == 0 || cmd == 1030)) vfd_dup_to(fd, r);
    return r;
}

/* Linux's network-interface ioctls (struct ifreq: a 16-byte name, then the answer), answered from getifaddrs: libcore's
 * NetworkInterface asks for flags and MTU (an FTP server listing its addresses failed on ENOTTY). Darwin's ifreq numbers and
 * flag bits differ; a hardware address is the fixed 02:00:00:00:00:00 Android has given apps since 6.0. */
static int ifreq_ioctl(int fd, unsigned long req, uint8_t *ifr)
{
    char name[IFNAMSIZ + 1]; memcpy(name, ifr, 16); name[16] = 0;
    if (req == 0x8933) { unsigned i = if_nametoindex(name); if (!i) { tl_set_guest_errno(19); return -1; } memcpy(ifr + 16, &i, 4); return 0; }   /* SIOCGIFINDEX */
    if (req == 0x8921) {                                                                                                  /* SIOCGIFMTU */
        struct ifreq q; memset(&q, 0, sizeof(q)); snprintf(q.ifr_name, sizeof(q.ifr_name), "%s", name);
        int r = ioctl(fd, SIOCGIFMTU, &q);
        if (r != 0) { TL_ERRNO_END(); return -1; }
        int mtu = q.ifr_mtu; memcpy(ifr + 16, &mtu, 4); return 0;
    }
    struct ifaddrs *all = NULL, *a;
    if (getifaddrs(&all) != 0) { TL_ERRNO_END(); return -1; }
    int r = -1, err = 19;                                                                                                 /* ENODEV */
    for (a = all; a; a = a->ifa_next) {
        if (strcmp(a->ifa_name, name)) continue;
        if (req == 0x8913) {                                                                                              /* SIOCGIFFLAGS */
            unsigned f = a->ifa_flags, g = f & 0xff;              /* UP .. NOARP: the same bits */
            if (f & IFF_PROMISC) g |= 0x100; if (f & IFF_ALLMULTI) g |= 0x200; if (f & IFF_MULTICAST) g |= 0x1000;
            uint16_t v = (uint16_t)g; memcpy(ifr + 16, &v, 2); r = 0; break;
        }
        if (req == 0x8927) { uint16_t fam = 1; memcpy(ifr + 16, &fam, 2); memset(ifr + 18, 0, 14); ifr[18] = 0x02; r = 0; break; }   /* SIOCGIFHWADDR */
        if (!a->ifa_addr || a->ifa_addr->sa_family != AF_INET) continue;
        const struct sockaddr *sa = req == 0x8915 ? a->ifa_addr : req == 0x891b ? a->ifa_netmask : (req == 0x8919 || req == 0x8917) ? a->ifa_dstaddr : NULL;
        if (!sa) { err = 99; continue; }                                                                                  /* EADDRNOTAVAIL */
        const struct sockaddr_in *in = (const struct sockaddr_in *)sa;
        uint16_t fam = 2; memset(ifr + 16, 0, 16); memcpy(ifr + 16, &fam, 2); memcpy(ifr + 20, &in->sin_addr, 4); r = 0; break;  /* SIOCGIFADDR/NETMASK/BRDADDR/DSTADDR */
    }
    freeifaddrs(all);
    if (r != 0) tl_set_guest_errno(err);
    return r;
}

static int b_ioctl(int fd, unsigned long req, long arg)
{
    if (husk_binder_is_fd(fd)) {
        TL_ERRNO_BEGIN();
        int r = husk_binder_ioctl(fd, req, (void *)arg);
        TL_ERRNO_END();
        return r;
    }
    if (req == 0x541B) { int n = 0; int r = ioctl(fd, FIONREAD, &n); if (r == 0) *(int *)arg = n; else TL_ERRNO_END(); return r; }  /* FIONREAD */
    if (req == 0x5421) { int on = *(int *)arg; int fl = fcntl(fd, F_GETFL); fcntl(fd, F_SETFL, on ? fl | O_NONBLOCK : fl & ~O_NONBLOCK); return 0; }   /* FIONBIO */
    if (arg && (req == 0x8913 || req == 0x8915 || req == 0x8917 || req == 0x8919 || req == 0x891b || req == 0x8921 || req == 0x8927 || req == 0x8933))
        return ifreq_ioctl(fd, req, (uint8_t *)arg);
    tl_set_guest_errno(25);                                                                                                                    /* ENOTTY */
    return -1;
}

/* ------------------------------------------------------------ directories */

typedef struct { uint64_t d_ino; int64_t d_off; uint16_t d_reclen; uint8_t d_type; char d_name[256]; } guest_dirent;
typedef struct { DIR *dir; guest_dirent ent; char **names; uint8_t *types; size_t n, pos; } guest_dir;

/* A folder inside an APK ("jar:file:///.../base.apk!/assets"), listed from the zip: what is directly in it, files and folders.
 * Unity 6 lists its StreamingAssets this way through System.IO (Wordscapes boots from it). */
static guest_dir *jar_opendir(const char *p)
{
    jar_entry j;
    if (!jar_lookup(p, &j) || !j.found || !j.dir) return NULL;
    guest_dir *g = calloc(1, sizeof(*g));
    size_t cap = 0, len = strlen(j.entry);
    pthread_mutex_lock(&g_jar_lock);
    for (size_t i = 0; i < g_jar_zip.count; i++) {
        const char *name = g_jar_zip.entries[i].name;
        if (strncmp(name, j.entry, len) || name[len] != '/' || !name[len + 1]) continue;
        const char *rest = name + len + 1, *slash = strchr(rest, '/');
        size_t nl = slash ? (size_t)(slash - rest) : strlen(rest);
        if (!nl) continue;
        bool seen = false;
        for (size_t k = 0; k < g->n && !seen; k++) seen = strlen(g->names[k]) == nl && !strncmp(g->names[k], rest, nl);
        if (seen) continue;
        if (g->n == cap) { cap = cap ? cap * 2 : 32; g->names = realloc(g->names, cap * sizeof(char *)); g->types = realloc(g->types, cap); }
        g->names[g->n] = strndup(rest, nl);
        g->types[g->n] = slash ? DT_DIR : DT_REG;
        g->n++;
    }
    pthread_mutex_unlock(&g_jar_lock);
    return g;
}

/* /proc/self/fd and /proc/self/task, made up from the host's own descriptors
 * and the thread registry: environment checks walk both (libmtprotect reads
 * /proc/self/fd/%d), and an ENOENT here reads as "not a real process". */
static bool proc_dir_kind(const char *p, int *fd_out)
{
    if (!p) return false;
    const char *rest = NULL;
    if (!strncmp(p, "/proc/self/", 11)) rest = p + 11;
    else if (!strncmp(p, "/proc/", 6) && isdigit((unsigned char)p[6])) {
        const char *q = p + 6;
        while (isdigit((unsigned char)*q)) q++;
        if (*q == '/') rest = q + 1;
    }
    if (!rest) return false;
    if (fd_out) *fd_out = -1;
    if (!strcmp(rest, "fd") || !strcmp(rest, "task")) return true;
    if (fd_out && !strncmp(rest, "fd/", 3) && isdigit((unsigned char)rest[3])) { *fd_out = atoi(rest + 3); return true; }
    return false;
}
static guest_dir *proc_opendir(const char *p)
{
    int one = -1;
    if (!proc_dir_kind(p, &one) || one >= 0) return NULL;
    bool task = strstr(p, "/task") != NULL;
    guest_dir *g = calloc(1, sizeof(*g));
    size_t cap = 0;
    if (task) {
        int tids[520];
        int nt = tl_thread_tids(tids, 520);
        for (int i = 0; i < nt; i++) {
            if (g->n == cap) { cap = cap ? cap * 2 : 32; g->names = realloc(g->names, cap * sizeof(char *)); g->types = realloc(g->types, cap); }
            char nm[16]; snprintf(nm, sizeof(nm), "%d", tids[i]);
            g->names[g->n] = strdup(nm); g->types[g->n] = DT_DIR; g->n++;
        }
    } else {
        for (int fd = 0; fd < 1024; fd++) {
            if (fcntl(fd, F_GETFD) < 0) continue;
            if (g->n == cap) { cap = cap ? cap * 2 : 32; g->names = realloc(g->names, cap * sizeof(char *)); g->types = realloc(g->types, cap); }
            char nm[16]; snprintf(nm, sizeof(nm), "%d", fd);
            g->names[g->n] = strdup(nm); g->types[g->n] = DT_LNK; g->n++;
        }
    }
    return g;
}

static void *b_opendir(const char *p)
{
    if (p && strstr(p, "jar:file:")) { guest_dir *jd = jar_opendir(p); ftrace("opendir", p, jd ? 0 : -1, jd ? 0 : ENOENT); if (!jd) tl_set_guest_errno(2); return jd; }
    if (p && (!strncmp(p, "/proc/", 6))) { guest_dir *pd = proc_opendir(p); if (pd) { ftrace("opendir", p, 0, 0); return pd; } }
    char b[1024];
    TL_ERRNO_BEGIN(); DIR *d = opendir(tl_path_resolve(p, b, sizeof(b))); int e = errno; TL_ERRNO_END();
    ftrace("opendir", p, d ? 0 : -1, e);
    if (!d) return NULL;
    guest_dir *g = calloc(1, sizeof(*g));
    g->dir = d;
    return g;
}
static void *b_fdopendir(int fd)
{
    TL_ERRNO_BEGIN(); DIR *d = fdopendir(fd); int e = errno; TL_ERRNO_END();
    ftrace("fdopendir", "", d ? 0 : -1, e);
    if (!d) return NULL;
    guest_dir *g = calloc(1, sizeof(*g));
    g->dir = d;
    return g;
}
static int b_dirfd(void *dp) { guest_dir *g = dp; if (!g->dir) { tl_set_guest_errno(95); return -1; } return dirfd(g->dir); }
static void b_rewinddir(void *dp) { guest_dir *g = dp; if (g->dir) rewinddir(g->dir); else g->pos = 0; }
static void *b_readdir(void *dp)
{
    guest_dir *g = dp;
    if (!g->dir) {
        if (g->pos >= g->n) return NULL;
        g->ent.d_ino = g->pos + 1; g->ent.d_off = (int64_t)g->pos + 1; g->ent.d_reclen = sizeof(guest_dirent); g->ent.d_type = g->types[g->pos];
        snprintf(g->ent.d_name, sizeof(g->ent.d_name), "%s", g->names[g->pos]);
        g->pos++;
        return &g->ent;
    }
    TL_ERRNO_BEGIN(); struct dirent *e = readdir(g->dir); TL_ERRNO_END();
    if (!e) return NULL;
    g->ent.d_ino = e->d_ino; g->ent.d_off = 0; g->ent.d_reclen = sizeof(guest_dirent); g->ent.d_type = e->d_type;
    snprintf(g->ent.d_name, sizeof(g->ent.d_name), "%s", e->d_name);
    return &g->ent;
}
static int b_readdir_r(void *dp, guest_dirent *entry, guest_dirent **result)
{
    guest_dirent *e = b_readdir(dp);
    if (!e) { if (result) *result = NULL; return 0; }
    *entry = *e;
    if (result) *result = entry;
    return 0;
}

/* The gz file family: gzopen crosses the path boundary, the rest work on the opaque host
 * gzFile gzopen/gzdopen hand back, so they are the host's own. */
/* Darwin zlib has no *64 names; off_t is 64-bit on arm64, so the plain calls are the 64-bit ones. */
static long long b_gzseek64(gzFile file, long long offset, int whence) { return gzseek(file, (off_t)offset, whence); }
static long long b_gztell64(gzFile file) { return gztell(file); }
static long long b_gzoffset64(gzFile file) { return gzoffset(file); }
static void *b_gzopen(const char *path, const char *mode)
{
    char b[1024];
    TL_ERRNO_BEGIN(); void *f = gzopen(tl_path_resolve(path, b, sizeof(b)), mode); TL_ERRNO_END();
    return f;
}
static int b_closedir(void *dp) { guest_dir *g = dp; int r = g->dir ? closedir(g->dir) : 0; for (size_t i = 0; i < g->n; i++) free(g->names[i]); free(g->names); free(g->types); free(g); return r; }

/* scandir: the entries of a directory, optionally filtered and sorted by functions of the guest's own (the same ISA, so they are called directly). */
static int b_alphasort(const guest_dirent **a, const guest_dirent **b) { return strcoll((*a)->d_name, (*b)->d_name); }
static int b_scandir(const char *path, guest_dirent ***list, int (*filter)(const guest_dirent *), int (*cmp)(const guest_dirent **, const guest_dirent **))
{
    char b[1024];
    TL_ERRNO_BEGIN(); DIR *d = opendir(tl_path_resolve(path, b, sizeof(b))); TL_ERRNO_END();
    if (!d) return -1;
    size_t cap = 16, n = 0;
    guest_dirent **v = malloc(cap * sizeof(*v));
    struct dirent *e;
    while ((e = readdir(d))) {
        guest_dirent *g = calloc(1, sizeof(*g));
        g->d_ino = e->d_ino; g->d_reclen = sizeof(*g); g->d_type = e->d_type;
        snprintf(g->d_name, sizeof(g->d_name), "%s", e->d_name);
        if (filter && !filter(g)) { free(g); continue; }
        if (n == cap) { cap *= 2; v = realloc(v, cap * sizeof(*v)); }
        v[n++] = g;
    }
    closedir(d);
    if (cmp && n > 1) qsort(v, n, sizeof(*v), (int (*)(const void *, const void *))cmp);
    *list = v;
    return (int)n;
}

/* ----------------------------------------------------------------- mmap */

static int prot_filter(int prot, const char *what)
{
    if (prot & PROT_EXEC) {
        /* Executable memory comes from the StikDebug region only; a guest asking for
         * its own gets writable memory and finds out when it jumps there. */
        char note[96]; snprintf(note, sizeof(note), "%s asked for PROT_EXEC memory: refused", what);
        tl_note_once(note);
        prot &= ~PROT_EXEC;
    }
    return prot;
}

/*
 * Anonymous mappings the guest made, so madvise(MADV_DONTNEED) can do what Linux does to them:
 * throw the pages away so the next touch finds zeros. Allocators lean on that -- they release a range
 * and expect it to come back clean. Darwin's MADV_DONTNEED keeps the contents, so the pages are
 * replaced with fresh ones at the same protection instead.
 */
#define MAX_ANON 4096
static struct { uintptr_t addr; size_t len; } g_anon[MAX_ANON];
static int g_nanon;
static pthread_mutex_t g_anon_lock = PTHREAD_MUTEX_INITIALIZER;

static void anon_remove(uintptr_t addr, size_t len);

static void anon_add(void *addr, size_t len)
{
    anon_remove((uintptr_t)addr, len);                       /* replace what this overlaps, keeping the parts outside it */
    pthread_mutex_lock(&g_anon_lock);
    if (g_nanon < MAX_ANON) { g_anon[g_nanon].addr = (uintptr_t)addr; g_anon[g_nanon].len = len; g_nanon++; }
    pthread_mutex_unlock(&g_anon_lock);
}

/* Mimalloc reserves a large anonymous range and munmaps the unused ends to align. Keep the list matching that. */
static void anon_remove(uintptr_t addr, size_t len)
{
    uintptr_t end = addr + len;
    pthread_mutex_lock(&g_anon_lock);
    for (int i = 0; i < g_nanon; i++) {
        uintptr_t a = g_anon[i].addr, e = a + g_anon[i].len;
        if (end <= a || addr >= e) continue;
        uintptr_t left = addr > a ? addr - a : 0;
        uintptr_t right_a = end < e ? end : e, right = e > right_a ? e - right_a : 0;
        if (left) {
            g_anon[i].len = left;
            if (right && g_nanon < MAX_ANON) { g_anon[g_nanon].addr = right_a; g_anon[g_nanon].len = right; g_nanon++; }
        } else if (right) {
            g_anon[i].addr = right_a; g_anon[i].len = right;
        } else {
            g_anon[i] = g_anon[--g_nanon]; i--;
        }
    }
    pthread_mutex_unlock(&g_anon_lock);
}

/* All the guest has mapped for itself, in bytes of address space. */
static size_t anon_total(void)
{
    size_t t = 0;
    pthread_mutex_lock(&g_anon_lock);
    for (int i = 0; i < g_nanon; i++) t += g_anon[i].len;
    pthread_mutex_unlock(&g_anon_lock);
    return t;
}

static void anon_zap(uintptr_t addr, size_t len)
{
    uintptr_t end = addr + len;
    pthread_mutex_lock(&g_anon_lock);
    for (int i = 0; i < g_nanon; i++) {
        uintptr_t a = g_anon[i].addr > addr ? g_anon[i].addr : addr;
        uintptr_t e = g_anon[i].addr + g_anon[i].len < end ? g_anon[i].addr + g_anon[i].len : end;
        if (a >= e) continue;
        for (uintptr_t p = a & ~(uintptr_t)16383; p < e;) {           /* walk the regions in the range */
            vm_address_t ra = p; vm_size_t rs = 0;
            vm_region_basic_info_data_64_t info; mach_msg_type_number_t cnt = VM_REGION_BASIC_INFO_COUNT_64; mach_port_t obj;
            if (vm_region_64(mach_task_self(), &ra, &rs, VM_REGION_BASIC_INFO_64, (vm_region_info_t)&info, &cnt, &obj) != KERN_SUCCESS) break;
            if (ra > p) { p = ra; continue; }
            uintptr_t re = ra + rs < e ? ra + rs : e;
            if (tl_ld_covers((const void *)(uintptr_t)p, re - p) || tl_xmem_contains((const void *)(uintptr_t)p)) {
                p = re; continue;
            }
            int prot = (info.protection & VM_PROT_READ ? PROT_READ : 0) | (info.protection & VM_PROT_WRITE ? PROT_WRITE : 0);
            mmap((void *)p, re - p, prot, MAP_FIXED | MAP_PRIVATE | MAP_ANON, -1, 0);
            p = re;
        }
    }
    pthread_mutex_unlock(&g_anon_lock);
}

const char *tl_ld_symbol_at(const void *addr, const char **lib_name, const void **sym_addr);
static int g_mm_trace = -1;
static void mm_trace(const char *what, void *a, size_t l, long x, long y)
{
    if (g_mm_trace < 0) g_mm_trace = getenv("TL_MM_TRACE") ? 1 : 0;
    if (!g_mm_trace) return;
    /* a big one says who asked (the guest's code that called mmap, mprotect or madvise) */
    if (l >= (64u << 20)) {
        void *ra[8]; int n = backtrace(ra, 8);
        const char *who = "?", *lib = NULL; const void *sa = NULL;
        for (int i = 1; i < n; i++) { const char *sym = tl_ld_symbol_at(ra[i], &lib, &sa); if (lib) { who = sym ? sym : "?"; break; } }
        tl_log_line("mm: %s addr=%p len=%#zx %#lx %#lx  <- %s %s", what, a, l, x, y, lib ? lib : "?", who);
        return;
    }
    tl_log_line("mm: %s addr=%p len=%#zx %#lx %#lx", what, a, l, x, y);
}

/*
 * V8's pointer-compression cage is a 4 GiB region aligned to 4 GiB, which V8 gets by reserving twice that and giving back the
 * parts outside the aligned half. An iPhone app without the extended-virtual-addressing entitlement (a sideloaded one) is refused
 * an 8 GiB reservation, though it can map 4 GiB. So when the 8 GiB one fails, the caller is given an aligned 4 GiB mapping at the
 * start of an 8 GiB range it believes it owns; what it then gives back -- the half that was never mapped -- is ignored.
 */
#define PHANTOM_HALF ((size_t)4 << 30)
static struct { uintptr_t base; size_t len, real; } g_phantom[4];
static int g_nphantom;

/* Reserve before JIT aliases fragment the available aligned address range.
 * This owns address space only; guest commits still happen on demand. */
static vm_address_t g_compressed_heap;
static pthread_mutex_t g_compressed_heap_lock = PTHREAD_MUTEX_INITIALIZER;
void husk_prepare_compressed_heap(void)
{
    pthread_mutex_lock(&g_compressed_heap_lock);
    if (!g_compressed_heap) {
        vm_address_t address = 0;
        kern_return_t kr = vm_map(mach_task_self(), &address, PHANTOM_HALF,
            PHANTOM_HALF - 1, VM_FLAGS_ANYWHERE, MACH_PORT_NULL, 0, FALSE,
            VM_PROT_NONE, VM_PROT_ALL, VM_INHERIT_COPY);
        if (kr == KERN_SUCCESS) g_compressed_heap = address;
    }
    pthread_mutex_unlock(&g_compressed_heap_lock);
}
void husk_release_unused_compressed_heap(void)
{
    pthread_mutex_lock(&g_compressed_heap_lock);
    if (g_compressed_heap && vm_deallocate(mach_task_self(), g_compressed_heap, PHANTOM_HALF) == KERN_SUCCESS)
        g_compressed_heap = 0;
    pthread_mutex_unlock(&g_compressed_heap_lock);
}
static bool compressed_heap_request(size_t len)
{
    /* V8 asks for 8 GiB; Dart omits the final host page from that request. */
    return len == 2 * PHANTOM_HALF || len == 2 * PHANTOM_HALF - (size_t)getpagesize();
}

static void *phantom_reserve(size_t len)
{
    if (!compressed_heap_request(len) || g_nphantom >= 4) return MAP_FAILED;
    pthread_mutex_lock(&g_compressed_heap_lock);
    vm_address_t address = g_compressed_heap;
    g_compressed_heap = 0; /* ownership transfers to g_phantom below */
    pthread_mutex_unlock(&g_compressed_heap_lock);
    if (!address) {
        if (vm_map(mach_task_self(), &address, PHANTOM_HALF, PHANTOM_HALF - 1,
                   VM_FLAGS_ANYWHERE, MACH_PORT_NULL, 0, FALSE,
                   VM_PROT_NONE, VM_PROT_ALL, VM_INHERIT_COPY) != KERN_SUCCESS)
            address = 0;
    }
    void *res = address ? (void *)address : MAP_FAILED;
    /* Reserve 5 GiB, which holds an aligned 4 GiB only when it starts in the first GiB of an alignment period. Mappings come one after
     * another, so a miss is kept (it moves the next one on by a GiB) and given back once there is a hit. */
    void *held[8]; int nheld = 0;
    const size_t S = PHANTOM_HALF + ((size_t)1 << 30);
    for (int t = 0; t < 8 && res == MAP_FAILED; t++) {
        void *p = mmap(NULL, S, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
        if (p == MAP_FAILED) break;
        uintptr_t b = (uintptr_t)p, start = (b + PHANTOM_HALF - 1) & ~(PHANTOM_HALF - 1), end = start + PHANTOM_HALF;
        if (end <= b + S) {
            if (start > b) munmap(p, start - b);
            if (b + S > end) munmap((void *)end, b + S - end);
            res = (void *)start;
        } else held[nheld++] = p;
    }
    for (int i = 0; i < nheld; i++) munmap(held[i], S);
    if (res == MAP_FAILED) {                                  /* a 5 GiB mapping is refused too: try 4 GiB where it happens to fall aligned */
        void *p = mmap(NULL, PHANTOM_HALF, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
        if (p != MAP_FAILED && ((uintptr_t)p & (PHANTOM_HALF - 1))) { munmap(p, PHANTOM_HALF); p = MAP_FAILED; }
        for (uintptr_t hint = (uintptr_t)3 << 32; p == MAP_FAILED && hint < ((uintptr_t)1 << 36); hint += PHANTOM_HALF) {
            void *q = mmap((void *)hint, PHANTOM_HALF, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
            if (q == (void *)hint) p = q;
            else if (q != MAP_FAILED) munmap(q, PHANTOM_HALF);
        }
        res = p;
    }
    if (res == MAP_FAILED) return MAP_FAILED;
    g_phantom[g_nphantom].base = (uintptr_t)res; g_phantom[g_nphantom].len = len; g_phantom[g_nphantom].real = PHANTOM_HALF;
    g_nphantom++;
    tl_log_line("mm: an 8 GiB reservation was refused; gave an aligned 4 GiB one at %p instead", res);
    return res;
}

/* How much of [a, a+l) is really mapped: the part of a phantom range past its real half is not. */
static size_t phantom_clamp(uintptr_t a, size_t l)
{
    for (int i = 0; i < g_nphantom; i++) {
        uintptr_t b = g_phantom[i].base, real_end = b + g_phantom[i].real, end = b + g_phantom[i].len;
        if (a >= b && a < end) return a >= real_end ? 0 : (a + l > real_end ? real_end - a : l);
    }
    return l;
}

/* Whether only the JIT region can execute here: the phone (iOS), or a Mac told to behave like one (TL_PHONE_JIT=1). */
static bool phone_jit(void)
{
#if defined(__APPLE__) && TARGET_OS_IPHONE
    return true;
#else
    static int on = -1;
    if (on < 0) on = getenv("TL_PHONE_JIT") ? 1 : 0;
    return on;
#endif
}
/* File mappings at an offset Android allows (4 KiB pages) but this host does not (16 KiB): mapped from the host page below the
 * offset, the guest given the address its offset lands on. munmap gets back what was really mapped. */
static struct { uintptr_t guest, host; size_t len; } g_shifted[64];
static int g_nshifted;
static pthread_mutex_t g_shifted_lock = PTHREAD_MUTEX_INITIALIZER;
static void *shifted_file_map(void *addr, size_t len, int prot, int df, int fd, long off)
{
    long pg = getpagesize(), delta = off & (pg - 1);
    if (df & MAP_FIXED) {
        /* a fixed private mapping can not move: anonymous memory with the file's bytes read into it */
        if ((df & 0x3) != MAP_PRIVATE) { errno = EINVAL; return MAP_FAILED; }
        void *r = mmap(addr, len, PROT_READ | PROT_WRITE, MAP_FIXED | MAP_PRIVATE | MAP_ANON, -1, 0);
        if (r == MAP_FAILED) return r;
        size_t got = 0;
        while (got < len) { ssize_t n = pread(fd, (char *)r + got, len - got, off + (off_t)got); if (n <= 0) break; got += (size_t)n; }
        if (prot != (PROT_READ | PROT_WRITE)) mprotect(r, len, prot);
        return r;
    }
    char *h = mmap(NULL, len + (size_t)delta, prot, df, fd, off - delta);
    if (h == MAP_FAILED) return MAP_FAILED;
    pthread_mutex_lock(&g_shifted_lock);
    if (g_nshifted < 64) { g_shifted[g_nshifted].guest = (uintptr_t)h + (uintptr_t)delta; g_shifted[g_nshifted].host = (uintptr_t)h; g_shifted[g_nshifted].len = len + (size_t)delta; g_nshifted++; }
    pthread_mutex_unlock(&g_shifted_lock);
    tl_note_once("a file was mapped at an offset that is not a multiple of this host's page size: mapped from the page below");
    return h + delta;
}
static bool shifted_unmap(void *a, int *ret)
{
    pthread_mutex_lock(&g_shifted_lock);
    for (int i = 0; i < g_nshifted; i++) if (g_shifted[i].guest == (uintptr_t)a) {
        uintptr_t h = g_shifted[i].host; size_t l = g_shifted[i].len;
        g_shifted[i] = g_shifted[--g_nshifted];
        pthread_mutex_unlock(&g_shifted_lock);
        *ret = munmap((void *)h, l);
        return true;
    }
    pthread_mutex_unlock(&g_shifted_lock);
    return false;
}
/* A Mac imitating a phone's address space. TL_MM_MAX_GIB: a bigger single mapping is refused, as an 8 GiB one is on an iPhone
 * app without the extended-virtual-addressing entitlement. TL_MM_TOTAL_GIB (fractions allowed): a mapping is refused once all
 * the guest has mapped for itself would pass that much -- a phone's limit is on the whole process, and the game has what Husk
 * leaves of it. TL_MM_PHANTOM: an 8 GiB reservation is refused, whatever its size limit. */
static size_t mm_max_map(void)
{
    static size_t v = (size_t)-2;
    if (v == (size_t)-2) v = getenv("TL_MM_MAX_GIB") ? (size_t)atoi(getenv("TL_MM_MAX_GIB")) << 30 : (size_t)-1;
    return v;
}
static size_t mm_max_total(void)
{
    static size_t v = (size_t)-2;
    if (v == (size_t)-2) v = getenv("TL_MM_TOTAL_GIB") ? (size_t)(atof(getenv("TL_MM_TOTAL_GIB")) * (double)(1u << 30)) : (size_t)-1;
    return v;
}
static bool mm_force_phantom(void)
{
    static int v = -1;
    if (v < 0) v = getenv("TL_MM_PHANTOM") != NULL;
    return v;
}

/* Whether this process is short of address space: an iOS app without the extended-virtual-addressing entitlement (a sideloaded
 * one, re-signed by its user's team) has a few GiB of it all told, and is refused an 8 GiB reservation; with it, an app has
 * 64 GiB. A 16 GiB one tells them apart with room to spare either way. Engines whose allocators reserve far more than they use
 * (Unity's) are set up to take less. A Mac imitating a phone (above) is short too. */
bool tl_mm_address_space_short(void)
{
    static int v = -1;
    if (v >= 0) return v;
    const size_t probe = (size_t)16 << 30;
    if (mm_max_map() < probe || mm_max_total() != (size_t)-1 || mm_force_phantom()) v = 1;
    else {
        int e = errno;
        void *p = mmap(NULL, probe, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
        v = p == MAP_FAILED;
        if (p != MAP_FAILED) munmap(p, probe);
        errno = e;
    }
    tl_log_line("mm: a 16 GiB reservation is %s here: %s address space", v ? "refused" : "allowed", v ? "little" : "plenty of");
    return v;
}

/* The address space this process has mapped, outside the shared system libraries and the kernel's guard over the addresses it
 * may never use (hundreds of GiB above its limit), and how much of it is the guest's own anonymous memory: what a game's log
 * needs to tell a phone out of address space from one out of memory. */
size_t tl_mm_address_space_used(size_t *guest)
{
    size_t total = 0;
    for (vm_address_t a = 0;;) {
        vm_size_t sz = 0; natural_t depth = 0;
        vm_region_submap_info_data_64_t info; mach_msg_type_number_t cnt = VM_REGION_SUBMAP_INFO_COUNT_64;
        if (vm_region_recurse_64(mach_task_self(), &a, &sz, &depth, (vm_region_recurse_info_t)&info, &cnt) != KERN_SUCCESS) break;
        if (!info.is_submap && !(info.user_tag == VM_MEMORY_GUARD && info.max_protection == VM_PROT_NONE)) total += sz;
        a += sz;
    }
    if (guest) *guest = anon_total();
    return total;
}

void *tl_ld_map_code(const char *path, uint64_t off, size_t len, void *at);
static void *b_mmap(void *addr, size_t len, int prot, int flags, int fd, long off)
{
    if (fd >= 0 && husk_binder_is_fd(fd)) return husk_binder_mmap(fd, len);
    /* A library file mapped executable (libffi's static trampolines): for a library imported from a dylib, its own signed code */
    if ((prot & PROT_EXEC) && !(flags & 0x20) && fd >= 0 && off >= 0) {
        char path[PATH_MAX];
        if (fcntl(fd, F_GETPATH, path) != -1) {
            void *r = tl_ld_map_code(path, (uint64_t)off, len, (flags & 0x10) ? addr : NULL);
            if (r) { tl_note_once("a library's file mapped executable (libffi trampolines): its signed code is mapped again"); mm_trace("mmap-code", r, len, prot, flags); return r; }
        }
    }
    /* JIT-less mode (TL_NO_XMEM): no executable memory exists, so a guest's own executable mapping (a regex or script JIT:
     * PCRE2 under Qt) fails outright and the guest falls back to its interpreter; handing it plain memory would have it jump
     * into data */
    if ((prot & PROT_EXEC) && (flags & 0x20) && getenv("TL_NO_XMEM")) {
        tl_note_once("JIT-less: the guest asked for executable memory of its own: refused (EACCES)");
        tl_set_guest_errno(13);
        return MAP_FAILED;
    }
    /* A hooking library's trampolines (Geode): executable memory is a piece of the JIT region, written through the other view. */
    if ((prot & PROT_EXEC) && (flags & 0x20) && !(flags & 0x10) && tl_codewrite_enabled()) {
        uint8_t *rx, *rw;
        size_t n = (len + TL_XMEM_PAGE - 1) & ~(size_t)(TL_XMEM_PAGE - 1);
        if (tl_xmem_alloc(n, &rx, &rw)) {
            memset(rw, 0, n);
            tl_log_line("mm: %#zx bytes of executable memory for the guest at %p", n, (void *)rx);
            return rx;
        }
    }
    /* A JIT's code memory where only the JIT region can execute (a phone: iOS 26+ lets nothing else run): LuaJIT maps it near its
     * own code with a hint, writes the machine code, then makes it executable with mprotect -- which on a phone "succeeds" and
     * then faults. An anonymous, code-sized, writable mapping hinted near the region comes from the region instead: its stores
     * go through the writable view (code-write emulation), and mprotect there is a yes. TL_PHONE_JIT=1 does this on a Mac too. */
    if (addr && !(prot & PROT_EXEC) && (prot & PROT_WRITE) && (flags & 0x20) && !(flags & 0x10) && len <= (32u << 20)
        && tl_codewrite_enabled() && phone_jit() && tl_xmem_near(addr, 256u << 20)) {
        uint8_t *rx, *rw;
        size_t n = (len + TL_XMEM_PAGE - 1) & ~(size_t)(TL_XMEM_PAGE - 1);
        if (tl_xmem_alloc(n, &rx, &rw)) {
            memset(rw, 0, n);
            tl_note_once("a JIT's code memory (mmap hinted near the code) comes from the JIT region");
            mm_trace("mmap-jit", rx, len, prot, flags);
            return rx;
        }
    }
    int df = flags & 0x3;                                   /* MAP_SHARED / MAP_PRIVATE */
    if (flags & 0x10)   df |= MAP_FIXED;
    if (flags & 0x20)   df |= MAP_ANON;
    /* A virtual file (a stored APK entry behind an fd: lib stand-ins, jar resources): the fd is the APK's own and the
     * guest's offset is within the entry, so a plain mmap would map the APK's bytes at the wrong place (WeChat's CSO
     * loader maps its .$cso.so inputs and read zip headers as CSO magic). Map the entry's bytes: directly when the
     * effective offset is host-page-aligned and the mapping stays inside the entry, else anonymous memory filled
     * from the entry (zero past its end, as a file mapping reads). */
    if (!(flags & 0x20) && fd >= 0 && vfd_is(fd)) {
        uint64_t voff = g_vfd[fd]->off, vsize = g_vfd[fd]->size;
        if (off < 0 || (uint64_t)off > vsize) { tl_set_guest_errno(22); return MAP_FAILED; }
        size_t avail = (size_t)(vsize - (uint64_t)off);
        TL_ERRNO_BEGIN();
        void *r;
        if (len <= avail && !((voff + (uint64_t)off) & (uint64_t)(getpagesize() - 1)) && !(flags & 0x10)) {
            r = mmap(addr, len, prot_filter(prot, "mmap"), MAP_PRIVATE, fd, (off_t)(voff + (uint64_t)off));
        } else {
            int mf = MAP_PRIVATE | MAP_ANON | ((flags & 0x10) && addr ? MAP_FIXED : 0);
            r = mmap((flags & 0x10) ? addr : NULL, len, PROT_READ | PROT_WRITE, mf, -1, 0);
            if (r != MAP_FAILED) {
                size_t want = len < avail ? len : avail, got = 0;
                while (got < want) { ssize_t n = pread(fd, (char *)r + got, want - got, (off_t)(voff + (uint64_t)off + got)); if (n <= 0) break; got += (size_t)n; }
                if (prot_filter(prot, "mmap") != (PROT_READ | PROT_WRITE)) mprotect(r, len, prot_filter(prot, "mmap"));
            }
        }
        TL_ERRNO_END();
        if (r != MAP_FAILED && (prot & PROT_EXEC)) {
            tl_note_once("a virtual file was mapped executable: refused, so anonymous executable memory is used");
            TL_ERRNO_BEGIN(); munmap(r, len); TL_ERRNO_END();
            tl_set_guest_errno(13); r = MAP_FAILED;
        }
        mm_trace("mmap-vfd", r, len, prot, flags);
        if (r == MAP_FAILED) tl_log_line("mm: mmap of a virtual file FAILED len=%#zx prot=%d flags=%#x errno=%d", len, prot, flags, errno);
        return r;
    }
    TL_ERRNO_BEGIN();
    bool force_phantom = mm_force_phantom();
    bool refuse = false;
    if ((flags & 0x20) && !(flags & 0x10)) {
        if (len > mm_max_map()) { tl_log_line("mm: refusing %#zx bytes (TL_MM_MAX_GIB)", len); refuse = true; }
        else if (mm_max_total() != (size_t)-1 && anon_total() + len > mm_max_total()) {
            tl_log_line("mm: refusing %#zx bytes: %#zx mapped already (TL_MM_TOTAL_GIB)", len, anon_total()); refuse = true;
        }
        if (refuse) errno = ENOMEM;
    }
    bool shifted = !(flags & 0x20) && fd >= 0 && (off & (getpagesize() - 1)) != 0 && (off & 4095) == 0;
    if ((flags & 0x10) && addr && tl_ld_covers(addr, len)) {
        tl_note_once("mmap(MAP_FIXED) over a loaded library: refused");
        errno = ENOMEM;
        refuse = true;
    }
    void *r = refuse || (force_phantom && compressed_heap_request(len) && prot == 0 && (flags & 0x20) && !(flags & 0x10)) ? MAP_FAILED
            : shifted ? shifted_file_map(addr, len, prot_filter(prot, "mmap"), df, fd, off)
            : mmap(addr, len, prot_filter(prot, "mmap"), df, (flags & 0x20) ? -1 : fd, off);
    if (r == MAP_FAILED && (errno == ENOMEM || force_phantom) && prot == 0 && (flags & 0x20) && !(flags & 0x10)) { r = phantom_reserve(len); if (r != MAP_FAILED) errno = 0; }
    TL_ERRNO_END();
    /* a file mapped executable (libffi's trampolines: its own library's code page, or a temporary file holding a copy): a phone
       can not make file pages executable, and a library's file offsets are not where the loader put its code, so the mapping
       fails here as it would there, and libffi takes anonymous executable memory instead (a piece of the JIT region) */
    if (r != MAP_FAILED && (prot & PROT_EXEC) && !(flags & 0x20)) {
        tl_note_once("a file was mapped executable (libffi trampolines): refused, so anonymous executable memory is used");
        TL_ERRNO_BEGIN(); munmap(r, len); TL_ERRNO_END();
        tl_set_guest_errno(13); r = MAP_FAILED;
    }
    if (r != MAP_FAILED && (flags & 0x20)) anon_add(r, len);
    mm_trace("mmap", r, len, prot, flags);
    if (r == MAP_FAILED) tl_log_line("mm: mmap FAILED len=%#zx prot=%d flags=%#x errno=%d", len, prot, flags, errno);
    return r;
}
static int b_munmap(void *a, size_t l)
{
    if (tl_xmem_contains(a)) return 0;                       /* JIT memory handed out above: kept, as the region only grows */
    if (tl_ld_covers(a, l)) {
        /* Mimalloc trims a large reservation to an aligned arena. Under AOT that reservation can
         * sit next to a dylib; unmapping the overlap would drop signed code. Leave the library. */
        tl_note_once("munmap of a loaded library: ignored");
        mm_trace("munmap", a, l, 0, 0);
        return 0;
    }
    { int sr; if (shifted_unmap(a, &sr)) { mm_trace("munmap", a, l, sr, errno); return sr; } }
    size_t real = phantom_clamp((uintptr_t)a, l);
    if (real == 0) return 0;                                 /* the half of a phantom range that was never mapped */
    anon_remove((uintptr_t)a, real);
    TL_ERRNO_BEGIN(); int r = munmap(a, real); TL_ERRNO_END(); mm_trace("munmap", a, real, r, errno); return r;
}
/* Whether a range is inside memory the guest mapped for itself (not a library's own pages). */
static bool anon_contains(uintptr_t addr, size_t len)
{
    bool in = false;
    pthread_mutex_lock(&g_anon_lock);
    for (int i = 0; i < g_nanon && !in; i++) in = addr >= g_anon[i].addr && addr + len <= g_anon[i].addr + g_anon[i].len;
    pthread_mutex_unlock(&g_anon_lock);
    return in;
}

/* A guest turning its own anonymous memory executable is a JIT (LuaJIT, a regex engine) and can not be given that; saying so lets it fall back to its interpreter, where
 * pretending to succeed would have it jump into data. */
const char *tl_ld_symbol_at(const void *addr, const char **lib_name, const void **sym_addr);
/* Whether all of [a, a+l) can be written now (vm_region), so a scan that rewrites words in it does not fault. */
static bool b_mprotect_writable(void *a, size_t l)
{
    /* vm_region_64, not mach_vm_region: the iOS SDK's <mach/mach_vm.h> is an #error since SDK 27; on arm64 vm_address_t is 64-bit, so they agree. */
    vm_address_t at = (vm_address_t)(uintptr_t)a; vm_size_t sz = 0;
    vm_region_basic_info_data_64_t info; mach_msg_type_number_t cnt = VM_REGION_BASIC_INFO_COUNT_64; mach_port_t obj = MACH_PORT_NULL;
    if (vm_region_64(mach_task_self(), &at, &sz, VM_REGION_BASIC_INFO_64, (vm_region_info_t)&info, &cnt, &obj) != KERN_SUCCESS) return false;
    return at <= (vm_address_t)(uintptr_t)a && at + sz >= (vm_address_t)(uintptr_t)a + l && (info.protection & VM_PROT_WRITE);
}
static int b_mprotect(void *a, size_t l, int prot)
{
    /* Code a hooking library is about to patch: its permissions stay as they are, and its stores are carried out through
     * the writable view as they fault (husk-tl-codewrite.c). */
    if (tl_codewrite_enabled() && tl_xmem_contains(a)) { mm_trace("mprotect", a, l, prot, 0); return 0; }
    /* An imported AOT dylib is signed r-x; the guest asking to write its RELRO or patch a constructor is told yes, and
     * stores go to the writable copies (husk-tl-codewrite). */
    if (tl_ld_aot_contains(a)) { mm_trace("mprotect", a, l, prot, 0); return 0; }
    if (prot & PROT_EXEC) {
        /* the host's own code (a guest that patches "the linker", which here is Apple's): never touched */
        Dl_info di;
        if (dladdr(a, &di) && di.dli_fname && !tl_xmem_contains(a) && !tl_ld_aot_contains(a)) {
            { const char *lib = NULL; const void *sa = NULL; const char *sym = tl_ld_symbol_at(__builtin_return_address(0), &lib, &sa);
              static int said; if (said++ < 4) tl_log_line("bionic: mprotect(%p, %#zx, %d) on the host's code (%s %s) asked by %s %s: refused", a, l, prot,
                  di.dli_fname ? strrchr(di.dli_fname, '/') + 1 : "?", di.dli_sname ? di.dli_sname : "?", lib ? lib : "?", sym ? sym : "?"); }
            tl_set_guest_errno(13);
            return -1;
        }
        /* the guest's own memory it wrote code into (Meta's and ByteDance's stubs, a JIT): made executable when the system lets a
         * process do that (a debugger attached for JIT, or a Mac), write access dropped if both were asked for (W^X); refused
         * otherwise, which lets a JIT fall back to its interpreter. TL_NO_GUEST_JIT=1 always refuses. */
        /* the calling thread's own stack (liblinkernsbypass asks for RWX on the page it keeps a local in): left writable and as it
         * is -- dropping write there for W^X would leave the thread unable to push a frame. Heap pages still get the real attempt
         * below (a JIT writing into malloc'd memory needs it executable, or EACCES so it falls back). */
        {
            pthread_t me = pthread_self();
            uintptr_t top = (uintptr_t)pthread_get_stackaddr_np(me), low = top - pthread_get_stacksize_np(me);
            if ((uintptr_t)a >= low && (uintptr_t)a < top) {
                tl_note_once("mprotect asked to make a stack page executable: left as it is");
                mm_trace("mprotect", a, l, prot, 0);
                return 0;
            }
        }
        static int allow = -1;
        if (allow < 0) allow = getenv("TL_NO_GUEST_JIT") || getenv("TL_NO_XMEM") ? 0 : 1;   /* JIT-less: as a phone with no debugger */
        int r = -1;
        if (allow) {
            /* its raw system calls, before it can run them (the memory is still the guest's to write) */
            { void tl_ld_mark_svcs(void *, size_t); if (b_mprotect_writable(a, l)) tl_ld_mark_svcs(a, l); }
            TL_ERRNO_BEGIN();
            r = mprotect(a, l, prot & (PROT_READ | PROT_WRITE | PROT_EXEC));
            if (r != 0 && (prot & PROT_WRITE)) r = mprotect(a, l, (prot & ~PROT_WRITE) & (PROT_READ | PROT_EXEC));
            TL_ERRNO_END();
            if (r == 0) { sys_icache_invalidate(a, l); tl_note_once("the guest made memory of its own executable (generated code)"); }
        }
        if (r != 0) {
            tl_note_once("mprotect asked to make the guest's own memory executable: refused");
            tl_set_guest_errno(13);                                                                                        /* EACCES */
            return -1;
        }
        mm_trace("mprotect", a, l, prot, 0);
        return 0;
    }
    TL_ERRNO_BEGIN(); int r = mprotect(a, l, prot_filter(prot, "mprotect")); int e = errno; TL_ERRNO_END(); mm_trace("mprotect", a, l, prot, r ? e : 0); return r; }
static int b_madvise(void *a, size_t l, int adv)
{
    mm_trace("madvise", a, l, adv, 0);
    if (adv == 4) { anon_zap((uintptr_t)a, l); return 0; }  /* MADV_DONTNEED: zero-fill on next touch */
    return 0;                                                /* the rest are hints */
}
static void *b_mremap(void *old, size_t olds, size_t news, int flags, void *newaddr)
{
    mm_trace("mremap", old, olds, (long)news, flags);
    (void)flags; (void)newaddr;
    void *n = mmap(NULL, news, PROT_READ | PROT_WRITE, MAP_ANON | MAP_PRIVATE, -1, 0);
    if (n == MAP_FAILED) { tl_set_guest_errno(12); return (void *)-1; }
    anon_add(n, news);
    memcpy(n, old, olds < news ? olds : news);
    munmap(old, olds);
    anon_remove((uintptr_t)old, olds);
    return n;
}

/* ------------------------------------------------------------------- time */

static clockid_t clock_to_darwin(int id)
{
    switch (id) {
    case 0: return CLOCK_REALTIME;
    case 1: case 4: case 6: case 7: return CLOCK_MONOTONIC;
    case 2: return CLOCK_PROCESS_CPUTIME_ID;
    case 3: return CLOCK_THREAD_CPUTIME_ID;
    case 5: return CLOCK_REALTIME;
    default: return CLOCK_MONOTONIC;
    }
}
static int b_clock_gettime(int id, struct timespec *ts) { TL_ERRNO_BEGIN(); int r = clock_gettime(clock_to_darwin(id), ts); TL_ERRNO_END(); return r; }
static int b_clock_getres(int id, struct timespec *ts) { TL_ERRNO_BEGIN(); int r = clock_getres(clock_to_darwin(id), ts); TL_ERRNO_END(); return r; }
static int b_gettimeofday(int64_t *tv, void *tz)
{
    struct timeval t; (void)tz;
    gettimeofday(&t, NULL);
    if (tv) { tv[0] = t.tv_sec; tv[1] = t.tv_usec; }
    return 0;
}
static int b_nanosleep(const struct timespec *req, struct timespec *rem) { TL_ERRNO_BEGIN(); int r = nanosleep(req, rem); TL_ERRNO_END(); return r; }
static int b_usleep(unsigned us) { return usleep(us); }
/* clock_nanosleep: relative, or until a time on the clock (TIMER_ABSTIME); returns the error, as POSIX says. Linux's REALTIME 0,
 * MONOTONIC 1, BOOTTIME 7 (the others are taken as monotonic). */
static int b_clock_nanosleep(int clock, int flags, const struct timespec *req, struct timespec *rem)
{
    struct timespec d = *req;
    if (flags & 1) {
        struct timespec now; clock_gettime(clock == 0 ? CLOCK_REALTIME : CLOCK_MONOTONIC, &now);
        int64_t ns = ((int64_t)req->tv_sec - now.tv_sec) * 1000000000ll + (req->tv_nsec - now.tv_nsec);
        if (ns <= 0) return 0;
        d.tv_sec = ns / 1000000000ll; d.tv_nsec = ns % 1000000000ll;
        rem = NULL;
    }
    if (nanosleep(&d, rem)) return tl_errno_to_guest(errno);
    return 0;
}

/* ---------------------------------------------------------------- signals */

/* bionic's LP64 struct sigaction: flags, handler, 64-bit mask, restorer. */
typedef struct { int sa_flags; int pad; void *handler; uint64_t sa_mask; void *restorer; } guest_sigaction;
typedef void (*guest_handler)(int, void *, void *);

static struct { void *handler; int flags; } g_guest_sig[65];

/* Real-time signals (34-64): Darwin has none, so they are carried in
   software. A send enqueues the signal on the target thread's queue and
   pokes it with Darwin SIGUSR1; the carrier's entry delivers queued RT
   signals (with a guest siginfo and the interrupted context, as a phone
   would) before any guest SIGUSR1 delivery. Crash/ANR monitors
   (NPTH's signal attack) and libcore's AsynchronousCloseMonitor depend
   on these; refusing them at sigaction left both crippled. */
#define RT_FIRST 34
typedef struct rtq {
    pthread_t tid;
    uint32_t gtid;                    /* the guest tid (pthread_threadid_np's low word) */
    struct { int sig; int64_t val; int code; } e[32];
    int n;
    bool usr1;
    int carriers;                     /* SIGUSR1 pokes that are RT carriers, not guest SIGUSR1 */
    uint64_t blocked;                 /* bit (sig-34) */
    struct rtq *next;
} rtq;
static _Atomic(rtq *) g_rt_head;
static pthread_mutex_t g_rt_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_rt_cv = PTHREAD_COND_INITIALIZER;
static pthread_key_t g_rt_key;
static pthread_once_t g_rt_once = PTHREAD_ONCE_INIT;
static __thread rtq *t_rtq;
/* A queue outlives its thread on a retire list (never freed): the signal
   entry walks the registry without the mutex, so a node must stay valid
   while any walk may be reading it. */
static void rtq_retire(void *v)
{
    rtq *q = v;
    if (!q) return;
    pthread_mutex_lock(&g_rt_mu);
    rtq *head = atomic_load_explicit(&g_rt_head, memory_order_relaxed);
    if (head == q) {
        atomic_store_explicit(&g_rt_head, q->next, memory_order_release);
    } else {
        for (rtq *p = head; p; p = p->next) if (p->next == q) { p->next = q->next; break; }
    }
    q->next = NULL;
    q->n = 0; q->usr1 = false;
    pthread_mutex_unlock(&g_rt_mu);
    t_rtq = NULL;
}
static void rt_key_init(void) { pthread_key_create(&g_rt_key, rtq_retire); }
static rtq *rtq_find(pthread_t t)
{
    for (rtq *q = atomic_load_explicit(&g_rt_head, memory_order_acquire); q; q = q->next)
        if (pthread_equal(q->tid, t)) return q;
    return NULL;
}
static rtq *rtq_self(void)
{
    if (t_rtq) return t_rtq;
    pthread_once(&g_rt_once, rt_key_init);
    rtq *q = rtq_find(pthread_self());
    if (!q) {
        q = calloc(1, sizeof(*q));
        if (!q) return NULL;
        q->tid = pthread_self();
        { uint64_t t64 = 0; pthread_threadid_np(NULL, &t64); q->gtid = (uint32_t)t64; }
        pthread_mutex_lock(&g_rt_mu);
        q->next = atomic_load_explicit(&g_rt_head, memory_order_relaxed);
        atomic_store_explicit(&g_rt_head, q, memory_order_release);
        pthread_mutex_unlock(&g_rt_mu);
    }
    pthread_setspecific(g_rt_key, q);
    t_rtq = q;
    return q;
}
void tl_rt_thread_init(void) { (void)rtq_self(); }
static rtq *rtq_for(pthread_t t)
{
    rtq *q = rtq_find(t);
    if (q) return q;
    pthread_mutex_lock(&g_rt_mu);
    q = rtq_find(t);
    pthread_mutex_unlock(&g_rt_mu);
    return q;
}
/* process-directed RT signals wait here for a sigwait or an unblocked thread */
static struct { int sig; int64_t val; int code; } g_rt_proc[32];
static int g_rt_proc_n;
static void rt_enqueue(rtq *q, int sig, int64_t val, int code)
{
    pthread_mutex_lock(&g_rt_mu);
    if (q) { if (q->n < 32) { q->e[q->n].sig = sig; q->e[q->n].val = val; q->e[q->n].code = code; q->n++; } }
    else if (g_rt_proc_n < 32) { g_rt_proc[g_rt_proc_n].sig = sig; g_rt_proc[g_rt_proc_n].val = val; g_rt_proc[g_rt_proc_n].code = code; g_rt_proc_n++; }
    pthread_cond_broadcast(&g_rt_cv);
    pthread_mutex_unlock(&g_rt_mu);
}
int tl_rt_send_thread(pthread_t t, int sig, int64_t val, int code)
{
    rtq *q = pthread_equal(t, pthread_self()) ? rtq_self() : rtq_for(t);
    if (!q) return 3;                 /* ESRCH: no such guest thread */
    rt_enqueue(q, sig, val, code);
    pthread_mutex_lock(&g_rt_mu); q->carriers++; pthread_mutex_unlock(&g_rt_mu);
    pthread_kill(t, SIGUSR1);
    return 0;
}
pthread_t tl_rt_thread_by_tid(uint32_t gtid)
{
    for (rtq *q = atomic_load_explicit(&g_rt_head, memory_order_acquire); q; q = q->next)
        if (q->gtid == gtid) return q->tid;
    return NULL;
}
void tl_rt_mark_usr1(pthread_t t)
{
    rtq *q = pthread_equal(t, pthread_self()) ? rtq_self() : rtq_for(t);
    if (q) { pthread_mutex_lock(&g_rt_mu); q->usr1 = true; pthread_mutex_unlock(&g_rt_mu); }
}
int tl_rt_send_process(int sig, int64_t val, int code)
{
    rt_enqueue(NULL, sig, val, code);
    /* deliver on this thread if it can take it now; otherwise the queue
       waits for a sigwait or an unblock */
    rtq *q = rtq_self();
    if (q && !(q->blocked & (1ull << (sig - RT_FIRST)))) {
        pthread_mutex_lock(&g_rt_mu); q->carriers++; pthread_mutex_unlock(&g_rt_mu);
        pthread_kill(pthread_self(), SIGUSR1);
    }
    return 0;
}
static void rt_fill_siginfo(uint8_t out[128], int sig, int64_t val, int code)
{
    memset(out, 0, 128);
    *(int *)(out + 0) = sig;                       /* si_signo */
    *(int *)(out + 8) = code;                      /* si_code */
    *(int *)(out + 16) = getpid();                 /* si_pid */
    *(int *)(out + 20) = TL_APP_UID;               /* si_uid */
    *(int64_t *)(out + 24) = val;                  /* si_value */
}

static int g_sig_trace = -1;
static void sig_trace(const char *what, int g)
{
    if (g_sig_trace < 0) g_sig_trace = getenv("TL_SIGNAL_TRACE") ? 1 : 0;
    if (!g_sig_trace) return;
    char nm[32] = ""; pthread_getname_np(pthread_self(), nm, sizeof(nm));
    tl_log_line("signal[%s]: %s %d", nm, what, g);
}

/* The context a Linux arm64 handler is given (bionic's ucontext_t, the kernel's layout): built from Darwin's for each delivery and
 * copied back after, so a handler that reads the interrupted registers (Mono's thread suspension samples the pc and sp, and
 * gives up and retries forever when they are garbage) or changes them sees what a phone would show it. */
typedef struct { uint64_t fault_address, regs[31], sp, pc, pstate; uint8_t reserved[4096] __attribute__((aligned(16))); } guest_sigcontext;
typedef struct {
    uint64_t uc_flags; void *uc_link;
    struct { void *ss_sp; int ss_flags; int pad; size_t ss_size; } uc_stack;
    uint64_t uc_sigmask; uint8_t sigmask_pad[120];
    guest_sigcontext uc_mcontext __attribute__((aligned(16)));
} guest_ucontext;
_Static_assert(__builtin_offsetof(guest_ucontext, uc_mcontext) == 176, "bionic's ucontext_t puts uc_mcontext at 176");
_Static_assert(__builtin_offsetof(guest_sigcontext, reserved) == 288, "the kernel's sigcontext puts __reserved at 288");

static void deliver_guest(int gsig, void *ginfo, void *uctx, siginfo_t *info)
{
    sig_trace("delivered", gsig);
    void *h = g_guest_sig[gsig < 65 ? gsig : 0].handler;
    if (!h || h == (void *)1) return;
    ucontext_t *uc = uctx;
    if (!uc || !uc->uc_mcontext) { ((guest_handler)h)(gsig, ginfo, uctx); return; }
    static __thread guest_ucontext *g;     /* 4.5 KiB: too much for a small signal stack */
    if (!g) g = calloc(1, sizeof(*g));
    if (!g) { ((guest_handler)h)(gsig, info, uctx); return; }
    _STRUCT_ARM_THREAD_STATE64 *ss = &uc->uc_mcontext->__ss;
    memset(g, 0, offsetof(guest_ucontext, uc_mcontext) + offsetof(guest_sigcontext, reserved));
    g->uc_stack.ss_sp = uc->uc_stack.ss_sp; g->uc_stack.ss_size = uc->uc_stack.ss_size; g->uc_stack.ss_flags = uc->uc_stack.ss_flags;
    for (int r = 0; r < 29; r++) g->uc_mcontext.regs[r] = ss->__x[r];
    g->uc_mcontext.regs[29] = arm_thread_state64_get_fp(*ss);
    g->uc_mcontext.regs[30] = arm_thread_state64_get_lr(*ss);
    g->uc_mcontext.sp = arm_thread_state64_get_sp(*ss);
    g->uc_mcontext.pc = arm_thread_state64_get_pc(*ss);
    g->uc_mcontext.pstate = ss->__cpsr;
    g->uc_mcontext.fault_address = info ? (uint64_t)(uintptr_t)info->si_addr : 0;
    guest_ucontext *mine = g;
    g = NULL;                              /* a signal arriving inside the handler gets a buffer of its own */
    ((guest_handler)h)(gsig, ginfo, mine);
    for (int r = 0; r < 29; r++) ss->__x[r] = mine->uc_mcontext.regs[r];
    arm_thread_state64_set_fp(*ss, mine->uc_mcontext.regs[29]);
    arm_thread_state64_set_lr_fptr(*ss, (void *)(uintptr_t)mine->uc_mcontext.regs[30]);
    arm_thread_state64_set_sp(*ss, mine->uc_mcontext.sp);
    arm_thread_state64_set_pc_fptr(*ss, (void *)(uintptr_t)mine->uc_mcontext.pc);
    if (g) free(g);
    g = mine;
}
static void host_signal_entry(int dsig, siginfo_t *info, void *uctx)
{
    if (dsig == SIGUSR1) {
        /* the RT carrier: queued real-time signals first, then SIGUSR1 itself.
           Nothing here may create state: a queue is found, never made, and
           the mutex is only try-locked (the interrupted code may hold it;
           re-raising re-delivers the carrier once it lets go). */
        rtq *q = t_rtq ? t_rtq : rtq_find(pthread_self());
        if (q && !t_rtq) t_rtq = q;
        bool carrier = false;
        if (q) {
            if (pthread_mutex_trylock(&g_rt_mu) != 0) { raise(SIGUSR1); return; }
            if (q->carriers > 0) { q->carriers--; carrier = true; }
            pthread_mutex_unlock(&g_rt_mu);
        }
        if (q) {
            for (;;) {
                int sig = 0, code = 0; int64_t val = 0;
                if (pthread_mutex_trylock(&g_rt_mu) != 0) { raise(SIGUSR1); return; }
                for (int i = 0; i < q->n; i++) {
                    if (q->blocked & (1ull << (q->e[i].sig - RT_FIRST))) continue;
                    sig = q->e[i].sig; val = q->e[i].val; code = q->e[i].code;
                    memmove(&q->e[i], &q->e[i + 1], (size_t)(q->n - i - 1) * sizeof(q->e[0]));
                    q->n--;
                    break;
                }
                if (!sig && g_rt_proc_n) {
                    for (int i = 0; i < g_rt_proc_n; i++) {
                        if (q->blocked & (1ull << (g_rt_proc[i].sig - RT_FIRST))) continue;
                        if (!g_guest_sig[g_rt_proc[i].sig].handler) continue;
                        sig = g_rt_proc[i].sig; val = g_rt_proc[i].val; code = g_rt_proc[i].code;
                        memmove(&g_rt_proc[i], &g_rt_proc[i + 1], (size_t)(g_rt_proc_n - i - 1) * sizeof(g_rt_proc[0]));
                        g_rt_proc_n--;
                        break;
                    }
                }
                pthread_mutex_unlock(&g_rt_mu);
                if (!sig) break;
                uint8_t ginfo[128];
                rt_fill_siginfo(ginfo, sig, val, code);
                deliver_guest(sig, ginfo, uctx, info);
            }
            if (q->usr1) { q->usr1 = false; deliver_guest(10, info, uctx, info); return; }
            if (carrier) return;
        }
    }
    deliver_guest(tl_signal_from_darwin(dsig), info, uctx, info);
}

static int is_fault_signal(int g) { return g == 4 || g == 5 || g == 6 || g == 7 || g == 8 || g == 11 || g == 31; }   /* 31: SIGSYS, raw svc in generated code (husk-tl-ld.c) */

static int b_sigaction(int sig, const guest_sigaction *act, guest_sigaction *old)
{
    if (sig <= 0 || sig > 64 || sig == 32 || sig == 33) { tl_set_guest_errno(22); return -1; }
    int d = sig >= RT_FIRST ? SIGUSR1 : tl_signal_to_darwin(sig);
    if (d <= 0) { tl_set_guest_errno(22); return -1; }
    if (old) {
        memset(old, 0, sizeof(*old));
        old->handler = g_guest_sig[sig].handler;
        old->sa_flags = g_guest_sig[sig].flags;
    }
    if (!act) return 0;
    g_guest_sig[sig].handler = act->handler;
    g_guest_sig[sig].flags = act->sa_flags;
    /* Synchronous fault signals stay with the host: the app's own crash handling and the
     * JIT guard depend on them, and a crash reporter replacing them would turn every
     * guest fault into silence. */
    if (is_fault_signal(sig)) {
        char note[96]; snprintf(note, sizeof(note), "guest installed a handler for fault signal %d: recorded, not installed", sig);
        tl_note_once(note);
        return 0;
    }
    if (sig >= RT_FIRST) {
        /* The carrier stays installed while any RT handler lives; one
           signal's DFL/IGN is recorded only (delivery drops it). */
        if (act->handler != (void *)0 && act->handler != (void *)1) {
            struct sigaction sa;
            memset(&sa, 0, sizeof(sa));
            sa.sa_sigaction = host_signal_entry; sa.sa_flags = SA_SIGINFO;
            if (act->sa_flags & 0x10000000) sa.sa_flags |= SA_RESTART;
            sigemptyset(&sa.sa_mask);
            TL_ERRNO_BEGIN(); int r = sigaction(SIGUSR1, &sa, NULL); TL_ERRNO_END();
            return r;
        }
        return 0;
    }
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    if (act->handler == (void *)0) sa.sa_handler = SIG_DFL;
    else if (act->handler == (void *)1) sa.sa_handler = SIG_IGN;
    else { sa.sa_sigaction = host_signal_entry; sa.sa_flags = SA_SIGINFO; }
    if (sig == 10 && (act->handler == (void *)0 || act->handler == (void *)1)) {
        /* SIGUSR1 is also the RT carrier: ignoring it must not stop RT delivery */
        for (int s2 = RT_FIRST; s2 <= 64; s2++) {
            void *h = g_guest_sig[s2].handler;
            if (h && h != (void *)1) { sa.sa_handler = NULL; sa.sa_sigaction = host_signal_entry; sa.sa_flags = SA_SIGINFO; break; }
        }
    }
    if (act->sa_flags & 0x10000000) sa.sa_flags |= SA_RESTART;
    sigemptyset(&sa.sa_mask);
    TL_ERRNO_BEGIN(); int r = sigaction(d, &sa, NULL); TL_ERRNO_END();
    return r;
}
static void *b_signal(int sig, void *handler)
{
    guest_sigaction a = { .handler = handler }, o;
    if (b_sigaction(sig, &a, &o)) return (void *)-1;
    return o.handler;
}
static int b_sigemptyset(uint64_t *s) { *s = 0; return 0; }
static int b_sigfillset(uint64_t *s) { *s = ~0ull; return 0; }
static int b_sigaddset(uint64_t *s, int sig) { if (sig < 1 || sig > 64) { tl_set_guest_errno(22); return -1; } *s |= 1ull << (sig - 1); return 0; }
static int b_sigismember(const uint64_t *s, int sig) { if (sig < 1 || sig > 64) { tl_set_guest_errno(22); return -1; } return (int)((*s >> (sig - 1)) & 1); }
static int b_sigdelset(uint64_t *s, int sig) { if (sig < 1 || sig > 64) { tl_set_guest_errno(22); return -1; } *s &= ~(1ull << (sig - 1)); return 0; }
static int b_sigsuspend(const uint64_t *mask)
{
    uint32_t m = 0;
    for (int s = 1; s < 32; s++) if (*mask & (1ull << (s - 1))) { int d = tl_signal_to_darwin(s); if (d > 0) m |= 1u << (d - 1); }
    sigset_t ds; memcpy(&ds, &m, sizeof(m));
    sig_trace("sigsuspend begins, mask", (int)*mask);
    TL_ERRNO_BEGIN(); int r = sigsuspend(&ds); TL_ERRNO_END();
    sig_trace("sigsuspend returned", 0);
    return r;
}
typedef struct { void *ss_sp; int ss_flags; int pad; size_t ss_size; } guest_stack_t;
static int b_sigaltstack(const guest_stack_t *ss, guest_stack_t *old)
{
    stack_t d, od;
    /* Android's MINSIGSTKSZ is 5 KB, Darwin's 32 KB: crashpad's smaller stack is kept for the guest to read back, not installed */
    static __thread guest_stack_t small;
    if (ss && !(ss->ss_flags & 2) && ss->ss_size < MINSIGSTKSZ) {
        if (old) { *old = small; if (!old->ss_sp) old->ss_flags = 2; }
        small = *ss; return 0;
    }
    if (!ss && old && small.ss_sp) { *old = small; return 0; }
    if (ss) { d.ss_sp = ss->ss_sp; d.ss_size = ss->ss_size; d.ss_flags = ss->ss_flags & 2 ? SS_DISABLE : 0; }
    TL_ERRNO_BEGIN(); int r = sigaltstack(ss ? &d : NULL, old ? &od : NULL); TL_ERRNO_END();
    if (old && r == 0) { old->ss_sp = od.ss_sp; old->ss_size = od.ss_size; old->ss_flags = od.ss_flags & SS_DISABLE ? 2 : 0; }
    return r;
}
static void note_signal(const char *how, int sig)
{
    if (sig == 6 || sig == 9 || sig == 11 || sig == 15 || sig == 3) tl_log_line("bionic: guest asked for signal %d (%s)", sig, how);
}
static int b_raise(int sig)
{
    note_signal("raise", sig);
    if (sig >= RT_FIRST && sig <= 64) return tl_rt_send_thread(pthread_self(), sig, 0, 0) ? -1 : 0;
    if (sig == 10) { rtq *q = rtq_self(); if (q) { pthread_mutex_lock(&g_rt_mu); q->usr1 = true; pthread_mutex_unlock(&g_rt_mu); } }
    int d = tl_signal_to_darwin(sig);
    if (d < 0) { tl_set_guest_errno(22); return -1; }
    return raise(d);
}

/* The guest mask's RT half plus the host mask for the rest, shared by
   pthread_sigmask and sigprocmask. */
int tl_rt_sigmask(int how, const uint64_t *set, uint64_t *old)
{
    rtq *q = rtq_self();
    uint64_t prev_rt = q ? q->blocked : 0;
    if (set && q) {
        uint64_t want = 0;
        for (int s2 = RT_FIRST; s2 <= 64; s2++) if (*set & (1ull << (s2 - 1))) want |= 1ull << (s2 - RT_FIRST);
        if (how == 0) q->blocked |= want;
        else if (how == 1) q->blocked &= ~want;
        else q->blocked = want;
    }
    uint32_t m = 0;
    if (set) for (int s2 = 1; s2 < 32; s2++) if (*set & (1ull << (s2 - 1))) { int d = tl_signal_to_darwin(s2); if (d > 0) m |= 1u << (d - 1); }
    sigset_t ds, od;
    memcpy(&ds, &m, sizeof(m));
    int dh = how == 0 ? SIG_BLOCK : how == 1 ? SIG_UNBLOCK : SIG_SETMASK;
    int r = pthread_sigmask(dh, set ? &ds : NULL, old ? &od : NULL);
    if (old) {
        uint32_t om; memcpy(&om, &od, sizeof(om));
        uint64_t g = 0;
        for (int s2 = 1; s2 < 32; s2++) if (om & (1u << (s2 - 1))) { int gs = tl_signal_from_darwin(s2); if (gs > 0 && gs < 64) g |= 1ull << (gs - 1); }
        for (int s2 = RT_FIRST; s2 <= 64; s2++) if (prev_rt & (1ull << (s2 - RT_FIRST))) g |= 1ull << (s2 - 1);
        *old = g;
    }
    if (set && q) {
        pthread_mutex_lock(&g_rt_mu);
        bool pending = q->n > 0 || g_rt_proc_n > 0;
        if (pending) q->carriers++;
        pthread_mutex_unlock(&g_rt_mu);
        if (pending) pthread_kill(pthread_self(), SIGUSR1);
    }
    return r;
}

/* sigwait for the RT half (and SIGUSR1 through its queue flag): waits on
   the queue condvar; standard signals in the set are the caller's host
   sigwait business (b_sigwaitinfo combines both). Returns the signal
   number, or -1 with the guest errno set. */
int tl_rt_sigwait(const uint64_t *set, void *ginfo, const struct timespec *timeout)
{
    rtq *q = rtq_self();
    struct timespec deadline = { 0, 0 };
    if (timeout) { clock_gettime(CLOCK_REALTIME, &deadline); deadline.tv_sec += timeout->tv_sec; deadline.tv_nsec += timeout->tv_nsec; if (deadline.tv_nsec >= 1000000000L) { deadline.tv_sec++; deadline.tv_nsec -= 1000000000L; } }
    pthread_mutex_lock(&g_rt_mu);
    for (;;) {
        int sig = 0, code = 0; int64_t val = 0;
        if (q) for (int i = 0; i < q->n; i++) {
            if (!(*set & (1ull << (q->e[i].sig - 1)))) continue;
            sig = q->e[i].sig; val = q->e[i].val; code = q->e[i].code;
            memmove(&q->e[i], &q->e[i + 1], (size_t)(q->n - i - 1) * sizeof(q->e[0])); q->n--;
            break;
        }
        if (!sig) for (int i = 0; i < g_rt_proc_n; i++) {
            if (!(*set & (1ull << (g_rt_proc[i].sig - 1)))) continue;
            sig = g_rt_proc[i].sig; val = g_rt_proc[i].val; code = g_rt_proc[i].code;
            memmove(&g_rt_proc[i], &g_rt_proc[i + 1], (size_t)(g_rt_proc_n - i - 1) * sizeof(g_rt_proc[0])); g_rt_proc_n--;
            break;
        }
        if (sig) {
            pthread_mutex_unlock(&g_rt_mu);
            if (ginfo) rt_fill_siginfo(ginfo, sig, val, code);
            return sig;
        }
        int r = timeout ? pthread_cond_timedwait(&g_rt_cv, &g_rt_mu, &deadline) : pthread_cond_wait(&g_rt_cv, &g_rt_mu);
        if (timeout && r != 0) { pthread_mutex_unlock(&g_rt_mu); tl_set_guest_errno(11); return -1; }
    }
}


/* ------------------------------------------------- raw Linux system calls */

/*
 * What `svc #0` and syscall() mean here: the arm64 Linux numbers a guest actually uses,
 * answered with Darwin's equivalents. Returns the result, or -errno in Linux numbering.
 */
#define FUT_BUCKETS 256

/*
 * A futex wakes exactly the threads waiting on the address it is given. Waking a whole hash bucket
 * instead would wake waiters on unrelated addresses, and primitives built on futexes -- Unity's
 * semaphores and job queues among them -- are allowed to rely on that: a thread that returns from
 * FUTEX_WAIT has been woken for *its* word. So each waiter queues itself with its address and its
 * own condition variable, and a wake picks the matching ones, oldest first.
 */
typedef struct fut_waiter { uint32_t *addr; bool woken; pthread_cond_t cv; struct fut_waiter *next; } fut_waiter;
static struct { pthread_mutex_t m; fut_waiter *head, *tail; } g_fut[FUT_BUCKETS] = {
#define B { PTHREAD_MUTEX_INITIALIZER, NULL, NULL }
#define B8 B,B,B,B,B,B,B,B
#define B64 B8,B8,B8,B8,B8,B8,B8,B8
    B64, B64, B64, B64,
#undef B64
#undef B8
#undef B
};

static int g_futex_trace = -1;

static void fut_unlink(size_t h, fut_waiter *w)
{
    fut_waiter **pp = &g_fut[h].head, *prev = NULL;
    while (*pp && *pp != w) { prev = *pp; pp = &(*pp)->next; }
    if (!*pp) return;
    *pp = w->next;
    if (g_fut[h].tail == w) g_fut[h].tail = prev;
}

/* Wake up to n threads waiting on addr. */
static long futex_wake(uint32_t *addr, long n)
{
    size_t h = ((uintptr_t)addr >> 2) % FUT_BUCKETS;
    long woken = 0;
    pthread_mutex_lock(&g_fut[h].m);
    fut_waiter *w = g_fut[h].head, *next;
    for (; w && woken < n; w = next) {
        next = w->next;
        if (w->addr != addr) continue;
        fut_unlink(h, w);
        w->woken = true;
        pthread_cond_signal(&w->cv);
        woken++;
    }
    pthread_mutex_unlock(&g_fut[h].m);
    return woken;
}
static long futex_call(uint32_t *addr, int op, uint32_t val, const struct timespec *to, uint32_t *addr2, uint32_t val3)
{
    int cmd = op & 127;
    if (g_futex_trace < 0) g_futex_trace = getenv("TL_FUTEX_TRACE") ? 1 : 0;
    size_t h = ((uintptr_t)addr >> 2) % FUT_BUCKETS;
    /* FUTEX_WAKE_OP: change *addr2, wake on addr, and on addr2 too if its old value passes the test. Qt's QSemaphore releases
       its waiters this way (GCompris waited forever on its sensors thread). */
    if (cmd == 5) {
        uint32_t opk = (val3 >> 28) & 7, cmp = (val3 >> 24) & 15;
        int32_t oparg = (int32_t)(val3 << 8) >> 20, cmparg = (int32_t)(val3 << 20) >> 20;
        if ((val3 >> 31) & 1) oparg = 1 << (oparg & 31);                         /* FUTEX_OP_OPARG_SHIFT */
        uint32_t old = __atomic_load_n(addr2, __ATOMIC_SEQ_CST), nw;
        do {
            switch (opk) { case 0: nw = (uint32_t)oparg; break; case 1: nw = old + (uint32_t)oparg; break; case 2: nw = old | (uint32_t)oparg; break;
                           case 3: nw = old & ~(uint32_t)oparg; break; case 4: nw = old ^ (uint32_t)oparg; break; default: return -38; }
        } while (!__atomic_compare_exchange_n(addr2, &old, nw, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST));
        int32_t o = (int32_t)old; bool pass;
        switch (cmp) { case 0: pass = o == cmparg; break; case 1: pass = o != cmparg; break; case 2: pass = o < cmparg; break;
                       case 3: pass = o <= cmparg; break; case 4: pass = o > cmparg; break; case 5: pass = o >= cmparg; break; default: return -38; }
        long woken = futex_wake(addr, (long)(int32_t)val);
        if (pass) woken += futex_wake(addr2, (long)(intptr_t)to);              /* val2 travels in the timeout argument */
        return woken;
    }
    /* FUTEX_REQUEUE / CMP_REQUEUE: the waiters that would move to addr2 are woken instead -- a futex's users take a wake-up
       they did not need, and nothing here keeps per-address queues to move them between */
    if (cmd == 3 || cmd == 4) {
        if (cmd == 4 && __atomic_load_n(addr, __ATOMIC_SEQ_CST) != val3) return -11;
        long woken = futex_wake(addr, (long)(int32_t)val);
        return woken + futex_wake(addr, (long)(intptr_t)to);
    }
    if (cmd == 1 || cmd == 10) {                                  /* FUTEX_WAKE / WAKE_BITSET */
        long woken = futex_wake(addr, (long)(int32_t)val);
        if (g_futex_trace) { char nm[32] = ""; pthread_getname_np(pthread_self(), nm, sizeof(nm)); tl_log_line("futex[%s]: WAKE addr=%p n=%d woke %ld", nm, (void *)addr, (int)val, woken); }
        return woken;
    }
    if (cmd == 0 || cmd == 9) {                                   /* FUTEX_WAIT / WAIT_BITSET */
        pthread_mutex_lock(&g_fut[h].m);
        if (__atomic_load_n(addr, __ATOMIC_SEQ_CST) != val) { pthread_mutex_unlock(&g_fut[h].m); return -11; }
        fut_waiter me = { .addr = addr, .woken = false, .cv = PTHREAD_COND_INITIALIZER, .next = NULL };
        if (g_fut[h].tail) g_fut[h].tail->next = &me; else g_fut[h].head = &me;
        g_fut[h].tail = &me;
        if (g_futex_trace) { char nm[32] = ""; pthread_getname_np(pthread_self(), nm, sizeof(nm)); tl_log_line("futex[%s]: WAIT addr=%p val=%#x", nm, (void *)addr, val); }
        long r = 0;
        struct timespec rel = {0};
        if (to) {
            rel = *to;
            if (cmd == 9) {                                       /* absolute: CLOCK_MONOTONIC unless the realtime flag is set */
                struct timespec now;
                clock_gettime((op & 256) ? CLOCK_REALTIME : CLOCK_MONOTONIC, &now);
                rel.tv_sec = to->tv_sec - now.tv_sec; rel.tv_nsec = to->tv_nsec - now.tv_nsec;
                if (rel.tv_nsec < 0) { rel.tv_sec--; rel.tv_nsec += 1000000000L; }
                if (rel.tv_sec < 0) { rel.tv_sec = 0; rel.tv_nsec = 0; }
            }
        }
        while (!me.woken) {
            if (!to) { pthread_cond_wait(&me.cv, &g_fut[h].m); continue; }
            if (pthread_cond_timedwait_relative_np(&me.cv, &g_fut[h].m, &rel) == ETIMEDOUT && !me.woken) { fut_unlink(h, &me); r = -110; break; }
            if (!me.woken) { rel.tv_sec = 0; rel.tv_nsec = 0; }   /* a spurious wake with a deadline: do not wait again past it */
        }
        pthread_mutex_unlock(&g_fut[h].m);
        pthread_cond_destroy(&me.cv);
        return r;
    }
    return -38;
}

static long linux_syscall_impl(long a0, long a1, long a2, long a3, long a4, long a5, long nr);
static int b_faccessat(int dirfd, const char *path, int mode, int flags);
long tl_linux_syscall(long a0, long a1, long a2, long a3, long a4, long a5, long nr)
{
    static int trace = -1;
    if (trace < 0) trace = getenv("TL_SYSCALL_TRACE") ? 1 : 0;
    long r = linux_syscall_impl(a0, a1, a2, a3, a4, a5, nr);
    if (trace) tl_log_line("syscall %ld(%#lx, %#lx, %#lx) -> %ld", nr, a0, a1, a2, r);
    return r;
}
static long linux_syscall_impl(long a0, long a1, long a2, long a3, long a4, long a5, long nr)
{
    (void)a4; (void)a5;
    switch (nr) {
    case 178: { uint64_t t = 0; pthread_threadid_np(NULL, &t); return (long)t; }       /* gettid */
    case 172: return getpid();
    case 173: return getppid();
    case 174: case 175: return TL_APP_UID;   /* getuid/geteuid: the app's uid, as libc and /proc/self/status say */
    case 176: case 177: return TL_APP_UID;   /* getgid/getegid */
    case 147: case 150: {                    /* getresuid/getresgid: real, effective and saved are the app's */
        int32_t *ids[3] = { (int32_t *)a0, (int32_t *)a1, (int32_t *)a2 };
        for (int i = 0; i < 3; i++) if (ids[i]) *ids[i] = TL_APP_UID;
        return 0;
    }
    case 149: case 151: {                    /* setresuid/setresgid: -1 keeps, the app's own id is accepted, another is refused */
        long ids[3] = { a0, a1, a2 };
        for (int i = 0; i < 3; i++) if (ids[i] != -1 && ids[i] != TL_APP_UID) return -1;   /* EPERM */
        return 0;
    }
    case 98:  return futex_call((uint32_t *)a0, (int)a1, (uint32_t)a2, (const struct timespec *)a3, (uint32_t *)a4, (uint32_t)a5);
    case 129: case 130: case 131: {                                                     /* kill, tkill, tgkill */
        int sig = nr == 131 ? (int)a2 : (int)a1;
        if (sig == 0) return 0;
        note_signal("kill/tgkill system call", sig);
        if (sig >= RT_FIRST && sig <= 64) {
            /* a tid we can name is this thread's own (guest tids are host tids here) */
            long tid = nr == 131 ? a1 : a0;
            if (nr == 129) return tl_rt_send_process(sig, 0, 0) ? -3 : 0;
            pthread_t t = tl_rt_thread_by_tid((uint32_t)tid);
            if (t) return tl_rt_send_thread(t, sig, 0, 0) ? -3 : 0;
            { uint64_t selftid = 0; pthread_threadid_np(NULL, &selftid); if (tid == (long)selftid) return tl_rt_send_thread(pthread_self(), sig, 0, 0) ? -3 : 0; }
            return tl_rt_send_process(sig, 0, 0) ? -3 : 0;
        }
        if (sig == 10) { rtq *q = rtq_self(); if (q) { pthread_mutex_lock(&g_rt_mu); q->usr1 = true; pthread_mutex_unlock(&g_rt_mu); } }
        int d = tl_signal_to_darwin(sig);
        if (d < 0) return -22;
        return raise(d) == 0 ? 0 : -3;
    }
    case 240: {                                                                          /* rt_tgsigqueueinfo */
        int sig = (int)a2;
        if (sig >= RT_FIRST && sig <= 64) {
            int64_t val = a3 ? *(int64_t *)((char *)a3 + 24) : 0;
            pthread_t t = tl_rt_thread_by_tid((uint32_t)a1);
            if (!t) t = pthread_self();
            return tl_rt_send_thread(t, sig, val, -1) ? -3 : 0;
        }
        return -22;
    }
    case 138: {                                                                          /* rt_sigqueueinfo */
        int sig = (int)a1;
        if (sig >= RT_FIRST && sig <= 64) {
            int64_t val = a2 ? *(int64_t *)((char *)a2 + 24) : 0;
            return tl_rt_send_process(sig, val, -1) ? -3 : 0;
        }
        return -22;
    }
    case 56: {                                                                          /* openat: only AT_FDCWD */
        if ((int)a0 != -100) return -38;
        int fd = b_open((const char *)a1, (int)a2, (unsigned)a3);
        return fd < 0 ? -*tl_guest_errno_ptr() : fd;
    }
    case 57: { vfd_release((int)a0); int r = close((int)a0); if (r == 0) tl_atomic_closed((int)a0); return r < 0 ? -tl_errno_to_guest(errno) : r; }
    case 63: { long r = read((int)a0, (void *)a1, (size_t)a2); return r < 0 ? -tl_errno_to_guest(errno) : r; }
    case 64: { long r = write((int)a0, (const void *)a1, (size_t)a2); return r < 0 ? -tl_errno_to_guest(errno) : r; }
    case 113: { int r = clock_gettime(clock_to_darwin((int)a0), (struct timespec *)a1); return r < 0 ? -tl_errno_to_guest(errno) : 0; }
    case 169: return b_gettimeofday((int64_t *)a0, (void *)a1);
    case 93: case 94: tl_log_line("bionic: exit(%ld) by raw system call", a0); exit((int)a0);
    case 278: arc4random_buf((void *)a0, (size_t)a1); return a1;                        /* getrandom */
    case 283: return 0;                                                                 /* membarrier */
    case 134: case 135: return 0;                                                       /* rt_sigaction, rt_sigprocmask: accepted */
    case 233: return 0;                                                                 /* madvise */
    case 122: case 123: return 0;                                                       /* sched_setaffinity / getaffinity */
    case 167: return 0;                                                                 /* prctl */
    case 160: { int tl_bionic_uname(void *); return tl_bionic_uname((void *)a0); }    /* uname: filled in, as the libc call is */
    case 47: {                                                                          /* fallocate: growing the file (Superpack maps it at its full size, then writes) */
        if (a1) return -95;
        struct stat st;
        if (fstat((int)a0, &st)) return -tl_errno_to_guest(errno);
        if (st.st_size >= a2 + a3) return 0;
        return ftruncate((int)a0, a2 + a3) ? -tl_errno_to_guest(errno) : 0;
    }
    case 48: { int r = b_faccessat((int)a0, (const char *)a1, (int)a2, (int)a3); return r < 0 ? -*tl_guest_errno_ptr() : 0; }   /* faccessat, flags and all */
    case 62: { off_t r = lseek((int)a0, (off_t)a1, (int)a2); return r < 0 ? -tl_errno_to_guest(errno) : (long)r; }
    case 101: { int r = nanosleep((const struct timespec *)a0, (struct timespec *)a1); return r < 0 ? -tl_errno_to_guest(errno) : 0; }
    case 124: sched_yield(); return 0;
    case 132: return 0;                                                                 /* sigaltstack: accepted (guest handlers are not installed) */
    /* memory and file status by raw system call (packers and protectors avoid libc): through the same shims as the calls */
    case 222: { void *r = b_mmap((void *)a0, (size_t)a1, (int)a2, (int)a3, (int)a4, a5); return r == (void *)-1 ? -*tl_guest_errno_ptr() : (long)r; }
    case 215: { int r = b_munmap((void *)a0, (size_t)a1); return r < 0 ? -*tl_guest_errno_ptr() : 0; }
    case 226: { int r = b_mprotect((void *)a0, (size_t)a1, (int)a2); return r < 0 ? -*tl_guest_errno_ptr() : 0; }
    case 79:  { int r = b_fstatat((int)a0, (const char *)a1, (guest_stat *)a2, (int)a3); return r < 0 ? -*tl_guest_errno_ptr() : 0; }
    case 80:  { int r = b_fstat((int)a0, (guest_stat *)a1); return r < 0 ? -*tl_guest_errno_ptr() : 0; }
    case 96: { uint64_t t = 0; pthread_threadid_np(NULL, &t); return (long)t; }        /* set_tid_address */
    case 99: return 0;                                                                  /* set_robust_list */
    case 117: return -1;                                                                /* ptrace: EPERM */
    default: break;
    }
    /* the rest, by the libc function bionic would have made the call through: called as the guest calls it (arguments in
       registers), -1 and errno turned into -errno as the kernel answers */
    {
        static const struct { short nr; const char *fn; } calls[] = {
            { 5, "setxattr" }, { 6, "lsetxattr" }, { 7, "fsetxattr" }, { 8, "getxattr" }, { 9, "lgetxattr" }, { 10, "fgetxattr" },
            { 11, "listxattr" }, { 12, "llistxattr" }, { 13, "flistxattr" }, { 14, "removexattr" }, { 15, "lremovexattr" }, { 16, "fremovexattr" },
            { 17, "getcwd" },
            { 19, "eventfd" }, { 20, "epoll_create1" }, { 21, "epoll_ctl" }, { 22, "epoll_pwait" }, { 23, "dup" }, { 24, "dup3" },
            { 25, "fcntl" }, { 29, "ioctl" }, { 32, "flock" }, { 34, "mkdirat" }, { 35, "unlinkat" }, { 37, "linkat" }, { 38, "renameat" },
            { 43, "fstatfs" }, { 46, "ftruncate" }, { 49, "chdir" }, { 50, "fchdir" }, { 52, "fchmod" }, { 53, "fchmodat" }, { 55, "fchown" },
            { 59, "pipe2" }, { 61, "getdents64" }, { 65, "readv" }, { 66, "writev" }, { 67, "pread64" }, { 68, "pwrite64" },
            { 71, "sendfile" }, { 73, "ppoll" }, { 78, "readlinkat" }, { 82, "fsync" }, { 83, "fdatasync" },
            { 85, "timerfd_create" }, { 86, "timerfd_settime" }, { 87, "timerfd_gettime" }, { 88, "utimensat" },
            { 114, "clock_getres" }, { 115, "clock_nanosleep" }, { 163, "getrlimit" }, { 164, "setrlimit" }, { 165, "getrusage" },
            { 166, "umask" }, { 179, "sysinfo" }, { 198, "socket" }, { 199, "socketpair" }, { 200, "bind" }, { 201, "listen" },
            { 202, "accept" }, { 203, "connect" }, { 204, "getsockname" }, { 205, "getpeername" }, { 206, "sendto" }, { 207, "recvfrom" },
            { 208, "setsockopt" }, { 209, "getsockopt" }, { 210, "shutdown" }, { 211, "sendmsg" }, { 212, "recvmsg" }, { 242, "accept4" },
            { 261, "prlimit64" }, { 281, "execveat" },
        };
        for (size_t i = 0; i < sizeof(calls) / sizeof(calls[0]); i++) {
            if (calls[i].nr != nr) continue;
            void *tl_bionic_find(const char *name);
            long (*f)(long, long, long, long, long, long) = (long (*)(long, long, long, long, long, long))tl_bionic_find(calls[i].fn);
            if (!f && nr == 261) f = (long (*)(long, long, long, long, long, long))tl_bionic_find("prlimit");
            if (!f) break;
            *tl_guest_errno_ptr() = 0;
            long r = f(a0, a1, a2, a3, a4, a5);
            if (nr == 166) return r;                                                    /* umask's answer is never an error */
            return r == -1 ? -(*tl_guest_errno_ptr() ? *tl_guest_errno_ptr() : 38) : r;
        }
    }
    char what[96];
    snprintf(what, sizeof(what), "raw system call %ld is not provided (ENOSYS)", nr);
    tl_note_once(what);
    return -38;
}

/* ------------------------------------------------------- poll, select, etc. */

/*
 * Apple's poll() does not work on character devices: asked about /dev/urandom it answers POLLNVAL (invalid), where Linux says "readable".
 * OpenSSL seeds its random generator by polling that device before reading it, so it never read anything and refused to make a TLS
 * connection ("PRNG not seeded"). A descriptor that is valid but that poll() refuses is asked again through select(), which does handle them.
 */
static int poll_devices_via_select(struct pollfd *fds, unsigned long n, int r)
{
    for (unsigned long i = 0; i < n; i++) {
        if (!(fds[i].revents & POLLNVAL) || fcntl(fds[i].fd, F_GETFD) < 0 || fds[i].fd >= FD_SETSIZE) continue;
        fd_set rs, ws; FD_ZERO(&rs); FD_ZERO(&ws);
        if (fds[i].events & POLLIN) FD_SET(fds[i].fd, &rs);
        if (fds[i].events & POLLOUT) FD_SET(fds[i].fd, &ws);
        struct timeval zero = { 0, 0 };
        int x = select(fds[i].fd + 1, &rs, &ws, NULL, &zero);
        short rev = 0;
        if (x > 0) { if (FD_ISSET(fds[i].fd, &rs)) rev |= POLLIN; if (FD_ISSET(fds[i].fd, &ws)) rev |= POLLOUT; }
        fds[i].revents = rev;
        if (!rev) r--;
    }
    return r;
}
static int b_poll(struct pollfd *fds, unsigned long n, int timeout)
{
    TL_ERRNO_BEGIN(); int r = poll(fds, (nfds_t)n, timeout); TL_ERRNO_END();
    if (r > 0) r = poll_devices_via_select(fds, n, r);
    for (unsigned long i = 0; i < n && i < 4; i++)
        if (net_trace_fd(fds[i].fd)) { tl_log_line("net: poll(%lu fds, fd[%lu] %d ev %#x, timeout %d) -> %d rev %#x", n, i, fds[i].fd, fds[i].events, timeout, r, r > 0 ? fds[i].revents : 0); break; }
    return r;
}
static int b_select(int n, fd_set *r, fd_set *w, fd_set *e, struct timeval *tv)
{
    TL_ERRNO_BEGIN(); int x = select(n, r, w, e, tv); int er = errno; TL_ERRNO_END();
    if (net_trace_fd(n - 1)) tl_log_line("net: select(%d, %s%s) -> %d", n, r ? "r" : "", w ? "w" : "", x);
    { static int tr = -1, said; if (tr < 0) tr = getenv("TL_FILE_TRACE") ? atoi(getenv("TL_FILE_TRACE")) : 0; if (tr && said++ < 40) tl_log_line("file: select(%d, %s%s%s, timeout %ldus) -> %d errno %d", n, r ? "r" : "", w ? "w" : "", e ? "e" : "", tv ? (long)tv->tv_sec * 1000000 + tv->tv_usec : -1L, x, x < 0 ? er : 0); }
    return x;
}
static void b___FD_SET_chk(int fd, uint64_t *set, size_t size)
{
    if (fd < 0 || (size_t)fd >= size * 8) { tl_log_line("bionic: __FD_SET_chk: fd %d out of range", fd); abort(); }
    set[fd / 64] |= 1ull << (fd % 64);
}
static int b___FD_ISSET_chk(int fd, const uint64_t *set, size_t size)
{
    if (fd < 0 || (size_t)fd >= size * 8) { tl_log_line("bionic: __FD_ISSET_chk: fd %d out of range", fd); abort(); }
    return (set[fd / 64] >> (fd % 64)) & 1;
}
/* The guest's cmsghdr is 16 bytes (size_t len, int level, int type) and its messages
 * align to 8, as bionic's CMSG macros lay them out. */
typedef struct { size_t cmsg_len; int cmsg_level; int cmsg_type; } guest_cmsghdr;
typedef struct { void *msg_name; int msg_namelen; void *msg_iov; size_t msg_iovlen; void *msg_control; size_t msg_controllen; int msg_flags; } guest_msghdr;
static void *b___cmsg_nxthdr(void *msg, void *cmsg)
{
    guest_msghdr *m = (guest_msghdr *)msg;
    guest_cmsghdr *c = (guest_cmsghdr *)cmsg;
    if (!m || !c || !m->msg_control) return NULL;
    if (c->cmsg_len < sizeof(guest_cmsghdr)) return NULL;   /* a zero-length header ends the walk, as glibc's does */
    guest_cmsghdr *next = (guest_cmsghdr *)((char *)c + ((c->cmsg_len + 7) & ~(size_t)7));
    char *end = (char *)m->msg_control + m->msg_controllen;
    if ((char *)next + sizeof(guest_cmsghdr) > end) return NULL;
    if ((char *)next + ((next->cmsg_len + 7) & ~(size_t)7) > end) return NULL;
    return next;
}

/* getdents64: Linux's raw directory read (a file manager's native engine lists folders
 * this way). Entries are linux_dirent64 records -- inode, offset to the next entry,
 * record length, type, name -- filled from the host's readdir of a dup of the guest's
 * descriptor. The stream is kept per descriptor (its position is the fd's position, as
 * lseek rewinds it) and the descriptor's identity is checked, so a reused fd number
 * never inherits a stale stream. */
typedef struct { DIR *dir; dev_t dev; ino_t ino; } dents_stream;
static dents_stream g_dents[4096];
static void dents_release(int fd)
{
    if (fd < 0 || fd >= 4096 || !g_dents[fd].dir) return;
    closedir(g_dents[fd].dir);
    g_dents[fd].dir = NULL;
}
static bool dents_seek(int fd, long off, int whence)
{
    if (fd < 0 || fd >= 4096 || !g_dents[fd].dir) return false;
    if (whence == 0) { if (off == 0) rewinddir(g_dents[fd].dir); else seekdir(g_dents[fd].dir, off); return true; }
    return false;
}
static int b_getdents64(int fd, void *buf, unsigned count)
{
    if (fd < 0 || fd >= 4096 || !buf) { tl_set_guest_errno(9); return -1; }   /* EBADF */
    struct stat st;
    TL_ERRNO_BEGIN(); int sr = fstat(fd, &st); TL_ERRNO_END();
    if (sr != 0) return -1;
    if (!S_ISDIR(st.st_mode)) { tl_set_guest_errno(20); return -1; }   /* ENOTDIR */
    dents_stream *ds = &g_dents[fd];
    if (ds->dir && (ds->dev != st.st_dev || ds->ino != st.st_ino)) dents_release(fd);
    if (!ds->dir) {
        TL_ERRNO_BEGIN(); int dupfd = dup(fd); TL_ERRNO_END();
        if (dupfd < 0) return -1;
        ds->dir = fdopendir(dupfd);
        if (!ds->dir) { close(dupfd); tl_set_guest_errno(20); return -1; }
        ds->dev = st.st_dev; ds->ino = st.st_ino;
    }
    char *out = (char *)buf;
    unsigned used = 0;
    for (;;) {
        long pos = telldir(ds->dir);
        errno = 0;
        struct dirent *de = readdir(ds->dir);
        if (!de) {
            if (errno) { tl_set_guest_errno(tl_errno_to_guest(errno)); return used ? (int)used : -1; }
            break;
        }
        size_t nl = strlen(de->d_name);
        unsigned reclen = (unsigned)((19 + nl + 1 + 7) & ~(size_t)7);
        if (reclen > count) { tl_set_guest_errno(22); return -1; }   /* EINVAL: the buffer cannot hold one entry */
        if (used + reclen > count) { seekdir(ds->dir, pos); break; }
        char *rec = out + used;
        uint64_t ino = de->d_ino;
        int64_t off = (int64_t)telldir(ds->dir);
        memcpy(rec, &ino, 8);
        memcpy(rec + 8, &off, 8);
        uint16_t rl = (uint16_t)reclen;
        memcpy(rec + 16, &rl, 2);
        rec[18] = (char)de->d_type;   /* the DT_* values agree between Linux and Darwin */
        memcpy(rec + 19, de->d_name, nl + 1);
        used += reclen;
    }
    return (int)used;
}

/* Extended attributes: the host's, by the same names (Linux's XATTR_CREATE 1 /
 * XATTR_REPLACE 2 map onto Darwin's; the l* forms do not follow links). The one name
 * the host cannot answer is the SELinux label: every file here carries the app's own,
 * as an unprivileged app's files do, and setting one is refused. */
static const char k_selinux_label[] = "u:r:untrusted_app:s0:c512,c768";
static bool xattr_is_selinux(const char *name) { return name && !strcmp(name, "security.selinux"); }
typedef struct { const char *path; int fd; int opts; } xattr_ctx;
static long xattr_get_host(xattr_ctx *c, const char *name, void *value, size_t size)
{
    if (c->fd >= 0) return fgetxattr(c->fd, name, value, size, 0, c->opts);
    char b[1024];
    return getxattr(tl_path_resolve(c->path, b, sizeof(b)), name, value, size, 0, c->opts);
}
static long xattr_get(xattr_ctx *c, const char *name, void *value, size_t size)
{
    if (xattr_is_selinux(name)) {
        size_t need = sizeof(k_selinux_label);   /* with the NUL, as the kernel returns it */
        if (size == 0) return (long)need;
        if (size < need) { tl_set_guest_errno(34); return -1; }   /* ERANGE */
        memcpy(value, k_selinux_label, need);
        return (long)need;
    }
    TL_ERRNO_BEGIN(); long r = xattr_get_host(c, name, value, size); TL_ERRNO_END();
    return r;
}
static long b_getxattr(const char *p, const char *n, void *v, size_t s) { xattr_ctx c = { p, -1, 0 }; return xattr_get(&c, n, v, s); }
static long b_lgetxattr(const char *p, const char *n, void *v, size_t s) { xattr_ctx c = { p, -1, XATTR_NOFOLLOW }; return xattr_get(&c, n, v, s); }
static long b_fgetxattr(int fd, const char *n, void *v, size_t s) { xattr_ctx c = { NULL, fd, 0 }; return xattr_get(&c, n, v, s); }
static int xattr_set(xattr_ctx *c, const char *name, const void *value, size_t size, int flags)
{
    if (xattr_is_selinux(name)) { tl_set_guest_errno(1); return -1; }   /* EPERM, as for an unprivileged app */
    int hf = c->opts;
    if (flags & 1) hf |= XATTR_CREATE;
    if (flags & 2) hf |= XATTR_REPLACE;
    TL_ERRNO_BEGIN();
    int r;
    if (c->fd >= 0) r = fsetxattr(c->fd, name, value, size, 0, hf);
    else { char b[1024]; r = setxattr(tl_path_resolve(c->path, b, sizeof(b)), name, value, size, 0, hf); }
    TL_ERRNO_END();
    return r;
}
static int b_setxattr(const char *p, const char *n, const void *v, size_t s, int f) { xattr_ctx c = { p, -1, 0 }; return xattr_set(&c, n, v, s, f); }
static int b_lsetxattr(const char *p, const char *n, const void *v, size_t s, int f) { xattr_ctx c = { p, -1, XATTR_NOFOLLOW }; return xattr_set(&c, n, v, s, f); }
static int b_fsetxattr(int fd, const char *n, const void *v, size_t s, int f) { xattr_ctx c = { NULL, fd, 0 }; return xattr_set(&c, n, v, s, f); }
static long xattr_list_host(xattr_ctx *c, char *list, size_t size)
{
    if (c->fd >= 0) return flistxattr(c->fd, list, size, c->opts);
    char b[1024];
    return listxattr(tl_path_resolve(c->path, b, sizeof(b)), list, size, c->opts);
}
static long xattr_list(xattr_ctx *c, char *list, size_t size)
{
    TL_ERRNO_BEGIN(); long r = xattr_list_host(c, NULL, 0); TL_ERRNO_END();
    if (r < 0) return r;
    size_t extra = sizeof("security.selinux");   /* the label's name, with its NUL */
    if (size == 0) return r + (long)extra;
    if (size < (size_t)r + extra) { tl_set_guest_errno(34); return -1; }   /* ERANGE */
    TL_ERRNO_BEGIN(); r = xattr_list_host(c, list, size - extra); TL_ERRNO_END();
    if (r < 0) return r;
    memcpy(list + r, "security.selinux", extra);
    return r + (long)extra;
}
static long b_listxattr(const char *p, char *l, size_t s) { xattr_ctx c = { p, -1, 0 }; return xattr_list(&c, l, s); }
static long b_llistxattr(const char *p, char *l, size_t s) { xattr_ctx c = { p, -1, XATTR_NOFOLLOW }; return xattr_list(&c, l, s); }
static long b_flistxattr(int fd, char *l, size_t s) { xattr_ctx c = { NULL, fd, 0 }; return xattr_list(&c, l, s); }
static int xattr_remove(xattr_ctx *c, const char *name)
{
    if (xattr_is_selinux(name)) { tl_set_guest_errno(1); return -1; }
    TL_ERRNO_BEGIN();
    int r;
    if (c->fd >= 0) r = fremovexattr(c->fd, name, c->opts);
    else { char b[1024]; r = removexattr(tl_path_resolve(c->path, b, sizeof(b)), name, c->opts); }
    TL_ERRNO_END();
    return r;
}
static int b_removexattr(const char *p, const char *n) { xattr_ctx c = { p, -1, 0 }; return xattr_remove(&c, n); }
static int b_lremovexattr(const char *p, const char *n) { xattr_ctx c = { p, -1, XATTR_NOFOLLOW }; return xattr_remove(&c, n); }
static int b_fremovexattr(int fd, const char *n) { xattr_ctx c = { NULL, fd, 0 }; return xattr_remove(&c, n); }

/* Linux-only facilities. Failing cleanly is the honest answer until something needs more. */
static int stub_enosys_i(const char *what)
{
    char note[96]; snprintf(note, sizeof(note), "%s is not provided (ENOSYS)", what);
    tl_note_once(note);
    tl_set_guest_errno(38);
    return -1;
}
static int b_inotify_init(void) { return stub_enosys_i("inotify_init"); }
static int b_inotify_add_watch(int a, const char *b, unsigned c) { (void)a; (void)b; (void)c; return stub_enosys_i("inotify_add_watch"); }

/* fts(3): bionic's directory walk. WeChat's libwechatcommon imports it globally (cache/file sweeps at start-up);
 * unbound it was a stub returning NULL, so the walk silently did nothing or faulted on the NULL. Entries carry
 * bionic's FTSENT layout and a guest-layout stat. The walk never chdirs (FTS_NOCHDIR semantics always), honours
 * PHYSICAL/LOGICAL stat choice, NOSTAT, SEEDOT and XDEV, and returns directories pre-order with a post-order
 * FTS_DP, as bionic does. */
typedef struct tl_ftsent {
    struct tl_ftsent *cycle, *parent, *link;
    long number;
    void *pointer;
    char *accpath;
    char *path;
    int err_no;
    int symfd;
    unsigned short pathlen, namelen;
    uint64_t ino, dev, nlink;
    short level;
    unsigned short info, flags, instr;
    guest_stat *statp;
    char name[1];
} tl_ftsent;
typedef struct tl_fts {
    int options;
    dev_t root_dev;
    struct tl_fts_node { char *path; short level; bool post; } *stack;
    size_t nstack, cap;
    tl_ftsent *cur;
    guest_stat cur_stat;
    char *cur_path;
} tl_fts;
static void fts_push(tl_fts *f, const char *path, short level, bool post)
{
    if (f->nstack == f->cap) { f->cap = f->cap ? f->cap * 2 : 64; f->stack = realloc(f->stack, f->cap * sizeof(*f->stack)); }
    f->stack[f->nstack].path = strdup(path);
    f->stack[f->nstack].level = level;
    f->stack[f->nstack].post = post;
    f->nstack++;
}
static tl_ftsent *fts_make(tl_fts *f, const char *path, short level, unsigned short info, const struct stat *st, int err)
{
    const char *base = strrchr(path, '/');
    base = base ? base + 1 : path;
    if (!*base) base = path;
    size_t nl = strlen(base);
    tl_ftsent *e = calloc(1, sizeof(tl_ftsent) + nl);
    memcpy(e->name, base, nl + 1);
    free(f->cur_path);
    f->cur_path = strdup(path);
    e->path = f->cur_path;
    e->accpath = f->cur_path;
    e->pathlen = (unsigned short)strlen(path);
    e->namelen = (unsigned short)nl;
    e->level = level;
    e->info = info;
    e->err_no = err;
    if (st) {
        fill_stat(&f->cur_stat, st);
        e->statp = &f->cur_stat;
        e->ino = (uint64_t)st->st_ino; e->dev = (uint64_t)st->st_dev; e->nlink = (uint64_t)st->st_nlink;
    }
    free(f->cur);
    f->cur = e;
    return e;
}
static tl_fts *b_fts_open(char *const *paths, int options, void *compar)
{
    (void)compar;
    if (!paths || !paths[0]) { tl_set_guest_errno(22); return NULL; }
    tl_fts *f = calloc(1, sizeof(tl_fts));
    f->options = options;
    int n = 0;
    while (paths[n]) n++;
    for (int i = n - 1; i >= 0; i--) fts_push(f, paths[i], 0, false);
    struct stat st;
    f->root_dev = stat(paths[0], &st) == 0 ? st.st_dev : 0;
    return f;
}
static tl_ftsent *b_fts_read(tl_fts *f)
{
    if (!f) return NULL;
    while (f->nstack) {
        struct tl_fts_node node = f->stack[--f->nstack];
        if (node.post) {
            struct stat st;
            bool ok = stat(node.path, &st) == 0;
            tl_ftsent *e = fts_make(f, node.path, node.level, 6 /* FTS_DP */, ok ? &st : NULL, 0);
            free(node.path);
            return e;
        }
        struct stat lst;
        if (lstat(node.path, &lst) != 0) {
            int e0 = errno;
            tl_ftsent *e = fts_make(f, node.path, node.level, 10 /* FTS_NS */, NULL, e0);
            free(node.path);
            return e;
        }
        bool is_link = S_ISLNK(lst.st_mode);
        struct stat st = lst;
        if (is_link && (f->options & 0x001)) {           /* FTS_LOGICAL */
            if (stat(node.path, &st) != 0) {
                tl_ftsent *e = fts_make(f, node.path, node.level, 13 /* FTS_SLNONE */, &lst, errno);
                free(node.path);
                return e;
            }
            is_link = false;
        }
        bool is_dir = S_ISDIR(st.st_mode);
        unsigned short info = is_link ? 12 /* FTS_SL */ : is_dir ? 1 /* FTS_D */ : S_ISREG(st.st_mode) ? 8 /* FTS_F */ : 3 /* FTS_DEFAULT */;
        if (f->options & 0x004) { info = is_dir ? 1 : 11 /* FTS_NSOK */; }   /* FTS_NOSTAT */
        tl_ftsent *e = fts_make(f, node.path, node.level, info, (f->options & 0x004) ? NULL : &st, 0);
        if (is_dir && !(f->options & 0x020 && node.level > 0 && st.st_dev != f->root_dev)) {
            DIR *d = opendir(node.path);
            if (!d) { e->info = 4 /* FTS_DNR */; e->err_no = errno; free(node.path); return e; }
            char **names = NULL; size_t nn = 0, nc = 0;
            struct dirent *de;
            while ((de = readdir(d)) != NULL) {
                if (!(f->options & 0x010) && (!strcmp(de->d_name, ".") || !strcmp(de->d_name, ".."))) continue;
                if (nn == nc) { nc = nc ? nc * 2 : 32; names = realloc(names, nc * sizeof(char *)); }
                names[nn++] = strdup(de->d_name);
            }
            closedir(d);
            fts_push(f, node.path, node.level, true);
            for (size_t i = nn; i-- > 0;) {
                char child[PATH_MAX];
                snprintf(child, sizeof(child), "%s/%s", node.path, names[i]);
                fts_push(f, child, (short)(node.level + 1), false);
                free(names[i]);
            }
            free(names);
        }
        free(node.path);
        return e;
    }
    return NULL;
}
static int b_fts_set(tl_fts *f, tl_ftsent *e, int instr)
{
    if (!f || !e) return -1;
    if (instr == 4 /* FTS_SKIP */ && f->nstack) {
        /* the top of the stack is this directory's post-order entry; drop its pending children */
        char *dir = f->cur_path;
        while (f->nstack) {
            struct tl_fts_node *t = &f->stack[f->nstack - 1];
            if (t->post && dir && !strcmp(t->path, dir)) break;
            if (t->level <= e->level) break;
            free(t->path);
            f->nstack--;
        }
    }
    return 0;
}
static int b_fts_close(tl_fts *f)
{
    if (!f) return -1;
    for (size_t i = 0; i < f->nstack; i++) free(f->stack[i].path);
    free(f->stack);
    free(f->cur);
    free(f->cur_path);
    free(f);
    return 0;
}
/* BoringSSL's allocator hooks (libflutter imports them weak from libcrypto): malloc-backed, as libcrypto's are. */
static void *b_OPENSSL_memory_alloc(size_t n) { return malloc(n ? n : 1); }
static void b_OPENSSL_memory_free(void *p) { free(p); }
static size_t b_OPENSSL_memory_get_size(void *p) { return p ? malloc_size(p) : 0; }
static int b_close_range(unsigned int first, unsigned int last, int flags)
{
    (void)flags;
    if (last > (1u << 20)) last = 1u << 20;
    for (unsigned int fd = first; fd <= last; fd++) { vfd_release((int)fd); close((int)fd); }
    return 0;
}
/* The guest's group and protocol tables: the handful of entries Android itself answers with.
 * Unknown names/ids are "not found", as before; a stub returning a garbage pointer would be worse. */
typedef struct { char *gr_name; char *gr_passwd; unsigned gr_gid; char **gr_mem; } guest_group;
typedef struct { char *p_name; char **p_aliases; int p_proto; } guest_protoent;
static char *g_empty_names[] = { NULL };
struct tl_group_ent { const char *name; unsigned gid; };
static const struct tl_group_ent g_groups[] = {
    { "root", 0 }, { "system", 1000 }, { "shell", 2000 }, { "u0_a100", TL_APP_UID },
};
static guest_group g_group_out;
static void *group_by(unsigned gid, const char *name)
{
    for (size_t i = 0; i < sizeof(g_groups) / sizeof(g_groups[0]); i++) {
        if (name ? !strcmp(g_groups[i].name, name) : g_groups[i].gid == gid) {
            g_group_out.gr_name = (char *)g_groups[i].name;
            g_group_out.gr_passwd = (char *)"x";
            g_group_out.gr_gid = g_groups[i].gid;
            g_group_out.gr_mem = g_empty_names;
            return &g_group_out;
        }
    }
    tl_set_guest_errno(2);
    return NULL;
}
static void *b_getgrgid(unsigned int gid) { return group_by(gid, NULL); }
static void *b_getgrnam(const char *name) { return name ? group_by(0, name) : NULL; }
static int group_r(unsigned gid, const char *name, void *grp, char *buf, size_t len, void **result)
{
    if (result) *result = NULL;
    const struct tl_group_ent *found = NULL;
    for (size_t i = 0; i < sizeof(g_groups) / sizeof(g_groups[0]); i++)
        if (name ? !strcmp(g_groups[i].name, name) : g_groups[i].gid == gid) { found = &g_groups[i]; break; }
    if (!found) return 0;
    size_t nl = strlen(found->name) + 1;
    size_t need = nl + 2 + sizeof(char *) + 8;
    if (!buf || len < need) return 34;   /* ERANGE */
    guest_group *g = grp;
    char *p = buf;
    g->gr_name = p; memcpy(p, found->name, nl); p += nl;
    g->gr_passwd = p; *p++ = 'x'; *p++ = 0;
    p = (char *)(((uintptr_t)p + 7) & ~(uintptr_t)7);
    char **mem = (char **)p; mem[0] = NULL;
    g->gr_mem = mem;
    g->gr_gid = found->gid;
    if (result) *result = g;
    return 0;
}
static int b_getgrgid_r(unsigned int gid, void *grp, char *buf, size_t len, void **result) { return group_r(gid, NULL, grp, buf, len, result); }
static int b_getgrnam_r(const char *name, void *grp, char *buf, size_t len, void **result) { return name ? group_r(0, name, grp, buf, len, result) : 22; }
static const struct { const char *name; int proto; } g_protos[] = {
    { "icmp", 1 }, { "tcp", 6 }, { "udp", 17 }, { "raw", 255 },
};
static guest_protoent g_proto_out;
static void *proto_by(int proto, const char *name)
{
    for (size_t i = 0; i < sizeof(g_protos) / sizeof(g_protos[0]); i++) {
        if (name ? !strcmp(g_protos[i].name, name) : g_protos[i].proto == proto) {
            g_proto_out.p_name = (char *)g_protos[i].name;
            g_proto_out.p_aliases = g_empty_names;
            g_proto_out.p_proto = g_protos[i].proto;
            return &g_proto_out;
        }
    }
    return NULL;
}
static void *b_getprotobynumber(int proto) { return proto_by(proto, NULL); }
static void *b_getprotobyname(const char *name) { return name ? proto_by(0, name) : NULL; }
static void *b_getpwuid(unsigned int uid) { (void)uid; tl_set_guest_errno(2); return NULL; }
static void *b_getpwnam(const char *name) { (void)name; tl_set_guest_errno(2); return NULL; }
static int b_getpwuid_r(unsigned int uid, void *pwd, char *buf, size_t len, void **result)
{
    (void)uid; (void)pwd; (void)buf; (void)len;
    if (result) *result = NULL;
    return 2;
}
static int b_getpwnam_r(const char *name, void *pwd, char *buf, size_t len, void **result)
{
    (void)name; (void)pwd; (void)buf; (void)len;
    if (result) *result = NULL;
    return 2;
}
/* Executing another program would replace the core itself; Chromium's child-process
 * spawn goes through services, not exec, so an honest ENOSYS is the right answer. */
static int b_execvpe(const char *path, char *const argv[], char *const envp[])
{
    (void)path; (void)argv; (void)envp;
    tl_set_guest_errno(38);
    return -1;
}
static int b_isinf(double x) { return __builtin_isinf(x); }
static int b_isnan(double x) { return __builtin_isnan(x); }
static int b_isinff(float x) { return __builtin_isinf(x); }
static int b_isnanf(float x) { return __builtin_isnan(x); }
/* C++ thread_local init wrappers (_ZTH...) that a guest library expects from a sibling
 * DSO (Kiwi's libchrome expects ANGLE's and V8's from libEGL/libchrome's other halves,
 * which the core's own ANGLE replaces). Each wrapper returns the address of a
 * zero-initialised per-thread slot; the guest code stores its pointer/flag there before
 * reading, exactly as it does with the real variable. */
static pthread_key_t g_tls_slot_keys[4];
static void tl_tls_slot_keys_init(void)
{
    for (int i = 0; i < 4; i++) pthread_key_create(&g_tls_slot_keys[i], free);
}
static void *tl_tls_slot(int which)
{
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, tl_tls_slot_keys_init);
    void *p = pthread_getspecific(g_tls_slot_keys[which]);
    if (!p) { p = calloc(1, 16); pthread_setspecific(g_tls_slot_keys[which], p); }
    return p;
}
static void *b_zth_gl_context(void) { return tl_tls_slot(0); }
static void *b_zth_egl_thread(void) { return tl_tls_slot(1); }
static void *b_zth_v8_wasm(void) { return tl_tls_slot(2); }
static void *b_zth_re2(void) { return tl_tls_slot(3); }

const tl_bionic_entry tl_tab_io[] = {
    TL_WRAP("fts_open", b_fts_open), TL_WRAP("fts_read", b_fts_read), TL_WRAP("fts_set", b_fts_set), TL_WRAP("fts_close", b_fts_close),
    TL_WRAP("OPENSSL_memory_alloc", b_OPENSSL_memory_alloc), TL_WRAP("OPENSSL_memory_free", b_OPENSSL_memory_free), TL_WRAP("OPENSSL_memory_get_size", b_OPENSSL_memory_get_size),
    TL_WRAP("close_range", b_close_range),
    TL_WRAP("getgrgid", b_getgrgid), TL_WRAP("getgrgid_r", b_getgrgid_r),
    TL_WRAP("getgrnam", b_getgrnam), TL_WRAP("getgrnam_r", b_getgrnam_r),
    TL_WRAP("getprotobynumber", b_getprotobynumber), TL_WRAP("getprotobyname", b_getprotobyname),
    TL_WRAP("memfd_create", b_memfd_create), TL_WRAP("readahead", b_readahead),
    TL_WRAP("gzopen", b_gzopen), TL_WRAP("gzopen64", b_gzopen),
    TL_DIRECT(gzdopen), TL_DIRECT(gzclose), TL_DIRECT(gzread), TL_DIRECT(gzwrite), TL_DIRECT(gzgets), TL_DIRECT(gzputs),
    TL_DIRECT(gzputc), TL_DIRECT(gzgetc), TL_DIRECT(gzungetc), TL_DIRECT(gzeof), TL_DIRECT(gzrewind), TL_DIRECT(gzflush),
    TL_DIRECT(gzseek), TL_WRAP("gzseek64", b_gzseek64), TL_DIRECT(gztell), TL_WRAP("gztell64", b_gztell64), TL_DIRECT(gzoffset), TL_WRAP("gzoffset64", b_gzoffset64),
    TL_DIRECT(gzerror), TL_DIRECT(gzclearerr), TL_DIRECT(gzsetparams), TL_DIRECT(gzbuffer),
    TL_WRAP("getpwuid", b_getpwuid), TL_WRAP("getpwnam", b_getpwnam),
    TL_WRAP("getpwuid_r", b_getpwuid_r), TL_WRAP("getpwnam_r", b_getpwnam_r),
    TL_WRAP("execvpe", b_execvpe),
    TL_WRAP("isinf", b_isinf), TL_WRAP("isnan", b_isnan), TL_WRAP("isinff", b_isinff), TL_WRAP("isnanf", b_isnanf),
    TL_WRAP("_ZTHN2gl20gCurrentValidContextE", b_zth_gl_context),
    TL_WRAP("_ZTHN3egl14gCurrentThreadE", b_zth_egl_thread),
    TL_WRAP("_ZTHN2v88internal12trap_handler21g_thread_in_wasm_codeE", b_zth_v8_wasm),
    TL_WRAP("_ZTHN3re25hooks7contextE", b_zth_re2),
    TL_WRAP("open", b_open), TL_WRAP("__open_2", b___open_2), TL_WRAP("close", b_close), TL_WRAP("read", b_read),
    TL_WRAP("__read_chk", b___read_chk), TL_WRAP("write", b_write), TL_WRAP("__write_chk", b___write_chk), TL_WRAP("writev", b_writev),
    TL_WRAP("pread64", b_pread64), TL_WRAP("pwrite64", b_pwrite64), TL_WRAP("pread", b_pread64), TL_WRAP("pwrite", b_pwrite64), TL_WRAP("__pread64_chk", b___pread64_chk), TL_WRAP("__pwrite64_chk", b___pwrite64_chk), TL_WRAP("__pwrite_chk", b___pwrite64_chk), TL_WRAP("__pread_chk", b___pread64_chk), TL_WRAP("lseek", b_lseek), TL_WRAP("lseek64", b_lseek),
    TL_WRAP("dup", b_dup), TL_WRAP("dup2", b_dup2), TL_WRAP("pipe", b_pipe), TL_WRAP("fsync", b_fsync), TL_WRAP("fdatasync", b_fsync),
    TL_WRAP("mkfifo", b_mkfifo), TL_WRAP("mknod", b_mknod), TL_WRAP("mknodat", b_mknodat), TL_WRAP("mkfifoat", b_mkfifoat),
    TL_WRAP("eventfd_write", b_eventfd_write), TL_WRAP("eventfd_read", b_eventfd_read), TL_WRAP("setmntent", b_setmntent),
    TL_WRAP("getmntent", b_getmntent), TL_WRAP("getmntent_r", b_getmntent_r), TL_WRAP("endmntent", b_endmntent),
    TL_WRAP("ftruncate", b_ftruncate), TL_WRAP("ftruncate64", b_ftruncate), TL_WRAP("truncate", b_truncate), TL_WRAP("truncate64", b_truncate), TL_WRAP("isatty", b_isatty), TL_WRAP("flock", b_flock),
    TL_WRAP("unlink", b_unlink), TL_WRAP("rmdir", b_rmdir), TL_WRAP("mkdir", b_mkdir), TL_WRAP("access", b_access),
    TL_WRAP("chmod", b_chmod), TL_WRAP("fchmod", b_fchmod), TL_WRAP("link", b_link), TL_WRAP("symlink", b_symlink),
    TL_WRAP("readlink", b_readlink), TL_WRAP("realpath", b_realpath), TL_WRAP("getcwd", b_getcwd), TL_WRAP("__getcwd_chk", b___getcwd_chk),
    TL_WRAP("utimes", b_utimes), TL_WRAP("utime", b_utime), TL_WRAP("futimens", b_futimens),
    TL_WRAP("__umask_chk", b___umask_chk), TL_WRAP("sendfile", b_sendfile), TL_WRAP("sendfile64", b_sendfile),
    TL_WRAP("stat", b_stat), TL_WRAP("fstatat", b_fstatat), TL_WRAP("fstatat64", b_fstatat), TL_WRAP("lstat", b_lstat), TL_WRAP("fstat", b_fstat), TL_WRAP("lstat64", b_lstat), TL_WRAP("fstat64", b_fstat), TL_WRAP("statfs", b_statfs), TL_WRAP("statfs64", b_statfs), TL_WRAP("fstatfs", b_fstatfs), TL_WRAP("fstatfs64", b_fstatfs),
    TL_WRAP("fcntl", b_fcntl), TL_WRAP("ioctl", b_ioctl),
    TL_WRAP("scandir", b_scandir), TL_WRAP("alphasort", b_alphasort), TL_WRAP("versionsort", b_alphasort), TL_WRAP("opendir", b_opendir), TL_WRAP("fdopendir", b_fdopendir), TL_WRAP("dirfd", b_dirfd), TL_WRAP("rewinddir", b_rewinddir), TL_WRAP("readdir", b_readdir), TL_WRAP("readdir_r", b_readdir_r), TL_WRAP("readdir64_r", b_readdir_r), TL_WRAP("closedir", b_closedir),
    TL_WRAP("mmap", b_mmap), TL_WRAP("mmap64", b_mmap), TL_WRAP("readdir64", b_readdir), TL_WRAP("munmap", b_munmap), TL_WRAP("mprotect", b_mprotect), TL_WRAP("madvise", b_madvise),
    TL_WRAP("mremap", b_mremap),
    TL_WRAP("clock_gettime", b_clock_gettime), TL_WRAP("clock_getres", b_clock_getres), TL_WRAP("gettimeofday", b_gettimeofday),
    TL_WRAP("nanosleep", b_nanosleep), TL_WRAP("clock_nanosleep", b_clock_nanosleep), TL_WRAP("usleep", b_usleep),
    TL_DIRECT(clock), TL_DIRECT(time), TL_DIRECT(difftime), TL_DIRECT(gmtime), TL_DIRECT(gmtime_r), TL_DIRECT(localtime),
    TL_DIRECT(localtime_r), TL_DIRECT(mktime), TL_DIRECT(strftime), TL_DIRECT(strftime_l), TL_DIRECT(tzset),
    TL_DIRECT(tfind), TL_DIRECT(tsearch), TL_DIRECT(tdelete), TL_DIRECT(twalk), TL_DIRECT(stpcpy),
    TL_DIRECT(ctime), TL_DIRECT(ctime_r), TL_DIRECT(asctime), TL_DIRECT(asctime_r), TL_DIRECT(timegm),
    TL_WRAP("sigaction", b_sigaction), TL_WRAP("signal", b_signal), TL_WRAP("sigemptyset", b_sigemptyset),
    TL_WRAP("sigfillset", b_sigfillset), TL_WRAP("sigaddset", b_sigaddset), TL_WRAP("sigdelset", b_sigdelset),
    /* LP64 bionic's sigset64_t is sigset_t, so the ...64 calls are the same ones (ART's signal chain asks for these) */
    TL_WRAP("sigaction64", b_sigaction), TL_WRAP("sigemptyset64", b_sigemptyset), TL_WRAP("sigfillset64", b_sigfillset),
    TL_WRAP("sigaddset64", b_sigaddset), TL_WRAP("sigdelset64", b_sigdelset),
    TL_WRAP("sigismember", b_sigismember), TL_WRAP("sigismember64", b_sigismember),
    TL_WRAP("sigsuspend", b_sigsuspend), TL_WRAP("sigaltstack", b_sigaltstack), TL_WRAP("raise", b_raise),
    TL_WRAP("poll", b_poll), TL_WRAP("select", b_select), TL_WRAP("__FD_SET_chk", b___FD_SET_chk),
    TL_WRAP("__FD_ISSET_chk", b___FD_ISSET_chk), TL_WRAP("__cmsg_nxthdr", b___cmsg_nxthdr),
    TL_WRAP("inotify_init", b_inotify_init), TL_WRAP("inotify_add_watch", b_inotify_add_watch),
    TL_END
};

/* ------------------------------------------------------- *at, stat64, statvfs */

/* The guest's AT_FDCWD is -100. With it (or an absolute path) the call is the plain one; with a real directory
 * descriptor Darwin resolves the path against it, which is what the guest meant. */
#define G_AT_FDCWD (-100)
#define G_AT_REMOVEDIR 0x200
#define G_AT_SYMLINK_NOFOLLOW 0x100
static bool at_plain(int dirfd, const char *p) { return dirfd == G_AT_FDCWD || (p && p[0] == '/'); }
static int b_openat(int dirfd, const char *path, int flags, unsigned mode);
/* FORTIFY's openat without a mode (no O_CREAT) */
static int b___openat_2(int dirfd, const char *path, int flags) { return b_openat(dirfd, path, flags, 0); }
static int b_openat(int dirfd, const char *path, int flags, unsigned mode)
{
    if (at_plain(dirfd, path)) return b_open(path, flags, mode);
    if ((flags & 3) == 0) fill_lib_standin_at(dirfd, path);
    TL_ERRNO_BEGIN(); int fd = openat(dirfd, path, oflags_to_darwin(flags), mode); TL_ERRNO_END();
    return fd;
}
static int b_unlinkat(int dirfd, const char *path, int flags)
{
    if (at_plain(dirfd, path)) return (flags & G_AT_REMOVEDIR) ? b_rmdir(path) : b_unlink(path);
    TL_ERRNO_BEGIN(); int r = unlinkat(dirfd, path, (flags & G_AT_REMOVEDIR) ? AT_REMOVEDIR : 0); TL_ERRNO_END();
    return r;
}
static int b_fchmodat(int dirfd, const char *path, unsigned mode, int flags)
{
    if (at_plain(dirfd, path)) {
        if (flags & G_AT_SYMLINK_NOFOLLOW) {
            char b[1024]; TL_ERRNO_BEGIN(); int r = lchmod(tl_path_resolve(path, b, sizeof(b)), (mode_t)(mode & 07777)); TL_ERRNO_END(); return r;
        }
        return b_chmod(path, mode);
    }
    TL_ERRNO_BEGIN(); int r = fchmodat(dirfd, path, (mode_t)(mode & 07777), (flags & G_AT_SYMLINK_NOFOLLOW) ? AT_SYMLINK_NOFOLLOW : 0); TL_ERRNO_END();
    return r;
}
/* The other *at calls, the same way: a path relative to AT_FDCWD (or absolute) goes through the guest's path mapping, one relative to
 * a real directory descriptor goes to the host's call. AT_EACCESS / AT_SYMLINK_NOFOLLOW are dropped where Darwin's differ. */
#define G_AT_EACCESS 0x200
static int b_faccessat(int dirfd, const char *path, int mode, int flags)
{
    if (at_plain(dirfd, path)) {
        if (flags & G_AT_SYMLINK_NOFOLLOW) {
            /* the link itself: it exists, and links answer every access check */
            char c[8192];
            if (path && synth_content(path, c, sizeof(c))) return 0;
            char b[1024]; struct stat st;
            TL_ERRNO_BEGIN(); int r = lstat(tl_path_resolve(path, b, sizeof(b)), &st); TL_ERRNO_END();
            if (r != 0) return r;
            if (S_ISLNK(st.st_mode)) return 0;
            int want = 0;
            if (mode & 4) want |= 0444;
            if (mode & 2) want |= 0222;
            if (mode & 1) want |= 0111;
            if ((st.st_mode & (mode_t)want) != (mode_t)want) { tl_set_guest_errno(13); return -1; }   /* EACCES */
            return 0;
        }
        return b_access(path, mode);
    }
    int hf = 0;
    if (flags & G_AT_EACCESS) hf |= AT_EACCESS;
    if (flags & G_AT_SYMLINK_NOFOLLOW) hf |= AT_SYMLINK_NOFOLLOW;
    TL_ERRNO_BEGIN(); int r = faccessat(dirfd, path, mode, hf); TL_ERRNO_END();
    return r;
}
static int b_mkdirat(int dirfd, const char *path, unsigned mode)
{
    if (at_plain(dirfd, path)) return b_mkdir(path, mode);
    TL_ERRNO_BEGIN(); int r = mkdirat(dirfd, path, (mode_t)mode); TL_ERRNO_END();
    return r;
}
static long b_readlinkat(int dirfd, const char *path, char *buf, size_t n);
static long b___readlinkat_chk(int dirfd, const char *path, char *buf, size_t n, size_t bl) { (void)bl; return b_readlinkat(dirfd, path, buf, n); }
static long b_readlinkat(int dirfd, const char *path, char *buf, size_t n)
{
    if (at_plain(dirfd, path)) return b_readlink(path, buf, n);
    TL_ERRNO_BEGIN(); long r = readlinkat(dirfd, path, buf, n); TL_ERRNO_END();
    return r;
}
static long b___readlink_chk(const char *path, char *buf, size_t n, size_t bufsize)
{
    if (n > bufsize) { tl_log_line("bionic: __readlink_chk overflow"); abort(); }
    return b_readlink(path, buf, n);
}
static int b_renameat(int ofd, const char *op, int nfd, const char *np)
{
    if (at_plain(ofd, op) && at_plain(nfd, np)) {
        int (*ren)(const char *, const char *) = (int (*)(const char *, const char *))tl_bionic_find("rename");
        return ren(op, np);
    }
    char a[1024], b2[1024];
    const char *ho = at_plain(ofd, op) ? tl_path_resolve(op, a, sizeof(a)) : op, *hn = at_plain(nfd, np) ? tl_path_resolve(np, b2, sizeof(b2)) : np;
    TL_ERRNO_BEGIN(); int r = renameat(at_plain(ofd, op) ? AT_FDCWD : ofd, ho, at_plain(nfd, np) ? AT_FDCWD : nfd, hn); TL_ERRNO_END();
    return r;
}
static int b_symlinkat(const char *target, int dirfd, const char *path)
{
    if (at_plain(dirfd, path)) return b_symlink(target, path);
    char x[1024];
    const char *t = (target && target[0] == '/') ? tl_path_resolve(target, x, sizeof(x)) : target;
    TL_ERRNO_BEGIN(); int r = symlinkat(t, dirfd, path); TL_ERRNO_END();
    return r;
}
static int b___poll_chk(struct pollfd *fds, unsigned long n, int timeout, size_t fds_size)
{
    if (n > fds_size / sizeof(struct pollfd)) { tl_log_line("bionic: __poll_chk overflow"); abort(); }
    return b_poll(fds, n, timeout);
}
static int b_fchown(int fd, unsigned u, unsigned g) { TL_ERRNO_BEGIN(); int r = fchown(fd, u, g); TL_ERRNO_END(); return r; }
static int b_chdir(const char *p) { char b[1024]; TL_ERRNO_BEGIN(); int r = chdir(tl_path_resolve(p, b, sizeof(b))); TL_ERRNO_END(); return r; }
static int b_utimensat(int dirfd, const char *path, const struct timespec ts[2], int flags)
{
    struct timespec d[2];
    if (ts) for (int i = 0; i < 2; i++) {
        d[i] = ts[i];
        if (ts[i].tv_nsec == 0x3fffffff) d[i].tv_nsec = UTIME_NOW;            /* Linux UTIME_NOW  */
        else if (ts[i].tv_nsec == 0x3ffffffe) d[i].tv_nsec = UTIME_OMIT;      /* Linux UTIME_OMIT */
    }
    char b[1024];
    TL_ERRNO_BEGIN();
    int r = utimensat(at_plain(dirfd, path) ? AT_FDCWD : dirfd, at_plain(dirfd, path) ? tl_path_resolve(path, b, sizeof(b)) : path, ts ? d : NULL,
                      (flags & G_AT_SYMLINK_NOFOLLOW) ? AT_SYMLINK_NOFOLLOW : 0);
    TL_ERRNO_END();
    return r;
}
/* bionic's struct statvfs on LP64: the fields are all 8 bytes */
typedef struct { uint64_t f_bsize, f_frsize, f_blocks, f_bfree, f_bavail, f_files, f_ffree, f_favail, f_fsid, f_flag, f_namemax; int32_t spare[6]; } guest_statvfs;
static int b_statvfs(const char *p, guest_statvfs *g)
{
    char b[1024]; struct statfs s;
    TL_ERRNO_BEGIN(); int r = statfs(tl_path_resolve(p, b, sizeof(b)), &s); TL_ERRNO_END();
    if (r == 0) {
        memset(g, 0, sizeof(*g));
        g->f_bsize = (uint64_t)s.f_bsize; g->f_frsize = (uint64_t)s.f_bsize; g->f_blocks = s.f_blocks; g->f_bfree = s.f_bfree; g->f_bavail = s.f_bavail;
        g->f_files = s.f_files; g->f_ffree = s.f_ffree; g->f_favail = s.f_ffree; g->f_namemax = 255;
    }
    return r;
}
static long b_pathconf(const char *p, int name)
{
    (void)p;
    switch (name) { case 3: return 255; case 4: return 4096; case 5: return 4096; case 6: return 0x10000; default: return -1; }
}

const tl_bionic_entry tl_tab_io2[] = {
    TL_WRAP("openat", b_openat), TL_WRAP("__openat_2", b___openat_2), TL_WRAP("faccessat", b_faccessat), TL_WRAP("mkdirat", b_mkdirat),
    TL_WRAP("readlinkat", b_readlinkat), TL_WRAP("__readlinkat_chk", b___readlinkat_chk), TL_WRAP("__readlink_chk", b___readlink_chk), TL_WRAP("renameat", b_renameat), TL_WRAP("symlinkat", b_symlinkat),
    TL_WRAP("__poll_chk", b___poll_chk), TL_WRAP("unlinkat", b_unlinkat), TL_WRAP("fchmodat", b_fchmodat), TL_WRAP("fchown", b_fchown),
    TL_WRAP("chdir", b_chdir), TL_WRAP("utimensat", b_utimensat), TL_WRAP("stat64", b_stat), TL_WRAP("statvfs", b_statvfs),
    TL_WRAP("getdents64", b_getdents64),
    TL_WRAP("getxattr", b_getxattr), TL_WRAP("lgetxattr", b_lgetxattr), TL_WRAP("fgetxattr", b_fgetxattr),
    TL_WRAP("setxattr", b_setxattr), TL_WRAP("lsetxattr", b_lsetxattr), TL_WRAP("fsetxattr", b_fsetxattr),
    TL_WRAP("listxattr", b_listxattr), TL_WRAP("llistxattr", b_llistxattr), TL_WRAP("flistxattr", b_flistxattr),
    TL_WRAP("removexattr", b_removexattr), TL_WRAP("lremovexattr", b_lremovexattr), TL_WRAP("fremovexattr", b_fremovexattr),
    TL_WRAP("statvfs64", b_statvfs), TL_WRAP("pathconf", b_pathconf),
    TL_END
};
