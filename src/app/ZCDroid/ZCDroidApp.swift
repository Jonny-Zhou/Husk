// SPDX-License-Identifier: GPL-2.0-or-later
// ZC Droid: Husk's translation-layer core as a minimal ZC guest. ZC owns the desktop,
// the APK library and the window; this app owns one Metal surface and the engines.
//
// Launch contract (ZC writes, the core reads):
//   Documents/ZCModules/ZCDroid/launch.json   (ZC 2.0.0.25+; the pre-.25 path
//   Documents/zcdroid-launch.json is still read as a fallback when the new
//   file is absent)
//     { "package": "com.example.app",
//       "apkFiles": ["ZCModules/ZCDroid/Apps/com.example.app/base.apk", ...],
//       "dataDir": "/…/Android/data/com.example.app",  (ZC 2.0.0.57+: absolute,
//         the app's data root beside Data/Application; older hosts wrote the
//         relative "ZCModules/ZCDroid/Apps/com.example.app/data")
//       "sharedStorageDir": "/…/Android/Shared Storage",  (optional, core
//         1.0.41+: the /sdcard shared root; absent, the core derives
//         Android/Shared Storage beside Android/data and falls back to
//         its container Documents/Shared Storage when unreachable)
//       "displayName": "Example",                       (optional, loading screen)
//       "iconPath": "ZCModules/ZCDroid/Apps/com.example.app/icon.png",  (optional)
//       "edgeBack": false,                              (optional; ignored since 1.0.8, gesture removed)
//       "contractVersion": 1,                           (optional since core 1.0.28; absent = legacy contract 0)
//       "hostVersion": "2.0.0.44",                      (optional since core 1.0.28; the writing host's version)
//       "minCoreVersion": "1.0.28" }                    (optional since core 1.0.28; oldest core this launch needs)
//   Compatibility (1.0.28): every field is decoded tolerantly — a field with an
//   unexpected JSON type is ignored and logged (`compat:` line), never fatal
//   to the whole launch. Unknown keys are ignored. A contractVersion newer
//   than this core supports, a minCoreVersion above this core, or a declared
//   hostVersion below the core's floor refuses the launch on the failure
//   screen (no engine start, no state written) instead of crashing or
//   silently misbehaving. See ZCDroidCompat.
//   apkFiles/dataDir are relative to Documents and are resolved exactly as
//   given — no staging prefix is added by the core. A named path the guest
//   sandbox cannot reach falls back to the staging copy the host prepared
//   in the core container (APK since 1.0.40; dataDir/sharedStorageDir
//   since 1.0.41), never to a guessed prefix on the named path itself.
//   zcdroid://run?package=com.example.app   (re-reads the JSON above)
// The JSON is read on appear and on openURL. Paths that are already absolute are
// used as they are. One process runs one app (the native runtime is a process
// singleton, as in Husk): a different app needs a fresh core process, which is
// what a new ZC window gives it.
import SwiftUI
import UIKit
import Darwin

/// `csops(2)`: reading CS_DEBUGGED asks "is a debugger attached right now" without
/// executing anything (Husk's JITBootstrap does the same).
@_silgen_name("csops")
private func zcdroid_csops(_ pid: Int32, _ ops: Int32,
                           _ useraddr: UnsafeMutableRawPointer?, _ usersize: Int) -> Int32

/// Claiming the JIT region from ZCJIT, Husk's way (JITBootstrap.prewarm): install the
/// brk trap guard first, then — only while a debugger is actually attached, because
/// husk_ios_jit_prewarm is one-shot — claim the region the translation layer will
/// carve its executable memory from, and let the debugger go once it is held.
enum ZCDroidJIT {
    /// 512 MiB, Husk's size: Minecraft's main library alone is a 354 MiB image.
    static let jitBytes = 512 * 1024 * 1024
    private static var claimed = false
    /// The claim runs on its own queue (1.0.29): the prewarm takes ~0.9 s
    /// of debugger round-trips, and running it synchronously in App.init
    /// held the first SwiftUI frame (and the loading screen) hostage for
    /// all of it. The queue polls CS_DEBUGGED every 50 ms -- a cheap
    /// syscall -- so a late attach is claimed within a frame or two of
    /// landing instead of up to half a second later.
    private static let claimQueue = DispatchQueue(label: "zcdroid.jit-claim")
    private static let claimLock = NSLock()
    private static var claimLoopRunning = false
    private static let claimQueueKey = DispatchSpecificKey<Bool>()
    /// Failure classification for the log and the failure screen (1.0.28):
    /// whether a debugger attach was ever seen, how many prewarm attempts
    /// ran, and why the last wait failed. On cellular, "no-attach" almost
    /// always means the loopback debug channel is down -- the log must say
    /// so in one line instead of leaving a bare timeout to guess from.
    private(set) static var sawDebugger = false
    private(set) static var prewarmAttempts = 0
    private(set) static var lastFailureReason = ""
    private(set) static var lastFailureHint = ""
    private static var waitStartedAt: Date?

    static var isDebuggerAttached: Bool {
        var flags: UInt32 = 0
        return zcdroid_csops(getpid(), 0, &flags, MemoryLayout<UInt32>.size) == 0
            && flags & 0x1000_0000 != 0   // CS_DEBUGGED
    }

    static func installTrapGuard() {
        HuskLog.log("jit", "installing brk trap guard")
        husk_ios_jit_install_trap_handler()
        HuskLog.log("jit", "trap guard installed -- an unserviced JIT brk returns 0; any other brk fails closed with a jit: log line")
    }

    /// Claim the region if it can be claimed now. Safe to call repeatedly: it does
    /// nothing once the region is held, and it never spends the one-shot prewarm
    /// while no debugger is attached (ZCJIT may attach a moment after spawn).
    ///
    /// "Claimed" means a dual mapping is actually held
    /// (husk_ios_jit_mapping_held). The 1.0.2/1.0.3 gate also accepted
    /// husk_ios_jit_is_available() and a bare MAP_JIT probe as claimed; both
    /// can be true with no region allocated (the available flag is set during
    /// allocation, before its self-test, and the probe munmaps its page), so
    /// the engine started, its native loads fell back to unblessed MAP_JIT
    /// pages, and the app's main thread ended seconds later — the exact
    /// failure the gate exists to prevent. On TXM devices the MAP_JIT probe
    /// is not even run (Husk's rule: its fault goes to the debugger as a
    /// stop, and MAP_JIT cannot execute there anyway).
    /// One claim attempt, serialized on claimQueue so the one-shot
    /// prewarm is never spent twice by racing callers (the background
    /// loop, foreground recovery). Callers off the queue hop onto it.
    static func claimIfNeeded() {
        if DispatchQueue.getSpecific(key: claimQueueKey) != true {
            claimQueue.sync { claimIfNeeded() }
            return
        }
        if husk_ios_jit_mapping_held() {
            if !claimed { claimed = true; HuskLog.bootStage("jit-claimed") }
            return
        }
        if isDebuggerAttached {
            if !sawDebugger {
                sawDebugger = true
                let waited = waitStartedAt.map { String(format: "%.1fs", Date().timeIntervalSince($0)) } ?? "at launch"
                HuskLog.log("jit", "CS_DEBUGGED first seen (attach landed, \(waited))")
            }
            prewarmAttempts += 1
            HuskLog.log("jit", "debugger attached; claiming \(jitBytes / (1024 * 1024)) MiB of JIT memory (prewarm attempt \(prewarmAttempts))")
            if husk_ios_jit_prewarm(jitBytes) {
                claimed = true
                HuskLog.log("jit", "JIT region secured (dual mapping held)")
                // RX pages stay valid after detach (Husk does this too): a suspended
                // debugger left attached would stall the process on its next stop event.
                husk_ios_jit_detach()
                HuskLog.log("jit", "debugger detached; the region persists")
                HuskLog.bootStage("jit-claimed")
            } else {
                // CS_DEBUGGED flips when debugserver attaches; ZCJIT's script
                // starts servicing traps a second or two later. A prewarm in
                // that gap fails its probe — that is a "not yet", not a "no",
                // and the native side no longer latches the failure. Keep
                // polling; waitForClaim owns the timeout.
                HuskLog.log("jit", "JIT prewarm attempt \(prewarmAttempts) failed (script may not be servicing traps yet); will retry")
                if !HuskLog.expectsTXM(model: HuskLog.deviceModel), husk_ios_jit_mapjit_works(),
                   husk_ios_jit_prewarm_self(jitBytes) {
                    claimed = true
                    HuskLog.log("jit", "JIT region made by the core itself via MAP_JIT (dual mapping held)")
                    HuskLog.bootStage("jit-claimed")
                }
            }
            return
        }
        // No debugger. Before TXM (pre-iOS 26) the process can make the region itself
        // where the device allows it; on TXM devices only ZCJIT's attach can grant it.
        if !HuskLog.expectsTXM(model: HuskLog.deviceModel) {
            if husk_ios_jit_prewarm_self(jitBytes) {
                claimed = true
                HuskLog.log("jit", "JIT region made by the core itself (no debugger)")
                HuskLog.bootStage("jit-claimed")
            }
        }
    }

