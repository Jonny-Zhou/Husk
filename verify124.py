#!/usr/bin/env python3
"""ZC Droid core 1.0.24 static verification: the 1.0.23 all-apps regression
fix. Root cause (device logs zcdroid-05d4f78f / zcdroid-prev-79c86e95,
2026-12-20 16:05 CST): 1.0.23's RegisterNatives ART-header writeback
resolved methods through find_method, which initialises the class.
During libjavacore's JNI_OnLoad that ran FileDescriptor.<clinit> before
libopenjdk registered getAppend, poisoning the class to FAILED; the
cascade died with SIGBUS inside libopenjdk's JNI_OnLoad for every app.
1.0.24 restores non-initialising registration semantics, guards header
resolution against synthetic-index collisions, gives proxy methods
unique synthetic indices, and makes the libart write failure visible
and recoverable. Device behaviour is Jonny's to confirm."""
import os, re, sys

ROOT = os.path.dirname(os.path.abspath(__file__))
TL = os.path.join(ROOT, "src", "translation-layer-next")
fails = []
passes = 0

def check(name, ok, detail=""):
    global passes
    if ok:
        passes += 1
        print(f"PASS {name}")
    else:
        fails.append(name)
        print(f"FAIL {name} {detail}")

def read(p):
    with open(p, encoding="utf-8", errors="replace") as f:
        return f.read()

def func_body(src, sig):
    i = src.find(sig)
    if i < 0:
        return ""
    j = src.find("{", i)
    depth = 0
    for k in range(j, len(src)):
        if src[k] == "{":
            depth += 1
        elif src[k] == "}":
            depth -= 1
            if depth == 0:
                return src[j:k + 1]
    return src[j:]

jni_c = read(f"{TL}/husk-tl-jni.c")
dvm_c = read(f"{TL}/husk-tl-dvm.c")
art_c = read(f"{TL}/husk-tl-art.c")
proxy_c = read(f"{TL}/husk-tl-dvm-proxy.c")
nat_c = read(f"{TL}/husk-tl-dvm-natives.c")

# --- regression root: registration must not initialise classes ---
reg = func_body(jni_c, "static int32_t jni_RegisterNatives")
unreg = func_body(jni_c, "static int32_t jni_UnregisterNatives")
check("register-writeback-noinit", "tl_dvm_find_method_noinit" in reg and "tl_dvm->find_method" not in reg)
check("unregister-writeback-noinit", "tl_dvm_find_method_noinit" in unreg and "tl_dvm->find_method" not in unreg)
check("register-still-writes-headers", "tl_art_jni_registered" in reg and "tl_art_jni_unregistered" in unreg)
noinit = func_body(dvm_c, "void *tl_dvm_find_method_noinit")
check("noinit-lookup-exists", bool(noinit) and "dvm_find_method" in noinit)
check("noinit-lookup-never-inits", "dvm_ensure_init" not in noinit)
hookfm = func_body(dvm_c, "static void *hook_find_method")
check("getmethodid-still-inits", "dvm_ensure_init" in hookfm)
lookup = func_body(jni_c, "static tl_jmeth *lookup_method")
check("only-getmethodid-path-inits", jni_c.count("tl_dvm->find_method") == 1 and "tl_dvm->find_method" in lookup,
      f"count={jni_c.count('tl_dvm->find_method')}")

# --- header resolution cannot misdispatch on synthetic indices ---
resolve = func_body(art_c, "dvm_method *tl_art_resolve(")
check("resolve-name-sig-guard", "strcmp(impl->name, owner->name)" in resolve and "strcmp(impl->sig, owner->sig)" in resolve)
check("proxy-init-unique-idx", "init->idx = 0xFFFF0000u" in proxy_c)
check("proxy-methods-unique-idx", "m->idx = 0xFFFF0001u + i" in proxy_c)
check("shim-idx-synthetic", "0xFFFFFF00u" in nat_c)

# --- libart write: visible failure, fallback, retry ---
check("libart-errno-logged", "strerror(errno)" in art_c and "fopen %s failed" in art_c)
check("libart-tmpdir-fallback", 'getenv("TMPDIR")' in art_c)
check("libart-mkdir-parent", "mkdir(tl_data_dir(), 0755)" in art_c)
init = func_body(art_c, "void tl_art_init(void)")
check("libart-ready-latched-after-write", init.find("art_write_libart") < init.find("atomic_store(&g_art_ready, 1)"))

# --- 1.0.23 features retained ---
check("art-headers-retained", "tl_art_build_class_headers" in art_c and "tl_quick_jni_bridge" in art_c)
check("arena-retained", "tl_arena_alloc" in art_c)
check("gap-ledger-retained", os.path.exists(f"{TL}/husk-tl-gap.c") and "tl_gap_note" in jni_c)
check("os-access-shim-retained", "shim_os_access" in nat_c)
check("header-dispatch-retained", "tl_art_resolve" in dvm_c and "call_native_hdr" in dvm_c)
mp_m = read(f"{TL}/husk-tl-dvm-mediaplayer.m")
check("mediaplayer-bridge-retained", "AVPlayer" in mp_m)
andr_c = read(f"{TL}/husk-tl-dvm-android.c")
check("density-guard-retained", "display:" in andr_c or "smallestWidth" in andr_c or "density" in andr_c)

# --- version + publish surfaces ---
plist = read(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist"))
check("plist-version-1024", "<string>1.0.24</string>" in plist)
check("plist-build-25", "<string>25</string>" in plist)
wf = read(os.path.join(ROOT, ".github", "workflows", "zcdroid.yml"))
wf_surfaces = wf[:wf.find("notes = f")] + wf[wf.find('open("notes.md"'):]
check("workflow-1024", "zcdroid-1.0.24" in wf and "ZCDroid-1.0.24.ipa" in wf and "1.0.23" not in wf_surfaces)
pkg = read(os.path.join(ROOT, "scripts", "zcdroid_package.sh"))
check("package-1024", pkg.count("1.0.24") >= 3 and "1.0.23" not in pkg)
notes = wf[wf.find("notes = f"):wf.find('open("notes.md"')]
check("notes-first-line", "更新时间：2026-12-20 16:14" in notes)
check("notes-no-banned-names", all(x not in notes for x in ["一个木函", "欲火"]) and not re.search(r"\bONE\b", notes))
check("notes-describes-regression", "1.0.23 所有安卓应用黑屏" in notes)

print(f"\n{passes} passed, {len(fails)} failed")
if fails:
    print("FAILED:", ", ".join(fails))
    sys.exit(1)
