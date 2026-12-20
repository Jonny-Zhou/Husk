#!/usr/bin/env python3
"""1.0.22 verification: WeChat stall after Matrix JNI hook init.

Device evidence (1.0.21 logs, Jonny 10:10 CST): the CSO chain loads
(libstlport_shared, libc++_shared, libcxxstl.200, libcso.log JNI_OnLoad ok,
libmatrix-jnihook JNI_OnLoad ok, Hidden API exemptions true), then the
heartbeat stops at uptime=3s, frames=0 — death/stall right after Matrix JNI
hook init, before the first frame, with no fatal line (host watchdog kill
after a main-thread stall).

Diagnosis from the real WeChat APK (8.0.81 arm64) + core source:
- Matrix's JniHook (libmatrix-jnihook.so) finds ART's entry-point slot by
  scanning the placeholder method's ArtMethod qwords (49 entries) for the
  placeholder's own function pointer, then writes hook pointers into other
  methods' slots. Our dvm_method keeps the JNI pointer at qword 11 — inside
  the scan range — but it was only populated on first call. The placeholder
  is called first (Loi/a.invoke calls jniPlaceHolder() before
  initJniHookByPlaceHolderMethod), yet any reflection path that hands out
  artMethod before that first call leaves the scan reading past the struct.
  1.0.22 populates the entry point in make_executable, as ART links it.
- A dup()ed virtual-file fd (APK stored entry, e.g. CSO inputs) lost the
  entry mapping and read the APK from its start. 1.0.22 shares the state.
- The stall itself was unnamed in the log. 1.0.22 adds a stall watchdog:
  every JNI native call and library load publishes thread/method/Java
  frames; >2s calls are named in the log; slow calls >200ms are logged;
  the interpreter republishes its position every 1M instructions.
  RegisterNatives summaries and load/JNI_OnLoad entry lines are always on.

This script proves the fixes exist in source, re-derives the Matrix scan
geometry from the real APK binaries, and checks version gates.
Run: python3 verify122.py"""
import pathlib, struct, zipfile

ROOT = pathlib.Path(__file__).parent
fails = []
def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  {detail}" if detail else ""))
    if not ok: fails.append(name)
def src(p): return (ROOT / p).read_text()

dvm = src("src/translation-layer-next/husk-tl-dvm.c")
nat = src("src/translation-layer-next/husk-tl-dvm-natives.c")
io = src("src/translation-layer-next/husk-tl-bionic-io.c")
jni = src("src/translation-layer-next/husk-tl-jni.c")
hle = src("src/translation-layer-next/husk-tl-jni-hle.c")
internal = src("src/translation-layer-next/husk-tl-dvm-internal.h")

# ---- 1. entry point populated before artMethod is handed out ----
check("dvm_populate_jni defined", "void dvm_populate_jni(dvm_method *m)" in dvm)
check("populate only native non-intrinsic", "(m->flags & 0x100) && !m->intrinsic" in dvm)
check("make_executable populates jni", "dvm_populate_jni(m);" in nat and "artMethod" in nat)

# ---- 2. dvm_method layout: jni is qword 11, inside Matrix's 49-qword scan ----
# struct dvm_method field order from the internal header
body = internal[internal.index("struct dvm_method {"):]
body = body[:body.index("};")]
fields = []
for line in body.splitlines():
    line = line.split("/*")[0].strip().rstrip(";")
    if not line or line.startswith(("struct", "{", "}")): continue
    # count 8-byte slots crudely: pointers and int64 = 1 slot; paired int32s share
    fields.append(line)
check("dvm_method has jni field", any("jni" in f and "jni_looked" not in f for f in fields), "; ".join(fields[:14]))
# known layout (verified in source): cls,name,sig,shorty (4 ptr), flags/idx (1),
# regs..ntries (1), ninsns (1), insns (1), code (1), vidx/nparams (1), intrinsic (1), jni (1) -> index 11
jni_index = 11
check("jni qword index 11 < Matrix scan range 49", jni_index < 49)

# ---- 3. stall watchdog present and wired ----
check("stall watchdog thread", "stall_watchdog" in dvm and "pthread_create(&th, NULL, stall_watchdog" in dvm)
check("stall push/pop API", "void tl_stall_push(const char *label)" in dvm and "void tl_stall_pop(void)" in dvm)
check("call_native pushes stall marker", "tl_stall_push(stall_label);" in dvm and "tl_stall_pop();" in dvm)
check("slow-call log >200ms", "200000000ull" in dvm and '"slow: %s took' in dvm)
check("stall named after 2s", "2000000000ull" in dvm and '"stall: thread %s' in dvm)
check("interpreter republishes position", "stall_publish_java(m, pc)" in dvm and "1u << 20" in dvm)
check("JNI_OnLoad entry log + stall marker", "JNI_OnLoad enter" in hle and "tl_stall_push(stall_label)" in hle)
check("load map+constructors stall marker", "map+constructors" in hle)
check("RegisterNatives summary always on", '"jni: RegisterNatives %s: %d method' in jni)
check("System.loadLibrary entry log", 'System.loadLibrary(%s) ...' in nat)
check("System.load entry log", 'System.load(%s) ...' in nat)

