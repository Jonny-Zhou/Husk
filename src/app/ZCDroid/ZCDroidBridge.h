/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * ZC Droid's view of the translation layer: the scan/attempt API and the native
 * runtime's launch API, plus the JIT substrate (src/ios-jit/husk-ios-jit.c) that
 * claims the executable region from ZCJIT's debugger attach. No QEMU, no PS4
 * console host, no pairing: the core is the translation layer alone.
 */
#ifndef ZCDROID_BRIDGE_H
#define ZCDROID_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "../../translation-layer/husk-tl.h"
#include "../../translation-layer-next/husk-tl-unity-app.h"

/* --- Husk's JIT substrate (src/ios-jit/husk-ios-jit.h) --- */
void husk_ios_jit_install_trap_handler(void);
bool husk_ios_jit_prewarm(size_t bytes);
bool husk_ios_jit_prewarm_self(size_t bytes);
void husk_ios_jit_detach(void);
bool husk_ios_jit_is_available(void);
bool husk_ios_jit_mapping_held(void);
bool husk_ios_jit_mapjit_works(void);
void husk_ios_jit_log_footprint(const char *tag);

/* --- Boot clock (husk-tl-dvm.c, 1.0.29): one clock for Swift and native startup stages --- */
long tl_boot_elapsed_ms(void);

/* --- Present watchdog (husk-tl-egl.c, 1.0.28) --- */
void tl_egl_set_layer_state(int attached, int visible, int w, int h);
void tl_egl_set_present_recovery(void (*cb)(int step, unsigned long swap_no, double blocked_s));
unsigned long tl_egl_swap_attempts(void);
unsigned long tl_egl_swap_completed(void);
long tl_a32_progress_ms(void);
long tl_a32_progress_insns(void);
unsigned long tl_egl_swap_skipped(void);
unsigned long tl_egl_swap_inflight_ms(void);
int tl_egl_present_failed(void);

#endif /* ZCDROID_BRIDGE_H */
