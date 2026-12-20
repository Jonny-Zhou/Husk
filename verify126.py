#!/usr/bin/env python3
"""ZC Droid core 1.0.26 static verification: the 1.0.25 still-broken fix.

Root cause (device logs zcdroid-f2e0a9e1 / zcdroid-prev-d03e6341 and the
16:56 CST screenshot, 2026-12-20): every APK exits with "application has
exited"; the log tail shows libcore's natives failing with
NoClassDefFoundError: java/net/Inet6Address failed to initialise, then
java/lang/System failed to initialise. InetAddress's <clinit> uses a
VarHandle over its holder field. 1.0.25 made varhandle() resolve the
artField slot through tl_art_field_from_header, whose range check
required 8-byte alignment -- but ART's LengthPrefixedArray<ArtField>
places a 4-byte count before the 16-byte field headers, so every
class-table field header sits at base+4 (4-aligned, never 8-aligned).
The range check therefore rejected every real field header, resolution
always returned NULL, varhandle() threw IllegalStateException inside
InetAddress's <clinit>, and System initialisation failed for every app.

1.0.26 audits the whole 1.0.23 ART-header consumer family:
- range checks use the struct's real alignment (methods 8, fields 4);
- the range memo is a seqlock (no torn lo/hi pair);
- the resolve-header cache publishes atomically (h last, re-checked);
- varhandle()'s ArtField-object fallback only reads arena objects and
  validates the field record belongs to its class's own arrays;
- field-header resolution failures log their class ref / dex index;
- backup Executables (hook frameworks' copied headers) resolve through
  a cross-checked copy path (declaringClass + dexMethodIndex slots must
  agree, page resident via mincore) and invoke the original
  implementation directly (dvm_call_backup), bypassing hooked dispatch.
Device behaviour is Jonny's to confirm."""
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

art = read(os.path.join(TL, "husk-tl-art.c"))
arth = read(os.path.join(TL, "husk-tl-art.h"))
dvm = read(os.path.join(TL, "husk-tl-dvm.c"))
nat = read(os.path.join(TL, "husk-tl-dvm-natives.c"))
jni = read(os.path.join(TL, "husk-tl-jni.c"))

# alignment family fix
check("range_has takes align mask", "range_has(const void *p, size_t need, uintptr_t align_mask)" in art)
check("method headers 8-aligned", "range_has(p, sizeof(tl_art_method), 7)" in art)
check("field headers 4-aligned", "range_has(p, sizeof(tl_art_field), 3)" in art)
check("no blanket 8-align rejection", "((uintptr_t)p & 7)) return false" not in art)
check("field array base+4 kept (ART layout)", "(tl_art_field *)(base + 4)" in art)
check("method array base+8 kept", "(tl_art_method *)(base + 8)" in art)

# concurrency hardening
check("range memo seqlock", "memo_seq" in art)
check("resolve cache atomic publish", "memory_order_release" in art and "_Atomic uintptr_t h" in art)

# field resolution diagnostics + validation
check("field resolve failure logged", "resolves to no field" in art)
check("field_is_real validates class arrays", "tl_art_field_is_real" in art and "c->inf + c->ninf" in art)
check("field_is_real declared", "tl_art_field_is_real" in arth)
check("varhandle arena-guarded fallback", "tl_in_arena(p) && ((jobj *)p)->kind == TL_K_OBJECT" in dvm)
check("varhandle validates field record", "tl_art_field_is_real(f)" in dvm)
check("varhandle failure logged", "resolves to no field" in dvm)
check("varhandle no raw cast", "(dvm_field *)(uintptr_t)dvm_slots(vh)[af->slot].j" not in dvm)

# backup copy path
check("copy resolver cross-checks", "tl_art_method_from_copy" in art and "mincore" in art and "expect_idx" in art)
check("copy resolver declared", "tl_art_method_from_copy" in arth)
check("method_of copy fallback", "tl_art_method_from_copy(p, s[dc->slot].l" in nat)
check("backup bypass dispatch", "dvm_call_backup" in dvm and "dvm_call_backup(m, copy_hdr" in nat)
check("backup native uses copy data", "copy.data" in dvm)

# earlier family fixes retained
check("getArtField returns header", "tl_art_field_of(f)" in nat)
check("MH resolves headers", "tl_art_field_from_header(p)" in nat and "tl_art_method_from_header(p)" in nat)
check("noinit registration kept", "tl_dvm_find_method_noinit" in jni)
check("resolve name/sig guard kept", "strcmp(impl->name, owner->name)" in art)
check("proxy synthetic idx kept", "0xFFFF0001u" in read(os.path.join(TL, "husk-tl-dvm-proxy.c")))

plist = read(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist"))
check("plist 1.0.26", "<string>1.0.26</string>" in plist)
check("plist build 27", "<key>CFBundleVersion</key>\n\t<string>27</string>" in plist)
pkg = read(os.path.join(ROOT, "scripts", "zcdroid_package.sh"))
check("package gate 1.0.26", pkg.count("1.0.26") >= 4 and "1.0.25" not in pkg)
check("package gate build 27", 'CFBundleVersion") != "27"' in pkg)
yml = read(os.path.join(ROOT, ".github", "workflows", "zcdroid.yml"))
check("workflow 1.0.26", "zcdroid-1.0.26" in yml and "zcdroid-1.0.25" not in yml and "ZCDroid-1.0.25" not in yml)
check("notes start with time", "更新时间：2026-12-20 16:58" in yml)
for banned in ("一个木函", "欲火"):
    check(f"notes free of {banned}", banned not in yml)

print(f"\n{passes} PASS, {len(fails)} FAIL")
sys.exit(1 if fails else 0)
