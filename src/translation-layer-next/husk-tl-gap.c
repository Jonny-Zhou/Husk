/* SPDX-License-Identifier: GPL-2.0-or-later */
/* The unimplemented-gap ledger (husk-tl-gap.h). Bounded: 512 distinct
 * entries, further distinct misses counted as overflow. */
#define _DARWIN_C_SOURCE
#include "husk-tl-gap.h"

#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "husk-tl-dvm-internal.h"

void tl_log_line(const char *fmt, ...);
const char *tl_ld_symbol_at(const void *addr, const char **libname, const void **symaddr);

#define GAP_MAX 512
typedef struct {
    char *cat;
    char *name;
    char *caller;               /* first caller, described */
    _Atomic long count;
} gap_entry;

static gap_entry g_gap[GAP_MAX];
static int g_ngap;
static _Atomic long g_overflow;
static _Atomic long g_total;
static long g_dumped_total;
static uint64_t g_last_dump_ns;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

/* Lookup by (cat, name): a hash index over the entries (slot holds entry
 * index + 1), so a note costs a probe, not a scan of every distinct miss
 * so far -- startup probing throws the same few classes thousands of
 * times, and each throw used to walk the whole ledger under the lock.
 * Probes run lock-free: an entry's strings are written before its slot
 * is published with a release store, and never change after, so a
 * reader that acquire-loads the slot may strcmp them safely. Only a
 * miss (a new distinct gap, or a probe that raced an insert) takes
 * the lock. */
#define GAP_HASH_SIZE 1024
static _Atomic int g_hash[GAP_HASH_SIZE];

static unsigned gap_hash(const char *cat, const char *name)
{
    uint64_t h = 1469598103934665603ull;
    for (const uint8_t *p = (const uint8_t *)cat; *p; p++) { h ^= *p; h *= 1099511628211ull; }
    h ^= 0xff;
    for (const uint8_t *p = (const uint8_t *)name; *p; p++) { h ^= *p; h *= 1099511628211ull; }
    return (unsigned)(h & (GAP_HASH_SIZE - 1));
}

static uint64_t mono_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

static char *describe_caller(const void *caller)
{
    char buf[512];
    if (caller) {
        const char *ln = NULL;
        const void *sa = NULL;
        const char *sym = tl_ld_symbol_at(caller, &ln, &sa);
        if (ln && sa) snprintf(buf, sizeof(buf), "%s %s+%#lx", ln, sym ? sym : "?", (unsigned long)((const char *)caller - (const char *)sa));
        else if (ln) snprintf(buf, sizeof(buf), "%s", ln);
        else snprintf(buf, sizeof(buf), "native %p", caller);
        return strdup(buf);
    }
    int d = t_depth < 8192 ? t_depth : 8192;
    if (d > 0 && t_frames[d - 1]) {
        dvm_method *m = t_frames[d - 1];
        snprintf(buf, sizeof(buf), "java %s.%s", m->cls->name, m->name);
        return strdup(buf);
    }
    return strdup("native");
}

void tl_gap_note(const char *cat, const char *name, const void *caller)
{
    if (!cat || !name) return;
    atomic_fetch_add_explicit(&g_total, 1, memory_order_relaxed);
    unsigned slot = gap_hash(cat, name);
    for (;;) {
        int idx = atomic_load_explicit(&g_hash[slot], memory_order_acquire);
        if (!idx) break;
        gap_entry *e = &g_gap[idx - 1];
        if (!strcmp(e->cat, cat) && !strcmp(e->name, name)) {
            atomic_fetch_add_explicit(&e->count, 1, memory_order_relaxed);
            return;
        }
        slot = (slot + 1) & (GAP_HASH_SIZE - 1);
    }
    pthread_mutex_lock(&g_lock);
    /* re-probe under the lock: an insert may have raced the lock-free pass */
    slot = gap_hash(cat, name);
    while (atomic_load_explicit(&g_hash[slot], memory_order_relaxed)) {
        gap_entry *e = &g_gap[atomic_load_explicit(&g_hash[slot], memory_order_relaxed) - 1];
        if (!strcmp(e->cat, cat) && !strcmp(e->name, name)) {
            atomic_fetch_add_explicit(&e->count, 1, memory_order_relaxed);
            pthread_mutex_unlock(&g_lock);
            return;
        }
        slot = (slot + 1) & (GAP_HASH_SIZE - 1);
    }
    if (g_ngap >= GAP_MAX) {
        atomic_fetch_add_explicit(&g_overflow, 1, memory_order_relaxed);
        pthread_mutex_unlock(&g_lock);
        return;
    }
    gap_entry *e = &g_gap[g_ngap];
    e->cat = strdup(cat);
    e->name = strdup(name);
    e->caller = describe_caller(caller);
    atomic_store_explicit(&e->count, 1, memory_order_relaxed);
    atomic_store_explicit(&g_hash[slot], g_ngap + 1, memory_order_release);
    g_ngap++;
    pthread_mutex_unlock(&g_lock);
}

long tl_gap_total(void)
{
    return atomic_load_explicit(&g_total, memory_order_relaxed);
}

static long gap_count(const gap_entry *e) { return atomic_load_explicit(&e->count, memory_order_relaxed); }

void tl_gap_dump(const char *why)
{
    pthread_mutex_lock(&g_lock);
    long total = atomic_load_explicit(&g_total, memory_order_relaxed);
    long overflow = atomic_load_explicit(&g_overflow, memory_order_relaxed);
    if (!g_ngap && !overflow) { pthread_mutex_unlock(&g_lock); return; }
    /* sort a copy of the indices by count, descending */
    int idx[GAP_MAX];
    for (int i = 0; i < g_ngap; i++) idx[i] = i;
    for (int i = 0; i < g_ngap; i++)
        for (int j = i + 1; j < g_ngap; j++)
            if (gap_count(&g_gap[idx[j]]) > gap_count(&g_gap[idx[i]])) { int t = idx[i]; idx[i] = idx[j]; idx[j] = t; }
    tl_log_line("gap: ---- unimplemented summary (%s): %d distinct, %ld total%s ----", why ? why : "?", g_ngap, total,
                overflow ? " (plus overflow)" : "");
    for (int i = 0; i < g_ngap; i++) {
        gap_entry *e = &g_gap[idx[i]];
        tl_log_line("gap: [%s] %s x%ld first: %s", e->cat, e->name, gap_count(e), e->caller);
    }
    if (overflow) tl_log_line("gap: [overflow] %ld further distinct misses past the %d-entry ledger", overflow, GAP_MAX);
    tl_log_line("gap: ---- end of unimplemented summary ----");
    g_dumped_total = total;
    g_last_dump_ns = mono_ns();
    pthread_mutex_unlock(&g_lock);
}

void tl_gap_maybe_dump(long min_gap_s)
{
    pthread_mutex_lock(&g_lock);
    bool due = atomic_load_explicit(&g_total, memory_order_relaxed) != g_dumped_total && mono_ns() - g_last_dump_ns >= (uint64_t)min_gap_s * 1000000000ull;
    pthread_mutex_unlock(&g_lock);
    if (due) tl_gap_dump("periodic");
}

void tl_gap_dump_at_exit(void) { tl_gap_dump("exit"); }
