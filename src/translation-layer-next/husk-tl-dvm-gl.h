/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Helpers the generated GLES natives (husk-tl-dvm-gles20.c) use: GL functions through ANGLE, and Java arrays/buffers as pointers. */
#ifndef HUSK_TL_DVM_GL_H
#define HUSK_TL_DVM_GL_H

#include "husk-tl-dvm-internal.h"

typedef struct { const char *name, *sig; dvm_native_fn fn; } gl_native;
extern const gl_native k_gles20[];
extern const gl_native k_gles30[], k_gles31[], k_gles32[], k_gles10[], k_gles10ext[], k_gles11[], k_gles11ext[];

void *gl_fn(const char *name);
const char *gl_str(jobj *s);                    /* UTF-8; NULL for null */
void *gl_array(jobj *arr, int32_t offset);      /* the elements from offset, or NULL */
void *gl_buffer(jobj *buffer);                  /* a java.nio buffer's elements from its position, or NULL */

/* Helpers for the hand-written GLES natives (String[] arguments, Buffer / String[] results), in husk-tl-dvm-gles30.c. */
int32_t gl_str_array(jobj *arr, const char ***out);     /* a String[] as C strings: a malloc'd vector (caller frees it, the strings are borrowed); the count, or -1 */
jobj *gl_string_array(const char *const *v, int32_t n); /* a String[] of the C strings */
jobj *gl_direct_buffer(void *addr, int32_t cap);        /* a DirectByteBuffer over addr[0..cap), or NULL */
int32_t gl_buffer_remaining(jobj *buffer);              /* elements from position to limit, or -1 */

#endif
