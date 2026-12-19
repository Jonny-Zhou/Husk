#!/bin/bash
# ZC Droid: validate the built ZCDroid.app, write core-manifest.json into it, sign
# ad hoc (Husk's entitlements, inside out like scripts/package_ipa.sh) and zip the
# IPA. Usage: zcdroid_package.sh <derived-data-dir> <output.ipa>
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DD="${1:?derived data dir}"
OUT="${2:?output ipa}"
REPORT="$ROOT/build/zcdroid-report.txt"
APP="$DD/Build/Products/Release-iphoneos/ZCDroid.app"
ASSETS="$ROOT/build/zcdroid-assets"
ICU_REL="java-runtime/com.android.i18n/etc/icu/icudt76l.dat"

[ -d "$APP" ] || { echo "no app bundle at $APP" >&2; exit 1; }
report() { echo "$*" | tee -a "$REPORT"; }

echo "==> validating bundle"
PLIST="$APP/Info.plist"
rc=0
for key in CFBundleIdentifier CFBundleExecutable CFBundleName \
           CFBundlePackageType CFBundleVersion CFBundleShortVersionString \
           MinimumOSVersion UIDeviceFamily; do
    val="$(/usr/libexec/PlistBuddy -c "Print :$key" "$PLIST" 2>/dev/null || true)"
    if [ -z "$val" ]; then
        echo "  MISSING  $key" >&2; rc=1
    else
        printf "  ok       %-28s %s\n" "$key" "$(echo "$val" | head -1)"
    fi
done
BID="$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$PLIST")"
[ "$BID" = "com.jonny.zcdroid" ] || { echo "  WRONG    bundle id $BID" >&2; rc=1; }
VER="$(/usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" "$PLIST")"
[ "$VER" = "1.0.0" ] || { echo "  WRONG    version $VER" >&2; rc=1; }
EXE="$(/usr/libexec/PlistBuddy -c "Print :CFBundleExecutable" "$PLIST")"
[ -f "$APP/$EXE" ] || { echo "  MISSING  executable $EXE" >&2; rc=1; }
for f in "Frameworks/libANGLE-shared.dylib" "Frameworks/MoltenVK.framework/MoltenVK" \
         "java-runtime/husk-framework.dex" "java-runtime/husk-framework-core.dex" \
         "$ICU_REL" "cacert.pem" "android-system/fonts"; do
    if [ ! -e "$APP/$f" ]; then echo "  MISSING  $f" >&2; rc=1; else echo "  ok       $f"; fi
done
if ! cmp -s "$ASSETS/java-runtime/husk-framework.dex" "$APP/java-runtime/husk-framework.dex"; then
    echo "  STALE    bundled husk-framework.dex differs from the rebuilt dex" >&2; rc=1
else
    echo "  ok       bundled dex matches the rebuilt dex"
fi
[ $rc -eq 0 ] || { echo "bundle validation failed; refusing to package" >&2; exit 1; }

echo "==> stamping build identity"
COMMIT="$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo unknown)"
git -C "$ROOT" diff --quiet 2>/dev/null || COMMIT="$COMMIT-dirty"
plutil -replace ZCDroidBuildCommit -string "$COMMIT" "$PLIST"
plutil -replace ZCDroidBuildDate -string "$(date -u '+%Y-%m-%d %H:%M UTC')" "$PLIST"

echo "==> writing core-manifest.json"
python3 - "$APP" "$EXE" >> "$REPORT" <<'PY'
import hashlib, json, os, sys

app, exe = sys.argv[1], sys.argv[2]
paths = [exe,
         "java-runtime/husk-framework.dex",
         "Frameworks/libANGLE-shared.dylib",
         "java-runtime/com.android.i18n/etc/icu/icudt76l.dat"]
files = []
for rel in paths:
    p = os.path.join(app, rel)
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    files.append({"path": rel, "sha256": h.hexdigest(), "size": os.path.getsize(p)})
manifest = {"version": "1.0.0", "files": files}
with open(os.path.join(app, "core-manifest.json"), "w") as f:
    json.dump(manifest, f, indent=2)
    f.write("\n")
print("core_manifest: " + json.dumps(manifest))
print("core_manifest_note: executable/ANGLE hashes are pre-sign; re-signing on install "
      "changes them. The dex and ICU hashes are stable.")
PY

