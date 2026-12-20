/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * The unimplemented-gap ledger: every class, method, field, native or symbol
 * the guest asked for and the core could not provide is counted here, with
 * the first caller that asked. The log's summary block (tl_gap_dump) turns
 * one device log into the whole missing-surface list, instead of one line
 * per first hit scattered through the run.
 */
#ifndef HUSK_TL_GAP_H
#define HUSK_TL_GAP_H

/* Record one miss. `cat` is a short category ("symbol", "native", "method",
 * "field", "class", "jni-method", "throw", "codec"); `name` the missing
 * thing's full name; `caller` a return address in guest code when the miss
 * came from native code, else NULL (the Java frame is taken instead). */
void tl_gap_note(const char *cat, const char *name, const void *caller);

/* Write the summary block to the log. `why` names the trigger ("stall",
 * "exit", "periodic", "fatal"). Cheap when nothing was missed. */
void tl_gap_dump(const char *why);

/* Dump when the ledger changed since the last dump and at least `min_gap_s`
 * seconds passed: the watchdog's periodic summary. */
void tl_gap_maybe_dump(long min_gap_s);

long tl_gap_total(void);

/* atexit form of tl_gap_dump("exit"). */
void tl_gap_dump_at_exit(void);

#endif
