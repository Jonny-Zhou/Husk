/* SPDX-License-Identifier: GPL-2.0-or-later */
/* The unimplemented-gap ledger (husk-tl-gap.h). Bounded: 512 distinct
 * entries, further distinct misses counted as overflow. */
#define _DARWIN_C_SOURCE
#include "husk-tl-gap.h"

#include <pthread.h>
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
    long count;
} gap_entry;

static gap_entry g_gap[GAP_MAX];
static int g_ngap;
static long g_overflow;
static long g_total;
static long g_dumped_total;
static uint64_t g_last_dump_ns;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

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
    pthread_mutex_lock(&g_lock);
    g_total++;
    for (int i = 0; i < g_ngap; i++) {
        if (!strcmp(g_gap[i].cat, cat) && !strcmp(g_gap[i].name, name)) {
            g_gap[i].count++;
            pthread_mutex_unlock(&g_lock);
            return;
        }
    }
    if (g_ngap >= GAP_MAX) {
        g_overflow++;
        pthread_mutex_unlock(&g_lock);
        return;
    }
    gap_entry *e = &g_gap[g_ngap++];
    e->cat = strdup(cat);
    e->name = strdup(name);
    e->caller = describe_caller(caller);
    e->count = 1;
    pthread_mutex_unlock(&g_lock);
}

long tl_gap_total(void)
{
    pthread_mutex_lock(&g_lock);
    long t = g_total;
    pthread_mutex_unlock(&g_lock);
    return t;
}

void tl_gap_dump(const char *why)
{
    pthread_mutex_lock(&g_lock);
    if (!g_ngap && !g_overflow) { pthread_mutex_unlock(&g_lock); return; }
    /* sort a copy of the indices by count, descending */
    int idx[GAP_MAX];
    for (int i = 0; i < g_ngap; i++) idx[i] = i;
    for (int i = 0; i < g_ngap; i++)
        for (int j = i + 1; j < g_ngap; j++)
            if (g_gap[idx[j]].count > g_gap[idx[i]].count) { int t = idx[i]; idx[i] = idx[j]; idx[j] = t; }
    tl_log_line("gap: ---- unimplemented summary (%s): %d distinct, %ld total%s ----", why ? why : "?", g_ngap, g_total,
                g_overflow ? " (plus overflow)" : "");
    for (int i = 0; i < g_ngap; i++) {
        gap_entry *e = &g_gap[idx[i]];
        tl_log_line("gap: [%s] %s x%ld first: %s", e->cat, e->name, e->count, e->caller);
    }
    if (g_overflow) tl_log_line("gap: [overflow] %ld further distinct misses past the %d-entry ledger", g_overflow, GAP_MAX);
    tl_log_line("gap: ---- end of unimplemented summary ----");
    g_dumped_total = g_total;
    g_last_dump_ns = mono_ns();
    pthread_mutex_unlock(&g_lock);
}

void tl_gap_maybe_dump(long min_gap_s)
{
    pthread_mutex_lock(&g_lock);
    bool due = g_total != g_dumped_total && mono_ns() - g_last_dump_ns >= (uint64_t)min_gap_s * 1000000000ull;
    pthread_mutex_unlock(&g_lock);
    if (due) tl_gap_dump("periodic");
}

void tl_gap_dump_at_exit(void) { tl_gap_dump("exit"); }
