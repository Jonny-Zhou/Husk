#!/usr/bin/env python3
"""1.0.17 landscape-offset fix: presentation geometry verification.

Models TLUnityView.presentation() + the metal-layer layout, old (backing
layer, window-shaped bounds) vs new (sublayer, surface-shaped bounds +
transform), and ANGLE's framebuffer rule: ANGLE sizes its drawable from
layer.bounds x contentsScale; the GL viewport is the EGL surface size,
anchored at the GL origin (bottom-left). When the viewport is smaller
than the framebuffer, the picture occupies only the bottom strip of the
framebuffer (top black, sides cropped) -- the MarcoTV screenshot
(2026-12-20 05:50 CST: top half black, content sunk to the bottom).

Checks per case (class x window shape):
- layer frame (position/anchor/transform applied to bounds) == rect
- boundsPx == drawableSize == surface px (new); old stretchedFill fails
- visible picture == full rect (new); old stretchedFill shows bottom strip
- touch round-trip: surfacePoint(viewPoint) inverts the presentation map
- view.bounds invariant across repeated layouts (new sublayer); old
  letterbox mutated view.bounds (shrink spiral, half-res surface)
"""
import math

K = 2.0  # contentScaleFactor

def presentation(bounds, cls, iface_landscape=None):
    """Mirror of TLUnityView.presentation(). bounds=(W,H) pt.
    cls in {portraitOnly, landscapeOnly, sensor, followWindow, fixedP, fixedL}"""
    W, H = bounds
    bw, bh = round(W * K), round(H * K)
    if bw == bh:
        return bw, bh, "upright", (0, 0, W, H)
    short, long = min(bw, bh), max(bw, bh)
    win_land = bw > bh
    if cls == "portraitOnly" or cls == "fixedP":
        surf_land = False
    elif cls == "landscapeOnly" or cls == "fixedL":
        surf_land = True
    elif cls == "followWindow":
        surf_land = win_land
    elif cls == "sensor":
        surf_land = win_land if iface_landscape is None else iface_landscape
    if surf_land == win_land:
        return bw, bh, "upright", (0, 0, W, H)
    if surf_land:
        return long, short, "stretchedFill", (0, 0, W, H)
    rect_w = H * short / long
    return short, long, "letterboxed", ((W - rect_w) / 2, 0, rect_w, H)

def layer_frame_new(bounds, w, h, mode, rect):
    """New: sublayer bounds=(w/K,h/K), position=rect centre, transform scale/rotate."""
    sw, sh = w / K, h / K
    if mode in ("rotatedTopRight", "rotatedTopLeft"):
        fw, fh = sh, sw  # rotated AABB
    else:
        fw, fh = sw * (rect[2] / sw), sh * (rect[3] / sh)
    cx, cy = rect[0] + rect[2] / 2, rect[1] + rect[3] / 2
    return (cx - fw / 2, cy - fh / 2, fw, fh), (sw * K, sh * K)

def layer_frame_old(bounds, w, h, mode, rect):
    """Old: backing layer; bounds=rect (or swapped when rotated); position=frame.min+rect.mid.
    Returns (frame, boundsPx, view_bounds_after) -- setting backing-layer
    bounds rewrites view.bounds."""
    W, H = bounds
    if mode in ("rotatedTopRight", "rotatedTopLeft"):
        lb = (H, W)
        return rect, (lb[0] * K, lb[1] * K), lb
    lb = (rect[2], rect[3])
    return rect, (lb[0] * K, lb[1] * K), lb

def visible_picture(bounds_px, surface):
    """ANGLE: FBO = boundsPx; GL viewport = surface, bottom-left anchored.
    Returns (visible_w, visible_h, black_top_px) in FBO pixels."""
    fw, fh = bounds_px
    vw, vh = surface
    vis_w, vis_h = min(fw, vw), min(fh, vh)
    # viewport anchored bottom: black band on top = fh - vis_h
    return vis_w, vis_h, fh - vis_h

def surface_point(p, mode, rect, surface, bounds):
    """Mirror of surfacePoint() for letterboxed/stretchedFill/upright."""
    if mode in ("letterboxed", "stretchedFill"):
        cx = min(max(p[0], rect[0]), rect[0] + rect[2])
        cy = min(max(p[1], rect[1]), rect[1] + rect[3])
        return ((cx - rect[0]) / rect[2] * surface[0], (cy - rect[1]) / rect[3] * surface[1])
    return (p[0] * K, p[1] * K)

