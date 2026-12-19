#!/usr/bin/env python3
"""1.0.13 verification: presentation geometry incl. interface-shape guard,
plus the nwindow-resize invariant behind the 2048 rotation bug."""
import sys

# Mirrors TLUnityView.presentation() after the 1.0.13 change.
def presentation(bw_pt, bh_pt, scale, locked, wants_landscape, iface_landscape):
    bw = round(bw_pt * scale); bh = round(bh_pt * scale)
    if bw == bh:
        return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
    lk, land = locked, wants_landscape
    if not lk and iface_landscape is not None and iface_landscape != (bw > bh):
        lk, land = True, iface_landscape
    if not lk:
        return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
    if land:
        if bw > bh: return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
        rect_h = bw_pt * bw / bh
        return bh, bw, "letterboxed", (0.0, (bh_pt - rect_h) / 2, float(bw_pt), rect_h)
    if bh > bw: return bw, bh, "upright", (0.0, 0.0, float(bw_pt), float(bh_pt))
    rect_w = bh_pt * bh / bw
    return bh, bw, "letterboxed", ((bw_pt - rect_w) / 2, 0.0, rect_w, float(bh_pt))

def surface_point(px, py, mode, rect, surf, k):
    if mode == "letterboxed":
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
apps = {
    "follow(2048/Calculator/MarcoTV)": (False, False),
    "portrait-locked": (True, False),
    "landscape-locked": (True, True),
}
for aname, (locked, wl) in apps.items():
    for wname, (wp, hp) in windows.items():
        for iface_land in (False, True):
            w, h, mode, rect = presentation(wp, hp, 2, locked, wl, iface_land)
            tag = f"{aname}/{wname}/iface={'land' if iface_land else 'port'}"
            x, y, rw, rh = rect
            # rect inside bounds, centred, aspect == surface aspect
            check(x >= -0.01 and y >= -0.01 and x + rw <= wp + 0.01 and y + rh <= hp + 0.01, f"{tag}: rect outside bounds")
            check(abs((x + rw / 2) - wp / 2) < 0.6 and abs((y + rh / 2) - hp / 2) < 0.6, f"{tag}: rect not centred")
            check(abs(rw / rh - w / h) < 0.01, f"{tag}: rect aspect != surface aspect")
            # surface shape authority
            if locked:
                check((w > h) == wl, f"{tag}: locked surface shape wrong {w}x{h}")
            else:
                # follow: surface follows the interface shape
                check((w > h) == iface_land, f"{tag}: follow surface shape != interface {w}x{h}")
            # touch round-trip
            for fx, fy in [(0,0),(1,0),(0,1),(1,1),(0.5,0.5)]:
                sx, sy = surface_point(x + fx * rw, y + fy * rh, mode, rect, (w, h), 2)
                check(abs(sx - fx * w) <= 1.5 and abs(sy - fy * h) <= 1.5, f"{tag}: touch round-trip ({fx},{fy})")
            print(f"{tag:55s} surface={w}x{h} mode={mode} rect=({x:.0f},{y:.0f},{rw:.0f}x{rh:.0f})")

# The 2048 case explicitly: portrait interface, window resized landscape
w, h, mode, rect = presentation(932, 430, 2, False, False, False)
check((w, h, mode) == (860, 1864, "letterboxed"), f"2048 case: got {w}x{h} {mode}")
print(f"\n2048 case (portrait iface, landscape window): surface={w}x{h} mode={mode} rect={rect} -> upright centred, no crop")

# MarcoTV: phone turns, interface turns with it -> full landscape upright
w, h, mode, rect = presentation(932, 430, 2, False, False, True)
check((w, h, mode) == (1864, 860, "upright"), f"MarcoTV landscape: got {w}x{h} {mode}")
w, h, mode, rect = presentation(430, 932, 2, False, False, False)
check((w, h, mode) == (860, 1864, "upright"), f"MarcoTV portrait: got {w}x{h} {mode}")
print("MarcoTV portrait upright + landscape full-screen: OK")

# nwindow invariant: the C fix must resize the native window with the surface
src = open("src/translation-layer-next/husk-tl-dvm-android.c").read()
body = src[src.index("void tl_javaapp_resize"):src.index("void tl_javaapp_set_night_mode")]
check("tl_nwindow_resize(w, h)" in body, "tl_javaapp_resize does not resize the native window")
print("tl_javaapp_resize -> tl_nwindow_resize: OK (drawable follows surface; no bottom-strip crop)")

print(f"\nfails: {fails}")
sys.exit(1 if fails else 0)
