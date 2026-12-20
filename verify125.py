#!/usr/bin/env python3
"""ZC Droid core 1.0.25 static verification: the 1.0.24 still-black-screen
fix. Root cause (device logs zcdroid-9e26734c / zcdroid-prev-9f14f66c /
native logs, 2026-12-20 16:32 CST): both 1.0.24 runs die inside
libopenjdk's JNI_OnLoad right after RegisterNatives(java/io/FileDescriptor),
SIGBUS at an arena address. Symbolised stack: dvm_ensure_init ->
dvm_call_resolved -> invoke_regs -> dvm_call -> dvm_call_resolved ->
varhandle. 1.0.23 changed Field.getArtField to return the ArtField
header address (was the dvm_field pointer) and updated
MH_getMemberInternal to resolve it, but varhandle() in husk-tl-dvm.c
still cast FieldVarHandle.artField's slot straight to dvm_field*, so
the first VarHandle field access during class initialisation read
header bytes as a field struct and faulted. 1.0.25 resolves the slot
through tl_art_field_from_header (range-checked) or the ArtField
object's native, failing closed otherwise. Device behaviour is
Jonny's to confirm."""
import os, sys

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

dvm = read(os.path.join(TL, "husk-tl-dvm.c"))
nat = read(os.path.join(TL, "husk-tl-dvm-natives.c"))

check("varhandle resolves header", "tl_art_field_from_header(p)" in dvm)
check("varhandle object fallback", "TL_K_OBJECT" in dvm and "((jobj *)p)->native" in dvm)
check("varhandle no raw cast", "(dvm_field *)(uintptr_t)dvm_slots(vh)[af->slot].j" not in dvm)
check("varhandle fails closed", "if (f && (!f->cls || !f->name)) f = NULL;" in dvm)
check("getArtField returns header", "tl_art_field_of(f)" in nat)
check("method_of resolves header", "tl_art_method_from_header((void *)(uintptr_t)dvm_slots(exe)[x->slot].j)" in nat)
check("noinit registration kept", "tl_dvm_find_method_noinit" in read(os.path.join(TL, "husk-tl-jni.c")))

plist = read(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist"))
check("plist 1.0.25", "<string>1.0.25</string>" in plist)
check("plist build 26", "<key>CFBundleVersion</key>\n\t<string>26</string>" in plist)
pkg = read(os.path.join(ROOT, "scripts", "zcdroid_package.sh"))
check("package gate 1.0.25", pkg.count("1.0.25") >= 4 and "1.0.24" not in pkg)
check("package gate build 26", 'CFBundleVersion") != "26"' in pkg)
yml = read(os.path.join(ROOT, ".github", "workflows", "zcdroid.yml"))
check("workflow 1.0.25", "zcdroid-1.0.25" in yml and "zcdroid-1.0.24" not in yml and "ZCDroid-1.0.24" not in yml)
check("notes start with time", "更新时间：2026-12-20 16:37" in yml)
for banned in ("一个木函", "欲火"):
    check(f"notes free of {banned}", banned not in yml)

print(f"\n{passes} PASS, {len(fails)} FAIL")
sys.exit(1 if fails else 0)
