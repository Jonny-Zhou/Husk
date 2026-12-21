// SPDX-License-Identifier: GPL-2.0-or-later
// ZC Droid: the scan report and engine determination from Husk's TranslationLayer.swift,
// without Husk's library store. ZC owns the library; the core only scans and runs.
import Foundation
import Darwin

/// Android apps without booting Android: the translation layer's shared pieces.
enum TranslationLayer {
    /// The container fallback for Android's shared storage (/sdcard, outside
    /// their own Android/data): Documents/Shared Storage, as in Husk. Since
    /// 1.0.41 a launch resolves the host layout's Android/Shared Storage
    /// first (ZCDroidModel.resolveSharedStorage) and lands here only when
    /// that root is out of the guest sandbox's reach.
    static var sharedStorage: URL {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Shared Storage", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    /// Scan APKs with husk_tl_scan (src/translation-layer/husk-tl-scan.c) and return its JSON.
    /// Husk's TranslationLayerStore.scan, unchanged: the base APK and its splits are scanned
    /// together, because a game's libraries and data may live in any of them.
    static func scan(_ paths: [String]) -> String {
        let owned = paths.map { strdup($0) }
        defer { owned.forEach { free($0) } }
        let pointers = owned.map { UnsafePointer<CChar>($0) }
        let raw = pointers.withUnsafeBufferPointer {
            husk_tl_scan($0.baseAddress, Int32($0.count))
        }
        defer { husk_tl_free(raw) }
        return raw.map { String(cString: $0) } ?? "{}"
    }

    /// Read one entry of an APK (Husk's TranslationLayerStore.entry).
    static func entry(_ apk: String, _ name: String, limit: Int) -> Data? {
        var length = 0
        guard let bytes = husk_tl_read_entry(apk, name, limit, &length) else { return nil }
        defer { husk_tl_free(bytes) }
        return Data(bytes: bytes, count: length)
    }
}

// MARK: - What the C side reports

/// One app, as src/translation-layer/husk-tl-scan.c sees it.
struct TLReport: Decodable {
    let ok: Bool
    let error: String?
    let verdict: String
    let summary: String
    let engine: String?
    let hasManifest: Bool
    let dexCount: Int
    let dexBytes: Int64
    let abis: [String]
    let systemLibraries: [String]
    let libraries: [TLLibrary]
}

extension TLReport {
    /// The engine the native runtime drives this app with, if it can: Unity (IL2CPP) games and cocos2d-x games.
    var nativeEngine: TLNativeEngine? {
        guard ok else { return nil }
        // Native code for other CPUs only (x86, MIPS): nothing here can run it. 32-bit ARM is translated.
        if !abis.isEmpty && !abis.contains("arm64-v8a") && !abis.contains("armeabi-v7a") && !abis.contains("armeabi") { return nil }
        // An app with Java code and no native code at all runs on Husk's own Java runtime
        if abis.isEmpty { return dexCount > 0 && webKind == nil ? .java : nil }
        // Unity 6 runs through its own Java activity (UnityPlayerForActivityOrService), on the Java runtime
        if engine == "Unity 6" { return .java }
        if engine?.hasPrefix("Unity") == true { return .unity }
        // the cocos2d-x driver is Geometry Dash's (FMOD, RobTop's activity); other cocos2d-x games run their Java activity on the Java runtime
        if engine == "Cocos" { return libraries.contains(where: { $0.name == "libfmod.so" }) ? .cocos : .java }
        if engine == "Minecraft" { return .minecraft }
        // SDL games run their own Java activity on the Java runtime: many prepare their data there first (Wesnoth unpacks it, OpenTTD
        // and Luanti copy theirs, launchers come before the game) and SDLActivity's Java drives the native side as on a phone.
        // python-for-android (Kivy) too: pyjnius needs real Java (proxies, string identity), which only the Java runtime has.
        // Except Direct3D ports drawing through DXVK (GTA V): they need Vulkan on a Metal layer of their own, which only the SDL driver gives.
        if engine == "SDL", libraries.contains(where: { $0.name.hasPrefix("libdxvk") }) { return .sdl }
        if engine == "SDL" || engine == "Python" { return .java }
        if engine == "Unreal Engine" { return .ue4 }
        if engine == "Rockstar" { return .gta }
        if engine == "Godot" { return .godot }
        if engine == "NativeActivity" { return .nativeactivity }
        // Flutter apps too: their plugins are Java (storage, paths, keystore, SQLite) and run there for real, where the Flutter
        // driver could only answer a few channels itself (Lichess waited forever, Sanmill failed on one).
        if engine == "Flutter" { return .java }
        if engine == "GameMaker" { return .gamemaker }
        // Everything else with Java code: libGDX games, ordinary apps, React Native and the like, and games whose engine is their
        // own library behind a Java activity (Hill Climb Racing, Supercell's games)
        if engine == "libGDX" || engine == "Java" || engine == "React Native" || engine == ".NET / Xamarin" { return .java }
        if engine == nil, dexCount > 0 { return .java }
        return nil
    }

    /// Games from those engines run through the native runtime, which handles what the scan flags per library
    /// (raw system calls, thread-register use, pages shared between segments). A report made before that
    /// runtime existed still says "needs work", so the app judges by the engine, not by the stored words.
    var runsOnNativeRuntime: Bool { nativeEngine != nil }

