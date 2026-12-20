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
[ "$VER" = "1.0.37" ] || { echo "  WRONG    version $VER" >&2; rc=1; }
CONTRACT="$(/usr/libexec/PlistBuddy -c "Print :ZCDroidContractVersion" "$PLIST" 2>/dev/null || true)"
[ "$CONTRACT" = "1" ] || { echo "  WRONG    contract version $CONTRACT" >&2; rc=1; }
MINHOST="$(/usr/libexec/PlistBuddy -c "Print :ZCDroidMinHostVersion" "$PLIST" 2>/dev/null || true)"
[ "$MINHOST" = "2.0.0.25" ] || { echo "  WRONG    min host version $MINHOST" >&2; rc=1; }
EXE="$(/usr/libexec/PlistBuddy -c "Print :CFBundleExecutable" "$PLIST")"
[ -f "$APP/$EXE" ] || { echo "  MISSING  executable $EXE" >&2; rc=1; }
for f in "Frameworks/libANGLE-shared.dylib" "Frameworks/MoltenVK.framework/MoltenVK" \
         "java-runtime/husk-framework.dex" "java-runtime/husk-framework-core.dex" \
         "java-runtime/framework-res.apk" \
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
# Data files only. Mach-O binaries (the executable, ANGLE, MoltenVK) are
# deliberately excluded: ZC re-signs the guest on install, which rewrites
# their bytes and invalidates any hash recorded here — a manifest entry
# that can never verify is worse than none. These four data files are
# never touched by signing, so their hashes stay valid on device.
paths = ["java-runtime/husk-framework.dex",
         "java-runtime/husk-framework-core.dex",
         "java-runtime/com.android.i18n/etc/icu/icudt76l.dat",
         "java-runtime/framework-res.apk"]
files = []
for rel in paths:
    p = os.path.join(app, rel)
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    files.append({"path": rel, "sha256": h.hexdigest(), "size": os.path.getsize(p)})
# Compatibility surface (1.0.30): build + contract + host floor ride in the
# manifest so the host can judge an installed core without launching it.
# contractVersion is the launch-contract version (ZCDroidCompat in
# ZCDroidApp.swift); minHostVersion is the hard floor (a host below it must
# not install or launch this core); recommendedHostVersion is the soft
# floor (below it the core runs degraded). The same fields are emitted for
# the Source repo's ZCDroid/core/version.json by the report step below —
# see scripts/zcdroid_version_template.json for the full spec.
manifest = {"version": "1.0.37", "build": 38, "contractVersion": 1,
            "minHostVersion": "2.0.0.25", "recommendedHostVersion": "2.0.0.44",
            "files": files}
with open(os.path.join(app, "core-manifest.json"), "w") as f:
    json.dump(manifest, f, indent=2)
    f.write("\n")
print("core_manifest: " + json.dumps(manifest))
print("core_manifest_note: data files only (dex x2, ICU, framework-res.apk); "
      "Mach-O hashes are excluded because ZC re-signing invalidates them.")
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
# present, packaged dex identical to the rebuilt dex, core-manifest listing
# ONLY the four data files (no Mach-O entries — ZC re-signing invalidates
# those hashes), and every manifest hash matching the packaged file.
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
    if info.get("CFBundleShortVersionString") != "1.0.37":
        fail(f"version {info.get('CFBundleShortVersionString')}")
    if info.get("CFBundleVersion") != "38":
        fail(f"build {info.get('CFBundleVersion')}")
    if info.get("ZCDroidContractVersion") != 1:
        fail(f"contract version {info.get('ZCDroidContractVersion')}")
    if info.get("ZCDroidMinHostVersion") != "2.0.0.25":
        fail(f"min host version {info.get('ZCDroidMinHostVersion')}")
    if info.get("CFBundleExecutable") != "ZCDroid":
        fail(f"executable {info.get('CFBundleExecutable')}")
    for required in ("ZCDroid", "Frameworks/libANGLE-shared.dylib",
                     "Frameworks/MoltenVK.framework/MoltenVK",
                     "core-manifest.json",
                     "java-runtime/husk-framework.dex",
                     "java-runtime/husk-framework-core.dex",
                     "java-runtime/com.android.i18n/etc/icu/icudt76l.dat",
                     "java-runtime/framework-res.apk",
                     "cacert.pem"):
        if APP + required not in names:
            fail(f"missing {required}")
    manifest = json.loads(z.read(APP + "core-manifest.json"))
    if manifest.get("version") != "1.0.37":
        fail(f"manifest version {manifest.get('version')}")
    if manifest.get("build") != 38:
        fail(f"manifest build {manifest.get('build')}")
    if manifest.get("contractVersion") != 1:
        fail(f"manifest contractVersion {manifest.get('contractVersion')}")
    if manifest.get("minHostVersion") != "2.0.0.25":
        fail(f"manifest minHostVersion {manifest.get('minHostVersion')}")
    if manifest.get("recommendedHostVersion") != "2.0.0.44":
        fail(f"manifest recommendedHostVersion {manifest.get('recommendedHostVersion')}")
    entries = {e["path"]: e for e in manifest["files"]}
    DATA_FILES = ("java-runtime/husk-framework.dex",
                  "java-runtime/husk-framework-core.dex",
                  "java-runtime/com.android.i18n/etc/icu/icudt76l.dat",
                  "java-runtime/framework-res.apk")
    if set(entries) != set(DATA_FILES):
        fail(f"core-manifest must list exactly the data files, got {sorted(entries)}")
    for rel in DATA_FILES:
        blob = z.read(APP + rel)
        if sha(blob) != entries[rel]["sha256"]:
            fail(f"packaged {rel} hash != core-manifest hash")
        if len(blob) != entries[rel]["size"]:
            fail(f"packaged {rel} size != core-manifest size")
    dex = z.read(APP + "java-runtime/husk-framework.dex")
    with open(rebuilt_dex, "rb") as f:
        if dex != f.read():
            fail("packaged dex != rebuilt dex")
    if any(n.startswith(APP + "PlugIns/") for n in names):
        fail("unexpected PlugIns in core bundle")
print("publish gate OK: bundle identity, ANGLE/MoltenVK, dex match, data-file manifest hashes")
PY

echo "==> report"
python3 - "$SAPP" "$OUT" "$EXE" "$ROOT/build/zcdroid-version.json" >> "$REPORT" <<'PY'
import hashlib, json, os, sys

app, ipa, exe, version_json = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]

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
# The Source repo's ZCDroid/core/version.json content for this build
# (1.0.30): emitted here so size/SHA always describe the packaged IPA,
# never a hand-copied number. The integrator copies this file to the
# Source repo unchanged. Field spec: scripts/zcdroid_version_template.json.
# Update rule the host must apply: an update exists only when
# (latest, build) is strictly newer than the installed core's
# (version, build) — numeric dotted compare, build breaks a version tie;
# equal or lower is never an update (no downgrade prompts).
fragment = {
    "latest": "1.0.37",
    "build": 38,
    "contractVersion": 1,
    "minHostVersion": "2.0.0.25",
    "recommendedHostVersion": "2.0.0.44",
    "ipa": os.path.basename(ipa),
    "size": os.path.getsize(ipa),
    "sha256": h.hexdigest(),
}
os.makedirs(os.path.dirname(version_json), exist_ok=True)
with open(version_json, "w") as f:
    json.dump(fragment, f, indent=2)
    f.write("\n")
print("version_json: " + json.dumps(fragment))
PY
report "ipa_path: $(basename "$OUT")"
cat "$REPORT"
echo "==> $OUT"