    /// Start (or join) the background claim loop. Idempotent; safe to call
    /// from App.init and again on reload. The loop polls CS_DEBUGGED
    /// every 50 ms for up to 45 s -- long enough for a rapid-switch late
    /// attach -- and stops the moment the mapping is held.
    static func startClaiming() {
        claimQueue.setSpecific(key: claimQueueKey, value: true)
        claimLock.lock()
        if claimLoopRunning || claimed { claimLock.unlock(); return }
        claimLoopRunning = true
        claimLock.unlock()
        claimQueue.async {
            let deadline = Date().addingTimeInterval(45)
            while Date() < deadline {
                claimIfNeeded()
                if claimed { break }
                Thread.sleep(forTimeInterval: 0.05)
            }
            claimLock.lock(); claimLoopRunning = false; claimLock.unlock()
        }
    }

    /// Whether a usable JIT dual mapping is actually held. The engine must
    /// not start before this is true (Husk's gate): without executable
    /// memory the runtime's native loads fail and the app's main thread
    /// ends within seconds. Deliberately NOT husk_ios_jit_is_available():
    /// that flag is set during allocation, before the region's self-test,
    /// and survives a failed test unless cleared.
    static var isClaimed: Bool { husk_ios_jit_mapping_held() }

    /// Wait for the background claim loop to land the mapping. The loop
    /// owns the attempts; this only watches, at 50 ms granularity so the
    /// engine starts the moment the region exists. 40 s of patience: on a
    /// rapid APK switch the host's attach can land on the dying previous
    /// process first and only reach this one on its retry. Returns false
    /// on timeout; the caller must then refuse to start the engine.
    @MainActor
    static func waitForClaim() async -> Bool {
        waitStartedAt = Date()
        startClaiming()
        if isClaimed { return true }
        let deadline = Date().addingTimeInterval(40)
        var ticks = 0
        while Date() < deadline {
            try? await Task.sleep(nanoseconds: 50_000_000)
            ticks += 1
            if isClaimed {
                HuskLog.log("jit", "JIT mapping held after ~\(String(format: "%.1f", Date().timeIntervalSince(waitStartedAt ?? Date())))s of waiting")
                return true
            }
            if ticks % 80 == 0 {
                HuskLog.log("jit", "still waiting for JIT mapping (debuggerAttached=\(isDebuggerAttached), attempts=\(prewarmAttempts))")
            }
        }
        // One conclusive line: the reason class, the wait, and the counts
        // that distinguish "attach never came" from "attach came but no
        // mapping was granted".
        let txm = HuskLog.expectsTXM(model: HuskLog.deviceModel)
        lastFailureReason = sawDebugger ? "no-mapping" : "no-attach"
        lastFailureHint = sawDebugger
            ? "调试器已 attach，但未获得可执行内存映射。"
            : "等待期间未等到调试器 attach。蜂窝网络（4G/5G）下通常是回环调试通道未通：请确认 Clash 的回环配置（10.7.0.1）或 LocalDevVPN 已开启。"
        HuskLog.log("jit", "jit: FAILED reason=\(lastFailureReason) waited=40s attempts=\(prewarmAttempts) csDebuggedEver=\(sawDebugger) debuggerAttached=\(isDebuggerAttached) txm=\(txm)")
        if !sawDebugger {
            HuskLog.log("jit", "jit: no attach seen in 40s -- on cellular this usually means the loopback debug channel is down (Clash TUN loopback 10.7.0.1 / LocalDevVPN); the attach does not arrive over the cellular interface itself")
        }
        return isClaimed
    }
}

/// The launch JSON ZC writes into the core's Documents.
///
/// Decoded tolerantly (1.0.28): synthesized Decodable would throw on the
/// first field whose JSON type drifted (a host writing `edgeBack` as a
/// string, say) and take the whole launch down as "corrupt". Here each
/// field decodes on its own: a type mismatch records the field in
/// `mismatchedFields` and leaves it nil, so ZCDroidCompat can degrade that
/// one feature and log it. Unknown keys are ignored, as before. Only a
/// file that is not a JSON object at all still fails the decode.
struct ZCDroidLaunch: Decodable {
    var package: String?
    var apkFiles: [String]?
    var dataDir: String?
    /// Optional (core 1.0.41+): the /sdcard shared-storage root
    /// (Android/Shared Storage in the ZC 2.0.0.57+ layout), absolute
    /// or relative to Documents like the other paths. Absent, the
    /// core derives it beside Android/data; see resolveSharedStorage.
    var sharedStorageDir: String?
    /// Optional (ZC 2.0.0.27+): the APK's display name and its icon (PNG,
    /// relative to Documents like the other paths), for the loading screen.
    /// Absent on older hosts — the core falls back to ZC Droid branding.
    var displayName: String?
    var iconPath: String?
    /// Optional: ZC's edge-swipe Back toggle. The gesture was removed in
    /// 1.0.8 (crash-prone during video playback); the field is still parsed
    /// for host compatibility and ignored.
    var edgeBack: Bool?
    /// Optional: the locale Android should report, a BCP 47 tag ("zh-Hans-CN").
    /// Absent means the phone's own preferred language.
    var locale: String?
    /// Optional: "light" or "dark" — the appearance the app should see. Absent
    /// means the phone's system appearance (not the host window's, which ZC
    /// themes dark regardless).
    var appearance: String?
    /// Optional (core 1.0.28+): the launch-contract version the host wrote.
    /// Absent means a legacy host (contract 0), which this core still runs.
    var contractVersion: Int?
    /// Optional (core 1.0.28+): the writing host's version ("2.0.0.44").
    var hostVersion: String?
    /// Optional (core 1.0.28+): the oldest core version this launch needs.
    var minCoreVersion: String?
    /// Optional (core 1.0.29+): the host's font-size setting, applied as
    /// Configuration.fontScale. Absent means 1.0.
    var fontScale: Double?
    /// Optional (core 1.0.29+): "settings" opens the core's built-in
    /// settings page instead of an app. Absent means a normal app launch.
    var mode: String?
    /// Fields present in the file but with an unexpected JSON type; they
    /// were ignored. Filled by the decoder, never a JSON key itself.
    var mismatchedFields: [String] = []

    private enum CodingKeys: String, CodingKey {
        case package, apkFiles, dataDir, sharedStorageDir, displayName, iconPath, edgeBack
        case locale, appearance, contractVersion, hostVersion, minCoreVersion, fontScale, mode
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        var mismatches: [String] = []
        func field<T: Decodable>(_ type: T.Type, _ key: CodingKeys) -> T? {
            guard container.contains(key) else { return nil }
            do {
                return try container.decodeIfPresent(type, forKey: key)
            } catch {
                mismatches.append(key.stringValue)
                return nil
            }
        }
        package = field(String.self, .package)
        apkFiles = field([String].self, .apkFiles)
        dataDir = field(String.self, .dataDir)
        sharedStorageDir = field(String.self, .sharedStorageDir)
        displayName = field(String.self, .displayName)
        iconPath = field(String.self, .iconPath)
        edgeBack = field(Bool.self, .edgeBack)
        locale = field(String.self, .locale)
        appearance = field(String.self, .appearance)
        contractVersion = field(Int.self, .contractVersion)
        hostVersion = field(String.self, .hostVersion)
        minCoreVersion = field(String.self, .minCoreVersion)
        fontScale = field(Double.self, .fontScale)
        mode = field(String.self, .mode)
        mismatchedFields = mismatches
    }
}

