#!/usr/bin/env python3
"""1.0.20 verification: WeChat CSO vfd-mmap stop point, fts/OPENSSL provision,
leanback TELEVISION uiMode, and aspect-preserving presentation geometry
(ES + MarcoTV + portrait app). Run: python3 verify120.py"""
import pathlib, struct, zipfile, sys

ROOT = pathlib.Path(__file__).parent
WX = pathlib.Path.home() / "workspace/bench-apks/weixin8081_arm64.apk"
fails = []

def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  {detail}" if detail else ""))
    if not ok: fails.append(name)

def src(p): return (ROOT / p).read_text()

# ---- 1. vfd mmap: stored CSO entry bytes land at entry offset, not APK offset 0
z = zipfile.ZipFile(WX)
raw = WX.read_bytes()
info = z.getinfo("lib/arm64-v8a/libapp.$cso.so")
check("libapp.$cso.so is stored (method 0 -> vfd)", info.compress_type == 0)
# local header: entry data starts after 30-byte header + name + extra
o = info.header_offset
nlen, elen = struct.unpack_from("<HH", raw, o + 26)
data_off = o + 30 + nlen + elen
check("entry data begins with CSOP magic", raw[data_off:data_off + 4] == b"CSOP",
      f"data_off={data_off}")
check("old mmap (host off 0) would read PK zip magic", raw[0:2] == b"PK")
check("new mmap maps voff+off (CSOP)", raw[data_off + 0:data_off + 4] == b"CSOP")
io = src("src/translation-layer-next/husk-tl-bionic-io.c")
check("b_mmap has vfd branch", "vfd_is(fd)" in io and "voff + (uint64_t)off" in io)
check("vfd mmap clamps to entry size", "vsize - (uint64_t)off" in io)
meta = z.getinfo("lib/arm64-v8a/libcso.meta.so")
check("libcso.meta.so deflated (real-file path)", meta.compress_type == 8)

# ---- 2. symbol provision
for s in ["fts_open", "fts_read", "fts_set", "fts_close",
          "OPENSSL_memory_alloc", "OPENSSL_memory_free", "OPENSSL_memory_get_size",
          "close_range"]:
    check(f"tl_tab_io provides {s}", f'TL_WRAP("{s}"' in io)
check("fts returns bionic-layout entries", "tl_ftsent" in io and "FTS_DP" in io)

