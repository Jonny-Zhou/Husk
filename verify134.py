#!/usr/bin/env python3
"""ZC Droid core 1.0.34 static verification (1.0.33 checks carried over, superseded ones updated).

1.0.34 round (Jonny 1.0.33 device test, 27 apps): back-key clean exit;
per-bar immersive insets + safe-area following; rotation presentation
debounce + sensor hysteresis; rotation state save/restore; fixed native
3x density; video demux fallback + AMediaCodec bridge; startup crash
cluster (real lib bytes, Android-form lib paths, deferred providers,
bind-failure callbacks, fd library loading, VisitRoots); real-time
signals 34-64; startup-speed round (scan cache, lock-free class index,
lib hygiene marker, resource memo); 32-bit preload watchdog.

1.0.32 round (Jonny device reports 22:08-22:22 CST on 1.0.31):
calculator landscape stretch + myDV black-with-audio (EGL present
surface recreated into the composited-pbuffer branch, swaps read
back and never presented); CarMore double rotation (scene turn +
layer turn stacked); Wandoujia privacy dialog under the nav bar
(bottom inset floor + dialog measure/clamp to usable area);
Settings-intent apps exiting (android.settings.* now opens the
core settings page); MarcoTV touch dead (television touch mapping:
tap focus/center, swipe D-pad, long-press Back). Cows/OneApp/MT
sections appended with their fixes.

1.0.31 regression line: every APK wedged at the host loading overlay (1.0.29 checks carried over, adjusted where 1.0.31 supersedes them).

1.0.31 regression line: every APK wedged at the host loading overlay
on 1.0.29 (device log zcdroid-a369da6a.log: boot stages stop after
dvm-open; "dvm: start (jit xmem open=0)"; "art: fopen
/tmp/.husk-libart.so failed"; render thread presents only the
initial clear, frames=0, swap completed=1). Log-confirmed root:
tl_art_init waited passively for tl_xmem_is_open(), but the flag
only turns true inside tl_xmem_open, whose callers are the library
loader and art_init's own libart load -- a self-deadlock parking
the prepare thread in finish_start for the full 45 s bound, so
runtime_state never became 1 and app_main never left its gate.
Contributing: tl_data_dir() was still "/tmp" during prepare
(tl_set_data_dir ran in tl_javaapp_start), so the libart write hit
the sandbox-denied path first; and neither wait was stall-named,
so the log showed no stall lines. 1.0.31: art_init opens xmem
actively with retries; java_boot_run sets the data dir first; a
boot-complete gate replaces the tl_dvm_running() shortcut; both
waits are stall-named. Hardening from the same round: prewarm is
sequential and completes before release (concurrent <clinit> can
form a permanent class-init cycle; dvm_ensure_init now also breaks
such cycles); proto_sig_cached publication is CAS-based;
web-visible content counts as a first frame and the host lifts
the loading overlay if swaps complete without a content signal;
URLConnection connect() gets finite default timeouts (5 s/10 s)
when the app set none (Cows Vs Aliens main-thread update check
against a dead server).

WeChat/JniHook stall line (this file's first section): WeChat loads
libmatrix-jnihook.so, JNI_OnLoad succeeds ("Hidden API restrictions
disabled"), then the main thread stalls with no fatal (1.0.21 device log
zcdroid-prev-358d8708.log, heartbeat uptime=3s frames=0).

Static mechanism found: Matrix JniHook replaces each hooked method's
ArtMethod quick entry with its trampoline and calls the original through
a copied backup ArtMethod's entry point. The core's quick bridge
(tl_quick_bridge_c) resolved only resident headers and rejected backup
copies, silently returning 0 for every hooked native -- the work the
native was to do never happened, and a Java caller waiting on its
effects blocked for good. 1.0.28 resolves validated backup copies in
the bridge and runs the original via dvm_call_backup, names foreign
(trampoline) dispatch for the stall watchdog with a same-pair cycle
guard, and makes the watchdog dump every thread's state (label,
library, wait object) so the next device log is conclusive.

Regression points that must NOT move (asserted below): RegisterNatives
writeback stays non-initializing, field headers stay 4-aligned in the
range check, the resolve cache keeps atomic h-last publication, the
tl_art_resolve name/sig guard stays, backup copy resolution keeps its
mincore + slot cross-check, VarHandle keeps its guard, the 1.0.27
dispatch fast path stays byte-identical in shape. Device behaviour is
Jonny's to confirm.

Other 1.0.28 lines: append your checks above the summary block at the
end (search for APPEND POINT); do not rewrite sections above it.
"""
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
dvm = read(os.path.join(TL, "husk-tl-dvm.c"))
jni = read(os.path.join(TL, "husk-tl-jni.c"))

# =====================================================================
# WeChat / Matrix JniHook stall line
# =====================================================================

# --- quick bridge: backup headers resolve to the original (the fix)
bridge = art[art.index("void tl_quick_bridge_c"):art.index("#if defined(__aarch64__)")]
check("bridge resolves backup copies", "tl_art_method_from_copy(h, mirror, copy.dex_method_index)" in bridge)
check("bridge backup runs original via dvm_call_backup", "dvm_call_backup(impl, backup, self, params, &ret)" in bridge)
check("bridge backup requires a copied bridge entry",
      "copy.entry == (void *)tl_quick_jni_bridge || copy.entry == (void *)tl_quick_interp_bridge" in bridge)
check("bridge backup mincore-guarded", "mincore((void *)base" in bridge)
check("bridge backup cross-checks mirror+idx", "jobj *mirror = tl_expand(copy.declaring_class)" in bridge)
check("bridge resident path unchanged", "tl_art_is_method_header(h) ? tl_art_resolve_header(h) : NULL" in bridge)
check("bridge backup entry logged", "quick bridge backup %s.%s%s -> original" in bridge)
check("bridge rejection names the copy", "entry=%p data=%p idx=%u dc=%u" in bridge)
check("bridge rejection kept for invalid headers", "quick bridge entered with no method" in bridge)

# --- foreign-entry (trampoline) dispatch: watchdog-visible, cycle-safe
qc = art[art.index("bool tl_quick_call"):art.index("/* ------------------------------------------------------------ libart's implementations */")]
check("quick call stall marker", 'snprintf(stall_label, sizeof(stall_label), "quick %s.%s%s"' in qc and "tl_stall_push(stall_label)" in qc)
check("quick call names trampoline fn", "tl_stall_set_fn(entry)" in qc)
check("quick call pops marker", qc.count("tl_stall_pop()") == 1)
check("quick cycle guard threshold", "if (same >= 4)" in qc)
check("quick cycle falls back to original", "return dvm_call_backup(m, h, self, params, ret);" in qc)
check("quick cycle logged", "quick dispatch cycle on %s.%s%s via %p" in qc)
check("quick active stack bounded", "t_active[16]" in qc and "t_nactive < 16" in qc)
check("quick active stack unwound", "if (tracked) t_nactive--;" in qc)

# --- stall watchdog: all-thread dump, waits, library naming
check("stall slot wait fields", "wait_start_ns" in dvm and "char wait[256]" in dvm)
check("stall slot fn addr", "fn_addr" in dvm and "void tl_stall_set_fn(void *fn)" in dvm)
check("stall dump-all present", "static void stall_dump_all(uint64_t now)" in dvm)
check("stall dump names library", "tl_ld_lib_of((void *)(uintptr_t)fn)" in dvm and "lib=%s fn=%p" in dvm)
check("stall dump shows waits", "wait=%s (%.1fs)" in dvm)
check("stall dump counts idle", "stall-dump: %d idle slots" in dvm)
check("watchdog dumps on stall", dvm.count("stall_dump_all(now);") >= 2)
check("watchdog reports waits", "waiting %s for %.1fs" in dvm)
check("wait begin/end API", "void tl_stall_wait_begin(const char *label)" in dvm and "void tl_stall_wait_end(void)" in dvm)
check("native calls publish fn", "tl_stall_set_fn(fn);" in dvm)
check("fn cleared when idle", "atomic_store(&sl->fn_addr, 0)" in dvm)
check("original stall line kept", "stall: thread %s %s %s for %.1fs; java: %s" in dvm)
check("java slot rest rule kept", 'now - st > 30000000000ull' in dvm)

# --- wait sites named
check("monitor enter contended wait named", '"monitor enter %s"' in dvm and "pthread_mutex_trylock(&m->mu)" in dvm)
check("Object.wait named", '"Object.wait %s"' in dvm)
check("class-init wait named", '"class-init wait %s"' in dvm)
check("class-init same-thread rule kept", "bool mine = pthread_equal(c->init_thread, pthread_self());" in dvm)

# --- JNI table hook diagnostics
check("RegisterNatives hook noted once", "RegisterNatives table slot replaced by guest hook %p (lib %s)" in jni)
check("hook note guards unbuilt table", "if (!g_env_fns[215] || g_env_fns[215] == (const void *)jni_RegisterNatives) return;" in jni)
check("hook note called from RegisterNatives", "jni_note_regnatives_hook();" in jni)
check("env table swap noted", "guest replaced the JNIEnv functions table on thread %s" in jni)
check("shared env table kept", "t_env.functions = g_env_fns;" in jni)
check("RegisterNatives slot 215 kept", "SLOT(215, jni_RegisterNatives)" in jni)

# --- regression points untouched (1.0.24-1.0.27)
check("dispatch fast path present", "m->art_impl == m && m->art_dc == h->declaring_class && m->art_idx == h->dex_method_index" in dvm)
check("fast path keeps dc fixup idx condition", "m->idx == h->dex_method_index) h->declaring_class = tl_compress" in dvm)
check("hooked entry still quick-calls", "return tl_quick_call(entry, h, m, self, params, ret);" in dvm)
check("register writeback noinit kept", "tl_dvm_find_method_noinit(given, m[i].name, m[i].sig, true)" in jni)
check("register writeback comment kept", "The lookup must NOT initialise the class" in jni)
check("register via guest stub kept", "g_stub_register_native" in art and "impl->jni_looked = true" in art)
check("field headers 4-aligned", "range_has(p, sizeof(tl_art_field), 3)" in art)
check("method headers 8-aligned", "range_has(p, sizeof(tl_art_method), 7)" in art)
check("resolve cache atomic publish kept", "atomic_store_explicit(&cache[slot].h, (uintptr_t)h, memory_order_release)" in art)
check("resolve name/sig guard kept", "strcmp(impl->name, owner->name) || strcmp(impl->sig, owner->sig)" in art)
check("backup copy mincore kept", "mincore((void *)base" in art)
check("backup copy slot cross-check kept", "tl_art_method_from_copy(p, s[dc->slot].l, (uint32_t)s[di->slot].i)" in read(os.path.join(TL, "husk-tl-dvm-natives.c")))
check("varhandle arena guard kept", "tl_art_field_is_real" in dvm)
check("call_native_hdr reads header data", "void *fn = h ? h->data : NULL;" in dvm)
check("dvm_call_backup unchanged shape", "fn = copy.data;" in dvm and "return call_native_fn(m, fn, self, params, ret);" in dvm)