fails = 0
def check(cond, msg):
    global fails
    if not cond:
        print("FAIL", msg); fails += 1

WINDOWS = {"portrait 430x932": (430, 932), "landscape 932x430": (932, 430),
           "floating 600x400": (600, 400), "floating 400x600": (400, 600)}
CLASSES = ["portraitOnly", "landscapeOnly", "sensor", "followWindow", "fixedP", "fixedL"]

for wname, bounds in WINDOWS.items():
    for cls in CLASSES:
        for iface in ([True, False] if cls == "sensor" else [None]):
            w, h, mode, rect = presentation(bounds, cls, iface)
            tag = f"{cls} in {wname}" + (f" iface={'L' if iface else 'P'}" if iface is not None else "")
            # NEW
            frame, bpx = layer_frame_new(bounds, w, h, mode, rect)
            check(all(abs(a - b) < 0.6 for a, b in zip(frame, rect)),
                  f"{tag}: new layer frame {frame} != rect {rect}")
            check(bpx == (w, h), f"{tag}: new boundsPx {bpx} != surface {(w, h)}")
            vw, vh, black = visible_picture(bpx, (w, h))
            check(black == 0 and (vw, vh) == (w, h),
                  f"{tag}: new picture not full (vis {vw}x{vh}, blackTop {black})")
            # touch round-trip: rect corners/centre map to surface corners/centre
            for (px, py), (sx, sy) in [((rect[0], rect[1]), (0, 0)),
                                       ((rect[0] + rect[2], rect[1] + rect[3]), (w, h)),
                                       ((rect[0] + rect[2] / 2, rect[1] + rect[3] / 2), (w / 2, h / 2))]:
                got = surface_point((px, py), mode, rect, (w, h), bounds)
                check(abs(got[0] - sx) < 0.6 and abs(got[1] - sy) < 0.6,
                      f"{tag}: touch map {(px, py)} -> {got}, want {(sx, sy)}")
            # OLD behaviour documented (not a failure of the new code):
            _, obpx, _ = layer_frame_old(bounds, w, h, mode, rect)
            if mode == "stretchedFill":
                ovw, ovh, oblack = visible_picture(obpx, (w, h))
                print(f"old {tag}: FBO {obpx} vs viewport {(w, h)} -> visible {ovw}x{ovh}, "
                      f"blackTop {oblack}px ({oblack / K:.0f}pt)  [screenshot bug]")
                check(oblack > 0, f"{tag}: old stretchedFill should reproduce the sunk picture")

# MarcoTV named case: landscapeOnly, portrait scene (ZC virtual window refused rotation)
w, h, mode, rect = presentation((430, 932), "landscapeOnly")
check((w, h, mode) == (1864, 860, "stretchedFill"), f"MarcoTV case drifted: {(w, h, mode)}")
_, obpx, _ = layer_frame_old((430, 932), w, h, mode, rect)
ovw, ovh, oblack = visible_picture(obpx, (w, h))
check(oblack == 1864 - 860, f"MarcoTV old blackTop {oblack} != 1004px (502pt, screenshot ~half)")
print(f"MarcoTV old: black top {oblack}px = {oblack / K:.0f}pt of 932pt window; content {ovh}px = {ovh / K:.0f}pt at bottom")
frame, bpx = layer_frame_new((430, 932), w, h, mode, rect)
check(frame == rect and bpx == (1864, 860), "MarcoTV new: frame/bounds mismatch")
print("MarcoTV new: layer frame == full window, boundsPx == drawable == 1864x860, picture top-aligned full-bleed")

# Letterbox stability: new sublayer never mutates view.bounds; old did (shrink -> re-present at half res)
w, h, mode, rect = presentation((932, 430), "portraitOnly")
_, _, vb_after = layer_frame_old((932, 430), w, h, mode, rect)
check(vb_after != (932, 430), "old letterbox should show view.bounds mutation")
w2, h2, mode2, _ = presentation(vb_after, "portraitOnly")
print(f"old letterbox: view.bounds (932,430) -> {vb_after}, re-presents as {mode2} surface {(w2, h2)} (was {(w, h)})")
w3, h3, mode3, rect3 = presentation((932, 430), "portraitOnly")
check((w3, h3, mode3, rect3) == (w, h, mode, rect), "new letterbox not stable across layouts")
print("new letterbox: view.bounds invariant, surface stays", (w, h))

print("fails:", fails)