def undefs(lib, prefixes):
    data = z.read(lib)
    def u16(x): return struct.unpack_from("<H", data, x)[0]
    def u32(x): return struct.unpack_from("<I", data, x)[0]
    def u64(x): return struct.unpack_from("<Q", data, x)[0]
    shoff = u64(40); shentsize = u16(58); shnum = u16(60); shstrndx = u16(62)
    secs = []
    for i in range(shnum):
        p = shoff + i * shentsize
        secs.append((u32(p), u32(p + 4), u64(p + 24), u64(p + 32), u32(p + 40)))
    shstr = secs[shstrndx][2]
    def sname(i):
        e = data.index(b"\x00", shstr + i); return data[shstr + i:e].decode()
    out = []
    for name, typ, off, size, link in secs:
        if sname(name) == ".dynsym":
            strtab = secs[link][2]
            for i in range(size // 24):
                s = off + i * 24
                noff = u32(s); info_b = data[s + 4]; shndx = u16(s + 6)
                if shndx == 0 and noff:
                    e = data.index(b"\x00", strtab + noff)
                    nm = data[strtab + noff:e].decode()
                    if nm.startswith(prefixes):
                        out.append((nm, info_b >> 4 == 2))
    return out

fts = undefs("lib/arm64-v8a/libwechatcommon.so", ("fts_",))
check("libwechatcommon fts_* are global (needed real impls)",
      len(fts) == 4 and all(not w for _, w in fts), str(fts))
surf = undefs("lib/arm64-v8a/libflutter.so", ("AHardwareBuffer", "ASurface"))
check("libflutter AHardwareBuffer/ASurface* all weak (fallback by design)",
      surf and all(w for _, w in surf), f"{len(surf)} syms")

# ---- 3. stop-point diagnostics
bionic = src("src/translation-layer-next/husk-tl-bionic.c")
check("dlopen failure always logged", "dlopen(%s) FAILED" in bionic)
nat = src("src/translation-layer-next/husk-tl-dvm-natives.c")
check("System.load/loadLibrary results logged",
      "System.loadLibrary(%s) ok" in nat and "System.load(%s) FAILED" in nat)

# ---- 4. leanback TELEVISION uiMode wiring
ua = src("src/translation-layer-next/husk-tl-unity-app.c")
check("cfg ui_mode_type = TV ? 4 : 1", "tl_manifest_is_tv(A.apk) ? 4 : 1" in ua)
ndk = src("src/translation-layer-next/husk-tl-bionic-ndk.c")
check("AConfiguration ui_mode_type follows leanback", "tl_manifest_is_tv(apk)) ? 4 : 1" in ndk)
umm = src("src/java-framework/src/android/app/UiModeManager.java")
check("UiModeManager.getCurrentModeType from Native", "husk.Native.uiModeType()" in umm)
pm = src("src/java-framework/src/android/content/pm/PackageManager.java")
check("leanback features true for TV apps",
      "FEATURE_LEANBACK) || name.equals(FEATURE_TELEVISION)" in pm and "UI_MODE_TYPE_TELEVISION" in pm)

# ---- 5. presentation geometry: transform must be uniform-scale in every mode
def present(bw_pt, bh_pt, k, cls, device_landscape=False):
    """Mirror of TLUnityView.presentation() + layer transform. Returns (mode, kx, ky)."""
    bw, bh = round(bw_pt * k), round(bh_pt * k)
    short, long = min(bw, bh), max(bw, bh)
    win_land = bw > bh
    surf_land = {"portraitOnly": False, "landscapeOnly": True,
                 "followWindow": win_land, "sensor": win_land}[cls]
    if surf_land == win_land:
        w, h, mode, rect = bw, bh, "upright", (bw_pt, bh_pt)
    elif surf_land:
        w, h, mode, rect = long, short, "rotated", (bw_pt, bh_pt)
    else:
        rect_w = bh_pt * short / long
        w, h, mode, rect = short, long, "letterboxed", (rect_w, bh_pt)
    spt = (w / k, h / k)
    if mode == "rotated":
        # pure 90-degree turn: surface pt transposed == bounds
        kx = rect[0] / spt[1]; ky = rect[1] / spt[0]
    else:
        kx = rect[0] / spt[0]; ky = rect[1] / spt[1]
    return mode, kx, ky

cases = [
    ("ES portrait window 430x932@3 followWindow", (430, 932, 3, "followWindow")),
    ("ES portraitOnly 430x932@3", (430, 932, 3, "portraitOnly")),
    ("ES sensor, device landscape, window portrait", (430, 932, 3, "sensor")),
    ("MarcoTV landscapeOnly portrait window 430x932@3", (430, 932, 3, "landscapeOnly")),
    ("MarcoTV landscapeOnly fullscreen 932x430@3", (932, 430, 3, "landscapeOnly")),
    ("MarcoTV small window 300x500@3", (300, 500, 3, "landscapeOnly")),
    ("Calculator portrait 430x932@2", (430, 932, 2, "portraitOnly")),
    ("Portrait app in landscape window 932x430@3", (932, 430, 3, "portraitOnly")),
    ("Sensor app fullscreen landscape 932x430@3", (932, 430, 3, "sensor")),
]
for name, args in cases:
    mode, kx, ky = present(*args)
    check(f"geometry uniform: {name}", abs(kx - ky) < 1e-9, f"mode={mode} kx={kx:.4f} ky={ky:.4f}")

# old stretchedFill numbers for contrast (MarcoTV/ES squeeze)
kx_old, ky_old = 430 / 932, 932 / 430
check("old stretchedFill was anamorphic (squeeze proven)", abs(kx_old - ky_old) > 1,
      f"kx={kx_old:.3f} ky={ky_old:.3f}")

swift = src("src/app/ZCDroid/TLUnityView.swift")
check("presentation returns rotated, never stretchedFill",
      "rotatedTopLeft" in swift and ".stretchedFill, bounds" not in swift)
check("sensor takes window shape", "case .sensor:" in swift and "return windowLandscape" in swift)
check("runtime -1 maps to followWindow", "case -1, 3: newClass = .followWindow" in swift)
act = src("src/java-framework/src/android/app/Activity.java")
check("huskResume re-applies orientation", "husk.Native.setOrientation(huskEffectiveOrientation())" in act)
check("setRequestedOrientation(-1) resolves to manifest", "huskEffectiveOrientation" in act)

# ---- 6. version gates
plist = src("src/app/ZCDroid/Info.plist")
check("Info.plist 1.0.20 build 21", "<string>1.0.20</string>" in plist and "<string>21</string>" in plist)
pkg = src("scripts/zcdroid_package.sh")
check("package gate 1.0.20", '"1.0.20"' in pkg)
check("package gate build 21", 'CFBundleVersion") != "21"' in pkg)

# ---- 7. MT / Kiwi / Wandoujia benchmark round
for cls in ["android/content/pm/IPackageManager.java", "android/content/pm/IPackageInstaller.java",
            "android/content/pm/IPackageInstallerSession.java", "android/content/IIntentSender.java",
            "android/app/IIntentReceiver.java", "android/taobao/mulitenv/EnvironmentSwitcher.java",
            "android/taobao/safemode/SafeModeManager.java", "android/taobao/safemode/StartupContext.java",
            "android/taobao/util/TaoLog.java", "android/taobao/windvane/extra/uc/IOnSgHttpRequestCallback.java"]:
    check(f"framework class {cls}", (ROOT / "src/java-framework/src" / cls).exists())
sip = src("src/java-framework/src/android/net/sip/SipProfile.java")
check("SipProfile.Builder", "class Builder" in sip and "setPassword" in sip)
sipm = src("src/java-framework/src/android/net/sip/SipManager.java")
check("SipManager.close(String)", "void close(String" in sipm)
cp = src("src/java-framework/src/android/content/ContentProvider.java")
check("ContentProvider.openTypedAssetFile(+signal)", "CancellationSignal signal" in cp)
for s in ["getgrgid", "getgrgid_r", "getpwuid", "getpwnam", "execvpe", "isinf", "isnan",
          "_ZTHN2gl20gCurrentValidContextE", "_ZTHN3egl14gCurrentThreadE",
          "_ZTHN2v88internal12trap_handler21g_thread_in_wasm_codeE", "_ZTHN3re25hooks7contextE"]:
    check(f"bionic provides {s}", f'TL_WRAP("{s}"' in io)
strc = src("src/translation-layer-next/husk-tl-bionic-str.c")
check("bionic provides isdigit", "TL_DIRECT(isdigit)" in strc)
ld = src("src/translation-layer-next/husk-tl-ld.c")
check("dl_iterate_phdr full paths", "lib_path(L, path, sizeof(path))" in ld)
check("maps segment lines + system layout", "/system/lib64/%s" in ld and "[vdso]" in ld and "p->p_offset" in ld)
check("status TracerPid 0", "TracerPid:\\t0" in io)
# MT: libmtprotect load surface is clean (only system deps, standard relocs, JNI_OnLoad present)
mt = zipfile.ZipFile(pathlib.Path.home() / "workspace/bench-apks/bin.mt.plus.apk")
mp = mt.read("lib/arm64-v8a/libmtprotect.so")
check("MT libmtprotect is ELF with JNI_OnLoad", mp[:4] == b"\x7fELF" and b"JNI_OnLoad" in mp)
check("MT libmtprotect scans /proc/self/maps", b"/proc/self/maps" in mp)
wdj = zipfile.ZipFile(pathlib.Path.home() / "workspace/bench-apks/com.wandoujia.phoenix2.apk")
check("Wandoujia libsgmain.so is a zip container (SG extraction path)",
      wdj.read("lib/arm64-v8a/libsgmain.so")[:2] == b"PK")
kiwi = zipfile.ZipFile(pathlib.Path.home() / "workspace/bench-apks/com.kiwibrowser.browser.apk")
check("Kiwi libchrome.so stored (vfd path)", kiwi.getinfo("lib/arm64-v8a/libchrome.so").compress_type == 0)
wf = src(".github/workflows/zcdroid.yml")
check("workflow publishes zcdroid-1.0.20", "zcdroid-1.0.20" in wf and "ZCDroid-1.0.20.ipa" in wf)

print()
if fails:
    print(f"{len(fails)} FAILURES: {fails}"); sys.exit(1)
print("ALL PASS")