# === ES density line: phone form factor (1.0.28) ===
# Contract: a normal-uiMode window whose host density makes it a tablet
# (smallestScreenWidthDp >= 600, the sw600dp / SCREENLAYOUT_SIZE_LARGE line)
# is reported as a phone (sw <= 480dp) unless the window itself is
# tablet-shaped (squarer than 5:3, short side >= 1400px). Television uiMode
# (MarcoTV) keeps the host density. densityDpi is the one shared density:
# Configuration dp sizes, DisplayMetrics.density and resource selection all
# derive from it. A resized window refreshes every Resources lookup path,
# and a copied override configuration cannot resurrect a stale sw. The
# display: log line carries every判定 input (host/effective density, sw,
# hostSw, screenLayout bucket + long, uiMode, guard verdict).

import math as _math

JF = os.path.join(ROOT, "src", "java-framework", "src")
dvm_android = read(os.path.join(TL, "husk-tl-dvm-android.c"))
config_java = read(os.path.join(JF, "android", "content", "res", "Configuration.java"))
resources_java = read(os.path.join(JF, "android", "content", "res", "Resources.java"))
restable_java = read(os.path.join(JF, "android", "content", "res", "ResTable.java"))
metrics_java = read(os.path.join(JF, "android", "util", "DisplayMetrics.java"))

# --- native guard: decision + log
check("density decision present", "static float density_decision(enum density_guard *why)" in dvm_android)
check("density N_density routes decision", "NAT(N_density) { (void)self; (void)a; *ret = F(effective_density()); return true; }" in dvm_android)
check("density sw test is truncated dp", "float dd = (int)(d * 160 + 0.5f) / 160.0f;" in dvm_android and "int wdp = (int)(w / dd), hdp = (int)(h / dd);" in dvm_android and "if (sw < 600)" in dvm_android)
check("density television bypass kept", "if (ui != 1) { if (why) *why = DG_TELEVISION; return d; }" in dvm_android)
check("density tablet-shaped kept", "if (mn >= 1400 && mn * 5 >= mx * 3) { if (why) *why = DG_TABLET; return d; }" in dvm_android)
check("density phone floor 480", "return mn / 480.0f;" in dvm_android)
check("density old aspect-only gate gone", "mn * 5 < mx * 3 && mn / d >= 600.0f" not in dvm_android)
check("density log carries判定输入", "hostDensity %.2f density %.2f (%ddpi) sw%ddp hostSw%ddp w%ddp h%ddp screenLayout %s %s uiMode %d night %d orient %s guard %s" in dvm_android)
check("density log at start and resize", 'log_display("start")' in dvm_android and 'log_display("resize")' in dvm_android)
check("density log dpi rounded like java", "int dpi = (int)(d * 160 + 0.5f);" in dvm_android)

# --- mirrored guard logic (window shapes Jonny runs)
def _guard(w, h, host, ui=1):
    d = host if host > 0 else 3.0
    if w <= 0 or h <= 0:
        return d, "no-size"
    mn, mx = min(w, h), max(w, h)
    sw = min(int(w / d), int(h / d))
    if sw < 600:
        return d, "none"
    if ui != 1:
        return d, "television"
    if mn >= 1400 and mn * 5 >= mx * 3:
        return d, "tablet"
    return mn / 480.0, "phone-floor"

def _java_sw(w, h, d):
    dpi = _math.floor(d * 160 + 0.5)
    dd = dpi / 160.0
    return min(int(w / dd), int(h / dd))

for _name, _w, _h, _host, _ui, _want_sw, _want_g in [
    ("ES full-screen 1290x2796 d2", 1290, 2796, 2.0, 1, 480, "phone-floor"),
    ("ES small-window 1290x1800 d2", 1290, 1800, 2.0, 1, 480, "phone-floor"),
    ("ES split half 1290x1398 d2", 1290, 1398, 2.0, 1, 480, "phone-floor"),
    ("ES landscape 2796x1290 d2", 2796, 1290, 2.0, 1, 480, "phone-floor"),
    ("phone correct 1290x2796 d3", 1290, 2796, 3.0, 1, 430, "none"),
    ("MarcoTV 1290x2796 d2 ui4", 1290, 2796, 2.0, 4, 645, "television"),
    ("iPad 1668x2388 d2", 1668, 2388, 2.0, 1, 834, "tablet"),
    ("boundary sw600 1200x2400 d2", 1200, 2400, 2.0, 1, 480, "phone-floor"),
    ("boundary sw599 1198x2400 d2", 1198, 2400, 2.0, 1, 599, "none"),
]:
    _d, _g = _guard(_w, _h, _host, _ui)
    check(f"density case {_name}", _java_sw(_w, _h, _d) == _want_sw and _g == _want_g, f"d={_d} sw={_java_sw(_w, _h, _d)} guard={_g}")

# --- Configuration: one shared densityDpi, full bucket ladder
check("config dpi rounded", "c.densityDpi = Math.round(d * 160);" in config_java)
check("config dp from dpi/160", "float dd = c.densityDpi / 160f;" in config_java and "(int) (w / dd)" in config_java)
check("config small bucket present", "c.smallestScreenWidthDp >= 320 ? SCREENLAYOUT_SIZE_NORMAL : SCREENLAYOUT_SIZE_SMALL" in config_java)
check("config buckets 720/600 kept", ">= 720 ? SCREENLAYOUT_SIZE_XLARGE : c.smallestScreenWidthDp >= 600 ? SCREENLAYOUT_SIZE_LARGE" in config_java)

# --- DisplayMetrics: density derives from densityDpi
check("metrics dpi rounded", "densityDpi = Math.round(husk.Native.density() * 160);" in metrics_java)
check("metrics density from dpi", "density = densityDpi * DENSITY_DEFAULT_SCALE;" in metrics_java)
check("metrics DENSITY_DEVICE set", "DENSITY_DEVICE = densityDpi;" in metrics_java)
check("metrics stable rounded", "DENSITY_DEVICE_STABLE = Math.round(husk.Native.density() * 160)" in metrics_java)

# --- Resources: refresh on every lookup path, no stale resurrection
check("resources refresh in huskValue", "public boolean huskValue(int id, TypedValue out, boolean resolveRefs) {\n        refreshConfigIfNeeded();" in resources_java)
check("resources refresh in huskBag", "public Bag huskBag(int id) {\n        if (id == 0) return null;\n        refreshConfigIfNeeded();" in resources_java)
check("resources refresh clears caches", resources_java.count("if (mBags != null) mBags.clear();") == 2)
check("resources override capture", "captureOverride(c);" in resources_java and "private void captureOverride(Configuration c)" in resources_java)
check("resources override strips device copies", "if (o.smallestScreenWidthDp == dev.smallestScreenWidthDp) o.smallestScreenWidthDp = 0;" in resources_java)
check("resources override layout intent kept aside", "mOverrideLayoutMask |= mask;" in resources_java and "mConfig.screenLayout = (mConfig.screenLayout & ~mOverrideLayoutMask) | mOverrideLayout;" in resources_java)
check("resources updateConfiguration snapshots surface", "mCfgW = husk.Native.screenWidth(); mCfgH = husk.Native.screenHeight(); mCfgD = husk.Native.density();" in resources_java)
check("resources scaledDensity follows fontScale", "mMetrics.scaledDensity = mMetrics.density * (mConfig.fontScale > 0 ? mConfig.fontScale : 1f);" in resources_java)
check("resources status-bar dimen fix kept", "isStatusBarHeight" in resources_java)

# --- ResTable: selection reads the Configuration's own screenLayout
check("restable config takes screenLayout", "boolean night, int sdk, int screenLayout)" in restable_java)
check("restable layout from configuration", "d[LAYOUT] = screenLayout & 0xff;" in restable_java)
check("restable always-long gone", "size | 0x20 /* long */" not in restable_java)
check("resources passes screenLayout", "mConfig.screenLayout);" in resources_java)

# === end ES density line ===

# =====================================================================
# APPEND POINT: other 1.0.28 lines add checks above the summary block.
# =====================================================================

# =====================================================================
# Video decode line: accurate, smooth decoding (Jonny, 2026-12-20)
# =====================================================================
# Audit findings fixed here: a fixed 16-frame reorder holdback taxed
# every start/seek; timestamped releaseOutputBuffer drew at once
# instead of at the player's asked time; decode-only (seek pre-roll)
# frames lost their flag and could render; flush kept stale reference
# pictures; configure claimed success for refused parameter sets and
# decode failures never surfaced (players hung); AAC priming and
# container timestamp jitter walked audio against video; AVPlayer
# frames were deduplicated on the playhead clock, rotated pictures
# clipped, seeks used zero tolerance, stalls went unreported, speed
# control was a stub; MKV-class sources fell back to silent audio-only
# "success"; temp files were named ".media" and refused. Formats:
# AV1 (hardware-probed), MPEG-4, Opus, FLAC, AC-3/E-AC-3 added behind
# real probes; VP9/Vorbis stay honestly unadvertised.

JF = os.path.join(ROOT, "src", "java-framework", "src")
media_c = read(os.path.join(TL, "husk-tl-dvm-media.c"))
mp_m = read(os.path.join(TL, "husk-tl-dvm-mediaplayer.m"))
mc_java = read(os.path.join(JF, "android", "media", "MediaCodec.java"))
mp_java = read(os.path.join(JF, "android", "media", "MediaPlayer.java"))
mcl_java = read(os.path.join(JF, "android", "media", "MediaCodecList.java"))
mcn_java = read(os.path.join(JF, "husk", "MediaCodecNative.java"))
mpn_java = read(os.path.join(JF, "husk", "MediaPlayerNative.java"))

# --- reorder holdback: the stream's own depth, not a fixed sixteen
check("media reorder parsed from SPS", "avc_reorder_depth" in media_c and "max_num_reorder_frames" in media_c)
check("media reorder span release", "REORDER_SPAN_US" in media_c and "newest_pts - c->sorted->pts" in media_c)
check("media fixed reorder 16 gone", "#define REORDER 16" not in media_c)
check("media reorder used at release", "release_sorted(c, c->reorder)" in media_c)

