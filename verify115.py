#!/usr/bin/env python3
"""1.0.15 verification: declared-nothing apps follow the window.

Fix (Jonny 05:20 CST screenshot): MarcoTV (manifest unspecified) in a
landscape window was squeezed into a portrait-width column because
1.0.14 fixed declared-nothing apps at their launch orientation.
Real Android: unspecified = the system decides; the surface resizes
to the window and the app re-lays out. Declared classes unchanged:
portrait-only never rotates/stretches, landscape-only keeps its
stretch-fill fallback, sensor follows the interface. Runtime
nosensor/locked still pin via .fixed. The 1.0.13 nwindow-resize
invariant is retained.
"""
import sys

# Mirrors TLUnityView.presentation() + demandedLandscape() after 1.0.15.
# cls: ("portrait",) ("landscape",) ("sensor",) ("followWindow",) ("fixed", landscape_bool)
def demanded_landscape(cls, iface_landscape, window_landscape):
    if cls[0] == "portrait": return False
    if cls[0] == "landscape": return True
    if cls[0] == "fixed": return cls[1]
    if cls[0] == "followWindow": return window_landscape
    return window_landscape if iface_landscape is None else iface_landscape

def presentation(bw_pt, bh_pt, scale, cls, iface_landscape):
    bw = round(bw_pt * scale); bh = round(bh_pt * scale)
    if bw == bh:
        return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
    short, long = min(bw, bh), max(bw, bh)
    window_land = bw > bh
    surf_land = demanded_landscape(cls, iface_landscape, window_land)
    if surf_land == window_land:
        return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
    if surf_land:
        return long, short, "stretchedFill", (0.0, 0.0, float(bw_pt), float(bh_pt))
    rect_w = bh_pt * short / long
    return short, long, "letterboxed", ((bw_pt - rect_w) / 2, 0.0, rect_w, float(bh_pt))

def surface_point(px, py, mode, rect, surf, k):
    if mode in ("letterboxed", "stretchedFill"):
        x, y, w, h = rect
        cx = min(max(px, x), x + w); cy = min(max(py, y), y + h)
        return (cx - x) / w * surf[0], (cy - y) / h * surf[1]
    return px * k, py * k

fails = 0
def check(cond, msg):
    global fails
    if not cond:
        print("FAIL", msg); fails += 1

windows = {"portrait-window": (430, 932), "landscape-window": (932, 430)}
classes = {
    "portrait-only": ("portrait",),
    "landscape-only": ("landscape",),
    "sensor": ("sensor",),
    "followWindow(MarcoTV/2048/Calculator)": ("followWindow",),
    "fixed-portrait(runtime nosensor)": ("fixed", False),
    "fixed-landscape(runtime locked)": ("fixed", True),
}
for cname, cls in classes.items():
    for wname, (wp, hp) in windows.items():
        for iface_land in (False, True):
            w, h, mode, rect = presentation(wp, hp, 2, cls, iface_land)
            tag = f"{cname}/{wname}/iface={'land' if iface_land else 'port'}"
            x, y, rw, rh = rect
            surf_land = w > h
            check(x >= -0.01 and y >= -0.01 and x + rw <= wp + 0.01 and y + rh <= hp + 0.01, f"{tag}: rect outside bounds")
            check(abs((x + rw / 2) - wp / 2) < 0.6 and abs((y + rh / 2) - hp / 2) < 0.6, f"{tag}: rect not centred")
            if cls[0] == "portrait":
                check(not surf_land, f"{tag}: portrait-only got landscape surface {w}x{h}")
                check(mode != "stretchedFill", f"{tag}: portrait-only stretched")
                if wp > hp:
                    check(mode == "letterboxed" and abs(rh - hp) < 0.6 and rw < wp, f"{tag}: portrait-in-landscape not fill-height letterbox")
                    check(abs(rw / rh - w / h) < 0.01, f"{tag}: portrait rect aspect != surface aspect (stretched!)")
            if cls[0] == "landscape":
                check(surf_land, f"{tag}: landscape-only got portrait surface {w}x{h}")
                if wp < hp:
                    check(mode == "stretchedFill" and (x, y, rw, rh) == (0.0, 0.0, float(wp), float(hp)), f"{tag}: landscape-in-portrait not stretch-fill")
                else:
                    check(mode == "upright", f"{tag}: landscape-in-landscape not upright")
            if cls[0] == "followWindow":
                # Surface always equals the window: full-bleed upright, app re-lays out.
                check((w, h) == (wp * 2, hp * 2), f"{tag}: followWindow surface != window {w}x{h}")
                check(mode == "upright" and (x, y, rw, rh) == (0.0, 0.0, float(wp), float(hp)), f"{tag}: followWindow not full-bleed upright")
            if cls[0] == "fixed":
                check(surf_land == cls[1], f"{tag}: fixed surface flipped {w}x{h}")
                if not cls[1]:
                    check(mode != "stretchedFill", f"{tag}: fixed-portrait stretched")
            if cls[0] == "sensor":
                check(surf_land == iface_land, f"{tag}: sensor surface != interface {w}x{h}")
                if not iface_land:
                    check(mode != "stretchedFill", f"{tag}: sensor-portrait stretched")
            distorted = abs(rw / rh - w / h) >= 0.01
            check(distorted == (mode == "stretchedFill"), f"{tag}: distortion outside fallback (mode={mode})")
            for fx, fy in [(0,0),(1,0),(0,1),(1,1),(0.5,0.5),(0.25,0.75)]:
                sx, sy = surface_point(x + fx * rw, y + fy * rh, mode, rect, (w, h), 2)
                check(abs(sx - fx * w) <= 1.5 and abs(sy - fy * h) <= 1.5, f"{tag}: touch round-trip ({fx},{fy})")
            print(f"{tag:62s} surface={w}x{h} mode={mode} rect=({x:.0f},{y:.0f},{rw:.0f}x{rh:.0f})")

