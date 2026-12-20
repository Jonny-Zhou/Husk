#!/usr/bin/env python3
"""ZC Droid core 1.0.35 static verification: the tracing collector round.

Root (device logs zcdroid-prev-8106a06e.log): the DVM never freed a Java
object -- tl_jni_unref returned at once with the runtime up and the object
arena is bump-only -- so a frame-allocating app leaked ~240 KB/frame and
iOS jetsam killed the process after 238 s (5373 -> 27 MiB available,
8.3 GiB mapped, no fatal line). 1.0.35 adds a mark-sweep collector:
allocation registry + byte accounting, mach thread suspension, precise
roots (classes/statics, interpreter regsets, dex string caches, pending
exceptions, counted C references) plus conservative register/stack/data
scans, two-cycle grace before freeing, arena shell recycling, triggers at
48 MiB allocated, low available memory (watchdog), and System.gc().

Checks are source-text assertions (the build itself is the compiler's job).
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).parent
TL = ROOT / "src/translation-layer-next"
fails = []
n = 0


def check(cond, label):
    global n
    n += 1
    if not cond:
        fails.append(label)


def text(p):
    return (ROOT / p).read_text(errors="ignore")


jni = text("src/translation-layer-next/husk-tl-jni.c")
jnih = text("src/translation-layer-next/husk-tl-jni.h")
dvm = text("src/translation-layer-next/husk-tl-dvm.c")
nat = text("src/translation-layer-next/husk-tl-dvm-natives.c")
art = text("src/translation-layer-next/husk-tl-art.c")

# --- object model & registry
check("jobj *gc_next;" in jnih, "jobj carries gc_next")
check("uint32_t gc_candidate;" in jnih, "jobj carries gc_candidate")
check("uint32_t nrefs;" in jnih, "jobj carries nrefs")
check("g_gc_all = o;" in jni, "obj_alloc links into the registry")
check("tl_arena_alloc_jobj()" in jni, "obj_alloc takes recycled shells")
check("tl_gc_account(sizeof(*o))" in jni, "obj_alloc accounts bytes")
check("#define GC_THRESHOLD (48u << 20)" in jni, "trigger threshold 48 MiB")

# --- ref discipline
check("__atomic_add_fetch(&o->nrefs, 1" in jni, "tl_jni_ref counts C references")
check("__atomic_sub_fetch(&o->nrefs, 1" in jni, "tl_jni_unref drops C references")
check("the tracing collector below frees them" in jni, "unref defers to the collector with the runtime up")

# --- collector mechanics
check("thread_suspend(threads[i])" in jni, "collection suspends threads")
check("thread_resume(threads[i])" in jni, "collection resumes threads")
check("ARM_THREAD_STATE64" in jni, "registers read from suspended threads")
check("pthread_from_mach_thread_np" in jni, "stack bounds per thread")
check("getsegmentdata" in jni, "data segments scanned")
check("o->gc_candidate == cycle - 1" in jni, "two-cycle grace before freeing")
check("state_ok && cycle > 1" in jni, "nothing freed when a thread state is unread")
check("o->kind == TL_K_CLASS || o->nrefs > 0 || o->monitor" in jni, "per-object roots: mirrors, C refs, monitors")
check("gc: collected %u objects" in jni, "collection log line")
check("tl_gc_set_root(0, e)" in jni, "pending exception is a root")
check("tl_gc_set_root(1, t_seen)" in jni, "last-described exception is a root")
check("snapshot is taken only once every thread is suspended" in jni, "snapshot after suspension")

# --- interpreter integration
check("t_regsets[8192]" in dvm, "frame regsets published")
check("t_regsets[t_depth - 1].regs = regs" in dvm, "regset set per interpreted frame")
check("tl_gc_register_thread(t_regsets, &t_depth)" in dvm, "thread registration")
check("tl_gc_maybe_collect();                     /* a safepoint" in dvm, "dvm_call safepoint")
check("t_gc_tick >= 4096" in dvm, "interpreter-loop safepoint")
check("hook_gc_roots" in dvm and "hook_gc_class_roots" in dvm, "DVM root hooks wired")
check("mark(d->scache[j])" in dvm, "dex string caches rooted")
check("proxy_method" in dvm.split("hook_gc_class_roots")[1][:600], "proxy methods rooted")
check("os_proc_available_memory() < (192u << 20)" in dvm, "watchdog pressure trigger")
check("NAT(Runtime_gc) { UNUSED; tl_gc_collect(); return true; }" in nat, "System.gc collects")
check("dvm_natives_gc_roots" in nat, "natives roots exported")
check("mark(g_interned[i])" in nat, "interned strings rooted")
check("tl_gc_set_root(2, t)" in nat and "tl_gc_set_root(2, t_thread)" in nat, "Thread objects rooted")

# --- arena recycling
check("tl_arena_recycle_jobj" in art, "arena recycles shells")
check("memset(p, 0, sizeof(jobj))" in art, "recycled shells zeroed")

# --- C-heap holder ref fixes
ga = text("src/translation-layer-next/husk-tl-gameactivity.c")
check(ga.count("tl_jni_ref(tl_input_") == 2, "gameactivity jobs ref their events")
check("k->ev = tl_jni_ref(ev)" in ga and "t->ev = tl_jni_ref(ev)" in ga, "pad jobs ref their events")
check("st->key = c->args[0].l ? tl_jni_ref(c->args[0].l) : NULL" in text("src/translation-layer-next/husk-tl-jni-security.c"), "signature key ref'd")
check("tl_jni_ref(o);   /* the binder table keeps it" in text("src/translation-layer-next/husk-tl-dvm-binder.c"), "binder proxy ref'd")
check("j->listener = l ? tl_jni_ref(l) : NULL" in text("src/translation-layer-next/husk-tl-jni-minecraft.c"), "store listener ref'd")
check("tl_jni_ref(a->items[a->n])" in text("src/translation-layer-next/husk-tl-gamepad.c"), "gamepad list items ref'd")
check("a->items[a->n++] = tl_jni_ref(ia)" in text("src/translation-layer-next/husk-tl-jni-http.c"), "dns list items ref'd")

# --- runtime bar hiding reaches the host (ZC .55 gap)
vr = text("src/java-framework/src/husk/ViewRoot.java")
check("huskRuntimeBarHidden" in vr, "ViewRoot exposes runtime bar state")
check("reportRuntimeBars()" in vr, "runtime bar changes reported")
check(vr.count("reportRuntimeBars();") >= 2, "controller show/hide both report")
win = text("src/java-framework/src/android/view/Window.java")
check("husk.ViewRoot.huskRuntimeBarHidden(true)" in win, "status visibility includes runtime hide")
check("husk.ViewRoot.huskRuntimeBarHidden(false)" in win, "nav visibility includes runtime hide")
sw = text("src/app/ZCDroid/TLUnityView.swift")
check("barRuntimeHidden" in sw, "Swift records runtime bar state")
check("TLUnityUIView.barRuntimeHidden = hidden != 0" in sw, "bars host writes runtime state")
check('payload["barsHidden"] = hidden' in sw, "runtime state written to bar-colors.json")
check('payload["statusBarVisible"] = false' in sw, "runtime hide clears status visibility")
check("_Atomic(void *) g_arena_jobj_free" in art, "arena free list atomic pointer spelling")

# --- version consistency
check("<string>1.0.35</string>" in text("src/app/ZCDroid/Info.plist"), "Info.plist 1.0.35")
check("<string>36</string>" in text("src/app/ZCDroid/Info.plist"), "Info.plist build 36")
pkg = text("scripts/zcdroid_package.sh")
check(pkg.count("1.0.35") >= 4 and "1.0.34" not in pkg, "package script on 1.0.35")
check('manifest.get("build") != 36' in pkg, "manifest build gate 36")
check('info.get("CFBundleVersion") != "36"' in pkg, "plist build gate 36")
wf = text(".github/workflows/zcdroid.yml")
check("更新版本：1.0.35" in wf, "release notes first line")
check("zcdroid-1.0.35" in wf, "release tag 1.0.35")
for banned in ("一个木函", "欲火"):
    check(banned not in wf, f"notes free of banned name {banned}")

print(f"verify135: {n - len(fails)}/{n} passed")
for f in fails:
    print("FAIL:", f)
sys.exit(1 if fails else 0)