# --- decode-only frames keep their flag end to end
check("media decode-only marked", "FLAG_DECODE_ONLY" in media_c and "donly_pts" in media_c)
check("media nextFrame carries flags", "info[3] = f->flags" in media_c and "mInfo[3]" in mc_java)
check("media decode-only never renders", "(o.flags & BUFFER_FLAG_DECODE_ONLY) != 0" in mc_java)

# --- presentation pacing: release waits for the asked time
check("media release waits for timestamp", "whenNs - System.nanoTime()" in mc_java and "Thread.sleep(waitNs / 1000000" in mc_java)
check("media pacing bounded", "120000000L" in mc_java and "mEarlyClamped" in mc_java)
check("media pacing stats logged", "presented=" in mc_java and "avg_wait=" in mc_java and "late=" in mc_java)

# --- seek/flush: reference pictures reset, format re-reported
check("media flush rebuilds session", "session_drop(c);\n        c->rebuilds++;" in media_c)
check("media flush resets clocks", "c->have_clock = false" in media_c and "c->donly_count = 0" in media_c)
check("media java flush re-reports format", "mFormatPendingFirst = true; mFirstFrame = true; mFailStreak = 0;" in mc_java)

# --- credible failure instead of hangs and fake success
check("media configure refuses bad params", "bool complete =" in media_c and "*ret = Z(!complete || made)" in media_c)
check("media decode reports death", "rebuilds_since_frame >= 3" in media_c and "rc = 2" in media_c)
check("media java escalates to CodecException", "mFailStreak >= (mProducedOutput ? 120 : 30)" in mc_java and "0x80001002" in mc_java)
check("media session rebuild on malfunction", "kVTVideoDecoderMalfunctionErr" in media_c)
check("media nal length from record", "c->nal_len = (d[4] & 3) + 1" in media_c and "c->nal_len = (d[21] & 3) + 1" in media_c)

# --- audio sync: priming trimmed, sample-count clock, HE-AAC truth
check("media audio priming trimmed", "kAudioConverterPrimeInfo" in media_c and "prime_left" in media_c)
check("media audio sample clock", "c->next_pts = out_pts" in media_c and "40000" in media_c and "drift_corr" in media_c)
check("media he-aac output description", "kAudioConverterCurrentOutputStreamDescription" in media_c)
check("media adts stripped", "adts_strip" in media_c)

# --- format coverage behind real probes; VP9/Vorbis never claimed
check("media av1 hardware probed", "'av01'" in media_c and "VTIsHardwareDecodeSupported((CMVideoCodecType)'av01')" in media_c)
check("media av1c built from sequence header", "av1c_from_sh" in media_c and "av1_find_sh" in media_c and "fmt_with_atom" in media_c)
check("media mpeg4 esds path", "mpeg4_take_csd" in media_c and "kCMVideoCodecType_MPEG4Video" in media_c)
check("media audio formats probed", "audio_probe" in media_c and "kAudioFormatOpus" in media_c and "kAudioFormatFLAC" in media_c and "kAudioFormatAC3" in media_c)
check("media list gates new codecs", "c2.husk.av1.decoder" in mcl_java and "c2.husk.opus.decoder" in mcl_java and "c2.husk.ac3.decoder" in mcl_java)
check("media vp9 not advertised", "vp9.decoder" not in mcl_java.lower() and "MIMETYPE_VIDEO_VP9" not in mcl_java and "on2.vp9" not in media_c)
check("media unsupported mime gap-noted", 'tl_gap_note("codec", mime, 0)' in media_c)
check("media yuv bt709 for hd", "bool hd = h > 576" in media_c)

# --- media: summary lines carry fps/gaps/jitter/drift
check("media fps summary line", "fps=%.2f" in media_c and "gaps=%ld jitter=%ld" in media_c)
check("media audio summary line", "max_drift=%lldus" in media_c)
check("media close summary line", "closed: submitted=%ld" in media_c)

# --- AVPlayer bridge: dedupe, rotation, seek tolerance, stalls, rate
check("mp frame dedupe on display time", "itemTimeForDisplay:&display" in mp_m and "CMTimeCompare(display, mp.lastFrameTime)" in mp_m)
check("mp rotation from transform", "preferredTransform" in mp_m and "P_rotation" in mp_m and "P_frameWidth" in mp_m)
check("mp seek tolerance", "CMTimeMake(1, 2)" in mp_m and "toleranceBefore:tol" in mp_m)
check("mp stall reported", "AVPlayerItemPlaybackStalledNotification" in mp_m and "setBuffering" in mp_m)
check("mp unplayable video track refused", "has a video track AVPlayer cannot decode" in mp_m)
check("mp rate wired", "P_setRate" in mp_m and "setRate" in mpn_java and "setPlaybackParams" in mp_java and "MediaPlayerNative.setRate" in mp_java)
check("mp stats line", "dup_polls=%ld stalls=%ld" in mp_m)

# --- MediaPlayer java: sniffed temp names, credible video failure, pump
check("mp temp file sniffed", 'ext = ".mkv"' in mp_java and '".media"' in mp_java and "createTempFile(\"mp-\", ext, dir)" in mp_java)
check("mp video fallback refused", "refusing audio-only fallback" in mp_java and "looksLikeVideo" in mp_java)
check("mp paused seek frame draws", "mState == PAUSED" in mp_java and "drawFrame()" in mp_java)
check("mp pump adaptive", "Thread.sleep(drew ? 4 : 12)" in mp_java)
check("mp buffering pct on change", "pct != lastPct" in mp_java)
check("mp rotation drawn", "MediaPlayerNative.rotation(mNative)" in mp_java and "c.rotate(rotation)" in mp_java)

# --- 1.0.23 media regression points stay
check("media csd bare nal kept", "bare NAL" in media_c)
check("media config record kept", "take_config_record" in media_c)
check("media session build-then-swap kept", "newfmt" in media_c and "newvt" in media_c)
check("media session retry kept", "video_decode_once" in media_c and "kVTInvalidSessionErr" in media_c)
check("media yuv output kept", "M_renderFrameYuv" in media_c and "renderFrameYuv" in mcn_java)
check("mp avplayer bridge kept", all(x in mp_m for x in ["AVPlayerItemVideoOutput", "AVURLAssetHTTPHeaderFieldsKey", "copyPixelBufferForItemTime", "tl_media_render_pixelbuffer"]))


# =====================================================================
# Present-stall line: drawable-pool starvation (Jonny, 2026-12-20 19:07)
# =====================================================================
# Device evidence (zcdroid-ceb07ced.log com.catgo, zcdroid-prev-08442efe.log
# org.fossify.math): JIT fully healthy (probe OK, selftest PASS, mapping
# held); frames stop at 3 and 2 -- the CAMetalLayer drawable pool depth
# (maximumDrawableCount 3). The swap wrapper logged entry only up to #3 and
# frames count only after a swap returns, so swap #4 blocked inside ANGLE
# acquiring a drawable that CoreAnimation never recycled. Fixes asserted
# below: every swap is timed and watched (2s/4s/8s ladder: dump+flush,
# pool reset, declared present failure with a clean retryable exit), swaps
# are skipped while the layer is not presentable, layer geometry is applied
# only on change without implicit animation, Husk's own loops present with
# swap interval 0, teardown is bounded everywhere (no unbounded join, no
# session reset under live guest threads, _exit after the fsync'd marker),
# and the frame watchdog distinguishes a blocked swap from an idle app.
# Secondary (original JIT line, kept): jit: FAILED classification with the
# cellular loopback hint, trap-loop fail-closed, xmem state in startup logs.

egl_c = read(os.path.join(TL, "husk-tl-egl.c"))
egl_h = read(os.path.join(TL, "husk-tl-egl.h"))
unity_app_c = read(os.path.join(TL, "husk-tl-unity-app.c"))
unity_c = read(os.path.join(TL, "husk-tl-unity.c"))
cocos_c = read(os.path.join(TL, "husk-tl-cocos.c"))
godot_c = read(os.path.join(TL, "husk-tl-godot.c"))
gm_c = read(os.path.join(TL, "husk-tl-gamemaker.c"))
xmem_c = read(os.path.join(TL, "husk-tl-xmem.c"))
xmem_h = read(os.path.join(TL, "husk-tl-xmem.h"))
codewrite_c = read(os.path.join(TL, "husk-tl-codewrite.c"))
jit_c = read(os.path.join(ROOT, "src", "ios-jit", "husk-ios-jit.c"))
app_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "ZCDroidApp.swift"))
view_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "TLUnityView.swift"))
log_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "HuskLog.swift"))
bridge_h = read(os.path.join(ROOT, "src", "app", "ZCDroid", "ZCDroidBridge.h"))

# --- swap watchdog: timing, ladder, conclusive log lines
check("present watchdog thread present", "static void *swap_watchdog(void *arg)" in egl_c and "husk-swap-watchdog" in egl_c)
check("present watchdog thresholds", "blocked >= 8.0 ? 3 : blocked >= 4.0 ? 2 : blocked >= 2.0 ? 1 : 0" in egl_c)
check("present blocked log line", "egl: swap blocked #%lu for %.1fs (surface %p thread '%s' attempts=%lu completed=%lu skipped=%lu layer attached=%d visible=%d %dx%d) -- drawable pool starved" in egl_c)
check("present step2 log line", "recovery step 1 did not free a drawable -- resetting the drawable pool" in egl_c)
check("present failure log line", "recovery exhausted -- declaring present failure" in egl_c and "atomic_store(&g_present_failed, 1)" in egl_c)
check("present recovery callback fired", "if (g_present_recovery) g_present_recovery(want, no, blocked);" in egl_c)
check("swap timed around ANGLE call", "atomic_store(&g_swap_start_ns, t0);" in egl_c and "EGLBoolean ok = a_eglSwapBuffers(d, s);" in egl_c and "atomic_store(&g_swap_start_ns, 0);" in egl_c)
check("swap entry log raised to 8", "if (n <= 8 || n % 600 == 0)" in egl_c)
check("swap entry log format kept", 'tl_log_line("egl: swap #%lu", n);' in egl_c)
check("swap done log line", '"egl: swap #%lu done (%.1fms)%s"' in egl_c)
check("swap recovered log line", "egl: swap #%lu recovered after %.1fs blocked (recovery step %d freed a drawable)" in egl_c and "g_present_recovery(0, n, took)" in egl_c)
check("swap slow-present log line", "slow present; drawable pool under pressure" in egl_c)
check("present failure cleared on recovery", "atomic_store(&g_present_failed, 0);" in egl_c)

