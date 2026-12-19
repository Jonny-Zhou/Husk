#!/usr/bin/env python3
"""ZC Droid 1.0.17 verification: landscape presentation geometry + benchmark class/method presence + version stamps."""
import pathlib, re, sys
ROOT = pathlib.Path(__file__).parent
fails = []
def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  {detail}" if detail else ""))
    if not ok: fails.append(name)

# 1. geometry (rerun the standalone proof)
import subprocess
r = subprocess.run([sys.executable, str(ROOT/"verify117_geom.py")], capture_output=True, text=True)
check("landscape geometry proof", "fails: 0" in r.stdout, r.stdout.strip().splitlines()[-1] if r.stdout else r.stderr[:200])

# 2. TLUnityView structure
swift = (ROOT/"src/app/ZCDroid/TLUnityView.swift").read_text()
check("metal sublayer present", "let metalLayer = CAMetalLayer()" in swift and "layer.addSublayer(metalLayer)" in swift)
check("launch uses metalLayer", "tl_unity_launch(..., metalLayer" in swift or "metalLayer)" in swift)
check("no backing-layer cast", "layer as! CAMetalLayer" not in swift)
check("no bounds mutation for letterbox", "bounds = CGRect(origin: .zero, size: presentationRect.size)" not in swift)

# 3. benchmark classes exist in source tree
need_classes = [
 "src/java-framework/src/android/icu/text/DateTimePatternGenerator.java",
 "src/java-framework/src/android/icu/util/MeasureUnit.java",
 "src/java-framework/src/android/icu/util/GregorianCalendar.java",
 "src/java-framework/src/android/icu/util/BuddhistCalendar.java",
 "src/java-framework/src/android/icu/text/AlphabeticIndex.java",
 "src/java-framework/src/android/telephony/HwTelephonyManager.java",
 "src/java-framework/src/android/os/ProfilingTrigger.java",
 "src/java-framework/src/android/system/Int64Ref.java",
 "src/java-framework/src/android/system/StructPollfd.java",
 "src/java-framework/src/android/app/IActivityManager.java",
 "src/java-framework/src/android/content/IContentProvider.java",
 "src/java-framework/src/android/content/IIntentReceiver.java",
 "src/java-framework/src/android/os/IServiceManager.java",
 "src/java-framework/src/android/app/servertransaction/ClientTransaction.java",
 "src/java-framework/src/android/app/servertransaction/LaunchActivityItem.java",
 "src/java-framework/src/android/content/pm/PackageParser.java",
 "src/java-framework/src/android/view/ViewRootImpl.java",
 "src/java-framework/src/android/view/HardwareCanvas.java",
 "src/java-framework/src/android/view/DisplayEventReceiver.java",
 "src/java-framework/src/android/webkit/WebViewFactoryProvider.java",
 "src/java-framework/src/android/os/BatteryStats.java",
 "src/java-framework/src/android/net/sip/SipManager.java",
 "src/java-framework/src/android/annotation/NonNull.java",
]
for c in need_classes:
    check(f"class {c.split('/')[-1]}", (ROOT/c).exists())

# 4. key methods present
def has(path, needle):
    return needle in (ROOT/path).read_text()
