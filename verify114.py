#!/usr/bin/env python3
"""1.0.14 verification: orientation-class policy.

Final rule (Jonny 04:58 + 05:00 CST):
(1) portrait-only -> always portrait aspect-fit, never rotate, never stretch
    (landscape window: upright, fills height, side bars).
(2) landscape-only -> landscape; portrait window stretch-fills as fallback.
(3) sensor/both -> follows device (interface) rotation.
Fixed (declared nothing) -> fixed at launch orientation, presented by the
same rules as its fixed shape.
Aspect distortion exists ONLY in case (2)'s fallback. Touch mapping must be
exact under stretch. The 1.0.13 nwindow-resize invariant is retained.
"""
import sys

# Mirrors TLUnityView.presentation() + demandedLandscape() after 1.0.14.
# cls: ("portrait",) ("landscape",) ("sensor",) ("fixed", landscape_bool)
def demanded_landscape(cls, iface_landscape, window_landscape):
    if cls[0] == "portrait": return False
    if cls[0] == "landscape": return True
    if cls[0] == "fixed": return cls[1]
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
    "fixed-portrait(2048/Calculator)": ("fixed", False),
    "fixed-landscape": ("fixed", True),
}
for cname, cls in classes.items():
    for wname, (wp, hp) in windows.items():
        for iface_land in (False, True):
            w, h, mode, rect = presentation(wp, hp, 2, cls, iface_land)
            tag = f"{cname}/{wname}/iface={'land' if iface_land else 'port'}"
            x, y, rw, rh = rect
            surf_land = w > h
            # rect inside bounds, centred
            check(x >= -0.01 and y >= -0.01 and x + rw <= wp + 0.01 and y + rh <= hp + 0.01, f"{tag}: rect outside bounds")
            check(abs((x + rw / 2) - wp / 2) < 0.6 and abs((y + rh / 2) - hp / 2) < 0.6, f"{tag}: rect not centred")
            # class shape authority
            if cls[0] == "portrait":
                check(not surf_land, f"{tag}: portrait-only got landscape surface {w}x{h}")
                check(mode != "stretchedFill", f"{tag}: portrait-only stretched")
                if wp > hp:  # landscape window: aspect-fit, fills height, side bars
                    check(mode == "letterboxed" and abs(rh - hp) < 0.6 and rw < wp, f"{tag}: portrait-in-landscape not fill-height letterbox")
                    check(abs(rw / rh - w / h) < 0.01, f"{tag}: portrait rect aspect != surface aspect (stretched!)")
            if cls[0] == "landscape":
                check(surf_land, f"{tag}: landscape-only got portrait surface {w}x{h}")
                if wp < hp:  # portrait window: stretch-fill fallback, rect == bounds
                    check(mode == "stretchedFill" and (x, y, rw, rh) == (0.0, 0.0, float(wp), float(hp)), f"{tag}: landscape-in-portrait not stretch-fill")
                else:
                    check(mode == "upright", f"{tag}: landscape-in-landscape not upright")
            if cls[0] == "fixed":
                check(surf_land == cls[1], f"{tag}: fixed surface flipped {w}x{h}")
                if not cls[1]:
                    check(mode != "stretchedFill", f"{tag}: fixed-portrait stretched")
            if cls[0] == "sensor":
                check(surf_land == iface_land, f"{tag}: sensor surface != interface {w}x{h}")
                if not iface_land:
                    check(mode != "stretchedFill", f"{tag}: sensor-portrait stretched")
            # distortion ONLY in landscape-surface-in-portrait-window fallback
            distorted = abs(rw / rh - w / h) >= 0.01
            check(distorted == (mode == "stretchedFill"), f"{tag}: distortion outside fallback (mode={mode})")
            # touch round-trip (exact under stretch too)
            for fx, fy in [(0,0),(1,0),(0,1),(1,1),(0.5,0.5),(0.25,0.75)]:
                sx, sy = surface_point(x + fx * rw, y + fy * rh, mode, rect, (w, h), 2)
                check(abs(sx - fx * w) <= 1.5 and abs(sy - fy * h) <= 1.5, f"{tag}: touch round-trip ({fx},{fy})")
            print(f"{tag:58s} surface={w}x{h} mode={mode} rect=({x:.0f},{y:.0f},{rw:.0f}x{rh:.0f})")