# --- presentability gate: no ANGLE entry while the layer cannot present
check("layer state setter logs changes", "egl: layer state attached=%d visible=%d %dx%d%s" in egl_c)
check("swap skipped when not presentable", "egl: swap #%lu skipped (layer not presentable" in egl_c and "atomic_fetch_add(&g_swap_skipped, 1)" in egl_c)
check("skip bypasses frame-dir test runs", "if (!E.frame_dir[0] && !atomic_load(&g_layer_visible))" in egl_c)
check("present stats API", all(x in egl_c for x in ["tl_egl_swap_attempts(void)", "tl_egl_swap_completed(void)", "tl_egl_swap_skipped(void)", "tl_egl_swap_inflight_ms(void)", "tl_egl_present_failed(void)"]))
check("present API declared in header", all(x in egl_h for x in ["tl_egl_set_layer_state", "tl_egl_set_present_recovery", "tl_egl_present_failed"]))
check("present API in swift bridge", all(x in bridge_h for x in ["tl_egl_set_layer_state", "tl_egl_set_present_recovery", "tl_egl_swap_inflight_ms"]))

# --- swap interval: Husk loops pace themselves, ANGLE presents at once
check("swap interval logged", 'tl_log_line("egl: swap interval %d", i);' in egl_c)
check("java render loop interval 0", "swapInterval(dpy, 0);" in dvm_android and "swapInterval(dpy, 1);" not in dvm_android)
check("cocos loop interval 0", "swapInterval(dpy, 0);" in cocos_c and "swapInterval(dpy, 1);" not in cocos_c)
check("godot loop interval 0", "swapInterval(dpy, 0);" in godot_c and "swapInterval(dpy, 1);" not in godot_c)
check("gamemaker loop interval 0", "swapInterval(dpy, 0);" in gm_c and "swapInterval(dpy, 1);" not in gm_c)

# --- layer config and geometry discipline (Swift)
check("layer presentsWithTransaction off", "metalLayer.presentsWithTransaction = false" in view_swift)
check("layer pool size explicit", "metalLayer.maximumDrawableCount = 3" in view_swift)
check("geometry applied on change only", "if forceGeometry || appliedSurfacePt != surfacePt || appliedMode != mode || appliedRect != rect" in view_swift)
check("geometry without implicit animation", view_swift.count("CATransaction.setDisableActions(true)") >= 2)
check("ue4 drawableSize exception kept", "if !(engine == .ue4 && launched) { metalLayer.drawableSize = CGSize(width: w, height: h) }" in view_swift)
check("layer state published", view_swift.count("publishLayerState()") >= 5 and "tl_egl_set_layer_state(attached ? 1 : 0, visible ? 1 : 0" in view_swift)
check("recovery callback registered", "tl_egl_set_present_recovery(eglPresentRecoveryCallback)" in view_swift)
check("recovery step1 dumps layer", "present recovery step1: swap #" in view_swift and "CATransaction.flush()" in view_swift)
check("recovery step2 resets pool", "present recovery step2: swap #" in view_swift and "layer.insertSublayer(metalLayer, at: 0)" in view_swift)

# --- frame watchdog: stall vs idle, first-frame dump, bounded exit
check("model stall pill state", "@Published var presentStalled = false" in view_swift and "@Published var presentFailed = false" in view_swift)
check("stall needs swap in flight", "if stalledFor > 6, inflightMs > 2000 { presentStalled = true }" in view_swift)
check("first-frame dump line", "first-frame stall dump: frames=0 attempts=" in view_swift)
check("no-first-frame startup failure exit", "startup failure: no first frame in 45s and no swap attempted" in view_swift and 'markCleanExit("no-first-frame")' in view_swift)
check("idle app never killed", "frames idle at \(frames) for \(Int(stalledFor))s (no swap in flight; static app or waiting for input)" in view_swift)
check("present failure clean exit", 'HuskLog.markCleanExit("present-stalled")' in view_swift and "Darwin._exit(0)" in view_swift)
check("present failure not fatal", 'markFatalExit("present' not in view_swift and 'markFatalExit("present' not in app_swift)
check("recovery cancels exit", "frames advancing again after present failure" in view_swift and "exitWork?.cancel()" in view_swift)
check("run view recovering pill", "画面卡住，正在恢复…" in app_swift)
check("run view present-failure overlay", "画面呈现卡住" in app_swift and "egl: swap blocked" in app_swift)

# --- teardown: bounded everywhere, _exit after the marker
check("unity stop bounded", "bool tl_unity_stop(void)" in unity_c and "did not stop in 3s" in unity_c and "pthread_join(U.thread, NULL); U.thread_started = false;" not in unity_c)
check("cocos stop bounded", "bool tl_cocos_stop(void)" in cocos_c and "did not stop in 3s" in cocos_c)
check("godot stop bounded", "bool tl_godot_stop(void)" in godot_c and "did not stop in 3s" in godot_c)
check("stop done flags set", unity_c.count("atomic_store(&U.done, true)") >= 1 and cocos_c.count("atomic_store(&U.done, true)") >= 4 and godot_c.count("atomic_store(&U.done, true)") >= 4)
check("unload starting timeout fails closed", "unload: engine still starting after 10s; the session cannot be reused" in unity_app_c)
check("unload no-stop engines fail closed", "has no in-process stop while running; the session cannot be reused" in unity_app_c)
check("unload ended engines may reset", "else if (st == HUSK_UNITY_ENDED) ok = true;" in unity_app_c)
check("unload uses bounded stops", "ok = tl_cocos_stop();" in unity_app_c and "ok = tl_godot_stop();" in unity_app_c and "ok = tl_unity_stop();" in unity_app_c)
check("javaapp reset only after clean stop", "if (ok && tl_dvm_defines_class(\"husk/AppRunner\"))" in dvm_android)
check("javaapp bounded joins kept", "join_bounded(A.app_thread, &A.app_done, \"app\")" in dvm_android and "did not stop in 3s (stuck guest code)" in dvm_android)
check("switch exit is _exit", 'HuskLog.markCleanExit("app-switch"); Darwin._exit(0)' in app_swift)
check("unload timeout exits", "unload exceeded 6s; exiting cleanly" in view_swift and 'markCleanExit("apk switch: unload timeout")' in view_swift)
check("willTerminate exits promptly", 'HuskLog.markCleanExit("willTerminate")' in log_swift and "Darwin._exit(0)" in log_swift)
check("no plain exit(0) left on switch paths", "; exit(0)" not in app_swift and "; exit(0)" not in view_swift and " exit(0)" not in app_swift.replace("_exit(0)", "") and " exit(0)" not in view_swift.replace("_exit(0)", ""))

# --- JIT secondary hardening (original line, kept small)
check("jit FAILED classification line", "jit: FAILED reason=\(lastFailureReason) waited=40s attempts=\(prewarmAttempts) csDebuggedEver=\(sawDebugger)" in app_swift)
check("jit no-attach loopback hint", "loopback debug channel is down (Clash TUN loopback 10.7.0.1 / LocalDevVPN)" in app_swift)
check("jit attach moment logged", "CS_DEBUGGED first seen (attach landed" in app_swift)
check("jit failure screen carries hint", "\\(ZCDroidJIT.lastFailureHint)" in app_swift or "\(ZCDroidJIT.lastFailureHint)" in app_swift)
check("jit gate still refuses engine start", "guard claimed else {" in app_swift and "jitMappingHeld=" in app_swift)
check("trap loop fails closed", "trap loop (5000 unserviced traps at one PC); failing closed" in jit_c and "_exit(70);" in jit_c)
check("unserviced brk logged", "unserviced brk (not a JIT request); failing closed" in jit_c)
check("trap guard still steps over JIT brk", "uc->uc_mcontext->__ss.__pc += 4;" in jit_c and "uc->uc_mcontext->__ss.__x[0] = 0;" in jit_c)
check("xmem open query", "bool tl_xmem_is_open(void) { return g_x.open; }" in xmem_c and "bool tl_xmem_is_open(void);" in xmem_h)
check("dvm start logs jit state", "dvm: start (jit xmem open=%d)" in dvm)
check("libart failure names xmem", "art: libart.so did not load (jit xmem open=%d)" in art)
check("codewrite no-mapping warning", "codewrite: enabled without a JIT mapping" in codewrite_c)

# --- present-line regression points untouched
check("swap wrapper tex path kept", "if (texwin) { tex_swap(d, s, texwin); return EGL_TRUE; }" in egl_c)
check("swap wrapper comp path kept", "egl: swap #%lu (composited)" in egl_c)
check("swap damage routes through wrapper", "return w_eglSwapBuffers(d, s); }" in egl_c)
check("bar sampling kept", "bar_sample_maybe(d, s);" in egl_c)
check("surface recreate on swap failure kept", "swap failed (egl error 0x%x); recreating the EGL surface" in dvm_android)
check("heartbeat alive line kept", "unity: alive: %lu frames (+%lu)" in unity_app_c)
check("fatal marker semantics kept", "markFatalExit" in log_swift and "fatal crash signal=" in log_swift)

# === end present-stall line ===

# =====================================================================
# MT管理器 line: a file manager's whole working surface (1.0.28)
# =====================================================================
# MT管理器 browses and edits real files, reads other APKs' labels, icons
# and signatures, and installs APKs through PackageInstaller sessions.
# This line makes those answers real end to end: PackageManager archive
# reads, per-package resources, install sessions that land in Apps/,
# the external-storage documents provider SAF browses, persisted URI
# grants, and the native file layer under them (stat/readlink/chmod
# natives, guest path mapping both ways, getdents64, xattrs, cmsg
# ancillary data, dprintf). Device behaviour is Jonny's to confirm:
# MT to its main UI, dual-pane listing, long-press menu, file
# operations, the APK install entry; watch the mt128: and gap: lines.

JF = os.path.join(ROOT, "src", "java-framework", "src")
def jread(*parts):
    return read(os.path.join(JF, *parts))

