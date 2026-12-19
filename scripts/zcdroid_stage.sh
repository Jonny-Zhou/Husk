#!/bin/bash
# ZC Droid: stage the core's runtime assets into build/zcdroid-assets/.
#
# The Java runtime, Android system files, ANGLE and MoltenVK come from the official
# Husk 3.4 IPA (the same binaries Husk ships); the Java framework dex is rebuilt
# from this tree so framework patches (e.g. 0001 ProgressBar) are in the core.
# ICU data is trimmed to en/zh/root locales and oversized non-essential fonts are
# dropped. Every size is written to build/zcdroid-report.txt for the release notes.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ASSETS="$ROOT/build/zcdroid-assets"
WORK="$ROOT/build/zcdroid-ipa"
REPORT="$ROOT/build/zcdroid-report.txt"
HUSK_IPA_URL="https://github.com/Leviidev/Husk/releases/download/3.4/Husk.ipa"
ICU_REL="com.android.i18n/etc/icu/icudt76l.dat"

mkdir -p "$ROOT/build"
{
  echo "ZC Droid core build report"
  echo "commit: $(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo unknown)"
  echo "date: $(date -u '+%Y-%m-%d %H:%M UTC')"
} > "$REPORT"

report() { echo "$*" | tee -a "$REPORT"; }
bytes() { python3 -c "import os,sys; print(os.path.getsize(sys.argv[1]))" "$1"; }
tree_bytes() { python3 -c "
import os,sys
total=0
for dp,_,fs in os.walk(sys.argv[1]):
    for f in fs: total+=os.path.getsize(os.path.join(dp,f))
print(total)" "$1"; }
sha256() { shasum -a 256 "$1" | cut -d' ' -f1; }

echo "==> downloading official Husk 3.4 IPA"
rm -rf "$WORK"
mkdir -p "$WORK/extract"
curl -L --fail --retry 3 -o "$WORK/Husk.ipa" "$HUSK_IPA_URL"
unzip -q "$WORK/Husk.ipa" -d "$WORK/extract"
APP="$(find "$WORK/extract/Payload" -maxdepth 1 -name '*.app' | head -1)"
[ -d "$APP" ] || { echo "no .app in Husk IPA" >&2; exit 1; }
report "husk_ipa_bytes: $(bytes "$WORK/Husk.ipa")"

echo "==> extracting core assets from $APP"
rm -rf "$ASSETS"
mkdir -p "$ASSETS"
cp -R "$APP/java-runtime" "$ASSETS/java-runtime"
cp -R "$APP/android-system" "$ASSETS/android-system"
cp "$APP/Frameworks/libANGLE-shared.dylib" "$ASSETS/libANGLE-shared.dylib"
cp -R "$APP/Frameworks/MoltenVK.framework" "$ASSETS/MoltenVK.framework"
CACERT_SRC="$(find "$APP" -name cacert.pem | head -1)"
[ -n "$CACERT_SRC" ] || { echo "cacert.pem not found in Husk bundle" >&2; exit 1; }
cp "$CACERT_SRC" "$ASSETS/cacert.pem"
report "cacert_bundle_path: ${CACERT_SRC#$APP/}"
report "java_runtime_before_bytes: $(tree_bytes "$ASSETS/java-runtime")"
report "android_system_before_bytes: $(tree_bytes "$ASSETS/android-system")"
report "angle_bytes: $(bytes "$ASSETS/libANGLE-shared.dylib")"
report "moltenvk_bytes: $(tree_bytes "$ASSETS/MoltenVK.framework")"
report "official_framework_dex_bytes: $(bytes "$ASSETS/java-runtime/husk-framework.dex")"
report "icu_before_bytes: $(bytes "$ASSETS/java-runtime/$ICU_REL")"
report "fonts_before_bytes: $(tree_bytes "$ASSETS/android-system/fonts")"
report "fonts_before_count: $(find "$ASSETS/android-system/fonts" -type f | wc -l | tr -d ' ')"

echo "==> rebuilding Java framework dex (src/java-framework/build.sh)"
: "${JAVA_HOME:?setup-java must provide JAVA_HOME}"
R8_JAR="$ROOT/build/r8.jar"
if [ ! -f "$R8_JAR" ]; then
  curl -L --fail --retry 3 -o "$R8_JAR" \
    "https://dl.google.com/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar" \
  || curl -L --fail --retry 3 -o "$R8_JAR" \
    "https://storage.googleapis.com/r8-releases/raw/8.5.35/r8.jar"
fi
HUSK_JDK="$JAVA_HOME" HUSK_D8="$R8_JAR" \
  bash "$ROOT/src/java-framework/build.sh" "$ASSETS/java-runtime/husk-framework.dex"
[ -f "$ASSETS/java-runtime/husk-framework-core.dex" ] || { echo "core dex missing after rebuild" >&2; exit 1; }
report "rebuilt_framework_dex_bytes: $(bytes "$ASSETS/java-runtime/husk-framework.dex")"
report "rebuilt_framework_dex_sha256: $(sha256 "$ASSETS/java-runtime/husk-framework.dex")"
report "rebuilt_framework_core_dex_bytes: $(bytes "$ASSETS/java-runtime/husk-framework-core.dex")"
report "rebuilt_framework_core_dex_sha256: $(sha256 "$ASSETS/java-runtime/husk-framework-core.dex")"

echo "==> trimming ICU data to en/zh/root locales"
if python3 - "$ASSETS/java-runtime/$ICU_REL" >> "$REPORT" 2>&1 <<'PY'
import os, re, shutil, subprocess, sys

dat = sys.argv[1]
icupkg = shutil.which("icupkg")
if not icupkg:
    # icupkg installs under sbin, not bin (Homebrew icu4c included). The dat is
    # icudt76l, so ICU 76's icupkg is preferred: ICU 79's silently removed nothing.
    for cand in ("/opt/homebrew/opt/icu4c@76/sbin/icupkg", "/opt/homebrew/opt/icu4c@76/bin/icupkg",
                 "/usr/local/opt/icu4c@76/sbin/icupkg", "/usr/local/opt/icu4c@76/bin/icupkg",
                 "/opt/homebrew/opt/icu4c/sbin/icupkg", "/opt/homebrew/opt/icu4c/bin/icupkg",
                 "/usr/local/opt/icu4c/sbin/icupkg", "/usr/local/opt/icu4c/bin/icupkg",
                 "/usr/sbin/icupkg"):
        if os.path.exists(cand):
            icupkg = cand
            break
if not icupkg:
    print("icu_trim: failed (icupkg not found)")
    sys.exit(1)

before = os.path.getsize(dat)
backup = dat + ".orig"
shutil.copy2(dat, backup)
try:
    listing = subprocess.run([icupkg, "-l", dat], capture_output=True, text=True, check=True).stdout
    # Newer icupkg versions may print extra columns after the item name; the item
    # name is the first token. (Taking whole lines once made every item look like a
    # non-.res file, so nothing was removed.)
    items = [l.split()[0] for l in listing.splitlines() if l.strip()]
    print(f"icu_trim_listing_sample: {[l for l in listing.splitlines() if l.strip()][:3]}")

    def keep(item):
        if not item.endswith(".res"):
            return True  # converters, break rules, collation data: non-locale, all kept
        stem = item.rsplit("/", 1)[-1][:-4]
        if stem in ("res_index", "pool"):
            return True
        return stem == "root" or stem == "en" or stem.startswith("en_") \
            or stem == "zh" or stem.startswith("zh_")

    extra = set()  # dependency closure (e.g. rbnf/zh_Hant_HK needs rbnf/yue)
    tmp = dat[:-4] + "-trim.dat"  # icupkg requires the output name to end in .dat
    remove_file = dat + ".remove"
    for _ in range(30):
        remove = [i for i in items if not keep(i) and i not in extra]
        with open(remove_file, "w") as f:
            f.write("\n".join(remove) + "\n")
        r = subprocess.run([icupkg, "-r", remove_file, dat, tmp], capture_output=True, text=True)
        if r.returncode == 0:
            break
        m = re.search(r"depends on missing item (\S+)", r.stderr + r.stdout)
        if not m:
            raise RuntimeError((r.stderr + r.stdout).strip()[:400])
        extra.add(m.group(1))
    else:
        raise RuntimeError("dependency closure did not converge")

    kept = subprocess.run([icupkg, "-l", tmp], capture_output=True, text=True, check=True).stdout
    kept_count = len([l.split()[0] for l in kept.splitlines() if l.strip()])
    remove_count = len(items) - kept_count
    print(f"icu_trim_detail: icupkg={icupkg} items={len(items)} removed={remove_count}")
    if remove_count == 0:
        raise RuntimeError("icupkg removed nothing (list format or ICU version mismatch)")
    os.replace(tmp, dat)
    after = os.path.getsize(dat)
    print(f"icu_trim: ok (kept {kept_count} of {len(items)} items; dependency closure kept: {sorted(extra) or 'none'})")
    print(f"icu_after_bytes: {after}")
    print(f"icu_saved_bytes: {before - after}")
except Exception as e:
    shutil.copy2(backup, dat)
    print(f"icu_trim: failed ({e}); shipping untrimmed ICU")
    sys.exit(1)
finally:
    for p in (backup, dat[:-4] + "-trim.dat", dat + ".remove"):
        if os.path.exists(p):
            os.remove(p)
PY
then
  echo "ICU trim ok"
else
  echo "ICU trim failed; untrimmed ICU staged (see report)"
fi

echo "==> trimming oversized fonts"
python3 - "$ASSETS/android-system/fonts" >> "$REPORT" <<'PY'
import os, sys

fonts = sys.argv[1]
limit = 2 * 1024 * 1024
keep_prefixes = ("Roboto", "NotoSans-Regular", "NotoSans-Bold",
                 "NotoSerif-Regular", "NotoSerif-Bold", "DroidSansMono")
removed = []
for name in sorted(os.listdir(fonts)):
    path = os.path.join(fonts, name)
    if not os.path.isfile(path):
        continue
    if os.path.getsize(path) > limit and not name.startswith(keep_prefixes):
        removed.append(f"{name} ({os.path.getsize(path)} bytes)")
        os.remove(path)
total = sum(os.path.getsize(os.path.join(fonts, n)) for n in os.listdir(fonts)
            if os.path.isfile(os.path.join(fonts, n)))
print(f"fonts_removed: {'; '.join(removed) if removed else 'none'}")
print(f"fonts_after_bytes: {total}")
print(f"fonts_after_count: {len([n for n in os.listdir(fonts) if os.path.isfile(os.path.join(fonts, n))])}")
PY

report "java_runtime_after_bytes: $(tree_bytes "$ASSETS/java-runtime")"
report "android_system_after_bytes: $(tree_bytes "$ASSETS/android-system")"
report "staged_assets_bytes: $(tree_bytes "$ASSETS")"
echo "==> staged: $ASSETS"
cat "$REPORT"
