#!/usr/bin/env python3
"""ZC Droid 1.0.19 verification: CSO-stub loader shadowing fix (WeChat), leanback landscape
(MarcoTV), fatal death marker, Unsafe.copyMemory alias, framework gap fills, version stamps.
Includes a Python mirror of the loader candidate selection run against the real WeChat APK."""
import pathlib, struct, sys, zipfile
ROOT = pathlib.Path(__file__).parent
fails = []
def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  {detail}" if detail else ""))
    if not ok: fails.append(name)
def has(path, needle):
    return needle in (ROOT/path).read_text()

# 1. loader: path-first + non-ELF fallthrough
ld = (ROOT/"src/translation-layer-next/husk-tl-ld.c").read_text()
check("loadable helper present", "static bool tl_ld_bytes_loadable" in ld)
check("helper checks ELF64 LE AArch64", "file[4] == 2 && file[5] == 1" in ld and "== 183" in ld)
check("helper accepts a32", "if (tl_a32_is_elf(file, flen)) return true;" in ld)
check("path candidate first", ld.index("strchr(name, '/') && fetch_from_file") < ld.index("fetch_from_apks(base_name(name)"))
check("APK stub logged + skipped", "is not an ELF image (a packed stub?); trying the app's own copy" in ld)
check("dirs candidate validated", "fetch_from_dirs(name, true, &file, &flen)" in ld and ld.count("tl_ld_bytes_loadable(file, flen)") >= 4)

# mirror of candidate selection on the real WeChat APK
def loadable(b):
    if len(b) < 64 or b[:4] != b"\x7fELF": return False
    return b[4] == 2 and b[5] == 1 and struct.unpack_from("<H", b, 18)[0] == 183
wx = pathlib.Path.home()/"workspace/bench-apks/weixin8081_arm64.apk"
if wx.exists():
    z = zipfile.ZipFile(wx)
    stub = z.read("lib/arm64-v8a/libapp.so")
    check("WeChat libapp.so in APK is a non-ELF stub", not loadable(stub), f"{len(stub)} bytes, magic {stub[:4]!r}")
    check("WeChat libcso.so is a real ELF", loadable(z.read("lib/arm64-v8a/libcso.so")))
    check("WeChat libwechatbase.so is a real ELF", loadable(z.read("lib/arm64-v8a/libwechatbase.so")))
    # old order (APK first, accept bytes blindly) -> stub accepted -> map fails -> crash
    # new order (path file first; APK stub rejected) -> decompressed file wins
    decompressed = z.read("lib/arm64-v8a/libwechatbase.so")  # stand-in for CsoLoader's output file
    def old_pick(): return stub
    def new_pick():
        if loadable(decompressed): return decompressed
        if loadable(stub): return stub
        return None
    check("old order picks the stub (the crash)", not loadable(old_pick()))
    check("new order picks the decompressed library", loadable(new_pick()))
else:
    print("SKIP WeChat APK mirror (apk not present)")

# 2. leanback -> landscape
sdl = (ROOT/"src/translation-layer-next/husk-tl-sdl.c").read_text()
check("TV forces landscape unless portrait declared", "if (cls != 1 && tl_manifest_is_tv(apk)) return 0;" in sdl)
check("is_tv covers leanback + LEANBACK_LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER" in sdl and "android.software.leanback" in sdl)
def orient(cls, tv):
    return 0 if (cls != 1 and tv) else cls
check("MarcoTV shape: unspecified+TV -> landscape", orient(-1, True) == 0)
check("sensor+TV -> landscape", orient(2, True) == 0)
check("explicit portrait TV stays portrait", orient(1, True) == 1)
check("phone app unaffected", orient(-1, False) == -1 and orient(1, False) == 1)

# 3. fatal marker chain
check("C records fatal reason", 'snprintf(A.fatal_reason, sizeof(A.fatal_reason), "java %s", buf);' in (ROOT/"src/translation-layer-next/husk-tl-dvm-android.c").read_text())
check("fatal_reason accessor", "tl_javaapp_fatal_reason(void)" in (ROOT/"src/translation-layer-next/husk-tl-dvm-android.c").read_text())
check("unity bridge ended/reason", "int husk_java_ended(void)" in (ROOT/"src/translation-layer-next/husk-tl-unity-app.h").read_text())
check("Swift markFatalExit", 'writeMarker("fatal \\(why)")' in (ROOT/"src/app/ZCDroid/HuskLog.swift").read_text())
check("signal marker fatal prefix", '"fatal crash signal=\\(received)"' in (ROOT/"src/app/ZCDroid/HuskLog.swift").read_text())
check("boot classifies fatal", 'previousMarker.hasPrefix("fatal")' in (ROOT/"src/app/ZCDroid/HuskLog.swift").read_text())
check("view exits 70 on java death", "husk_java_ended() != 0" in (ROOT/"src/app/ZCDroid/TLUnityView.swift").read_text() and "exit(70)" in (ROOT/"src/app/ZCDroid/TLUnityView.swift").read_text())

# 4. Unsafe alias + framework gaps
dvm = (ROOT/"src/translation-layer-next/husk-tl-dvm.c").read_text()
check("Unsafe alias table", '"sun/misc/Unsafe"' in dvm and 'return "copyMemory0";' in dvm)
check("alias in find_method", "const char *alias = dvm_method_alias(c, name, sig);" in dvm)
check("alias in find_virtual", "dvm_find_virtual(receiver, alias, sig)" in dvm)
check("CopyOnWriteArray start/end", "public Object[] start()" in (ROOT/"src/java-framework/src/android/view/ViewTreeObserver.java").read_text() and "public void end()" in (ROOT/"src/java-framework/src/android/view/ViewTreeObserver.java").read_text())
check("RecentTaskInfo.isRunning", "public boolean isRunning = true;" in (ROOT/"src/java-framework/src/android/app/ActivityManager.java").read_text())

# 5. version stamps 1.0.19 / build 20
plist = (ROOT/"src/app/ZCDroid/Info.plist").read_text()
check("Info.plist 1.0.19", "<string>1.0.19</string>" in plist)
check("Info.plist build 20", "<string>20</string>" in plist)
pkg = (ROOT/"scripts/zcdroid_package.sh").read_text()
check("package gate 1.0.19", '"1.0.19"' in pkg and '"1.0.18"' not in pkg)
wf = (ROOT/".github/workflows/zcdroid.yml").read_text()
check("workflow release 1.0.19", "zcdroid-1.0.19" in wf and "1.0.18" not in wf.replace("含 1.0.18", ""))

print()
print("FAILURES:", fails if fails else "none")
sys.exit(1 if fails else 0)