/// Core/host compatibility gate (1.0.28). The core and ZC update on
/// independent cadences, so either side can be newer:
///
/// - Old host + new core: the host writes no contractVersion (contract 0)
///   and may omit displayName/iconPath/locale/appearance. The core runs,
///   degrading each absent feature to its fallback, and logs what it
///   degraded. Nothing about a legacy launch is an error.
/// - New host + old core: the host's version.json check (minHostVersion /
///   contractVersion there) is the first line; this gate is the last. A
///   launch demanding a contract or core version above this build is
///   refused on the failure screen — no engine start, no data written,
///   no fatal marker (the app is not a crasher; updating the core makes
///   the same launch valid, so the host must not stop relaunching it).
///
/// Every verdict logs one `compat:` line: `compat: ok ...` with the
/// degraded list, or `compat: REFUSE ...` with the reason.
enum ZCDroidCompat {
    /// The launch-contract version this core speaks. Bump only on a
    /// breaking contract change; additive optional fields keep the number.
    static let contractVersion = 1
    /// Oldest host this core supports. 2.0.0.25 introduced the
    /// ZCModules/ZCDroid launch layout this core stages around; the
    /// pre-.25 legacy file is still read as a fallback, but a host that
    /// declares a version below the floor is refused rather than run on
    /// an unsupported layout. Hosts that declare nothing (every host
    /// before the field existed) are treated as legacy and run degraded.
    static let minHostVersion = "2.0.0.25"

    static var coreVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    }
    static var coreBuild: Int {
        Int(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "") ?? 0
    }

    /// Numeric dotted-version compare: components compare as integers
    /// (1.0.10 > 1.0.9, never lexical), missing components count as 0,
    /// a non-numeric suffix on a component is ignored.
    static func compareVersions(_ lhs: String, _ rhs: String) -> ComparisonResult {
        func parts(_ v: String) -> [Int] {
            v.split(separator: ".").map { Int($0.prefix(while: { $0.isNumber })) ?? 0 }
        }
        let a = parts(lhs), b = parts(rhs)
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x != y { return x < y ? .orderedAscending : .orderedDescending }
        }
        return .orderedSame
    }

    /// Whether (version, build) is a genuine update over the other pair:
    /// version decides first, build breaks an exact version tie. Equal
    /// or lower is never an update, so a downgrade is never misreported
    /// as one. The host's update check mirrors this rule (see the
    /// version.json spec in scripts/zcdroid_version_template.json).
    static func isNewer(version: String, build: Int, thanVersion: String, thanBuild: Int) -> Bool {
        switch compareVersions(version, thanVersion) {
        case .orderedDescending: return true
        case .orderedAscending: return false
        case .orderedSame: return build > thanBuild
        }
    }

    /// Judge one decoded launch. Returns nil when the launch may proceed
    /// (the launch is sanitized in place: unusable optional values are
    /// dropped to their fallbacks), or the user-facing refusal when it
    /// must not. Logs exactly one `compat:` line either way.
    static func evaluate(_ launch: inout ZCDroidLaunch) -> String? {
        let contract = launch.contractVersion ?? 0
        var degraded: [String] = []
        if launch.contractVersion == nil { degraded.append("contractVersion absent (legacy host)") }
        if contract < 0 { degraded.append("contractVersion \(contract) ignored (treated as legacy)") }
        for name in launch.mismatchedFields { degraded.append("\(name) ignored (unexpected JSON type)") }
        if launch.displayName == nil { degraded.append("displayName absent (core branding)") }
        if launch.iconPath == nil { degraded.append("iconPath absent (no loading icon)") }
        if launch.dataDir == nil || launch.dataDir!.isEmpty { degraded.append("dataDir absent (core fallback path)") }
        if let appearance = launch.appearance, appearance != "light", appearance != "dark" {
            degraded.append("appearance '\(appearance)' ignored (system appearance)")
            launch.appearance = nil
        }
        if let locale = launch.locale {
            let trimmed = locale.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty || trimmed.contains(" ") {
                degraded.append("locale '\(locale)' ignored (phone language)")
                launch.locale = nil
            } else {
                launch.locale = trimmed
            }
        }
        if let files = launch.apkFiles {
            let usable = files.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            if usable.count != files.count { degraded.append("empty apkFiles entries dropped") }
            launch.apkFiles = usable
        }

        let hostForLog = launch.hostVersion ?? "-"
        let coreForLog = "\(coreVersion)(\(coreBuild))"
        func refuse(_ reason: String, _ userCopy: String) -> String {
            HuskLog.log("compat", "compat: REFUSE \(reason) contract=\(contract) host=\(hostForLog) core=\(coreForLog) action=failure-screen (no engine start, no state written)")
            return userCopy
        }
        if contract > contractVersion {
            return refuse("contractVersion \(contract) > core supports \(contractVersion)",
                          "ZC 与核心版本不兼容：ZC 的启动契约版本 \(contract) 高于核心支持的 \(contractVersion)。\n请更新 ZC Droid 核心后重新打开。")
        }
        if let minCore = launch.minCoreVersion,
           compareVersions(coreVersion, minCore) == .orderedAscending {
            return refuse("core \(coreVersion) < minCoreVersion \(minCore)",
                          "ZC 与核心版本不兼容：此应用需要核心 \(minCore) 或更高，当前核心是 \(coreVersion)。\n请更新 ZC Droid 核心后重新打开。")
        }
        if let host = launch.hostVersion,
           compareVersions(host, minHostVersion) == .orderedAscending {
            return refuse("host \(host) < minHostVersion \(minHostVersion)",
                          "ZC 与核心版本不兼容：核心 \(coreVersion) 需要 ZC \(minHostVersion) 或更高，当前 ZC 是 \(host)。\n请先更新 ZC 后重新打开。")
        }
        HuskLog.log("compat", "compat: ok contract=\(contract) host=\(launch.hostVersion ?? "-") core=\(coreVersion)(\(coreBuild)) degraded=[\(degraded.joined(separator: "; "))]")
        return nil
    }
}

/// One app ready to run: resolved paths, its engine, and which way up it draws.
struct ZCDroidRunSpec {
    var package: String
    var apkPaths: [String]
    var dataDir: String
    /// The /sdcard shared root resolved for this launch (1.0.41):
    /// Android/Shared Storage when reachable, else the container's
    /// Documents/Shared Storage. Handed to the native side at launch.
    var sharedStorage: String
    var engine: TLNativeEngine
    var portrait: Bool
    var edgeBack: Bool
    var locale: String?
    var appearance: String?
}

@MainActor
final class ZCDroidModel: ObservableObject {
    enum Phase {
        case waiting(String)
        case scanning(String)
        case running(ZCDroidRunSpec)
        case failed(String)
        case settings
    }

    @Published var phase: Phase = .waiting("等待 ZC 启动安卓应用…")
    /// The log tail shown with a failure, captured when the failure happened.
    @Published var failureLog = ""
    /// The APK being launched, for the loading screen (ZC passes these in
    /// launch.json; nil until a launch file with them is read).
    @Published var appDisplayName: String?
    @Published var appIcon: UIImage?
    private var scanning = false
    /// Bumped on every launch attempt and every switch-exit: a start task that
    /// finds its generation stale stands down (rapid APK switching).
    private var launchGeneration = 0
    /// A reload that arrived while a scan was in flight: run it when the scan lands
    /// instead of dropping it (the drop left the previous app starting).
    private var pendingReload: (reason: String, expectedPackage: String?)?
    /// The package whose start() is in flight (waiting for JIT). A duplicate
    /// reload for the same package (appear + openURL both fire on a cold
    /// open) must not supersede it: the second start re-ran prepare and
    /// claimed a second JIT region, and the first stood down (1.0.42).
    private var startingPackage: String?

