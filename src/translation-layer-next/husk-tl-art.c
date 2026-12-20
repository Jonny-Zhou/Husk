/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * ART's runtime structures and libart.so, for guest code that reads them
 * directly (husk-tl-art.h). The interpreter's own dvm_method/dvm_field stay
 * the working representation; every method and field also has an ART header
 * (32/16 bytes, ART's layout) whose entry point dispatch obeys, so a hook
 * framework that copies a header, scans it, or replaces its entry gets the
 * behaviour it would get on a phone.
 */
#define _DARWIN_C_SOURCE
#include "husk-tl-art.h"
#include "husk-tl-bionic.h"

#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "husk-tl-dvm-internal.h"
#include "husk-tl-gap.h"
#include "husk-tl-ld.h"
#include "husk-tl-xmem.h"

void tl_log_line(const char *fmt, ...);
bool dvm_call(dvm_method *m, jobj *self, const jvalue *params, jvalue *ret);
bool dvm_ensure_init(dvm_class *c);
dvm_class *dvm_class_of(tl_jclass *jc);
unsigned tl_jni_natives_generation(void);
const char *tl_data_dir(void);

/* ------------------------------------------------------------ the arena */

#define ARENA_SIZE (3ull << 30)             /* compressed references are 32-bit offsets */
#define ARENA_FIRST (64u << 10)             /* offset 0 stays null, small offsets stay unmistakable */
#define ARENA_COMMIT (16u << 20)

static uint8_t *g_arena;
static _Atomic size_t g_arena_used;
static _Atomic size_t g_arena_committed;
static pthread_once_t g_arena_once = PTHREAD_ONCE_INIT;

static void arena_make(void)
{
    void *p = mmap(NULL, ARENA_SIZE, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
    if (p == MAP_FAILED) { tl_log_line("art: no object arena (%s); compressed references will be null", strerror(errno)); return; }
    g_arena = p;
    atomic_store(&g_arena_used, ARENA_FIRST);
    atomic_store(&g_arena_committed, 0);
}
void tl_arena_init(void) { pthread_once(&g_arena_once, arena_make); }

/* The arena is bump-only: memory is handed out once and never reused, and
 * pages enter it by mprotect from a PROT_NONE reservation, so every byte
 * an allocation returns is already zero -- no memset. The counters only
 * need atomicity, not ordering, so they run relaxed (the dispatch and JNI
 * paths read them per reference conversion). */
static size_t arena_used(void) { return atomic_load_explicit(&g_arena_used, memory_order_relaxed); }

void *tl_arena_alloc(size_t n)
{
    tl_arena_init();
    if (!g_arena) return NULL;
    n = (n + 15) & ~(size_t)15;
    size_t off = atomic_fetch_add_explicit(&g_arena_used, n, memory_order_relaxed);
    if (off + n > ARENA_SIZE) {
        static _Atomic int said;
        if (!atomic_exchange(&said, 1)) tl_log_line("art: object arena exhausted; new objects fall back to the heap");
        return NULL;
    }
    size_t committed = atomic_load_explicit(&g_arena_committed, memory_order_relaxed);
    if (off + n > committed) {
        size_t want = (off + n + ARENA_COMMIT - 1) & ~(size_t)(ARENA_COMMIT - 1);
        if (want > ARENA_SIZE) want = ARENA_SIZE;
        if (mprotect(g_arena + committed, want - committed, PROT_READ | PROT_WRITE) != 0) {
            tl_log_line("art: arena commit failed (%s)", strerror(errno));
            return NULL;
        }
        atomic_store_explicit(&g_arena_committed, want, memory_order_relaxed);
    }
    return g_arena + off;
}

bool tl_in_arena(const void *p)
{
    if (!g_arena || !p) return false;
    uintptr_t v = (uintptr_t)p - (uintptr_t)g_arena;
    return v < arena_used();
}

/* Dead jobj shells, handed back by the collector (1.0.35): the arena is bump-only, so without
 * reuse every shell ever allocated stays resident and the bump never stops. A recycled shell is
 * the same size class as every other (obj_alloc is the arena's only client), zeroed on the way
 * out because the fresh pages' zero guarantee no longer holds.
 *
 * Quarantine (1.0.40): a freed shell is not handed out again until the next collection has run.
 * Guest native code can hold a compressed reference to a shell in memory the collector's scans
 * do not reach (a JIT code constant, an interior pointer in a native structure); instant reuse
 * would alias that stale reference onto a different object. The collector rotates the lists at
 * the start of each cycle: last cycle's quarantine becomes this cycle's free list. */
static _Atomic(void *) g_arena_jobj_free;
static _Atomic(void *) g_arena_jobj_quarantine;
void tl_arena_gc_rotate(void)
{
    void *q = atomic_exchange_explicit(&g_arena_jobj_quarantine, NULL, memory_order_relaxed);
    if (!q) return;
    void *tail = q;
    while (*(void **)tail) tail = *(void **)tail;
    void *head = atomic_load_explicit(&g_arena_jobj_free, memory_order_relaxed);
    do { *(void **)tail = head; } while (!atomic_compare_exchange_weak_explicit(&g_arena_jobj_free, &head, q, memory_order_relaxed, memory_order_relaxed));
}
void *tl_arena_alloc_jobj(void)
{
    void *p = atomic_load_explicit(&g_arena_jobj_free, memory_order_relaxed);
    while (p) {
        void *next = *(void **)p;
        if (atomic_compare_exchange_weak_explicit(&g_arena_jobj_free, &p, next, memory_order_relaxed, memory_order_relaxed)) {
            memset(p, 0, sizeof(jobj));
            return p;
        }
    }
    return tl_arena_alloc(sizeof(jobj));
}
void tl_arena_recycle_jobj(void *p)
{
    if (!p) return;
    void *head = atomic_load_explicit(&g_arena_jobj_quarantine, memory_order_relaxed);
    do { *(void **)p = head; } while (!atomic_compare_exchange_weak_explicit(&g_arena_jobj_quarantine, &head, p, memory_order_relaxed, memory_order_relaxed));
}
/* The arena's live range, for the collector's conservative scans (1.0.40). */
void tl_arena_range(const void **base, size_t *used)
{
    *base = g_arena;
    *used = g_arena ? arena_used() : 0;
}
uint32_t tl_compress(const void *p)
{
    if (!tl_in_arena(p)) return 0;
    return (uint32_t)((uintptr_t)p - (uintptr_t)g_arena);
}
void *tl_expand(uint32_t v)
{
    if (!v || !g_arena || v >= arena_used()) return NULL;
    return g_arena + v;
}

/* ------------------------------------------------------------ headers */

static bool is_ctor(const dvm_method *m)
{
    return m->name[0] == '<' && (!strcmp(m->name, "<init>") || !strcmp(m->name, "<clinit>"));
}

uint32_t tl_art_method_flags(const dvm_method *m)
{
    uint32_t f = m->flags;
    if (is_ctor(m)) f |= TL_ACC_CONSTRUCTOR;
    if (f & 0x20) f |= TL_ACC_DECLARED_SYNCHRONIZED;
    return f;
}

/* dc is the class mirror's compressed reference, computed once per class:
 * every header of the class carries the same value. */
static void fill_method_header(dvm_method *m, tl_art_method *h, uint32_t dc)
{
    h->declaring_class = dc;
    h->access_flags = tl_art_method_flags(m);
    h->dex_method_index = m->idx;
    h->method_index = m->vidx >= 0 ? (uint16_t)m->vidx : 0;
    h->hotness_count = 0;
    h->data = NULL;
    h->entry = (m->flags & 0x100) && !m->intrinsic ? (void *)tl_quick_jni_bridge : (void *)tl_quick_interp_bridge;
    if (!dc) {
        static _Atomic int said;
        if (!atomic_exchange(&said, 1)) tl_log_line("art: %s's class mirror is outside the arena; its declaring_class reads null", m->cls->name);
    }
}
static void fill_field_header(dvm_field *f, tl_art_field *h, uint32_t dc)
{
    h->declaring_class = dc;
    h->access_flags = f->flags;
    h->dex_field_index = f->idx;
    h->offset = (uint32_t)dvm_field_offset(f);
}

/* Header ranges, so a pointer handed back by guest code can be told from
 * any other value before it is read as a header. */
typedef struct { uintptr_t lo, hi; } hdr_range;
static hdr_range *g_ranges;
static int g_nranges, g_capranges;
static bool g_ranges_sorted;
static pthread_mutex_t g_range_lock = PTHREAD_MUTEX_INITIALIZER;
static void range_add_locked(const void *base, size_t bytes)
{
    if (g_nranges == g_capranges) {
        g_capranges = g_capranges ? g_capranges * 2 : 1024;
        g_ranges = realloc(g_ranges, (size_t)g_capranges * sizeof(*g_ranges));
    }
    g_ranges[g_nranges].lo = (uintptr_t)base;
    g_ranges[g_nranges].hi = (uintptr_t)base + bytes;
    g_nranges++;
    g_ranges_sorted = false;
}
static void range_add(const void *base, size_t bytes)
{
    pthread_mutex_lock(&g_range_lock);
    range_add_locked(base, bytes);
    pthread_mutex_unlock(&g_range_lock);
}
/* A class adds its method and field tables together: one lock, not two. */
static void range_add_pair(const void *a, size_t ab, const void *b, size_t bb)
{
    pthread_mutex_lock(&g_range_lock);
    if (a) range_add_locked(a, ab);
    if (b) range_add_locked(b, bb);
    pthread_mutex_unlock(&g_range_lock);
}
static int range_cmp(const void *a, const void *b)
{
    uintptr_t x = ((const hdr_range *)a)->lo, y = ((const hdr_range *)b)->lo;
    return x < y ? -1 : x > y ? 1 : 0;
}
/* ArtMethod headers are 8-aligned (32-byte struct with pointers); ArtField
 * headers are only 4-aligned -- ART's LengthPrefixedArray<ArtField> puts a
 * 4-byte count before 16-byte fields, so class-table field headers sit at
 * base+4. The alignment test must match the struct, or every class-table
 * field header is rejected (1.0.25: VarHandle field resolution always
 * failed, InetAddress's <clinit> threw, System init failed, no app ran). */
static bool range_has(const void *p, size_t need, uintptr_t align_mask)
{
    if (!p || ((uintptr_t)p & align_mask)) return false;
    uintptr_t v = (uintptr_t)p;
    /* the bridge asks on every hooked call: memo the last range that matched
       (seqlock: lo/hi are a pair, never read a torn pair) */
    static _Atomic uintptr_t memo_lo, memo_hi;
    static _Atomic unsigned memo_seq;
    unsigned s1 = atomic_load_explicit(&memo_seq, memory_order_acquire);
    if (!(s1 & 1)) {
        uintptr_t lo = atomic_load_explicit(&memo_lo, memory_order_relaxed);
        uintptr_t hi = atomic_load_explicit(&memo_hi, memory_order_relaxed);
        if (atomic_load_explicit(&memo_seq, memory_order_acquire) == s1 && v >= lo && v + need <= hi) return true;
    }
    pthread_mutex_lock(&g_range_lock);
    /* Ranges are disjoint allocations, so sorted by lo the only range that
     * can contain v is the last one starting at or before it. Sorting is
     * lazy: class linking appends in bursts, and one sort serves the
     * lookups that follow. */
    if (!g_ranges_sorted) {
        qsort(g_ranges, (size_t)g_nranges, sizeof(*g_ranges), range_cmp);
        g_ranges_sorted = true;
    }
    bool ok = false;
    int lo_i = 0, hi_i = g_nranges;
    while (lo_i < hi_i) {
        int mid = lo_i + (hi_i - lo_i) / 2;
        if (g_ranges[mid].lo <= v) lo_i = mid + 1;
        else hi_i = mid;
    }
    if (lo_i > 0) {
        hdr_range *r = &g_ranges[lo_i - 1];
        ok = v + need <= r->hi;
        if (ok) {
            atomic_fetch_add_explicit(&memo_seq, 1, memory_order_acq_rel);
            atomic_store_explicit(&memo_lo, r->lo, memory_order_relaxed);
            atomic_store_explicit(&memo_hi, r->hi, memory_order_relaxed);
            atomic_fetch_add_explicit(&memo_seq, 1, memory_order_release);
        }
    }
    pthread_mutex_unlock(&g_range_lock);
    return ok;
}
bool tl_art_is_method_header(const void *p) { return range_has(p, sizeof(tl_art_method), 7); }

tl_art_method *tl_art_method_of(dvm_method *m)
{
    if (!m) return NULL;
    if (m->art) {
        if (!m->art->declaring_class && m->cls->jc->mirror) m->art->declaring_class = tl_compress(m->cls->jc->mirror);
        return m->art;
    }
    tl_art_method *h = calloc(1, sizeof(*h));
    fill_method_header(m, h, tl_compress(m->cls->jc->mirror));
    range_add(h, sizeof(*h));
    m->art = h;
    return h;
}
tl_art_field *tl_art_field_of(dvm_field *f)
{
    if (!f) return NULL;
    if (f->art) {
        if (!f->art->declaring_class && f->cls->jc->mirror) f->art->declaring_class = tl_compress(f->cls->jc->mirror);
        return f->art;
    }
    tl_art_field *h = calloc(1, sizeof(*h));
    fill_field_header(f, h, tl_compress(f->cls->jc->mirror));
    range_add(h, sizeof(*h));
    f->art = h;
    return h;
}

void tl_art_build_class_headers(dvm_class *c)
{
    int nm = c->ndm + c->nvm, nf = c->ninf + c->nsf;
    uint32_t dc = tl_compress(c->jc->mirror);
    const void *mrange = NULL, *frange = NULL;
    if (nm > 0) {
        uint8_t *base = calloc(1, 8 + (size_t)nm * sizeof(tl_art_method));
        *(uint32_t *)base = (uint32_t)nm;
        tl_art_method *hs = (tl_art_method *)(base + 8);
        for (int i = 0; i < c->ndm; i++) { fill_method_header(&c->dm[i], &hs[i], dc); c->dm[i].art = &hs[i]; }
        for (int i = 0; i < c->nvm; i++) { fill_method_header(&c->vm[i], &hs[c->ndm + i], dc); c->vm[i].art = &hs[c->ndm + i]; }
        c->mhdr = base;
        mrange = hs;
    }
    if (nf > 0) {
        uint8_t *base = calloc(1, 8 + (size_t)nf * sizeof(tl_art_field));
        *(uint32_t *)base = (uint32_t)nf;
        tl_art_field *hs = (tl_art_field *)(base + 4);
        for (int i = 0; i < c->ninf; i++) { fill_field_header(&c->inf[i], &hs[i], dc); c->inf[i].art = &hs[i]; }
        for (int i = 0; i < c->nsf; i++) { fill_field_header(&c->sf[i], &hs[c->ninf + i], dc); c->sf[i].art = &hs[c->ninf + i]; }
        c->fhdr = base;
        frange = hs;
    }
    range_add_pair(mrange, (size_t)nm * sizeof(tl_art_method), frange, (size_t)nf * sizeof(tl_art_field));
}

uint32_t tl_art_method_header_flags(dvm_method *m)
{
    return m && m->art ? m->art->access_flags : tl_art_method_flags(m);
}
bool tl_art_method_hooked(dvm_method *m)
{
    if (!m || !m->art) return false;
    void *e = m->art->entry;
    return e != (void *)tl_quick_interp_bridge && e != (void *)tl_quick_jni_bridge;
}

/* ------------------------------------------------------------ resolving */

static dvm_class *class_of_compressed(uint32_t v)
{
    jobj *o = tl_expand(v);
    if (!o || o->kind != TL_K_CLASS) return NULL;
    return dvm_class_of(o->klass.jc);
}
static dvm_method *method_by_idx(dvm_class *c, uint32_t idx)
{
    if (!c) return NULL;
    for (int i = 0; i < c->ndm; i++) if (c->dm[i].idx == idx) return &c->dm[i];
    for (int i = 0; i < c->nvm; i++) if (c->vm[i].idx == idx) return &c->vm[i];
    return NULL;
}
static dvm_field *field_by_idx(dvm_class *c, uint32_t idx)
{
    if (!c) return NULL;
    for (int i = 0; i < c->ninf; i++) if (c->inf[i].idx == idx) return &c->inf[i];
    for (int i = 0; i < c->nsf; i++) if (c->sf[i].idx == idx) return &c->sf[i];
    return NULL;
}

/* A header in its class's table names its owner by position: slot i of
 * the table is dm[i] / vm[i-ndm] by construction, so resolution is
 * arithmetic, not a scan of the class's methods. The dex index and the
 * owner's back-pointer must agree, or the pointer is not a table header
 * (a standalone header, a copy) and the caller falls back to the scan. */
static dvm_method *method_from_table(dvm_class *c, tl_art_method *h)
{
    if (!c || !c->mhdr) return NULL;
    uintptr_t off = (uintptr_t)h - (uintptr_t)(c->mhdr + 8);
    if (off % sizeof(tl_art_method)) return NULL;
    size_t i = off / sizeof(tl_art_method);
    if (i >= (size_t)(c->ndm + c->nvm)) return NULL;
    dvm_method *m = i < (size_t)c->ndm ? &c->dm[i] : &c->vm[i - (size_t)c->ndm];
    return m->art == h && m->idx == h->dex_method_index ? m : NULL;
}
static dvm_field *field_from_table(dvm_class *c, tl_art_field *h)
{
    if (!c || !c->fhdr) return NULL;
    uintptr_t off = (uintptr_t)h - (uintptr_t)(c->fhdr + 4);
    if (off % sizeof(tl_art_field)) return NULL;
    size_t i = off / sizeof(tl_art_field);
    if (i >= (size_t)(c->ninf + c->nsf)) return NULL;
    dvm_field *f = i < (size_t)c->ninf ? &c->inf[i] : &c->sf[i - (size_t)c->ninf];
    return f->art == h && f->idx == h->dex_field_index ? f : NULL;
}

dvm_method *tl_art_resolve_header(tl_art_method *h)
{
    if (!h) return NULL;
    /* a small direct-mapped cache: the bridge resolves on every hooked call.
       Entries are published h-last with release ordering and re-checked on
       read, so a concurrent fill can never hand back a torn entry. */
    static struct { _Atomic uintptr_t h; _Atomic uint32_t dc, idx; _Atomic uintptr_t impl; } cache[4096];
    unsigned slot = (unsigned)(((uintptr_t)h >> 5) & 4095);
    uint32_t dc = h->declaring_class, idx = h->dex_method_index;
    if (atomic_load_explicit(&cache[slot].h, memory_order_acquire) == (uintptr_t)h
        && atomic_load_explicit(&cache[slot].dc, memory_order_relaxed) == dc
        && atomic_load_explicit(&cache[slot].idx, memory_order_relaxed) == idx) {
        uintptr_t impl = atomic_load_explicit(&cache[slot].impl, memory_order_relaxed);
        if (impl && atomic_load_explicit(&cache[slot].h, memory_order_acquire) == (uintptr_t)h)
            return (dvm_method *)impl;
    }
    dvm_class *dc_cls = class_of_compressed(dc);
    dvm_method *impl = method_from_table(dc_cls, h);
    if (!impl) impl = method_by_idx(dc_cls, idx);
    if (impl) {
        atomic_store_explicit(&cache[slot].h, 0, memory_order_relaxed);
        atomic_store_explicit(&cache[slot].dc, dc, memory_order_relaxed);
        atomic_store_explicit(&cache[slot].idx, idx, memory_order_relaxed);
        atomic_store_explicit(&cache[slot].impl, (uintptr_t)impl, memory_order_relaxed);
        atomic_store_explicit(&cache[slot].h, (uintptr_t)h, memory_order_release);
    }
    return impl;
}

dvm_method *tl_art_resolve(dvm_method *owner, tl_art_method *h)
{
    if (!h) return owner;
    if (!h->declaring_class && owner && owner->cls->jc->mirror && owner->idx == h->dex_method_index)
        h->declaring_class = tl_compress(owner->cls->jc->mirror);
    if (owner && owner->art_impl && owner->art_dc == h->declaring_class && owner->art_idx == h->dex_method_index)
        return owner->art_impl;
    dvm_method *impl = tl_art_resolve_header(h);
    /* a header whose (declaring_class, dex_method_index) resolves to a different method than the owner
       is a synthetic-index collision (proxy methods all carried idx 0), never a retargeting: hook
       frameworks retarget through the entry point and their backups keep name and signature */
    if (impl && owner && (strcmp(impl->name, owner->name) || strcmp(impl->sig, owner->sig))) impl = NULL;
    if (!impl) impl = owner;
    if (owner && impl) {
        owner->art_impl = impl;
        owner->art_dc = h->declaring_class;
        owner->art_idx = h->dex_method_index;
    }
    return impl;
}

dvm_method *tl_art_method_from_header(void *p)
{
    if (!tl_art_is_method_header(p)) return NULL;
    return tl_art_resolve_header((tl_art_method *)p);
}
dvm_field *tl_art_field_from_header(void *p)
{
    if (!range_has(p, sizeof(tl_art_field), 3)) {
        static _Atomic int said;
        if (!atomic_exchange(&said, 1)) tl_log_line("art: field header %p is in no header range", p);
        return NULL;
    }
    tl_art_field *h = p;
    dvm_class *dc_cls = class_of_compressed(h->declaring_class);
    dvm_field *f = field_from_table(dc_cls, h);
    if (!f) f = field_by_idx(dc_cls, h->dex_field_index);
    if (!f) {
        static _Atomic int said;
        if (!atomic_exchange(&said, 1))
            tl_log_line("art: field header %p (class ref %u, dex index %u) resolves to no field",
                        p, h->declaring_class, h->dex_field_index);
    }
    return f;
}

bool tl_art_field_is_real(const dvm_field *f)
{
    if (!f || !f->cls || !f->name) return false;
    dvm_class *c = f->cls;
    return (f >= c->inf && f < c->inf + c->ninf) || (f >= c->sf && f < c->sf + c->nsf);
}

/* A hook framework's backup header is a copy in guest memory, in none of
 * our ranges. Resolve it only when the Executable carrying it agrees:
 * its declaringClass slot must be the mirror the copy's compressed
 * declaring_class expands to, and its dexMethodIndex slot the copy's
 * index. The page must be resident (mincore) before any byte is read. */
dvm_method *tl_art_method_from_copy(void *p, jobj *expect_mirror, uint32_t expect_idx)
{
    if (!p || ((uintptr_t)p & 7) || !expect_mirror) return NULL;
    long page = sysconf(_SC_PAGESIZE);
    if (page <= 0) page = 16384;
    uintptr_t base = (uintptr_t)p & ~(uintptr_t)(page - 1);
    char vec = 0;
    if (mincore((void *)base, (size_t)page, &vec) != 0 || !(vec & 1)) return NULL;
    tl_art_method copy;
    memcpy(&copy, p, sizeof(copy));
    if (copy.dex_method_index != expect_idx) return NULL;
    if (tl_expand(copy.declaring_class) != expect_mirror) return NULL;
    return method_by_idx(class_of_compressed(copy.declaring_class), copy.dex_method_index);
}

/* ------------------------------------------------------------ registration */

void tl_art_register_native(tl_art_method *h, void *fn)
{
    if (!h || !tl_art_is_method_header(h)) return;
    h->data = fn;
    h->entry = (void *)tl_quick_jni_bridge;
    dvm_method *impl = tl_art_resolve_header(h);
    if (impl && impl->art == h) {
        impl->jni = fn;
        impl->jni_looked = true;
        impl->jni_gen = tl_jni_natives_generation();
    }
}
void tl_art_unregister_native(tl_art_method *h)
{
    if (!h || !tl_art_is_method_header(h)) return;
    h->data = NULL;
    h->entry = (void *)tl_quick_jni_bridge;
    dvm_method *impl = tl_art_resolve_header(h);
    if (impl && impl->art == h) {
        impl->jni = NULL;
        impl->jni_looked = false;
    }
}

/* ------------------------------------------------------------ the quick bridges */

/* The bridge: entered with the quick ABI (x0 = ArtMethod*, x1.. args, x7 and
 * x19 = Thread*), it unpacks into jvalues and calls the interpreter's
 * dispatch, which reads the header again -- so a trampoline that lands here
 * runs the hooker method, and a backup header resolves to the original. */
void tl_quick_bridge_c(uint64_t *gp, uint64_t *stack_args);
void tl_quick_bridge_c(uint64_t *gp, uint64_t *stack_args)
{
    double *fp = (double *)(gp + 8);
    tl_art_method *h = (tl_art_method *)(uintptr_t)gp[0];
    dvm_method *impl = tl_art_is_method_header(h) ? tl_art_resolve_header(h) : NULL;
    void *backup = NULL;
    if (!impl && h && !((uintptr_t)h & 7)) {
        /* A hook framework's backup header: a copied ArtMethod outside our
           ranges, entered through the bridge entry it copied (Matrix
           JniHook's trampoline calls the backup's entry point with the
           backup in x0). Validate the copy against its own declaring class
           and dex index, then run the original implementation from the
           copy: dispatching through the live header would recurse into the
           hook, and rejecting the copy silently zeroes every hooked native
           (the work the native was to do never happens, and a Java caller
           waiting on its effects blocks for good). */
        long page = sysconf(_SC_PAGESIZE);
        if (page <= 0) page = 16384;
        uintptr_t base = (uintptr_t)h & ~(uintptr_t)(page - 1);
        char vec = 0;
        if (mincore((void *)base, (size_t)page, &vec) == 0 && (vec & 1)) {
            tl_art_method copy;
            memcpy(&copy, h, sizeof(copy));
            if (copy.entry == (void *)tl_quick_jni_bridge || copy.entry == (void *)tl_quick_interp_bridge) {
                jobj *mirror = tl_expand(copy.declaring_class);
                impl = mirror ? tl_art_method_from_copy(h, mirror, copy.dex_method_index) : NULL;
                if (impl) backup = h;
            }
        }
    }
    if (!impl) {
        /* name what was entered with, so a rejected header is identifiable
           from the log alone (entry/data/idx of the copy, when readable) */
        tl_art_method copy;
        bool readable = false;
        if (h && !((uintptr_t)h & 7)) {
            long page = sysconf(_SC_PAGESIZE);
            if (page <= 0) page = 16384;
            uintptr_t base = (uintptr_t)h & ~(uintptr_t)(page - 1);
            char vec = 0;
            if (mincore((void *)base, (size_t)page, &vec) == 0 && (vec & 1)) { memcpy(&copy, h, sizeof(copy)); readable = true; }
        }
        if (readable)
            tl_log_line("art: quick bridge entered with no method (header %p entry=%p data=%p idx=%u dc=%u)",
                        (void *)h, copy.entry, copy.data, copy.dex_method_index, copy.declaring_class);
        else
            tl_log_line("art: quick bridge entered with no method (header %p, unreadable)", (void *)h);
        gp[0] = 0;
        fp[0] = 0;
        return;
    }
    jvalue params[64];
    jobj *self = NULL;
    int gi = 1, fi = 0, si = 0;
    if (!(impl->flags & 8)) { self = tl_expand((uint32_t)gp[1]); gi = 2; }
    for (int i = 0; i < impl->nparams && i < 64; i++) {
        char k = impl->shorty[1 + i];
        params[i].j = 0;
        if (k == 'F' || k == 'D') {
            uint64_t bits;
            if (fi < 8) { union { double d; uint64_t u; } v = { .d = fp[fi++] }; bits = v.u; }
            else bits = stack_args[si++];
            if (k == 'F') params[i].i = (int32_t)(uint32_t)bits;
            else params[i].j = (int64_t)bits;
            continue;
        }
        uint64_t v = gi <= 6 ? gp[gi++] : stack_args[si++];
        switch (k) {
        case 'L': params[i].l = tl_expand((uint32_t)v); break;
        case 'J': params[i].j = (int64_t)v; break;
        case 'Z': params[i].z = (uint8_t)v; break;
        case 'B': params[i].b = (int8_t)v; break;
        case 'C': params[i].c = (uint16_t)v; break;
        case 'S': params[i].s = (int16_t)v; break;
        default: params[i].i = (int32_t)v; break;
        }
    }
    jvalue ret;
    ret.j = 0;
    bool ok;
    if (backup) {
        bool dvm_call_backup(dvm_method *, void *, jobj *, const jvalue *, jvalue *);
        static _Atomic int shown;
        if (atomic_fetch_add(&shown, 1) < 20)
            tl_log_line("art: quick bridge backup %s.%s%s -> original", impl->cls->name, impl->name, impl->sig);
        ok = dvm_call_backup(impl, backup, self, params, &ret);
    } else ok = dvm_call(impl, self, params, &ret);
    if (!ok) { gp[0] = 0; fp[0] = 0; return; }
    switch (impl->shorty[0]) {
    case 'F': { union { double d; uint64_t u; } v = { .u = (uint32_t)ret.i }; fp[0] = v.d; break; }
    case 'D': fp[0] = ret.d; break;
    case 'L': gp[0] = tl_compress(ret.l); break;
    case 'J': gp[0] = (uint64_t)ret.j; break;
    case 'V': gp[0] = 0; break;
    default: gp[0] = (uint32_t)ret.i; break;
    }
}

#if defined(__aarch64__)
__asm__(
    ".text\n.p2align 2\n"
    ".globl _tl_quick_interp_bridge\n_tl_quick_interp_bridge:\n"
    "  stp x29, x30, [sp, #-16]!\n"
    "  mov x29, sp\n"
    "  sub sp, sp, #192\n"
    "  stp x0, x1, [sp, #0]\n"
    "  stp x2, x3, [sp, #16]\n"
    "  stp x4, x5, [sp, #32]\n"
    "  stp x6, x7, [sp, #48]\n"
    "  stp d0, d1, [sp, #64]\n"
    "  stp d2, d3, [sp, #80]\n"
    "  stp d4, d5, [sp, #96]\n"
    "  stp d6, d7, [sp, #112]\n"
    "  str x19, [sp, #128]\n"
    "  mov x0, sp\n"
    "  add x1, x29, #16\n"
    "  bl _tl_quick_bridge_c\n"
    "  ldr x0, [sp, #0]\n"
    "  ldr d0, [sp, #64]\n"
    "  mov sp, x29\n"
    "  ldp x29, x30, [sp], #16\n"
    "  ret\n"
    ".globl _tl_quick_jni_bridge\n_tl_quick_jni_bridge:\n"
    "  b _tl_quick_interp_bridge\n");

/* A call out through a foreign entry point: x0-x7 and d0-d7 from the
 * arrays, the rest as 8-byte stack slots, x19 = the Thread stand-in.
 * Returns x0; d0 through dret. */
int64_t tl_quick_jcall(void *fn, const int64_t *gp, const double *fp, const int64_t *stk, uint64_t nstk, void *thread, double *dret);
__asm__(
    ".text\n.p2align 2\n.globl _tl_quick_jcall\n_tl_quick_jcall:\n"
    "  stp x29, x30, [sp, #-48]!\n"
    "  mov x29, sp\n"
    "  stp x19, x20, [sp, #16]\n"
    "  str x21, [sp, #32]\n"
    "  mov x19, x5\n"
    "  mov x20, x0\n"
    "  mov x21, x6\n"
    "  lsl x9, x4, #3\n"
    "  add x9, x9, #15\n"
    "  and x9, x9, #0xfffffffffffffff0\n"
    "  sub sp, sp, x9\n"
    "  mov x10, #0\n"
    "1:\n"
    "  cmp x10, x4\n"
    "  b.hs 2f\n"
    "  ldr x11, [x3, x10, lsl #3]\n"
    "  str x11, [sp, x10, lsl #3]\n"
    "  add x10, x10, #1\n"
    "  b 1b\n"
    "2:\n"
    "  ldp d0, d1, [x2]\n"
    "  ldp d2, d3, [x2, #16]\n"
    "  ldp d4, d5, [x2, #32]\n"
    "  ldp d6, d7, [x2, #48]\n"
    "  mov x9, x1\n"
    "  ldp x0, x1, [x9]\n"
    "  ldp x2, x3, [x9, #16]\n"
    "  ldp x4, x5, [x9, #32]\n"
    "  ldp x6, x7, [x9, #48]\n"
    "  blr x20\n"
    "  str d0, [x21]\n"
    "  mov sp, x29\n"
    "  ldp x19, x20, [sp, #16]\n"
    "  ldr x21, [sp, #32]\n"
    "  ldp x29, x30, [sp], #48\n"
    "  ret\n");
#else
char tl_quick_interp_bridge[1];
char tl_quick_jni_bridge[1];
#endif

bool tl_quick_call(void *entry, tl_art_method *h, dvm_method *m, jobj *self, const jvalue *params, jvalue *ret)
{
#if !defined(__aarch64__)
    (void)entry; (void)h;
    return dvm_call(m, self, params, ret);
#else
    /* A foreign entry (a hook framework's trampoline) that re-enters this
       same (header, entry) dispatch on this thread without unwinding is a
       cycle -- trampoline -> bridge -> live header -> trampoline -- and
       would recurse until the stack gives out. Legitimate recursion through
       the same hooked native (native -> Java -> same native) nests a few
       deep at most in practice; past four active frames of the same pair,
       run the original implementation straight from the header's data slot
       (the hook loses one sample, the call still happens) and say so. */
    static _Thread_local struct { void *h, *entry; } t_active[16];
    static _Thread_local int t_nactive;
    int same = 0;
    for (int i = 0; i < t_nactive; i++) if (t_active[i].h == (void *)h && t_active[i].entry == entry) same++;
    if (same >= 4) {
        bool dvm_call_backup(dvm_method *, void *, jobj *, const jvalue *, jvalue *);
        tl_log_line("art: quick dispatch cycle on %s.%s%s via %p (%d deep); running the original directly",
                    m->cls->name, m->name, m->sig, entry, same);
        return dvm_call_backup(m, h, self, params, ret);
    }
    bool tracked = t_nactive < 16;
    if (tracked) { t_active[t_nactive].h = (void *)h; t_active[t_nactive].entry = entry; t_nactive++; }
    int64_t gp[8];
    double fp[8];
    int64_t stk[256];
    memset(gp, 0, sizeof(gp));
    memset(fp, 0, sizeof(fp));
    gp[0] = (int64_t)(uintptr_t)h;
    int gi = 1, fi = 0, si = 0;
    if (!(m->flags & 8)) { gp[1] = tl_compress(self); gi = 2; }
    for (int i = 0; i < m->nparams; i++) {
        char k = m->shorty[1 + i];
        if (k == 'F' || k == 'D') {
            union { double d; uint64_t u; } v;
            v.u = k == 'F' ? (uint32_t)params[i].i : (uint64_t)params[i].j;
            if (fi < 8) fp[fi++] = v.d;
            else if (si < 256) stk[si++] = (int64_t)v.u;
            continue;
        }
        int64_t v;
        switch (k) {
        case 'L': v = tl_compress(params[i].l); break;
        case 'J': v = params[i].j; break;
        case 'Z': v = params[i].z; break;
        case 'B': v = params[i].b; break;
        case 'C': v = params[i].c; break;
        case 'S': v = params[i].s; break;
        default: v = params[i].i; break;
        }
        if (gi <= 6) gp[gi++] = v;
        else if (si < 256) stk[si++] = v;
    }
    gp[7] = (int64_t)(uintptr_t)tl_art_thread();
    double dr = 0;
    /* name the trampoline call for the stall watchdog: a thread stuck inside
       guest hook code was previously invisible to it (only direct native
       calls published markers) */
    void tl_stall_push(const char *); void tl_stall_pop(void); void tl_stall_set_fn(void *);
    char stall_label[512];
    snprintf(stall_label, sizeof(stall_label), "quick %s.%s%s", m->cls->name, m->name, m->sig);
    tl_stall_push(stall_label);
    tl_stall_set_fn(entry);
    int64_t r = tl_quick_jcall(entry, gp, fp, stk, (uint64_t)si, tl_art_thread(), &dr);
    tl_stall_pop();
    if (tracked) t_nactive--;
    if (tl_jni_pending()) return false;
    ret->j = 0;
    switch (m->shorty[0]) {
    case 'F': { union { double d; uint64_t u; } v = { .d = dr }; ret->i = (int32_t)(uint32_t)v.u; break; }
    case 'D': ret->j = (int64_t)(union { double d; uint64_t u; }){ .d = dr }.u; break;
    case 'L': ret->l = tl_expand((uint32_t)r); break;
    case 'J': ret->j = r; break;
    case 'V': break;
    case 'Z': ret->z = (uint8_t)r; break;
    case 'B': ret->i = (int8_t)r; break;
    case 'C': ret->i = (uint16_t)r; break;
    case 'S': ret->i = (int16_t)r; break;
    default: ret->i = (int32_t)r; break;
    }
    return true;
#endif
}

/* ------------------------------------------------------------ libart's implementations */

/* libc++ std::string, as guest code lays it out: 24 bytes; short form has
 * size<<1 in the first byte and the text after it, long form a capacity
 * with its low bit set, a size, and a heap pointer. */
static void cxx_string_set(void *s, const char *text)
{
    size_t n = strlen(text);
    uint8_t *b = s;
    memset(b, 0, 24);
    if (n < 23) {
        b[0] = (uint8_t)(n << 1);
        memcpy(b + 1, text, n);
    } else {
        char *p = malloc(n + 1);
        memcpy(p, text, n + 1);
        uint64_t cap = (uint64_t)(n + 1) | 1, sz = n;
        memcpy(b, &cap, 8);
        memcpy(b + 8, &sz, 8);
        memcpy(b + 16, &p, 8);
    }
}
static const char *cxx_string_cstr(void *s)
{
    uint8_t *b = s;
    if (b[0] & 1) { char *p; memcpy(&p, b + 16, 8); return p; }
    return (const char *)(b + 1);
}

static dvm_class *class_of_this(uint64_t v) { return class_of_compressed((uint32_t)v); }

static const char *art_get_method_shorty(void *env, void *mid)
{
    (void)env;
    if (tl_art_is_method_header(mid)) {
        dvm_method *m = tl_art_resolve_header((tl_art_method *)mid);
        if (m) return m->shorty;
    }
    /* a jmethodID: tl_jmeth carries the kinds */
    tl_jmeth *jm = mid;
    if (!jm) return "V";
    static _Thread_local char buf[64];
    buf[0] = jm->retk;
    size_t n = strlen(jm->argk);
    if (n > 60) n = 60;
    memcpy(buf + 1, jm->argk, n);
    buf[1 + n] = 0;
    return buf;
}

static const char *art_class_get_descriptor(uint64_t self, void *storage)
{
    dvm_class *c = class_of_this(self);
    char desc[1024];
    if (!c) { cxx_string_set(storage, "Ljava/lang/Object;"); return cxx_string_cstr(storage); }
    const char *n = c->name;
    if (n[0] == '[') snprintf(desc, sizeof(desc), "%s", n);
    else {
        size_t l = strlen(n);
        const char *at = strchr(n, '@');
        if (at) l = (size_t)(at - n);
        snprintf(desc, sizeof(desc), "L%.*s;", (int)l, n);
    }
    cxx_string_set(storage, desc);
    return cxx_string_cstr(storage);
}

static void *art_class_get_class_def(uint64_t self) { return class_of_this(self); }

static void class_status_apply(dvm_class *c, int32_t status)
{
    if (!c) return;
    if (status >= 7) dvm_ensure_init(c);
    if (status >= 9) tl_art_mark_visibly_initialized(c);
}
static void art_class_set_status(uint64_t self, int32_t status) { class_status_apply(class_of_this(self), status); }
static void art_class_set_status_handle(uint64_t self, const uint32_t *handle, int32_t status)
{
    (void)self;
    class_status_apply(handle ? class_of_compressed(*handle) : NULL, status);
}

static void art_fixup_static_trampolines(void *a, void *b, void *c) { (void)a; (void)b; (void)c; }

static void art_register_native_classlinker(void *self, void *thread, tl_art_method *h, void *fn)
{
    (void)self; (void)thread;
    tl_art_register_native(h, fn);
}
static void art_register_native_method(tl_art_method *h, void *fn) { tl_art_register_native(h, fn); }
static void art_register_native_method_fast(tl_art_method *h, void *fn, bool fast) { (void)fast; tl_art_register_native(h, fn); }
static void art_register_native_mirror(tl_art_method *h, void *thread, void *fn, bool fast)
{
    (void)thread; (void)fast;
    tl_art_register_native(h, fn);
}
static void art_unregister_native_classlinker(void *self, void *thread, tl_art_method *h)
{
    (void)self; (void)thread;
    tl_art_unregister_native(h);
}
static void art_unregister_native_method(tl_art_method *h) { tl_art_unregister_native(h); }
static void art_unregister_native_mirror(tl_art_method *h, void *thread) { (void)thread; tl_art_unregister_native(h); }

/* ThreadList::SuspendAll/ResumeAll (crash/ANR monitors resolve these by
   name through art_sym-style lookup; missing symbols made NPTH's thread
   dump give up). There is no stop-the-world here -- guest threads are
   host threads the monitor reads unsuspended, as its signal-attack
   fallback already does -- so these report the suspend as done. */
static void art_threadlist_suspend_all(void *self, const char *cause) { (void)self; (void)cause; }
static void art_threadlist_resume_all(void *self) { (void)self; }
static void *art_scoped_suspend_all_ctor(void *self, const char *cause, bool long_suspend)
{
    (void)cause; (void)long_suspend;
    return self;
}
static void art_scoped_suspend_all_dtor(void *self) { (void)self; }
static void *art_scoped_gc_ctor(void *self, void *thread, int cause, int collector)
{
    (void)thread; (void)cause; (void)collector;
    return self;
}
static void art_scoped_gc_dtor(void *self) { (void)self; }

/* std::string comes back through x8 (the C++ sret convention), so these
 * return a 24-byte struct by value: the compiler then puts the result
 * pointer in x8 and the method in x0, exactly as the guest expects. */
typedef struct { char b[24]; } cxx_string;
static cxx_string pretty_of(tl_art_method *h)
{
    cxx_string s;
    dvm_method *m = tl_art_is_method_header(h) ? tl_art_resolve_header(h) : NULL;
    char buf[1200];
    if (m) {
        char cls[512];
        snprintf(cls, sizeof(cls), "%s", m->cls->name);
        char *at = strchr(cls, '@');
        if (at) *at = 0;
        for (char *p = cls; *p; p++) if (*p == '/') *p = '.';
        snprintf(buf, sizeof(buf), "%s.%s%s", cls, m->name, m->sig);
    } else snprintf(buf, sizeof(buf), "<unknown method>");
    cxx_string_set(&s, buf);
    return s;
}
static cxx_string art_pretty_method(tl_art_method *h) { return pretty_of(h); }
static cxx_string art_pretty_method_sig(tl_art_method *h, bool with_sig) { (void)with_sig; return pretty_of(h); }

typedef struct { void *vptr; uint32_t class_; uint32_t pad; int64_t counter; } visibly_callback;
static visibly_callback g_visibly_cb;

static void art_mark_visibly_initialized(void *cb, void *thread, uint32_t cls)
{
    (void)cb; (void)thread; (void)cls;
}
static void art_mark_visibly_initialized2(void *cb, uint32_t cls) { (void)cb; (void)cls; }
static int64_t art_adjust_visibility_counter(void *cb, void *thread, int64_t delta)
{
    (void)thread;
    visibly_callback *v = cb ? cb : &g_visibly_cb;
    int64_t old = v->counter;
    v->counter += delta;
    return old;
}

static void art_set_entry_points_to_interpreter(tl_art_method *h)
{
    if (h && tl_art_is_method_header(h)) h->entry = (void *)tl_quick_interp_bridge;
}
static void art_mark_visibly_thread(void *cb, void *thread) { (void)cb; (void)thread; }
static bool art_should_use_interpreter_cl(void *self, tl_art_method *h, const void *code);
static bool art_should_use_interpreter(tl_art_method *h)
{
    return h && tl_art_is_method_header(h) && h->entry == (void *)tl_quick_interp_bridge;
}
static bool art_should_use_interpreter_cl(void *self, tl_art_method *h, const void *code)
{
    (void)self; (void)code;
    return art_should_use_interpreter(h);
}
static void art_instrumentation_initialize(void *self, tl_art_method *h, void *code)
{
    (void)self;
    if (h && tl_art_is_method_header(h) && code) h->entry = code;
}
static void art_instrumentation_reinitialize(void *self, tl_art_method *h)
{
    (void)self;
    art_set_entry_points_to_interpreter(h);
}
static void art_instrumentation_update(void *self, tl_art_method *h)
{
    (void)self;
    art_set_entry_points_to_interpreter(h);
}
static void *art_instrumentation_get_optimized_code(void *self, tl_art_method *h)
{
    (void)self;
    if (!h || !tl_art_is_method_header(h)) return NULL;
    return h->entry == (void *)tl_quick_interp_bridge ? NULL : h->entry;
}
static void *art_jit_noop(void *a, void *b, void *c, void *d) { (void)a; (void)b; (void)c; (void)d; return NULL; }

/* art::DexFile as guest code reads it (1.0.32): vtable@0,
   begin_@8, size_@16, header_@24. The old stub put base@0 and
   size@8, so a shell reading begin_ got the size as a pointer.
   Opening also indexes the dex for real: a packer shell's
   decrypted payload must define its classes. */
bool tl_dvm_add_dex_bytes(const uint8_t *b, size_t size, const char *label);
static void *art_dexfile_wrap(const uint8_t *base, size_t size, const char *what)
{
    if (!base || size < 0x70 || memcmp(base, "dex\n", 4)) {
        tl_log_line("art: %s refused a non-dex image", what);
        return NULL;
    }
    tl_dvm_add_dex_bytes(base, size, what);
    uint8_t *s = calloc(1, 512);
    if (!s) return NULL;
    memcpy(s + 8, &base, 8);
    memcpy(s + 16, &size, 8);
    memcpy(s + 24, &base, 8);
    return s;
}
static void *art_dexfile_open_memory(const uint8_t *base, size_t size, void *a, uint32_t b, void *c, void *d)
{
    (void)a; (void)b; (void)c; (void)d;
    return art_dexfile_wrap(base, size, "DexFile::OpenMemory");
}
/* DexFile::Open(base, size, location, checksum, oat, verify, error) */
static void *art_dexfile_open(const uint8_t *base, size_t size, void *a, uint32_t b, void *c, int verify, void *err)
{
    (void)a; (void)b; (void)c; (void)verify; (void)err;
    return art_dexfile_wrap(base, size, "DexFile::Open");
}
/* DexFile::OpenCommon(..., verify, verify_result): report success. */
static void *art_dexfile_open_common(const uint8_t *base, size_t size, void *a, uint32_t b, void *c, int v1, int v2, void *err, void *vresult)
{
    (void)a; (void)b; (void)c; (void)v1; (void)v2; (void)err;
    void *r = art_dexfile_wrap(base, size, "DexFile::OpenCommon");
    if (vresult) *(int32_t *)vresult = r ? 1 : 2;   /* kVerifySucceeded / kVerifyFailed */
    return r;
}
/* DexFileLoader::Open / ArtDexFileLoader::Open (const methods: the
   loader is x0, base x1, size x2; the rest is location/checksum/
   oat/verify/error/container words we do not need). */
static void *art_dexloader_open(void *self, const uint8_t *base, size_t size, void *a, uint32_t b, void *c, int v1, int v2, void *err, void *container)
{
    (void)self; (void)a; (void)b; (void)c; (void)v1; (void)v2; (void)err; (void)container;
    return art_dexfile_wrap(base, size, "DexFileLoader::Open");
}
/* DexFileLoader::OpenCommon(shared_ptr container, base, data, size, ...) */
static void *art_dexloader_open_common_shared(void *sp0, void *sp1, const uint8_t *base, const uint8_t *data, size_t size, void *a, void *opt, void *c, int v1, int v2, void *err, void *ecode)
{
    (void)sp0; (void)sp1; (void)data; (void)a; (void)opt; (void)c; (void)v1; (void)v2; (void)err;
    void *r = art_dexfile_wrap(base, size, "DexFileLoader::OpenCommon");
    if (ecode) *(int32_t *)ecode = r ? 0 : 1;
    return r;
}
/* DexFileLoader::OpenCommon(base, data, size, ...) */
static void *art_dexloader_open_common(const uint8_t *base, const uint8_t *data, size_t size, void *a, uint32_t b, void *c, int v1, int v2, void *err, void *container, void *vresult)
{
    (void)data; (void)a; (void)b; (void)c; (void)v1; (void)v2; (void)err; (void)container;
    void *r = art_dexfile_wrap(base, size, "DexFileLoader::OpenCommon");
    if (vresult) *(int32_t *)vresult = r ? 1 : 2;
    return r;
}
static int art_dbg_is_debugger_active(void) { return 0; }
/* JavaVMExt::VisitRoots: shells scan the roots for classes (a packer
   shell looks for its own Application/ClassLoader this way). Visit
   every materialised class mirror as a class-linker root: the slot
   holds the mirror's compressed reference, the same form ArtMethod
   headers carry and our mirror HLE (GetDescriptor and friends)
   accepts back. RootVisitor's first vtable slot is VisitRoot
   (ObjPtr<Object>* root, const RootInfo& info). */
typedef void (*root_visit_fn)(void *visitor, uint32_t *root, const void *info);
struct visit_ctx { root_visit_fn fn; void *visitor; int n; };
static void visit_one_mirror(jobj *mirror, void *user)
{
    struct visit_ctx *ctx = user;
    uint32_t slot = tl_compress(mirror);
    if (!slot) return;
    /* RootInfo: type first (kRootClassLinkerClasses), the rest zeroed */
    static const uint32_t info[16] = { 15 };
    ctx->fn(ctx->visitor, &slot, info);
    ctx->n++;
}
static void art_vmext_visit_roots(void *self, void *visitor)
{
    (void)self;
    if (!visitor) return;
    void **vtable = *(void ***)visitor;
    if (!vtable || !vtable[0]) return;
    struct visit_ctx ctx = { (root_visit_fn)vtable[0], visitor, 0 };
    tl_jni_visit_class_mirrors(visit_one_mirror, &ctx);
    tl_log_line("art: JavaVMExt::VisitRoots visited %d class roots", ctx.n);
}
/* dexFindClass(const DexFile*, const char* descriptor): the
   class_def_item for the descriptor in our wrapped dex, or NULL. */
static void *art_dex_find_class(const uint8_t *dexfile, const char *desc)
{
    if (!dexfile || !desc) return NULL;
    const uint8_t *base;
    memcpy(&base, dexfile + 8, 8);
    if (!base || memcmp(base, "dex\n", 4)) return NULL;
    uint32_t nstr, str_off, ntype, type_off, ncls, cls_off;
    memcpy(&nstr, base + 0x38, 4); memcpy(&str_off, base + 0x3c, 4);
    memcpy(&ntype, base + 0x40, 4); memcpy(&type_off, base + 0x44, 4);
    memcpy(&ncls, base + 0x60, 4); memcpy(&cls_off, base + 0x64, 4);
    (void)nstr; (void)str_off;
    for (uint32_t i = 0; i < ncls; i++) {
        uint32_t type_idx;
        memcpy(&type_idx, base + cls_off + 32 * i, 4);
        if (type_idx >= ntype) continue;
        uint32_t desc_off;
        memcpy(&desc_off, base + type_off + 4 * type_idx, 4);
        /* string_data: uleb128 length, then MUTF-8 */
        const uint8_t *p = base + str_off + desc_off;
        uint32_t len = 0; int shift = 0;
        while (shift < 35) { uint8_t ch = *p++; len |= (uint32_t)(ch & 0x7f) << shift; shift += 7; if (!(ch & 0x80)) break; }
        if (strlen(desc) == len && !memcmp(p, desc, len)) return (void *)(base + cls_off + 32 * i);
    }
    return NULL;
}
static void art_dexfile_set_trusted(void *env, void *cls, void *dexfile) { (void)env; (void)cls; (void)dexfile; }
static uint32_t art_encode_generic_id(void *thread, tl_art_method *h) { (void)thread; (void)h; return 0; }
static void art_throw_invocation_time_error(tl_art_method *h)
{
    dvm_method *m = tl_art_is_method_header(h) ? tl_art_resolve_header(h) : NULL;
    if (m) dvm_throw("java/lang/AbstractMethodError", "%s.%s%s", m->cls->name, m->name, m->sig);
    else dvm_throw("java/lang/AbstractMethodError", "abstract method");
}

static void *g_runtime;
void *tl_art_runtime_slot;              /* Runtime::instance_'s storage, for the bionic table */
static void art_runtime_set_java_debuggable(void *self, bool b)
{
    if (self) ((uint32_t *)self)[0x40] = b ? 1 : 0;
}
static void art_runtime_set_debug_state(void *self, uint32_t v)
{
    if (self) ((uint32_t *)self)[0x41] = v;
}

static _Thread_local void *t_thread;
void *tl_art_thread(void)
{
    if (!t_thread) { t_thread = calloc(1, 4096); tl_thread_register_current(); }
    return t_thread;
}
void tl_art_thread_set_env(void *env)
{
    *(void **)((char *)tl_art_thread() + 0x10) = env;
}
static void *art_thread_current_from_gdb(void) { return tl_art_thread(); }

/* ------------------------------------------------------------ the symbol table */

typedef struct { const char *name; void *impl; bool is_data; } art_sym;
static const art_sym k_art_syms[] = {
    { "_ZN3art15GetMethodShortyEP7_JNIEnvP10_jmethodID", (void *)art_get_method_shorty, false },
    { "_ZN3artL15GetMethodShortyEP7_JNIEnvP10_jmethodID", (void *)art_get_method_shorty, false },
    { "_ZN3art6mirror5Class13GetDescriptorEPNSt3__112basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEE", (void *)art_class_get_descriptor, false },
    { "_ZN3art6mirror5Class11GetClassDefEv", (void *)art_class_get_class_def, false },
    { "_ZN3art6mirror5Class9SetStatusENS_11ClassStatusE", (void *)art_class_set_status, false },
    { "_ZN3art6mirror5Class9SetStatusENS1_6StatusEPNS_6ThreadE", (void *)art_class_set_status, false },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS_11ClassStatusE", (void *)art_class_set_status_handle, false },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS1_6StatusEPNS_6ThreadE", (void *)art_class_set_status_handle, false },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS_11ClassStatusEPNS_6ThreadE", (void *)art_class_set_status_handle, false },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_fixup_static_trampolines, false },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesEPNS_6ThreadENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_fixup_static_trampolines, false },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesEPNS_6mirror5ClassE", (void *)art_fixup_static_trampolines, false },
    { "_ZN3art11ClassLinker14RegisterNativeEPNS_6ThreadEPNS_9ArtMethodEPKv", (void *)art_register_native_classlinker, false },
    { "_ZN3art9ArtMethod14RegisterNativeEPKv", (void *)art_register_native_method, false },
    { "_ZN3art9ArtMethod14RegisterNativeEPKvb", (void *)art_register_native_method_fast, false },
    { "_ZN3art6mirror9ArtMethod14RegisterNativeEPNS_6ThreadEPKvb", (void *)art_register_native_mirror, false },
    { "_ZN3art11ClassLinker16UnregisterNativeEPNS_6ThreadEPNS_9ArtMethodE", (void *)art_unregister_native_classlinker, false },
    { "_ZN3art9ArtMethod16UnregisterNativeEv", (void *)art_unregister_native_method, false },
    { "_ZN3art6mirror9ArtMethod16UnregisterNativeEPNS_6ThreadE", (void *)art_unregister_native_mirror, false },
    { "_ZN3art10ThreadList10SuspendAllEv", (void *)art_threadlist_suspend_all, false },
    { "_ZN3art10ThreadList10SuspendAllEPKc", (void *)art_threadlist_suspend_all, false },
    { "_ZN3art10ThreadList10SuspendAllEPKcb", (void *)art_threadlist_suspend_all, false },
    { "_ZN3art10ThreadList9ResumeAllEv", (void *)art_threadlist_resume_all, false },
    { "_ZN3art16ScopedSuspendAllC1EPKcb", (void *)art_scoped_suspend_all_ctor, false },
    { "_ZN3art16ScopedSuspendAllC2EPKcb", (void *)art_scoped_suspend_all_ctor, false },
    { "_ZN3art16ScopedSuspendAllD1Ev", (void *)art_scoped_suspend_all_dtor, false },
    { "_ZN3art16ScopedSuspendAllD2Ev", (void *)art_scoped_suspend_all_dtor, false },
    { "_ZN3art2gc23ScopedGCCriticalSectionC1EPNS_6ThreadENS0_7GcCauseENS0_13CollectorTypeE", (void *)art_scoped_gc_ctor, false },
    { "_ZN3art2gc23ScopedGCCriticalSectionC2EPNS_6ThreadENS0_7GcCauseENS0_13CollectorTypeE", (void *)art_scoped_gc_ctor, false },
    { "_ZN3art2gc23ScopedGCCriticalSectionD1Ev", (void *)art_scoped_gc_dtor, false },
    { "_ZN3art2gc23ScopedGCCriticalSectionD2Ev", (void *)art_scoped_gc_dtor, false },
    { "_ZN3art9ArtMethod12PrettyMethodEb", (void *)art_pretty_method_sig, false },
    { "_ZN3art9ArtMethod12PrettyMethodEPS0_b", (void *)art_pretty_method, false },
    { "_ZN3art12PrettyMethodEPNS_9ArtMethodE", (void *)art_pretty_method, false },
    { "_ZN3art12PrettyMethodEPNS_9ArtMethodEb", (void *)art_pretty_method, false },
    { "_ZN3art12PrettyMethodEPNS_6mirror9ArtMethodE", (void *)art_pretty_method, false },
    { "_ZN3art12PrettyMethodEPNS_6mirror9ArtMethodEb", (void *)art_pretty_method, false },
    { "_ZN3art26VisiblyInitializedCallback23MarkVisiblyInitializedEPNS_6ThreadENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_mark_visibly_initialized, false },
    { "_ZN3art26VisiblyInitializedCallback23MarkVisiblyInitializedENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_mark_visibly_initialized2, false },
    { "_ZN3art26VisiblyInitializedCallback29AdjustThreadVisibilityCounterEPNS_6ThreadEl", (void *)art_adjust_visibility_counter, false },
    { "_ZN3art11ClassLinker26VisiblyInitializedCallback22MarkVisiblyInitializedEPNS_6ThreadE", (void *)art_mark_visibly_thread, false },
    { "_ZN3art11ClassLinker26VisiblyInitializedCallback29AdjustThreadVisibilityCounterEPNS_6ThreadEl", (void *)art_adjust_visibility_counter, false },
    { "_ZN3art9ArtMethod28SetEntryPointsToInterpreterEv", (void *)art_set_entry_points_to_interpreter, false },
    { "_ZN3art9ArtMethod31ShouldUseInterpreterEntrypointEPNS_9ArtMethodE", (void *)art_should_use_interpreter, false },
    { "_ZN3art11ClassLinker30ShouldUseInterpreterEntrypointEPNS_9ArtMethodEPKv", (void *)art_should_use_interpreter_cl, false },
    { "_ZN3art15instrumentation15Instrumentation21InitializeMethodsCodeEPNS_9ArtMethodEPKv", (void *)art_instrumentation_initialize, false },
    { "_ZN3art15instrumentation15Instrumentation23ReinitializeMethodsCodeEPNS_9ArtMethodE", (void *)art_instrumentation_reinitialize, false },
    { "_ZN3art15instrumentation15Instrumentation40UpdateMethodsCodeToInterpreterEntryPointEPNS_9ArtMethodE", (void *)art_instrumentation_update, false },
    { "_ZN3art15instrumentationL19GetOptimizedCodeForEPNS_9ArtMethodE", (void *)art_instrumentation_get_optimized_code, false },
    { "_ZN3art3jit12JitCodeCache12DoCollectionEPNS_6ThreadE", (void *)art_jit_noop, false },
    { "_ZN3art3jit12JitCodeCache19GarbageCollectCacheEPNS_6ThreadE", (void *)art_jit_noop, false },
    { "_ZN3art3jit12JitCodeCache18MoveObsoleteMethodEPNS_9ArtMethodES3_", (void *)art_jit_noop, false },
    { "_ZN3art3jit3Jit14AddCompileTaskEPNS_6ThreadEPNS_9ArtMethodENS_15CompilationKindEb", (void *)art_jit_noop, false },
    { "_ZN3art3jit3Jit27EnqueueOptimizedCompilationEPNS_9ArtMethodEPNS_6ThreadE", (void *)art_jit_noop, false },
    { "_ZN3art3Dbg9SuspendVMEv", (void *)art_jit_noop, false },
    { "_ZN3art3Dbg8ResumeVMEv", (void *)art_jit_noop, false },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPKNS_10OatDexFileEPS9_", (void *)art_dexfile_open_memory, false },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPKNS_7OatFileEPS9_", (void *)art_dexfile_open_memory, false },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPS9_", (void *)art_dexfile_open_memory, false },
    { "_ZN3art7DexFile4OpenEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbPS9_", (void *)art_dexfile_open, false },
    { "_ZN3art7DexFile10OpenCommonEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbbPS9_PNS0_12VerifyResultE", (void *)art_dexfile_open_common, false },
    { "_ZNK3art13DexFileLoader4OpenEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbbPS9_NS3_10unique_ptrINS_16DexFileContainerENS3_14default_deleteISH_EEEE", (void *)art_dexloader_open, false },
    { "_ZNK3art13DexFileLoader4OpenEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbbPS9_", (void *)art_dexloader_open, false },
    { "_ZNK3art16ArtDexFileLoader4OpenEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbbPS9_", (void *)art_dexloader_open, false },
    { "_ZN3art13DexFileLoader10OpenCommonEPKhmS2_mRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPKNS_10OatDexFileEbbPS9_NS3_10unique_ptrINS_16DexFileContainerENS3_14default_deleteISH_EEEEPNS0_12VerifyResultE", (void *)art_dexloader_open_common, false },
    { "_ZN3art13DexFileLoader10OpenCommonENSt3__110shared_ptrINS_16DexFileContainerEEEPKhmRKNS1_12basic_stringIcNS1_11char_traitsIcEENS1_9allocatorIcEEEENS1_8optionalIjEEPKNS_10OatDexFileEbbPSC_PNS_22DexFileLoaderErrorCodeE", (void *)art_dexloader_open_common_shared, false },
    { "_ZN3art3Dbg16IsDebuggerActiveEv", (void *)art_dbg_is_debugger_active, false },
    { "_Z25dvmDbgIsDebuggerConnectedv", (void *)art_dbg_is_debugger_active, false },
    { "_ZN3art9JavaVMExt10VisitRootsEPNS_11RootVisitorE", (void *)art_vmext_visit_roots, false },
    { "_Z12dexFindClassPK7DexFilePKc", (void *)art_dex_find_class, false },
    { "_ZN3art3Dbg15gDebuggerActiveE", NULL, true },
    { "Java_dalvik_system_DexFile_setTrusted", (void *)art_dexfile_set_trusted, false },
    { "_ZN3artL18DexFile_setTrustedEP7_JNIEnvP7_jclassP8_jobject", (void *)art_dexfile_set_trusted, false },
    { "_ZN3art3jni12JniIdManager15EncodeGenericIdINS_9ArtMethodEEEmNS_16ReflectiveHandleIT_EE", (void *)art_encode_generic_id, false },
    { "_ZN3art9ArtMethod24ThrowInvocationTimeErrorEv", (void *)art_throw_invocation_time_error, false },
    { "_ZN3art6Thread14CurrentFromGdbEv", (void *)art_thread_current_from_gdb, false },
    { "_ZN3art7Runtime17SetJavaDebuggableEb", (void *)art_runtime_set_java_debuggable, false },
    { "_ZN3art7Runtime20SetRuntimeDebugStateENS0_17RuntimeDebugStateE", (void *)art_runtime_set_debug_state, false },
    { "_ZN3art7Runtime9instance_E", NULL, true },
};
#define N_ART_SYMS (sizeof(k_art_syms) / sizeof(k_art_syms[0]))

#include "husk-tl-bionic.h"
const tl_bionic_entry tl_tab_art[] = {
    { "_ZN3art15GetMethodShortyEP7_JNIEnvP10_jmethodID", (void *)art_get_method_shorty },
    { "_ZN3artL15GetMethodShortyEP7_JNIEnvP10_jmethodID", (void *)art_get_method_shorty },
    { "_ZN3art6mirror5Class13GetDescriptorEPNSt3__112basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEE", (void *)art_class_get_descriptor },
    { "_ZN3art6mirror5Class11GetClassDefEv", (void *)art_class_get_class_def },
    { "_ZN3art6mirror5Class9SetStatusENS_11ClassStatusE", (void *)art_class_set_status },
    { "_ZN3art6mirror5Class9SetStatusENS1_6StatusEPNS_6ThreadE", (void *)art_class_set_status },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS_11ClassStatusE", (void *)art_class_set_status_handle },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS1_6StatusEPNS_6ThreadE", (void *)art_class_set_status_handle },
    { "_ZN3art6mirror5Class9SetStatusENS_6HandleIS1_EENS_11ClassStatusEPNS_6ThreadE", (void *)art_class_set_status_handle },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_fixup_static_trampolines },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesEPNS_6ThreadENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_fixup_static_trampolines },
    { "_ZN3art11ClassLinker22FixupStaticTrampolinesEPNS_6mirror5ClassE", (void *)art_fixup_static_trampolines },
    { "_ZN3art11ClassLinker14RegisterNativeEPNS_6ThreadEPNS_9ArtMethodEPKv", (void *)art_register_native_classlinker },
    { "_ZN3art9ArtMethod14RegisterNativeEPKv", (void *)art_register_native_method },
    { "_ZN3art9ArtMethod14RegisterNativeEPKvb", (void *)art_register_native_method_fast },
    { "_ZN3art6mirror9ArtMethod14RegisterNativeEPNS_6ThreadEPKvb", (void *)art_register_native_mirror },
    { "_ZN3art11ClassLinker16UnregisterNativeEPNS_6ThreadEPNS_9ArtMethodE", (void *)art_unregister_native_classlinker },
    { "_ZN3art9ArtMethod16UnregisterNativeEv", (void *)art_unregister_native_method },
    { "_ZN3art6mirror9ArtMethod16UnregisterNativeEPNS_6ThreadE", (void *)art_unregister_native_mirror },
    { "_ZN3art10ThreadList10SuspendAllEv", (void *)art_threadlist_suspend_all },
    { "_ZN3art10ThreadList10SuspendAllEPKc", (void *)art_threadlist_suspend_all },
    { "_ZN3art10ThreadList10SuspendAllEPKcb", (void *)art_threadlist_suspend_all },
    { "_ZN3art10ThreadList9ResumeAllEv", (void *)art_threadlist_resume_all },
    { "_ZN3art16ScopedSuspendAllC1EPKcb", (void *)art_scoped_suspend_all_ctor },
    { "_ZN3art16ScopedSuspendAllC2EPKcb", (void *)art_scoped_suspend_all_ctor },
    { "_ZN3art16ScopedSuspendAllD1Ev", (void *)art_scoped_suspend_all_dtor },
    { "_ZN3art16ScopedSuspendAllD2Ev", (void *)art_scoped_suspend_all_dtor },
    { "_ZN3art2gc23ScopedGCCriticalSectionC1EPNS_6ThreadENS0_7GcCauseENS0_13CollectorTypeE", (void *)art_scoped_gc_ctor },
    { "_ZN3art2gc23ScopedGCCriticalSectionC2EPNS_6ThreadENS0_7GcCauseENS0_13CollectorTypeE", (void *)art_scoped_gc_ctor },
    { "_ZN3art2gc23ScopedGCCriticalSectionD1Ev", (void *)art_scoped_gc_dtor },
    { "_ZN3art2gc23ScopedGCCriticalSectionD2Ev", (void *)art_scoped_gc_dtor },
    { "_ZN3art9ArtMethod12PrettyMethodEb", (void *)art_pretty_method_sig },
    { "_ZN3art9ArtMethod12PrettyMethodEPS0_b", (void *)art_pretty_method },
    { "_ZN3art12PrettyMethodEPNS_9ArtMethodE", (void *)art_pretty_method },
    { "_ZN3art12PrettyMethodEPNS_9ArtMethodEb", (void *)art_pretty_method },
    { "_ZN3art12PrettyMethodEPNS_6mirror9ArtMethodE", (void *)art_pretty_method },
    { "_ZN3art12PrettyMethodEPNS_6mirror9ArtMethodEb", (void *)art_pretty_method },
    { "_ZN3art26VisiblyInitializedCallback23MarkVisiblyInitializedEPNS_6ThreadENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_mark_visibly_initialized },
    { "_ZN3art26VisiblyInitializedCallback23MarkVisiblyInitializedENS_6ObjPtrINS_6mirror5ClassEEE", (void *)art_mark_visibly_initialized2 },
    { "_ZN3art26VisiblyInitializedCallback29AdjustThreadVisibilityCounterEPNS_6ThreadEl", (void *)art_adjust_visibility_counter },
    { "_ZN3art11ClassLinker26VisiblyInitializedCallback22MarkVisiblyInitializedEPNS_6ThreadE", (void *)art_mark_visibly_thread },
    { "_ZN3art11ClassLinker26VisiblyInitializedCallback29AdjustThreadVisibilityCounterEPNS_6ThreadEl", (void *)art_adjust_visibility_counter },
    { "_ZN3art9ArtMethod28SetEntryPointsToInterpreterEv", (void *)art_set_entry_points_to_interpreter },
    { "_ZN3art9ArtMethod31ShouldUseInterpreterEntrypointEPNS_9ArtMethodE", (void *)art_should_use_interpreter },
    { "_ZN3art11ClassLinker30ShouldUseInterpreterEntrypointEPNS_9ArtMethodEPKv", (void *)art_should_use_interpreter_cl },
    { "_ZN3art15instrumentation15Instrumentation21InitializeMethodsCodeEPNS_9ArtMethodEPKv", (void *)art_instrumentation_initialize },
    { "_ZN3art15instrumentation15Instrumentation23ReinitializeMethodsCodeEPNS_9ArtMethodE", (void *)art_instrumentation_reinitialize },
    { "_ZN3art15instrumentation15Instrumentation40UpdateMethodsCodeToInterpreterEntryPointEPNS_9ArtMethodE", (void *)art_instrumentation_update },
    { "_ZN3art15instrumentationL19GetOptimizedCodeForEPNS_9ArtMethodE", (void *)art_instrumentation_get_optimized_code },
    { "_ZN3art3jit12JitCodeCache12DoCollectionEPNS_6ThreadE", (void *)art_jit_noop },
    { "_ZN3art3jit12JitCodeCache19GarbageCollectCacheEPNS_6ThreadE", (void *)art_jit_noop },
    { "_ZN3art3jit12JitCodeCache18MoveObsoleteMethodEPNS_9ArtMethodES3_", (void *)art_jit_noop },
    { "_ZN3art3jit3Jit14AddCompileTaskEPNS_6ThreadEPNS_9ArtMethodENS_15CompilationKindEb", (void *)art_jit_noop },
    { "_ZN3art3jit3Jit27EnqueueOptimizedCompilationEPNS_9ArtMethodEPNS_6ThreadE", (void *)art_jit_noop },
    { "_ZN3art3Dbg9SuspendVMEv", (void *)art_jit_noop },
    { "_ZN3art3Dbg8ResumeVMEv", (void *)art_jit_noop },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPKNS_10OatDexFileEPS9_", (void *)art_dexfile_open_memory },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPKNS_7OatFileEPS9_", (void *)art_dexfile_open_memory },
    { "_ZN3art7DexFile10OpenMemoryEPKhmRKNSt3__112basic_stringIcNS3_11char_traitsIcEENS3_9allocatorIcEEEEjPNS_6MemMapEPS9_", (void *)art_dexfile_open_memory },
    { "Java_dalvik_system_DexFile_setTrusted", (void *)art_dexfile_set_trusted },
    { "_ZN3artL18DexFile_setTrustedEP7_JNIEnvP7_jclassP8_jobject", (void *)art_dexfile_set_trusted },
    { "_ZN3art3jni12JniIdManager15EncodeGenericIdINS_9ArtMethodEEEmNS_16ReflectiveHandleIT_EE", (void *)art_encode_generic_id },
    { "_ZN3art9ArtMethod24ThrowInvocationTimeErrorEv", (void *)art_throw_invocation_time_error },
    { "_ZN3art6Thread14CurrentFromGdbEv", (void *)art_thread_current_from_gdb },
    { "_ZN3art7Runtime17SetJavaDebuggableEb", (void *)art_runtime_set_java_debuggable },
    { "_ZN3art7Runtime20SetRuntimeDebugStateENS0_17RuntimeDebugStateE", (void *)art_runtime_set_debug_state },
    TL_END
};