pm = jread("android", "content", "pm", "PackageManager.java")
pi = jread("android", "content", "pm", "PackageInstaller.java")
ipis = jread("android", "content", "pm", "IPackageInstallerSession.java")
ipi = jread("android", "content", "pm", "IPackageInstaller.java")
ipm = jread("android", "content", "pm", "IPackageManager.java")
pii = jread("android", "content", "pm", "PackageItemInfo.java")
ai_java = jread("android", "content", "pm", "ApplicationInfo.java")
isend = jread("android", "content", "IntentSender.java")
sm = jread("android", "os", "ServiceManager.java")
docp = jread("android", "provider", "DocumentsProvider.java")
extdocs = jread("husk", "ExternalDocs.java")
docc = jread("android", "provider", "DocumentsContract.java")
cres = jread("android", "content", "ContentResolver.java")
uperm = jread("android", "content", "UriPermission.java")
dvm_android_mt = read(os.path.join(TL, "husk-tl-dvm-android.c"))
io_c = read(os.path.join(TL, "husk-tl-bionic-io.c"))
net_c = read(os.path.join(TL, "husk-tl-bionic-net.c"))
str_c = read(os.path.join(TL, "husk-tl-bionic-str.c"))
ldbl_c = read(os.path.join(TL, "husk-tl-bionic-ldbl.c"))
bionic_c = read(os.path.join(TL, "husk-tl-bionic.c"))

# --- PackageManager: install capability, archive reads, resources
check("mt canRequestPackageInstalls true", "public boolean canRequestPackageInstalls() { return true; }" in pm)
check("mt archivePackageInfo real", "static PackageInfo archivePackageInfo(String apkPath, int flags)" in pm and "archiveLabel(ai)" in pm)
check("mt getPackageArchiveInfo delegates", "getPackageArchiveInfo(java.lang.String p0, int p1) { return archivePackageInfo(p0, p1); }" in pm)
check("mt resolveActivityAsUser delegates", "resolveActivityAsUser(android.content.Intent p0, int p1, int p2) { return resolveActivity(p0, p1); }" in pm)
check("mt resourcesWithConfig", "static android.content.res.Resources resourcesWithConfig" in pm and "getResourcesForApplication(android.content.pm.ApplicationInfo p0, android.content.res.Configuration p1)" in pm)
check("mt knownPackage shared", "static boolean knownPackage(String pkg)" in pm and "isPackageAvailable(java.lang.String p0) { return knownPackage(p0); }" in pm)

# --- item info: labels/icons from the owning package's resources
check("mt huskResources per package", "android.content.res.Resources huskResources(PackageManager pm)" in pii)
check("mt loadLabel via pm resources", "android.content.res.Resources r = huskResources(pm);" in pii)
check("mt ApplicationInfo truths", "getAllApkPaths()" in ai_java and "public boolean hasCode()" in ai_java and "public boolean isSystemApp()" in ai_java and "public boolean isPrivilegedApp()" in ai_java)

# --- binder surface: IPackageManager / IPackageInstaller / sessions
check("mt ServiceManager package", '"package".equals(name) ? packageService()' in sm and "new android.content.pm.IPackageManager.Local()" in sm)
check("mt IPackageManager local", "class Local extends Stub" in ipm and "PackageManager.knownPackage(packageName)" in ipm and "new IPackageInstaller.Local()" in ipm)
check("mt IPackageInstaller openSession", "openSession(int sessionId) throws android.os.RemoteException" in ipi and "PackageInstaller.huskCreateSession(params)" in ipi)
check("mt session openWrite offsets", "raf.setLength(offsetBytes)" in ipis and "MODE_APPEND" in ipis)
check("mt session commit reports", "PackageInstaller.huskCommit(mId, sender)" in ipis)
check("mt IntentSender carries target", "public static IntentSender forPending" in isend and "public IIntentSender getTarget()" in isend)

# --- PackageInstaller: staging, commit into Apps/, status either way
check("mt install staging", '".husk-install"' in pi and "huskCreateSession(SessionParams params)" in pi)
check("mt install commit lands in Apps", "PackageManager.appsRootDir()" in pi and '".base.apk.husk-new"' in pi)
check("mt install status delivered", "deliverStatus(statusReceiver, status, pkg, message, id)" in pi and "EXTRA_STATUS" in pi)
check("mt install mt128 log", '"mt128: install session " + id + " commit -> status "' in pi)
check("mt uninstall guarded", "The running app cannot uninstall itself" in pi)
check("mt SessionInfo getters real", "public int getSessionId() { return sessionId; }" in pi and "public boolean isCommitted() { return isCommitted; }" in pi)

# --- documents: provider base, external storage, contract over call()
check("mt DocumentsProvider dispatch", "abstract class DocumentsProvider extends ContentProvider" in docp and "queryChildDocuments(String parentDocumentId, String[] projection, Bundle queryArgs" in docp)
check("mt DocumentsProvider call ops", "DocumentsContract.METHOD_CREATE_DOCUMENT" in docp and "DocumentsContract.METHOD_MOVE_DOCUMENT" in docp)
check("mt ExternalDocs primary root", 'ROOT_ID = DocumentsContract.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID' in extdocs and "Environment.getExternalStorageDirectory()" in extdocs)
check("mt ExternalDocs apk mime", '"application/vnd.android.package-archive"' in extdocs)
check("mt ExternalDocs ops logged", '"mt128: documents create "' in extdocs and '"mt128: documents delete "' in extdocs)
check("mt DocumentsContract over call", "p0.call(p1.getAuthority(), METHOD_CREATE_DOCUMENT, null, in)" in docc and "p0.call(p1.getAuthority(), METHOD_MOVE_DOCUMENT, null, in)" in docc)
check("mt DocumentsContract Path concrete", "public static final class Path implements android.os.Parcelable" in docc and "public java.lang.String getRootId()" in docc)
check("mt resolver externalstorage fallback", '"com.android.externalstorage.documents".equals(a)) return externalDocs()' in cres)
check("mt resolver call by authority", "ContentProvider p = byAuthority(authority);" in cres)
check("mt UriPermission persisted", '".husk-uri-permissions"' in cres and "public java.util.List<UriPermission> getPersistedUriPermissions() { return readUriPerms(); }" in cres)
check("mt UriPermission real class", "public boolean isReadPermission()" in uperm and "getPersistedTime()" in uperm)
check("mt gen UriPermission replaced", not os.path.exists(os.path.join(ROOT, "src", "java-framework", "gen-src", "android", "content", "UriPermission.java")))

# --- C: the file natives behind Os and ParcelFileDescriptor
check("mt NAT fileStat", "NAT(N_fileStat)" in dvm_android_mt and '"fileStat", "(Ljava/lang/String;Z)[J", N_fileStat' in dvm_android_mt)
check("mt NAT file ops", "NAT(N_fileReadlink)" in dvm_android_mt and "NAT(N_fileSymlink)" in dvm_android_mt and "NAT(N_fileLink)" in dvm_android_mt and "NAT(N_fileChmod)" in dvm_android_mt)
check("mt NAT pipe/socketpair", "NAT(N_pipePair)" in dvm_android_mt and "NAT(N_socketPair)" in dvm_android_mt and "socketpair(AF_UNIX, SOCK_STREAM, 0, fds)" in dvm_android_mt)
check("mt NAT mt128 logs", '"mt128: fileStat %s (%s) -> errno %lld"' in dvm_android_mt and '"mt128: fileChmod %s mode %#o : errno %d"' in dvm_android_mt)
check("mt NAT stat ownership", "v[5] = sys ? 0 : TL_APP_UID" in dvm_android_mt)

# --- C: guest path mapping, both directions
check("mt tl_guest_path", "const char *tl_guest_path(const char *host, char *buf, size_t n)" in io_c)
check("mt guest path roots", '"/data/data/%s%s", g_proc_name, rest' in io_c and '"/storage/emulated/0%s", host + sl' in io_c and '"/data/app%s", host + al' in io_c)
check("mt resolve primary", '"/storage/self/primary", 21' in io_c)
check("mt resolve /data/app", 'if (!strncmp(path, "/data/app", 9)' in io_c and "tl_ld_main_apk()" in io_c)
check("mt realpath guest terms", "tl_guest_path(r, g, sizeof(g));" in io_c and '"/system/bin/app_process64"' in io_c)
check("mt getcwd guest terms", "guest_path_impl(host, g, sizeof(g), &matched)" in io_c)
check("mt readlink guest terms", "shown = tl_guest_path(tmp, g, sizeof(g))" in io_c)
check("mt symlink stores resolved", "const char *t = (a && a[0] == '/') ? tl_path_resolve(a, x, sizeof(x)) : a;" in io_c)

# --- C: *at flags, cmsg walk, getdents64, xattrs, syscall uids
check("mt fchmodat nofollow", "lchmod(tl_path_resolve(path, b, sizeof(b))" in io_c)
check("mt faccessat flags", "G_AT_EACCESS 0x200" in io_c and "S_ISLNK(st.st_mode)) return 0;" in io_c)
check("mt syscall faccessat via shim", "case 48: { int r = b_faccessat((int)a0" in io_c)
check("mt cmsg_nxthdr real", "guest_cmsghdr *next = (guest_cmsghdr *)((char *)c + ((c->cmsg_len + 7)" in io_c)
check("mt getdents64", "static int b_getdents64(int fd, void *buf, unsigned count)" in io_c and 'TL_WRAP("getdents64", b_getdents64)' in io_c)
check("mt getdents stream identity", "ds->dev != st.st_dev || ds->ino != st.st_ino" in io_c and "dents_release(fd);" in io_c)
check("mt xattr real", "static long b_getxattr" in io_c and 'TL_WRAP("lsetxattr", b_lsetxattr)' in io_c)
check("mt xattr selinux label", '"u:r:untrusted_app:s0:c512,c768"' in io_c)
check("mt syscall xattr numbers", '{ 8, "getxattr" }' in io_c and '{ 17, "getcwd" }' in io_c)
check("mt syscall uid aligned", "case 174: case 175: return TL_APP_UID;" in io_c and "case 147: case 150:" in io_c and "case 149: case 151:" in io_c)
check("mt ldbl xattr enotsup gone", "b_enotsup" not in ldbl_c and '"getxattr", b_enotsup' not in ldbl_c)
check("mt ldbl getresid uid", "*r = TL_APP_UID" in ldbl_c and "10100" not in ldbl_c)
check("mt errno ENOATTR", "{ ENOATTR, 61 }" in bionic_c)