# Named cases
# MarcoTV home (unspecified): portrait window upright portrait; landscape window FULL-WIDTH landscape (the 05:20 fix)
w, h, mode, rect = presentation(430, 932, 2, ("followWindow",), False)
check((w, h, mode) == (860, 1864, "upright"), f"MarcoTV home portrait: {w}x{h} {mode}")
w, h, mode, rect = presentation(932, 430, 2, ("followWindow",), True)
check((w, h, mode) == (1864, 860, "upright") and rect == (0.0, 0.0, 932.0, 430.0), f"MarcoTV home landscape: {w}x{h} {mode} {rect}")
print("\nMarcoTV home: portrait upright; landscape FULL-WIDTH upright (no squeezed column)")
# MarcoTV player asks landscape at runtime
w, h, mode, rect = presentation(932, 430, 2, ("landscape",), True)
check((w, h, mode) == (1864, 860, "upright"), f"MarcoTV player landscape: {w}x{h} {mode}")
w, h, mode, rect = presentation(430, 932, 2, ("landscape",), False)
check((w, h, mode) == (1864, 860, "stretchedFill"), f"MarcoTV player portrait-window fallback: {w}x{h} {mode}")
print("MarcoTV player: landscape fullscreen; portrait window stretch-fill fallback")
# 2048 / Calculator are manifest-unspecified (verified in their APKs): follow window, re-layout like Android.
# A portrait-LOCKED app (declared portrait, or runtime portrait request) is unchanged from 1.0.14:
w, h, mode, rect = presentation(932, 430, 2, ("portrait",), True)
check((w, h, mode) == (860, 1864, "letterboxed"), f"portrait-locked landscape window: {w}x{h} {mode}")
print("portrait-locked app in landscape window: upright aspect-fit, side bars, no stretch (unchanged)")
w, h, mode, rect = presentation(932, 430, 2, ("followWindow",), True)
check(mode == "upright" and w > h, "2048/Calculator landscape window not full-width")
print("2048/Calculator (unspecified) in landscape window: surface resizes, app re-lays out")

# Source assertions
swift = open("src/app/ZCDroid/TLUnityView.swift").read()
check("case followWindow" in swift, "followWindow class missing")
check("default: return .followWindow" in swift, "manifest default not followWindow")
check("case .followWindow: return windowLandscape" in swift, "followWindow demand missing")
check("case .sensor, .followWindow: HuskOrientation.followHost()" in swift, "followWindow mask missing")
check("case -1, 3: newClass = Self.manifestClass(apk, portrait: portrait)" in swift, "runtime release does not return to manifest class")
check("case 5: newClass = .fixed(landscape: false)" in swift, "nosensor pin missing")
check("orientationLocked" not in swift and "wantsLandscape" not in swift, "old lock state remains")
print("Swift: followWindow class + demand + mask + runtime mapping: OK")

app = open("src/app/ZCDroid/ZCDroidApp.swift").read()
check("manifestClass == 2 || manifestClass == -1" in app, "launch mask does not follow host for declared-nothing")
print("ZCDroidApp launch mask: declared-nothing follows host: OK")

csrc = open("src/translation-layer-next/husk-tl-sdl.c").read()
body = csrc[csrc.index("static int tl_orientation_class"):csrc.index("int tl_manifest_orientation")]
check("v == 4 || v == 10 || v == 13 || v == 2) return 2" in body, "C sensor class missing")
check("v == 1 || v == 7 || v == 9 || v == 12) return 1" in body, "C portrait class changed")
check("v == 0 || v == 6 || v == 8 || v == 11) return 0" in body, "C landscape class changed")
print("C tl_orientation_class: portrait=1 landscape=0 sensor=2 declared-nothing=-1")

dsrc = open("src/translation-layer-next/husk-tl-dvm-android.c").read()
dbody = dsrc[dsrc.index("void tl_javaapp_resize"):dsrc.index("void tl_javaapp_set_night_mode")]
check("tl_nwindow_resize(w, h)" in dbody, "tl_javaapp_resize lost nwindow sync")
print("tl_javaapp_resize -> tl_nwindow_resize: retained")

info = open("src/app/ZCDroid/Info.plist").read()
check("<string>1.0.15</string>" in info and "<string>16</string>" in info, "Info.plist not 1.0.15/16")
print("Info.plist: 1.0.15 build 16")

print(f"\nfails: {fails}")
sys.exit(1 if fails else 0)