/* ------------------------------------------------------------ libart.so, generated */

/* A minimal ELF64 shared object: one R-X load (headers, dynamic tables,
 * 16-byte stubs: ldr x16,[pc,#8]; br x16; .quad impl), one RW load (the
 * Runtime::instance_ slot), section headers and both hash tables, so
 * ElfImg-style parsers find every symbol and DobbyHook can patch a stub
 * exactly as it patches a real libart function. Impl addresses are baked
 * in per process, so the file is rewritten at every start. */

static uint32_t elf_hash(const char *s)
{
    uint32_t h = 0, g;
    while (*s) {
        h = (h << 4) + (uint8_t)*s++;
        g = h & 0xf0000000;
        if (g) h ^= g >> 24;
        h &= ~g;
    }
    return h;
}
static uint32_t gnu_hash(const char *s)
{
    uint32_t h = 5381;
    while (*s) h = h * 33 + (uint8_t)*s++;
    return h;
}

static void w16(uint8_t *b, size_t o, uint16_t v) { memcpy(b + o, &v, 2); }
static void w32(uint8_t *b, size_t o, uint32_t v) { memcpy(b + o, &v, 4); }
static void w64(uint8_t *b, size_t o, uint64_t v) { memcpy(b + o, &v, 8); }

#define TEXT_VADDR 0x10000u
#define DATA_VADDR 0x20000u

