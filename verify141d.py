import pathlib, sys
ok = []
def chk(name, cond): ok.append((name, bool(cond)))
def rd(p): return pathlib.Path(p).read_text(errors="replace")

app = rd("src/app/ZCDroid/ZCDroidApp.swift")
chk("launch field sharedStorageDir", "var sharedStorageDir: String?" in app and "sharedStorageDir = field(String.self, .sharedStorageDir)" in app)
chk("contract comment sharedStorageDir", '"sharedStorageDir"' in app)
chk("androidSharedStorageRoot", "androidSharedStorageRoot" in app and '"Shared Storage"' in app)
chk("probeWritableDir writable check", "isWritableFile(atPath: path)" in app)
chk("resolveDataDir staging root preferred", "stagingHasData" in app and "dataDir fallback -> \\(staging.path)" in app)
chk("resolveDataDir engine-folder legacy kept", "pre-1.0.41 engine-folder data" in app)
chk("resolveSharedStorage host-layout gate", "hostLayoutPresent" in app)
chk("adoptLegacySharedStorage move-if-absent", "adoptLegacySharedStorage" in app and "moveItem(atPath:" in app)
chk("shellApk LCAppInfo scan", "shellApk(package:" in app and "apkPackage" in app)
chk("apk fallback uses shell", "apk staging fallback (shell)" in app)
chk("icon fallback beside apk", "LCAppHomeScreenIconLight.png" in app)
chk("start resolves both roots", "resolveDataDir(named: dataDirRel" in app and "resolveSharedStorage(named: sharedStorageRel)" in app)
chk("RunSpec carries sharedStorage", "sharedStorage: sharedStorage" in app)
chk("resolve nonisolated", "nonisolated static func resolve(_ path: String)" in app)

view = rd("src/app/ZCDroid/TLUnityView.swift")
chk("view sets resolved shared root", "husk_native_set_shared_storage(sharedStorage)" in view)
chk("no hardcoded container shared root at launch", "husk_native_set_shared_storage(TranslationLayer.sharedStorage.path)" not in view)
chk("background flush", 'flushGuestData(reason: "background")' in view)

log = rd("src/app/ZCDroid/HuskLog.swift")
chk("exit flush in markCleanExit", "flushGuestDataForExit(why)" in log and "husk_native_flush_for_exit()" in log)
chk("exit flush bounded", ".now() + 2.5" in log)

hdr = rd("src/translation-layer-next/husk-tl-unity-app.h")
chk("flush decl", "void husk_native_flush_for_exit(void);" in hdr)
c = rd("src/translation-layer-next/husk-tl-unity-app.c")
chk("flush impl prefs+sync", '"flushAll", "()V"' in c and "sync();" in c)
chk("unload sync", "put completed guest writes on disk" in c)

jr = rd("src/java-framework/src/husk/AppRunner.java")
chk("resetSession flushes prefs", "HuskSharedPreferences.flushAll();" in jr)

io = rd("src/translation-layer-next/husk-tl-bionic-io.c")
chk("sdcard mapping unchanged (shared var)", "g_shared_storage" in io and '"/Android/data"' in io)

bad = [n for n, v in ok if not v]
print(f"{len(ok)-len(bad)}/{len(ok)} passed")
for b in bad: print("FAIL", b)
sys.exit(1 if bad else 0)