echo "==> packaging (ad-hoc sign, inside out)"
STAGE="$(mktemp -d "$DD/stage.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT
mkdir -p "$STAGE/Payload"
cp -R "$APP" "$STAGE/Payload/"
SAPP="$STAGE/Payload/ZCDroid.app"
sign() { codesign --force --sign - --timestamp=none "$@"; }
find "$SAPP" -name "*.dylib" -not -path "*/Frameworks/*.framework/*" | while read -r f; do sign "$f"; done
for fw in "$SAPP"/Frameworks/*.framework; do [ -d "$fw" ] && sign "$fw"; done
sign --entitlements "$ROOT/src/app/Husk/Husk.entitlements" "$SAPP"
EMBEDDED_ENTS="$(codesign -d --entitlements - "$SAPP" 2>&1 || true)"
if ! grep -qE "get-task-allow|dynamic-codesigning" <<< "$EMBEDDED_ENTS"; then
    echo "entitlements did not embed; refusing to package" >&2
    exit 1
fi
echo "  ok       entitlements embedded"
TMP_OUT="$STAGE/package.tmp"
( cd "$STAGE" && zip -qry "$TMP_OUT" Payload )
mkdir -p "$(dirname "$OUT")"
mv -f "$TMP_OUT" "$OUT"

# Publish gate: verify the packaged IPA itself (not just the staged bundle).
# The release step only runs if this passes: bundle identity/version, ANGLE
# present, packaged dex identical to the rebuilt dex, and the stable
# core-manifest hashes (dex, ICU) matching the packaged files.
echo "==> verifying packaged IPA (publish gate)"
python3 - "$OUT" "$ASSETS/java-runtime/husk-framework.dex" <<'PY'
import hashlib, json, plistlib, sys, zipfile

ipa, rebuilt_dex = sys.argv[1], sys.argv[2]
APP = "Payload/ZCDroid.app/"

def fail(msg):
    print(f"publish gate FAILED: {msg}", file=sys.stderr)
    sys.exit(1)

def sha(data):
    return hashlib.sha256(data).hexdigest()

with zipfile.ZipFile(ipa) as z:
    names = set(z.namelist())
    info = plistlib.loads(z.read(APP + "Info.plist"))
    if info.get("CFBundleIdentifier") != "com.jonny.zcdroid":
        fail(f"bundle id {info.get('CFBundleIdentifier')}")
    if info.get("CFBundleShortVersionString") != "1.0.0":
        fail(f"version {info.get('CFBundleShortVersionString')}")
    if info.get("CFBundleExecutable") != "ZCDroid":
        fail(f"executable {info.get('CFBundleExecutable')}")
    for required in ("ZCDroid", "Frameworks/libANGLE-shared.dylib",
                     "Frameworks/MoltenVK.framework/MoltenVK",
                     "core-manifest.json",
                     "java-runtime/husk-framework.dex",
                     "java-runtime/husk-framework-core.dex",
                     "java-runtime/com.android.i18n/etc/icu/icudt76l.dat",
                     "cacert.pem"):
        if APP + required not in names:
            fail(f"missing {required}")
    manifest = json.loads(z.read(APP + "core-manifest.json"))
    if manifest.get("version") != "1.0.0":
        fail(f"manifest version {manifest.get('version')}")
    entries = {e["path"]: e for e in manifest["files"]}
    dex = z.read(APP + "java-runtime/husk-framework.dex")
    if sha(dex) != entries["java-runtime/husk-framework.dex"]["sha256"]:
        fail("packaged dex hash != core-manifest dex hash")
    with open(rebuilt_dex, "rb") as f:
        if dex != f.read():
            fail("packaged dex != rebuilt dex")
    icu = z.read(APP + "java-runtime/com.android.i18n/etc/icu/icudt76l.dat")
    if sha(icu) != entries["java-runtime/com.android.i18n/etc/icu/icudt76l.dat"]["sha256"]:
        fail("packaged ICU hash != core-manifest ICU hash")
    if any(n.startswith(APP + "PlugIns/") for n in names):
        fail("unexpected PlugIns in core bundle")
print("publish gate OK: bundle identity, ANGLE/MoltenVK, dex match, manifest hashes")
PY

echo "==> report"
python3 - "$SAPP" "$OUT" "$EXE" >> "$REPORT" <<'PY'
import hashlib, os, sys

app, ipa, exe = sys.argv[1], sys.argv[2], sys.argv[3]

def size(p):
    if os.path.isfile(p):
        return os.path.getsize(p)
    total = 0
    for dp, _, fs in os.walk(p):
        for f in fs:
            total += os.path.getsize(os.path.join(dp, f))
    return total

parts = {
    "app_total_bytes": size(app),
    "executable_bytes": size(os.path.join(app, exe)),
    "java_runtime_bytes": size(os.path.join(app, "java-runtime")),
    "android_system_bytes": size(os.path.join(app, "android-system")),
    "angle_bytes": size(os.path.join(app, "Frameworks/libANGLE-shared.dylib")),
    "moltenvk_bytes": size(os.path.join(app, "Frameworks/MoltenVK.framework")),
}
parts["other_bytes"] = parts["app_total_bytes"] - sum(
    v for k, v in parts.items() if k != "app_total_bytes")
for k, v in parts.items():
    print(f"{k}: {v}")
h = hashlib.sha256()
with open(ipa, "rb") as f:
    for chunk in iter(lambda: f.read(1 << 20), b""):
        h.update(chunk)
print(f"ipa_bytes: {os.path.getsize(ipa)}")
print(f"ipa_sha256: {h.hexdigest()}")
PY
report "ipa_path: $(basename "$OUT")"
cat "$REPORT"
echo "==> $OUT"
