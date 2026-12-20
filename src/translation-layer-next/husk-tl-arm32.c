/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * ARM32 → AArch64 translation. Guest code lives in a 32-bit address space; the
 * JIT region holds AArch64 that implements it. See husk-tl-arm32.h.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-arm32.h"

#include <inttypes.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>
#include <wchar.h>
#include <wctype.h>
#include <zlib.h>

#include "husk-tl-bionic.h"
#include "husk-tl-dvm-internal.h"
#include "husk-tl-internal.h"
#include "husk-tl-jni.h"
#include "husk-tl-jni-internal.h"
#include "husk-tl-ld.h"
#include "husk-tl-xmem.h"

void *tl_nwindow_get(void);

#define A32_TAG  0xA320000000000000ull
#define GSIZE    (256u << 20)
#define GHEAP    0x00100000u
#define GSTACK   (GSIZE - 0x20000u)
#define IMP_BASE 0x0F000000u
#define IMP_SLOT 16u
#define JNI_ENV  0x0F800000u
#define JNI_VM   0x0F810000u
#define SENTINEL 0x0FFF0000u
#define MAX_IMP  1024
#define JNI_SLOT_BASE 4096  /* JNI vtable slots live above the import table (imports once collided with them) */

enum { R_SP = 13, R_LR = 14, R_PC = 15 };

typedef struct {
    uint32_t r[16];
    uint32_t cpsr;          /* NZCV in 31..28, T in bit 5 */
    uint32_t fpscr;
    uint64_t d[16];
} a32_cpu;

static uint8_t *Gmem;
static size_t Gcap;
static uint32_t Gheap;
static a32_cpu CPU;
static pthread_mutex_t Glk = PTHREAD_MUTEX_INITIALIZER;
static _Thread_local int Gdepth;
static int Gunk;
static uint8_t ITn, ITcond, ITmask;
static int Gnimp;
static void *Gimp_fn[MAX_IMP];
static char Gimp_name[MAX_IMP][96];
static bool Gused;
static int nM;
static void *Hptr[512];
static int nHptr = 1;

static jobj *Ghand[4096];
static int Gnhand = 1;

static inline __attribute__((always_inline)) uint8_t *host(uint32_t va)
{
    /* the interpreter's hottest call: one compare, no call layer */
    return va < Gcap ? Gmem + va : NULL;
}

static uint32_t halloc(uint32_t n)
{
    n = (n + 15u) & ~15u;
    if (Gheap + n >= IMP_BASE) return 0;
    uint32_t p = Gheap; Gheap += n; return p;
}

static uint32_t to_h(jobj *o)
{
    if (!o) return 0;
    static jobj *last_o; static uint32_t last_i;
    if (o == last_o && last_i && Ghand[last_i] == o) return last_i;
    for (int i = 1; i < Gnhand; i++) if (Ghand[i] == o) { last_o = o; last_i = (uint32_t)i; return (uint32_t)i; }
    if (Gnhand >= 4096) Gnhand = 1;
    int i = Gnhand++;
    Ghand[i] = o;
    o->refs++;
    return (uint32_t)i;
}
static jobj *from_h(uint32_t h) { return h && h < 4096 ? Ghand[h] : NULL; }

void *tl_a32_sym_tag(uint32_t va) { return va ? (void *)(uintptr_t)(A32_TAG | va) : NULL; }
bool tl_a32_is_fn(const void *p) { return p && ((uintptr_t)p >> 32) == 0xA3200000u; }
uint32_t tl_a32_va(const void *p) { return (uint32_t)(uintptr_t)p; }
bool tl_a32_active(void) { return Gused; }
uint8_t *tl_a32_host(uint32_t va) { return host(va); }
uint32_t tl_a32_alloc(uint32_t n) { return Gmem ? halloc(n) : 0; }
uint32_t tl_a32_intern_host(void *p)
{
    if (!p) return 0;
    for (int i = 1; i < nHptr; i++) if (Hptr[i] == p) return (uint32_t)i;
    if (nHptr >= 512) return 0;
    int i = nHptr++;
    Hptr[i] = p;
    return (uint32_t)i;
}
void *tl_a32_hostptr(uint32_t h) { return h && h < 512 ? Hptr[h] : NULL; }
uint32_t tl_a32_env_va(void) { return JNI_ENV; }
uint32_t tl_a32_vm_va(void) { return JNI_VM; }
uint32_t tl_a32_ref(jobj *o) { return to_h(o); }

/* Bridges read/write the interpreter's registers and stack directly. */
static uint32_t Gret_hi;
uint32_t tl_a32_reg(int i) { return (i >= 0 && i < 16) ? CPU.r[i] : 0; }
void tl_a32_set_reg(int i, uint32_t v) { if (i >= 0 && i < 16) CPU.r[i] = v; }
uint32_t tl_a32_ret_hi(void) { return Gret_hi; }
static uint32_t stack_word(int i);
uint32_t tl_a32_stack_word(int i) { return stack_word(i); }
static uint32_t lookup_export(const char *nm);   /* defined with the mapper, below */
void *tl_a32_sym(tl_lib *L, const char *name);
static void store32(uint32_t a, uint32_t v);
static void store8(uint32_t a, uint32_t v);
static uint32_t load32(uint32_t a);
void tl_a32_set_sentinel(void) { CPU.r[R_PC] = SENTINEL; }
/* setjmp/longjmp: the buffer is 20 guest words (r0..r15, cpsr, pc, sp, lr). */
static int Gjump;
static uint32_t Gjump_regs[16]; static uint32_t Gjump_cpsr;
void tl_a32_cpu_snapshot(uint32_t bufva)
{
    uint32_t *b = (uint32_t *)host(bufva); if (!b) return;
    for (int i = 0; i < 16; i++) b[i] = CPU.r[i];
    b[16] = CPU.cpsr; b[17] = CPU.r[R_LR]; b[18] = CPU.r[R_SP]; b[19] = CPU.r[R_LR];
}
void tl_a32_cpu_restore(uint32_t bufva, uint32_t val)
{
    uint32_t *b = (uint32_t *)host(bufva); if (!b) return;
    for (int i = 0; i < 16; i++) Gjump_regs[i] = b[i];
    /* The snapshot's cpsr was taken at the PLT (T=0) while b[17]
       carries the Thumb return address (1.0.32): restore the T bit
       from the address, as a return does, or longjmp lands on an
       odd PC in ARM mode. */
    Gjump_cpsr = (b[16] & ~0x20u) | ((b[17] & 1u) << 5);
    Gjump_regs[R_PC] = b[17] & ~1u; Gjump_regs[R_SP] = b[18]; Gjump_regs[R_LR] = b[19];
    Gjump_regs[0] = val ? val : 1;
    Gjump = 1;
}

void tl_a32_reset(void)
{
    Gheap = GHEAP;
    Gused = false;
    Gnhand = 1;
    nM = 0;
    nHptr = 1;
    memset(Ghand, 0, sizeof(Ghand));
    memset(Hptr, 0, sizeof(Hptr));
    memset(&CPU, 0, sizeof(CPU));
    Gunk = 0; ITn = 0;
}

bool tl_a32_is_elf(const uint8_t *f, size_t n)
{
    return f && n >= 52 && memcmp(f, "\x7f""ELF", 4) == 0 && f[4] == 1 && f[5] == 1
        && f[18] == 40 && f[19] == 0;   /* EM_ARM little-endian ELF32 */
}

/* ------------------------------------------------------------------ imports */

static uint32_t imp_va(int i) { return IMP_BASE + (uint32_t)i * IMP_SLOT; }

static uint32_t load32(uint32_t a);
static int32_t a32_call_inner(uint32_t pc, uint32_t r0, uint32_t r1, uint32_t r2, uint32_t r3);

static int intern_imp(const char *name, void *fn, int kind)
{
    (void)kind;
    for (int i = 0; i < Gnimp; i++) if (!strcmp(Gimp_name[i], name)) return i;
    if (Gnimp >= MAX_IMP) { tl_log_line("a32: import table full (%s)", name); return -1; }
    int i = Gnimp++;
    snprintf(Gimp_name[i], sizeof(Gimp_name[0]), "%s", name);
    Gimp_fn[i] = fn;
    return i;
}

/* A guest bulk copy whose range runs off the guest memory must fail
   closed, not take the whole core down with it: WeChat's 32-bit
   MMKV constructor memcpy'd past the arena end and the host
   SIGSEGV killed the process (1.0.32). Clamp to the bytes that
   exist and say so once. */
static uint32_t range_clamp(uint32_t va, uint32_t n)
{
    if (!Gmem || va >= Gcap) return 0;
    uint32_t room = (uint32_t)(Gcap - va);
    if (n > room) {
        static bool said;
        if (!said) { said = true; tl_log_line("a32: bulk copy at 0x%x+%u clamped to guest memory (%u)", va, n, room); }
        return room;
    }
    return n;
}
static void *wrap_memcpy(uint32_t d, uint32_t s, uint32_t n)
{
    uint8_t *D = host(d), *S = host(s);
    if (D && S) { uint32_t m = range_clamp(d, n); uint32_t m2 = range_clamp(s, n); memcpy(D, S, m < m2 ? m : m2); }
    return (void *)(uintptr_t)d;
}
static void *wrap_memmove(uint32_t d, uint32_t s, uint32_t n)
{
    uint8_t *D = host(d), *S = host(s);
    if (D && S) { uint32_t m = range_clamp(d, n); uint32_t m2 = range_clamp(s, n); memmove(D, S, m < m2 ? m : m2); }
    return (void *)(uintptr_t)d;
}
static void *wrap_memset(uint32_t d, uint32_t c, uint32_t n)
{
    uint8_t *D = host(d); if (D) memset(D, (int)c, range_clamp(d, n)); return (void *)(uintptr_t)d;
}
static uint32_t wrap_strlen(uint32_t s)
{
    const char *p = (const char *)host(s);
    return p ? (uint32_t)strnlen(p, (size_t)(Gcap - s)) : 0;
}
static int wrap_strcmp(uint32_t a, uint32_t b)
{
    const char *A = (const char *)host(a), *B = (const char *)host(b);
    return strcmp(A ? A : "", B ? B : "");
}
static uint32_t sized_alloc(uint32_t n)
{
    uint32_t p = halloc((n ? n : 1) + 16);
    if (!p) return 0;
    store32(p, n);
    return p + 16;
}
static uint32_t wrap_malloc(uint32_t n) { return sized_alloc(n); }
static void wrap_free(uint32_t p) { (void)p; }
static uint32_t wrap_calloc(uint32_t n, uint32_t sz)
{
    uint64_t b = (uint64_t)n * sz; if (b > 0x4000000) return 0;
    uint32_t p = sized_alloc((uint32_t)b); if (p) memset(host(p), 0, (size_t)b); return p;
}
static int wrap_memcmp(uint32_t a, uint32_t b, uint32_t n)
{
    const uint8_t *A = host(a), *B = host(b);
    if (!A || !B) return 0;
    uint32_t m = range_clamp(a, n), m2 = range_clamp(b, n);
    return memcmp(A, B, m < m2 ? m : m2);
}
static void wrap_abort(void) { tl_log_line("a32: abort()"); CPU.r[R_PC] = SENTINEL; }
static int wrap_log(int prio, uint32_t tag, uint32_t msg)
{
    (void)prio;
    tl_log_line("a32: %s: %s", host(tag) ? (char *)host(tag) : "?", host(msg) ? (char *)host(msg) : "");
    return 0;
}
static uint32_t wrap_ok(uint32_t a, uint32_t b, uint32_t c, uint32_t d) { (void)a; (void)b; (void)c; (void)d; return 0; }
static uint32_t wrap_aeabi_atexit(uint32_t a, uint32_t b, uint32_t c, uint32_t d) { (void)a; (void)b; (void)c; (void)d; return 0; }
static uint32_t wrap_uidiv(uint32_t n, uint32_t d, uint32_t a, uint32_t b) { (void)a; (void)b; return d ? n / d : 0; }
static uint32_t wrap_uidivmod(uint32_t n, uint32_t d, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    if (!d) { CPU.r[1] = 0; return 0; }
    CPU.r[1] = n % d;
    return n / d;
}
static uint32_t wrap_idiv(uint32_t n, uint32_t d, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    if (!d) return 0;
    return (uint32_t)((int32_t)n / (int32_t)d);
}
static uint32_t wrap_idivmod(uint32_t n, uint32_t d, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    if (!d) { CPU.r[1] = 0; return 0; }
    CPU.r[1] = (uint32_t)((int32_t)n % (int32_t)d);
    return (uint32_t)((int32_t)n / (int32_t)d);
}
static uint32_t wrap_uldivmod(uint32_t nlo, uint32_t nhi, uint32_t dlo, uint32_t dhi)
{
    uint64_t n = ((uint64_t)nhi << 32) | nlo, d = ((uint64_t)dhi << 32) | dlo;
    uint64_t q = d ? n / d : 0, r = d ? n % d : 0;
    CPU.r[1] = (uint32_t)(q >> 32);
    CPU.r[2] = (uint32_t)r;
    CPU.r[3] = (uint32_t)(r >> 32);
    return (uint32_t)q;
}
static uint32_t wrap_memclr(uint32_t d, uint32_t n, uint32_t a, uint32_t b)
{
    (void)a; (void)b; wrap_memset(d, 0, n); return d;
}
static uint32_t wrap_aeabi_memset(uint32_t d, uint32_t n, uint32_t c, uint32_t a)
{
    (void)a; wrap_memset(d, c, n); return d;
}
static uint32_t wrap_strcpy(uint32_t d, uint32_t s, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char *D = (char *)host(d); const char *S = (const char *)host(s);
    if (D && S) strcpy(D, S);
    return d;
}
static uint32_t wrap_strncpy(uint32_t d, uint32_t s, uint32_t n, uint32_t a)
{
    (void)a;
    char *D = (char *)host(d); const char *S = (const char *)host(s);
    if (D && S) strncpy(D, S, n);
    return d;
}
static uint32_t wrap_strncmp(uint32_t a, uint32_t b, uint32_t n, uint32_t x)
{
    (void)x;
    const char *A = (const char *)host(a), *B = (const char *)host(b);
    return (uint32_t)strncmp(A ? A : "", B ? B : "", n);
}
static uint32_t wrap_realloc(uint32_t p, uint32_t n, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    if (!p) return sized_alloc(n);
    uint32_t np = sized_alloc(n);
    if (!np) return 0;
    uint32_t old = load32(p - 16);
    uint32_t cp = old < n ? old : n;
    uint8_t *D = host(np), *S = host(p);
    if (D && S && cp) memcpy(D, S, cp);
    return np;
}
static uint32_t wrap_pipe(uint32_t out, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    int fd[2];
    if (pipe(fd) != 0) return (uint32_t)-1;
    uint32_t *o = (uint32_t *)host(out);
    if (o) { o[0] = (uint32_t)fd[0]; o[1] = (uint32_t)fd[1]; }
    return 0;
}
static uint32_t wrap_close(uint32_t fd, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return (uint32_t)close((int)fd); }
static uint32_t range_clamp(uint32_t va, uint32_t n);
static uint32_t wrap_read(uint32_t fd, uint32_t buf, uint32_t n, uint32_t a)
{
    (void)a;
    uint8_t *p = host(buf);
    return p ? (uint32_t)read((int)fd, p, range_clamp(buf, n)) : (uint32_t)-1;
}
static uint32_t wrap_write(uint32_t fd, uint32_t buf, uint32_t n, uint32_t a)
{
    (void)a;
    uint8_t *p = host(buf);
    return p ? (uint32_t)write((int)fd, p, range_clamp(buf, n)) : (uint32_t)-1;
}
static uint32_t wrap_fcntl(uint32_t fd, uint32_t cmd, uint32_t arg, uint32_t a)
{
    (void)a;
    /* F_GETLK/F_SETLK/F_SETLKW take a struct flock pointer: the
       guest VA is not a host pointer (1.0.33). Byte-range locks
       from one guest process are advisory here; grant them. */
    if (cmd == 5 || cmd == 6 || cmd == 7) return 0;   /* bionic F_GETLK/F_SETLK/F_SETLKW */
    return (uint32_t)fcntl((int)fd, (int)cmd, (long)arg);
}

typedef struct { uint32_t pc, arg; } a32_tramp;
static void *a32_thread(void *p);

static uint32_t wrap_pthread_create(uint32_t thr, uint32_t attr, uint32_t start, uint32_t arg)
{
    (void)attr;
    a32_tramp *t = calloc(1, sizeof(*t));
    t->pc = start; t->arg = arg;
    pthread_t pt;
    if (pthread_create(&pt, NULL, a32_thread, t) != 0) { free(t); return 1; }
    uint32_t id = tl_a32_intern_host((void *)pt);
    uint32_t *o = (uint32_t *)host(thr);
    if (o) *o = id;
    return 0;
}
/* Recursive/errorcheck types honoured (1.0.33): MMKV's ThreadLock
   and libc++ std::recursive_mutex set PTHREAD_MUTEX_RECURSIVE;
   a normal host mutex deadlocks on same-thread re-entry. bionic
   static initializers: 0 normal, 0x4000 recursive, 0x8000
   errorcheck; intern ids stay below 512, so no ambiguity. */
static pthread_mutex_t *make_mutex(int type)
{
    pthread_mutex_t *m = calloc(1, sizeof(*m));
    pthread_mutexattr_t at;
    pthread_mutexattr_init(&at);
    if (type == 1) pthread_mutexattr_settype(&at, PTHREAD_MUTEX_RECURSIVE);
    else if (type == 2) pthread_mutexattr_settype(&at, PTHREAD_MUTEX_ERRORCHECK);
    pthread_mutex_init(m, &at);
    pthread_mutexattr_destroy(&at);
    return m;
}
static uint32_t wrap_mutexattr_init(uint32_t attr, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint32_t *o = (uint32_t *)host(attr);
    if (o) *o = 0;
    return 0;
}
static uint32_t wrap_mutexattr_settype(uint32_t attr, uint32_t type, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    uint32_t *o = (uint32_t *)host(attr);
    if (o) *o = type;   /* bionic's attr is one int */
    return 0;
}
static uint32_t wrap_mutex_init(uint32_t mu, uint32_t attr, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    int type = 0;
    uint32_t *ao = attr ? (uint32_t *)host(attr) : NULL;
    if (ao) type = (int)*ao;
    pthread_mutex_t *m = make_mutex(type);
    uint32_t *o = (uint32_t *)host(mu);
    if (o) *o = tl_a32_intern_host(m);
    return 0;
}
static pthread_mutex_t *guest_mutex(uint32_t mu)
{
    uint32_t *o = (uint32_t *)host(mu);
    if (!o) return NULL;
    if (*o == 0 || *o == 0x4000 || *o == 0x8000) {
        int type = *o == 0x4000 ? 1 : *o == 0x8000 ? 2 : 0;
        *o = tl_a32_intern_host(make_mutex(type));
    }
    return (pthread_mutex_t *)tl_a32_hostptr(*o);
}
/* rwlocks (1.0.33): MMKV guards its table with one; a stubbed
   rdlock returning 0 fakes success until threads race. */
