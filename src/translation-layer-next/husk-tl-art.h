/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * ART's runtime structures, as guest native code sees them.
 *
 * Hook frameworks (Matrix's JniHook, LSPlant) do not call the runtime: they
 * read and write ArtMethod memory directly -- scanning it for entry points,
 * copying it for backups, replacing its entry with a trampoline. For those
 * reads to mean what they mean on a phone, the structures handed out have
 * ART's exact layout (32-byte ArtMethod, 16-byte ArtField, compressed
 * declaring_class references into a zero-based object arena), method
 * dispatch goes through the entry point the header carries (a real quick-ABI
 * bridge), and libart.so exists as a guest library whose symbols are stubs
 * into the implementations here -- patchable by DobbyHook, like the real
 * thing. husk-tl-art.c is that machinery.
 */
#ifndef HUSK_TL_ART_H
#define HUSK_TL_ART_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct dvm_method dvm_method;
typedef struct dvm_field dvm_field;
typedef struct dvm_class dvm_class;
typedef struct jobj jobj;
typedef union jvalue jvalue;

/* art::ArtMethod (Android 14, 64-bit): 32 bytes. */
typedef struct tl_art_method {
    uint32_t declaring_class;       /* compressed reference to the Class mirror */
    uint32_t access_flags;
    uint32_t dex_method_index;
    uint16_t method_index;          /* vtable index for virtual methods */
    uint16_t hotness_count;
    void *data;                     /* native function pointer for JNI methods */
    void *entry;                    /* quick entry point */
} tl_art_method;

/* art::ArtField: 16 bytes. */
typedef struct tl_art_field {
    uint32_t declaring_class;
    uint32_t access_flags;
    uint32_t dex_field_index;
    uint32_t offset;
} tl_art_field;

/* Access-flag bits beyond the dex flags that ART's headers carry. */
enum {
    TL_ACC_CONSTRUCTOR = 0x00010000,
    TL_ACC_DECLARED_SYNCHRONIZED = 0x00020000,
    TL_ACC_COPIED = 0x02000000,
};

/* ---- the object arena: compressed references are offsets into it ---- */
void tl_arena_init(void);
void *tl_arena_alloc(size_t n);                 /* zeroed, 16-byte aligned; NULL when exhausted */
void *tl_arena_alloc_jobj(void);                /* a jobj shell: a recycled one (zeroed) when the collector freed any, else fresh */
void tl_arena_recycle_jobj(void *p);            /* hand a dead jobj shell back (quarantined until the next collection) */
void tl_arena_gc_rotate(void);                  /* end the quarantine: last cycle's shells become reusable */
void tl_arena_range(const void **base, size_t *used); /* the arena's live range, for conservative scans */
bool tl_in_arena(const void *p);
uint32_t tl_compress(const void *p);            /* 0 for NULL / outside the arena */
void *tl_expand(uint32_t v);                    /* NULL for 0 / out of range */

/* ---- headers ---- */
uint32_t tl_art_method_flags(const dvm_method *m);      /* the flags a header carries for m */
tl_art_method *tl_art_method_of(dvm_method *m);         /* m's header, made on first use */
tl_art_field *tl_art_field_of(dvm_field *f);
void tl_art_build_class_headers(dvm_class *c);          /* at link time: the class's header arrays */
uint32_t tl_art_method_header_flags(dvm_method *m);     /* live header flags (hook frameworks rewrite them) */
bool tl_art_method_hooked(dvm_method *m);               /* entry is neither of the core's bridges */

/* The implementation a header stands for: its declaring_class + dex index,
 * resolved (a copied backup header resolves to the method it was copied
 * from). `owner` is the method the header belongs to, for the cache. */
dvm_method *tl_art_resolve(dvm_method *owner, tl_art_method *h);
dvm_method *tl_art_resolve_header(tl_art_method *h);
dvm_method *tl_art_method_from_header(void *p);         /* NULL when p is no header we made */
dvm_field *tl_art_field_from_header(void *p);
bool tl_art_is_method_header(const void *p);
bool tl_art_field_is_real(const dvm_field *f);          /* f is one of its class's own field records */
dvm_method *tl_art_method_from_copy(void *p, jobj *expect_mirror, uint32_t expect_idx);
                                                        /* a hook framework's copied header, cross-checked
                                                           against the Executable's own class/index slots */

/* Native registration, as libart's RegisterNative/UnregisterNative do it:
 * data_ and entry_ in the header are the truth dispatch reads. */
void tl_art_register_native(tl_art_method *h, void *fn);
void tl_art_unregister_native(tl_art_method *h);
/* JNI RegisterNatives/UnregisterNatives route through the guest libart
 * stubs when they exist, so a hook framework's patch on RegisterNative
 * sees registrations exactly as on ART. */
void tl_art_jni_registered(dvm_method *m, void *fn);
void tl_art_jni_unregistered(dvm_method *m);

/* ---- dispatch through the entry point ---- */
extern char tl_quick_interp_bridge[];
extern char tl_quick_jni_bridge[];
/* Call a foreign entry point (a hook trampoline) with the quick ABI. */
bool tl_quick_call(void *entry, tl_art_method *h, dvm_method *m, jobj *self, const jvalue *params, jvalue *ret);

/* ---- libart.so and the runtime singletons ---- */
void tl_art_init(void);                 /* arena, Runtime, libart.so generated and loaded */
const char *tl_art_libart_host_path(void);  /* the generated file (for path translation) */
const char *tl_art_libdexfile_host_path(void);
void *tl_art_thread(void);              /* this thread's art::Thread stand-in */
void tl_art_thread_set_env(void *env);  /* record the thread's JNIEnv in its Thread struct */
void tl_art_mark_visibly_initialized(dvm_class *c);     /* after <clinit>: through the guest stub */
void tl_art_class_flags_written(jobj *mirror, int32_t flags);   /* Class.accessFlags written: keep the class in step */

#endif