# Named cases
w, h, mode, rect = presentation(932, 430, 2, ("fixed", False), True)
check((w, h, mode) == (860, 1864, "letterboxed"), f"2048 landscape window: {w}x{h} {mode}")
print("\n2048 (fixed portrait) in landscape window: upright aspect-fit, side bars, no stretch")
w, h, mode, rect = presentation(430, 932, 2, ("landscape",), False)
check((w, h, mode) == (1864, 860, "stretchedFill"), f"landscape-only portrait window: {w}x{h} {mode}")
print("landscape-only in portrait window: stretch-fill fallback, touch exact")
w, h, mode, rect = presentation(932, 430, 2, ("landscape",), True)
check((w, h, mode) == (1864, 860, "upright"), f"landscape-only landscape window: {w}x{h} {mode}")
print("landscape-only in landscape window: true upright fullscreen")
# MarcoTV: fixed-portrait home; player asks landscapeOnly at runtime
w, h, mode, rect = presentation(430, 932, 2, ("fixed", False), False)
check((w, h, mode) == (860, 1864, "upright"), f"MarcoTV home portrait: {w}x{h} {mode}")
w, h, mode, rect = presentation(932, 430, 2, ("landscape",), True)
check((w, h, mode) == (1864, 860, "upright"), f"MarcoTV player landscape: {w}x{h} {mode}")
print("MarcoTV: portrait home upright, player landscape fullscreen")
# Sensor rotates with device
w1 = presentation(430, 932, 2, ("sensor",), False)
w2 = presentation(932, 430, 2, ("sensor",), True)
check(w1[1] > w1[0] and w2[0] > w2[1], "sensor did not rotate with device")
print("sensor app rotates with device: OK")

# C class mapping: sensor family distinct from unspecified
csrc = open("src/translation-layer-next/husk-tl-sdl.c").read()
body = csrc[csrc.index("static int tl_orientation_class"):csrc.index("int tl_manifest_orientation")]
check("v == 4 || v == 10 || v == 13 || v == 2) return 2" in body, "C sensor class missing")
check("v == 1 || v == 7 || v == 9 || v == 12) return 1" in body, "C portrait class changed")
check("v == 0 || v == 6 || v == 8 || v == 11) return 0" in body, "C landscape class changed")
print("C tl_orientation_class: portrait=1 landscape=0 sensor=2 fixed=-1")

# Swift runtime mapping: release returns to manifest class
swift = open("src/app/ZCDroid/TLUnityView.swift").read()
check("case -1, 3: newClass = Self.manifestClass(apk, portrait: portrait)" in swift, "runtime release does not return to manifest class")
check("case 2, 4, 10, 13: newClass = .sensor" in swift, "runtime sensor mapping missing")
check(".stretchedFill, bounds" in swift or "stretchedFill, bounds" in swift, "stretch-fill presentation missing")
check("orientationLocked" not in swift and "wantsLandscape" not in swift, "old lock state remains")
print("Swift runtime mapping + old lock state removed: OK")

# nwindow invariant retained from 1.0.13
dsrc = open("src/translation-layer-next/husk-tl-dvm-android.c").read()
dbody = dsrc[dsrc.index("void tl_javaapp_resize"):dsrc.index("void tl_javaapp_set_night_mode")]
check("tl_nwindow_resize(w, h)" in dbody, "tl_javaapp_resize lost nwindow sync")
print("tl_javaapp_resize -> tl_nwindow_resize: retained")

print(f"\nfails: {fails}")
sys.exit(1 if fails else 0)