static bool art_write_artlib(const char *path, const char *soname)
{
    /* symbols sorted by GNU-hash bucket (the hash table requires it) */
    int order[N_ART_SYMS];
    for (size_t i = 0; i < N_ART_SYMS; i++) order[i] = (int)i;
    for (size_t i = 0; i < N_ART_SYMS; i++)
        for (size_t j = i + 1; j < N_ART_SYMS; j++)
            if (gnu_hash(k_art_syms[order[j]].name) % 64 < gnu_hash(k_art_syms[order[i]].name) % 64) {
                int t = order[i]; order[i] = order[j]; order[j] = t;
            }
    int nsym = (int)N_ART_SYMS + 1;                 /* + the null symbol */
    /* string table */
    size_t strsz = 1;
    for (size_t i = 0; i < N_ART_SYMS; i++) strsz += strlen(k_art_syms[i].name) + 1;
    strsz += strlen(soname) + 1;
    /* layout */
    size_t phoff = 64, phnum = 3;
    size_t dynoff = phoff + phnum * 56;
    size_t dynent = 8;
    size_t symoff = (dynoff + dynent * 16 + 7) & ~(size_t)7;
    size_t stroff = symoff + (size_t)nsym * 24;
    size_t hashoff = stroff + strsz;
    size_t hashsz = 4 * (2 + 64 + nsym);
    size_t gnuhashoff = hashoff + hashsz;
    size_t gnuhashsz = 16 + 16 + 4 * 64 + 4 * (size_t)(nsym - 1);
    size_t textoff = TEXT_VADDR;
    size_t textsz = (size_t)N_ART_SYMS * 16;
    size_t dataoff = DATA_VADDR;
    size_t shstroff = dataoff + 0x100;
    static const char shstr[] = "\0.dynsym\0.dynstr\0.hash\0.gnu.hash\0.text\0.data\0.shstrtab\0";
    size_t shoff = shstroff + sizeof(shstr);
    shoff = (shoff + 7) & ~(size_t)7;
    size_t total = shoff + 8 * 64;
    uint8_t *b = calloc(1, total);
    if (!b) return false;
    /* ELF header */
    memcpy(b, "\x7f" "ELF", 4);
    b[4] = 2; b[5] = 1; b[6] = 1;
    w16(b, 16, 3);                                  /* ET_DYN */
    w16(b, 18, 183);                                /* EM_AARCH64 */
    w32(b, 20, 1);
    w64(b, 32, phoff);
    w64(b, 40, shoff);
    w16(b, 52, 64);
    w16(b, 54, 56);
    w16(b, 56, (uint16_t)phnum);
    w16(b, 58, 64);
    w16(b, 60, 8);
    w16(b, 62, 7);
    /* program headers */
    size_t p = phoff;
    w32(b, p, 1); w32(b, p + 4, 5); w64(b, p + 8, 0); w64(b, p + 16, 0); w64(b, p + 24, 0);
    w64(b, p + 32, textoff + textsz); w64(b, p + 40, textoff + textsz); w64(b, p + 48, 0x1000);
    p += 56;
    w32(b, p, 1); w32(b, p + 4, 6); w64(b, p + 8, dataoff); w64(b, p + 16, DATA_VADDR); w64(b, p + 24, DATA_VADDR);
    w64(b, p + 32, 0x100); w64(b, p + 40, 0x100); w64(b, p + 48, 0x1000);
    p += 56;
    w32(b, p, 2); w32(b, p + 4, 4); w64(b, p + 8, dynoff); w64(b, p + 16, dynoff); w64(b, p + 24, dynoff);
    w64(b, p + 32, dynent * 16); w64(b, p + 40, dynent * 16); w64(b, p + 48, 8);
    /* dynamic */
    size_t d = dynoff;
    struct { int64_t tag; uint64_t val; } dyns[] = {
        { 5, stroff }, { 10, strsz }, { 6, symoff }, { 11, 24 },
        { 4, hashoff }, { 0x6ffffef5, gnuhashoff }, { 14, 1 }, { 0, 0 },
    };
    /* SONAME string offset: after all symbol names */
    size_t soname_off = 1;
    for (size_t i = 0; i < N_ART_SYMS; i++) soname_off += strlen(k_art_syms[i].name) + 1;
    dyns[6].val = soname_off;
    for (size_t i = 0; i < dynent; i++) { w64(b, d, (uint64_t)dyns[i].tag); w64(b, d + 8, dyns[i].val); d += 16; }
    /* strings + symbols */
    size_t so = stroff + 1;
    uint32_t name_off[N_ART_SYMS];
    for (size_t i = 0; i < N_ART_SYMS; i++) {
        name_off[i] = (uint32_t)(so - stroff);
        size_t l = strlen(k_art_syms[i].name) + 1;
        memcpy(b + so, k_art_syms[i].name, l);
        so += l;
    }
    memcpy(b + so, soname, strlen(soname) + 1);
    for (int i = 0; i < (int)N_ART_SYMS; i++) {
        int s = order[i];
        size_t o = symoff + (size_t)(i + 1) * 24;
        w32(b, o, name_off[s]);
        b[o + 4] = k_art_syms[s].is_data ? 0x11 : 0x12;     /* GLOBAL OBJECT / FUNC */
        b[o + 5] = 0;
        w16(b, o + 6, k_art_syms[s].is_data ? 6 : 5);
        w64(b, o + 8, k_art_syms[s].is_data ? DATA_VADDR : TEXT_VADDR + (uint64_t)s * 16);
        w64(b, o + 16, k_art_syms[s].is_data ? 8 : 16);
    }
    /* SysV hash */
    w32(b, hashoff, 64);
    w32(b, hashoff + 4, (uint32_t)nsym);
    for (int i = 1; i < nsym; i++) {
        uint32_t bk = elf_hash(k_art_syms[order[i - 1]].name) % 64;
        w32(b, hashoff + 8 + (size_t)i * 4 + 64 * 4, *(uint32_t *)(b + hashoff + 8 + bk * 4));
        w32(b, hashoff + 8 + bk * 4, (uint32_t)i);
    }
    /* GNU hash */
    w32(b, gnuhashoff, 64);                         /* nbuckets */
    w32(b, gnuhashoff + 4, 1);                      /* symoffset */
    w32(b, gnuhashoff + 8, 2);                      /* bloom size (64-bit words) */
    w32(b, gnuhashoff + 12, 6);                     /* bloom shift */
    uint64_t bloom[2] = { 0, 0 };
    for (size_t i = 0; i < N_ART_SYMS; i++) {
        uint32_t h = gnu_hash(k_art_syms[i].name);
        bloom[(h / 64) % 2] |= 1ull << (h % 64);
        bloom[((h >> 6) / 64) % 2] |= 1ull << ((h >> 6) % 64);
    }
    w64(b, gnuhashoff + 16, bloom[0]);
    w64(b, gnuhashoff + 24, bloom[1]);
    size_t buckets = gnuhashoff + 32, chain = buckets + 64 * 4;
    for (int i = 0; i < (int)N_ART_SYMS; i++) {
        uint32_t h = gnu_hash(k_art_syms[order[i]].name);
        uint32_t bk = h % 64;
        if (!*(uint32_t *)(b + buckets + bk * 4)) w32(b, buckets + bk * 4, (uint32_t)(i + 1));
        uint32_t cv = h & ~1u;
        bool last = i + 1 >= (int)N_ART_SYMS || gnu_hash(k_art_syms[order[i + 1]].name) % 64 != bk;
        if (last) cv |= 1;
        w32(b, chain + (size_t)i * 4, cv);
    }
    /* stubs */
    for (size_t i = 0; i < N_ART_SYMS; i++) {
        size_t o = textoff + i * 16;
        w32(b, o, 0x58000050u);                     /* ldr x16, [pc, #8] */
        w32(b, o + 4, 0xd61f0200u);                 /* br x16 */
        w64(b, o + 8, (uint64_t)(uintptr_t)k_art_syms[i].impl);
    }
    /* data: Runtime::instance_ */
    w64(b, dataoff, (uint64_t)(uintptr_t)g_runtime);
    /* section headers */
    memcpy(b + shstroff, shstr, sizeof(shstr));
    struct { const char *name; uint32_t type; uint64_t flags, addr, off, size; uint32_t link, info; uint64_t align, entsize; } secs[] = {
        { "", 0, 0, 0, 0, 0, 0, 0, 0, 0 },
        { ".dynsym", 11, 2, symoff, symoff, (uint64_t)nsym * 24, 2, 1, 8, 24 },
        { ".dynstr", 3, 2, stroff, stroff, strsz, 0, 0, 1, 0 },
        { ".hash", 5, 2, hashoff, hashoff, hashsz, 1, 0, 8, 4 },
        { ".gnu.hash", 0x6ffffff6, 2, gnuhashoff, gnuhashoff, gnuhashsz, 1, 0, 8, 0 },
        { ".text", 1, 6, TEXT_VADDR, textoff, textsz, 0, 0, 16, 0 },
        { ".data", 1, 3, DATA_VADDR, dataoff, 0x100, 0, 0, 8, 0 },
        { ".shstrtab", 3, 0, 0, shstroff, sizeof(shstr), 0, 0, 1, 0 },
    };
    for (int i = 0; i < 8; i++) {
        size_t o = shoff + (size_t)i * 64;
        const char *nm = secs[i].name;
        size_t noff = 0;
        for (size_t k = 0; k < sizeof(shstr); k++) if (!strcmp(shstr + k, nm)) { noff = k; break; }
        w32(b, o, (uint32_t)noff);
        w32(b, o + 4, secs[i].type);
        w64(b, o + 8, secs[i].flags);
        w64(b, o + 16, secs[i].addr);
        w64(b, o + 24, secs[i].off);
        w64(b, o + 32, secs[i].size);
        w32(b, o + 40, secs[i].link);
        w32(b, o + 44, secs[i].info);
        w64(b, o + 48, secs[i].align);
        w64(b, o + 56, secs[i].entsize);
    }
    FILE *f = fopen(path, "wb");
    if (!f) { tl_log_line("art: fopen %s failed: %s", path, strerror(errno)); free(b); return false; }
    bool ok = fwrite(b, 1, total, f) == total;
    if (!ok) tl_log_line("art: fwrite %s failed: %s", path, strerror(errno));
    fclose(f);
    free(b);
    return ok;
}