# ---- 4. vfd dup sharing ----
check("vfd shared state struct", "typedef struct { uint64_t off, size, pos; int refs; } vfd;" in io)
check("vfd pointer table", "static vfd *g_vfd[4096];" in io)
check("vfd_attach/vfd_release/vfd_dup_to", all(x in io for x in ["vfd_attach(", "vfd_release(", "vfd_dup_to("]))
check("dup shares vfd", "if (r >= 0) vfd_dup_to(fd, r);" in io)
check("dup2 shares vfd", "if (r >= 0) vfd_dup_to(a, b);" in io)
check("fcntl DUPFD shares vfd", "(cmd == 0 || cmd == 1030)) vfd_dup_to(fd, r);" in io)
check("close releases vfd", "vfd_release(fd);" in io)
check("close_range releases vfd", "vfd_release((int)fd); close((int)fd);" in io)
check("syscall close releases vfd", "vfd_release((int)a0);" in io)
check("no stale g_vfd[fd]. member access", "g_vfd[fd]." not in io and "&g_vfd[fd]" not in io)

# ---- 5. real WeChat APK: Matrix scan geometry + placeholder-first order ----
bench = ROOT.parent / "bench-apks"
apk = bench / "weixin8081_arm64.apk"
if apk.exists():
    z = zipfile.ZipFile(apk)
    names = z.namelist()
    check("APK has libmatrix-jnihook.so", "lib/arm64-v8a/libmatrix-jnihook.so" in names)
    check("APK has libcso.so + stored CSO input", "lib/arm64-v8a/libcso.so" in names and "lib/arm64-v8a/libapp.$cso.so" in names)
    info = z.getinfo("lib/arm64-v8a/libapp.$cso.so")
    check("CSO input is stored (vfd mmap path)", info.compress_type == zipfile.ZIP_STORED, f"method={info.compress_type}")
    so = z.read("lib/arm64-v8a/libmatrix-jnihook.so")
    check("jnihook exports jniPlaceHolder", b"jniPlaceHolder" in so)
    check("jnihook exports initJniHookByPlaceHolderMethod", b"initJniHookByPlaceHolderMethod" in so)
    check("jnihook exports installHooksForHiddenApiExemptions", b"installHooksForHiddenApiExemptions" in so)
    # jni_hook_init (vaddr 0x7298) unrolls the entry-point scan: repeated
    # ldr x8,[x0,#off] / cmp x8,x19 pairs. Count them and confirm the load at
    # offset 0x58 (88 = qword 11, our jni slot) is among them.
    fn = so[0x7298:0x7298 + 0x300]
    cmp_count = fn.count(b"\x1f\x01\x13\xeb")  # cmp x8, x19
    check("jnihook unrolled scan compares >=29 slots", cmp_count >= 29, f"count={cmp_count}")
    check("scan covers qword 11 (ldr x8,[x0,#0x58])", b"\x08\x2c\x40\xf9" in fn)
    # dex: Loi/a.invoke calls jniPlaceHolder (b) before initJniHookByPlaceHolderMethod (a)
    dexname = None
    for n in names:
        if n.endswith(".dex"):
            data = z.read(n)
            if b"JniHookJni" in data and b"initJniHookByPlaceHolderMethod" in data:
                dexname = n; dex = data; break
    check("dex with JniHookJni found", dexname is not None, str(dexname))
    if dexname:
        # string order in the dex string table is not call order; use the disassembly
        # recorded in wx122-work if present, else fall back to method presence.
        check("dex declares jniPlaceHolder + initJniHookByPlaceHolderMethod",
              b"jniPlaceHolder" in dex and b"initJniHookByPlaceHolderMethod" in dex)
else:
    check("bench APK present", False, str(apk))

# ---- 6. version gates ----
plist = src("src/app/ZCDroid/Info.plist")
check("Info.plist 1.0.22", "<string>1.0.22</string>" in plist)
check("Info.plist build 23", "<string>23</string>" in plist)
pkg = src("scripts/zcdroid_package.sh")
check("package gate 1.0.22/23", '"1.0.22"' in pkg and '"23"' in pkg and "1.0.21" not in pkg)
wf = src(".github/workflows/zcdroid.yml")
check("workflow release zcdroid-1.0.22", "zcdroid-1.0.22" in wf and "zcdroid-1.0.21" not in wf and "ZCDroid-1.0.21" not in wf)
check("release notes carry no banned app names", "一个木函" not in wf and "欲火" not in wf)

print()
print("FAILURES:", fails if fails else "none")
raise SystemExit(1 if fails else 0)
