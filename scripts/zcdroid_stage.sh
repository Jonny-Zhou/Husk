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

# The Husk IPA and the R8 jar are version-pinned downloads; CI caches them
# under build/, so skip whichever is already present and fetch the rest in
# parallel.
R8_JAR="$ROOT/build/r8.jar"
R8_URL="https://dl.google.com/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar"
R8_FALLBACK="https://storage.googleapis.com/r8-releases/raw/8.5.35/r8.jar"
rm -rf "$WORK/extract"
mkdir -p "$WORK/extract"
download_ipa() {
  if [ -f "$WORK/Husk.ipa" ]; then
    echo "==> Husk 3.4 IPA already present (cache)"
  else
    echo "==> downloading official Husk 3.4 IPA"
    curl -L --fail --retry 3 -o "$WORK/Husk.ipa" "$HUSK_IPA_URL"
  fi
}
download_r8() {
  if [ -f "$R8_JAR" ]; then
    echo "==> R8 jar already present (cache)"
  else
    echo "==> downloading R8 8.5.35"
    curl -L --fail --retry 3 -o "$R8_JAR" "$R8_URL" \
      || curl -L --fail --retry 3 -o "$R8_JAR" "$R8_FALLBACK"
  fi
}
download_ipa & DL_IPA_PID=$!
download_r8 & DL_R8_PID=$!
wait $DL_IPA_PID
wait $DL_R8_PID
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
[ -f "$R8_JAR" ] || { echo "R8 jar missing after download step: $R8_JAR" >&2; exit 1; }
HUSK_JDK="$JAVA_HOME" HUSK_D8="$R8_JAR" \
  bash "$ROOT/src/java-framework/build.sh" "$ASSETS/java-runtime/husk-framework.dex"
[ -f "$ASSETS/java-runtime/husk-framework-core.dex" ] || { echo "core dex missing after rebuild" >&2; exit 1; }
report "rebuilt_framework_dex_bytes: $(bytes "$ASSETS/java-runtime/husk-framework.dex")"
report "rebuilt_framework_dex_sha256: $(sha256 "$ASSETS/java-runtime/husk-framework.dex")"
report "rebuilt_framework_core_dex_bytes: $(bytes "$ASSETS/java-runtime/husk-framework-core.dex")"
report "rebuilt_framework_core_dex_sha256: $(sha256 "$ASSETS/java-runtime/husk-framework-core.dex")"

echo "==> trimming ICU data to en/zh/root locales"
# The trim rewrites the .dat package directly (parse the TOC, keep the en/zh/root
# locale items plus every non-locale item, rebuild). icupkg only verifies the
# result when present: ICU 79's icupkg silently removed nothing from this
# icudt76l package with a bare-name remove list (its TOC names carry the
# icudt76l/ prefix), so the package rewrite is the reliable path. The header
# and item bytes are copied verbatim, so the result is the same package with
# fewer items. yue (Cantonese) is kept too: rbnf/zh_Hant_HK depends on it.
if python3 - "$ASSETS/java-runtime/$ICU_REL" >> "$REPORT" 2>&1 <<'ICUPY'
import os, shutil, struct, subprocess, sys, tempfile

dat = sys.argv[1]
before = os.path.getsize(dat)
backup = dat + ".orig"
shutil.copy2(dat, backup)

def parse(data):
    header_size = struct.unpack_from("<H", data, 0)[0]
    if data[2:4] != b"\xda\x27" or data[12:16] != b"CmnD":
        raise ValueError("not an ICU common data package")
    toc = header_size
    count = struct.unpack_from("<I", data, toc)[0]
    entries = []
    for i in range(count):
        name_off, data_off = struct.unpack_from("<II", data, toc + 4 + i * 8)
        end = data.index(b"\x00", toc + name_off)
        entries.append((data[toc + name_off:end].decode(), data_off))
    items = []
    for i, (name, off) in enumerate(entries):
        start = toc + off
        end = toc + entries[i + 1][1] if i + 1 < count else len(data)
        items.append((name, data[start:end]))
    return data[:header_size], items

def rebuild(header, items):
    count = len(items)
    strings = b"".join(n.encode() + b"\x00" for n, _ in items)
    entries_size = 4 + count * 8
    data_start = (entries_size + len(strings) + 15) & ~15
    toc = bytearray(struct.pack("<I", count))
    body = bytearray()
    name_off = entries_size
    data_off = data_start
    for name, blob in items:
        pad = (-data_off) % 16
        if pad:
            body += b"\x00" * pad
            data_off += pad
        toc += struct.pack("<II", name_off, data_off)
        name_off += len(name.encode()) + 1
        body += blob
        data_off += len(blob)
    out = bytearray(header)
    out += toc
    out += strings
    out += b"\x00" * (data_start - (entries_size + len(strings)))
    out += body
    return bytes(out)