static char g_libart_path[1024];
const char *tl_art_libart_host_path(void)
{
    if (!g_libart_path[0]) snprintf(g_libart_path, sizeof(g_libart_path), "%s/.husk-libart.so", tl_data_dir());
    return g_libart_path;
}
static char g_libdexfile_path[1024];
const char *tl_art_libdexfile_host_path(void)
{
    if (!g_libdexfile_path[0]) snprintf(g_libdexfile_path, sizeof(g_libdexfile_path), "%s/.husk-libdexfile.so", tl_data_dir());
    return g_libdexfile_path;
}

static void *g_stub_register_native, *g_stub_unregister_native, *g_stub_mark_visibly;
static tl_lib *g_libart;
static _Atomic int g_art_ready;

static void art_ensure_runtime(void)
{
    if (!g_runtime) {
        g_runtime = calloc(1, 8192);
        tl_art_runtime_slot = g_runtime;
    }
}

void tl_art_init(void)
{
    tl_arena_init();
    art_ensure_runtime();
    if (atomic_load(&g_art_ready)) return;
    mkdir(tl_data_dir(), 0755);
    if (!art_write_artlib(tl_art_libart_host_path(), "libart.so")) {
        /* the data dir write failed on device in 1.0.23 (no libart, hook frameworks saw no ART symbols):
           fall back to the process temp dir, and leave g_art_ready clear so a later call retries */
        const char *tmp = getenv("TMPDIR");
        if (!tmp || !tmp[0]) { tl_log_line("art: could not write libart.so"); return; }
        snprintf(g_libart_path, sizeof(g_libart_path), "%s/.husk-libart.so", tmp);
        snprintf(g_libdexfile_path, sizeof(g_libdexfile_path), "%s/.husk-libdexfile.so", tmp);
        if (!art_write_artlib(g_libart_path, "libart.so")) { tl_log_line("art: could not write libart.so"); return; }
    }
    /* libdexfile.so carries the same symbol table (1.0.32): shells
       dlopen it for the DexFileLoader family and abort when the
       dlopen fails. */
    if (!art_write_artlib(tl_art_libdexfile_host_path(), "libdexfile.so"))
        tl_log_line("art: could not write libdexfile.so");
    atomic_store(&g_art_ready, 1);
    /* The libart stub executes from the JIT dual mapping. When the
     * runtime is prepared ahead of the JIT claim the mapping is not
     * there yet -- but waiting passively for it deadlocks (1.0.29
     * device regression): tl_xmem_is_open only turns true inside
     * tl_xmem_open, whose callers are the library loader and this
     * load, so a passive wait parks the prepare thread for the full
     * bound, the runtime never becomes ready, and the app's main
     * thread never leaves its gate (MarcoTV/Cows stuck at the loading
     * overlay, frames=0, swap completed=1). Open actively instead:
     * tl_xmem_open fails fast before the claim lands and succeeds
     * after it, so retrying it is the wait -- bounded at 45 s, after
     * which the load proceeds and fails exactly as it did before
     * 1.0.29. */
    {
        bool tl_xmem_open(size_t, char *, size_t);
        bool tl_xmem_is_open(void);
        long tl_boot_elapsed_ms(void);
        void tl_stall_wait_begin(const char *);
        void tl_stall_wait_end(void);
        long waited_from = tl_boot_elapsed_ms();
        if (!tl_xmem_is_open()) tl_stall_wait_begin("jit mapping for libart");
        while (!tl_xmem_is_open() && tl_boot_elapsed_ms() - waited_from < 45000) {
            char err[160];
            if (tl_xmem_open(768u << 20, err, sizeof(err))) break;
            usleep(50000);
        }
        tl_stall_wait_end();
        if (tl_xmem_is_open() && tl_boot_elapsed_ms() - waited_from >= 100)
            tl_log_line("art: waited %ldms for the JIT mapping before loading libart.so", tl_boot_elapsed_ms() - waited_from);
    }
    g_libart = tl_ld_load("/apex/com.android.art/lib64/libart.so");
    if (!g_libart) {
        tl_log_line("art: libart.so did not load (jit xmem open=%d); hook frameworks will see no ART symbols", tl_xmem_is_open() ? 1 : 0);
        return;
    }
    tl_ld_init(g_libart);
    tl_lib *libdexfile = tl_ld_load("/apex/com.android.art/lib64/libdexfile.so");
    if (libdexfile) { tl_ld_init(libdexfile); tl_log_line("art: libdexfile.so loaded for DexFileLoader probes"); }
    else tl_log_line("art: libdexfile.so did not load");
    g_stub_register_native = tl_ld_sym(g_libart, "_ZN3art11ClassLinker14RegisterNativeEPNS_6ThreadEPNS_9ArtMethodEPKv");
    g_stub_unregister_native = tl_ld_sym(g_libart, "_ZN3art11ClassLinker16UnregisterNativeEPNS_6ThreadEPNS_9ArtMethodE");
    g_stub_mark_visibly = tl_ld_sym(g_libart, "_ZN3art26VisiblyInitializedCallback23MarkVisiblyInitializedEPNS_6ThreadENS_6ObjPtrINS_6mirror5ClassEEE");
    tl_log_line("art: libart.so at %p (%zu symbols), stubs %s", tl_ld_lib_base(g_libart), N_ART_SYMS,
                g_stub_register_native && g_stub_unregister_native && g_stub_mark_visibly ? "resolved" : "INCOMPLETE");
}