    init() {
        NotificationCenter.default.addObserver(forName: TLUnityUIView.appClosedItself, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.fail("应用已自行退出。关闭窗口后可重新打开。") }
        }
    }

    nonisolated static var documents: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    /// The Android roots (core 1.0.39, ZC 2.0.0.57):
    /// Android/Apps holds the shells, Android/data the
    /// data, both under the document root. The guest's
    /// Documents is <root>/Data/Application/<container>/
    /// Documents, so four steps up is <root> — the same
    /// derivation for a private or a shared (app-group)
    /// container, whose trees share the Data/Application
    /// shape. ZC names each app's folders by absolute
    /// path in launch.json; these roots are how the core
    /// finds the same folders on its own (settings page,
    /// dataDir-less fallback).
    nonisolated static var androidRoot: URL {
        documents
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Android", isDirectory: true)
    }

    nonisolated static var androidAppsRoot: URL {
        androidRoot.appendingPathComponent("Apps", isDirectory: true)
    }

    nonisolated static var androidDataRoot: URL {
        androidRoot.appendingPathComponent("data", isDirectory: true)
    }

    /// One package's Android data folder (1.0.39).
    nonisolated static func androidDataDir(package: String) -> URL {
        androidDataRoot.appendingPathComponent(package, isDirectory: true)
    }

    /// The /sdcard shared root in the host layout (1.0.41):
    /// Android/Shared Storage, beside Android/Apps and
    /// Android/data. The pre-1.0.41 core always used its own
    /// container Documents/Shared Storage, so shared files never
    /// reached the host's permanent home and only the host's
    /// staging writeback could move them.
    nonisolated static var androidSharedStorageRoot: URL {
        androidRoot.appendingPathComponent("Shared Storage", isDirectory: true)
    }

    /// The container fallback for shared storage: where cores
    /// before 1.0.41 kept it, and where it stays when the host
    /// root is unreachable from the guest sandbox.
    nonisolated static var containerSharedStorage: URL {
        documents.appendingPathComponent("Shared Storage", isDirectory: true)
    }

    /// Whether a directory can actually serve as a data root:
    /// it exists (created if needed) and the sandbox lets the
    /// core write in it. Creation alone is not proof -- a named
    /// path outside the guest's reach can exist yet refuse
    /// writes, which the engine would only discover mid-run.
    nonisolated static func probeWritableDir(_ path: String) -> Bool {
        let fm = FileManager.default
        var isDir: ObjCBool = false
        if fm.fileExists(atPath: path, isDirectory: &isDir) {
            return isDir.boolValue && fm.isWritableFile(atPath: path)
        }
        do {
            try fm.createDirectory(atPath: path, withIntermediateDirectories: true)
        } catch {
            return false
        }
        return fm.isWritableFile(atPath: path)
    }

    /// The staging data root in the core container: the copy
    /// the host stages when a named Android/data path is out
    /// of the guest sandbox's reach, and writes back to the
    /// permanent home when the core stops. Its internal layout
    /// matches Android/data/<pkg> (files/, cache/, sdcard/
    /// directly under the root), so the writeback is a plain
    /// tree copy either way.
    nonisolated static func stagingDataDir(package: String) -> URL {
        let safe = package.isEmpty ? "app" : package
        return documents.appendingPathComponent("ZCModules/ZCDroid/Apps/\(safe)/data", isDirectory: true)
    }

    /// Resolve the data root for one launch (1.0.41). The
    /// host's named dataDir wins when it is actually writable;
    /// a named path the sandbox cannot reach falls back to the
    /// staging copy the host prepared -- the staging root
    /// itself, whose layout the writeback expects. Cores up to
    /// 1.0.40 fell back to data/<engine-folder> instead, which
    /// missed a host-staged copy sitting at the staging root
    /// and split one app's data across two layouts; the
    /// engine-folder copy is still honoured when it is the
    /// only data present (a 1.0.40 fallback run wrote there).
    nonisolated static func resolveDataDir(named: String?, package: String, engine: TLNativeEngine) -> String {
        if let named, !named.isEmpty {
            let resolved = resolve(named)
            if probeWritableDir(resolved) { return resolved }
            HuskLog.log("zcdroid", "dataDir named path unreachable or unwritable: \(resolved); falling back to staging")
        } else if FileManager.default.fileExists(atPath: androidDataDir(package: package).path),
                  probeWritableDir(androidDataDir(package: package).path) {
            // No dataDir in the launch file, but ZC 2.0.0.57 already
            // migrated this app's data to Android/data/<pkg>: run on
            // it, never on a fresh folder that would read as data loss.
            // Existence first: probing creates, and a legacy host that
            // never had the Android layout must not gain one from here.
            HuskLog.log("zcdroid", "dataDir absent; using migrated Android/data/\(package)")
            return androidDataDir(package: package).path
        }
        let staging = stagingDataDir(package: package)
        let engineDir = staging.appendingPathComponent(tlDataFolder(engine), isDirectory: true)
        let fm = FileManager.default
        let stagingHasData = ["files", "cache", "sdcard", "shared_prefs", "databases", "lib"]
            .contains { fm.fileExists(atPath: staging.appendingPathComponent($0).path) }
        if stagingHasData || !fm.fileExists(atPath: engineDir.path) {
            HuskLog.log("zcdroid", "dataDir fallback -> \(staging.path)")
            _ = probeWritableDir(staging.path)
            return staging.path
        }
        HuskLog.log("zcdroid", "dataDir fallback -> \(engineDir.path) (pre-1.0.41 engine-folder data)")
        _ = probeWritableDir(engineDir.path)
        return engineDir.path
    }

    /// Resolve the /sdcard shared root for one launch (1.0.41).
    /// Order: the host's named sharedStorageDir, the derived
    /// Android/Shared Storage, the container fallback. A root
    /// only counts when the sandbox can write in it; the
    /// native /sdcard mapping (Android/data and Android/obb
    /// stay in the app's own dataDir) is unchanged -- only the
    /// shared area's home moves to the host layout.
    nonisolated static func resolveSharedStorage(named: String?) -> String {
        if let named, !named.isEmpty {
            let resolved = resolve(named)
            if probeWritableDir(resolved) {
                HuskLog.log("zcdroid", "sharedStorage: \(resolved) (named in launch.json)")
                adoptLegacySharedStorage(into: resolved)
                return resolved
            }
            HuskLog.log("zcdroid", "sharedStorage named path unreachable or unwritable: \(resolved); deriving")
        }
        let derived = androidSharedStorageRoot.path
        // The derived root only counts on a host that has the
        // Android layout (its Apps or data root already exists):
        // probing creates, and a pre-.57 host must not gain an
        // Android folder it does not know from a core guess.
        let hostLayoutPresent = FileManager.default.fileExists(atPath: androidAppsRoot.path)
            || FileManager.default.fileExists(atPath: androidDataRoot.path)
        if hostLayoutPresent, probeWritableDir(derived) {
            HuskLog.log("zcdroid", "sharedStorage: \(derived) (Android/Shared Storage)")
            adoptLegacySharedStorage(into: derived)
            return derived
        }
        let fallback = containerSharedStorage.path
        HuskLog.log("zcdroid", "sharedStorage: \(fallback) (container fallback; host root unreachable)")
        _ = probeWritableDir(fallback)
        return fallback
    }

    /// Move shared files a pre-1.0.41 core left in the
    /// container's Documents/Shared Storage into the host
    /// root, so the relocation strands nothing even when the
    /// host's own batch migration has not run yet. Top-level
    /// entries only, and only ones the host root lacks: an
    /// entry present in both stays put for the host's
    /// writeback to reconcile, and nothing is overwritten or
    /// deleted. Same volume, so each move is a rename.
    nonisolated static func adoptLegacySharedStorage(into root: String) {
        let fm = FileManager.default
        let legacy = containerSharedStorage.path
        guard legacy != root, fm.fileExists(atPath: legacy) else { return }
        let entries = (try? fm.contentsOfDirectory(atPath: legacy)) ?? []
        var moved = 0
        for name in entries where !name.hasPrefix(".") {
            let dest = (root as NSString).appendingPathComponent(name)
            guard !fm.fileExists(atPath: dest) else { continue }
            do {
                try fm.moveItem(atPath: (legacy as NSString).appendingPathComponent(name), toPath: dest)
                moved += 1
            } catch {
                HuskLog.log("zcdroid", "sharedStorage adopt: \(name) not moved (\(error.localizedDescription))")
            }
        }
        if moved > 0 { HuskLog.log("zcdroid", "sharedStorage adopt: \(moved) legacy entr\(moved == 1 ? "y" : "ies") moved to \(root)") }
    }

    /// The APK inside one package's Android/Apps shell
    /// (1.0.41): shells are *.app folders whose name need not
    /// be the package, so the package reads from the shell's
    /// LCAppInfo.plist, as the settings page lists them. The
    /// 1.0.40 fallback only tried <package>/base.apk under the
    /// root and missed every shell whose folder name differs.
    nonisolated static func shellApk(package: String, name: String) -> String? {
        let fm = FileManager.default
        for root in [androidAppsRoot, documents.appendingPathComponent("Android/Apps", isDirectory: true)] {
            let shells = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
            for shell in shells where shell.pathExtension == "app" {
                let info = NSDictionary(contentsOf: shell.appendingPathComponent("LCAppInfo.plist"))
                guard info?["apkPackage"] as? String == package else { continue }
                for candidate in [shell.appendingPathComponent(name), shell.appendingPathComponent("base.apk")] {
                    if fm.fileExists(atPath: candidate.path) { return candidate.path }
                }
            }
        }
        return nil
    }

    /// Flush core-buffered guest data (1.0.41): the deliberate
    /// _exit paths flush inside HuskLog.markCleanExit, the one
    /// chokepoint they all pass; this entry is for the
    /// background transition, where the process lives on but
    /// the host may kill it next. Bounded at 2.5 s -- a wedged
    /// guest must not hold the transition open (the native
    /// flush waits 2 s internally; the semaphore covers a DVM
    /// entry blocked by stuck guest code).
    nonisolated static func flushGuestData(reason: String) {
        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global(qos: .userInitiated).async {
            husk_native_flush_for_exit()
            done.signal()
        }
        if done.wait(timeout: .now() + 2.5) == .timedOut {
            HuskLog.log("zcdroid", "flush (\(reason)) timed out at 2.5s; continuing")
        } else {
            HuskLog.log("zcdroid", "flush (\(reason)) done")
        }
    }

    /// Scan-cache helpers (1.0.29). The cache file lives with the core's
    /// other state; entries are pruned to the newest handful.
    /// The key carries a scan-logic version, NOT the core version: keying on
    /// the core version invalidated every entry on each core update, so the
    /// first open of every app after an update paid a full deep scan (the
    /// 1.0.34 "everything opens slower" report). Bump scanLogicVersion only
    /// when husk-tl-scan.c's analysis itself changes.
    nonisolated static let scanLogicVersion = "scan1"
    nonisolated static func scanCacheKey(_ apkPaths: [String]) -> String {
        var parts = [scanLogicVersion]
        for path in apkPaths {
            let attrs = try? FileManager.default.attributesOfItem(atPath: path)
            let size = (attrs?[.size] as? NSNumber)?.int64Value ?? -1
            let mtime = (attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? -1
            parts.append("\(path)|\(size)|\(Int(mtime))")
        }
        return parts.joined(separator: ";")
    }

    nonisolated private static var scanCacheURL: URL {
        documents.appendingPathComponent("ZCModules/ZCDroid/scan-cache.json")
    }

    /// One cache entry: the scan JSON plus its last-use time, so eviction
    /// drops the least recently used instead of an arbitrary entry (a
    /// 25-app test round used to evict its own working set at the old cap).
    private struct ScanCacheEntry: Codable { var j: String; var t: Double }
    nonisolated private static func scanCacheLoad() -> [String: ScanCacheEntry] {
        guard let data = try? Data(contentsOf: scanCacheURL),
              let dict = try? JSONDecoder().decode([String: ScanCacheEntry].self, from: data) else { return [:] }
        return dict
    }
    nonisolated private static func scanCacheSave(_ dict: [String: ScanCacheEntry]) {
        if let data = try? JSONEncoder().encode(dict) {
            try? FileManager.default.createDirectory(at: scanCacheURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: scanCacheURL, options: .atomic)
        }
    }

    nonisolated static func scanCacheRead(_ key: String) -> String? {
        var dict = scanCacheLoad()
        guard var entry = dict[key] else { return nil }
        entry.t = Date().timeIntervalSince1970
        dict[key] = entry
        scanCacheSave(dict)
        return entry.j
    }

    nonisolated static func scanCacheWrite(_ key: String, _ json: String) {
        var dict = scanCacheLoad()
        dict[key] = ScanCacheEntry(j: json, t: Date().timeIntervalSince1970)
        if dict.count > 128 {
            for k in dict.sorted(by: { $0.value.t < $1.value.t }).map({ $0.key }) where k != key {
                dict.removeValue(forKey: k)
                if dict.count <= 128 { break }
            }
        }
        scanCacheSave(dict)
    }

    /// Drop scan-cache entries for an uninstalled package (1.0.29).
    static func pruneScanCache(package: String) {
        var dict = scanCacheLoad()
        guard !dict.isEmpty else { return }
        dict = dict.filter { !$0.key.contains("/\(package)/") }
        scanCacheSave(dict)
    }

    /// The package a running app asked to switch to (1.0.29), from the
    /// launch-request.json the core writes beside launch.json. The host
    /// consumes the file when it spawns the next core process.
    static func pendingSwitchPackage() -> String? {
        let url = documents.appendingPathComponent("ZCModules/ZCDroid/launch-request.json")
        guard let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let pkg = obj["package"] as? String, !pkg.isEmpty else { return nil }
        return pkg
    }

    /// A launch-JSON path: absolute paths stand, relative ones hang off Documents.
    nonisolated static func resolve(_ path: String) -> String {
        path.hasPrefix("/") ? path : documents.appendingPathComponent(path).path
    }

    /// The host's Android navigation bar sends zcdroid://back for its Back
    /// key: one debounced KEYCODE_BACK to the running app, never a reload.
    private var lastHostBack: Date = .distantPast
    func dispatchHostBack() {
        guard case .running = phase else {
            HuskLog.log("zcdroid", "host back ignored: no app running")
            return
        }
        let now = Date()
        guard now.timeIntervalSince(lastHostBack) > 0.3 else { return }
        lastHostBack = now
        HuskLog.log("zcdroid", "host back -> KEYCODE_BACK")
        husk_native_back()
    }

    func handleOpenURL(_ url: URL) {
        HuskLog.log("zcdroid", "openURL: \(url.absoluteString)")
        guard url.scheme == "zcdroid" else { return }
        if url.host == "back" {
            DispatchQueue.main.async { [weak self] in self?.dispatchHostBack() }
            return
        }
        let package = URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?.first(where: { $0.name == "package" })?.value
        reload(reason: "openURL package=\(package ?? "-")", expectedPackage: package)
    }

    /// Read the launch JSON (new ZC .25 path first, legacy path as fallback),
    /// scan its APKs, and start the engine.
    func reload(reason: String, expectedPackage: String? = nil) {
        HuskLog.log("zcdroid", "reload (\(reason))")
        ZCDroidJIT.startClaiming()

        if case .running(let spec) = phase {
            // The native runtime is a process singleton: one process, one app.
            // A re-read for the same app is a no-op. A different app cannot
            // share this process, so exit cleanly — ZC's next open spawns a
            // fresh core process that reads the new launch.json. (The old
            // behavior parked the user on a dead-end error screen.)
            if case .ok(let launch) = readLaunch(), let first = launch.apkFiles?.first,
               Self.resolve(first) == spec.apkPaths.first {
                HuskLog.log("zcdroid", "already running \(spec.package); ignoring reload")
                return
            }
            HuskLog.log("zcdroid", "switch requested while \(spec.package) is running; exiting so a fresh core process starts the new app")
            launchGeneration += 1
            phase = .waiting("正在切换应用…")
            // _exit, not exit: a wedged guest must not get atexit handlers
            // or static destructors between it and termination (the log and
            // death marker are already fsync'd by markCleanExit).
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { HuskLog.markCleanExit("app-switch"); Darwin._exit(0) }
            return
        }
        if scanning {
            // A switch landed mid-scan: remember it and run it when the scan
            // finishes, rather than dropping it and starting the previous app.
            pendingReload = (reason, expectedPackage)
            HuskLog.log("zcdroid", "reload during scan; queued")
            return
        }
        if let starting = startingPackage, expectedPackage == nil || expectedPackage == starting {
            // The same app's start is already in flight (appear + openURL
            // double-fire on a cold open): a second start would supersede
            // the first and re-claim JIT. Let the in-flight one finish.
            HuskLog.log("zcdroid", "duplicate reload for \(starting) while starting; ignoring")
            return
        }

        var launch: ZCDroidLaunch
        switch readLaunch() {
        case .ok(let value):
            launch = value
        case .missing:
            phase = .waiting("未找到启动配置（Documents/ZCModules/ZCDroid/launch.json）。\n请从 ZC 桌面打开一个安卓应用。")
            return
        case .corrupt(let rel):
            HuskLog.log("compat", "compat: REFUSE launch file Documents/\(rel) is not a JSON object core=\(ZCDroidCompat.coreVersion)(\(ZCDroidCompat.coreBuild)) action=failure-screen (no engine start, no state written)")
            fail("启动配置损坏（Documents/\(rel) 无法解析）。\n请从 ZC 桌面重新打开这个应用，ZC 会重写配置。")
            return
        }
        // The URL's package is what ZC asked to run; launch.json is what ZC
        // staged. If they disagree (e.g. staging failed and the file still
        // describes the previous app), refuse rather than silently open the
        // wrong app.
        if let expectedPackage, !expectedPackage.isEmpty,
           let staged = launch.package, !staged.isEmpty, staged != expectedPackage {
            fail("启动配置与要打开的应用不一致：ZC 请求 \(expectedPackage)，配置里是 \(staged)。\n请关闭窗口后从 ZC 桌面重新打开。")
            return
        }
        // The built-in settings page (1.0.29): the host opens the core
        // with mode=settings from its ZCDroid settings. It opens ahead
        // of the compatibility gate -- settings is where the user goes
        // when something is wrong, so it must always be reachable.
        if launch.mode == "settings" {
            HuskLog.log("zcdroid", "opening built-in settings")
            phase = .settings
            return
        }
        // Compatibility gate (1.0.28): judge the contract before any scan
        // or engine work. A refusal lands on the failure screen with the
        // reason in the log's `compat:` line; it never marks the app
        // fatal, so updating the core (or ZC) makes the same launch work.
        if let refusal = ZCDroidCompat.evaluate(&launch) {
            fail(refusal)
            return
        }
        let package = launch.package ?? ""
        guard let apkFiles = launch.apkFiles, !apkFiles.isEmpty else {
            fail("启动配置里没有 APK 文件（apkFiles 为空）。")
            return
        }
        var apkPaths = apkFiles.map(Self.resolve)
        // Staging fallback (1.0.40): the host stages a reachable copy in
        // the core container; if a named path is missing (layout moved,
        // older host), fall back to the staged locations before failing.
        // A zero-byte staging file (an interrupted host copy) counts as
        // missing too (1.0.43).
        func apkUsable(_ path: String) -> Bool {
            let attrs = try? FileManager.default.attributesOfItem(atPath: path)
            return ((attrs?[.size] as? NSNumber)?.int64Value ?? 0) > 0
        }
        for i in apkPaths.indices where !apkUsable(apkPaths[i]) {
            let name = (apkPaths[i] as NSString).lastPathComponent
            let candidates = [
                Self.documents.appendingPathComponent("ZCModules/ZCDroid/Apps/\(package)/\(name)").path,
                Self.documents.appendingPathComponent("ZCModules/ZCDroid/Apps/\(package)/base.apk").path,
                Self.documents.appendingPathComponent("Android/Apps/\(package)/\(name)").path,
                Self.androidAppsRoot.appendingPathComponent("\(package)/\(name)").path,
                Self.androidAppsRoot.appendingPathComponent("\(package)/base.apk").path,
            ]
            if let hit = candidates.first(where: apkUsable) {
                HuskLog.log("zcdroid", "apk staging fallback: \(apkPaths[i]) -> \(hit)")
                apkPaths[i] = hit
            } else if let shellHit = Self.shellApk(package: package, name: name) {
                // The Android/Apps shell (1.0.41): the named path
                // pointed into a shell the sandbox cannot reach,
                // or the shell folder is not named by package.
                HuskLog.log("zcdroid", "apk staging fallback (shell): \(apkPaths[i]) -> \(shellHit)")
                apkPaths[i] = shellHit
            } else {
                HuskLog.log("zcdroid", "apk staging missing: \(apkPaths[i]) (checked \(candidates.count) candidates + shells)")
            }
            // Self-heal the staging copy (1.0.43): a fallback hit outside
            // the staging folder is copied in, so the next launch finds
            // the named path even if the host's staging step is skipped.
            let staging = Self.documents.appendingPathComponent("ZCModules/ZCDroid/Apps/\(package)/\(name)")
            if apkUsable(apkPaths[i]), apkPaths[i] != staging.path, !apkUsable(staging.path) {
                do {
                    try FileManager.default.createDirectory(at: staging.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try? FileManager.default.removeItem(at: staging)
                    try FileManager.default.copyItem(atPath: apkPaths[i], toPath: staging.path)
                    HuskLog.log("zcdroid", "apk staging self-heal: copied \(apkPaths[i]) -> \(staging.path)")
                    apkPaths[i] = staging.path
                } catch {
                    HuskLog.log("zcdroid", "apk staging self-heal failed: \(error.localizedDescription)")
                }
            }
        }
        for path in apkPaths where !apkUsable(path) {
            fail("APK staging 缺失：\n\(path)\n宿主没有把应用文件放进核心容器。请回 ZC 重新打开这个应用（宿主会重新 staging），仍失败请把 zcdroid.log 发给 Muse。")
            return
        }
        // Bar colors are per-app: drop the previous app's file so the host
        // never paints this launch with stale colors before the app's
        // first bar report rewrites it.
        try? FileManager.default.removeItem(at: Self.documents.appendingPathComponent("ZCModules/ZCDroid/bar-colors.json"))
        HuskLog.log("zcdroid", "launch: package=\(package) apks=\(apkPaths) dataDir=\(launch.dataDir ?? "-") sharedStorageDir=\(launch.sharedStorageDir ?? "-")")
        appDisplayName = launch.displayName
        appIcon = launch.iconPath.flatMap { UIImage(contentsOfFile: Self.resolve($0)) }
        if appIcon == nil {
            // The named icon sits with the APK the fallback just
            // resolved (staging icon.png, or the shell's home
            // screen icon): a loading screen with the app's own
            // icon beats core branding when the named path is
            // out of reach (1.0.41).
            let besideApk = (apkPaths[0] as NSString).deletingLastPathComponent
            for name in ["icon.png", "LCAppHomeScreenIconLight.png"] {
                if let image = UIImage(contentsOfFile: (besideApk as NSString).appendingPathComponent(name)) {
                    appIcon = image
                    break
                }
            }
        }

        scanning = true
        phase = .scanning("正在识别应用…")
        let dataDirRel = launch.dataDir
        // Scan cache (1.0.29): the scan result is a pure function of the
        // APK files, so relaunching the same app reuses it instead of
        // re-walking megabytes of ZIP central directories. Keyed by
        // path+size+mtime per file plus the core version; any change
        // misses and rescans.
        let cacheKey = Self.scanCacheKey(apkPaths)
        if let cached = Self.scanCacheRead(cacheKey) {
            HuskLog.log("zcdroid", "scan cache hit")
            HuskLog.bootStage("scan-done")
            scanning = false
            let report = try? JSONDecoder().decode(TLReport.self, from: Data(cached.utf8))
            start(report: report, package: package, apkPaths: apkPaths, dataDirRel: dataDirRel, sharedStorageRel: launch.sharedStorageDir, edgeBack: false, locale: launch.locale, appearance: launch.appearance, fontScale: launch.fontScale)
            return
        }
        Task.detached(priority: .userInitiated) {
            let json = TranslationLayer.scan(apkPaths)
            Self.scanCacheWrite(cacheKey, json)
            HuskLog.bootStage("scan-done")
            HuskLog.log("zcdroid", "scan report: \(json)")
            let report = try? JSONDecoder().decode(TLReport.self, from: Data(json.utf8))
            await MainActor.run {
                self.scanning = false
                if let pending = self.pendingReload {
                    self.pendingReload = nil
                    if pending.expectedPackage != package {
                        HuskLog.log("zcdroid", "scan superseded by a queued switch to \(pending.expectedPackage ?? "?")")
                        self.reload(reason: pending.reason, expectedPackage: pending.expectedPackage)
                        return
                    }
                }
                self.start(report: report, package: package, apkPaths: apkPaths, dataDirRel: dataDirRel, sharedStorageRel: launch.sharedStorageDir, edgeBack: false, locale: launch.locale, appearance: launch.appearance, fontScale: launch.fontScale)
            }
        }
    }

    /// Launch-file locations in priority order: ZC 2.0.0.25 stages under
    /// ZCModules/ZCDroid/; the pre-.25 root file stays as a fallback so a
    /// core updated ahead of ZC (or vice versa) still launches. The first
    /// file that exists is authoritative — a stale legacy file must never
    /// shadow a current one.
    static let launchCandidates = ["ZCModules/ZCDroid/launch.json", "zcdroid-launch.json"]

    /// Launch-file read outcome. A present-but-unparseable file is reported
    /// as corrupt, not missing: the two need different user copy (reopen to
    /// rewrite vs. open an app first). A corrupt current file never falls
    /// back to the legacy path — it is authoritative and ZC rewrites it.
    enum LaunchRead {
        case ok(ZCDroidLaunch)
        case missing
        case corrupt(String)
    }

    private func readLaunch() -> LaunchRead {
        for rel in Self.launchCandidates {
            let url = Self.documents.appendingPathComponent(rel)
            guard FileManager.default.fileExists(atPath: url.path) else { continue }
            guard let data = try? Data(contentsOf: url) else {
                HuskLog.log("zcdroid", "\(rel) exists but cannot be read")
                return .corrupt(rel)
            }
            do {
                let launch = try JSONDecoder().decode(ZCDroidLaunch.self, from: data)
                HuskLog.log("zcdroid", "launch file: Documents/\(rel)")
                return .ok(launch)
            } catch {
                HuskLog.log("zcdroid", "\(rel) does not parse: \(error.localizedDescription)")
                return .corrupt(rel)
            }
        }
        return .missing
    }

    private func start(report: TLReport?, package: String, apkPaths: [String], dataDirRel: String?, sharedStorageRel: String?, edgeBack: Bool, locale: String?, appearance: String?, fontScale: Double?) {
        guard let report else {
            fail("应用识别失败：扫描结果无法解析。详情见日志。")
            return
        }
        guard report.ok else {
            fail("应用识别失败：\(report.error ?? report.summary)")
            return
        }
        if let web = report.webKind {
            fail("这是 \(web.name) 网页应用，ZC Droid 核心暂不支持网页应用。")
            return
        }
        guard let engine = report.nativeEngine else {
            let abis = report.abis.isEmpty ? "无原生库" : report.abis.joined(separator: "、")
            fail("ZC Droid 暂不支持这个应用。\n\(report.summary)\n引擎：\(report.engine ?? "未知")，架构：\(abis)。")
            return
        }
        let firstApk = apkPaths[0]
        let portrait = tlDrawsPortrait(engine: engine, apk: firstApk)
        // Data and shared roots (1.0.41): the host's named paths
        // win when the sandbox can write in them; unreachable
        // named paths fall back to the staging copy the host
        // prepared (data) or the container folder (shared), so
        // the app runs on the same layout the host's stop-time
        // writeback reads. See resolveDataDir/resolveSharedStorage.
        let dataDir = Self.resolveDataDir(named: dataDirRel, package: package, engine: engine)
        let sharedStorage = Self.resolveSharedStorage(named: sharedStorageRel)
        // Runtime prepare (1.0.29): with the engine known to be Java, boot
        // the Dalvik runtime now, in parallel with the JIT claim below --
        // DEX indexing and core linking need no executable memory, and
        // the libart load waits for the mapping itself. By the time the
        // claim lands, the runtime is ready and the launch goes straight
        // to the app. (Never speculative before the engine is known:
        // finish_start installs the DVM hooks the native engines must
        // not see.)
        if engine == .java {
            husk_java_set_runtime((Bundle.main.resourcePath ?? "") + "/java-runtime", Float(UIScreen.main.scale))
            husk_java_prepare(dataDir)
        }
        // The font-size setting (1.0.29) reaches the app as
        // Configuration.fontScale; set before the engine starts so the
        // first Configuration the app reads already carries it. The
        // launch config wins; the built-in settings page's stored
        // value is the fallback.
        if let fontScale {
            husk_java_set_font_scale(Float(fontScale))
            HuskLog.log("zcdroid", "fontScale=\(fontScale) from launch config")
        } else if let stored = ZCDroidSettingsStore.fontScale {
            husk_java_set_font_scale(Float(stored))
            HuskLog.log("zcdroid", "fontScale=\(stored) from core settings")
        }
        // JIT gate (Husk's rule, restored): ZCJIT's attach lands a few seconds
        // after spawn, and starting the engine before the region is claimed
        // makes its native loads fail and the app end within seconds. Wait
        // for the claim; on timeout refuse to start instead of crashing.
        phase = .scanning("正在等待 JIT…")
        startingPackage = package
        // Launches are serialized by generation: a rapid switch (a second reload
        // while this one still waits for JIT) supersedes this start, whose task
        // then stands down instead of racing the newer launch into .running.
        launchGeneration += 1
        let generation = launchGeneration
        Task { @MainActor in
            let claimed = await ZCDroidJIT.waitForClaim()
            guard generation == self.launchGeneration else {
                HuskLog.log("zcdroid", "launch of \(package) superseded by a newer switch; standing down")
                return
            }
            self.startingPackage = nil
            HuskLog.log("zcdroid", "starting \(package) engine=\(tlEngineName(engine)) portrait=\(portrait) jitClaimed=\(claimed) jitMappingHeld=\(husk_ios_jit_mapping_held()) dataDir=\(dataDir) sharedStorage=\(sharedStorage)")
            guard claimed else {
                self.fail("JIT 未就绪：等待约 40 秒仍未获得可执行内存，核心没有启动应用。\n\(ZCDroidJIT.lastFailureHint)\n请确认 ZC 的 StikJIT 已启用，然后关闭窗口重新打开。")
                return
            }
            HuskLog.bootStage("engine-running")
            self.phase = .running(ZCDroidRunSpec(package: package, apkPaths: apkPaths,
                                                 dataDir: dataDir, sharedStorage: sharedStorage, engine: engine, portrait: portrait, edgeBack: edgeBack,
                                                 locale: locale, appearance: appearance))
        }
    }

    func fail(_ message: String) {
        startingPackage = nil
        HuskLog.log("zcdroid", "FAILED: \(message)")
        failureLog = Self.logTail()
        phase = .failed(message)
    }

    /// The last lines of the core log plus the runtime's own log, for the error screen.
    static func logTail() -> String {
        var parts = HuskLog.recentLines(80)
        if let c = husk_tl_attempt_log() {
            let text = String(cString: c)
            free(c)
            let lines = text.split(separator: "\n").suffix(40).map(String.init)
            if !lines.isEmpty { parts += ["---- runtime log ----"] + lines }
        }
        return parts.joined(separator: "\n")
    }
}

final class ZCDroidAppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        HuskOrientation.mask
    }
}