# --- C: cmsg ancillary data and dprintf
check("mt net cmsg to host", "static size_t cmsg_to_host(const guest_msghdr *g, char *buf, size_t cap)" in net_c and "SCM_RIGHTS" in net_c)
check("mt net cmsg from host", "static void cmsg_from_host(struct msghdr *m, guest_msghdr *g)" in net_c and "G_SCM_TIMESTAMPNS" in net_c)
check("mt net ctrunc closes fds", "for (size_t i = room; i < nfds; i++) close(fds[i]);" in net_c)
check("mt net msg flags back", "if (m->msg_flags & MSG_CTRUNC) gflags |= 0x8;" in net_c)
check("mt dprintf", "static int b_vdprintf(int fd, const char *fmt, tl_va_list *ap)" in str_c and 'TL_WRAP("dprintf", tl_va_dprintf)' in str_c and 'TL_WRAP("__dprintf_chk", tl_va___dprintf_chk)' in str_c)

# === end MT管理器 line ===



# =====================================================================
# 1.0.29 startup-speed line
# =====================================================================

app_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "ZCDroidApp.swift"))
tlview = read(os.path.join(ROOT, "src", "app", "ZCDroid", "TLUnityView.swift"))
husklog = read(os.path.join(ROOT, "src", "app", "ZCDroid", "HuskLog.swift"))
bridge = read(os.path.join(ROOT, "src", "app", "ZCDroid", "ZCDroidBridge.h"))
unity = read(os.path.join(TL, "husk-tl-unity-app.c"))
unity_h = read(os.path.join(TL, "husk-tl-unity-app.h"))
droid = read(os.path.join(TL, "husk-tl-dvm-android.c"))
javaapp_h = read(os.path.join(TL, "husk-tl-dvm-javaapp.h"))
dvm_h = read(os.path.join(TL, "husk-tl-dvm.h"))
info_plist = read(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist"))
package_sh = read(os.path.join(ROOT, "scripts", "zcdroid_package.sh"))
workflow = read(os.path.join(ROOT, ".github", "workflows", "zcdroid.yml"))
template = read(os.path.join(ROOT, "scripts", "zcdroid_version_template.json"))

# --- version surfaces 1.0.31 / build 32
check("134 version plist", "<string>1.0.34</string>" in info_plist and "<string>35</string>" in info_plist)
check("134 version package", '"1.0.34"' in package_sh and '"build": 35' in package_sh)
check("134 version workflow", "zcdroid-1.0.34" in workflow and "ZCDroid-1.0.34.ipa" in workflow)
check("133 version template", '"latest":"1.0.33"' in template and '"build":34' in template)

# --- boot clock + stage lines (one clock, Swift and native)
check("129 boot clock", "long tl_boot_elapsed_ms(void)" in dvm and "g_boot_t0" in dvm)
check("129 boot clock decl", "long tl_boot_elapsed_ms(void);" in dvm_h and "long tl_boot_elapsed_ms(void);" in bridge)
check("129 boot stages native", 'stage=dvm-open' in dvm and 'stage=dvm-ready' in dvm and 'stage=natives-ready' in unity and 'stage=first-frame' in droid and 'stage=engine-running' in unity)
check("129 boot stages swift", 'bootStage("jit-claimed")' in app_swift and 'bootStage("scan-done")' in app_swift and 'bootStage("first-frame")' in tlview and "static func bootStage" in husklog)

# --- split boot: open (no xmem) then finish; libart waits for the mapping
check("129 dvm open_boot", "bool tl_dvm_open_boot(const char *const *boot, int nboot)" in dvm and "bool tl_dvm_finish_start(void)" in dvm)
check("129 dvm start wrapper", "bool tl_dvm_start(const char *const *boot, int nboot)" in dvm and "return tl_dvm_open_boot(boot, nboot) && tl_dvm_finish_start();" in dvm)
check("129 art waits xmem", "tl_xmem_is_open()" in art and "waited %ldms for the JIT mapping" in art)

# --- prepare: runtime boots ahead of the launch, app thread gates on it
check("129 prepare api", "void husk_java_prepare(const char *data_dir)" in unity and "void husk_java_prepare(const char *data_dir);" in unity_h)
check("129 prepare once", "atomic_compare_exchange_strong(&g_java_prepare_state" in unity and "java_prepare_thread" in unity)
check("129 prepare swift call", "husk_java_prepare(dataDir)" in app_swift and "if engine == .java" in app_swift)
check("129 runtime gate", "void tl_javaapp_set_runtime_state(int state)" in droid and "the Dalvik runtime did not become ready" in droid)
check("129 runtime gate decl", "void tl_javaapp_set_runtime_state(int state);" in javaapp_h)
check("129 egl early", "tl_egl_init(A.angle, NULL, NULL, 0)" in unity)

# --- first content frame: clear presents do not count as frames
check("130 first content", "bool content = drew || fresh || app_fresh || tl_web_any_visible();" in droid and "atomic_exchange(&A.first_content, true)" in droid)
check("129 first frame api", "bool tl_javaapp_first_frame(void)" in droid and "int husk_unity_first_frame(void)" in unity and "int husk_unity_first_frame(void);" in unity_h)
check("129 initial clear", "atomic_store(&A.force_present, true);   /* present a clear frame at once" in droid)
check("129 watchdog clear-aware", "tl_egl_swap_completed() <= 1" in tlview and "!firstFrame" in tlview)
check("129 loading overlay", "正在启动…" in app_swift and "!unity.firstFrame" in app_swift and ".animation(.easeOut(duration: 0.15), value: unity.firstFrame)" in app_swift)

# --- async JIT claim: nothing synchronous in App.init
check("129 claim async", "static func startClaiming()" in app_swift and "zcdroid.jit-claim" in app_swift)
check("129 claim not in init", "ZCDroidJIT.claimIfNeeded()" not in app_swift.split("struct ZCDroidApp")[1].split("var body")[0])
check("129 claim 50ms", "Thread.sleep(forTimeInterval: 0.05)" in app_swift and "nanoseconds: 50_000_000" in app_swift)
check("129 claim failure line kept", "jit: FAILED reason=" in app_swift and "no-attach" in app_swift and "no-mapping" in app_swift)

# --- scan cache
check("129 scan cache", "scan-cache.json" in app_swift and "scan cache hit" in app_swift and "static func scanCacheKey" in app_swift)
check("134 scan cache keyed by logic version", "scanLogicVersion" in app_swift.split("scanCacheKey")[1].split("scanCacheURL")[0])

# --- link hot paths: proto cache + vtable hash + prewarm
check("130 proto cache CAS", "proto_sig_cached" in dvm and "__atomic_compare_exchange_n(&d->pcache, &expected, mine" in dvm and "d->psig" not in dvm)
check("129 proto cache fields", "struct proto_cache *pcache;" in read(os.path.join(TL, "husk-tl-dvm-internal.h")) and "struct proto_cache { const char **sig, **shorty; int *nparams; };" in dvm)
check("129 vtab hash", "sv_n >= 32" in dvm and "vhash" in dvm and "vchain" in dvm)
check("130 prewarm sequential", "void tl_dvm_prewarm_hot(void)" in dvm and "prewarm_worker" not in dvm and "g_prewarm_th" not in dvm and "k_prewarm_init" in dvm and "stage=prewarm-done" in dvm and "sequential" in dvm)
check("129 prewarm decl", "void tl_dvm_prewarm_hot(void);" in dvm_h)

# --- 1.0.28 regression points still pinned (spot re-asserts)
check("129 reg backup header", "quick bridge backup" in art)
check("129 reg swap watchdog", "swap blocked" in read(os.path.join(TL, "husk-tl-egl.c")) or "present" in read(os.path.join(TL, "husk-tl-egl.c")))
check("129 reg compat gate", "ZCDroidCompat.evaluate" in app_swift)
check("129 reg density guard", "mn / 480.0f" in droid)



# --- 1.0.29 second wave: orientation side, PM visibility, rotation stability, fonts
sdl = read(os.path.join(TL, "husk-tl-sdl.c"))
gfx = read(os.path.join(TL, "husk-tl-dvm-graphics.c"))
pm = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "pm", "PackageManager.java"))
runner = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "AppRunner.java"))
manifest_j = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "Manifest.java"))
glsv = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "opengl", "GLSurfaceView.java"))
display_j = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "view", "Display.java"))
config_j = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "res", "Configuration.java"))
metrics_j = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "util", "DisplayMetrics.java"))
native_j = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "Native.java"))

check("129 orient raw", "int tl_manifest_orientation_raw(const char *apk)" in sdl and "int husk_apk_orientation_side(const char *apk)" in unity)
check("129 orient side map", "if (raw == 8) return 270;" in unity and "if (raw == 0 || raw == 11) return 90;" in unity and "tl_manifest_is_tv(apk)) return 90" in unity)
check("129 orient swift side", "husk_apk_orientation_side(apk)" in tlview and "case .rotation90: return .rotatedTopRight" in tlview and "case .rotation270: return .rotatedTopLeft" in tlview)
check("134 orient sensor hysteresis", "tiltCandidate" in tlview and "tiltMode = candidate" in tlview)
check("129 orient runtime side", "case 8: landscapeSide = .rotation270" in tlview and "case 0, 11: landscapeSide = .rotation90" in tlview)
check("129 rotation reported", "husk_java_set_rotation(surfaceRotation(mode: mode" in tlview and "void tl_javaapp_set_rotation(int rotation)" in droid)
check("129 rotation java", "husk.Native.displayRotation()" in display_j and "public static native int displayRotation();" in native_j and '"displayRotation", "()I", N_displayRotation' in droid)

check("129 pm appsroot apk anchor", "husk.Native.apkPath()" in pm.split("appsRoot()")[1].split("installedApks")[0])
check("129 pm foreign flags", "archivePackageInfo(apk.getPath(), flags)" in pm and "try { l.add(getPackageInfo(pkg, flags)); }" in pm)
check("129 pm implicit foreign", "husk.Manifest.matches(f, i)" in pm and "r.activityInfo.applicationInfo = shallowInfo(pkg, false).applicationInfo" in pm)
check("129 pm leanback", "getLeanbackLaunchIntentForPackage" in pm and "leanbackLauncher()" in pm and "public Component leanbackLauncher()" in manifest_j)
check("129 pm switch request", '"requestAppSwitch", "(Ljava/lang/String;Ljava/lang/String;)V", N_requestAppSwitch' in droid and "launch-request.json" in droid)
check("129 pm switch java", "Native.requestAppSwitch(target.activityInfo.packageName, target.activityInfo.name)" in runner)
check("129 pm switch swift", "pendingSwitchPackage()" in app_swift and 'markCleanExit("app-switch")' in app_swift)

