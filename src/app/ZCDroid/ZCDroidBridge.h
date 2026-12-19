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

#endif /* ZCDROID_BRIDGE_H */