@main
struct ZCDroidApp: App {
    @UIApplicationDelegateAdaptor(ZCDroidAppDelegate.self) private var appDelegate
    @StateObject private var model = ZCDroidModel()

    init() {
        // Log first (it redirects stderr), then the trap guard, then start
        // the JIT claim on its background queue (1.0.29): the prewarm's
        // ~0.9 s of debugger round-trips no longer sits between process
        // start and the first SwiftUI frame. Nothing may execute a brk
        // before the guard is in.
        HuskLog.start()
        _ = tl_boot_elapsed_ms()   // stamp the shared boot clock at process start
        HuskLog.logFootprint("app-launch")
        ZCDroidJIT.installTrapGuard()
        ZCDroidJIT.startClaiming()
        HuskLog.bootStage("app-init")
    }

    var body: some Scene {
        WindowGroup {
            ZCDroidRootView(model: model)
                .onOpenURL { model.handleOpenURL($0) }
                .onAppear { model.reload(reason: "appear") }
        }
    }
}

struct ZCDroidRootView: View {
    @ObservedObject var model: ZCDroidModel

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            switch model.phase {
            case .waiting(let text):
                messageView(title: "ZC Droid", text: text, busy: false)
            case .scanning(let text):
                loadingView(text: text)
            case .running(let spec):
                ZCDroidRunView(spec: spec, model: model)
            case .failed(let text):
                failureView(text: text)
            case .settings:
                ZCDroidSettingsView(model: model)
            }
        }
        .statusBarHidden(true)
    }

    /// The loading screen while an APK is identified and JIT is claimed: the
    /// app's own icon and name (ZC passes both in launch.json), falling back
    /// to ZC Droid branding when the host did not provide them.
    private func loadingView(text: String) -> some View {
        VStack(spacing: 16) {
            if let icon = model.appIcon {
                Image(uiImage: icon)
                    .resizable()
                    .frame(width: 88, height: 88)
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            }
            Text(model.appDisplayName ?? "ZC Droid").font(.title2.bold()).foregroundStyle(.white)
            ProgressView().tint(.white)
            Text(text)
                .font(.subheadline).foregroundStyle(.white.opacity(0.75))
                .multilineTextAlignment(.center)
        }
        .padding(24)
    }

    private func messageView(title: String, text: String, busy: Bool) -> some View {
        VStack(spacing: 16) {
            Text(title).font(.title2.bold()).foregroundStyle(.white)
            if busy { ProgressView().tint(.white) }
            Text(text)
                .font(.subheadline).foregroundStyle(.white.opacity(0.75))
                .multilineTextAlignment(.center)
            Button("重新读取启动配置") { model.reload(reason: "retry") }
                .buttonStyle(.bordered)
                .tint(.white)
        }
        .padding(24)
    }

    private func failureView(text: String) -> some View {
        VStack(spacing: 12) {
            Text("启动失败").font(.title3.bold()).foregroundStyle(.white)
            Text(text)
                .font(.subheadline).foregroundStyle(.white.opacity(0.85))
                .multilineTextAlignment(.center)
            ScrollView {
                Text(model.failureLog.isEmpty ? "（暂无日志）" : model.failureLog)
                    .font(.system(size: 10, design: .monospaced))
                    .foregroundStyle(.white.opacity(0.7))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .frame(maxHeight: 320)
            Text("完整日志：Documents/ZCModules/ZCDroid/Logs/zcdroid.log")
                .font(.caption).foregroundStyle(.white.opacity(0.5))
            Button("重新读取启动配置") { model.reload(reason: "retry") }
                .buttonStyle(.bordered)
                .tint(.white)
        }
        .padding(20)
    }
}