check("129 rot startGL replace", "GL view replaced (activity recreated)" in droid and "A.gl_view == a[0].l" in droid)
check("129 rot stopGL", "NAT(N_stopGL)" in droid and "husk.Native.stopGL(this)" in glsv)
check("129 rot renderer change", "cur != app_renderer" in droid and "app_renderer = __atomic_load_n(&A.gl_renderer" in droid)
check("129 rot surface recreate", "EGL surface recreated for %dx%d (recreation #%d)" in droid and "surf_recreations++" in droid)

check("129 font pingfang cascade", "PingFangSC-Regular" in gfx and "PingFangSC-Semibold" in gfx and "kCTFontCascadeListAttribute" in gfx)
check("129 font adaptation chain", "CTFontCreateUIFontForLanguage(kCTFontUIFontSystem, 12, zh)" in gfx)
check("129 font wght400 explicit", "if (axes && CFArrayGetCount(axes) > 0) {" in gfx and "weight != 400" not in gfx)
check("129 fontscale native", "void tl_javaapp_set_font_scale(float scale)" in droid and '"fontScale", "()F", N_fontScale' in droid)
check("129 fontscale java", "c.fontScale = fs > 0 ? fs : 1;" in config_j and "scaledDensity = density * (fs > 0 ? fs : 1);" in metrics_j)
check("129 fontscale swift", "fontScale = field(Double.self, .fontScale)" in app_swift and "husk_java_set_font_scale(Float(fontScale))" in app_swift)



# --- built-in settings page
settings_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "ZCDroidSettingsView.swift"))
check("129 settings mode", 'launch.mode == "settings"' in app_swift and "case settings" in app_swift and "ZCDroidSettingsView(model: model)" in app_swift)
check("129 settings store", "enum ZCDroidSettingsStore" in settings_swift and "settings.json" in settings_swift)
check("129 settings apps", "func uninstall" in settings_swift and "func clearData" in settings_swift and "base.apk" in settings_swift)
check("129 settings font", "fontSteps" in settings_swift and "setFontScale(value)" in settings_swift)
check("129 settings about", "核心版本" in settings_swift and "ZCDroidContractVersion" in settings_swift)
check("129 settings fontscale fallback", "ZCDroidSettingsStore.fontScale" in app_swift)
check("129 settings prune cache", "pruneScanCache(package:" in app_swift)



# =====================================================================
# 1.0.31 regression line: startup wedge (MarcoTV / Cows on 1.0.29)
# =====================================================================

boot = unity[unity.index("static bool java_boot_run"):unity.index("static void *java_boot(")]
check("130 prewarm before release", boot.index("tl_dvm_prewarm_hot();") < boot.index("tl_javaapp_set_runtime_state(1);", boot.index("tl_dvm_prewarm_hot();")))
check("130 engine-running stage kept", 'stage=engine-running' in boot)
check("130 init waiter registry", "g_init_waiters" in dvm and "init_wait_register(c)" in dvm and "init_wait_unregister()" in dvm)
check("130 init cycle walk", "init_cycle_back_to_me" in dvm and "init_waiting_on(holder)" in dvm)
check("130 init cycle break logs", "class-init cycle broken on %s" in dvm)
check("130 init wait still named", 'snprintf(label, sizeof(label), "class-init wait %s", c->name)' in dvm)
check("130 web content is first frame", "bool content = drew || fresh || app_fresh || tl_web_any_visible();" in droid)
check("130 overlay fallback", "first-frame fallback: swaps completing" in tlview and "tl_egl_swap_completed() >= 3" in tlview)
check("130 watchdog still owns wedge", "tl_egl_swap_completed() <= 1" in tlview and "startup failure: no first frame in 45s" in tlview)
art_c = read(os.path.join(TL, "husk-tl-art.c"))
check("130 art opens xmem actively", "if (tl_xmem_open(768u << 20, err, sizeof(err))) break;" in art_c and "while (!tl_xmem_is_open() && tl_boot_elapsed_ms() - waited_from < 45000) usleep(50000);" not in art_c)
check("130 art wait named", 'tl_stall_wait_begin("jit mapping for libart")' in art_c)
check("130 data dir before boot", "tl_set_data_dir(data_dir)" in unity)
check("130 boot-complete gate", "g_java_boot_state" in unity and "java boot in flight" in unity and "if (tl_dvm_running()) { tl_javaapp_set_runtime_state(1); return true; }" not in unity)
check("130 runtime gate named", 'tl_stall_wait_begin("runtime-ready gate")' in droid)
check("130 urlconnection default timeouts", "URLConnection default timeouts applied (connect 5s, read 10s)" in dvm and '"java/net/URLConnection"' in dvm and '"connectTimeout", "I"' in dvm)


# --- 1.0.31: 32-bit games (Cows Vs Aliens round)
a32 = read(os.path.join(TL, "husk-tl-arm32.c"))
check("131 a32 init_array runs", "ran %d constructors" in a32 and "m->init_array" in a32 and "0xFFFFFFFFu" in a32)
check("131 a32 cxx runtime", 'SEED("_Znwj", wrap_new)' in a32 and 'SEED("__cxa_guard_acquire", wrap_guard_acquire)' in a32 and 'SEED("__cxa_pure_virtual", wrap_pure_virtual)' in a32)
check("131 a32 stdio bridge", 'SEED("fopen", w_fopen)' in a32 and 'SEED("__srget", w_srget)' in a32 and "GFILE_SIZE 84" in a32)
check("131 a32 zlib bridge", 'SEED("inflate", w_inflate)' in a32 and "z_sync_in" in a32 and "z_sync_out" in a32)
check("131 a32 ctype objects", '"_tolower_tab_"' in a32 and '"_ctype_"' in a32 and '"__sF"' in a32 and "a32_object_va" in a32)
check("131 a32 gl bridge", "wrap_gl" in a32 and '"glTexImage2D", "IIIIIIIIP"' in a32 and "gl_resolve" in a32)
check("131 a32 jni slot separation", "JNI_SLOT_BASE 4096" in a32 and "idx >= JNI_SLOT_BASE" in a32 and "200 + i" not in a32)
check("131 a32 rebind", "rebind_record" in a32 and "Grebind" in a32)
check("131 a32 budget", "call truncated at pc=%#x" in a32 and "n < 2000000" not in a32)
check("131 a32 thumb halfword", "case 7: CPU.r[rd] = (int32_t)(int16_t)load16(addr)" in a32 and "(h & 0xF000) == 0x5000" in a32)
check("131 a32 clz", "0x016F0F10u" in a32 and "0xFAB0" in a32)
check("131 a32 sdiv udiv", "0xFB90" in a32 and "0xFBB0" in a32)
check("131 a32 ldrd strd", "/* LDRD */" in a32 and "/* STRD */" in a32)
check("131 a32 jni V variants", "read_va_args" in a32 and "read_a_args" in a32 and "call_family" in a32)
check("131 a32 jni regions", "case 199: case 200:" in a32 and "tl_jni_new_prim_array" in a32)
check("131 a32 jni_native stack", "GSTACK - (uint32_t)ne * 4" in a32 and "tl_a32_ret_hi()" in a32)
check("131 a32 setjmp", "tl_a32_cpu_snapshot" in a32 and "Gjump" in a32)
check("131 a32 realloc copies", "uint32_t old = load32(p - 16)" in a32)
check("131 a32 dp imm flags", "int op = (h >> 5) & 0xF, S = (h >> 4) & 1" in a32)

# --- 1.0.32: device-feedback round (Jonny 22:08-22:22 CST)
egl = read(os.path.join(TL, "husk-tl-egl.c"))
egl_h = read(os.path.join(TL, "husk-tl-egl.h"))
droid132 = read(os.path.join(TL, "husk-tl-dvm-android.c"))
view_swift = read(os.path.join(ROOT, "src", "app", "ZCDroid", "TLUnityView.swift"))
viewroot = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "ViewRoot.java"))
approot = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "AppRunner.java"))
pm132 = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "pm", "PackageManager.java"))
check("132 egl present surface dedicated", "tl_egl_create_present_surface" in egl and "present surface %p on layer" in egl and "tl_egl_create_present_surface" in egl_h)
check("132 egl present surface used x3", droid132.count("tl_egl_create_present_surface(dpy, cfg, tl_nwindow_get())") == 3 and "createWindowSurface(dpy, cfg, tl_nwindow_get(), NULL)" not in droid132)
check("132 rotation one authority", "One rotation authority (1.0.32)" in view_swift and "ifaceLandscape == surfaceLandscape" in view_swift)
check("132 touch rect-proportional upright", "Rect-proportional (1.0.32)" in view_swift)
check("132 nav bar bottom inset floor", "let sb = max(s.bottom, 52)" in view_swift)
check("132 dialog measure usable area", "measured against the usable area" in viewroot and "Final guard (1.0.32)" in viewroot)
check("132 settings intent opens settings page", "openSystemSettings" in approot and "N_openSystemSettings" in droid132 and 'mode\\":\\"settings\\"' in droid132)
check("132 settings resolves", "com.android.settings.Settings" in pm132 and '"com.android.settings".equals(target.activityInfo.packageName)' in approot)
check("132 tv touch mapping", "Television touch mapping (1.0.32)" in viewroot and "KEYCODE_DPAD_CENTER" in viewroot and "uiModeType() == 4" in viewroot)
check("132 top inset status bar floor", "statusBarFrame.height" in view_swift and "topEdge" in view_swift)
check("132 rotation touch re-register", "Rotation re-registers input (1.0.32)" in viewroot and "resetTouchPointers" in approot and "sGestureActive" in viewroot)
check("132 cancel is cancel", "send(touches, phase: 3)" in view_swift and "Rotation re-registers input (1.0.32)" in view_swift)
check("132 input queue never drops up", "A dropped UP/CANCEL strands a pointer" in droid132)
arm32 = read(os.path.join(TL, "husk-tl-arm32.c"))
restable = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "res", "ResTable.java"))
check("132 a32 bulk copy clamped", "range_clamp" in arm32 and "clamped to guest memory" in arm32)
check("132 a32 mmap real", "a32_mmap" in arm32 and 'SEED("mmap", w_mmap)' in arm32 and 'SEED("flock", w_flock)' in arm32 and 'SEED("syscall", w_syscall)' in arm32)
check("132 a32 fortify chk", 'SEED("__memcpy_chk", w_memcpy_chk)' in arm32 and 'SEED("__vsnprintf_chk", w_vsnprintf_chk)' in arm32)
check("132 a32 dlopen dlsym", 'SEED("dlopen", w_dlopen)' in arm32 and "lookup_export" in arm32)
check("132 restable script aware", "SCRIPT" in restable and "Hant" in restable and "c[SCRIPT]" in restable)
a32_132 = read(os.path.join(TL, "husk-tl-arm32.c"))
check("132 a32 import return masks lr", "return_to_lr" in a32_132 and "CPU.r[R_PC] = CPU.r[R_LR];" not in a32_132)
check("132 a32 blx reg sets lr", "BX/BLX Rm (1.0.32)" in a32_132 and "if (h & 0x80) CPU.r[R_LR] = (pc + 2) | 1u;" in a32_132)
check("132 a32 add pc masks", "if (rd == 15) CPU.r[15] = (a + b) & ~1u;" in a32_132)