static pthread_rwlock_t *guest_rwlock(uint32_t rw)
{
    uint32_t *o = (uint32_t *)host(rw);
    if (!o) return NULL;
    if (!*o) {
        pthread_rwlock_t *m = calloc(1, sizeof(*m));
        pthread_rwlock_init(m, NULL);
        *o = tl_a32_intern_host(m);
    }
    return (pthread_rwlock_t *)tl_a32_hostptr(*o);
}
static uint32_t wrap_rwlock_init(uint32_t rw, uint32_t attr, uint32_t a, uint32_t b)
{ (void)attr; (void)a; (void)b; uint32_t *o = (uint32_t *)host(rw); if (o) *o = 0; return guest_rwlock(rw) ? 0 : 0; }
static uint32_t wrap_rwlock_rdlock(uint32_t rw, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_rwlock_t *m = guest_rwlock(rw);
    if (!m) return 0;
    if (pthread_rwlock_tryrdlock(m) == 0) return 0;
    int depth = Gdepth; Gdepth = 0;
    pthread_mutex_unlock(&Glk);
    int r = pthread_rwlock_rdlock(m);
    pthread_mutex_lock(&Glk);
    Gdepth = depth;
    return (uint32_t)r;
}
static uint32_t wrap_rwlock_wrlock(uint32_t rw, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_rwlock_t *m = guest_rwlock(rw);
    if (!m) return 0;
    if (pthread_rwlock_trywrlock(m) == 0) return 0;
    int depth = Gdepth; Gdepth = 0;
    pthread_mutex_unlock(&Glk);
    int r = pthread_rwlock_wrlock(m);
    pthread_mutex_lock(&Glk);
    Gdepth = depth;
    return (uint32_t)r;
}
static uint32_t wrap_rwlock_unlock(uint32_t rw, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; pthread_rwlock_t *m = guest_rwlock(rw); return m ? (uint32_t)pthread_rwlock_unlock(m) : 0; }
static uint32_t wrap_rwlock_tryrdlock(uint32_t rw, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; pthread_rwlock_t *m = guest_rwlock(rw); return m ? (uint32_t)pthread_rwlock_tryrdlock(m) : 0; }
static uint32_t wrap_rwlock_trywrlock(uint32_t rw, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; pthread_rwlock_t *m = guest_rwlock(rw); return m ? (uint32_t)pthread_rwlock_trywrlock(m) : 0; }
static uint32_t wrap_mutex_trylock(uint32_t mu, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_mutex_t *m = guest_mutex(mu);
    return m ? (uint32_t)pthread_mutex_trylock(m) : 0;
}
static uint32_t wrap_mutex_lock(uint32_t mu, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_mutex_t *m = guest_mutex(mu);
    if (!m) return 0;
    /* Release the interpreter lock while blocking (1.0.32), as
       cond_wait does: a guest mutex held by another host thread
       otherwise deadlocks against Glk. */
    if (pthread_mutex_trylock(m) == 0) return 0;
    int depth = Gdepth;
    Gdepth = 0;
    pthread_mutex_unlock(&Glk);
    int r = pthread_mutex_lock(m);
    pthread_mutex_lock(&Glk);
    Gdepth = depth;
    return (uint32_t)r;
}
static uint32_t wrap_mutex_unlock(uint32_t mu, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_mutex_t *m = guest_mutex(mu);
    return m ? (uint32_t)pthread_mutex_unlock(m) : 0;
}
static uint32_t wrap_mutex_destroy(uint32_t mu, uint32_t a, uint32_t b, uint32_t c)
{ (void)mu; (void)a; (void)b; (void)c; return 0; }
static uint32_t wrap_cond_init(uint32_t cv, uint32_t attr, uint32_t a, uint32_t b)
{
    (void)attr; (void)a; (void)b;
    pthread_cond_t *c = calloc(1, sizeof(*c));
    pthread_cond_init(c, NULL);
    uint32_t *o = (uint32_t *)host(cv);
    if (o) *o = tl_a32_intern_host(c);
    return 0;
}
static pthread_cond_t *guest_cond(uint32_t cv)
{
    uint32_t *o = (uint32_t *)host(cv);
    if (!o) return NULL;
    if (!*o) {
        pthread_cond_t *c = calloc(1, sizeof(*c));
        pthread_cond_init(c, NULL);
        *o = tl_a32_intern_host(c);
    }
    return (pthread_cond_t *)tl_a32_hostptr(*o);
}
static uint32_t wrap_cond_signal(uint32_t cv, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_cond_t *x = guest_cond(cv);
    return x ? (uint32_t)pthread_cond_signal(x) : 0;
}
static uint32_t wrap_cond_broadcast(uint32_t cv, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    pthread_cond_t *x = guest_cond(cv);
    return x ? (uint32_t)pthread_cond_broadcast(x) : 0;
}
static uint32_t wrap_cond_wait(uint32_t cv, uint32_t mu, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    pthread_cond_t *x = guest_cond(cv);
    pthread_mutex_t *m = guest_mutex(mu);
    if (!x || !m) return 0;
    int depth = Gdepth;
    Gdepth = 0;
    pthread_mutex_unlock(&Glk);
    int r = pthread_cond_wait(x, m);
    pthread_mutex_lock(&Glk);
    Gdepth = depth;
    return (uint32_t)r;
}
static uint32_t wrap_attr_init(uint32_t attr, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint32_t *o = (uint32_t *)host(attr);
    if (o) memset(o, 0, 36);
    return 0;
}
static uint32_t wrap_attr_set(uint32_t attr, uint32_t v, uint32_t a, uint32_t b) { (void)attr; (void)v; (void)a; (void)b; return 0; }
static uint32_t wrap_self(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{
    (void)a; (void)b; (void)c; (void)d;
    return tl_a32_intern_host((void *)pthread_self());
}
static uint32_t wrap_pthread_once(uint32_t once, uint32_t fn, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    uint32_t *o = (uint32_t *)host(once);
    if (!o || *o) return 0;
    *o = 1;
    if (fn) a32_call_inner(fn, 0, 0, 0, 0);
    return 0;
}

static uint32_t wrap_looper_prepare(uint32_t opts, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    void *(*prep)(int) = tl_bionic_find("ALooper_prepare");
    void *l = prep ? prep((int)opts) : NULL;
    return tl_a32_intern_host(l);
}
static uint32_t wrap_looper_addfd(uint32_t lo, uint32_t fd, uint32_t ident, uint32_t events)
{
    int (*add)(void *, int, int, int, void *, void *) = tl_bionic_find("ALooper_addFd");
    void *l = tl_a32_hostptr(lo);
    /* glue passes callback = NULL and a guest source pointer as data; pollAll returns the ident */
    uint32_t data = load32(CPU.r[R_SP] + 4);
    return add && l ? (uint32_t)add(l, (int)fd, (int)ident, (int)events, NULL, (void *)(uintptr_t)data) : -1u;
}
static uint32_t wrap_looper_poll(uint32_t timeout, uint32_t out_fd, uint32_t out_ev, uint32_t out_data)
{
    int (*poll)(int, int *, int *, void **) = tl_bionic_find("ALooper_pollAll");
    int fd = 0, ev = 0; void *data = NULL;
    int r = poll ? poll((int)timeout, &fd, &ev, &data) : -1;
    uint32_t *a = (uint32_t *)host(out_fd); if (a) *a = (uint32_t)fd;
    uint32_t *b = (uint32_t *)host(out_ev); if (b) *b = (uint32_t)ev;
    uint32_t *c = (uint32_t *)host(out_data); if (c) *c = (uint32_t)(uintptr_t)data;
    return (uint32_t)r;
}
static uint32_t wrap_asset_open(uint32_t am, uint32_t name, uint32_t mode, uint32_t a)
{
    (void)a;
    void *(*open)(void *, const char *, int) = tl_bionic_find("AAssetManager_open");
    const char *n = (const char *)host(name);
    void *mgr = tl_a32_hostptr(am);
    if (!mgr) mgr = tl_bionic_find("AAssetManager_fromJava") ? ((void *(*)(void *, void *))tl_bionic_find("AAssetManager_fromJava"))(tl_jni_env(), NULL) : NULL;
    void *asset = open && n ? open(mgr, n, (int)mode) : NULL;
    return tl_a32_intern_host(asset);
}
static uint32_t wrap_asset_read(uint32_t ast, uint32_t buf, uint32_t n, uint32_t a)
{
    (void)a;
    int (*rd)(void *, void *, size_t) = tl_bionic_find("AAsset_read");
    uint8_t *p = host(buf);
    void *h = tl_a32_hostptr(ast);
    return rd && h && p ? (uint32_t)rd(h, p, n) : 0;
}
static uint32_t wrap_asset_close(uint32_t ast, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    void (*cl)(void *) = tl_bionic_find("AAsset_close");
    void *h = tl_a32_hostptr(ast);
    if (cl && h) cl(h);
    return 0;
}
static uint32_t wrap_asset_len(uint32_t ast, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    off_t (*ln)(void *) = tl_bionic_find("AAsset_getLength");
    void *h = tl_a32_hostptr(ast);
    return ln && h ? (uint32_t)ln(h) : 0;
}
static uint32_t wrap_egl(const char *name, uint32_t r0, uint32_t r1, uint32_t r2, uint32_t r3)
{
    void *fn = tl_egl_resolve(name);
    if (!fn) fn = tl_bionic_find(name);
    if (!fn) { tl_log_line("a32: egl %s missing", name); return 0; }
    if (!strcmp(name, "eglGetDisplay")) {
        void *d = ((void *(*)(void *))fn)((void *)(uintptr_t)r0);
        return tl_a32_intern_host(d);
    }
    if (!strcmp(name, "eglInitialize")) {
        int (*f)(void *, int32_t *, int32_t *) = fn;
        return (uint32_t)f(tl_a32_hostptr(r0), (int32_t *)host(r1), (int32_t *)host(r2));
    }
    if (!strcmp(name, "eglChooseConfig")) {
        int (*f)(void *, const int *, void *, int, int *) = fn;
        void *cfg = NULL;
        int n = 0;
        int ok = f(tl_a32_hostptr(r0), (const int *)host(r1), &cfg, 1, &n);
        uint32_t *out = (uint32_t *)host(r2); if (out && n) *out = tl_a32_intern_host(cfg);
        int32_t *num = (int32_t *)host(load32(CPU.r[R_SP])); if (num) *num = n;
        return (uint32_t)ok;
    }
    if (!strcmp(name, "eglCreateWindowSurface")) {
        void *(*f)(void *, void *, void *, const int *) = fn;
        void *s = f(tl_a32_hostptr(r0), tl_a32_hostptr(r1), tl_a32_hostptr(r2), (const int *)host(r3));
        return tl_a32_intern_host(s);
    }
    if (!strcmp(name, "eglCreateContext")) {
        void *(*f)(void *, void *, void *, const int *) = fn;
        void *s = f(tl_a32_hostptr(r0), tl_a32_hostptr(r1), tl_a32_hostptr(r2), (const int *)host(r3));
        return tl_a32_intern_host(s);
    }
    if (!strcmp(name, "eglMakeCurrent")) {
        int (*f)(void *, void *, void *, void *) = fn;
        uint32_t ctx = load32(CPU.r[R_SP]);
        return (uint32_t)f(tl_a32_hostptr(r0), tl_a32_hostptr(r1), tl_a32_hostptr(r2), tl_a32_hostptr(ctx));
    }
    if (!strcmp(name, "eglSwapBuffers") || !strcmp(name, "eglDestroySurface") || !strcmp(name, "eglDestroyContext")) {
        int (*f)(void *, void *) = fn;
        return (uint32_t)f(tl_a32_hostptr(r0), tl_a32_hostptr(r1));
    }
    if (!strcmp(name, "eglGetProcAddress")) {
        const char *n = (const char *)host(r0);
        void *p = n ? ((void *(*)(const char *))fn)(n) : NULL;
        return tl_a32_intern_host(p);
    }
    typedef uint32_t (*f3)(uint32_t, uint32_t, uint32_t);
    return ((f3)fn)(r0, r1, r2);
}

/* ------------------------------------------------- 32-bit libc bridge
 * The arm32 interpreter's imports were a handful of string/memory helpers;
 * everything else returned 0, which silently broke every C++ game built on
 * bionic (operator new -> NULL, fopen -> NULL, inflate -> "ok" with no
 * output). These wrappers marshal the bionic arm32 ABI onto the host libc:
 * guest pointers stay guest VAs, FILE* is a guest block holding a host
 * handle, z_stream is shadowed field by field, doubles travel in r0:r1. */

const char *tl_path_resolve(const char *path, char *buf, size_t n);
const char *tl_data_dir(void);
int32_t tl_a32_call(uint32_t pc, uint32_t r0, uint32_t r1, uint32_t r2, uint32_t r3);

static const char *gstr(uint32_t va) { const char *p = (const char *)host(va); return p ? p : ""; }
static uint32_t gstrdup(const char *str)
{
    if (!str) return 0;
    uint32_t p = halloc((uint32_t)strlen(str) + 1);
    if (p) memcpy(host(p), str, strlen(str) + 1);
    return p;
}
static uint32_t Gerrno_va;
static void set_gerrno(int e)
{
    if (!Gerrno_va) Gerrno_va = halloc(4);
    if (Gerrno_va) store32(Gerrno_va, (uint32_t)e);
}
static uint32_t wrap_errno(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{
    (void)a; (void)b; (void)c; (void)d;
    if (!Gerrno_va) Gerrno_va = halloc(4);
    return Gerrno_va;
}
static const char *gpath(uint32_t va, char *buf, size_t n)
{
    const char *path = gstr(va);
    if (path[0] && path[0] != '/') {
        snprintf(buf, n, "%s/%s", tl_data_dir(), path);
        return buf;
    }
    return tl_path_resolve(path, buf, n);
}

/* C++ runtime */
static uint32_t wrap_new(uint32_t n, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint32_t p = sized_alloc(n ? n : 1);
    if (!p) { tl_log_line("a32: operator new(%u) failed", n); CPU.r[R_PC] = SENTINEL; }
    return p;
}
static uint32_t wrap_delete(uint32_t p, uint32_t a, uint32_t b, uint32_t c)
{ (void)p; (void)a; (void)b; (void)c; return 0; }
static uint32_t wrap_guard_acquire(uint32_t g, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint8_t *p = host(g); if (!p) return 0;
    if (p[0]) return 0;            /* already initialized */
    p[1] = 1;                      /* in progress (interpreter is serialized) */
    return 1;
}
static uint32_t wrap_guard_release(uint32_t g, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint8_t *p = host(g); if (p) { p[0] = 1; p[1] = 0; }
    return 0;
}
static uint32_t wrap_guard_abort(uint32_t g, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    uint8_t *p = host(g); if (p) p[1] = 0;
    return 0;
}
static uint32_t wrap_pure_virtual(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{
    (void)a; (void)b; (void)c; (void)d;
    tl_log_line("a32: __cxa_pure_virtual called");
    CPU.r[R_PC] = SENTINEL;
    return 0;
}
static uint32_t wrap_cxa_throw(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{
    (void)a; (void)b; (void)c; (void)d;
    tl_log_line("a32: __cxa_throw (exceptions are not translated)");
    CPU.r[R_PC] = SENTINEL;
    return 0;
}

/* __aeabi float helpers some libraries import instead of defining */
static double rd_d(uint32_t lo, uint32_t hi) { uint64_t u = ((uint64_t)hi << 32) | lo; double v; memcpy(&v, &u, 8); return v; }
static uint32_t wr_d(double v) { uint64_t u; memcpy(&u, &v, 8); CPU.r[1] = (uint32_t)(u >> 32); return (uint32_t)u; }
static float rd_f(uint32_t w) { float v; memcpy(&v, &w, 4); return v; }
static uint32_t wr_f(float v) { uint32_t w; memcpy(&w, &v, 4); return w; }
static uint32_t w_d2iz(uint32_t lo, uint32_t hi, uint32_t a, uint32_t b) { (void)a; (void)b; return (uint32_t)(int32_t)rd_d(lo, hi); }
static uint32_t w_d2uiz(uint32_t lo, uint32_t hi, uint32_t a, uint32_t b) { (void)a; (void)b; return (uint32_t)rd_d(lo, hi); }
static uint32_t w_f2iz(uint32_t w, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return (uint32_t)(int32_t)rd_f(w); }
static uint32_t w_f2uiz(uint32_t w, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return (uint32_t)rd_f(w); }
static uint32_t w_i2d(uint32_t v, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_d((double)(int32_t)v); }
static uint32_t w_ui2d(uint32_t v, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_d((double)v); }
static uint32_t w_i2f(uint32_t v, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_f((float)(int32_t)v); }
static uint32_t w_ui2f(uint32_t v, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_f((float)v); }
static uint32_t w_d2f(uint32_t lo, uint32_t hi, uint32_t a, uint32_t b) { (void)a; (void)b; return wr_f((float)rd_d(lo, hi)); }
static uint32_t w_f2d(uint32_t w, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_d((double)rd_f(w)); }

/* stdio: a guest FILE is an 84-byte block (bionic arm32 sizeof(FILE)); word 0
 * holds the host FILE handle id. __sF[0..2] are stdin/stdout/stderr. */
#define GFILE_SIZE 84
static uint32_t Gsf_va;
static uint32_t file_block(FILE *f)
{
    if (!f) return 0;
    uint32_t p = halloc(GFILE_SIZE);
    if (!p) return 0;
    memset(host(p), 0, GFILE_SIZE);
    store32(p, tl_a32_intern_host(f));
    return p;
}
static FILE *host_file(uint32_t va)
{
    if (!va) return NULL;
    return (FILE *)tl_a32_hostptr(load32(va));
}
static uint32_t gsf_va(void)
{
    if (!Gsf_va) {
        Gsf_va = halloc(GFILE_SIZE * 3);
        if (Gsf_va) {
            memset(host(Gsf_va), 0, GFILE_SIZE * 3);
            store32(Gsf_va, tl_a32_intern_host(stdin));
            store32(Gsf_va + GFILE_SIZE, tl_a32_intern_host(stdout));
            store32(Gsf_va + GFILE_SIZE * 2, tl_a32_intern_host(stderr));
        }
    }
    return Gsf_va;
}
static uint32_t w_fopen(uint32_t path, uint32_t mode, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char buf[1200];
    const char *hp = gpath(path, buf, sizeof(buf));
    FILE *f = fopen(hp, gstr(mode));
    if (!f) set_gerrno(errno);
    return file_block(f);
}
static uint32_t w_freopen(uint32_t path, uint32_t mode, uint32_t fp, uint32_t a)
{
    (void)a;
    char buf[1200];
    const char *hp = gpath(path, buf, sizeof(buf));
    FILE *old = host_file(fp);
    FILE *f = freopen(hp, gstr(mode), old ? old : stdout);
    if (!f) set_gerrno(errno);
    return file_block(f);
}
static uint32_t w_fclose(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)fclose(f) : (uint32_t)EOF; }
static uint32_t w_fread(uint32_t buf, uint32_t sz, uint32_t n, uint32_t fp)
{
    FILE *f = host_file(fp); uint8_t *p = host(buf);
    return (f && p) ? (uint32_t)fread(p, sz, n, f) : 0;
}
static uint32_t w_fwrite(uint32_t buf, uint32_t sz, uint32_t n, uint32_t fp)
{
    FILE *f = host_file(fp); uint8_t *p = host(buf);
    return (f && p) ? (uint32_t)fwrite(p, sz, n, f) : 0;
}
static uint32_t w_fseek(uint32_t fp, uint32_t off, uint32_t whence, uint32_t a)
{ (void)a; FILE *f = host_file(fp); return f ? (uint32_t)fseek(f, (long)(int32_t)off, (int)whence) : (uint32_t)-1; }
static uint32_t w_ftell(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)ftell(f) : (uint32_t)-1; }
static uint32_t w_fflush(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = fp ? host_file(fp) : NULL; return (uint32_t)fflush(f); }
static uint32_t w_fgets(uint32_t buf, uint32_t n, uint32_t fp, uint32_t a)
{
    (void)a;
    FILE *f = host_file(fp); char *p = (char *)host(buf);
    return (f && p && fgets(p, (int)n, f)) ? buf : 0;
}
static uint32_t w_fputs(uint32_t s, uint32_t fp, uint32_t a, uint32_t b)
{ (void)a; (void)b; FILE *f = host_file(fp); return f ? (uint32_t)fputs(gstr(s), f) : (uint32_t)EOF; }
static uint32_t w_fputc(uint32_t ch, uint32_t fp, uint32_t a, uint32_t b)
{ (void)a; (void)b; FILE *f = host_file(fp); return f ? (uint32_t)fputc((int)ch, f) : (uint32_t)EOF; }
static uint32_t w_fgetc(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)fgetc(f) : (uint32_t)EOF; }
static uint32_t w_putc(uint32_t ch, uint32_t fp, uint32_t a, uint32_t b) { return w_fputc(ch, fp, a, b); }
static uint32_t w_getc(uint32_t fp, uint32_t a, uint32_t b, uint32_t c) { return w_fgetc(fp, a, b, c); }
static uint32_t w_srget(uint32_t fp, uint32_t a, uint32_t b, uint32_t c) { return w_fgetc(fp, a, b, c); }
static uint32_t w_swbuf(uint32_t ch, uint32_t fp, uint32_t a, uint32_t b) { return w_fputc(ch, fp, a, b); }
static uint32_t w_putchar(uint32_t ch, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return (uint32_t)fputc((int)ch, stdout); }
static uint32_t w_puts(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; tl_log_line("a32: %s", gstr(s)); return 0; }
static uint32_t w_ungetc(uint32_t ch, uint32_t fp, uint32_t a, uint32_t b)
{ (void)a; (void)b; FILE *f = host_file(fp); return f ? (uint32_t)ungetc((int)ch, f) : (uint32_t)EOF; }
static uint32_t w_feof(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)feof(f) : 1; }
static uint32_t w_ferror(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)ferror(f) : 1; }
static uint32_t w_clearerr(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); if (f) clearerr(f); return 0; }
static uint32_t w_fileno(uint32_t fp, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; FILE *f = host_file(fp); return f ? (uint32_t)fileno(f) : (uint32_t)-1; }
static uint32_t w_setvbuf(uint32_t fp, uint32_t buf, uint32_t mode, uint32_t sz)
{
    FILE *f = host_file(fp);
    return f ? (uint32_t)setvbuf(f, (char *)host(buf), (int)mode, sz) : -1u;
}
static uint32_t w_fgetpos(uint32_t fp, uint32_t pos, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    FILE *f = host_file(fp); fpos_t p;
    if (!f || fgetpos(f, &p) != 0) return -1u;
    uint32_t *o = (uint32_t *)host(pos);
    if (o) { uint64_t v; memcpy(&v, &p, sizeof(v) < sizeof(p) ? sizeof(v) : sizeof(p)); o[0] = (uint32_t)v; o[1] = (uint32_t)(v >> 32); }
    return 0;
}
static uint32_t w_fsetpos(uint32_t fp, uint32_t pos, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    FILE *f = host_file(fp); uint32_t *o = (uint32_t *)host(pos);
    if (!f || !o) return -1u;
    uint64_t v = ((uint64_t)o[1] << 32) | o[0];
    fpos_t p; memset(&p, 0, sizeof(p)); memcpy(&p, &v, sizeof(v) < sizeof(p) ? sizeof(v) : sizeof(p));
    return (uint32_t)fsetpos(f, &p);
}
static uint32_t w_tmpfile(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return file_block(tmpfile()); }
static uint32_t w_remove(uint32_t path, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    char buf[1200]; const char *hp = gpath(path, buf, sizeof(buf));
    int r = remove(hp); if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_rename(uint32_t from, uint32_t to, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char b1[1200], b2[1200];
    const char *h1 = gpath(from, b1, sizeof(b1));
    char keep[1200]; snprintf(keep, sizeof(keep), "%s", h1);
    const char *h2 = gpath(to, b2, sizeof(b2));
    int r = rename(keep, h2); if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_tmpnam(uint32_t buf, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    static uint32_t tmpbuf;
    uint32_t dst = buf;
    if (!dst) { if (!tmpbuf) tmpbuf = halloc(64); dst = tmpbuf; }
    char *p = (char *)host(dst);
    if (p) snprintf(p, 64, "%s/a32tmpXXXXXX", tl_data_dir());
    return dst;
}
static uint32_t w_perror(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; tl_log_line("a32: perror: %s", gstr(s)); return 0; }

/* guest printf family: arguments are read as AAPCS words (r1..r3 then stack,
 * or a guest va_list pointer), 64-bit values 8-aligned. */
typedef struct { int mode; uint32_t base; int off; } vargs; /* mode 0: regs+stack from r1; mode 1: guest va_list */
static uint32_t va_word(vargs *v)
{
    uint32_t w;
    if (v->mode == 1) w = load32(v->base + (uint32_t)v->off);
    else {
        int idx = v->off / 4;
        if (idx < 3) w = CPU.r[1 + idx];
        else w = stack_word(idx - 3);
    }
    v->off += 4;
    return w;
}
static uint64_t va_qword(vargs *v)
{
    if (v->off & 4) v->off += 4;
    uint32_t lo = va_word(v), hi = va_word(v);
    return ((uint64_t)hi << 32) | lo;
}
static int guest_vformat(char *out, size_t cap, const char *fmt, vargs *v)
{
    size_t o = 0;
    #define EMIT(ch) do { if (o + 1 < cap) out[o] = (ch); o++; } while (0)
    for (const char *f = fmt; *f; f++) {
        if (*f != '%') { EMIT(*f); continue; }
        f++;
        if (*f == '%') { EMIT('%'); continue; }
        if (!*f) break;
        char spec[48]; int si = 0; spec[si++] = '%';
        int star_w = 0, star_p = 0;
        while (*f && strchr("-+ #0'", *f) && si < 40) spec[si++] = *f++;
        if (*f == '*') { star_w = 1; f++; }
        else while (*f >= '0' && *f <= '9' && si < 40) spec[si++] = *f++;
        if (*f == '.') {
            spec[si++] = *f++;
            if (*f == '*') { star_p = 1; f++; }
            else while (*f >= '0' && *f <= '9' && si < 40) spec[si++] = *f++;
        }
        int len = 0; /* 1 h, 2 hh, 3 l, 4 ll, 5 z/t */
        while (*f && strchr("hlztjqL", *f)) {
            if (*f == 'l') len = (len == 3) ? 4 : 3;
            else if (*f == 'h') len = (len == 1) ? 2 : 1;
            else if (*f == 'z' || *f == 't' || *f == 'j') len = 5;
            else if (*f == 'q') len = 4;
            f++;
        }
        char conv = *f;
        int width = star_w ? (int)va_word(v) : 0;
        int prec = star_p ? (int)va_word(v) : 0;
        char piece[512];
        if (conv == 's') {
            const char *sv = gstr(va_word(v));
            if (star_w && star_p) snprintf(piece, sizeof(piece), "%*.*s", width, prec, sv);
            else if (star_w) snprintf(piece, sizeof(piece), "%*s", width, sv);
            else if (star_p) snprintf(piece, sizeof(piece), "%.*s", prec, sv);
            else { spec[si++] = 's'; spec[si] = 0; snprintf(piece, sizeof(piece), spec, sv); }
        } else if (conv == 'c') {
            spec[si++] = 'c'; spec[si] = 0;
            snprintf(piece, sizeof(piece), spec, (int)va_word(v));
        } else if (strchr("di", conv)) {
            if (len == 4 || len == 5) { int64_t x = (int64_t)va_qword(v); spec[si++] = 'l'; spec[si++] = 'l'; spec[si++] = conv; spec[si] = 0; snprintf(piece, sizeof(piece), spec, x); }
            else { int32_t x = (int32_t)va_word(v); spec[si++] = conv; spec[si] = 0; snprintf(piece, sizeof(piece), spec, x); }
        } else if (strchr("uxXo", conv)) {
            if (len == 4 || len == 5) { uint64_t x = va_qword(v); spec[si++] = 'l'; spec[si++] = 'l'; spec[si++] = conv; spec[si] = 0; snprintf(piece, sizeof(piece), spec, x); }
            else { uint32_t x = va_word(v); spec[si++] = conv; spec[si] = 0; snprintf(piece, sizeof(piece), spec, x); }
        } else if (conv == 'p') {
            uint32_t x = va_word(v);
            snprintf(piece, sizeof(piece), "0x%x", x);
        } else if (strchr("fFeEgGaA", conv)) {
            double x = rd_d(0, 0); uint64_t q = va_qword(v); memcpy(&x, &q, 8);
            spec[si++] = conv; spec[si] = 0;
            if (star_w && star_p) snprintf(piece, sizeof(piece), "%*.*f", width, prec, x);
            else snprintf(piece, sizeof(piece), spec, x);
        } else if (conv == 'n') {
            uint32_t p = va_word(v);
            if (p) store32(p, (uint32_t)o);
            continue;
        } else {
            EMIT('%'); EMIT(conv); continue;
        }
        for (const char *q = piece; *q; q++) EMIT(*q);
    }
    if (cap) out[o < cap ? o : cap - 1] = 0;
    return (int)o;
    #undef EMIT
}
static uint32_t w_vsprintf(uint32_t buf, uint32_t fmt, uint32_t ap, uint32_t a)
{
    (void)a;
    char tmp[8192];
    vargs v = { 1, ap, 0 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    char *p = (char *)host(buf);
    if (p) { size_t c = strlen(tmp) + 1; size_t room = (size_t)(Gcap - buf); if (c > room) c = room; memcpy(p, tmp, c); if (c) p[c - 1] = 0; }
    return (uint32_t)n;
}
static uint32_t w_vsnprintf(uint32_t buf, uint32_t sz, uint32_t fmt, uint32_t ap)
{
    char tmp[8192];
    vargs v = { 1, ap, 0 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    char *p = (char *)host(buf);
    if (p && sz) { size_t c = strlen(tmp); if (c >= sz) c = sz - 1; memcpy(p, tmp, c); p[c] = 0; }
    return (uint32_t)n;
}
static uint32_t w_sprintf(uint32_t buf, uint32_t fmt, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char tmp[8192];
    /* r0=buf r1=fmt r2,r3,stack = varargs: shift the word source by one */
    vargs v = { 0, 0, 4 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    char *p = (char *)host(buf);
    if (p) { size_t c = strlen(tmp) + 1; size_t room = (size_t)(Gcap - buf); if (c > room) c = room; memcpy(p, tmp, c); if (c) p[c - 1] = 0; }
    return (uint32_t)n;
}
/* fortify *_chk: same work, the destination-size argument only
   bounds it (1.0.32; MMKV imports the whole family). */
static uint32_t w_memcpy_chk(uint32_t d, uint32_t s, uint32_t n, uint32_t dstlen)
{ if (n > dstlen) n = dstlen; return (uint32_t)(uintptr_t)wrap_memcpy(d, s, n); }
static uint32_t w_memmove_chk(uint32_t d, uint32_t s, uint32_t n, uint32_t dstlen)
{ if (n > dstlen) n = dstlen; return (uint32_t)(uintptr_t)wrap_memmove(d, s, n); }
static uint32_t w_memset_chk(uint32_t d, uint32_t c, uint32_t n, uint32_t dstlen)
{ if (n > dstlen) n = dstlen; return (uint32_t)(uintptr_t)wrap_memset(d, c, n); }
static uint32_t w_strcpy_chk(uint32_t d, uint32_t s, uint32_t dstlen, uint32_t a)
{
    (void)a;
    char *D = (char *)host(d);
    if (D && dstlen) { size_t room = (size_t)(Gcap - d); size_t c = dstlen < room ? dstlen : room; snprintf(D, c, "%s", gstr(s)); }
    return d;
}
static uint32_t w_strcat_chk(uint32_t d, uint32_t s, uint32_t dstlen, uint32_t a)
{
    (void)a;
    char *D = (char *)host(d);
    if (D && dstlen) {
        size_t room = (size_t)(Gcap - d);
        size_t cur = strnlen(D, room), cap = dstlen < room ? dstlen : room;
        if (cur < cap) snprintf(D + cur, cap - cur, "%s", gstr(s));
    }
    return d;
}
static uint32_t w_strlen_chk(uint32_t s, uint32_t slen, uint32_t a, uint32_t b)
{ (void)slen; (void)a; (void)b; return wrap_strlen(s); }
static uint32_t w_vsnprintf_chk(uint32_t buf, uint32_t maxlen, uint32_t flag, uint32_t slen)
{
    (void)flag; (void)slen;
    return w_vsnprintf(buf, maxlen, stack_word(0), stack_word(1));
}
static uint32_t w_snprintf_chk(uint32_t buf, uint32_t maxlen, uint32_t flag, uint32_t slen)
{
    (void)flag; (void)slen;
    char tmp[8192];
    vargs v = { 0, 0, 16 };   /* fmt is stack word 0; varargs follow it */
    int n = guest_vformat(tmp, sizeof(tmp), gstr(stack_word(0)), &v);
    char *p = (char *)host(buf);
    if (p && maxlen) { size_t c = strlen(tmp); if (c >= maxlen) c = maxlen - 1; memcpy(p, tmp, c); p[c] = 0; }
    return (uint32_t)n;
}
static uint32_t w_vasprintf(uint32_t out, uint32_t fmt, uint32_t ap, uint32_t a)
{
    (void)a;
    char tmp[8192];
    vargs v = { 1, ap, 0 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    uint32_t va = gstrdup(tmp);
    store32(out, va);
    return (uint32_t)n;
}
static uint32_t w_strdup(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return gstrdup(gstr(s)); }
static uint32_t w_strndup(uint32_t s, uint32_t n, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    const char *p = gstr(s);
    size_t len = strnlen(p, n);
    uint32_t va = halloc((uint32_t)len + 1);
    if (va) { memcpy(host(va), p, len); host(va)[len] = 0; }
    return va;
}
static uint32_t w_wmemchr(uint32_t s, uint32_t c, uint32_t n, uint32_t a)
{
    (void)a;
    uint32_t *p = (uint32_t *)host(s);
    if (!p) return 0;
    uint32_t room = (uint32_t)((Gcap - s) / 4);
    if (n > room) n = room;
    for (uint32_t i = 0; i < n; i++) if (p[i] == c) return s + i * 4;
    return 0;
}
static uint32_t w_snprintf(uint32_t buf, uint32_t sz, uint32_t fmt, uint32_t a)
{
    (void)a;
    char tmp[8192];
    vargs v = { 0, 0, 8 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    char *p = (char *)host(buf);
    if (p && sz) { size_t c = strlen(tmp); if (c >= sz) c = sz - 1; memcpy(p, tmp, c); p[c] = 0; }
    return (uint32_t)n;
}
static uint32_t w_printf(uint32_t fmt, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    char tmp[8192];
    vargs v = { 0, 0, 0 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    tl_log_line("a32: %s", tmp);
    return (uint32_t)n;
}
static uint32_t w_fprintf(uint32_t fp, uint32_t fmt, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char tmp[8192];
    vargs v = { 0, 0, 4 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    FILE *f = host_file(fp);
    if (f) fputs(tmp, f);
    return (uint32_t)n;
}
static uint32_t w_vfprintf(uint32_t fp, uint32_t fmt, uint32_t ap, uint32_t a)
{
    (void)a;
    char tmp[8192];
    vargs v = { 1, ap, 0 };
    int n = guest_vformat(tmp, sizeof(tmp), gstr(fmt), &v);
    FILE *f = host_file(fp);
    if (f) fputs(tmp, f);
    return (uint32_t)n;
}
static int guest_vscan(const char *in, const char *fmt, vargs *v)
{
    int done = 0;
    const char *p = in;
    for (const char *f = fmt; *f; f++) {
        if (*f != '%') { if (*f != *p) break; p++; continue; }
        f++;
        if (*f == '%') { if (*p == '%') p++; continue; }
        int suppress = 0;
        if (*f == '*') { suppress = 1; f++; }
        int width = 0; while (*f >= '0' && *f <= '9') width = width * 10 + (*f++ - '0');
        int len = 0;
        while (*f && strchr("hlztjqL", *f)) { if (*f == 'l') len = (len == 3) ? 4 : 3; else if (*f == 'h') len = 1; f++; }
        char conv = *f;
        while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') p++;
        if (!*p && conv != 'c') break;
        char tmp[256]; int ti = 0;
        if (conv == 's') {
            while (*p && !strchr(" \t\n\r", *p) && ti < 255 && (!width || ti < width)) tmp[ti++] = *p++;
            tmp[ti] = 0;
            if (!suppress) { uint32_t dst = va_word(v); char *o = (char *)host(dst); if (o) memcpy(o, tmp, ti + 1); done++; }
        } else if (conv == 'c') {
            int want = width ? width : 1;
            if (!suppress) { uint32_t dst = va_word(v); char *o = (char *)host(dst); if (o) memcpy(o, p, want); done++; }
            p += want;
        } else if (strchr("diuxXo", conv)) {
            char *end = NULL;
            long long x = strtoll(p, &end, conv == 'i' ? 0 : conv == 'x' || conv == 'X' ? 16 : conv == 'o' ? 8 : 10);
            if (end == p) break;
            p = end;
            if (!suppress) {
                uint32_t dst = va_word(v);
                if (len == 4) { uint32_t *o = (uint32_t *)host(dst); if (o) { o[0] = (uint32_t)x; o[1] = (uint32_t)((uint64_t)x >> 32); } }
                else if (dst) store32(dst, (uint32_t)x);
                done++;
            }
        } else if (strchr("fFeEgG", conv)) {
            char *end = NULL;
            double x = strtod(p, &end);
            if (end == p) break;
            p = end;
            if (!suppress) {
                uint32_t dst = va_word(v);
                if (len >= 3) { uint32_t *o = (uint32_t *)host(dst); uint64_t q; memcpy(&q, &x, 8); if (o) { o[0] = (uint32_t)q; o[1] = (uint32_t)(q >> 32); } }
                else if (dst) store32(dst, wr_f((float)x));
                done++;
            }
        } else break;
    }
    return done;
}
static uint32_t w_sscanf(uint32_t str, uint32_t fmt, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    vargs v = { 0, 0, 8 };
    return (uint32_t)guest_vscan(gstr(str), gstr(fmt), &v);
}
static uint32_t w_fscanf(uint32_t fp, uint32_t fmt, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    FILE *f = host_file(fp); if (!f) return (uint32_t)EOF;
    char line[4096];
    if (!fgets(line, sizeof(line), f)) return (uint32_t)EOF;
    vargs v = { 0, 0, 8 };
    return (uint32_t)guest_vscan(line, gstr(fmt), &v);
}

/* zlib: guest z_stream (56 bytes) shadowed by a host z_stream */
typedef struct { uint32_t gva; z_stream zs; int live; } zshadow;
static zshadow Gz[32];
static zshadow *z_of(uint32_t gva, int create)
{
    for (int i = 0; i < 32; i++) if (Gz[i].live && Gz[i].gva == gva) return &Gz[i];
    if (!create) return NULL;
    for (int i = 0; i < 32; i++) if (!Gz[i].live) { memset(&Gz[i], 0, sizeof(Gz[i])); Gz[i].gva = gva; Gz[i].live = 1; return &Gz[i]; }
    return NULL;
}
static void z_sync_in(zshadow *z)
{
    uint32_t *g = (uint32_t *)host(z->gva); if (!g) return;
    z->zs.next_in = (Bytef *)host(g[0]);
    z->zs.avail_in = g[1];
    z->zs.next_out = (Bytef *)host(g[3]);
    z->zs.avail_out = g[4];
}
static void z_sync_out(zshadow *z)
{
    uint32_t *g = (uint32_t *)host(z->gva); if (!g) return;
    uint32_t base_in = g[0], base_out = g[3];
    g[0] = base_in + (uint32_t)((uint8_t *)z->zs.next_in - (uint8_t *)host(base_in));
    g[1] = z->zs.avail_in;
    g[2] = (uint32_t)z->zs.total_in;
    g[3] = base_out + (uint32_t)((uint8_t *)z->zs.next_out - (uint8_t *)host(base_out));
    g[4] = z->zs.avail_out;
    g[5] = (uint32_t)z->zs.total_out;
    g[11] = (uint32_t)z->zs.data_type;
    g[12] = (uint32_t)z->zs.adler;
}
static uint32_t w_inflate_init(uint32_t strm, uint32_t ver, uint32_t sz, uint32_t a)
{
    (void)ver; (void)sz; (void)a;
    zshadow *z = z_of(strm, 1); if (!z) return (uint32_t)Z_MEM_ERROR;
    return (uint32_t)inflateInit(&z->zs);
}
static uint32_t w_inflate_init2(uint32_t strm, uint32_t wb, uint32_t ver, uint32_t sz)
{
    (void)ver; (void)sz;
    zshadow *z = z_of(strm, 1); if (!z) return (uint32_t)Z_MEM_ERROR;
    return (uint32_t)inflateInit2(&z->zs, (int)wb);
}
static uint32_t w_inflate(uint32_t strm, uint32_t flush, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    z_sync_in(z);
    int r = inflate(&z->zs, (int)flush);
    z_sync_out(z);
    return (uint32_t)r;
}
static uint32_t w_inflate_end(uint32_t strm, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    int r = inflateEnd(&z->zs); z->live = 0;
    return (uint32_t)r;
}
static uint32_t w_inflate_reset(uint32_t strm, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    return (uint32_t)inflateReset(&z->zs);
}
static uint32_t w_deflate_init(uint32_t strm, uint32_t level, uint32_t ver, uint32_t sz)
{
    (void)ver; (void)sz;
    zshadow *z = z_of(strm, 1); if (!z) return (uint32_t)Z_MEM_ERROR;
    return (uint32_t)deflateInit(&z->zs, (int)level);
}
static uint32_t w_deflate_init2(uint32_t strm, uint32_t level, uint32_t method, uint32_t wb)
{
    uint32_t mem = stack_word(0);
    zshadow *z = z_of(strm, 1); if (!z) return (uint32_t)Z_MEM_ERROR;
    return (uint32_t)deflateInit2(&z->zs, (int)level, (int)method, (int)wb, (int)mem, (int)stack_word(1));
}
static uint32_t w_deflate(uint32_t strm, uint32_t flush, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    z_sync_in(z);
    int r = deflate(&z->zs, (int)flush);
    z_sync_out(z);
    return (uint32_t)r;
}
static uint32_t w_deflate_end(uint32_t strm, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    int r = deflateEnd(&z->zs); z->live = 0;
    return (uint32_t)r;
}
static uint32_t w_deflate_reset(uint32_t strm, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    zshadow *z = z_of(strm, 0); if (!z) return (uint32_t)Z_STREAM_ERROR;
    return (uint32_t)deflateReset(&z->zs);
}
static uint32_t w_crc32(uint32_t crc, uint32_t buf, uint32_t len, uint32_t a)
{
    (void)a;
    uint8_t *p = host(buf);
    return (uint32_t)crc32(crc, p, len);
}
static uint32_t w_gzopen(uint32_t path, uint32_t mode, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char buf[1200]; const char *hp = gpath(path, buf, sizeof(buf));
    gzFile g = gzopen(hp, gstr(mode));
    if (!g) set_gerrno(errno);
    return tl_a32_intern_host(g);
}
static uint32_t w_gzread(uint32_t gz, uint32_t buf, uint32_t len, uint32_t a)
{
    (void)a;
    gzFile g = (gzFile)tl_a32_hostptr(gz); uint8_t *p = host(buf);
    return (g && p) ? (uint32_t)gzread(g, p, len) : 0;
}
static uint32_t w_gzwrite(uint32_t gz, uint32_t buf, uint32_t len, uint32_t a)
{
    (void)a;
    gzFile g = (gzFile)tl_a32_hostptr(gz); uint8_t *p = host(buf);
    return (g && p) ? (uint32_t)gzwrite(g, p, len) : 0;
}
static uint32_t w_gzclose(uint32_t gz, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; gzFile g = (gzFile)tl_a32_hostptr(gz); return g ? (uint32_t)gzclose(g) : 0; }
static uint32_t w_gzeof(uint32_t gz, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; gzFile g = (gzFile)tl_a32_hostptr(gz); return g ? (uint32_t)gzeof(g) : 1; }
static uint32_t w_gzseek(uint32_t gz, uint32_t off, uint32_t whence, uint32_t a)
{ (void)a; gzFile g = (gzFile)tl_a32_hostptr(gz); return g ? (uint32_t)gzseek(g, (z_off_t)(int32_t)off, (int)whence) : (uint32_t)-1; }
static uint32_t w_gztell(uint32_t gz, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; gzFile g = (gzFile)tl_a32_hostptr(gz); return g ? (uint32_t)gztell(g) : (uint32_t)-1; }

/* fd-level file calls */
static int oflags_bionic_to_host(int f)
{
    int o = f & 3; /* O_RDONLY/O_WRONLY/O_RDWR agree */
    if (f & 0x40) o |= O_CREAT;
    if (f & 0x80) o |= O_EXCL;
    if (f & 0x200) o |= O_TRUNC;
    if (f & 0x400) o |= O_APPEND;
    if (f & 0x800) o |= O_NONBLOCK;
    return o;
}
static uint32_t w_open(uint32_t path, uint32_t flags, uint32_t mode, uint32_t a)
{
    (void)a;
    char buf[1200]; const char *hp = gpath(path, buf, sizeof(buf));
    int fd = open(hp, oflags_bionic_to_host((int)flags), (mode_t)mode);
    if (fd < 0) set_gerrno(errno);
    return (uint32_t)fd;
}
static uint32_t w_lseek(uint32_t fd, uint32_t off, uint32_t whence, uint32_t a)
{
    (void)a;
    off_t r = lseek((int)fd, (off_t)(int32_t)off, (int)whence);
    if (r < 0) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_lseek64(uint32_t fd, uint32_t pad, uint32_t lo, uint32_t hi)
{
    (void)pad; /* AAPCS: the 64-bit offset sits in r2:r3, whence on the stack */
    int64_t off = (int64_t)(((uint64_t)hi << 32) | lo);
    off_t r = lseek((int)fd, (off_t)off, (int)stack_word(0));
    if (r < 0) set_gerrno(errno);
    CPU.r[1] = (uint32_t)((uint64_t)r >> 32);
    return (uint32_t)r;
}
static void fill_gstat(uint32_t va, const struct stat *st)
{
    uint32_t *g = (uint32_t *)host(va); if (!g) return;
    memset(g, 0, 128);
    g[0] = 1; g[1] = 0;                       /* st_dev (u64) */
    g[2] = 1; g[3] = 0;                       /* st_ino (u64) */
    g[4] = (uint32_t)st->st_mode;             /* +0x10 */
    g[5] = 1;                                 /* st_nlink */
    g[6] = 0; g[7] = 0;                       /* uid/gid */
    g[8] = 0; g[9] = 0;                       /* st_rdev */
    g[12] = (uint32_t)st->st_size;            /* +0x30 */
    g[13] = (uint32_t)((uint64_t)st->st_size >> 32);
    g[14] = 4096;                             /* st_blksize */
    g[16] = (uint32_t)st->st_mtime;           /* st_mtime-ish */
}
static uint32_t w_stat(uint32_t path, uint32_t buf, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char pb[1200]; const char *hp = gpath(path, pb, sizeof(pb));
    struct stat st;
    int r = stat(hp, &st);
    if (r) { set_gerrno(errno); return (uint32_t)r; }
    fill_gstat(buf, &st);
    return 0;
}
static uint32_t w_fstat(uint32_t fd, uint32_t buf, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    struct stat st;
    int r = fstat((int)fd, &st);
    if (r) { set_gerrno(errno); return (uint32_t)r; }
    fill_gstat(buf, &st);
    return 0;
}
static uint32_t w_access(uint32_t path, uint32_t mode, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char pb[1200]; const char *hp = gpath(path, pb, sizeof(pb));
    int r = access(hp, (int)mode); if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_mkdir(uint32_t path, uint32_t mode, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char pb[1200]; const char *hp = gpath(path, pb, sizeof(pb));
    int r = mkdir(hp, (mode_t)mode); if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_unlink(uint32_t path, uint32_t a, uint32_t b, uint32_t c) { return w_remove(path, a, b, c); }
static uint32_t w_getcwd(uint32_t buf, uint32_t sz, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char *p = (char *)host(buf); if (!p) return 0;
    snprintf(p, sz ? sz : 1, "%s", tl_data_dir());
    return buf;
}
static uint32_t w_chdir(uint32_t path, uint32_t a, uint32_t b, uint32_t c)
{ (void)path; (void)a; (void)b; (void)c; return 0; }

/* mmap over the guest arena (1.0.32): MMKV maps its file and writes
   through the mapping, so a stubbed mmap (returns 0) left it
   copying into the void. A mapping is arena bytes; a file-backed
   MAP_SHARED mapping reads in at map time and writes back on
   msync/munmap. MAP_FAILED is (void*)-1. */
#define A32_MAX_MAPS 64
static struct { uint32_t va, len; int fd; int64_t off; bool shared; } Gmaps[A32_MAX_MAPS];
static struct { uint32_t va, cap; } Gmapfree[A32_MAX_MAPS];
static uint32_t a32_mmap(uint32_t len, uint32_t flags, int fd, int64_t off)
{
    if (!len) { set_gerrno(EINVAL); return 0xFFFFFFFFu; }
    uint32_t need = (len + 4095u) & ~4095u;
    uint32_t va = 0;
    /* reuse a released mapping's arena (1.0.33): repeated map/unmap
       (MMKV resize, sqlite -shm) otherwise exhausts the bump arena */
    for (int i = 0; i < A32_MAX_MAPS; i++) if (Gmapfree[i].va && Gmapfree[i].cap >= need) { va = Gmapfree[i].va; Gmapfree[i].va = 0; break; }
    if (!va) va = halloc(need);
    if (!va) { set_gerrno(ENOMEM); return 0xFFFFFFFFu; }
    memset(host(va), 0, len);
    bool shared = (flags & 1) != 0;   /* MAP_SHARED */
    if (fd >= 0) {
        ssize_t r = pread(fd, host(va), len, (off_t)off);
        if (r < 0) set_gerrno(errno);
    }
    for (int i = 0; i < A32_MAX_MAPS; i++) if (!Gmaps[i].va) {
        Gmaps[i].va = va; Gmaps[i].len = len; Gmaps[i].fd = fd; Gmaps[i].off = off; Gmaps[i].shared = shared;
        break;
    }
    return va;
}
static void a32_map_writeback(int i)
{
    if (Gmaps[i].shared && Gmaps[i].fd >= 0 && host(Gmaps[i].va)) {
        ssize_t r = pwrite(Gmaps[i].fd, host(Gmaps[i].va), Gmaps[i].len, (off_t)Gmaps[i].off);
        if (r < 0) set_gerrno(errno);
    }
}
static uint32_t w_mmap(uint32_t addr, uint32_t len, uint32_t prot, uint32_t flags)
{
    (void)prot;
    int fd = (int)stack_word(0);
    int64_t off = (int64_t)(((uint64_t)stack_word(2) << 32) | stack_word(1));   /* bionic off_t is 64-bit (1.0.33: hi word too) */
    if ((flags & 0x10) && addr) {   /* MAP_FIXED: reuse the arena at addr when it is a live mapping */
        for (int i = 0; i < A32_MAX_MAPS; i++) if (Gmaps[i].va && addr >= Gmaps[i].va && addr < Gmaps[i].va + Gmaps[i].len) {
            a32_map_writeback(i);
            Gmaps[i].va = 0;
            for (int j = 0; j < A32_MAX_MAPS; j++) if (!Gmapfree[j].va) { Gmapfree[j].va = addr; Gmapfree[j].cap = len; break; }
            break;
        }
    }
    return a32_mmap(len, flags, fd, off);
}
static uint32_t w_munmap(uint32_t va, uint32_t len, uint32_t a, uint32_t b)
{
    (void)len; (void)a; (void)b;
    for (int i = 0; i < A32_MAX_MAPS; i++) if (Gmaps[i].va && va >= Gmaps[i].va && va < Gmaps[i].va + Gmaps[i].len) {
        a32_map_writeback(i);
        for (int j = 0; j < A32_MAX_MAPS; j++) if (!Gmapfree[j].va) { Gmapfree[j].va = Gmaps[i].va; Gmapfree[j].cap = (Gmaps[i].len + 4095u) & ~4095u; break; }
        Gmaps[i].va = 0;
        return 0;
    }
    return 0;
}
static uint32_t w_msync(uint32_t va, uint32_t len, uint32_t flags, uint32_t a)
{
    (void)len; (void)flags; (void)a;
    for (int i = 0; i < A32_MAX_MAPS; i++) if (Gmaps[i].va && va >= Gmaps[i].va && va < Gmaps[i].va + Gmaps[i].len) a32_map_writeback(i);
    return 0;
}
static uint32_t w_mprotect(uint32_t va, uint32_t len, uint32_t prot, uint32_t a)
{ (void)va; (void)len; (void)prot; (void)a; return 0; }
static uint32_t w_flock(uint32_t fd, uint32_t op, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    int r = flock((int)fd, (int)op);
    if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_ftruncate(uint32_t fd, uint32_t lo, uint32_t hi, uint32_t a)
{
    (void)a;
    int64_t len = (int64_t)(((uint64_t)hi << 32) | lo);
    int r = ftruncate((int)fd, (off_t)len);
    if (r) set_gerrno(errno);
    return (uint32_t)r;
}
static uint32_t w_mkstemp(uint32_t tpl, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    char buf[1200]; const char *hp = gpath(tpl, buf, sizeof(buf));
    char tmp[1200]; snprintf(tmp, sizeof(tmp), "%s", hp);
    int fd = mkstemp(tmp);
    if (fd < 0) { set_gerrno(errno); return (uint32_t)fd; }
    /* the guest template ends in XXXXXX: write the chosen suffix back */
    char *g = (char *)host(tpl);
    if (g) { size_t gl = strlen(g), tl = strlen(tmp); if (tl >= 6 && gl >= 6) memcpy(g + gl - 6, tmp + tl - 6, 6); }
    return (uint32_t)fd;
}
static uint32_t w_open2(uint32_t path, uint32_t flags, uint32_t a, uint32_t b) { return w_open(path, flags, 0666, a); (void)b; }
static uint32_t w_sendfile(uint32_t out, uint32_t in, uint32_t offp, uint32_t count)
{
    off_t off = 0; off_t *op = NULL;
    if (offp) { uint32_t *g = (uint32_t *)host(offp); if (g) { off = (off_t)(((uint64_t)g[1] << 32) | g[0]); op = &off; } }
    uint8_t buf[8192]; uint32_t done = 0;
    while (done < count) {
        size_t want = count - done < sizeof(buf) ? count - done : sizeof(buf);
        ssize_t r = op ? pread((int)in, buf, want, off) : read((int)in, buf, want);
        if (r <= 0) { if (r < 0) set_gerrno(errno); break; }
        ssize_t w = write((int)out, buf, (size_t)r);
        if (w <= 0) { set_gerrno(errno); break; }
        done += (uint32_t)w; if (op) off += w;
        if (w < r) break;
    }
    if (op) { uint32_t *g = (uint32_t *)host(offp); if (g) { g[0] = (uint32_t)off; g[1] = (uint32_t)((uint64_t)off >> 32); } }
    return done ? done : (uint32_t)-1;
}
static uint32_t w_posix_memalign(uint32_t out, uint32_t align, uint32_t size, uint32_t a)
{
    (void)a;
    if (!align || (align & (align - 1))) return EINVAL;
    uint32_t p = halloc(size + align + 16);
    if (!p) return ENOMEM;
    uint32_t q = (p + 16 + align - 1) & ~(align - 1);
    store32(q - 16, size);   /* sized_alloc layout: realloc reads the size at p-16 (1.0.33) */
    store32(out, q);
    return 0;
}
static uint32_t w_strnlen(uint32_t s, uint32_t maxlen, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    const char *p = (const char *)host(s);
    if (!p) return 0;
    size_t room = (size_t)(Gcap - s);
    return (uint32_t)strnlen(p, maxlen < room ? maxlen : room);
}
static uint32_t w_ioctl(uint32_t fd, uint32_t req, uint32_t arg, uint32_t a)
{
    (void)fd; (void)a;
    if (req == 0x541B /* FIONREAD */ && arg) { store32(arg, 0); return 0; }
    set_gerrno(ENOTTY);
    return (uint32_t)-1;
}
/* DIR over a host DIR*: guest block word0 = hostptr, dirent at +8
   (bionic 64-bit dirent: ino u64, off u64, reclen u16, type u8,
   name at +19). */
static uint32_t w_opendir(uint32_t path, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    char buf[1200]; const char *hp = gpath(path, buf, sizeof(buf));
    DIR *d = opendir(hp);
    if (!d) { set_gerrno(errno); return 0; }
    uint32_t p = halloc(288);
    if (!p) { closedir(d); return 0; }
    memset(host(p), 0, 288);
    store32(p, tl_a32_intern_host(d));
    return p;
}
static uint32_t w_readdir(uint32_t dp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    if (!dp) return 0;
    DIR *d = (DIR *)tl_a32_hostptr(load32(dp));
    if (!d) return 0;
    struct dirent *e = readdir(d);
    if (!e) return 0;
    uint32_t va = dp + 8;
    uint8_t *g = host(va);
    if (!g) return 0;
    memset(g, 0, 280);
    uint64_t ino = (uint64_t)e->d_ino;
    memcpy(g, &ino, 8);
    uint16_t reclen = 280;
    memcpy(g + 16, &reclen, 2);
    g[18] = (uint8_t)e->d_type;
    snprintf((char *)g + 19, 256, "%s", e->d_name);
    return va;
}
static uint32_t w_closedir(uint32_t dp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    if (!dp) return (uint32_t)-1;
    DIR *d = (DIR *)tl_a32_hostptr(load32(dp));
    return d ? (uint32_t)closedir(d) : (uint32_t)-1;
}
/* dlopen/dlsym over the a32 libraries: handles are small ids into
   a table (a host pointer does not fit the guest's 32 bits). */
static tl_lib *Gdl[64];
static uint32_t dl_handle(tl_lib *L)
{
    for (int i = 0; i < 64; i++) if (!Gdl[i]) { Gdl[i] = L; return (uint32_t)(i + 2); }
    return 0;
}
static uint32_t w_dlopen(uint32_t name, uint32_t flags, uint32_t a, uint32_t b)
{
    (void)flags; (void)a; (void)b;
    if (!name) return 1;   /* RTLD_DEFAULT: dlsym searches every mapped library */
    const char *n = gstr(name);
    const char *base = strrchr(n, '/'); base = base ? base + 1 : n;
    tl_lib *L = tl_ld_find_lib(base);
    if (!L || !tl_ld_is_arm32(L)) {
        /* a 32-bit guest dlopens 32-bit libraries (1.0.33): the
           arm64-first load handed back a library it cannot call */
        L = tl_ld_load32(base);
    }
    return L && tl_ld_is_arm32(L) ? dl_handle(L) : 0;
}
static uint32_t w_dlsym(uint32_t h, uint32_t name, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    const char *n = gstr(name);
    if (h == 1) return lookup_export(n);
    if (h >= 2 && h < 66 && Gdl[h - 2]) {
        void *t = tl_a32_sym(Gdl[h - 2], n);
        return t ? (uint32_t)(uintptr_t)t : lookup_export(n);
    }
    return 0;
}
static uint32_t w_dlclose(uint32_t h, uint32_t a, uint32_t b, uint32_t c) { (void)h; (void)a; (void)b; (void)c; return 0; }
static uint32_t w_dlerror(uint32_t a, uint32_t b, uint32_t c, uint32_t d) { (void)a; (void)b; (void)c; (void)d; return 0; }
/* syscall(): the arm32 numbers guest code reaches for directly. */
static uint32_t w_syscall(uint32_t nr, uint32_t a1, uint32_t a2, uint32_t a3)
{
    uint32_t a4 = stack_word(0), a5 = stack_word(1), a6 = stack_word(2);
    switch (nr) {
    case 224: return (uint32_t)getpid();                       /* gettid (main-thread guest) */
    case 20: return (uint32_t)getpid();                        /* getpid */
    case 192: return a32_mmap(a2, a4, (int)a5, (int64_t)a6 << 12);   /* mmap2: offset in pages */
    case 91: return w_munmap(a1, a2, 0, 0);                    /* munmap */
    case 125: return 0;                                        /* mprotect */
    case 45: return 0;                                         /* brk: arena is fixed */
    case 240: {                                                /* futex WAIT/WAKE, Glk released while waiting */
        uint32_t uaddr = a1, op = a2 & 0x7f, val = a3;
        static struct { uint32_t va; pthread_cond_t cv; pthread_mutex_t lk; bool live; } ft[64];
        static pthread_mutex_t ftlk = PTHREAD_MUTEX_INITIALIZER;
        pthread_mutex_lock(&ftlk);
        int slot = -1;
        for (int i = 0; i < 64; i++) if (ft[i].live && ft[i].va == uaddr) { slot = i; break; }
        if (slot < 0) for (int i = 0; i < 64; i++) if (!ft[i].live) { slot = i; ft[i].live = true; ft[i].va = uaddr; pthread_cond_init(&ft[i].cv, NULL); pthread_mutex_init(&ft[i].lk, NULL); break; }
        pthread_mutex_unlock(&ftlk);
        if (slot < 0) { set_gerrno(EAGAIN); return (uint32_t)-1; }
        if (op == 1) {   /* FUTEX_WAKE */
            pthread_mutex_lock(&ft[slot].lk);
            if (val > 1) pthread_cond_broadcast(&ft[slot].cv); else pthread_cond_signal(&ft[slot].cv);
            pthread_mutex_unlock(&ft[slot].lk);
            return val;
        }
        if (op != 0) { set_gerrno(ENOSYS); return (uint32_t)-1; }
        uint32_t *cell = (uint32_t *)host(uaddr);
        if (!cell || *cell != val) { set_gerrno(EAGAIN); return (uint32_t)-1; }
        int depth = Gdepth; Gdepth = 0;
        pthread_mutex_unlock(&Glk);
        pthread_mutex_lock(&ft[slot].lk);
        int r;
        if (a4) {
            uint32_t *ts = (uint32_t *)host(a4);
            struct timespec dl;
            clock_gettime(CLOCK_REALTIME, &dl);
            if (ts) { dl.tv_sec += ts[0]; dl.tv_nsec += ts[2]; if (dl.tv_nsec >= 1000000000L) { dl.tv_sec++; dl.tv_nsec -= 1000000000L; } }
            r = pthread_cond_timedwait(&ft[slot].cv, &ft[slot].lk, &dl);
        } else r = pthread_cond_wait(&ft[slot].cv, &ft[slot].lk);
        pthread_mutex_unlock(&ft[slot].lk);
        pthread_mutex_lock(&Glk);
        Gdepth = depth;
        if (r == ETIMEDOUT) { set_gerrno(ETIMEDOUT); return (uint32_t)-1; }
        return 0;
    }
    case 263: {                                                /* clock_gettime */
        struct timespec ts; clock_gettime((clockid_t)a1, &ts);
        uint32_t *o = (uint32_t *)host(a2);
        if (o) { o[0] = (uint32_t)ts.tv_sec; o[1] = 0; o[2] = (uint32_t)ts.tv_nsec; o[3] = 0; }
        return 0;
    }
    case 384: {                                                /* getrandom */
        uint8_t *p = host(a1);
        if (!p) { set_gerrno(EFAULT); return (uint32_t)-1; }
        uint32_t n = range_clamp(a1, a2);
        arc4random_buf(p, n);
        return n;
    }
    case 54: return w_ioctl(a1, a2, a3, 0);                    /* ioctl */
    case 221: return (uint32_t)fcntl((int)a1, (int)a2, (int)a3);   /* fcntl64 */
    case 118: {                                                /* fsync */
        int r = fsync((int)a1); if (r) set_gerrno(errno); return (uint32_t)r;
    }
    case 268: return 0;                                        /* tgkill: no signal delivery in the interpreter */
    case 172: return 0;                                        /* prctl */
    default:
        set_gerrno(ENOSYS);
        return (uint32_t)-1;
    }
}

/* time */
static uint32_t w_gettimeofday(uint32_t tv, uint32_t tz, uint32_t a, uint32_t b)
{
    (void)tz; (void)a; (void)b;
    struct timeval t;
    gettimeofday(&t, NULL);
    uint32_t *o = (uint32_t *)host(tv);
    if (o) { o[0] = (uint32_t)t.tv_sec; o[1] = (uint32_t)t.tv_usec; }
    return 0;
}
static uint32_t w_time(uint32_t tp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    time_t t = time(NULL);
    if (tp) store32(tp, (uint32_t)t);
    return (uint32_t)t;
}
static uint32_t w_clock(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return (uint32_t)clock(); }
static void gtm_fill(uint32_t va, const struct tm *t)
{
    uint32_t *g = (uint32_t *)host(va); if (!g) return;
    g[0] = (uint32_t)t->tm_sec; g[1] = (uint32_t)t->tm_min; g[2] = (uint32_t)t->tm_hour;
    g[3] = (uint32_t)t->tm_mday; g[4] = (uint32_t)t->tm_mon; g[5] = (uint32_t)t->tm_year;
    g[6] = (uint32_t)t->tm_wday; g[7] = (uint32_t)t->tm_yday; g[8] = (uint32_t)t->tm_isdst;
    g[9] = 0; g[10] = 0;
}
static void gtm_read(uint32_t va, struct tm *t)
{
    uint32_t *g = (uint32_t *)host(va); memset(t, 0, sizeof(*t)); if (!g) return;
    t->tm_sec = (int)g[0]; t->tm_min = (int)g[1]; t->tm_hour = (int)g[2];
    t->tm_mday = (int)g[3]; t->tm_mon = (int)g[4]; t->tm_year = (int)g[5];
    t->tm_wday = (int)g[6]; t->tm_yday = (int)g[7]; t->tm_isdst = (int)g[8];
}
static uint32_t Gtm_buf;
static uint32_t w_localtime(uint32_t tp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    time_t t = (time_t)(int32_t)load32(tp);
    struct tm tmv; localtime_r(&t, &tmv);
    if (!Gtm_buf) Gtm_buf = halloc(64);
    gtm_fill(Gtm_buf, &tmv);
    return Gtm_buf;
}
static uint32_t w_gmtime(uint32_t tp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    time_t t = (time_t)(int32_t)load32(tp);
    struct tm tmv; gmtime_r(&t, &tmv);
    if (!Gtm_buf) Gtm_buf = halloc(64);
    gtm_fill(Gtm_buf, &tmv);
    return Gtm_buf;
}
static uint32_t w_mktime(uint32_t tp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    struct tm tmv; gtm_read(tp, &tmv);
    time_t t = mktime(&tmv);
    gtm_fill(tp, &tmv);
    return (uint32_t)t;
}
static uint32_t w_strftime(uint32_t buf, uint32_t max, uint32_t fmt, uint32_t tp)
{
    struct tm tmv; gtm_read(tp, &tmv);
    char *p = (char *)host(buf); if (!p) return 0;
    return (uint32_t)strftime(p, max, gstr(fmt), &tmv);
}
static uint32_t w_difftime(uint32_t alo, uint32_t ahi, uint32_t blo, uint32_t bhi)
{
    (void)ahi; (void)bhi;
    return wr_d(difftime((time_t)(int32_t)alo, (time_t)(int32_t)blo));
}
static uint32_t w_ctime(uint32_t tp, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    time_t t = (time_t)(int32_t)load32(tp);
    char buf[64]; ctime_r(&t, buf);
    static uint32_t cb; if (!cb) cb = halloc(64);
    char *p = (char *)host(cb); if (p) snprintf(p, 64, "%s", buf);
    return cb;
}

/* libm */
#define F1(name) static uint32_t w_##name(uint32_t x, uint32_t a, uint32_t b, uint32_t c) { (void)a; (void)b; (void)c; return wr_f(name(rd_f(x))); }
#define F2(name) static uint32_t w_##name(uint32_t x, uint32_t y, uint32_t a, uint32_t b) { (void)a; (void)b; return wr_f(name(rd_f(x), rd_f(y))); }
#define D1(name) static uint32_t w_##name(uint32_t lo, uint32_t hi, uint32_t a, uint32_t b) { (void)a; (void)b; return wr_d(name(rd_d(lo, hi))); }
#define D2(name) static uint32_t w_##name(uint32_t alo, uint32_t ahi, uint32_t blo, uint32_t bhi) { return wr_d(name(rd_d(alo, ahi), rd_d(blo, bhi))); }
F1(sinf) F1(cosf) F1(tanf) F1(asinf) F1(acosf) F1(atanf) F1(sqrtf) F1(expf) F1(logf) F1(log10f) F1(floorf) F1(ceilf) F1(roundf) F1(fabsf) F1(sinhf) F1(coshf) F1(tanhf)
F2(atan2f) F2(powf) F2(fmodf)
D1(sin) D1(cos) D1(tan) D1(asin) D1(acos) D1(atan) D1(sqrt) D1(exp) D1(log) D1(log10) D1(floor) D1(ceil) D1(round) D1(fabs) D1(sinh) D1(cosh) D1(tanh)
D2(atan2) D2(pow) D2(fmod)
static uint32_t w_modf(uint32_t lo, uint32_t hi, uint32_t ip, uint32_t a)
{
    (void)a;
    double i; double f = modf(rd_d(lo, hi), &i);
    uint32_t *o = (uint32_t *)host(ip); uint64_t q; memcpy(&q, &i, 8);
    if (o) { o[0] = (uint32_t)q; o[1] = (uint32_t)(q >> 32); }
    return wr_d(f);
}
static uint32_t w_frexp(uint32_t lo, uint32_t hi, uint32_t ep, uint32_t a)
{
    (void)a;
    int e; double f = frexp(rd_d(lo, hi), &e);
    if (ep) store32(ep, (uint32_t)e);
    return wr_d(f);
}
static uint32_t w_ldexp(uint32_t lo, uint32_t hi, uint32_t e, uint32_t a)
{ (void)a; return wr_d(ldexp(rd_d(lo, hi), (int)e)); }

/* strings */
static uint32_t w_strcat(uint32_t d, uint32_t s, uint32_t a, uint32_t b)
{ (void)a; (void)b; char *D = (char *)host(d); if (D) strcat(D, gstr(s)); return d; }
static uint32_t w_strncat(uint32_t d, uint32_t s, uint32_t n, uint32_t a)
{ (void)a; char *D = (char *)host(d); if (D) strncat(D, gstr(s), n); return d; }
static uint32_t w_strchr(uint32_t s, uint32_t c, uint32_t a, uint32_t b)
{ (void)a; (void)b; const char *p = strchr(gstr(s), (int)c); return p ? s + (uint32_t)(p - gstr(s)) : 0; }
static uint32_t w_strrchr(uint32_t s, uint32_t c, uint32_t a, uint32_t b)
{ (void)a; (void)b; const char *p = strrchr(gstr(s), (int)c); return p ? s + (uint32_t)(p - gstr(s)) : 0; }
static uint32_t w_strstr(uint32_t s, uint32_t n, uint32_t a, uint32_t b)
{ (void)a; (void)b; const char *p = strstr(gstr(s), gstr(n)); return p ? s + (uint32_t)(p - gstr(s)) : 0; }
static uint32_t w_strspn(uint32_t s, uint32_t set, uint32_t a, uint32_t b)
{ (void)a; (void)b; return (uint32_t)strspn(gstr(s), gstr(set)); }
static uint32_t w_strcspn(uint32_t s, uint32_t set, uint32_t a, uint32_t b)
{ (void)a; (void)b; return (uint32_t)strcspn(gstr(s), gstr(set)); }
static uint32_t w_strpbrk(uint32_t s, uint32_t set, uint32_t a, uint32_t b)
{ (void)a; (void)b; const char *p = strpbrk(gstr(s), gstr(set)); return p ? s + (uint32_t)(p - gstr(s)) : 0; }
static uint32_t w_memchr(uint32_t s, uint32_t c, uint32_t n, uint32_t a)
{ (void)a; uint8_t *p = host(s); if (!p) return 0; void *q = memchr(p, (int)c, n); return q ? s + (uint32_t)((uint8_t *)q - p) : 0; }
static uint32_t w_atoi(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return (uint32_t)atoi(gstr(s)); }
static uint32_t w_atol(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return (uint32_t)atol(gstr(s)); }
static uint32_t w_atof(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return wr_d(atof(gstr(s))); }
static uint32_t w_strtol(uint32_t s, uint32_t endp, uint32_t base, uint32_t a)
{
    (void)a;
    char *end = NULL; long x = strtol(gstr(s), &end, (int)base);
    if (endp) store32(endp, s + (uint32_t)(end - gstr(s)));
    return (uint32_t)x;
}
static uint32_t w_strtoul(uint32_t s, uint32_t endp, uint32_t base, uint32_t a)
{
    (void)a;
    char *end = NULL; unsigned long x = strtoul(gstr(s), &end, (int)base);
    if (endp) store32(endp, s + (uint32_t)(end - gstr(s)));
    return (uint32_t)x;
}
static uint32_t w_strtoll(uint32_t s, uint32_t endp, uint32_t base, uint32_t a)
{
    (void)a;
    char *end = NULL; long long x = strtoll(gstr(s), &end, (int)base);
    if (endp) store32(endp, s + (uint32_t)(end - gstr(s)));
    CPU.r[1] = (uint32_t)((uint64_t)x >> 32);
    return (uint32_t)x;
}
static uint32_t w_strtoull(uint32_t s, uint32_t endp, uint32_t base, uint32_t a)
{
    (void)a;
    char *end = NULL; unsigned long long x = strtoull(gstr(s), &end, (int)base);
    if (endp) store32(endp, s + (uint32_t)(end - gstr(s)));
    CPU.r[1] = (uint32_t)(x >> 32);
    return (uint32_t)x;
}
static uint32_t w_strtod(uint32_t s, uint32_t endp, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char *end = NULL; double x = strtod(gstr(s), &end);
    if (endp) store32(endp, s + (uint32_t)(end - gstr(s)));
    return wr_d(x);
}
static uint32_t w_strerror(uint32_t e, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return gstrdup(strerror((int)e)); }
static uint32_t w_strcoll(uint32_t s, uint32_t t, uint32_t a, uint32_t b)
{ (void)a; (void)b; return (uint32_t)strcmp(gstr(s), gstr(t)); }
static uint32_t Gstrtok_save;
static uint32_t w_strtok(uint32_t s, uint32_t delim, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    char *save = NULL;
    uint32_t cur = s ? s : Gstrtok_save;
    char *base = (char *)host(cur); if (!base) return 0;
    char *tok = strtok_r(base, gstr(delim), &save);
    if (!tok) { Gstrtok_save = 0; return 0; }
    Gstrtok_save = cur + (uint32_t)(save - base);
    return cur + (uint32_t)(tok - base);
}
static uint32_t w_strtok_r(uint32_t s, uint32_t delim, uint32_t savep, uint32_t a)
{
    (void)a;
    uint32_t cur = s ? s : load32(savep);
    char *base = (char *)host(cur); if (!base) return 0;
    char *save = NULL;
    char *tok = strtok_r(base, gstr(delim), &save);
    if (!tok) { store32(savep, 0); return 0; }
    store32(savep, cur + (uint32_t)(save - base));
    return cur + (uint32_t)(tok - base);
}
static uint32_t w_bsearch(uint32_t key, uint32_t base, uint32_t n, uint32_t sz)
{
    uint32_t cmp = stack_word(0);
    uint32_t lo = 0, hi = n;
    while (lo < hi) {
        uint32_t mid = lo + (hi - lo) / 2;
        int32_t r = tl_a32_call(cmp, key, base + mid * sz, 0, 0);
        if (r < 0) hi = mid;
        else if (r > 0) lo = mid + 1;
        else return base + mid * sz;
    }
    return 0;
}
static uint32_t w_qsort(uint32_t base, uint32_t n, uint32_t sz, uint32_t cmp)
{
    /* insertion sort through the guest comparator (arrays here are small) */
    uint8_t tmp[256];
    if (sz > sizeof(tmp)) return 0;
    for (uint32_t i = 1; i < n; i++) {
        uint8_t *e = host(base + i * sz);
        memcpy(tmp, e, sz);
        uint32_t j = i;
        while (j > 0 && tl_a32_call(cmp, base + (j - 1) * sz, base + i * sz, 0, 0) > 0) {
            memcpy(host(base + j * sz), host(base + (j - 1) * sz), sz);
            j--;
        }
        memcpy(host(base + j * sz), tmp, sz);
    }
    return 0;
}

/* ctype */
#define CT1(name) static uint32_t w_##name(uint32_t c, uint32_t a, uint32_t b, uint32_t d) { (void)a; (void)b; (void)d; return (uint32_t)name((int)c); }
CT1(isalpha) CT1(isdigit) CT1(isalnum) CT1(isspace) CT1(ispunct) CT1(iscntrl) CT1(isprint) CT1(isgraph) CT1(isxdigit) CT1(islower) CT1(isupper) CT1(tolower) CT1(toupper)
static uint32_t w_isascii(uint32_t c, uint32_t a, uint32_t b, uint32_t d) { (void)a; (void)b; (void)d; return c < 128; }
static uint32_t w_toascii(uint32_t c, uint32_t a, uint32_t b, uint32_t d) { (void)a; (void)b; (void)d; return c & 127; }
#define WT1(name) static uint32_t w_##name(uint32_t c, uint32_t a, uint32_t b, uint32_t d) { (void)a; (void)b; (void)d; return (uint32_t)name((wint_t)c); }
WT1(iswalpha) WT1(iswdigit) WT1(iswalnum) WT1(iswspace) WT1(iswpunct) WT1(iswcntrl) WT1(iswprint) WT1(iswgraph) WT1(iswxdigit) WT1(iswlower) WT1(iswupper) WT1(towlower) WT1(towupper)
static const wchar_t *gwstr(uint32_t va) { const wchar_t *p = (const wchar_t *)host(va); return p ? p : L""; }
static uint32_t w_wcscmp(uint32_t s, uint32_t t, uint32_t a, uint32_t b)
{ (void)a; (void)b; return (uint32_t)wcscmp(gwstr(s), gwstr(t)); }
static uint32_t w_wcsncmp(uint32_t s, uint32_t t, uint32_t n, uint32_t a)
{ (void)a; return (uint32_t)wcsncmp(gwstr(s), gwstr(t), n); }
static uint32_t w_wcslen(uint32_t s, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return (uint32_t)wcslen(gwstr(s)); }
static uint32_t w_wcscpy(uint32_t d, uint32_t s, uint32_t a, uint32_t b)
{ (void)a; (void)b; wchar_t *D = (wchar_t *)host(d); if (D) wcscpy(D, gwstr(s)); return d; }
static uint32_t w_wcsncpy(uint32_t d, uint32_t s, uint32_t n, uint32_t a)
{ (void)a; wchar_t *D = (wchar_t *)host(d); if (D) wcsncpy(D, gwstr(s), n); return d; }
static uint32_t w_wmemcpy(uint32_t d, uint32_t s, uint32_t n, uint32_t a)
{ (void)a; wchar_t *D = (wchar_t *)host(d); if (D) wmemcpy(D, gwstr(s), n); return d; }
static uint32_t w_wmemmove(uint32_t d, uint32_t s, uint32_t n, uint32_t a)
{ (void)a; wchar_t *D = (wchar_t *)host(d); if (D) wmemmove(D, gwstr(s), n); return d; }
static uint32_t w_wmemset(uint32_t d, uint32_t c, uint32_t n, uint32_t a)
{ (void)a; wchar_t *D = (wchar_t *)host(d); if (D) wmemset(D, (wchar_t)c, n); return d; }
static uint32_t w_wmemcmp(uint32_t s, uint32_t t, uint32_t n, uint32_t a)
{ (void)a; return (uint32_t)wmemcmp(gwstr(s), gwstr(t), n); }

/* misc */
static uint32_t w_getenv(uint32_t name, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    const char *v = getenv(gstr(name));
    return v ? gstrdup(v) : 0;
}
static uint32_t w_sysconf(uint32_t name, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    switch ((int)name) {
    case 39: case 30: case 41: return 4096;   /* _SC_PAGESIZE spellings */
    case 96: case 97: return 4;               /* processors */
    default: return (uint32_t)-1;
    }
}
/* MMKV's page arithmetic divides by getpagesize (1.0.33): a stubbed
   0 makes its mmap length 0 and init fails outright. */
static uint32_t w_getpagesize(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return 4096; }
static uint32_t w_getauxval(uint32_t type, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    switch (type) {
    case 6: return 4096;          /* AT_PAGESZ */
    case 17: return 100;          /* AT_CLKTCK */
    case 16: return 0x4;          /* AT_HWCAP: NEON */
    case 25: {                    /* AT_RANDOM: 16 guest bytes */
        static uint32_t va;
        if (!va) { va = halloc(16); arc4random_buf(host(va), 16); }
        return va;
    }
    default: return 0;
    }
}
static uint32_t w_system_property_get(uint32_t name, uint32_t value, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    const char *n = gstr(name);
    const char *v = !strcmp(n, "ro.build.version.sdk") ? "34" : "";
    char *p = (char *)host(value);
    if (p) { size_t room = (size_t)(Gcap - value); size_t c = strlen(v); if (c >= room) c = room ? room - 1 : 0; memcpy(p, v, c); p[c] = 0; return (uint32_t)c; }
    return 0;
}
static uint32_t w_read_chk(uint32_t fd, uint32_t buf, uint32_t n, uint32_t buflen)
{ if (n > buflen) n = buflen; return wrap_read(fd, buf, n, 0); }
static uint32_t w_strncpy_chk(uint32_t d, uint32_t s, uint32_t n, uint32_t dstlen)
{ if (n > dstlen) n = dstlen; return (uint32_t)(uintptr_t)wrap_strncpy(d, s, n, 0); }
static uint32_t w_dl_iterate_phdr(uint32_t cb, uint32_t data, uint32_t a, uint32_t b);
static uint32_t w_arc4random(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return arc4random(); }
static uint32_t w_rand(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return (uint32_t)rand(); }
static uint32_t w_srand(uint32_t seed, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; srand(seed); return 0; }
static uint32_t w_lrand48(uint32_t a, uint32_t b, uint32_t c, uint32_t d)
{ (void)a; (void)b; (void)c; (void)d; return (uint32_t)lrand48(); }
static uint32_t w_srand48(uint32_t seed, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; srand48((long)seed); return 0; }
static uint32_t w_exit(uint32_t code, uint32_t a, uint32_t b, uint32_t c)
{
    (void)a; (void)b; (void)c;
    tl_log_line("a32: exit(%d)", (int)code);
    CPU.r[R_PC] = SENTINEL;
    return 0;
}
static uint32_t w_raise(uint32_t sig, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; tl_log_line("a32: raise(%d) ignored", (int)sig); return 0; }
static uint32_t w_system(uint32_t cmd, uint32_t a, uint32_t b, uint32_t c)
{ (void)cmd; (void)a; (void)b; (void)c; return (uint32_t)-1; }
static uint32_t w_assert2(uint32_t file, uint32_t line, uint32_t func, uint32_t expr)
{
    tl_log_line("a32: assert %s:%u %s: %s", gstr(file), line, gstr(func), gstr(expr));
    CPU.r[R_PC] = SENTINEL;
    return 0;
}
static uint32_t w_setlocale(uint32_t cat, uint32_t loc, uint32_t a, uint32_t b)
{ (void)cat; (void)loc; (void)a; (void)b; return gstrdup("C"); }
static uint32_t w_setjmp(uint32_t buf, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; tl_a32_cpu_snapshot(buf); return 0; }
static uint32_t w_longjmp(uint32_t buf, uint32_t val, uint32_t a, uint32_t b)
{ (void)a; (void)b; tl_a32_cpu_restore(buf, val); return 0; }

/* pthread keys (the interpreter is serialized, so one slot per key serves) */
static uint32_t Gkeys[64];
static int Gnkeys;
static uint32_t w_key_create(uint32_t key, uint32_t dtor, uint32_t a, uint32_t b)
{
    (void)dtor; (void)a; (void)b;
    if (Gnkeys >= 64) return 11; /* EAGAIN */
    store32(key, (uint32_t)Gnkeys++);
    return 0;
}
static uint32_t w_key_get(uint32_t key, uint32_t a, uint32_t b, uint32_t c)
{ (void)a; (void)b; (void)c; return key < 64 ? Gkeys[key] : 0; }
static uint32_t w_key_set(uint32_t key, uint32_t val, uint32_t a, uint32_t b)
{ (void)a; (void)b; if (key < 64) Gkeys[key] = val; return 0; }
static uint32_t w_cond_timedwait(uint32_t cv, uint32_t mu, uint32_t ts, uint32_t a)
{
    (void)a;
    pthread_cond_t *x = guest_cond(cv);
    pthread_mutex_t *m = guest_mutex(mu);
    if (!x || !m) return 0;
    struct timespec abst;
    uint32_t *g = (uint32_t *)host(ts);
    abst.tv_sec = g ? (time_t)(int32_t)g[0] : 0;
    abst.tv_nsec = g ? (long)g[1] : 0;
    int depth = Gdepth;
    Gdepth = 0;
    pthread_mutex_unlock(&Glk);
    int r = pthread_cond_timedwait(x, m, &abst);
    pthread_mutex_lock(&Glk);
    Gdepth = depth;
    return (uint32_t)r;
}

/* data objects some libraries import as symbols rather than call */
static uint32_t Gobj_tolower, Gobj_toupper, Gobj_ctype, Gobj_guard;
static uint32_t a32_object_va(const char *name)
{
    if (!strcmp(name, "_tolower_tab_") || !strcmp(name, "_toupper_tab_")) {
        uint32_t *slot = !strcmp(name, "_tolower_tab_") ? &Gobj_tolower : &Gobj_toupper;
        if (!*slot) {
            *slot = halloc(384 * 2);
            int16_t *t = (int16_t *)host(*slot);
            if (t) for (int i = 0; i < 384; i++) {
                int c = i - 128;
                t[i] = (int16_t)(c < 0 || c > 255 ? c : (*slot == Gobj_tolower ? tolower(c) : toupper(c)));
            }
        }
        return *slot;
    }
    if (!strcmp(name, "_ctype_")) {
        if (!Gobj_ctype) {
            Gobj_ctype = halloc(257);
            uint8_t *t = host(Gobj_ctype);
            if (t) for (int i = 0; i < 257; i++) {
                int c = i - 1; uint8_t v = 0;
                if (c >= 0) {
                    if (isupper(c)) v |= 0x01;
                    if (islower(c)) v |= 0x02;
                    if (isdigit(c)) v |= 0x04;
                    if (isspace(c)) v |= 0x08;
                    if (ispunct(c)) v |= 0x10;
                    if (iscntrl(c)) v |= 0x20;
                    if (isxdigit(c)) v |= 0x40;
                    if (c == ' ') v |= 0x80;
                }
                t[i] = v;
            }
        }
        return Gobj_ctype;
    }
    if (!strcmp(name, "__sF")) return gsf_va();
    if (!strcmp(name, "stdin")) return gsf_va();
    if (!strcmp(name, "stdout")) return gsf_va() + GFILE_SIZE;
    if (!strcmp(name, "stderr")) return gsf_va() + GFILE_SIZE * 2;
    if (!strcmp(name, "__stack_chk_guard")) {
        if (!Gobj_guard) { Gobj_guard = halloc(4); store32(Gobj_guard, 0xA32CA32Cu); }
        return Gobj_guard;
    }
    return 0;
}

static void seed_libc(void)
{
    #define SEED(n, f) intern_imp(n, (void *)(uintptr_t)(f), 0)
    SEED("_Znwj", wrap_new); SEED("_Znaj", wrap_new); SEED("_Znwm", wrap_new); SEED("_Znam", wrap_new);
    SEED("_ZdlPv", wrap_delete); SEED("_ZdaPv", wrap_delete);
    SEED("__cxa_guard_acquire", wrap_guard_acquire); SEED("__cxa_guard_release", wrap_guard_release);
    SEED("__cxa_guard_abort", wrap_guard_abort); SEED("__cxa_pure_virtual", wrap_pure_virtual);
    SEED("__cxa_begin_cleanup", wrap_ok); SEED("__cxa_call_unexpected", wrap_ok);
    SEED("__cxa_type_match", wrap_ok); SEED("__gnu_Unwind_Find_exidx", wrap_ok);
    SEED("__cxa_throw", wrap_cxa_throw); SEED("_ZSt9terminatev", wrap_pure_virtual);
    SEED("__aeabi_d2iz", w_d2iz); SEED("__aeabi_d2uiz", w_d2uiz);
    SEED("__aeabi_f2iz", w_f2iz); SEED("__aeabi_f2uiz", w_f2uiz);
    SEED("__aeabi_i2d", w_i2d); SEED("__aeabi_ui2d", w_ui2d);
    SEED("__aeabi_i2f", w_i2f); SEED("__aeabi_ui2f", w_ui2f);
    SEED("__aeabi_d2f", w_d2f); SEED("__aeabi_f2d", w_f2d);
    SEED("__errno", wrap_errno);
    SEED("fopen", w_fopen); SEED("freopen", w_freopen); SEED("fclose", w_fclose);
    SEED("fread", w_fread); SEED("fwrite", w_fwrite); SEED("fseek", w_fseek); SEED("ftell", w_ftell);
    SEED("fflush", w_fflush); SEED("fgets", w_fgets); SEED("fputs", w_fputs);
    SEED("fputc", w_fputc); SEED("fgetc", w_fgetc); SEED("getc", w_getc); SEED("putc", w_putc);
    SEED("__srget", w_srget); SEED("__swbuf", w_swbuf);
    SEED("putchar", w_putchar); SEED("puts", w_puts); SEED("ungetc", w_ungetc);
    SEED("feof", w_feof); SEED("ferror", w_ferror); SEED("clearerr", w_clearerr); SEED("fileno", w_fileno);
    SEED("setvbuf", w_setvbuf); SEED("fgetpos", w_fgetpos); SEED("fsetpos", w_fsetpos);
    SEED("tmpfile", w_tmpfile); SEED("remove", w_remove); SEED("rename", w_rename);
    SEED("tmpnam", w_tmpnam); SEED("perror", w_perror);
    SEED("printf", w_printf); SEED("fprintf", w_fprintf); SEED("sprintf", w_sprintf);
    SEED("snprintf", w_snprintf); SEED("vsprintf", w_vsprintf); SEED("vsnprintf", w_vsnprintf);
    SEED("vfprintf", w_vfprintf); SEED("sscanf", w_sscanf); SEED("fscanf", w_fscanf);
    SEED("inflateInit_", w_inflate_init); SEED("inflateInit2_", w_inflate_init2);
    SEED("inflate", w_inflate); SEED("inflateEnd", w_inflate_end); SEED("inflateReset", w_inflate_reset);
    SEED("deflateInit_", w_deflate_init); SEED("deflateInit2_", w_deflate_init2);
    SEED("deflate", w_deflate); SEED("deflateEnd", w_deflate_end); SEED("deflateReset", w_deflate_reset);
    SEED("crc32", w_crc32);
    SEED("gzopen", w_gzopen); SEED("gzread", w_gzread); SEED("gzwrite", w_gzwrite);
    SEED("gzclose", w_gzclose); SEED("gzeof", w_gzeof); SEED("gzseek", w_gzseek); SEED("gztell", w_gztell);
    SEED("open", w_open); SEED("lseek", w_lseek); SEED("lseek64", w_lseek64);
    SEED("__open_2", w_open2); SEED("open64", w_open);
    SEED("stat", w_stat); SEED("fstat", w_fstat); SEED("access", w_access);
    SEED("lstat", w_stat); SEED("stat64", w_stat); SEED("fstat64", w_fstat); SEED("lstat64", w_stat);
    SEED("mmap", w_mmap); SEED("mmap64", w_mmap); SEED("munmap", w_munmap); SEED("msync", w_msync);
    SEED("mprotect", w_mprotect); SEED("flock", w_flock); SEED("ftruncate", w_ftruncate);
    SEED("ftruncate64", w_ftruncate); SEED("mkstemp", w_mkstemp); SEED("sendfile", w_sendfile);
    SEED("posix_memalign", w_posix_memalign); SEED("strnlen", w_strnlen); SEED("ioctl", w_ioctl);
    SEED("opendir", w_opendir); SEED("readdir", w_readdir); SEED("closedir", w_closedir);
    SEED("dlopen", w_dlopen); SEED("dlsym", w_dlsym); SEED("dlclose", w_dlclose); SEED("dlerror", w_dlerror);
    SEED("syscall", w_syscall);
    SEED("mkdir", w_mkdir); SEED("unlink", w_unlink); SEED("getcwd", w_getcwd); SEED("chdir", w_chdir);
    SEED("gettimeofday", w_gettimeofday); SEED("time", w_time); SEED("clock", w_clock);
    SEED("localtime", w_localtime); SEED("gmtime", w_gmtime); SEED("mktime", w_mktime);
    SEED("strftime", w_strftime); SEED("difftime", w_difftime); SEED("ctime", w_ctime);
    SEED("sinf", w_sinf); SEED("cosf", w_cosf); SEED("tanf", w_tanf); SEED("asinf", w_asinf);
    SEED("acosf", w_acosf); SEED("atanf", w_atanf); SEED("atan2f", w_atan2f); SEED("sqrtf", w_sqrtf);
    SEED("powf", w_powf); SEED("expf", w_expf); SEED("logf", w_logf); SEED("log10f", w_log10f);
    SEED("floorf", w_floorf); SEED("ceilf", w_ceilf); SEED("roundf", w_roundf); SEED("fabsf", w_fabsf);
    SEED("fmodf", w_fmodf); SEED("sinhf", w_sinhf); SEED("coshf", w_coshf); SEED("tanhf", w_tanhf);
    SEED("sin", w_sin); SEED("cos", w_cos); SEED("tan", w_tan); SEED("asin", w_asin);
    SEED("acos", w_acos); SEED("atan", w_atan); SEED("atan2", w_atan2); SEED("sqrt", w_sqrt);
    SEED("pow", w_pow); SEED("exp", w_exp); SEED("log", w_log); SEED("log10", w_log10);
    SEED("floor", w_floor); SEED("ceil", w_ceil); SEED("round", w_round); SEED("fabs", w_fabs);
    SEED("fmod", w_fmod); SEED("sinh", w_sinh); SEED("cosh", w_cosh); SEED("tanh", w_tanh);
    SEED("modf", w_modf); SEED("frexp", w_frexp); SEED("ldexp", w_ldexp);
    SEED("strcat", w_strcat); SEED("strncat", w_strncat); SEED("strchr", w_strchr);
    SEED("__memcpy_chk", w_memcpy_chk); SEED("__memmove_chk", w_memmove_chk); SEED("__memset_chk", w_memset_chk);
    SEED("__strcpy_chk", w_strcpy_chk); SEED("__strcat_chk", w_strcat_chk); SEED("__strlen_chk", w_strlen_chk);
    SEED("__strchr_chk", w_strchr); SEED("__vsnprintf_chk", w_vsnprintf_chk); SEED("__snprintf_chk", w_snprintf_chk);
    SEED("vasprintf", w_vasprintf); SEED("strdup", w_strdup); SEED("strndup", w_strndup); SEED("wmemchr", w_wmemchr);
    SEED("dl_unwind_find_exidx", wrap_ok); SEED("__gnu_Unwind_Find_exidx", wrap_ok);
    SEED("strrchr", w_strrchr); SEED("strstr", w_strstr); SEED("strspn", w_strspn);
    SEED("strcspn", w_strcspn); SEED("strpbrk", w_strpbrk); SEED("memchr", w_memchr);
    SEED("atoi", w_atoi); SEED("atol", w_atol); SEED("atof", w_atof);
    SEED("strtol", w_strtol); SEED("strtoul", w_strtoul); SEED("strtoll", w_strtoll);
    SEED("strtoull", w_strtoull); SEED("strtod", w_strtod); SEED("strerror", w_strerror);
    SEED("strcoll", w_strcoll); SEED("strtok", w_strtok); SEED("strtok_r", w_strtok_r);
    SEED("bsearch", w_bsearch); SEED("qsort", w_qsort);
    SEED("isalpha", w_isalpha); SEED("isdigit", w_isdigit); SEED("isalnum", w_isalnum);
    SEED("isspace", w_isspace); SEED("ispunct", w_ispunct); SEED("iscntrl", w_iscntrl);
    SEED("isprint", w_isprint); SEED("isgraph", w_isgraph); SEED("isxdigit", w_isxdigit);
    SEED("islower", w_islower); SEED("isupper", w_isupper); SEED("tolower", w_tolower); SEED("toupper", w_toupper);
    SEED("isascii", w_isascii); SEED("toascii", w_toascii);
    SEED("iswalpha", w_iswalpha); SEED("iswdigit", w_iswdigit); SEED("iswalnum", w_iswalnum);
    SEED("iswspace", w_iswspace); SEED("iswpunct", w_iswpunct); SEED("iswcntrl", w_iswcntrl);
    SEED("iswprint", w_iswprint); SEED("iswgraph", w_iswgraph); SEED("iswxdigit", w_iswxdigit);
    SEED("iswlower", w_iswlower); SEED("iswupper", w_iswupper); SEED("towlower", w_towlower); SEED("towupper", w_towupper);
    SEED("wcscmp", w_wcscmp); SEED("wcsncmp", w_wcsncmp); SEED("wcslen", w_wcslen);
    SEED("wcscpy", w_wcscpy); SEED("wcsncpy", w_wcsncpy); SEED("wmemcpy", w_wmemcpy);
    SEED("wmemmove", w_wmemmove); SEED("wmemset", w_wmemset); SEED("wmemcmp", w_wmemcmp);
    SEED("getenv", w_getenv); SEED("sysconf", w_sysconf);
    SEED("getpagesize", w_getpagesize); SEED("getauxval", w_getauxval);
    SEED("__system_property_get", w_system_property_get);
    SEED("__read_chk", w_read_chk); SEED("__strncpy_chk", w_strncpy_chk);
    SEED("dl_iterate_phdr", w_dl_iterate_phdr);
    SEED("pthread_rwlock_init", wrap_rwlock_init); SEED("pthread_rwlock_rdlock", wrap_rwlock_rdlock);
    SEED("pthread_rwlock_wrlock", wrap_rwlock_wrlock); SEED("pthread_rwlock_unlock", wrap_rwlock_unlock);
    SEED("pthread_rwlock_tryrdlock", wrap_rwlock_tryrdlock); SEED("pthread_rwlock_trywrlock", wrap_rwlock_trywrlock);
    SEED("pthread_rwlock_destroy", wrap_ok); SEED("pthread_rwlockattr_init", wrap_ok);
    SEED("pthread_rwlockattr_destroy", wrap_ok); SEED("pthread_rwlockattr_setpshared", wrap_ok);
    SEED("arc4random", w_arc4random); SEED("rand", w_rand); SEED("srand", w_srand);
    SEED("lrand48", w_lrand48); SEED("srand48", w_srand48);
    SEED("exit", w_exit); SEED("_exit", w_exit); SEED("raise", w_raise); SEED("system", w_system);
    SEED("__assert2", w_assert2); SEED("setlocale", w_setlocale);
    SEED("setjmp", w_setjmp); SEED("_setjmp", w_setjmp); SEED("longjmp", w_longjmp); SEED("_longjmp", w_longjmp);
    SEED("pthread_key_create", w_key_create); SEED("pthread_getspecific", w_key_get);
    SEED("pthread_setspecific", w_key_set); SEED("pthread_key_delete", wrap_ok);
    SEED("pthread_mutex_trylock", wrap_mutex_trylock); SEED("pthread_cond_timedwait", w_cond_timedwait);
    #undef SEED
}

static void seed_imports(void)
{
    intern_imp("memcpy", (void *)(uintptr_t)wrap_memcpy, 0);
    intern_imp("memmove", (void *)(uintptr_t)wrap_memmove, 0);
    intern_imp("memset", (void *)(uintptr_t)wrap_memset, 0);
    intern_imp("memcmp", (void *)(uintptr_t)wrap_memcmp, 0);
    intern_imp("strlen", (void *)(uintptr_t)wrap_strlen, 0);
    intern_imp("strcmp", (void *)(uintptr_t)wrap_strcmp, 0);
    intern_imp("strcpy", (void *)(uintptr_t)wrap_strcpy, 0);
    intern_imp("strncpy", (void *)(uintptr_t)wrap_strncpy, 0);
    intern_imp("strncmp", (void *)(uintptr_t)wrap_strncmp, 0);
    intern_imp("malloc", (void *)(uintptr_t)wrap_malloc, 0);
    intern_imp("free", (void *)(uintptr_t)wrap_free, 0);
    intern_imp("calloc", (void *)(uintptr_t)wrap_calloc, 0);
    intern_imp("realloc", (void *)(uintptr_t)wrap_realloc, 0);
    intern_imp("abort", (void *)(uintptr_t)wrap_abort, 0);
    intern_imp("__stack_chk_fail", (void *)(uintptr_t)wrap_abort, 0);
    intern_imp("__android_log_print", (void *)(uintptr_t)wrap_log, 0);
    intern_imp("__android_log_write", (void *)(uintptr_t)wrap_log, 0);
    intern_imp("__aeabi_atexit", (void *)(uintptr_t)wrap_aeabi_atexit, 0);
    intern_imp("__cxa_atexit", (void *)(uintptr_t)wrap_aeabi_atexit, 0);
    intern_imp("__cxa_finalize", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pipe", (void *)(uintptr_t)wrap_pipe, 0);
    intern_imp("close", (void *)(uintptr_t)wrap_close, 0);
    intern_imp("read", (void *)(uintptr_t)wrap_read, 0);
    intern_imp("write", (void *)(uintptr_t)wrap_write, 0);
    intern_imp("fcntl", (void *)(uintptr_t)wrap_fcntl, 0);
    intern_imp("pthread_create", (void *)(uintptr_t)wrap_pthread_create, 0);
    intern_imp("pthread_mutex_init", (void *)(uintptr_t)wrap_mutex_init, 0);
    intern_imp("pthread_mutex_lock", (void *)(uintptr_t)wrap_mutex_lock, 0);
    intern_imp("pthread_mutex_unlock", (void *)(uintptr_t)wrap_mutex_unlock, 0);
    intern_imp("pthread_mutex_destroy", (void *)(uintptr_t)wrap_mutex_destroy, 0);
    intern_imp("pthread_cond_init", (void *)(uintptr_t)wrap_cond_init, 0);
    intern_imp("pthread_cond_wait", (void *)(uintptr_t)wrap_cond_wait, 0);
    intern_imp("pthread_cond_signal", (void *)(uintptr_t)wrap_cond_signal, 0);
    intern_imp("pthread_cond_broadcast", (void *)(uintptr_t)wrap_cond_broadcast, 0);
    intern_imp("pthread_cond_destroy", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_mutexattr_init", (void *)(uintptr_t)wrap_mutexattr_init, 0);
    intern_imp("pthread_mutexattr_settype", (void *)(uintptr_t)wrap_mutexattr_settype, 0);
    intern_imp("pthread_mutexattr_destroy", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_attr_init", (void *)(uintptr_t)wrap_attr_init, 0);
    intern_imp("pthread_attr_setdetachstate", (void *)(uintptr_t)wrap_attr_set, 0);
    intern_imp("pthread_attr_setstacksize", (void *)(uintptr_t)wrap_attr_set, 0);
    intern_imp("pthread_attr_setschedparam", (void *)(uintptr_t)wrap_attr_set, 0);
    intern_imp("pthread_attr_destroy", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_attr_getdetachstate", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_self", (void *)(uintptr_t)wrap_self, 0);
    intern_imp("pthread_detach", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_join", (void *)(uintptr_t)wrap_ok, 0);
    intern_imp("pthread_once", (void *)(uintptr_t)wrap_pthread_once, 0);
    intern_imp("ALooper_prepare", (void *)(uintptr_t)wrap_looper_prepare, 0);
    intern_imp("ALooper_pollAll", (void *)(uintptr_t)wrap_looper_poll, 0);
    intern_imp("ALooper_addFd", (void *)(uintptr_t)wrap_looper_addfd, 0);
    intern_imp("AAssetManager_open", (void *)(uintptr_t)wrap_asset_open, 0);
    intern_imp("AAsset_read", (void *)(uintptr_t)wrap_asset_read, 0);
    intern_imp("AAsset_close", (void *)(uintptr_t)wrap_asset_close, 0);
    intern_imp("AAsset_getLength", (void *)(uintptr_t)wrap_asset_len, 0);
    intern_imp("AAsset_getLength64", (void *)(uintptr_t)wrap_asset_len, 0);
    intern_imp("__aeabi_uidiv", (void *)(uintptr_t)wrap_uidiv, 0);
    intern_imp("__aeabi_uidivmod", (void *)(uintptr_t)wrap_uidivmod, 0);
    intern_imp("__aeabi_idiv", (void *)(uintptr_t)wrap_idiv, 0);
    intern_imp("__aeabi_idivmod", (void *)(uintptr_t)wrap_idivmod, 0);
    intern_imp("__aeabi_uldivmod", (void *)(uintptr_t)wrap_uldivmod, 0);
    intern_imp("__aeabi_memcpy", (void *)(uintptr_t)wrap_memcpy, 0);
    intern_imp("__aeabi_memcpy4", (void *)(uintptr_t)wrap_memcpy, 0);
    intern_imp("__aeabi_memcpy8", (void *)(uintptr_t)wrap_memcpy, 0);
    intern_imp("__aeabi_memmove", (void *)(uintptr_t)wrap_memmove, 0);
    intern_imp("__aeabi_memmove4", (void *)(uintptr_t)wrap_memmove, 0);
    intern_imp("__aeabi_memmove8", (void *)(uintptr_t)wrap_memmove, 0);
    intern_imp("__aeabi_memset", (void *)(uintptr_t)wrap_aeabi_memset, 0);
    intern_imp("__aeabi_memset4", (void *)(uintptr_t)wrap_aeabi_memset, 0);
    intern_imp("__aeabi_memset8", (void *)(uintptr_t)wrap_aeabi_memset, 0);
    intern_imp("__aeabi_memclr", (void *)(uintptr_t)wrap_memclr, 0);
    intern_imp("__aeabi_memclr4", (void *)(uintptr_t)wrap_memclr, 0);
    intern_imp("__aeabi_memclr8", (void *)(uintptr_t)wrap_memclr, 0);
    seed_libc();
}

/* ------------------------------------------------- 32-bit GLES1 bridge
 * Native GLES1 games call gl* directly; those imports used to fall into the
 * generic stub. The bridge marshals by signature: F = float bits, I = int,
 * P = guest pointer (handed to ANGLE as a host pointer), U = uint. The GL
 * context is the one the Java GLSurfaceView made current on this thread. */
static uint32_t Ggl_elem_bound;
static uint32_t Ggl_str_cache[8]; static const char *Ggl_str_host[8];
typedef struct { const char *name; const char *sig; int ret; } glsig; /* ret: 0 void, 1 int, 2 string */
static const glsig Ggl_table[] = {
    { "glAlphaFunc", "IF", 0 }, { "glBindBuffer", "II", 0 }, { "glBindFramebufferOES", "II", 0 },
    { "glBindTexture", "II", 0 }, { "glBlendFunc", "II", 0 }, { "glBufferData", "IIPI", 0 },
    { "glBufferSubData", "IIIP", 0 }, { "glCheckFramebufferStatusOES", "I", 1 },
    { "glClear", "I", 0 }, { "glClearColor", "FFFF", 0 }, { "glClearDepthf", "F", 0 },
    { "glClearStencil", "I", 0 }, { "glColor4f", "FFFF", 0 }, { "glColor4ub", "IIII", 0 },
    { "glColorMask", "IIII", 0 }, { "glColorPointer", "IIIP", 0 },
    { "glDeleteBuffers", "IP", 0 }, { "glDeleteFramebuffersOES", "IP", 0 }, { "glDeleteTextures", "IP", 0 },
    { "glDepthFunc", "I", 0 }, { "glDepthMask", "I", 0 }, { "glDisable", "I", 0 },
    { "glDisableClientState", "I", 0 }, { "glDrawArrays", "III", 0 }, { "glDrawElements", "IIIP", 0 },
    { "glEnable", "I", 0 }, { "glEnableClientState", "I", 0 },
    { "glFramebufferTexture2DOES", "IIIII", 0 }, { "glFrustumf", "FFFFFF", 0 },
    { "glGenBuffers", "IP", 0 }, { "glGenFramebuffersOES", "IP", 0 }, { "glGenTextures", "IP", 0 },
    { "glGenerateMipmapOES", "I", 0 }, { "glGetFloatv", "IP", 0 }, { "glGetIntegerv", "IP", 0 },
    { "glGetString", "I", 2 }, { "glGetError", "", 1 }, { "glHint", "II", 0 },
    { "glLoadIdentity", "", 0 }, { "glMatrixMode", "I", 0 }, { "glMultMatrixf", "P", 0 },
    { "glLoadMatrixf", "P", 0 }, { "glOrthof", "FFFFFF", 0 }, { "glPointSizePointerOES", "IIP", 0 },
    { "glPopMatrix", "", 0 }, { "glPushMatrix", "", 0 }, { "glRotatef", "FFFF", 0 },
    { "glScalef", "FFF", 0 }, { "glScissor", "IIII", 0 }, { "glShadeModel", "I", 0 },
    { "glTexCoordPointer", "IIIP", 0 }, { "glTexEnvi", "III", 0 }, { "glTexEnvf", "IIF", 0 },
    { "glTexImage2D", "IIIIIIIIP", 0 }, { "glTexParameteri", "III", 0 }, { "glTexParameterf", "IIF", 0 },
    { "glTranslatef", "FFF", 0 }, { "glVertexPointer", "IIIP", 0 }, { "glViewport", "IIII", 0 },
    { "glNormalPointer", "IIP", 0 }, { "glPointSize", "F", 0 }, { "glLineWidth", "F", 0 },
    { "glPolygonOffset", "FF", 0 }, { "glStencilFunc", "III", 0 }, { "glStencilOp", "III", 0 },
    { "glStencilMask", "I", 0 }, { "glCullFace", "I", 0 }, { "glFrontFace", "I", 0 },
    { "glFinish", "", 0 }, { "glFlush", "", 0 }, { "glReadPixels", "IIIIIIP", 0 },
    { "glTexSubImage2D", "IIIIIIIIP", 0 }, { "glCompressedTexImage2D", "IIIIIIIP", 0 },
    { "glGetTexParameteriv", "IIP", 0 }, { "glGetTexParameterfv", "IIP", 0 },
    { "glIsEnabled", "I", 1 }, { "glIsTexture", "I", 1 }, { "glIsBuffer", "I", 1 },
    { "glClientActiveTexture", "I", 0 }, { "glActiveTexture", "I", 0 },
    { "glMultiTexCoord4f", "IFFFF", 0 }, { "glFogf", "IF", 0 }, { "glFogfv", "IP", 0 },
    { "glLightfv", "IIP", 0 }, { "glLightf", "IIF", 0 }, { "glMaterialfv", "IIP", 0 },
    { "glClipPlanef", "IP", 0 }, { "glGetClipPlanef", "IP", 0 },
    { NULL, NULL, 0 }
};
static void *gl_resolve(const char *name)
{
    void *fn = tl_egl_resolve(name);
    if (fn) return fn;
    /* OES names on an ES2 context: fall back to the core spelling */
    size_t n = strlen(name);
    if (n > 3 && !strcmp(name + n - 3, "OES")) {
        char alt[64]; snprintf(alt, sizeof(alt), "%.*s", (int)(n - 3), name);
        return tl_egl_resolve(alt);
    }
    return NULL;
}
static uint32_t wrap_gl(const char *name)
{
    /* Resolved once per import name (1.0.32): eglGetProcAddress
       per call per frame was pure overhead, and a missing entry
       logged every frame. Import names are interned, so the name
       pointer is the cache key. */
    static struct { const char *name; const glsig *g; void *fn; bool said; } cache[256];
    static int ncache;
    const glsig *g = NULL;
    void *fn = NULL;
    int ci = -1;
    for (int i = 0; i < ncache; i++) if (cache[i].name == name) { ci = i; break; }
    if (ci >= 0) { g = cache[ci].g; fn = cache[ci].fn; }
    else {
        for (int i = 0; Ggl_table[i].name; i++) if (!strcmp(Ggl_table[i].name, name)) { g = &Ggl_table[i]; break; }
        fn = gl_resolve(name);
        if (ncache < 256) { ci = ncache++; cache[ci].name = name; cache[ci].g = g; cache[ci].fn = fn; cache[ci].said = false; }
    }
    if (!fn) { if (ci < 0 || !cache[ci].said) { if (ci >= 0) cache[ci].said = true; tl_log_line("a32: gl %s missing", name); } return 0; }
    if (!g) { if (ci < 0 || !cache[ci].said) { if (ci >= 0) cache[ci].said = true; tl_log_line("a32: gl %s has no signature", name); } return 0; }
    uint32_t args[10];
    int na = 0;
    for (const char *q = g->sig; *q; q++) if (*q != ' ') na++;
    for (int i = 0; i < na && i < 10; i++)
        args[i] = i < 4 ? CPU.r[i] : stack_word(i - 4);
    if (!strcmp(name, "glBindBuffer") && args[0] == 0x8893) Ggl_elem_bound = args[1];
    typedef uint32_t (*gi)(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
    /* marshal into a host call frame by hand: build typed args per signature */
    float fa[10] = { 0 }; void *pa[10] = { 0 }; int kinds[10] = { 'I', 'I', 'I', 'I', 'I', 'I', 'I', 'I', 'I', 'I' };
    int ki = 0;
    for (const char *q = g->sig; *q && ki < 10; q++) {
        if (*q == ' ') continue;
        kinds[ki] = *q;
        if (*q == 'F') fa[ki] = rd_f(args[ki]);
        else if (*q == 'P') {
            if (!strcmp(name, "glDrawElements") && ki == 3 && Ggl_elem_bound) pa[ki] = (void *)(uintptr_t)args[ki];
            else pa[ki] = args[ki] ? host(args[ki]) : NULL;
        }
        ki++;
    }
    /* call through a generic 10-slot dispatch on the common shapes */
    uint32_t r = 0;
    #define A(i) (kinds[i] == 'F' ? (uint32_t)0 : kinds[i] == 'P' ? (uint32_t)(uintptr_t)pa[i] : args[i])
    if (na == 0) r = ((uint32_t (*)(void))fn)();
    else if (!strcmp(g->sig, "FFFF")) r = ((uint32_t (*)(float, float, float, float))fn)(fa[0], fa[1], fa[2], fa[3]);
    else if (!strcmp(g->sig, "FFFFFF")) r = ((uint32_t (*)(float, float, float, float, float, float))fn)(fa[0], fa[1], fa[2], fa[3], fa[4], fa[5]);
    else if (!strcmp(g->sig, "FFF")) r = ((uint32_t (*)(float, float, float))fn)(fa[0], fa[1], fa[2]);
    else if (!strcmp(g->sig, "FF")) r = ((uint32_t (*)(float, float))fn)(fa[0], fa[1]);
    else if (!strcmp(g->sig, "F")) r = ((uint32_t (*)(float))fn)(fa[0]);
    else if (!strcmp(g->sig, "IF")) r = ((uint32_t (*)(uint32_t, float))fn)(args[0], fa[1]);
    else if (!strcmp(g->sig, "IIF")) r = ((uint32_t (*)(uint32_t, uint32_t, float))fn)(args[0], args[1], fa[2]);
    else if (!strcmp(g->sig, "IFFFF")) r = ((uint32_t (*)(uint32_t, float, float, float, float))fn)(args[0], fa[1], fa[2], fa[3], fa[4]);
    else {
        /* int/pointer shapes: widen every slot to 64 bits so host pointers
         * survive; int parameters read only the low half on arm64. */
        typedef uint64_t (*g10)(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t);
        uint64_t a64[10];
        for (int i = 0; i < 10; i++) a64[i] = kinds[i] == 'P' ? (uint64_t)(uintptr_t)pa[i] : args[i];
        uint64_t r64 = ((g10)fn)(a64[0], a64[1], a64[2], a64[3], a64[4], a64[5], a64[6], a64[7], a64[8], a64[9]);
        r = (uint32_t)r64;
        if (g->ret == 2) {
            const char *str = (const char *)(uintptr_t)r64;
            if (!str) return 0;
            for (int i = 0; i < 8; i++) if (Ggl_str_host[i] == str) return Ggl_str_cache[i];
            uint32_t va = gstrdup(str);
            for (int i = 0; i < 8; i++) if (!Ggl_str_host[i]) { Ggl_str_host[i] = str; Ggl_str_cache[i] = va; break; }
            return va;
        }
        return r;
    }
    #undef A
    if (g->ret == 2) {
        const char *str = (const char *)(uintptr_t)r;
        if (!str) return 0;
        for (int i = 0; i < 8; i++) if (Ggl_str_host[i] == str) return Ggl_str_cache[i];
        uint32_t va = gstrdup(str);
        for (int i = 0; i < 8; i++) if (!Ggl_str_host[i]) { Ggl_str_host[i] = str; Ggl_str_cache[i] = va; break; }
        return va;
    }
    return r;
}

static void *resolve_imp(const char *name)
{
    uint32_t obj = a32_object_va(name);
    if (obj) return (void *)(uintptr_t)obj;
    for (int i = 0; i < Gnimp; i++) if (!strcmp(Gimp_name[i], name)) return (void *)(uintptr_t)imp_va(i);
    void *fn = (void *)(uintptr_t)wrap_ok;
    if (name[0] == 'g' && name[1] == 'l' && name[2] >= 'A' && name[2] <= 'Z') fn = (void *)(uintptr_t)wrap_gl;
    if (!strncmp(name, "AAsset", 6) && strstr(name, "open")) fn = (void *)(uintptr_t)wrap_asset_open;
    else if (!strcmp(name, "ALooper_pollOnce")) fn = (void *)(uintptr_t)wrap_looper_poll;
    int i = intern_imp(name, fn, 0);
    if (i >= 0 && strncmp(name, "egl", 3) && strncmp(name, "__aeabi_", 8) && strncmp(name, "pthread_", 8)
        && name[0] != 'A' && strncmp(name, "__cxa_", 6) && strncmp(name, "__gnu_", 6)
        && strncmp(name, "_Unwind", 7))
        tl_log_line("a32: import %s stubbed", name);
    return i >= 0 ? (void *)(uintptr_t)imp_va(i) : NULL;
}

/* ------------------------------------------------------------------ JNI 32-bit */

enum {
    J_GetVersion = 4, J_FindClass = 6, J_ThrowNew = 14, J_ExceptionOccurred = 15,
    J_ExceptionDescribe = 16, J_ExceptionClear = 17, J_ExceptionCheck = 228,
    J_NewGlobalRef = 21, J_DeleteLocalRef = 23, J_IsSameObject = 24,
    J_NewObject = 28, J_GetObjectClass = 31, J_GetMethodID = 33,
    J_CallObjectMethod = 34, J_CallBooleanMethod = 37, J_CallIntMethod = 49, J_CallVoidMethod = 61,
    J_GetFieldID = 94, J_GetObjectField = 95, J_GetIntField = 100, J_SetObjectField = 104,
    J_GetStaticMethodID = 113, J_CallStaticObjectMethod = 114, J_CallStaticIntMethod = 129,
    J_CallStaticVoidMethod = 141, J_GetStaticFieldID = 144, J_GetStaticObjectField = 145,
    J_SetStaticObjectField = 154, J_GetStringUTFChars = 169,
    J_ReleaseStringUTFChars = 170, J_GetArrayLength = 171, J_RegisterNatives = 215,
    J_GetJavaVM = 219, J_NewStringUTF = 167
};

static tl_jmeth *Gmids[1024];
static tl_jfield *Gfids[1024];
static int nGmids = 1, nGfids = 1;
static uint32_t to_mid(tl_jmeth *m)
{
    if (!m) return 0;
    for (int i = 1; i < nGmids; i++) if (Gmids[i] == m) return (uint32_t)i;
    if (nGmids >= 1024) return 0;
    int i = nGmids++; Gmids[i] = m; return (uint32_t)i;
}
static tl_jmeth *from_mid(uint32_t h) { return h && h < 1024 ? Gmids[h] : NULL; }
static uint32_t to_fid(tl_jfield *f)
{
    if (!f) return 0;
    for (int i = 1; i < nGfids; i++) if (Gfids[i] == f) return (uint32_t)i;
    if (nGfids >= 1024) return 0;
    int i = nGfids++; Gfids[i] = f; return (uint32_t)i;
}
static tl_jfield *from_fid(uint32_t h) { return h && h < 1024 ? Gfids[h] : NULL; }

static uint32_t pack_ret(tl_jmeth *m, jvalue r)
{
    if (!m) return 0;
    if (m->retk == 'L' || m->retk == '[') return to_h(r.l);
    if (m->retk == 'J' || m->retk == 'D') { CPU.r[1] = (uint32_t)(r.j >> 32); return (uint32_t)r.j; }
    if (m->retk == 'Z') return r.z;
    if (m->retk == 'V') return 0;
    return (uint32_t)r.i;
}
static uint32_t jni_invoke(int kind, uint32_t *a)
{
    /* kind 0 instance, 2 static. a[1]=obj/class, a[2]=mid, a[3...] args */
    tl_jmeth *m = from_mid(a[2]);
    if (!m) return 0;
    jobj *self = kind == 2 ? NULL : from_h(a[1]);
    jvalue args[16]; memset(args, 0, sizeof(args));
    int ng = 3;
    for (int i = 0; i < m->nargs && i < 16; i++) {
        char k = m->argk[i];
        if (k == 'J' || k == 'D') {
            args[i].j = ((uint64_t)a[ng + 1] << 32) | a[ng]; ng += 2;
        } else if (k == 'L' || k == '[') args[i].l = from_h(a[ng++]);
        else args[i].i = (int32_t)a[ng++];
    }
    return pack_ret(m, tl_jni_invoke(self, m, false, args));
}

static uint32_t jni_invoke_args(tl_jmeth *m, jobj *self, jvalue *args)
{
    return pack_ret(m, tl_jni_invoke(self, m, false, args));
}
static void read_va_args(tl_jmeth *m, uint32_t ap, jvalue *args)
{
    int off = 0;
    for (int i = 0; i < m->nargs && i < 16; i++) {
        char k = m->argk[i];
        if (k == 'J' || k == 'D') {
            if (off & 4) off += 4;
            args[i].j = (int64_t)(((uint64_t)load32(ap + off + 4) << 32) | load32(ap + off));
            off += 8;
        } else if (k == 'L' || k == '[') { args[i].l = from_h(load32(ap + off)); off += 4; }
        else { args[i].i = (int32_t)load32(ap + off); off += 4; }
    }
}
static void read_a_args(tl_jmeth *m, uint32_t arr, jvalue *args)
{
    for (int i = 0; i < m->nargs && i < 16; i++) {
        uint32_t *e = (uint32_t *)host(arr + (uint32_t)i * 8);
        if (!e) continue;
        char k = m->argk[i];
        if (k == 'J' || k == 'D') args[i].j = (int64_t)(((uint64_t)e[1] << 32) | e[0]);
        else if (k == 'L' || k == '[') args[i].l = from_h(e[0]);
        else args[i].i = (int32_t)e[0];
    }
}
static int call_family(int id)
{
    /* 0 instance, 2 static, 3 nonvirtual, -1 not a call */
    if (id >= 34 && id <= 63) return 0;
    if (id >= 64 && id <= 93) return 3;
    if (id >= 114 && id <= 143) return 2;
    return -1;
}
static int call_variant(int id)
{
    int base = id >= 114 ? 114 : id >= 64 ? 64 : 34;
    return (id - base) % 3; /* 0 plain, 1 V, 2 A */
}

static uint32_t jcall(int id, uint32_t *a)
{
    (void)tl_jni_env();
    {
        int fam = call_family(id);
        if (fam >= 0) {
            int variant = call_variant(id);
            uint32_t midx = fam == 3 ? a[3] : a[2];
            tl_jmeth *m = from_mid(midx);
            if (!m) return 0;
            jobj *self = fam == 2 ? NULL : from_h(a[1]);
            if (variant == 0) {
                if (fam == 3) {
                    uint32_t sh[8]; sh[0] = a[0]; sh[1] = a[1]; sh[2] = a[3];
                    for (int i = 3; i < 8; i++) sh[i] = a[i + 1 <= 7 ? i + 1 : 7];
                    return jni_invoke(0, sh);
                }
                return jni_invoke(fam, a);
            }
            jvalue args[16]; memset(args, 0, sizeof(args));
            uint32_t ap = fam == 3 ? a[4] : a[3];
            if (variant == 1) read_va_args(m, ap, args);
            else read_a_args(m, ap, args);
            return jni_invoke_args(m, self, args);
        }
    }
    switch (id) {
    case J_GetVersion: return 0x00010006;
    case J_FindClass: {
        const char *n = (const char *)host(a[1]);
        jobj *c = n ? tl_jni_class_object(n) : NULL;
        if (!c) tl_log_line("a32: FindClass %s failed", n ? n : "?");
        return to_h(c);
    }
    case J_ExceptionCheck: return tl_jni_pending() ? 1 : 0;
    case J_ExceptionClear: tl_jni_clear(); return 0;
    case J_ExceptionOccurred: return to_h(tl_jni_pending_object());
    case J_NewGlobalRef: return a[1];
    case J_DeleteLocalRef: return 0;
    case J_IsSameObject: return a[1] == a[2];
    case J_GetObjectClass: {
        jobj *o = from_h(a[1]);
        return o && o->cls && o->cls->mirror ? to_h(o->cls->mirror) : 0;
    }
    case J_GetMethodID:
    case J_GetStaticMethodID: {
        jobj *c = from_h(a[1]);
        const char *nm = (const char *)host(a[2]), *sg = (const char *)host(a[3]);
        if (!c || c->kind != TL_K_CLASS || !nm || !sg) return 0;
        tl_jmeth *m = tl_jni_method(c->klass.jc, nm, sg, id == J_GetStaticMethodID);
        return to_mid(m);
    }
    case J_GetFieldID:
    case J_GetStaticFieldID: {
        jobj *c = from_h(a[1]);
        const char *nm = (const char *)host(a[2]), *sg = (const char *)host(a[3]);
        if (!c || c->kind != TL_K_CLASS || !nm) return 0;
        tl_jfield *f = tl_jni_field(c->klass.jc, nm, sg ? sg : "", id == J_GetStaticFieldID);
        return to_fid(f);
    }
    case J_CallObjectMethod:
    case J_CallBooleanMethod:
    case J_CallIntMethod:
    case J_CallVoidMethod:
        return jni_invoke(0, a);
    case J_CallStaticObjectMethod:
    case J_CallStaticIntMethod:
    case J_CallStaticVoidMethod:
        return jni_invoke(2, a);
    case J_NewObject: {
        jobj *c = from_h(a[1]);
        if (!c || c->kind != TL_K_CLASS) return 0;
        jobj *o = tl_jni_new_object(c->klass.jc);
        uint32_t saved = a[1];
        a[1] = to_h(o);
        jni_invoke(0, a);
        a[1] = saved;
        return to_h(o);
    }
    case 27: { /* AllocObject */
        jobj *c = from_h(a[1]);
        return (c && c->kind == TL_K_CLASS) ? to_h(tl_jni_new_object(c->klass.jc)) : 0;
    }
    case 29: case 30: { /* NewObjectV / NewObjectA */
        jobj *c = from_h(a[1]);
        if (!c || c->kind != TL_K_CLASS) return 0;
        tl_jmeth *m = from_mid(a[2]);
        jobj *o = tl_jni_new_object(c->klass.jc);
        if (m) {
            jvalue args[16]; memset(args, 0, sizeof(args));
            if (id == 29) read_va_args(m, a[3], args);
            else read_a_args(m, a[3], args);
            jni_invoke_args(m, o, args);
        }
        return to_h(o);
    }
    case 19: case 20: case 26: return 0; /* local frames: handles are stable here */
    case 22: case 226: case 227: return id == 226 ? a[1] : 0;
    case 233: return 2; /* GetObjectRefType: local */
    case J_ThrowNew: {
        jobj *c = from_h(a[1]);
        const char *msg = (const char *)host(a[2]);
        tl_jni_throw(c && c->kind == TL_K_CLASS ? c->klass.jc->name : "java/lang/Error", msg ? msg : "");
        return 0;
    }
    case J_ExceptionDescribe:
        tl_log_line("a32: JNI exception pending");
        return 0;
    case 95: case 96: case 97: case 98: case 99: case 100: case 101: case 102: case 103:
    case 145: case 146: case 147: case 148: case 149: case 150: case 151: case 152: case 153: {
        jobj *o = from_h(a[1]); tl_jfield *f = from_fid(a[2]);
        jvalue *s = o && f ? tl_jni_field_slot(o, f) : NULL;
        if (!s) return 0;
        int k = id >= 145 ? id - 145 : id - 95; /* 0 object, 6 long, 8 double */
        if (k == 0) return to_h(s->l);
        if (k == 6 || k == 8) { CPU.r[1] = (uint32_t)(s->j >> 32); return (uint32_t)s->j; }
        return (uint32_t)s->i;
    }
    case 104: case 105: case 106: case 107: case 108: case 109: case 110: case 111: case 112:
    case 154: case 155: case 156: case 157: case 158: case 159: case 160: case 161: case 162: {
        jobj *o = from_h(a[1]); tl_jfield *f = from_fid(a[2]);
        jvalue *s = o && f ? tl_jni_field_slot(o, f) : NULL;
        if (!s) return 0;
        int k = id >= 154 ? id - 154 : id - 104;
        if (k == 0) s->l = from_h(a[3]);
        else if (k == 6 || k == 8) s->j = (int64_t)(((uint64_t)a[4] << 32) | a[3]);
        else s->i = (int32_t)a[3];
        return 0;
    }
    case J_NewStringUTF: {
        const char *s = (const char *)host(a[1]);
        return to_h(tl_jni_new_string(s ? s : ""));
    }
    case J_GetStringUTFChars: {
        jobj *s = from_h(a[1]);
        const char *u = tl_jni_string(s);
        if (!u) return 0;
        uint32_t p = halloc((uint32_t)strlen(u) + 1);
        if (p) memcpy(host(p), u, strlen(u) + 1);
        return p;
    }
    case J_ReleaseStringUTFChars: return 0;
    case J_GetArrayLength: {
        jobj *o = from_h(a[1]);
        return o && (o->kind == TL_K_PRIM_ARRAY || o->kind == TL_K_OBJ_ARRAY) ? o->arr.len : 0;
    }
    case 163: { /* NewString (UTF-16) */
        uint16_t *u = (uint16_t *)host(a[1]); int n = (int)a[2];
        char buf[4096]; int o = 0;
        for (int i = 0; u && i < n && o < 4000; i++) {
            uint32_t c = u[i];
            if (c >= 0xD800 && c < 0xDC00 && i + 1 < n) { c = 0x10000 + ((c - 0xD800) << 10) + (u[++i] - 0xDC00); }
            if (c < 0x80) buf[o++] = (char)c;
            else if (c < 0x800) { buf[o++] = (char)(0xC0 | (c >> 6)); buf[o++] = (char)(0x80 | (c & 63)); }
            else if (c < 0x10000) { buf[o++] = (char)(0xE0 | (c >> 12)); buf[o++] = (char)(0x80 | ((c >> 6) & 63)); buf[o++] = (char)(0x80 | (c & 63)); }
            else { buf[o++] = (char)(0xF0 | (c >> 18)); buf[o++] = (char)(0x80 | ((c >> 12) & 63)); buf[o++] = (char)(0x80 | ((c >> 6) & 63)); buf[o++] = (char)(0x80 | (c & 63)); }
        }
        buf[o] = 0;
        return to_h(tl_jni_new_string(buf));
    }
    case 164: { jobj *s = from_h(a[1]); const char *u = tl_jni_string(s); return u ? (uint32_t)strlen(u) : 0; }
    case 165: { /* GetStringChars */
        jobj *s = from_h(a[1]); const char *u = tl_jni_string(s);
        if (!u) return 0;
        uint32_t p = halloc((uint32_t)strlen(u) * 2 + 2);
        uint16_t *o = (uint16_t *)host(p);
        if (o) { for (size_t i = 0; u[i]; i++) o[i] = (uint8_t)u[i]; o[strlen(u)] = 0; }
        return p;
    }
    case 166: return 0;
    case 168: { jobj *s = from_h(a[1]); const char *u = tl_jni_string(s); return u ? (uint32_t)strlen(u) : 0; }
    case 172: { /* NewObjectArray */
        jobj *c = from_h(a[2]);
        jobj *o = tl_jni_new_obj_array(c && c->kind == TL_K_CLASS ? c->klass.jc : NULL, a[1]);
        if (o && a[3]) { jobj *init = from_h(a[3]); for (uint32_t i = 0; i < o->oarr.len; i++) o->oarr.v[i] = init; }
        return to_h(o);
    }
    case 173: { jobj *o = from_h(a[1]); return (o && o->kind == TL_K_OBJ_ARRAY && a[2] < o->oarr.len) ? to_h(o->oarr.v[a[2]]) : 0; }
    case 174: { jobj *o = from_h(a[1]); if (o && o->kind == TL_K_OBJ_ARRAY && a[2] < o->oarr.len) o->oarr.v[a[2]] = from_h(a[3]); return 0; }
    case 175: case 176: case 177: case 178: case 179: case 180: case 181: case 182: {
        static const char et[8] = { 'Z', 'B', 'C', 'S', 'I', 'J', 'F', 'D' };
        return to_h(tl_jni_new_prim_array(et[id - 175], a[1]));
    }
    case 183: case 184: case 185: case 186: case 187: case 188: case 189: case 190:
    case 222: { /* Get*ArrayElements / critical: hand the guest a copy */
        jobj *o = from_h(a[1]);
        if (!o || o->kind != TL_K_PRIM_ARRAY) return 0;
        uint32_t p = halloc(o->arr.len * o->arr.esz + 16);
        if (p) memcpy(host(p), o->arr.data, o->arr.len * o->arr.esz);
        if (a[2]) store8(a[2], 1);
        return p;
    }
    case 191: case 192: case 193: case 194: case 195: case 196: case 197: case 198:
    case 223: { /* Release: copy back unless mode is JNI_ABORT (2) */
        jobj *o = from_h(a[1]);
        if (o && o->kind == TL_K_PRIM_ARRAY && a[3] != 2) {
            uint8_t *p = host(a[2]);
            if (p) memcpy(o->arr.data, p, o->arr.len * o->arr.esz);
        }
        return 0;
    }
    case 199: case 200: case 201: case 202: case 203: case 204: case 205: case 206:
    case 207: case 208: case 209: case 210: case 211: case 212: case 213: case 214: {
        jobj *o = from_h(a[1]);
        if (!o || o->kind != TL_K_PRIM_ARRAY) return 0;
        int set = id >= 207;
        int32_t start = (int32_t)a[2], len = (int32_t)a[3];
        if (start < 0 || len < 0 || (uint32_t)(start + len) > o->arr.len) return 0;
        uint8_t *p = host(a[4]);
        if (!p) return 0;
        if (set) memcpy((uint8_t *)o->arr.data + (size_t)start * o->arr.esz, p, (size_t)len * o->arr.esz);
        else memcpy(p, (uint8_t *)o->arr.data + (size_t)start * o->arr.esz, (size_t)len * o->arr.esz);
        return 0;
    }
    case J_GetJavaVM: {
        uint32_t *out = (uint32_t *)host(a[1]);
        if (out) *out = JNI_VM;
        return 0;
    }
    case J_RegisterNatives: {
        jobj *c = from_h(a[1]);
        uint32_t tbl = a[2]; int n = (int)a[3];
        if (!c || c->kind != TL_K_CLASS) return -1;
        for (int i = 0; i < n; i++) {
            uint32_t *e = (uint32_t *)host(tbl + (uint32_t)i * 12);
            if (!e) continue;
            const char *nm_ = (const char *)host(e[0]);
            const char *sg = (const char *)host(e[1]);
            tl_jni_register_one(c, nm_, sg, tl_a32_sym_tag(e[2]));
        }
        return 0;
    }
    default:
        tl_log_line("a32: JNI #%d not translated yet", id);
        return 0;
    }
}

/* ------------------------------------------------------------------ ELF32 */

typedef struct {
    uint8_t e[16]; uint16_t type, mach; uint32_t ver, entry, phoff, shoff, flags;
    uint16_t ehsize, phentsize, phnum, shentsize, shnum, shstrndx;
} ehdr32;
typedef struct { uint32_t type, off, vaddr, paddr, filesz, memsz, flags, align; } phdr32;
typedef struct { uint32_t tag, val; } dyn32;
typedef struct { uint32_t name, value, size; uint8_t info, other; uint16_t shndx; } sym32;
typedef struct { uint32_t off, info; } rel32;

static struct a32_mapped {
    tl_lib *L;
    uint32_t strtab, symtab, syment, slide, init, init_array, init_arraysz, nsyms;
    uint32_t phoff, phnum;
    char needed[16][64]; int nneeded;   /* DT_NEEDED, loaded before init (1.0.33) */
    int init_state;                     /* 0 new, 1 loading deps, 2 done */
} M[64];

/* Relocations bound to an import stub because the defining library had not
 * mapped yet (load order is the app's, not the dependency graph's). When a
 * later library exports the symbol, the slot is rebound to the real code. */
static struct { uint32_t loc; uint32_t olds; int type; char name[64]; } Grebind[8192];
static int Gnrebind;
static void rebind_record(uint32_t loc, uint32_t olds, int type, const char *nm)
{
    if (Gnrebind >= 8192) return;
    Grebind[Gnrebind].loc = loc;
    Grebind[Gnrebind].olds = olds;
    Grebind[Gnrebind].type = type;
    snprintf(Grebind[Gnrebind].name, sizeof(Grebind[0].name), "%s", nm);
    Gnrebind++;
}
static uint32_t lookup_export(const char *nm)
{
    if (!nm || !nm[0]) return 0;
    for (int i = 0; i < nM; i++) {
        uint32_t strtab = M[i].strtab, symtab = M[i].symtab, ent = M[i].syment, slide = M[i].slide;
        uint32_t n = M[i].nsyms ? M[i].nsyms : 65536u;
        for (uint32_t s = 1; s < n; s++) {
            uint8_t *p = host(symtab + s * ent);
            if (!p) break;
            sym32 sy; memcpy(&sy, p, sizeof(sy));
            const char *n2 = sy.name ? (const char *)host(strtab + sy.name) : NULL;
            if (n2 && !strcmp(n2, nm) && sy.shndx) return sy.value + slide;
        }
    }
    return 0;
}

static struct a32_mapped *meta(tl_lib *L)
{
    for (int i = 0; i < nM; i++) if (M[i].L == L) return &M[i];
    return NULL;
}

/* dl_iterate_phdr (1.0.33): enumerate the mapped a32 libraries so
   unwinders find their exidx. dl_phdr_info (32-bit) is eight
   words: dlpi_addr, dlpi_name, dlpi_phdr, dlpi_phnum, dlpi_adds,
   dlpi_subs, dlpi_tls_modid, dlpi_tls_data. */
static uint32_t w_dl_iterate_phdr(uint32_t cb, uint32_t data, uint32_t a, uint32_t b)
{
    (void)a; (void)b;
    uint32_t info = halloc(32);
    for (int i = 0; i < nM; i++) {
        uint32_t *w = (uint32_t *)host(info);
        if (!w) return 0;
        w[0] = M[i].slide;
        w[1] = gstrdup(tl_ld_lib_soname(M[i].L));
        w[2] = M[i].slide + M[i].phoff;
        w[3] = M[i].phnum;
        w[4] = 0; w[5] = 0; w[6] = 0; w[7] = 0;
        int32_t r = tl_a32_call(cb, info, 32, data, 0);
        if (r) return (uint32_t)r;
    }
    return 0;
}

static uint32_t rd32(const uint8_t *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static uint16_t rd16(const uint8_t *p) { uint16_t v; memcpy(&v, p, 2); return v; }

static uint32_t gwrite(uint32_t va, const void *src, uint32_t n)
{
    uint8_t *d = host(va); if (!d) return 0; memcpy(d, src, n); return n;
}

bool tl_a32_map(tl_lib *L, const char *name, uint8_t *file, size_t flen)
{
    if (!tl_a32_is_elf(file, flen)) return false;
    if (!Gmem) {
        /* 64 KiB zero tail past the guest cap (1.0.33): a guest
           string without its NUL terminator reads into zeros and
           stops, instead of running off the arena allocation. */
        Gmem = calloc(1, GSIZE + 65536);
        if (!Gmem) return false;
        Gcap = GSIZE; Gheap = GHEAP;
        seed_imports();
        /* JNIEnv / JavaVM: pointer to vtable of import-like JNI slots */
        uint32_t env_ptr = JNI_ENV, vt = JNI_ENV + 16;
        uint32_t vm_ptr = JNI_VM, vvt = JNI_VM + 16;
        gwrite(env_ptr, &vt, 4);
        gwrite(vm_ptr, &vvt, 4);
        for (int i = 0; i < 256; i++) {
            uint32_t slot = IMP_BASE + (uint32_t)(JNI_SLOT_BASE + i) * IMP_SLOT;
            uint32_t *e = (uint32_t *)host(vt + (uint32_t)i * 4);
            if (e) *e = slot;
        }
        /* JavaVM: DestroyJavaVM 3, AttachCurrentThread 4, DetachCurrentThread 5, GetEnv 6 */
        {
            static const int vm_slot[4] = { JNI_SLOT_BASE - 4, JNI_SLOT_BASE - 2, JNI_SLOT_BASE - 3, JNI_SLOT_BASE - 1 };
            for (int i = 3; i <= 6; i++) {
                uint32_t *ve = (uint32_t *)host(vvt + 4 * i);
                if (ve) *ve = IMP_BASE + (uint32_t)vm_slot[i - 3] * IMP_SLOT;
            }
        }
    }
    ehdr32 eh; memcpy(&eh, file, sizeof(eh));
    if (eh.phoff + (uint32_t)eh.phnum * eh.phentsize > flen) return false;

    uint32_t lo = ~0u, hi = 0;
    for (int i = 0; i < eh.phnum; i++) {
        phdr32 p; memcpy(&p, file + eh.phoff + (size_t)i * eh.phentsize, sizeof(p));
        if (p.type != 1 || !p.memsz) continue;
        if (p.vaddr < lo) lo = p.vaddr;
        if (p.vaddr + p.memsz > hi) hi = p.vaddr + p.memsz;
    }
    if (lo == ~0u) return false;
    uint32_t need = (hi - (lo & ~0xFFFu)) + 0x1000;
    uint32_t base = halloc(need);
    if (!base) { tl_log_line("a32: no guest space for %s", name); return false; }
    uint32_t slide = base - (lo & ~0xFFFu);

    uint32_t dyn_v = 0, dyn_sz = 0;
    for (int i = 0; i < eh.phnum; i++) {
        phdr32 p; memcpy(&p, file + eh.phoff + (size_t)i * eh.phentsize, sizeof(p));
        if (p.type == 1 && p.filesz) {
            uint32_t va = p.vaddr + slide;
            if (p.off + p.filesz <= flen) gwrite(va, file + p.off, p.filesz);
        } else if (p.type == 2) { dyn_v = p.vaddr + slide; dyn_sz = p.filesz; }
    }

    uint32_t strtab = 0, symtab = 0, syment = 16, rel = 0, relsz = 0, pltrel = 0, jmprel = 0, pltrelsz = 0;
    uint32_t init = 0, init_array = 0, init_arraysz = 0, soname = 0, nsyms = 0;
    uint32_t needed[32]; int nneeded = 0;
    if (dyn_v && dyn_sz) {
        for (uint32_t o = 0; o + 8 <= dyn_sz; o += 8) {
            dyn32 d; memcpy(&d, host(dyn_v + o), 8);
            if (d.tag == 0) break;
            else if (d.tag == 5) strtab = d.val + slide;
            else if (d.tag == 6) symtab = d.val + slide;
            else if (d.tag == 11) syment = d.val;
            else if (d.tag == 17) rel = d.val + slide;
            else if (d.tag == 18) relsz = d.val;
            else if (d.tag == 20) pltrel = d.val;
            else if (d.tag == 23) jmprel = d.val + slide;
            else if (d.tag == 2) pltrelsz = d.val;
            else if (d.tag == 12) init = d.val + slide;
            else if (d.tag == 25) init_array = d.val + slide;
            else if (d.tag == 27) init_arraysz = d.val;
            else if (d.tag == 14) soname = d.val;
            else if (d.tag == 4) {
                uint32_t *h = (uint32_t *)host(d.val + slide);
                if (h) nsyms = h[1];
            }
            else if (d.tag == 1 && nneeded < 32) needed[nneeded++] = d.val;
        }
    }

    /* relocations */
    uint32_t rels[2] = { rel, jmprel }; uint32_t rsz[2] = { relsz, pltrelsz };
    for (int t = 0; t < 2; t++) {
        for (uint32_t o = 0; o + 8 <= rsz[t]; o += 8) {
            rel32 r; memcpy(&r, host(rels[t] + o), 8);
            uint32_t *loc = (uint32_t *)host(r.off + slide);
            if (!loc) continue;
            int type = (int)(r.info & 0xff), symi = (int)(r.info >> 8);
            uint32_t S = 0;
            const char *nm = NULL;
            if (symi && symtab && strtab) {
                sym32 s; memcpy(&s, host(symtab + (uint32_t)symi * syment), sizeof(s));
                nm = (const char *)host(strtab + s.name);
                if (s.shndx) S = s.value + slide;
                else if (nm && nm[0]) {
                    uint32_t ex = lookup_export(nm);
                    if (ex) S = ex;
                    else {
                        void *im = resolve_imp(nm);
                        S = (uint32_t)(uintptr_t)im;
                        if (S && !a32_object_va(nm)) rebind_record(r.off + slide, S, type, nm);
                    }
                }
            }
            switch (type) {
            case 2:  *loc += S; break;                  /* ABS32 */
            case 3:  *loc += S - (r.off + slide); break; /* REL32 */
            case 21: *loc = S; break;                   /* GLOB_DAT */
            case 22: *loc = S; break;                   /* JUMP_SLOT */
            case 23: *loc += slide; break;              /* RELATIVE */
            default: break;
            }
            (void)pltrel;
        }
    }

    if (nM >= 64) return false;
    M[nM] = (struct a32_mapped){
        .L = L, .strtab = strtab, .symtab = symtab, .syment = syment ? syment : 16,
        .slide = slide, .init = init, .init_array = init_array, .init_arraysz = init_arraysz, .nsyms = nsyms,
        .phoff = eh.phoff, .phnum = eh.phnum,
    };
    for (int i = 0; i < nneeded && M[nM].nneeded < 16; i++) {
        const char *nm = strtab ? (const char *)host(strtab + needed[i]) : NULL;
        if (nm && nm[0]) snprintf(M[nM].needed[M[nM].nneeded++], 64, "%s", nm);
    }
    nM++;
    Gused = true;
    for (int i = 0; i < Gnrebind; i++) {
        uint32_t ex = lookup_export(Grebind[i].name);
        if (!ex) continue;
        uint32_t *loc = (uint32_t *)host(Grebind[i].loc);
        if (!loc) continue;
        if (Grebind[i].type == 21 || Grebind[i].type == 22) *loc = ex;
        else *loc += ex - Grebind[i].olds;
        Grebind[i].name[0] = 0;
        Grebind[i].olds = ex;
    }
    tl_log_line("a32: mapped %s at guest %#x (%u KiB), %d imports", name, base, need / 1024, Gnimp);
    (void)soname;
    return true;
}

void *tl_a32_sym(tl_lib *L, const char *name)
{
    struct a32_mapped *m = meta(L);
    if (!m || !name) return NULL;
    uint32_t strtab = m->strtab, symtab = m->symtab;
    uint32_t ent = m->syment;
    uint32_t slide = m->slide;
    if (!symtab || !strtab) return NULL;
    uint32_t n = m->nsyms ? m->nsyms : 65536u;
    for (uint32_t i = 1; i < n; i++) {
        uint8_t *p = host(symtab + i * ent);
        if (!p) break;
        sym32 s; memcpy(&s, p, sizeof(s));
        const char *nm = s.name ? (const char *)host(strtab + s.name) : NULL;
        if (nm && !strcmp(nm, name) && s.shndx)
            return tl_a32_sym_tag(s.value + slide);
    }
    return NULL;
}

/* ------------------------------------------------------------------ CPU */

static bool cond_ok(uint32_t cond)
{
    uint32_t n = (CPU.cpsr >> 31) & 1, z = (CPU.cpsr >> 30) & 1, c = (CPU.cpsr >> 29) & 1, v = (CPU.cpsr >> 28) & 1;
    switch (cond) {
    case 0: return z; case 1: return !z; case 2: return c; case 3: return !c;
    case 4: return n; case 5: return !n; case 6: return v; case 7: return !v;
    case 8: return c && !z; case 9: return !c || z;
    case 10: return n == v; case 11: return n != v;
    case 12: return !z && n == v; case 13: return z || n != v;
    case 14: return true; default: return false;
    }
}

static uint32_t ror32(uint32_t x, unsigned n) { n &= 31; return n ? (x >> n) | (x << (32 - n)) : x; }

static uint32_t shift_reg(uint32_t val, int type, unsigned amt, int *carry)
{
    switch (type & 3) {
    case 0: /* LSL */
        if (amt == 0) return val;
        if (amt < 32) { if (carry) *carry = (val >> (32 - amt)) & 1; return val << amt; }
        if (carry) *carry = amt == 32 ? (val & 1) : 0; return 0;
    case 1: /* LSR */
        if (amt == 0) amt = 32;
        if (amt < 32) { if (carry) *carry = (val >> (amt - 1)) & 1; return val >> amt; }
        if (carry) *carry = amt == 32 ? (int)(val >> 31) : 0; return 0;
    case 2: /* ASR */
        if (amt == 0) amt = 32;
        if (amt >= 32) { if (carry) *carry = (int)(val >> 31); return (int32_t)val < 0 ? 0xFFFFFFFFu : 0; }
        if (carry) *carry = (val >> (amt - 1)) & 1; return (uint32_t)((int32_t)val >> amt);
    default:
        if (amt == 0) { if (carry) *carry = val & 1; return ((CPU.cpsr >> 29) & 1) << 31 | (val >> 1); }
        if (carry) *carry = (val >> (amt - 1)) & 1; return ror32(val, amt);
    }
}

static void set_nz(uint32_t x)
{
    CPU.cpsr = (CPU.cpsr & 0x3FFFFFFFu) | (x & 0x80000000u) | (x == 0 ? 0x40000000u : 0);
}
static void set_nzcv_add(uint32_t a, uint32_t b, uint32_t r)
{
    uint32_t c = ((uint64_t)a + b) >> 32, v = (~(a ^ b) & (a ^ r)) >> 31;
    CPU.cpsr = (CPU.cpsr & 0x0FFFFFFFu) | (r & 0x80000000u) | (r == 0 ? 0x40000000u : 0) | (c << 29) | (v << 28);
}
static void set_nzcv_sub(uint32_t a, uint32_t b, uint32_t r)
{
    uint32_t c = a >= b, v = ((a ^ b) & (a ^ r)) >> 31;
    CPU.cpsr = (CPU.cpsr & 0x0FFFFFFFu) | (r & 0x80000000u) | (r == 0 ? 0x40000000u : 0) | (c << 29) | (v << 28);
}

static inline __attribute__((always_inline)) uint32_t load32(uint32_t a) { uint8_t *p = host(a); if (!p) return 0; uint32_t v; memcpy(&v, p, 4); return v; }
static uint32_t stack_word(int i) { return load32(CPU.r[R_SP] + (uint32_t)i * 4); }
static inline __attribute__((always_inline)) uint32_t load16(uint32_t a) { uint8_t *p = host(a); if (!p) return 0; uint16_t v; memcpy(&v, p, 2); return v; }
static inline __attribute__((always_inline)) uint32_t load8(uint32_t a) { uint8_t *p = host(a); return p ? *p : 0; }
/* Exclusive monitor for LDREX/STREX (1.0.32): one monitored address;
   any store overlapping it clears the monitor, so a STREX after an
   intervening write fails as hardware would. */
static uint32_t Gmon_addr, Gmon_size;
static void mon_clear(uint32_t a, uint32_t n) { if (Gmon_size && a < Gmon_addr + Gmon_size && Gmon_addr < a + n) Gmon_size = 0; }
static inline __attribute__((always_inline)) void store32(uint32_t a, uint32_t v) { uint8_t *p = host(a); if (p) memcpy(p, &v, 4); mon_clear(a, 4); }
static inline __attribute__((always_inline)) void store16(uint32_t a, uint32_t v) { uint8_t *p = host(a); uint16_t x = (uint16_t)v; if (p) memcpy(p, &x, 2); mon_clear(a, 2); }
static inline __attribute__((always_inline)) void store8(uint32_t a, uint32_t v) { uint8_t *p = host(a); if (p) *p = (uint8_t)v; mon_clear(a, 1); }

static uint32_t pc_val(void)
{
    /* After the decoder has already advanced PC to the next instruction. */
    return CPU.r[R_PC] + ((CPU.cpsr & 0x20) ? 2 : 4);
}

/* Return through LR the way BX LR does: LR's bit 0 selects the
 * instruction set and is not part of the address. Assigning LR to PC
 * raw left PC odd after every Thumb BL into an import stub, so the
 * next fetch read a misaligned halfword and the caller never resumed
 * (1.0.32: Cows Vs Aliens constructors burned their whole budget in
 * loadLibrary). */
static void return_to_lr(void)
{
    CPU.cpsr = (CPU.cpsr & ~0x20u) | ((CPU.r[R_LR] & 1u) << 5);
    CPU.r[R_PC] = CPU.r[R_LR] & ~1u;
}

static void do_import(int idx)
{
    if (idx >= JNI_SLOT_BASE - 4 && idx < JNI_SLOT_BASE) {
        /* JavaVM slots: 4092 DestroyJavaVM, 4093 Detach, 4094 Attach, 4095 GetEnv */
        if (idx == JNI_SLOT_BASE - 1 || idx == JNI_SLOT_BASE - 2) {
            uint32_t *out = (uint32_t *)host(CPU.r[1]);
            if (out) *out = JNI_ENV;
        }
        CPU.r[0] = 0;
        return_to_lr();
        return;
    }
    if (idx >= JNI_SLOT_BASE) {
        /* JNI: r0 = env, r1.. args. id = idx - JNI_SLOT_BASE */
        uint32_t args[8] = { CPU.r[0], CPU.r[1], CPU.r[2], CPU.r[3], load32(CPU.r[R_SP]), load32(CPU.r[R_SP]+4), load32(CPU.r[R_SP]+8), load32(CPU.r[R_SP]+12) };
        CPU.r[0] = jcall(idx - JNI_SLOT_BASE, args);
        return_to_lr();
        return;
    }
    if (idx < 0 || idx >= Gnimp) { return_to_lr(); return; }
    const char *nm = Gimp_name[idx];
    uint32_t r0 = CPU.r[0], r1 = CPU.r[1], r2 = CPU.r[2], r3 = CPU.r[3];
    typedef uint32_t (*f3)(uint32_t, uint32_t, uint32_t);
    typedef uint32_t (*f1)(uint32_t);
    typedef uint32_t (*imp4)(uint32_t, uint32_t, uint32_t, uint32_t);
    typedef void (*f0)(void);
    if (!strncmp(nm, "egl", 3)) CPU.r[0] = wrap_egl(nm, r0, r1, r2, r3);
    else if (Gimp_fn[idx] == (void *)(uintptr_t)wrap_gl) CPU.r[0] = wrap_gl(nm);
    else if (!strcmp(nm, "memcpy") || !strcmp(nm, "memmove") || !strcmp(nm, "memset")
             || !strncmp(nm, "__aeabi_memcpy", 14) || !strncmp(nm, "__aeabi_memmove", 15))
        CPU.r[0] = ((f3)Gimp_fn[idx])(r0, r1, r2);
    else if (!strcmp(nm, "strlen")) CPU.r[0] = ((f1)Gimp_fn[idx])(r0);
    else if (!strcmp(nm, "strcmp") || !strcmp(nm, "memcmp"))
        CPU.r[0] = (uint32_t)((int (*)(uint32_t, uint32_t, uint32_t))Gimp_fn[idx])(r0, r1, r2);
    else if (!strcmp(nm, "malloc")) CPU.r[0] = ((f1)Gimp_fn[idx])(r0);
    else if (!strcmp(nm, "free")) ((f1)Gimp_fn[idx])(r0);
    else if (!strcmp(nm, "calloc")) CPU.r[0] = ((f3)Gimp_fn[idx])(r0, r1, 0);
    else if (!strcmp(nm, "abort") || !strcmp(nm, "__stack_chk_fail")) ((f0)Gimp_fn[idx])();
    else if (!strncmp(nm, "__android_log", 13)) CPU.r[0] = (uint32_t)wrap_log((int)r0, r1, r2);
    else {
        void *h = Gimp_fn[idx];
        if (h && h != wrap_abort) CPU.r[0] = ((imp4)h)(r0, r1, r2, r3);
        else tl_log_line("a32: import %s unhooked", nm);
    }
    if (Gjump) {
        Gjump = 0;
        memcpy(CPU.r, Gjump_regs, sizeof(CPU.r));
        CPU.cpsr = Gjump_cpsr;
        CPU.r[R_PC] = Gjump_regs[R_PC];
        return;
    }
    return_to_lr();
}

static int exec_arm(uint32_t insn);
static int exec_thumb(void);

/* 32-bit Thumb first half: 11101…, 11110…, or 1111100x / 1111101x (F800–FBFF).
 * 0xFCxx–0xFFxx is the second half of BL, not a new 32-bit insn. */
static int thumb_is_32(uint16_t h)
{
    if ((h & 0xF800) == 0xE800 || (h & 0xF800) == 0xF000) return 1;
    if ((h & 0xFC00) == 0xF800) return 1;
    return 0;
}
static int thumb_width(uint32_t pc)
{
    return thumb_is_32((uint16_t)load16(pc)) ? 4 : 2;
}

static int it_advance_and_skip(uint32_t pc)
{
    if (!ITn) return 0;
    int skip = !cond_ok(ITcond);
    ITn--;
    if (ITn) {
        ITcond = (uint8_t)((ITcond & 0xE) | ((ITmask >> 4) & 1));
        ITmask = (uint8_t)(ITmask << 1);
    }
    if (!skip) return 0;
    CPU.r[R_PC] = pc + (uint32_t)thumb_width(pc);
    return 1;
}

static int exec_one(void)
{
    uint32_t pc = CPU.r[R_PC];
    if (pc == SENTINEL || pc == 0) return 0;
    /* Misaligned-PC detector (1.0.32): a derailed control flow shows
       up here first; log once with the state that produced it. */
    if ((pc & 1u) || (!(CPU.cpsr & 0x20) && (pc & 3u))) {
        static bool said;
        if (!said) { said = true; tl_log_line("a32: misaligned pc=%#x cpsr=%#x lr=%#x", pc, CPU.cpsr, CPU.r[R_LR]); }
        pc &= ~1u; CPU.r[R_PC] = pc;
    }
    if (pc >= IMP_BASE && pc < JNI_ENV) {
        int idx = (int)((pc - IMP_BASE) / IMP_SLOT);
        do_import(idx);
        return 1;
    }
    if (CPU.cpsr & 0x20) {
        if (it_advance_and_skip(pc)) { Gunk = 0; return 1; }
        int before = Gunk;
        int r = exec_thumb();
        if (r && Gunk == before) Gunk = 0;
        return r;
    }
    uint32_t insn = load32(pc);
    CPU.r[R_PC] = pc + 4;
    int before = Gunk;
    int r = exec_arm(insn);
    if (r && Gunk == before) Gunk = 0;
    return r;
}

static int exec_arm(uint32_t insn)
{
    unsigned cond = insn >> 28;
    if (cond != 0xE && cond != 0xF && !cond_ok(cond)) return 1;
    /* branch */
    if ((insn & 0x0E000000u) == 0x0A000000u && cond != 0xF) {
        int32_t off = ((int32_t)(insn << 8) >> 6);
        if (insn & (1u << 24)) CPU.r[R_LR] = CPU.r[R_PC];
        CPU.r[R_PC] = (pc_val() + (uint32_t)off) & ~1u;
        return 1;
    }
    /* bx / blx reg */
    if ((insn & 0x0FFFFFF0u) == 0x012FFF10u) {
        uint32_t t = CPU.r[insn & 15];
        if ((insn & 0xF0) == 0x30) CPU.r[R_LR] = CPU.r[R_PC]; /* blx */
        CPU.cpsr = (CPU.cpsr & ~0x20u) | ((t & 1) << 5);
        CPU.r[R_PC] = t & ~1u;
        return 1;
    }
    /* blx imm */
    if ((insn & 0xFE000000u) == 0xFA000000u) {
        int32_t off = ((int32_t)(insn << 8) >> 6) | ((insn >> 23) & 2);
        CPU.r[R_LR] = CPU.r[R_PC];
        CPU.cpsr |= 0x20;
        CPU.r[R_PC] = (pc_val() + (uint32_t)off) & ~1u;
        return 1;
    }
    /* svc: Linux syscalls are not implemented; counting them as success reset the
     * stuck-insn abort and left constructors spinning for minutes. */
    if ((insn & 0x0F000000u) == 0x0F000000u) {
        if (++Gunk < 8) tl_log_line("a32: svc #%u", insn & 0xFFFFFFu);
        if (Gunk > 32) { CPU.r[R_PC] = SENTINEL; return 0; }
        return 1;
    }
    /* ldr/str */
    if ((insn & 0x0C000000u) == 0x04000000u) {
        int rn = (insn >> 16) & 15, rd = (insn >> 12) & 15;
        int p = (insn >> 24) & 1, u = (insn >> 23) & 1, b = (insn >> 22) & 1, w = (insn >> 21) & 1, l = (insn >> 20) & 1;
        uint32_t off, base = (rn == 15) ? pc_val() : CPU.r[rn];
        if (insn & (1u << 25)) {
            unsigned sh = (insn >> 5) & 3, amt = (insn >> 7) & 31;
            off = shift_reg(CPU.r[insn & 15], (int)sh, amt, NULL);
        } else off = insn & 0xFFF;
        uint32_t addr = p ? (u ? base + off : base - off) : base;
        if (l) {
            uint32_t v = b ? load8(addr) : load32(addr);
            if (rd == 15) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((v & 1) << 5); CPU.r[R_PC] = v & ~1u; }
            else CPU.r[rd] = v;
        } else {
            uint32_t v = (rd == 15) ? pc_val() : CPU.r[rd];
            if (b) store8(addr, v); else store32(addr, v);
        }
        if (!p) addr = u ? base + off : base - off;
        if ((!p || w) && rn != 15) CPU.r[rn] = addr;
        return 1;
    }
    /* LDREX/STREX family and SWP (1.0.32): these share the 0x90 low
       nibble with the extra load/store space but have op==0 there,
       so they fell through and were misdecoded as data processing.
       The interpreter is Glk-serialized; the monitor above gives
       STREX its fail-on-intervening-write behaviour. */
    if ((insn & 0x0FF00FFFu) == 0x01900F9Fu || (insn & 0x0FF00FFFu) == 0x01D00F9Fu ||
        (insn & 0x0FF00FFFu) == 0x01F00F9Fu || (insn & 0x0FF000FFu) == 0x01B0009Fu) {
        int rn = (insn >> 16) & 15, rt = (insn >> 12) & 15;
        uint32_t addr = CPU.r[rn];
        unsigned kind = (insn >> 20) & 0xFFu;
        if (kind == 0x19) { CPU.r[rt] = load32(addr); Gmon_addr = addr; Gmon_size = 4; }
        else if (kind == 0x1D) { CPU.r[rt] = load8(addr); Gmon_addr = addr; Gmon_size = 1; }
        else if (kind == 0x1F) { CPU.r[rt] = load16(addr); Gmon_addr = addr; Gmon_size = 2; }
        else { CPU.r[rt] = load32(addr); if (rt < 15) CPU.r[rt + 1] = load32(addr + 4); Gmon_addr = addr; Gmon_size = 8; }
        return 1;
    }
    if ((insn & 0x0FF000F0u) == 0x01800090u || (insn & 0x0FF000F0u) == 0x01C00090u ||
        (insn & 0x0FF000F0u) == 0x01E00090u || (insn & 0x0FF000F0u) == 0x01A00090u) {
        int rn = (insn >> 16) & 15, rd = (insn >> 12) & 15, rt = (insn >> 8) & 15, rm = insn & 15;
        uint32_t addr = CPU.r[rn];
        unsigned kind = (insn >> 20) & 0xFFu;
        uint32_t size = kind == 0x1C ? 1 : kind == 0x1E ? 2 : kind == 0x1A ? 8 : 4;
        if (Gmon_size == size && Gmon_addr == addr) {
            Gmon_size = 0;
            if (size == 1) store8(addr, CPU.r[rm]);
            else if (size == 2) store16(addr, CPU.r[rm]);
            else if (size == 8) { store32(addr, CPU.r[rm]); if (rm < 15) store32(addr + 4, CPU.r[rm + 1]); }
            else store32(addr, CPU.r[rm]);
            CPU.r[rd] = 0;
        } else CPU.r[rd] = 1;
        (void)rt;
        return 1;
    }
    if ((insn & 0x0FF00FF0u) == 0x01000090u || (insn & 0x0FF00FF0u) == 0x01400090u) {
        int rn = (insn >> 16) & 15, rd = (insn >> 12) & 15, rm = insn & 15;
        uint32_t addr = CPU.r[rn];
        if ((insn & 0x0FF00FF0u) == 0x01400090u) { uint32_t old = load8(addr); store8(addr, CPU.r[rm]); CPU.r[rd] = old; }
        else { uint32_t old = load32(addr); store32(addr, CPU.r[rm]); CPU.r[rd] = old; }
        return 1;
    }
    /* extra ld/st half */
    if ((insn & 0x0E000090u) == 0x00000090u && ((insn >> 5) & 3)) {
        int rn = (insn >> 16) & 15, rd = (insn >> 12) & 15;
        int p = (insn >> 24) & 1, u = (insn >> 23) & 1, w = (insn >> 21) & 1, l = (insn >> 20) & 1;
        int op = (insn >> 5) & 3;
        uint32_t off = (insn & (1u << 22)) ? ((insn >> 4) & 0xF0) | (insn & 0xF) : CPU.r[insn & 15];
        uint32_t base = (rn == 15) ? pc_val() : CPU.r[rn];
        uint32_t addr = p ? (u ? base + off : base - off) : base;
        if (l) {
            if (op == 1) CPU.r[rd] = load16(addr);
            else if (op == 2) CPU.r[rd] = (int32_t)(int8_t)load8(addr);
            else CPU.r[rd] = (int32_t)(int16_t)load16(addr);
        } else if (op == 1) store16(addr, CPU.r[rd]);
        else if (op == 2) { /* LDRD */
            if (rd < 15) { CPU.r[rd] = load32(addr); CPU.r[rd + 1] = load32(addr + 4); }
        } else { /* STRD */
            if (rd < 15) { store32(addr, CPU.r[rd]); store32(addr + 4, CPU.r[rd + 1]); }
        }
        if (!p) addr = u ? base + off : base - off;
        if ((!p || w) && rn != 15) CPU.r[rn] = addr;
        return 1;
    }
    /* ldm/stm */
    if ((insn & 0x0E000000u) == 0x08000000u) {
        int rn = (insn >> 16) & 15, p = (insn >> 24) & 1, u = (insn >> 23) & 1, w = (insn >> 21) & 1, l = (insn >> 20) & 1;
        uint32_t addr = CPU.r[rn], list = insn & 0xFFFF;
        int n = 0; for (int i = 0; i < 16; i++) if (list & (1u << i)) n++;
        uint32_t start = u ? (p ? addr + 4 : addr) : (p ? addr - (uint32_t)n * 4 : addr - (uint32_t)n * 4 + 4);
        if (!u && p) start = addr - (uint32_t)n * 4;
        if (!u && !p) start = addr - (uint32_t)n * 4 + 4;
        if (u && p) start = addr + 4;
        if (u && !p) start = addr;
        uint32_t a = start;
        for (int i = 0; i < 16; i++) if (list & (1u << i)) {
            if (l) {
                uint32_t v = load32(a);
                if (i == 15) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((v & 1) << 5); CPU.r[15] = v & ~1u; }
                else CPU.r[i] = v;
            } else store32(a, CPU.r[i]);
            a += 4;
        }
        if (w) CPU.r[rn] = u ? CPU.r[rn] + (uint32_t)n * 4 : CPU.r[rn] - (uint32_t)n * 4;
        return 1;
    }
    /* mul */
    if ((insn & 0x0FC000F0u) == 0x00000090u) {
        int rd = (insn >> 16) & 15, rn = (insn >> 12) & 15, rs = (insn >> 8) & 15, rm = insn & 15;
        uint32_t r = CPU.r[rm] * CPU.r[rs] + ((insn & (1u << 21)) ? CPU.r[rn] : 0);
        CPU.r[rd] = r; if (insn & (1u << 20)) set_nz(r); return 1;
    }
    /* clz */
    if ((insn & 0x0FFF0FF0u) == 0x016F0F10u) {
        int rd = (insn >> 12) & 15; uint32_t v = CPU.r[insn & 15];
        CPU.r[rd] = v ? (uint32_t)__builtin_clz(v) : 32;
        return 1;
    }
    /* movw / movt (must precede data processing: 0x03xxxxxx also matches it) */
    if ((insn & 0x0FF00000u) == 0x03000000u || (insn & 0x0FF00000u) == 0x03400000u) {
        int rd = (insn >> 12) & 15;
        uint32_t imm = (insn & 0xFFF) | ((insn >> 4) & 0xF000);
        if ((insn & 0x0FF00000u) == 0x03400000u) CPU.r[rd] = (CPU.r[rd] & 0xFFFF) | (imm << 16);
        else CPU.r[rd] = imm;
        return 1;
    }
    /* data processing */
    if ((insn & 0x0C000000u) == 0) {
        int opc = (insn >> 21) & 15, s = (insn >> 20) & 1, rn = (insn >> 16) & 15, rd = (insn >> 12) & 15;
        int carry = (CPU.cpsr >> 29) & 1;
        uint32_t op2, a = (rn == 15) ? pc_val() : CPU.r[rn];
        if (insn & (1u << 25)) {
            unsigned rot = ((insn >> 8) & 15) * 2;
            op2 = ror32(insn & 0xFF, rot);
            if (rot) carry = (int)(op2 >> 31);
        } else {
            unsigned sh = (insn >> 5) & 3, rm = insn & 15;
            uint32_t val = (rm == 15) ? pc_val() : CPU.r[rm];
            unsigned amt = (insn & (1u << 4)) ? (CPU.r[(insn >> 8) & 15] & 0xFF) : ((insn >> 7) & 31);
            op2 = shift_reg(val, (int)sh, amt, &carry);
        }
        uint32_t r = 0; int logic = 0;
        switch (opc) {
        case 0: r = a & op2; logic = 1; break;
        case 1: r = a ^ op2; logic = 1; break;
        case 2: r = a - op2; if (s) set_nzcv_sub(a, op2, r); break;
        case 3: r = op2 - a; if (s) set_nzcv_sub(op2, a, r); break;
        case 4: r = a + op2; if (s) set_nzcv_add(a, op2, r); break;
        case 5: r = a + op2 + ((CPU.cpsr >> 29) & 1); if (s) set_nzcv_add(a, op2, r); break;
        case 6: r = a - op2 - !((CPU.cpsr >> 29) & 1); if (s) set_nzcv_sub(a, op2, r); break;
        case 7: r = op2 - a - !((CPU.cpsr >> 29) & 1); break;
        case 8: r = a & op2; logic = 1; rd = 16; break; /* TST */
        case 9: r = a ^ op2; logic = 1; rd = 16; break;
        case 10: r = a - op2; if (s) set_nzcv_sub(a, op2, r); rd = 16; break;
        case 11: r = a + op2; if (s) set_nzcv_add(a, op2, r); rd = 16; break;
        case 12: r = a | op2; logic = 1; break;
        case 13: r = op2; logic = 1; break;
        case 14: r = a & ~op2; logic = 1; break;
        case 15: r = ~op2; logic = 1; break;
        }
        if (rd < 16) {
            if (rd == 15) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((r & 1) << 5); CPU.r[15] = r & ~1u; }
            else CPU.r[rd] = r;
        }
        if (s && logic) { set_nz(r); CPU.cpsr = (CPU.cpsr & ~(1u << 29)) | ((uint32_t)carry << 29); }
        return 1;
    }
    if (++Gunk < 8) tl_log_line("a32: arm %#x at %#x not translated", insn, CPU.r[R_PC] - 4);
    if (Gunk > 32) { CPU.r[R_PC] = SENTINEL; return 0; }
    return 1;
}

static int exec_thumb(void)
{
    uint32_t pc = CPU.r[R_PC];
    uint16_t h = (uint16_t)load16(pc);
    /* 32-bit thumb */
    if (thumb_is_32(h)) {
        uint16_t l = (uint16_t)load16(pc + 2);
        uint32_t w = ((uint32_t)h << 16) | l;
        CPU.r[R_PC] = pc + 4;
        /* bl / blx */
        if ((h & 0xF800) == 0xF000 && ((l & 0xC000) == 0xC000 || (l & 0xD000) == 0xC000)) {
            uint32_t s = (h >> 10) & 1, j1 = (l >> 13) & 1, j2 = (l >> 11) & 1;
            uint32_t i1 = !(j1 ^ s), i2 = !(j2 ^ s);
            int32_t off = (int32_t)((s << 24) | (i1 << 23) | (i2 << 22) | ((h & 0x3FF) << 12) | ((l & 0x7FF) << 1));
            off = (off << 7) >> 7;
            CPU.r[R_LR] = (pc + 4) | 1;
            if (!(l & (1u << 12))) { CPU.cpsr &= ~0x20u; CPU.r[R_PC] = (pc + 4 + (uint32_t)off) & ~3u; }
            else CPU.r[R_PC] = (pc + 4 + (uint32_t)off) & ~1u;
            return 1;
        }
        /* b.w conditional (T3) */
        if ((h & 0xF800) == 0xF000 && (l & 0xD000) == 0x8000) {
            uint32_t cond = (h >> 6) & 0xF;
            if (cond < 14 && cond_ok(cond)) {
                uint32_t S = (h >> 10) & 1, imm6 = h & 0x3F;
                uint32_t J1 = (l >> 13) & 1, J2 = (l >> 11) & 1, imm11 = l & 0x7FF;
                int32_t off = (int32_t)((S << 20) | (J2 << 19) | (J1 << 18) | (imm6 << 12) | (imm11 << 1));
                off = (off << 11) >> 11;
                CPU.r[R_PC] = (pc + 4 + (uint32_t)off) & ~1u;
            }
            return 1;
        }
        /* b.w */
        if ((h & 0xF800) == 0xF000 && (l & 0xD000) == 0x9000) {
            uint32_t s = (h >> 10) & 1, j1 = (l >> 13) & 1, j2 = (l >> 11) & 1;
            uint32_t i1 = !(j1 ^ s), i2 = !(j2 ^ s);
            int32_t off = (int32_t)((s << 24) | (i1 << 23) | (i2 << 22) | ((h & 0x3FF) << 12) | ((l & 0x7FF) << 1));
            off = (off << 7) >> 7;
            CPU.r[R_PC] = (pc + 4 + (uint32_t)off) & ~1u;
            return 1;
        }
        /* movw/movt */
        if ((h & 0xFBF0) == 0xF240 || (h & 0xFBF0) == 0xF2C0) {
            int rd = (l >> 8) & 0xF;
            uint32_t imm = ((h & 0xF) << 12) | ((h & 0x0400) << 1) | ((l >> 4) & 0xF00) | (l & 0xFF);
            if (h & 0x0080) CPU.r[rd] = (CPU.r[rd] & 0xFFFF) | (imm << 16);
            else CPU.r[rd] = imm;
            return 1;
        }
        /* ldr.w [pc, #imm] */
        if ((h & 0xFF7F) == 0xF85F) {
            int rt = (l >> 12) & 0xF; uint32_t imm = l & 0xFFF;
            uint32_t addr = (pc + 4) & ~3u;
            addr = (h & 0x80) ? addr + imm : addr - imm;
            CPU.r[rt] = load32(addr);
            return 1;
        }
        /* dmb / dsb / isb */
        if ((h & 0xFFF0) == 0xF3B0) return 1;
        /* tbb / tbh */
        if ((h & 0xFFF0) == 0xE8D0 && (l & 0xFFE0) == 0xF000) {
            uint32_t base = (h & 0xF) == 15 ? (pc + 4) : CPU.r[h & 0xF];
            uint32_t idx = CPU.r[l & 0xF];
            uint32_t off = (l & 0x10) ? load16(base + idx * 2) * 2 : load8(base + idx) * 2;
            CPU.r[R_PC] = (pc + 4 + off) & ~1u;
            return 1;
        }
        /* ldrd / strd  1110100 P U 1 W L Rn */
        if ((h & 0xFE40) == 0xE840) {
            int rn = h & 0xF, P = (h >> 8) & 1, U = (h >> 7) & 1, W = (h >> 5) & 1, Lbit = (h >> 4) & 1;
            int rt = (l >> 12) & 0xF, rt2 = (l >> 8) & 0xF;
            uint32_t imm = (uint32_t)(l & 0xFF) * 4, base = CPU.r[rn];
            uint32_t addr = P ? (U ? base + imm : base - imm) : base;
            if (Lbit) { CPU.r[rt] = load32(addr); CPU.r[rt2] = load32(addr + 4); }
            else { store32(addr, CPU.r[rt]); store32(addr + 4, CPU.r[rt2]); }
            if ((!P || W) && rn != 15) CPU.r[rn] = U ? base + imm : base - imm;
            return 1;
        }
        /* ldmia/stmia.w 1110100010WL, ldmdb/stmdb.w 1110100100WL (push.w / pop.w) */
        if ((h & 0xFF80) == 0xE880 || (h & 0xFF80) == 0xE900) {
            int rn = h & 0xF, W = (h >> 5) & 1, Lbit = (h >> 4) & 1, up = ((h & 0xFF80) == 0xE880);
            uint32_t list = l, n = 0;
            for (int i = 0; i < 16; i++) if (list & (1u << i)) n++;
            uint32_t a = up ? CPU.r[rn] : CPU.r[rn] - n * 4;
            for (int i = 0; i < 16; i++) if (list & (1u << i)) {
                if (Lbit) {
                    uint32_t v = load32(a);
                    if (i == 15) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((v & 1) << 5); CPU.r[15] = v & ~1u; }
                    else CPU.r[i] = v;
                } else store32(a, CPU.r[i]);
                a += 4;
            }
            if (W) CPU.r[rn] = up ? CPU.r[rn] + n * 4 : CPU.r[rn] - n * 4;
            return 1;
        }
        /* ldr/str.w [Rn, Rm, lsl #shift]  (bit7 of hw1 clear) */
        if ((h & 0xFE80) == 0xF800 && (l & 0x0FC0) == 0) {
            int rn = h & 0xF, rt = (l >> 12) & 0xF, rm = l & 0xF;
            int Lbit = (h >> 4) & 1, size = (h >> 5) & 3, sh = (l >> 4) & 3;
            uint32_t addr = CPU.r[rn] + (CPU.r[rm] << sh);
            if (Lbit) {
                if (size == 2) CPU.r[rt] = load32(addr);
                else if (size == 1) CPU.r[rt] = load16(addr);
                else CPU.r[rt] = load8(addr);
            } else {
                if (size == 2) store32(addr, CPU.r[rt]);
                else if (size == 1) store16(addr, CPU.r[rt]);
                else store8(addr, CPU.r[rt]);
            }
            return 1;
        }
        /* ldr/str.w [Rn, #imm12]  (bit7 of hw1 set: F88..F8D) */
        if ((h & 0xFE80) == 0xF880) {
            int rn = h & 0xF, rt = (l >> 12) & 0xF, Lbit = (h >> 4) & 1;
            uint32_t imm = l & 0xFFF, addr = CPU.r[rn] + imm;
            int size = (h >> 5) & 3;
            if (Lbit) {
                if (size == 2) CPU.r[rt] = load32(addr);
                else if (size == 1) CPU.r[rt] = load16(addr);
                else CPU.r[rt] = load8(addr);
            } else {
                if (size == 2) store32(addr, CPU.r[rt]);
                else if (size == 1) store16(addr, CPU.r[rt]);
                else store8(addr, CPU.r[rt]);
            }
            return 1;
        }
        /* data-processing w/ modified imm */
        if ((h & 0xFA00) == 0xF000) {
            int rd = (l >> 8) & 0xF, rn = h & 0xF, op = (h >> 5) & 0xF, S = (h >> 4) & 1;
            uint32_t imm8 = l & 0xFF, i = (h >> 10) & 1, imm3 = (l >> 12) & 7;
            uint32_t imm12 = (i << 11) | (imm3 << 8) | imm8, op2;
            int carry = (CPU.cpsr >> 29) & 1;
            if ((imm12 >> 10) == 0) {
                unsigned t = (imm12 >> 8) & 3;
                if (t == 0) op2 = imm8;
                else if (t == 1) op2 = imm8 | (imm8 << 16);
                else if (t == 2) op2 = (imm8 << 8) | (imm8 << 24);
                else op2 = imm8 * 0x01010101u;
            } else {
                unsigned rot = (imm12 >> 7) & 0x1F; uint32_t un = (1u << 7) | (imm12 & 0x7F);
                op2 = ror32(un, rot);
                carry = (int)(op2 >> 31);
            }
            uint32_t a = (rn == 15) ? (pc + 4) : CPU.r[rn], r = 0; int logic = 0, arith = 0;
            switch (op) {
            case 0: r = a & op2; logic = 1; break;
            case 1: r = a & ~op2; logic = 1; break;
            case 2: r = (rn == 15) ? op2 : (a | op2); logic = 1; break;
            case 3: r = (rn == 15) ? ~op2 : (a | ~op2); logic = 1; break;
            case 4: r = a ^ op2; logic = 1; break;
            case 8: r = a + op2; arith = 1; if (S) set_nzcv_add(a, op2, r); break;
            case 10: r = a + op2 + ((CPU.cpsr >> 29) & 1); arith = 1; if (S) set_nzcv_add(a, op2, r); break;
            case 11: r = a - op2 - !((CPU.cpsr >> 29) & 1); arith = 1; if (S) set_nzcv_sub(a, op2, r); break;
            case 13: r = a - op2; arith = 1; if (S) set_nzcv_sub(a, op2, r); break;
            case 14: r = op2 - a; arith = 1; if (S) set_nzcv_sub(op2, a, r); break;
            default: tl_log_line("a32: thumb2 dp op %d at %#x", op, pc); r = op2; break;
            }
            (void)arith;
            if (rd != 15) CPU.r[rd] = r;
            if (S && logic) { set_nz(r); CPU.cpsr = (CPU.cpsr & ~(1u << 29)) | ((uint32_t)carry << 29); }
            return 1;
        }
        /* data-processing register (11111010100 op S Rn) */
        if ((h & 0xFE00) == 0xFA00) {
            int op = (h >> 5) & 0xF, S = (h >> 4) & 1, rn = h & 0xF;
            int rd = (l >> 8) & 0xF, rm = l & 0xF;
            unsigned amt = (((l >> 12) & 7) << 2) | ((l >> 6) & 3);
            int type = (l >> 4) & 3, carry = (CPU.cpsr >> 29) & 1;
            uint32_t op2 = shift_reg(CPU.r[rm], type, amt, &carry);
            uint32_t a = (rn == 15) ? (pc + 4) : CPU.r[rn], r = 0; int logic = 0;
            switch (op) {
            case 0: r = a & op2; logic = 1; break;
            case 1: r = a & ~op2; logic = 1; break;
            case 2: r = (rn == 15) ? op2 : (a | op2); logic = 1; break;
            case 3: r = (rn == 15) ? ~op2 : (a | ~op2); logic = 1; break;
            case 4: r = a ^ op2; logic = 1; break;
            case 8: r = a + op2; if (S) set_nzcv_add(a, op2, r); break;
            case 10: r = a + op2 + ((CPU.cpsr >> 29) & 1); if (S) set_nzcv_add(a, op2, r); break;
            case 11: r = a - op2 - !((CPU.cpsr >> 29) & 1); if (S) set_nzcv_sub(a, op2, r); break;
            case 13: r = a - op2; if (S) set_nzcv_sub(a, op2, r); break;
            case 14: r = op2 - a; if (S) set_nzcv_sub(op2, a, r); break;
            default: r = op2; break;
            }
            if (rd == 15) {
                if (!S) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((r & 1) << 5); CPU.r[R_PC] = r & ~1u; }
            } else CPU.r[rd] = r;
            if (S && logic) { set_nz(r); CPU.cpsr = (CPU.cpsr & ~(1u << 29)) | ((uint32_t)carry << 29); }
            return 1;
        }
        /* multiply / divide / clz (11111011xxxx) */
        if ((h & 0xFFF0) == 0xFB00 && (l & 0xF0F0) == 0xF000) { /* MUL */
            int rn = h & 0xF, rd = (l >> 8) & 0xF, rm = l & 0xF;
            CPU.r[rd] = CPU.r[rn] * CPU.r[rm];
            return 1;
        }
        if ((h & 0xFFF0) == 0xFB00 && (l & 0xF0F0) == 0x0000) { /* MLA */
            int rn = h & 0xF, ra = (l >> 12) & 0xF, rd = (l >> 8) & 0xF, rm = l & 0xF;
            CPU.r[rd] = CPU.r[rn] * CPU.r[rm] + CPU.r[ra];
            return 1;
        }
        if ((h & 0xFFF0) == 0xFB00 && (l & 0xF0F0) == 0x0010) { /* MLS */
            int rn = h & 0xF, ra = (l >> 12) & 0xF, rd = (l >> 8) & 0xF, rm = l & 0xF;
            CPU.r[rd] = CPU.r[ra] - CPU.r[rn] * CPU.r[rm];
            return 1;
        }
        if ((h & 0xFFF0) == 0xFB90 && (l & 0xF0F0) == 0xF0F0) { /* SDIV */
            int rn = h & 0xF, rd = (l >> 8) & 0xF, rm = l & 0xF;
            int32_t d = (int32_t)CPU.r[rm];
            CPU.r[rd] = d ? (uint32_t)((int32_t)CPU.r[rn] / d) : 0;
            return 1;
        }
        if ((h & 0xFFF0) == 0xFBB0 && (l & 0xF0F0) == 0xF0F0) { /* UDIV */
            int rn = h & 0xF, rd = (l >> 8) & 0xF, rm = l & 0xF;
            uint32_t d = CPU.r[rm];
            CPU.r[rd] = d ? CPU.r[rn] / d : 0;
            return 1;
        }
        if ((h & 0xFFF0) == 0xFAB0 && (l & 0xF0F0) == 0xF080) { /* CLZ */
            int rn = h & 0xF, rd = (l >> 8) & 0xF;
            uint32_t v = CPU.r[rn];
            CPU.r[rd] = v ? (uint32_t)__builtin_clz(v) : 32;
            return 1;
        }
        if (++Gunk < 8) tl_log_line("a32: thumb32 %#x at %#x not translated", w, pc);
        if (Gunk > 32) { CPU.r[R_PC] = SENTINEL; return 0; }
        return 1;
    }
    CPU.r[R_PC] = pc + 2;
    /* cbz / cbnz */
    if ((h & 0xF500) == 0xB100) {
        int rn = h & 7, nz = (h >> 11) & 1;
        uint32_t imm = (uint32_t)(((h >> 3) & 0x1F) | ((h >> 4) & 0x40)) << 1;
        int z = CPU.r[rn] == 0;
        if (nz ? !z : z) CPU.r[R_PC] = pc + 4 + imm;
        return 1;
    }
    /* it */
    if ((h & 0xFF00) == 0xBF00 && (h & 0xF)) {
        ITcond = (uint8_t)((h >> 4) & 0xF);
        ITmask = (uint8_t)((h & 0xF) << 4);
        ITn = 0;
        uint8_t m = (uint8_t)(h & 0xF);
        while (m) { ITn++; m = (uint8_t)((m << 1) & 0xF); }
        return 1;
    }
    /* 16-bit */
    if ((h & 0xF800) == 0x0000 || (h & 0xF800) == 0x0800 || (h & 0xF800) == 0x1000) {
        int rd = h & 7, rm = (h >> 3) & 7, amt = (h >> 6) & 31, op = (h >> 11) & 3;
        int c = 0; CPU.r[rd] = shift_reg(CPU.r[rm], op == 0 ? 0 : op == 1 ? 1 : 2, amt ? amt : (op ? 32 : 0), &c);
        set_nz(CPU.r[rd]); return 1;
    }
    if ((h & 0xFC00) == 0x1800) {
        int rd = h & 7, rn = (h >> 3) & 7, rm = (h >> 6) & 7;
        uint32_t r = (h & 0x200) ? CPU.r[rn] - CPU.r[rm] : CPU.r[rn] + CPU.r[rm];
        if (h & 0x200) set_nzcv_sub(CPU.r[rn], CPU.r[rm], r); else set_nzcv_add(CPU.r[rn], CPU.r[rm], r);
        CPU.r[rd] = r; return 1;
    }
    if ((h & 0xFC00) == 0x1C00) {
        int rd = h & 7, rn = (h >> 3) & 7, imm = (h >> 6) & 7;
        uint32_t r = (h & 0x200) ? CPU.r[rn] - imm : CPU.r[rn] + imm;
        if (h & 0x200) set_nzcv_sub(CPU.r[rn], imm, r); else set_nzcv_add(CPU.r[rn], imm, r);
        CPU.r[rd] = r; return 1;
    }
    if ((h & 0xE000) == 0x2000) {
        int rd = (h >> 8) & 7, imm = h & 0xFF, op = (h >> 11) & 3;
        if (op == 0) { CPU.r[rd] = imm; set_nz(imm); }
        else if (op == 1) { uint32_t r = CPU.r[rd] - imm; set_nzcv_sub(CPU.r[rd], imm, r); }
        else if (op == 2) { uint32_t r = CPU.r[rd] + imm; set_nzcv_add(CPU.r[rd], imm, r); CPU.r[rd] = r; }
        else { uint32_t r = CPU.r[rd] - imm; set_nzcv_sub(CPU.r[rd], imm, r); CPU.r[rd] = r; }
        return 1;
    }
    if ((h & 0xFC00) == 0x4000) {
        int rd = h & 7, rm = (h >> 3) & 7, op = (h >> 6) & 15;
        uint32_t a = CPU.r[rd], b = CPU.r[rm], r = 0;
        switch (op) {
        case 0: r = a & b; break; case 1: r = a ^ b; break;
        case 2: r = shift_reg(a, 0, b & 0xFF, NULL); break;
        case 3: r = shift_reg(a, 1, b & 0xFF, NULL); break;
        case 4: r = shift_reg(a, 2, b & 0xFF, NULL); break;
        case 5: r = a + b + ((CPU.cpsr >> 29) & 1); break;
        case 6: r = a - b - !((CPU.cpsr >> 29) & 1); break;
        case 7: r = shift_reg(a, 3, b & 0xFF, NULL); break;
        case 8: r = a & b; set_nz(r); return 1;
        case 9: r = -b; break;
        case 10: r = a - b; set_nzcv_sub(a, b, r); return 1;
        case 11: r = a + b; set_nzcv_add(a, b, r); return 1;
        case 12: r = a | b; break; case 13: r = a * b; break;
        case 14: r = a & ~b; break; case 15: r = ~b; break;
        }
        CPU.r[rd] = r; set_nz(r); return 1;
    }
    if ((h & 0xFC00) == 0x4400) {
        int rd = (h & 7) | ((h >> 4) & 8), rm = (h >> 3) & 15, op = (h >> 8) & 3;
        uint32_t a = (rd == 15) ? pc_val() : CPU.r[rd], b = (rm == 15) ? pc_val() : CPU.r[rm];
        if (op == 0) { if (rd == 15) CPU.r[15] = (a + b) & ~1u; else CPU.r[rd] = a + b; }
        else if (op == 1) { uint32_t r = a - b; set_nzcv_sub(a, b, r); }
        else if (op == 2) { if (rd == 15) { CPU.cpsr = (CPU.cpsr & ~0x20u) | ((b & 1) << 5); CPU.r[15] = b & ~1u; } else CPU.r[rd] = b; }
        else {
            /* BX/BLX Rm (1.0.32): bit 7 is the link bit. BLX must set
             * LR to the next instruction (Thumb bit set) or the callee's
             * BX LR returns to a stale address -- every register
             * indirect call (virtual calls, JNI vtable calls) was lost. */
            if (h & 0x80) CPU.r[R_LR] = (pc + 2) | 1u;
            CPU.cpsr = (CPU.cpsr & ~0x20u) | ((b & 1) << 5); CPU.r[R_PC] = b & ~1u;
        }
        return 1;
    }
    if ((h & 0xF800) == 0x4800) { CPU.r[(h >> 8) & 7] = load32(((pc + 4) & ~3u) + (uint32_t)(h & 0xFF) * 4); return 1; }
    if ((h & 0xF000) == 0x5000) {
        /* register-offset ld/st: op (bits 11-9) picks size and sign */
        int rd = h & 7, rn = (h >> 3) & 7, rm = (h >> 6) & 7, op = (h >> 9) & 7;
        uint32_t addr = CPU.r[rn] + CPU.r[rm];
        switch (op) {
        case 0: store32(addr, CPU.r[rd]); break;
        case 1: store16(addr, CPU.r[rd]); break;
        case 2: store8(addr, CPU.r[rd]); break;
        case 3: CPU.r[rd] = (int32_t)(int8_t)load8(addr); break;
        case 4: CPU.r[rd] = load32(addr); break;
        case 5: CPU.r[rd] = load16(addr); break;
        case 6: CPU.r[rd] = load8(addr); break;
        case 7: CPU.r[rd] = (int32_t)(int16_t)load16(addr); break;
        }
        return 1;
    }
    if ((h & 0xE000) == 0x6000) {
        int rd = h & 7, rn = (h >> 3) & 7, imm = ((h >> 6) & 31) * ((h & 0x1000) ? 1 : 4);
        int l = (h >> 11) & 1, b = (h >> 12) & 1;
        uint32_t addr = CPU.r[rn] + (uint32_t)imm;
        if (l) CPU.r[rd] = b ? load8(addr) : load32(addr);
        else if (b) store8(addr, CPU.r[rd]); else store32(addr, CPU.r[rd]);
        return 1;
    }
    if ((h & 0xF000) == 0x8000) {
        int rd = h & 7, rn = (h >> 3) & 7, imm = ((h >> 6) & 31) * 2, l = (h >> 11) & 1;
        uint32_t addr = CPU.r[rn] + (uint32_t)imm;
        if (l) CPU.r[rd] = load16(addr); else store16(addr, CPU.r[rd]);
        return 1;
    }
    if ((h & 0xF000) == 0x9000) {
        int rd = (h >> 8) & 7, l = (h >> 11) & 1; uint32_t addr = CPU.r[R_SP] + (uint32_t)(h & 0xFF) * 4;
        if (l) CPU.r[rd] = load32(addr); else store32(addr, CPU.r[rd]);
        return 1;
    }
    if ((h & 0xF000) == 0xA000) {
        int rd = (h >> 8) & 7;
        CPU.r[rd] = ((h & 0x800) ? CPU.r[R_SP] : ((pc + 4) & ~3u)) + (uint32_t)(h & 0xFF) * 4;
        return 1;
    }
    if ((h & 0xFF00) == 0xB000) {
        uint32_t imm = (uint32_t)(h & 0x7F) * 4;
        CPU.r[R_SP] = (h & 0x80) ? CPU.r[R_SP] - imm : CPU.r[R_SP] + imm;
        return 1;
    }
    if ((h & 0xF500) == 0xB200) {
        int rd = h & 7, rm = (h >> 3) & 7, op = (h >> 6) & 3;
        uint32_t v = CPU.r[rm];
        CPU.r[rd] = op == 0 ? (uint32_t)(int32_t)(int16_t)v : op == 1 ? (uint32_t)(int32_t)(int8_t)v
                  : op == 2 ? (v & 0xFFFF) : (v & 0xFF);
        return 1;
    }
    if ((h & 0xFF00) == 0xBA00) {
        int rd = h & 7, rm = (h >> 3) & 7, op = (h >> 6) & 3;
        uint32_t v = CPU.r[rm];
        if (op == 0) CPU.r[rd] = __builtin_bswap32(v);
        else if (op == 1) CPU.r[rd] = ((v & 0xFF00FF00u) >> 8) | ((v & 0x00FF00FFu) << 8);
        else if (op == 3) CPU.r[rd] = (uint32_t)(int32_t)(int16_t)(((v & 0xFF) << 8) | ((v >> 8) & 0xFF));
        return 1;
    }
    if ((h & 0xF600) == 0xB400) {
        unsigned list = h & 0xFF; int lr = (h >> 8) & 1, l = (h >> 11) & 1;
        if (!l) {
            if (lr) { CPU.r[R_SP] -= 4; store32(CPU.r[R_SP], CPU.r[R_LR]); }
            for (int i = 7; i >= 0; i--) if (list & (1u << i)) { CPU.r[R_SP] -= 4; store32(CPU.r[R_SP], CPU.r[i]); }
        } else {
            for (int i = 0; i < 8; i++) if (list & (1u << i)) { CPU.r[i] = load32(CPU.r[R_SP]); CPU.r[R_SP] += 4; }
            if (lr) { uint32_t v = load32(CPU.r[R_SP]); CPU.r[R_SP] += 4; CPU.cpsr = (CPU.cpsr & ~0x20u) | ((v & 1) << 5); CPU.r[R_PC] = v & ~1u; }
        }
        return 1;
    }
    if ((h & 0xF000) == 0xC000) {
        int rn = (h >> 8) & 7, l = (h >> 11) & 1; unsigned list = h & 0xFF;
        uint32_t a = CPU.r[rn];
        for (int i = 0; i < 8; i++) if (list & (1u << i)) {
            if (l) CPU.r[i] = load32(a); else store32(a, CPU.r[i]);
            a += 4;
        }
        CPU.r[rn] = a; return 1;
    }
    if ((h & 0xF000) == 0xD000 && ((h >> 8) & 0xF) < 14) {
        if (cond_ok((h >> 8) & 0xF)) CPU.r[R_PC] = pc + 4 + (uint32_t)(int8_t)(h & 0xFF) * 2;
        return 1;
    }
    if ((h & 0xF800) == 0xE000) { CPU.r[R_PC] = pc + 4 + (uint32_t)((int16_t)((h & 0x7FF) << 5) >> 4); return 1; }
    if ((h & 0xFF00) == 0xDF00) { tl_log_line("a32: thumb svc #%u", h & 0xFF); return 1; }
    if (++Gunk < 8) tl_log_line("a32: thumb %#x at %#x not translated", h, pc);
    if (Gunk > 32) { CPU.r[R_PC] = SENTINEL; return 0; }
    return 1;
}

static long Gbudget_ms, Gbudget_insns;
static _Atomic long g_a32_progress_insns;
static _Atomic long g_a32_progress_ms;
/* Milliseconds (monotonic) of the interpreter's last progress tick, or 0. */
long tl_a32_progress_ms(void) { return atomic_load_explicit(&g_a32_progress_ms, memory_order_relaxed); }
long tl_a32_progress_insns(void) { return atomic_load_explicit(&g_a32_progress_insns, memory_order_relaxed); }   /* set by the JNI entry; 0 = constructor budget */

static int32_t a32_call_inner(uint32_t pc, uint32_t r0, uint32_t r1, uint32_t r2, uint32_t r3)
{
    uint32_t save[16]; uint32_t cpsr = CPU.cpsr;
    uint32_t sp = CPU.r[R_SP];
    memcpy(save, CPU.r, sizeof(save));
    memset(CPU.r, 0, sizeof(CPU.r));
    CPU.r[0] = r0; CPU.r[1] = r1; CPU.r[2] = r2; CPU.r[3] = r3;
    CPU.r[R_SP] = (sp >= GHEAP && sp <= GSTACK) ? sp : GSTACK;
    CPU.r[R_LR] = SENTINEL;
    CPU.r[R_PC] = pc & ~1u;
    CPU.cpsr = (pc & 1) ? 0x20 : 0;
    Gunk = 0;
    Gret_hi = 0;
    {
        /* A preload (PNG decode, Lua scripts, plist parses) runs far past the
         * old 2M-instruction cap; budget by wall clock instead and say so.
         * JNI entry calls get the long budget (1.0.32): a game's
         * nativeInit preload legitimately blocks its GL thread for
         * tens of seconds, and truncating it leaves the game half
         * initialised forever. Constructors keep the short one. */
        struct timespec t0; clock_gettime(CLOCK_MONOTONIC, &t0);
        long budget_ms = Gbudget_ms > 0 ? Gbudget_ms : 25000;
        long budget_insns = Gbudget_insns > 0 ? Gbudget_insns : 400000000L;
        long n = 0, last_progress_ms = 0;
        for (;;) {
            if (!exec_one()) break;
            if (CPU.r[R_PC] == SENTINEL) break;
            if ((++n & 0xFFFFF) == 0) {
                struct timespec tn; clock_gettime(CLOCK_MONOTONIC, &tn);
                long ms = (tn.tv_sec - t0.tv_sec) * 1000 + (tn.tv_nsec - t0.tv_nsec) / 1000000;
                /* liveness for the host's first-frame watchdog: a game
                   preloading assets in the interpreter is alive, not
                   wedged, however long its first frame takes */
                atomic_store_explicit(&g_a32_progress_insns, n, memory_order_relaxed);
                atomic_store_explicit(&g_a32_progress_ms, (long)tn.tv_sec * 1000 + tn.tv_nsec / 1000000, memory_order_relaxed);
                if (ms - last_progress_ms >= 5000) {
                    last_progress_ms = ms;
                    tl_log_line("a32: call pc=%#x progress %ld insns at pc=%#x (%ld ms)", pc, n, CPU.r[R_PC], ms);
                }
                if (ms > budget_ms) {
                    tl_log_line("a32: call truncated at pc=%#x after %ld insns (%ld ms)", CPU.r[R_PC], n, ms);
                    break;
                }
                if (n >= budget_insns) {
                    tl_log_line("a32: call budget exhausted at pc=%#x after %ld insns", CPU.r[R_PC], n);
                    break;
                }
            }
        }
        if (n > 10000000L) {
            struct timespec tn; clock_gettime(CLOCK_MONOTONIC, &tn);
            long ms = (tn.tv_sec - t0.tv_sec) * 1000 + (tn.tv_nsec - t0.tv_nsec) / 1000000;
            tl_log_line("a32: call pc=%#x ran %ld insns in %ld ms", pc, n, ms);
        }
    }
    Gret_hi = CPU.r[1];
    int32_t r = (int32_t)CPU.r[0];
    memcpy(CPU.r, save, sizeof(save)); CPU.cpsr = cpsr;
    return r;
}

int32_t tl_a32_call(uint32_t pc, uint32_t r0, uint32_t r1, uint32_t r2, uint32_t r3)
{
    int nested = Gdepth++;
    if (!nested) pthread_mutex_lock(&Glk);
    int32_t r = a32_call_inner(pc, r0, r1, r2, r3);
    if (--Gdepth == 0) pthread_mutex_unlock(&Glk);
    return r;
}

static void *a32_thread(void *p)
{
    a32_tramp *t = p;
    tl_a32_call(t->pc, t->arg, 0, 0, 0);
    free(t);
    return NULL;
}

int32_t tl_a32_jni_onload(tl_lib *L)
{
    void *p = tl_a32_sym(L, "JNI_OnLoad");
    if (!p) return 0;
    return tl_a32_call(tl_a32_va(p), JNI_VM, 0, 0, 0);
}

bool tl_a32_init(tl_lib *L)
{
    /* Run DT_INIT and the init_array constructors. Skipping them left every
     * C++ game's globals unconstructed (cocos2d's AppDelegate never set
     * sm_pSharedApplication, so applicationDidFinishLaunching never ran and
     * no first frame ever appeared). Each constructor gets the normal call
     * budget; a truncated one is logged, not fatal. */
    struct a32_mapped *m = meta(L);
    if (!m) return true;
    if (m->init_state == 2) return true;
    if (m->init_state == 1) return true;   /* dependency cycle: constructors run once, on the outer pass */
    m->init_state = 1;
    /* DT_NEEDED first (1.0.33): a library's constructors call into
       its dependencies (libmmkv's std::string work needs
       libc++_shared constructed). Dependencies were parsed and
       dropped before, so those calls hit stubs. System libraries
       the bridge seeds cover are skipped. */
    for (int i = 0; i < m->nneeded; i++) {
        const char *dn = m->needed[i];
        static const char *const skip[] = { "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libandroid.so", "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so", "libGLESv3.so", "libOpenSLES.so", NULL };
        bool s = false;
        for (int k = 0; skip[k]; k++) if (!strcmp(dn, skip[k])) { s = true; break; }
        if (s) continue;
        bool have = false;
        for (int j = 0; j < nM; j++) {
            const char *sn = tl_ld_lib_soname(M[j].L);
            const char *base = strrchr(sn, '/'); base = base ? base + 1 : sn;
            if (!strcmp(base, dn)) { have = true; break; }
        }
        if (have) continue;
        tl_lib *dep = tl_ld_load32(dn);
        if (dep) tl_log_line("a32: %s: dependency %s loaded", tl_ld_lib_name(L), dn);
        else tl_log_line("a32: %s: dependency %s not found as a 32-bit library", tl_ld_lib_name(L), dn);
    }
    m->init_state = 2;
    int ran = 0;
    if (m->init) { tl_a32_call(m->init, 0, 0, 0, 0); ran++; }
    if (m->init_array && m->init_arraysz >= 4) {
        uint32_t n = m->init_arraysz / 4;
        for (uint32_t i = 0; i < n; i++) {
            uint32_t fn = load32(m->init_array + i * 4);
            if (!fn || fn == 0xFFFFFFFFu) continue;
            struct timespec ct0; clock_gettime(CLOCK_MONOTONIC, &ct0);
            tl_a32_call(fn, 0, 0, 0, 0);
            struct timespec ct1; clock_gettime(CLOCK_MONOTONIC, &ct1);
            long cms = (ct1.tv_sec - ct0.tv_sec) * 1000 + (ct1.tv_nsec - ct0.tv_nsec) / 1000000;
            if (cms > 100) tl_log_line("a32: ctor %#x took %ld ms", fn, cms);
            ran++;
        }
    }
    if (ran) tl_log_line("a32: ran %d constructors", ran);
    return true;
}

bool tl_a32_jni_native(void *fn, dvm_method *m, jobj *self, const jvalue *params, jvalue *ret)
{
    uint32_t pc = tl_a32_va(fn);
    uint32_t r0 = JNI_ENV;
    uint32_t r1 = (m->flags & 8) ? to_h(m->cls->jc->mirror) : to_h(self);
    uint32_t r2 = 0, r3 = 0;
    uint32_t extra[16]; int ne = 0;
    int ng = 2; /* env, this/class already in r0 r1 */
    uint32_t rs[4] = { r0, r1, 0, 0 };
    for (int i = 0; i < m->nparams; i++) {
        char k = m->shorty[1 + i];
        uint32_t lo, hi = 0; int wide = 0;
        if (k == 'J' || k == 'D') { wide = 1; lo = (uint32_t)params[i].j; hi = (uint32_t)(params[i].j >> 32); }
        else if (k == 'F') lo = (uint32_t)params[i].i;
        else if (k == 'L' || k == '[') lo = to_h(params[i].l);
        else lo = (uint32_t)params[i].i;
        if (wide && (ng & 1)) { if (ng < 4) rs[ng++] = 0; else extra[ne++] = 0; }
        if (ng < 4) rs[ng++] = lo; else extra[ne++] = lo;
        if (wide) { if (ng < 4) rs[ng++] = hi; else extra[ne++] = hi; }
    }
    /* stack arguments live at [SP]; the call must start with SP pointing at them */
    uint32_t sp = GSTACK - (uint32_t)ne * 4;
    for (int i = 0; i < ne; i++) store32(sp + (uint32_t)i * 4, extra[i]);
    uint32_t save_sp = CPU.r[R_SP];
    CPU.r[R_SP] = sp;
    /* JNI entries get the long budget and a named log line (1.0.32) */
    {
        static char seen[64][160]; static int nseen;
        char key[160]; snprintf(key, sizeof(key), "%s.%s", m->cls ? m->cls->name : "?", m->name);
        bool fresh = true;
        for (int i = 0; i < nseen; i++) if (!strcmp(seen[i], key)) { fresh = false; break; }
        if (fresh && nseen < 64) { snprintf(seen[nseen++], sizeof(seen[0]), "%s", key); tl_log_line("a32: jni-native %s", key); }
        if (!strcmp(m->name, "nativeInit") && m->nparams >= 2)
            tl_log_line("a32: nativeInit w=%d h=%d", params[0].i, params[1].i);
    }
    long save_bms = Gbudget_ms, save_bins = Gbudget_insns;
    Gbudget_ms = 180000; Gbudget_insns = 2000000000L;
    int32_t r = tl_a32_call(pc, rs[0], rs[1], rs[2], rs[3]);
    Gbudget_ms = save_bms; Gbudget_insns = save_bins;
    CPU.r[R_SP] = save_sp;
    char rk = m->shorty[0];
    if (rk == 'L' || rk == '[') ret->l = from_h((uint32_t)r);
    else if (rk == 'Z') { ret->j = 0; ret->z = (uint8_t)r; }
    else if (rk == 'J' || rk == 'D') ret->j = (int64_t)(((uint64_t)tl_a32_ret_hi() << 32) | (uint32_t)r);
    else if (rk == 'F') { uint32_t w = (uint32_t)r; memcpy(&ret->f, &w, 4); }
    else ret->i = r;
    return !tl_jni_pending();
}