import re
# A locale .res stem is an ISO language code (2-3 lowercase letters) plus
# optional subtags. Anything else ending in .res is supplemental data the
# runtime loads by name (langInfo, supplementalData, plurals, units, ...)
# and must survive the trim: dropping langInfo.res made libcore's
# LocaleData fail to initialise, which killed every app that touches
# Calendar/SimpleDateFormat at startup (core 1.0.1-1.0.5 device logs).
LOCALE_STEM = re.compile(r"^[a-z]{2,3}(_[A-Za-z0-9]*)*$")

def keep(name):
    base = name.rsplit("/", 1)[-1]
    if not base.endswith(".res"):
        return True  # converters, break rules, collation data: non-locale, all kept
    stem = base[:-4]
    if stem in ("res_index", "pool"):
        return True
    if not LOCALE_STEM.match(stem):
        return True  # supplemental/non-locale data, loaded by name at runtime
    return stem == "root" or stem == "en" or stem.startswith("en_") \
        or stem == "zh" or stem.startswith("zh_") \
        or stem == "yue" or stem.startswith("yue_")

try:
    data = open(dat, "rb").read()
    header, items = parse(data)
    kept = [(n, b) for n, b in items if keep(n)]
    if len(kept) == len(items):
        raise RuntimeError("nothing to remove")
    trimmed = rebuild(header, kept)
    header2, items2 = parse(trimmed)
    if items2 != kept or header2 != header:
        raise RuntimeError("rebuilt package does not round-trip")
    # Gate: the runtime loads these by name; a trim that drops any of them
    # breaks LocaleData/Calendar initialisation for every app.
    required = ["langInfo.res", "supplementalData.res", "plurals.res",
                "pluralRanges.res", "numberingSystems.res", "keyTypeData.res",
                "currencyNumericCodes.res", "units.res", "dayPeriods.res",
                "genderList.res", "grammaticalFeatures.res", "metadata.res",
                "icustd.res", "icuver.res", "res_index.res", "pool.res",
                "root.res", "en.res", "zh.res", "curr/supplementalData.res",
                "zone/tzdbNames.res"]
    kept_names = {n for n, _ in kept}
    missing = [r for r in required
               if not any(n == r or n.endswith("/" + r) for n in kept_names)]
    if missing:
        raise RuntimeError(f"required ICU items trimmed away: {missing}")
    print(f"icu_required_items: ok ({len(required)} present)")
    icupkg = shutil.which("icupkg")
    if not icupkg:
        for cand in ("/opt/homebrew/opt/icu4c/sbin/icupkg", "/usr/local/opt/icu4c/sbin/icupkg",
                     "/usr/sbin/icupkg"):
            if os.path.exists(cand):
                icupkg = cand
                break
    verified = "python round-trip"
    if icupkg:
        with tempfile.TemporaryDirectory() as td:
            probe = os.path.join(td, "icudt76l.dat")
            open(probe, "wb").write(trimmed)
            listing = subprocess.run([icupkg, "-l", probe], capture_output=True, text=True, check=True).stdout
            listed = [l.split()[0] for l in listing.splitlines() if l.strip()]
            if len(listed) != len(kept):
                raise RuntimeError(f"icupkg lists {len(listed)} items, expected {len(kept)}")
            verified = f"icupkg ({icupkg}) + python round-trip"
    open(dat, "wb").write(trimmed)
    after = os.path.getsize(dat)
    print(f"icu_trim: ok (kept {len(kept)} of {len(items)} items; verified by {verified})")
    print(f"icu_after_bytes: {after}")
    print(f"icu_saved_bytes: {before - after}")
except Exception as e:
    shutil.copy2(backup, dat)
    print(f"icu_trim: failed ({e}); shipping untrimmed ICU")
    sys.exit(1)
finally:
    if os.path.exists(backup):
        os.remove(backup)
ICUPY
then
  echo "ICU trim ok"
else
  echo "ICU trim failed; untrimmed ICU staged (see report)"
fi

echo "==> trimming oversized fonts"
python3 - "$ASSETS/android-system/fonts" >> "$REPORT" <<'FONTPY'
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
FONTPY

report "java_runtime_after_bytes: $(tree_bytes "$ASSETS/java-runtime")"
report "android_system_after_bytes: $(tree_bytes "$ASSETS/android-system")"
report "staged_assets_bytes: $(tree_bytes "$ASSETS")"
echo "==> staged: $ASSETS"
cat "$REPORT"