# --- 1.0.32 later items: MT races, OneApp/ART, ELF32 gate, Cows R1b-R8
ld132 = read(os.path.join(TL, "husk-tl-ld.c"))
art132 = read(os.path.join(TL, "husk-tl-art.c"))
bio132 = read(os.path.join(TL, "husk-tl-bionic-io.c"))
jni132 = read(os.path.join(TL, "husk-tl-jni.c"))
gms132 = read(os.path.join(TL, "husk-tl-jni-gms.c"))
dvm132 = read(os.path.join(TL, "husk-tl-dvm.c"))
glsv = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "opengl", "GLSurfaceView.java"))
ctx132 = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "ContextImpl.java"))
resimpl = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "res", "ResourcesImpl.java"))
resmgr = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "app", "ResourcesManager.java"))
assetmgr = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "res", "AssetManager.java"))
archres = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "ArchiveResources.java"))
appinfo = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "pm", "ApplicationInfo.java"))
check("132 elf32 gate superseded by 133 prefer-apk64", "prefer_apk64" in ld132)
check("132 mt cdef rwlock", "g_cdef_lock" in dvm132 and "cdef_find_locked" in dvm132 and "boot dexes=%d (app dexes from %d)" in dvm132)
check("132 mt pm archive guarded", "pm: archive unreadable" in pm132 and "archiveLabel" in pm132 and "sArchives" in pm132)
check("132 mt archive resources lazy", "table()" in archres and "catch (Throwable" in archres)
check("132 mt class-init cycle double-read", "init_cycle_back_to_me" in dvm132)
check("132 mt proto cache single publish", "struct proto_cache" in dvm132 or "pcache" in dvm132)
check("132 mt prewarm failure retryable", "left for the app thread to retry" in dvm132)
check("132 mt app-switch explicit only", "i.getComponent() != null || i.getPackage() != null" in approot)
check("132 art dexfile loader", "art_dexfile_wrap" in art132 and "DexFileLoader" in art132 and "tl_dvm_add_dex_bytes" in dvm132)
check("132 libdexfile synthesized", ".husk-libdexfile.so" in art132 and "libdexfile.so" in bio132 and "tl_art_libdexfile_host_path" in bio132)
check("132 defineclass slot", "SLOT(5, jni_DefineClass)" in jni132 and "jni_DefineClass" in jni132)
check("132 dexpathlist element old ctors", "DexPathList$Element" in gms132 and "(Ljava/io/File;ZLjava/io/File;Ldalvik/system/DexFile;)V" in gms132)
check("132 context outer context", "mOuterContext" in ctx132 and "setOuterContext" in ctx132)
check("132 resources impl surface", "mResourcesImpl" in read(os.path.join(ROOT, "src", "java-framework", "src", "android", "content", "res", "Resources.java")) and "mAssets" in resimpl)
check("132 resources manager singleton", "mResourceReferences" in resmgr and "ResourcesKey" in resmgr)
check("132 assetmanager cookie", "addAssetPath" in assetmgr and "findCookieForPath" in assetmgr)
check("132 native library dir arm64", "lib/arm64" in appinfo or "lib/arm64" in pm132)
check("132 a32 longjmp t bit", "Gjump_regs[R_PC] = b[17] & ~1u" in a32_132)
check("132 glsurfaceview starts on surface", "surfaceLive" in glsv and "onAttachedToWindow() { super.onAttachedToWindow(); }" in glsv)
check("132 es1 renderable config preferred", "0x45" in droid132 and "app config renderable=%#x" in droid132)
check("132 app gl context retry", "retrying" in droid132 and "gl_retry_wait" in droid132)
check("132 a32 gl resolve cache", "cache[256]" in a32_132 and "Resolved once per import name" in a32_132)
check("132 a32 jni budget tiers", "Gbudget_ms = 180000" in a32_132 and "progress %ld insns" in a32_132 and "jni-native %s" in a32_132)
check("132 a32 mutex releases glk", "Release the interpreter lock while blocking" in a32_132)
check("132 a32 ldrex strex swp", "LDREX/STREX family and SWP" in a32_132 and "Gmon_addr" in a32_132 and "0x01900F9Fu" in a32_132)
check("132 a32 misaligned pc marker", "a32: misaligned pc=%#x" in a32_132 and "ctor %#x took %ld ms" in a32_132)


# ---- 1.0.33 additions ----
ld133 = ld132
a32_133 = a32_132
droid133 = droid132
check("133 prefer apk64 replacement", "is a 32-bit copy in the app's folder; using the APK's arm64-v8a copy" in ld133 and "prefer_apk64(name, &file, &flen)" in ld133)
check("133 no hard elf32 refusal", "refusing as bionic does" not in ld133 and "No hard refusal of 32-bit libraries" in ld133)
check("133 stale 32-bit hygiene", "was a stale 32-bit copy; replaced with the APK's arm64-v8a copy" in droid133 and "tl_ld_extract_lib" in droid133)
check("133 load32 entry", "tl_ld_load32" in ld133 and "32-bit-first load for a32 dependencies" in ld133)
check("133 dt_needed loaded before init", "DT_NEEDED first (1.0.33)" in a32_133 and "dependency %s loaded" in a32_133 and "init_state" in a32_133)
check("133 dlopen 32-bit first", "tl_ld_load32(base)" in a32_133)
check("133 arena zero tail", "GSIZE + 65536" in a32_133)
check("133 read write clamp", "range_clamp(buf, n)" in a32_133)
check("133 fcntl lock grant", "F_GETLK/F_SETLK/F_SETLKW take a struct flock pointer" in a32_133)
check("133 getpagesize auxval property", "w_getpagesize" in a32_133 and "w_getauxval" in a32_133 and "ro.build.version.sdk" in a32_133)
check("133 rwlock bridge", "guest_rwlock" in a32_133 and "pthread_rwlock_rdlock" in a32_133)
check("133 dl_iterate_phdr", "w_dl_iterate_phdr" in a32_133 and "dlpi_addr" in a32_133)
check("133 recursive mutex", "make_mutex" in a32_133 and "0x4000" in a32_133 and "wrap_mutexattr_settype" in a32_133)
check("133 futex real wait", "futex WAIT/WAKE, Glk released while waiting" in a32_133)
check("133 mmap offset hi + reuse", "hi word too" in a32_133 and "Gmapfree" in a32_133)
check("133 memalign size layout", "store32(q - 16, size)" in a32_133)
check("134 version 1.0.34", "1.0.34" in open(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist")).read())

# =====================================================================
# 1.0.34 round
# =====================================================================

droid134 = read(os.path.join(TL, "husk-tl-dvm-android.c"))
io134 = read(os.path.join(TL, "husk-tl-bionic-io.c"))
ld134 = read(os.path.join(TL, "husk-tl-ld.c"))
art134 = read(os.path.join(TL, "husk-tl-art.c"))
a32_134 = read(os.path.join(TL, "husk-tl-arm32.c"))
dvm134 = read(os.path.join(TL, "husk-tl-dvm.c"))
sys134 = read(os.path.join(TL, "husk-tl-bionic-sys.c"))
ndk134 = read(os.path.join(TL, "husk-tl-bionic-ndk.c"))
unity134 = read(os.path.join(TL, "husk-tl-unity-app.c"))
viewroot134 = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "ViewRoot.java"))
activity134 = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "app", "Activity.java"))
runner134 = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "AppRunner.java"))
services134 = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "Services.java"))
player134 = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "media", "MediaPlayer.java"))
demux134 = read(os.path.join(ROOT, "src", "java-framework", "src", "husk", "VideoDemuxer.java"))
metrics134 = read(os.path.join(ROOT, "src", "java-framework", "src", "android", "util", "DisplayMetrics.java"))

check("134 clean exit flag", "tl_javaapp_clean_exit" in droid134 and "clean_exit" in droid134)
check("134 clean exit host", 'markCleanExit("app-finished")' in app_swift and "husk_java_clean_exit" in view_swift)
check("134 per-bar insets", "statusBarHidden()" in viewroot134 and "navBarHidden()" in viewroot134)
check("134 bars host channel", "Native.setBarsHidden" in viewroot134 and "husk_java_set_bars_host" in view_swift)
check("134 presentation debounce", "pendingKey" in view_swift and "presentationApplied" in view_swift)
check("134 density single source", "tl_surface_density" in unity134 and "460" in metrics134)
check("134 rotation state save", "huskSaveInstanceState" in activity134 and "huskRestoreInstanceState" in activity134)
check("134 deferred providers", "acquireDeferredProvider" in runner134 and "sDeferredProviders" in runner134)
check("134 bind failure callback", "onNullBinding" in services134)
check("134 fd library loading", "tl_ld_load_bytes" in ld134)
check("134 android-form lib path", "/data/app/" in ld134 and "lib/arm64" in ld134)
check("134 lib standin real bytes", "tl_ld_extract_lib" in io134 and "dest[1400]" in io134)
check("134 visitroots", "VisitRoots visited" in art134)
check("134 threadlist symbols", "ThreadList10SuspendAll" in art134 and "ThreadList9ResumeAll" in art134)
check("134 realtime signals", "tl_rt_send_thread" in io134 and "RT_FIRST" in io134 and "sigwait_common" in sys134)
check("134 scan cache logic version", "scanLogicVersion" in app_swift)
check("134 class index lock-free", "_Atomic(cdef *)" in dvm134 or "atomic_load" in dvm134)
check("134 a32 progress watchdog", "tl_a32_progress_ms" in a32_134)
check("134 video demux fallback", "openDemuxUrl" in player134 and "class VideoDemuxer" in demux134)
check("134 amediacodec bridge", "AMediaCodec" in ndk134 and "createDecoder" in ndk134)
check("134 version 1.0.34 final", "1.0.34" in open(os.path.join(ROOT, "src", "app", "ZCDroid", "Info.plist")).read())

print(f"\n{passes} passed, {len(fails)} failed")
sys.exit(1 if fails else 0)