/* JNI registration through the guest stubs (see the header comment). */
void tl_art_jni_registered(dvm_method *m, void *fn)
{
    tl_art_method *h = tl_art_method_of(m);
    if (!h) return;
    if (g_stub_register_native) {
        typedef void (*reg_fn)(void *, void *, tl_art_method *, void *);
        ((reg_fn)g_stub_register_native)(NULL, tl_art_thread(), h, fn);
    } else tl_art_register_native(h, fn);
}
void tl_art_jni_unregistered(dvm_method *m)
{
    tl_art_method *h = tl_art_method_of(m);
    if (!h) return;
    if (g_stub_unregister_native) {
        typedef void (*unreg_fn)(void *, void *, tl_art_method *);
        ((unreg_fn)g_stub_unregister_native)(NULL, tl_art_thread(), h);
    } else tl_art_unregister_native(h);
}

void tl_art_mark_visibly_initialized(dvm_class *c)
{
    if (!c || c->visibly_marked) return;
    c->visibly_marked = true;
    uint32_t comp = tl_compress(c->jc->mirror);
    g_visibly_cb.class_ = comp;
    if (g_stub_mark_visibly) {
        typedef void (*mv_fn)(void *, void *, uint32_t);
        ((mv_fn)g_stub_mark_visibly)(&g_visibly_cb, tl_art_thread(), comp);
    }
}

void tl_art_class_flags_written(jobj *mirror, int32_t flags)
{
    if (!mirror || mirror->kind != TL_K_CLASS) return;
    dvm_class *c = dvm_class_of(mirror->klass.jc);
    if (c) c->flags = (c->flags & ~0xFFFFu) | ((uint32_t)flags & 0xFFFFu);
}