    /// "Unity" or "Cocos2d-x", for words on screen.
    var nativeEngineName: String { engine == "Python" ? "Python (Kivy)" : nativeEngine == .cocos ? "Cocos2d-x" : nativeEngine == .minecraft ? "Minecraft" : nativeEngine == .sdl ? "SDL" : nativeEngine == .ue4 ? "Unreal Engine" : nativeEngine == .gta ? "Rockstar" : nativeEngine == .godot ? "Godot" : nativeEngine == .nativeactivity ? "NativeActivity" : nativeEngine == .flutter ? "Flutter" : nativeEngine == .gamemaker ? "GameMaker" : nativeEngine == .java ? (engine == "libGDX" ? "libGDX" : engine == "SDL" ? "SDL" : engine == "Flutter" ? "Flutter" : "Android") : "Unity" }

    var displaySummary: String {
        guard runsOnNativeRuntime else { return summary }
        let flagged = libraries.filter { ($0.abi == "arm64-v8a" || $0.abi == "armeabi-v7a" || $0.abi == "armeabi") && $0.status != "ok" }.count
        let total = libraries.filter { $0.abi == "arm64-v8a" || $0.abi == "armeabi-v7a" || $0.abi == "armeabi" }.count
        var text = nativeEngine == .flutter
            ? "A Flutter app. Its engine and its compiled Dart run natively through Husk's translation layer, which loads its \(total) arm64 libraries itself."
            : nativeEngine == .java && engine != "libGDX"
            ? "An Android app. Husk runs its code on its own Java runtime" + (total > 0 ? " and loads its \(total) arm64 libraries itself." : ".")
            : "A \(nativeEngineName) game. It runs through Husk's native runtime, which loads its \(total) arm64 libraries itself."
        if nativeEngine == .cocos || nativeEngine == .minecraft || nativeEngine == .ue4 || nativeEngine == .gta { text += " It is a landscape game: Husk turns the screen for it." }
        else if nativeEngine == .sdl || nativeEngine == .nativeactivity || nativeEngine == .godot || nativeEngine == .gamemaker { text += " Husk turns the screen the way the game asks for." }
        if flagged > 0 {
            text += " \(flagged) of them use tricks the older loader could not handle; the native runtime handles those too, "
                  + "except for optional anti-tamper code, which it leaves out."
        }
        return text
    }
}

/// One arm64 library. Everything past `notes` is absent when the file could
/// not be read as an arm64 library at all.
struct TLLibrary: Decodable, Identifiable {
    let name: String
    let abi: String
    let apk: String
    let bytes: Int64
    let compressed: Bool
    let status: String
    let notes: [String]
    let maxAlign: Int?
    let pages: Int?
    let execPages: Int?
    let writePages: Int?
    let conflictPages: Int?
    let layout: String?
    let svc: Int?
    let tpidrReads: Int?
    let tpidrWrites: Int?
    let tls: Bool?
    let textrel: Bool?
    let relocations: Int?
    let tlsRelocations: Int?
    let unsupportedRelocations: Int?
    let packing: String?
    let imports: Int?
    let soname: String?
    let needed: [String]?

    var id: String { "\(apk)/\(abi)/\(name)" }
}

// MARK: - Web apps (detection only)

/// Capacitor/Cordova apps are detected so they can be refused clearly: the core carries no
/// web runtime (Husk runs those in a WKWebView shell of its own, which ZC Droid does not).
enum WebAppKind: String {
    case capacitor, cordova
    var name: String { self == .capacitor ? "Capacitor" : "Cordova" }
}

extension TLReport {
    var webKind: WebAppKind? {
        switch engine {
        case "Capacitor": return .capacitor
        case "Cordova": return .cordova
        default: return nil
        }
    }
}

// MARK: - Orientation

/// Which way up an app draws, Husk's TLApp.drawsPortrait with the per-app settings left at
/// "auto" (ZC Droid has no settings screen): cocos/Minecraft/Unreal/GTA are landscape;
/// Java and Flutter apps are portrait unless their manifest asks for landscape; the other
/// native engines follow their manifest (husk_sdl_apk_is_portrait / options.ini).
func tlDrawsPortrait(engine: TLNativeEngine, apk: String) -> Bool {
    if engine == .flutter || engine == .java { return husk_apk_orientation(apk) != 0 }
    if engine == .gamemaker {
        let o = husk_gamemaker_orientation(apk)
        return o == 1 || (o < 0 && husk_sdl_apk_is_portrait(apk) != 0)
    }
    guard engine == .sdl || engine == .nativeactivity || engine == .unity || engine == .godot else { return false }
    return husk_sdl_apk_is_portrait(apk) != 0
}

/// The data folder an engine keeps its files in, under the app's data directory
/// (Husk's TLApp.dataFolder).
func tlDataFolder(_ engine: TLNativeEngine) -> String {
    switch engine {
    case .unity: return "unity-data"
    case .minecraft: return "minecraft-data"
    case .sdl: return "sdl-data"
    case .ue4: return "ue4-data"
    case .gta: return "gta-data"
    case .godot: return "godot-data"
    case .nativeactivity: return "na-data"
    case .flutter: return "flutter-data"
    case .gamemaker: return "gm-data"
    case .java: return "java-data"
    case .cocos: return "cocos-data"
    }
}

/// An engine's name for logs and the error screen.
func tlEngineName(_ engine: TLNativeEngine) -> String {
    switch engine {
    case .unity: return "Unity"
    case .cocos: return "Cocos2d-x"
    case .minecraft: return "Minecraft (GameActivity)"
    case .sdl: return "SDL"
    case .gta: return "Rockstar (GTA)"
    case .ue4: return "Unreal Engine 4"
    case .godot: return "Godot"
    case .nativeactivity: return "NativeActivity"
    case .gamemaker: return "GameMaker"
    case .java: return "Java （安卓应用）"
    case .flutter: return "Flutter"
    }
}