/// The running app: one full-screen Metal surface in the ZC window (windowed, so no
/// notch insets), with a status pill while the engine loads and the error screen
/// if it fails or exits.
struct ZCDroidRunView: View {
    let spec: ZCDroidRunSpec
    @ObservedObject var model: ZCDroidModel
    @StateObject private var unity = TLUnityModel()

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            TLUnityScreen(apk: spec.apkPaths[0], extraApks: Array(spec.apkPaths.dropFirst()),
                          dataDir: spec.dataDir, sharedStorage: spec.sharedStorage, engine: spec.engine, portrait: spec.portrait,
                          scale: UIScreen.main.scale, windowed: true, edgeBack: spec.edgeBack,
                          locale: spec.locale, appearance: spec.appearance)
                .ignoresSafeArea()
            if unity.presentFailed {
                failureOverlay(title: "画面呈现卡住",
                               text: "应用的画面无法送到屏幕（呈现通道阻塞，恢复已失败）。核心将自动退出，重新打开窗口即可重试。详情见下方日志（egl: swap blocked）。")
            } else if !unity.firstFrame, unity.state != Int32(HUSK_UNITY_FAILED), unity.state != Int32(HUSK_UNITY_ENDED) {
                // Until the first content frame lands (1.0.29), the app's
                // own icon and name cover the surface: the window reads as
                // "starting" instead of a black screen, and lifts the
                // moment real content presents.
                Color.black.ignoresSafeArea()
                VStack(spacing: 16) {
                    if let icon = model.appIcon {
                        Image(uiImage: icon)
                            .resizable()
                            .frame(width: 88, height: 88)
                            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                    }
                    Text(model.appDisplayName ?? "ZC Droid").font(.title2.bold()).foregroundStyle(.white)
                    ProgressView().tint(.white)
                    Text("正在启动…")
                        .font(.subheadline).foregroundStyle(.white.opacity(0.75))
                }
                .padding(24)
                .allowsHitTesting(false)
                .transition(.opacity)
            } else if unity.state == Int32(HUSK_UNITY_FAILED) {
                failureOverlay(title: "应用启动失败",
                               text: "引擎未能启动。常见原因：JIT 未就绪（ZC 设置里安卓核心的 JIT 未开）、应用用了核心还不支持的功能。详情见下方日志。")
            } else if unity.state == Int32(HUSK_UNITY_ENDED), husk_java_clean_exit() != 0 {
                // The app finished its last activity (Back at the root): a
                // clean end, not a failure. Leave quietly so the host
                // closes the window back to the desktop.
                Color.black.ignoresSafeArea()
                    .onAppear {
                        HuskLog.log("zcdroid", "clean exit: the app finished")
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { HuskLog.markCleanExit("app-finished"); Darwin._exit(0) }
                    }
            } else if unity.state == Int32(HUSK_UNITY_ENDED) {
                if let target = ZCDroidModel.pendingSwitchPackage() {
                    // The app asked to launch another installed APK
                    // (1.0.29): exit cleanly so the host spawns a fresh
                    // core process for the target package.
                    VStack(spacing: 16) {
                        ProgressView().tint(.white)
                        Text("正在切换应用…").font(.subheadline).foregroundStyle(.white.opacity(0.85))
                    }
                    .padding(24)
                    .onAppear {
                        HuskLog.log("zcdroid", "app switch to \(target); exiting for a fresh core process")
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { HuskLog.markCleanExit("app-switch"); Darwin._exit(0) }
                    }
                } else {
                    failureOverlay(title: "应用已退出", text: "应用结束了运行。关闭窗口后可重新打开。")
                }
            } else if unity.presentStalled {
                VStack {
                    HStack(spacing: 8) {
                        ProgressView().tint(.white)
                        Text("画面卡住，正在恢复…")
                            .font(.system(size: 13, weight: .medium)).foregroundStyle(.white)
                    }
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.black.opacity(0.65), in: Capsule())
                    Spacer()
                }
                .padding(.top, 14)
                .allowsHitTesting(false)
            } else if unity.state != Int32(HUSK_UNITY_RUNNING) {
                VStack {
                    HStack(spacing: 8) {
                        ProgressView().tint(.white)
                        Text("正在启动 \(model.appDisplayName ?? (spec.package.isEmpty ? "应用" : spec.package))…")
                            .font(.system(size: 13, weight: .medium)).foregroundStyle(.white)
                    }
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.black.opacity(0.65), in: Capsule())
                    Spacer()
                }
                .padding(.top, 14)
                .allowsHitTesting(false)
            }
        }
        .onAppear {
            // The scene mask mirrors the app's orientation class (1.0.15):
            // portrait-only and landscape-only apps pin the scene to
            // their orientation; sensor apps and apps that declared
            // nothing leave the mask standard so the window rotates
            // with the phone and the surface resizes with a real
            // configuration change, as on Android. TLUnityView
            // re-applies this on window attach and on every runtime
            // setRequestedOrientation.
            let manifestClass = husk_apk_orientation(spec.apkPaths[0])
            if !spec.portrait || manifestClass == 0 {
                HuskOrientation.set(.landscape)
            } else if manifestClass == 2 || manifestClass == -1 {
                HuskOrientation.followHost()
            } else {
                HuskOrientation.set(.portrait)
            }
            HuskLog.log("zcdroid", "orientation: manifestClass=\(manifestClass) portrait=\(spec.portrait)")
            UIApplication.shared.isIdleTimerDisabled = true
            unity.start()
        }
        .animation(.easeOut(duration: 0.15), value: unity.firstFrame)
        .onDisappear {
            unity.stop()
            UIApplication.shared.isIdleTimerDisabled = false
            HuskOrientation.set(HuskOrientation.standard)
        }
    }

    private func failureOverlay(title: String, text: String) -> some View {
        VStack(spacing: 12) {
            Text(title).font(.title3.bold()).foregroundStyle(.white)
            Text(text)
                .font(.subheadline).foregroundStyle(.white.opacity(0.85))
                .multilineTextAlignment(.center)
            ScrollView {
                Text(logText)
                    .font(.system(size: 10, design: .monospaced))
                    .foregroundStyle(.white.opacity(0.7))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .frame(maxHeight: 320)
            Text("完整日志：Documents/ZCModules/ZCDroid/Logs/zcdroid.log")
                .font(.caption).foregroundStyle(.white.opacity(0.5))
        }
        .padding(20)
        .background(Color.black.opacity(0.88).ignoresSafeArea())
    }

    private var logText: String {
        let runtime = unity.logText.split(separator: "\n").suffix(40).joined(separator: "\n")
        let core = HuskLog.recentLines(40).joined(separator: "\n")
        return runtime.isEmpty ? core : core + "\n---- runtime log ----\n" + runtime
    }
}

// 1.0.40 staging fallback build
// 140
