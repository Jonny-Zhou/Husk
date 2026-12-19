/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * ZC Droid shim for QEMU's tcg/tcg-apple-jit.h.
 *
 * src/ios-jit/husk-ios-jit.c is compiled inside QEMU in Husk, where this header
 * provides TCG's W^X toggle (jit_write_protect). The core compiles the same file
 * without QEMU, so the two functions it uses are provided here through
 * pthread_jit_write_protect_np, looked up at runtime because the iOS SDK marks
 * the declaration unavailable. Only the MAP_JIT probe uses them; the dual-mapping
 * path the core runs on does not toggle write protection.
 */
#pragma once

#include <dlfcn.h>

static inline void *zcdroid_jit_write_protect_fn(void)
{
    static void *fn;
    static int tried;
    if (!tried) {
        tried = 1;
        fn = dlsym(RTLD_DEFAULT, "pthread_jit_write_protect_np");
    }
    return fn;
}

static inline int jit_write_protect_supported(void)
{
    return zcdroid_jit_write_protect_fn() != 0;
}

static inline void jit_write_protect(int enable)
{
    void (*fn)(int) = (void (*)(int))zcdroid_jit_write_protect_fn();
    if (fn) fn(enable);
}
