#!/usr/bin/env python3
"""1.0.16 verification: WeChat benchmark round (framework gaps) + 1.0.15 orientation matrix retained.

Static evidence (device run is Jonny's):
- WeChat 8.0.81 arm64 (weixin8081android3240 arm64): 220 arm64-v8a libs,
  16 KiB-aligned; libwechatcrash.so is arm64 (the 32-bit a32 thumb32 gap
  behind the earlier startup crash does not apply; the 1.0.13 crash-report
  no-op stub remains as backstop). 15 CSO-compressed libs are decompressed
  by WeChat's Java CsoLoader and loaded by path (core supports file-path
  loads, MarcoTV's soproxy proved it). Signature self-check reads real
  certs via husk.ApkSigner (signing block v3/v2, v1 fallback).
- Framework class coverage vs WeChat's android/* references: 24 missing
  classes in 1.0.15, all added in 1.0.16 (Os family, icu, RenderNode,
  DisplayListCanvas, ServiceManager, AnimationHandler+callback,
  AndroidHttpClient, SSLSockets, ViewDebug annotations, RemoteView,
  CopyOnWriteArray, PlaybackState.CustomAction.Builder).
- WeChat 8.0.42 is armeabi-v7a only (32-bit): a32 path + 17 missing
  android classes (same set minus icu date classes); arm64 8.0.81 is the
  primary target.
- Cows Vs Aliens: Cocos2d-x, armeabi (EABI v5), landscape; android
  framework refs fully covered already in 1.0.15.
- app-debug (com.example.real_android_settings): pure Java; icu.number +
  aconfig refs now covered.
"""
import sys, os

fails = 0
def check(cond, msg):
    global fails
    if not cond:
        print("FAIL", msg); fails += 1

SRC = "src/java-framework/src"
def has(path, *needles):
    p = os.path.join(SRC, path)
    ok = os.path.isfile(p)
    check(ok, f"missing file {path}")
    if not ok: return
    s = open(p).read()
    for n in needles:
        check(n in s, f"{path} lacks {n!r}")

# Os family
has("android/system/Os.java", "public static StructStat stat(", "public static FileDescriptor open(",
    "public static int read(", "public static int write(", "public static long lseek(",
    "public static void fsync(", "public static StructStatVfs statvfs(", "public static String strerror(")
has("android/system/OsConstants.java", "O_RDONLY", "S_IFDIR", "ENOENT", "SEEK_SET", "public static boolean S_ISDIR")
has("android/system/ErrnoException.java", "public final int errno")
has("android/system/StructStat.java", "st_size", "st_mtim")
has("android/system/StructStatVfs.java", "f_bavail")
has("android/system/StructTimespec.java", "tv_nsec")
has("android/system/StructUtsname.java", "machine")
print("android.system Os family: present")

# icu
has("android/icu/util/ULocale.java", "forLanguageTag", "toLocale()")
has("android/icu/util/TimeZone.java", "getTimeZone")
has("android/icu/util/Calendar.java", "getInstance", "getTimeInMillis", "implements Comparable<Calendar>")
has("android/icu/text/Format.java", "abstract StringBuffer format")
has("android/icu/text/DateFormat.java", "extends Format", "getDateTimeInstance")
has("android/icu/text/SimpleDateFormat.java", "extends DateFormat", "applyPattern")
has("android/icu/text/NumberFormat.java", "extends Format", "getInstance")
has("android/icu/text/DecimalFormat.java", "extends NumberFormat", "applyPattern")
has("android/icu/text/DecimalFormatSymbols.java", "getInstance")
has("android/icu/text/BreakIterator.java", "getCharacterInstance", "getWordInstance", "DONE")
has("android/icu/number/NumberFormatter.java", "withLocale")
has("android/icu/number/LocalizedNumberFormatter.java", "format(double")
has("android/icu/number/Precision.java", "fixedFraction")
print("android.icu minimal implementation: present")

# view/os/net stubs
has("android/view/RenderNode.java", "public static RenderNode create(", "beginRecording")
has("android/view/DisplayListCanvas.java", "extends Canvas")
has("android/os/ServiceManager.java", "getService", "checkService")
has("android/os/ServiceNotFoundException.java", "extends Exception")
has("android/animation/AnimationHandler.java", "interface AnimationFrameCallback", "doAnimationFrame")
has("android/net/http/AndroidHttpClient.java", "newInstance", "implements HttpClient")
has("android/net/ssl/SSLSockets.java", "isSupportedSocket", "setHostname")
has("android/os/flagging/AconfigPackage.java", "getBooleanFlagValue")
has("android/os/flagging/AconfigStorageReadException.java", "extends Exception")
print("view/os/net stubs: present")

# nested additions
vd = open("src/java-framework/gen-src/android/view/ViewDebug.java").read()
for n in ["@interface CapturedViewProperty", "@interface ExportedProperty", "@interface IntToString"]:
    check(n in vd, f"ViewDebug lacks {n}")
rv = open("src/java-framework/src/android/widget/RemoteViews.java").read()
check("@interface RemoteView" in rv, "RemoteViews lacks @RemoteView")
vt = open("src/java-framework/src/android/view/ViewTreeObserver.java").read()
check("class CopyOnWriteArray" in vt, "ViewTreeObserver lacks CopyOnWriteArray")
ps = open("src/java-framework/gen-src/android/media/session/PlaybackState.java").read()
check("class Builder" in ps and "CustomAction build()" in ps, "PlaybackState.CustomAction.Builder missing")
print("nested additions (ViewDebug/RemoteView/CopyOnWriteArray/CustomAction.Builder): present")

# signature path (pre-existing, must stay)
sig = open("src/java-framework/src/husk/ApkSigner.java").read()
check("fromSigningBlock" in sig and "0x7109871a" in sig, "ApkSigner signing-block parse missing")
pi = open("src/java-framework/src/android/content/pm/PackageInfo.java").read()
check("ApkSigner.signatures()" in pi, "PackageInfo.signatures not wired to ApkSigner")
print("signature self-check path (ApkSigner -> PackageInfo.signatures): present")

# orientation matrix retained from 1.0.15
swift = open("src/app/ZCDroid/TLUnityView.swift").read()
check("case .followWindow: return windowLandscape" in swift, "followWindow demand lost")
check("default: return .followWindow" in swift, "manifest default not followWindow")
dsrc = open("src/translation-layer-next/husk-tl-dvm-android.c").read()
dbody = dsrc[dsrc.index("void tl_javaapp_resize"):dsrc.index("void tl_javaapp_set_night_mode")]
check("tl_nwindow_resize(w, h)" in dbody, "tl_javaapp_resize lost nwindow sync")
print("1.0.15 orientation behavior retained")

info = open("src/app/ZCDroid/Info.plist").read()
check("<string>1.0.16</string>" in info and "<string>17</string>" in info, "Info.plist not 1.0.16/17")
print("Info.plist: 1.0.16 build 17")

print(f"\nfails: {fails}")
sys.exit(1 if fails else 0)