check("DateFormat.HourCycle", has("src/java-framework/src/android/icu/text/DateFormat.java", "enum HourCycle"))
check("DateFormat.getInstanceForSkeleton", has("src/java-framework/src/android/icu/text/DateFormat.java", "getInstanceForSkeleton(String skeleton, java.util.Locale"))
check("NumberFormat.getNumberInstance(Locale)", has("src/java-framework/src/android/icu/text/NumberFormat.java", "getNumberInstance(java.util.Locale"))
check("Calendar.getType", has("src/java-framework/src/android/icu/util/Calendar.java", "getType()"))
check("UnlocalizedNumberFormatter.unit", has("src/java-framework/src/android/icu/number/UnlocalizedNumberFormatter.java", "unit(android.icu.util.MeasureUnit"))
check("Os.getxattr", has("src/java-framework/src/android/system/Os.java", "getxattr"))
check("Os.inet_pton", has("src/java-framework/src/android/system/Os.java", "inet_pton"))
check("View.getParentForAccessibility", has("src/java-framework/src/android/view/View.java", "getParentForAccessibility"))
check("ViewConfiguration()", has("src/java-framework/src/android/view/ViewConfiguration.java", "public ViewConfiguration()"))
check("Typeface.Builder(String)", has("src/java-framework/src/android/graphics/Typeface.java", "Builder(String path)"))
check("BubbleMetadata.Builder()", has("src/java-framework/src/android/app/Notification.java", "public Builder() {}"))
check("GnssStatus.Callback.onStarted", has("src/java-framework/gen-src/android/location/GnssStatus.java", "onStarted"))
check("PdfDocument.Page.getCanvas", has("src/java-framework/gen-src/android/graphics/pdf/PdfDocument.java", "getCanvas"))
check("SSLCertificateSocketFactory.getHttpSocketFactory", has("src/java-framework/gen-src/android/net/SSLCertificateSocketFactory.java", "getHttpSocketFactory"))
check("MediaDataSource.close abstract", has("src/java-framework/src/android/media/MediaDataSource.java", "abstract void close"))
check("view.RenderNode.destroyDisplayListData", has("src/java-framework/src/android/view/RenderNode.java", "destroyDisplayListData"))
check("ActivityThread.acquireProvider", has("src/java-framework/src/android/app/ActivityThread.java", "acquireProvider"))

# 5. version stamps 1.0.17 / build 18
plist = (ROOT/"src/app/ZCDroid/Info.plist").read_text()
check("Info.plist 1.0.17", "<string>1.0.17</string>" in plist)
check("Info.plist build 18", "<string>18</string>" in plist)
wf = (ROOT/".github/workflows/zcdroid.yml").read_text()
check("workflow 1.0.17 notes landscape", "横屏画面偏移" in wf)
pkg = (ROOT/"scripts/zcdroid_package.sh").read_text()
check("package gate 1.0.17", '"1.0.17"' in pkg)
check("package gate build 18", 'CFBundleVersion") != "18"' in pkg)
check("top inset cap 24", "capTop" in swift and "topCap: CGFloat = 24" in swift)
check("bar colors swift handler", "husk_java_set_bar_colors" in swift and "bar-colors.json" in swift)
check("bar colors native", has("src/java-framework/src/husk/Native.java", "reportBarColors"))
check("bar colors window report", has("src/java-framework/src/android/view/Window.java", "huskReportBarColors"))
check("bar colors dvm native", has("src/translation-layer-next/husk-tl-dvm-android.c", "N_reportBarColors"))
check("panic line extraction", has("src/app/ZCDroid/HuskLog.swift", "crash line:"))
check("apk switch unload", "husk_native_unload()" in swift and "switching" in swift)
check("egl surface recreation", has("src/translation-layer-next/husk-tl-dvm-android.c", "recreating the EGL surface"))
check("force present on resume", has("src/translation-layer-next/husk-tl-dvm-android.c", "force_present"))
check("bounded stop join", has("src/translation-layer-next/husk-tl-dvm-android.c", "join_bounded"))
check("surface cycle on host pause", has("src/java-framework/src/husk/AppRunner.java", "surfaceCycle"))
check("RecentTaskInfo fields", has("src/java-framework/src/android/app/ActivityManager.java", "topActivity, baseActivity, origActivity"))
check("CHAR_SEQUENCE_CREATOR typed", has("src/java-framework/src/android/text/TextUtils.java", "Parcelable.Creator<CharSequence> CHAR_SEQUENCE_CREATOR"))

print(f"\nfails: {len(fails)}")
sys.exit(1 if fails else 0)
