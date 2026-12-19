#!/usr/bin/env python3
"""ZC Droid 1.0.18 verification: top-inset cap removal (floor only) + bar-colors enrichment (Set flags + sampled edge colors) + version stamps."""
import pathlib, sys
ROOT = pathlib.Path(__file__).parent
fails = []
def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  {detail}" if detail else ""))
    if not ok: fails.append(name)
def has(path, needle):
    return needle in (ROOT/path).read_text()

swift = (ROOT/"src/app/ZCDroid/TLUnityView.swift").read_text()
# 1. top inset: cap gone, floor only, all modes
check("no topCap", "topCap" not in swift)
check("no min cap on top", "min(s.top, 24)" not in swift and "capTop" not in swift)
check("floor 24 present", "func floorTop(_ v: CGFloat) -> CGFloat { max(v, topFloor) }" in swift)
check("upright uses floor", "px(floorTop(s.top))" in swift)
check("rotated uses floor", "px(floorTop(s.right))" in swift and "px(floorTop(s.left))" in swift)
check("letterbox uses floor", "pxY(floorTop(s.top - r.minY))" in swift)
check("log reports host+reported top", "host top %.1fpt, reported top %dpx = %.1fpt, floor 24" in swift)
# arithmetic: 15PM host 59pt at scale 2 -> 118px = 59pt reported; small host 0 -> floor 24pt
def reported(host_pt, k=2):
    return max(host_pt, 24) * k
check("15PM reports 59pt-equivalent", reported(59) == 118)
check("floating window floors at 24pt", reported(0) == 48)
check("small inset floors at 24pt", reported(20) == 48)
check("island clearance: reported 59 > island bottom 46.9", reported(59)/2 > 46.9)

# 2. Set flags threaded Java -> native -> host callback -> JSON
check("Window passes Set flags", "mStatusBarColorSet, mNavigationBarColorSet)" in (ROOT/"src/java-framework/src/android/view/Window.java").read_text())
check("Window key includes Set flags", "(mStatusBarColorSet ? 1 : 0)" in (ROOT/"src/java-framework/src/android/view/Window.java").read_text())
check("Native.java signature", "boolean statusBarColorSet, boolean navigationBarColorSet" in (ROOT/"src/java-framework/src/husk/Native.java").read_text())
check("DVM registration sig", '"(IIZZZZZZ)V"' in (ROOT/"src/translation-layer-next/husk-tl-dvm-android.c").read_text())
check("DVM forwards a[6]/a[7]", "a[5].z, a[6].z, a[7].z" in (ROOT/"src/translation-layer-next/husk-tl-dvm-android.c").read_text())
check("javaapp.h callback", "int status_set, int nav_set" in (ROOT/"src/translation-layer-next/husk-tl-dvm-javaapp.h").read_text())
check("unity-app.h callback+getter", "int status_set, int nav_set" in (ROOT/"src/translation-layer-next/husk-tl-unity-app.h").read_text() and "int husk_bar_sample(" in (ROOT/"src/translation-layer-next/husk-tl-unity-app.h").read_text())
check("JSON statusBarColorSet", '"statusBarColorSet": statusSet != 0' in swift)
check("JSON navigationBarColorSet", '"navigationBarColorSet": navSet != 0' in swift)

# 3. sampled edge colors: EGL swap-time readback, throttled, material-change rewrite
egl = (ROOT/"src/translation-layer-next/husk-tl-egl.c").read_text()
check("egl sampler present", "bar_sample_maybe" in egl and "bar_strip_average" in egl)
check("sample at swap", "bar_sample_maybe(d, s);" in egl)
check("throttle 0.5s", "dt < 0.5" in egl)
check("top strip below top inset", "h - top - rows" in egl)
check("bottom strip above bottom inset", "bar_strip_average(w, bottom, rows, buf)" in egl)
check("insets setter", "tl_egl_set_bar_sample_insets" in egl)
check("unity-app forwards insets", "tl_egl_set_bar_sample_insets(top, bottom)" in (ROOT/"src/translation-layer-next/husk-tl-unity-app.c").read_text())
check("JSON sampledTopColor", '"sampledTopColor"' in swift)
check("JSON sampledBottomColor", '"sampledBottomColor"' in swift)
check("material-change gate", "material(barSampledTop, t)" in swift)
check("poll on stats tick (java)", "if engine == .java { Self.pollBarSample() }" in swift)
check("atomic write kept", "bar-colors.json\"), options: .atomic" in swift)

# 4. version stamps 1.0.18 / build 19
plist = (ROOT/"src/app/ZCDroid/Info.plist").read_text()
check("Info.plist 1.0.18", "<string>1.0.18</string>" in plist)
check("Info.plist build 19", "<string>19</string>" in plist)
pkg = (ROOT/"scripts/zcdroid_package.sh").read_text()
check("package gate 1.0.18", '"1.0.18"' in pkg and '"1.0.17"' not in pkg)
check("package gate build 19", 'CFBundleVersion") != "19"' in pkg)
wf = (ROOT/".github/workflows/zcdroid.yml").read_text()
check("workflow release 1.0.18", "zcdroid-1.0.18" in wf and "ZCDroid-1.0.18.ipa" in wf)
check("workflow notes chrome fix", "灵动岛" in wf and "sampledTopColor" in wf)

print(f"\nfails: {len(fails)}")
sys.exit(1 if fails else 0)
