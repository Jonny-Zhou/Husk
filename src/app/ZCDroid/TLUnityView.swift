// SPDX-License-Identifier: GPL-2.0-or-later
// ZC Droid: adapted from Husk's TLUnityView.swift (TLUnityUIView/TLUnityScreen/TLUnityModel only;
// the Husk shell screens below TLUnityModel are not part of the core). Theme colours are plain
// SwiftUI colours here; shell services (HuskLog/JITLess/GeodeSupport/CJKFonts/HuskTop/
// HuskFilePicker/TranslationLayer.sharedStorage) are the minimal ZC Droid stubs in Stubs.swift.
import SwiftUI
import UIKit
import QuartzCore
import AVFoundation
import CoreLocation
import UniformTypeIdentifiers
import Darwin

/// 1.0.12: the phone's location for Android's LocationManager. Fixes are
/// pushed to the core only while iOS location is already authorized for
/// the host app; authorization is never requested from here (the Android
/// permission is fake-granted, and an app that gets no fix behaves as on
/// a phone with location off). The host (ZC) owns the usage description
/// and the prompt; until it grants, Android simply sees no fix.
final class HuskLocationFeed: NSObject, CLLocationManagerDelegate {
    static let shared = HuskLocationFeed()
    private let manager = CLLocationManager()
    private var started = false
    func start() {
        guard !started else { return }
        started = true
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = 25
        push(manager.location)
        if manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways {
            manager.startUpdatingLocation()
        }
    }
    private func push(_ location: CLLocation?) {
        guard let location, location.horizontalAccuracy >= 0 else { return }
        husk_java_set_location(location.coordinate.latitude, location.coordinate.longitude,
                               location.horizontalAccuracy, Int64(location.timestamp.timeIntervalSince1970 * 1000))
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) { push(locations.last) }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways {
            manager.startUpdatingLocation()
            push(manager.location)
        }
    }
}

/// The engines the native runtime drives. Both draw into a CAMetalLayer through ANGLE. Starting a different APK
/// stops the current session first.
enum TLNativeEngine {
    case unity     // Subway Surfers and other Unity games: portrait, driven by UnityPlayer's own thread
    case cocos     // Geometry Dash and other cocos2d-x games: landscape, driven by a GL thread of our own
    case minecraft // Minecraft and other GameActivity games: landscape, multi-touch, the game runs its own threads
    case sdl       // Beach Buggy Racing 2 and other SDL3 games: landscape, multi-touch, the game runs its own threads
    case gta       // GTA San Andreas (Rockstar): landscape, touch and controllers, plain OpenGL ES
    case ue4       // Minecraft Dungeons and other Unreal Engine 4 games: landscape, touch and controllers, Vulkan on MoltenVK
    case godot     // A Godot 3 or 4 game: the manifest says which way up, OpenGL ES through ANGLE, multi-touch
    case nativeactivity // A game that is a NativeActivity library of its own (Open Golf): the manifest says which way up, OpenGL ES through ANGLE
    case gamemaker // A GameMaker game: YoYo's runner draws with OpenGL ES through ANGLE; options.ini says which way up
    case java      // A Java app (libGDX games): Husk's own Dalvik runtime runs its code, GLSurfaceView draws through ANGLE
    case flutter   // A Flutter app: the engine and the app's Dart run natively, Impeller draws through ANGLE; portrait unless the manifest says
}

/// A Unity game's screen: one CAMetalLayer that the game's own GL (ANGLE over Metal) presents into.
///
/// Nothing is copied or composed here. The runtime hands the layer to EGL as the game's window; the
/// game draws and presents on its own thread. This view's jobs are the layer's size, the pause that
/// goes with leaving the screen, and turning touches into the pixel coordinates Android reports.
final class TLUnityUIView: UIView, UIKeyInput, UIGestureRecognizerDelegate {
    /// The Metal surface the engines draw into. A sublayer, not the view's
    /// backing layer (1.0.17): the presentation keeps this layer's bounds
    /// surface-shaped (bounds x contentsScale == drawableSize == the EGL
    /// surface size ANGLE builds its framebuffer from) and stretches or
    /// turns it onto the presentation rect with a transform. On the
    /// backing layer that bounds change would rewrite the view's own
    /// bounds and frame mid-layout and fight UIKit's frame management;
    /// as a sublayer the geometry is the presentation's alone. With
    /// window-shaped bounds under a transposed drawable (the old
    /// stretchedFill), ANGLE rendered the landscape viewport into a
    /// portrait framebuffer, GL-anchored at the bottom: picture sunk
    /// to the bottom half, black above (MarcoTV, 2026-12-20).
    private let metalLayer = CAMetalLayer()

    /// A touch on a Java app's web page goes to the WKWebView under this view.
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        if engine == .java, husk_java_web_hit(Float(point.x), Float(point.y)) != 0 { return nil }
        return super.hitTest(point, with: event)
    }

    /// The cocos2d-x or SDL game on screen, which the game's keyboard requests (they arrive on its own thread) are routed to.
    nonisolated(unsafe) static weak var cocosView: TLUnityUIView?

    private let apk: String
    /// The app's other APKs -- splits, an asset pack -- which an SDL game's libraries and data may be in.
    private let extraApks: [String]
    private let dataDir: String
    /// The /sdcard shared root resolved for this launch (1.0.41):
    /// Android/Shared Storage when reachable, else the container
    /// fallback. Set on the native side before the engine starts.
    private let sharedStorage: String
    let engine: TLNativeEngine
    /// A portrait game is told its size when the screen is taller than wide, as a landscape one is when it is wider.
    private let portrait: Bool
    private(set) var launched = false
    private var switching = false
    /// The size, in points, the game was told it has as it started. Every engine but Flutter keeps it for good, so a window
    /// that is resized later scales the picture instead (TLWindowHost).
    private(set) var launchedSize: CGSize?
    /// In a floating window rather than full screen: no notch or home indicator to keep clear of.
    var windowed = false
    /// The edge-swipe Back (both edges): removed in 1.0.8, always off.
    var edgeBackEnabled = false
    /// ZC's launch.json `locale` / `appearance` (absent: the phone's own language
    /// and system appearance). Read at launch; appearance also follows trait flips.
    var localeTag: String?
    var appearanceOverride: String?
    /// The app's orientation class (1.0.15, one rule): an app keeps the
    /// orientation it supports. Portrait-only apps are never forced
    /// landscape, landscape-only apps are never forced portrait;
    /// sensor-class apps rotate with the device. Apps that declared
    /// nothing (unspecified and friends) follow the window's shape, as
    /// on Android: the system decides, the surface resizes to the
    /// window and the app re-lays out (MarcoTV's home is full-width
    /// landscape in a landscape window, portrait in a portrait one).
    /// The host owns the scene's orientation; when the window's shape
    /// disagrees with a declared class, the surface is presented
    /// presented without squeezing: portrait surfaces letterboxed
    /// upright, landscape surfaces rotated to fill (1.0.20), never
    /// resized into the wrong shape.
    private enum OrientationClass: Equatable {
        case portraitOnly
        case landscapeOnly
        case sensor
        case followWindow
        case fixed(landscape: Bool)
    }
    private var orientationClass: OrientationClass
    /// Which side a landscape surface faces (1.0.29): landscape and
    /// userLandscape pin ROTATION_90, reverseLandscape pins ROTATION_270,
    /// sensorLandscape follows the device. From the manifest at launch;
    /// setRequestedOrientation updates it.
    private enum LandscapeSide { case rotation90, rotation270, sensor }
    private var landscapeSide: LandscapeSide = .sensor
    /// A fixed class starts provisional (from the launch hint) and is
    /// captured from the interface orientation at first layout.
    private var fixedCaptured = false
    /// How the surface is presented in the window right now.
    private enum PresentationMode: Equatable {
        case upright            // surface fills the window, no turn
        case rotatedTopRight    // landscape surface turned so its top is on the window's right edge
        case rotatedTopLeft     // landscape surface turned so its top is on the window's left edge
        case letterboxed        // portrait surface upright, centred in a landscape window (fills the height)
        case stretchedFill      // retired in 1.0.20 (squeezed content); presentation() never returns it
    }
    private var presentationMode: PresentationMode = .upright
    private var presentationApplied = false
    private var pendingKey: String?
    private var pendingSince: Date?
    private var pendingWork: DispatchWorkItem?
    /// The window-space rect the surface occupies (the full bounds except
    /// when letterboxed), and the surface size in pixels.
    private var presentationRect: CGRect = .zero
    private var presentationSurface: (w: Int, h: Int) = (0, 0)
    /// The last surface size told to the engine, in pixels (for resize calls).
    private var toldSurface: (w: Int, h: Int)?
    /// Where the corner statistics go when this view does not draw them itself (a landscape game has its own bar).
    var onStats: ((String) -> Void)?
    /// Active touches by UITouch identity, each given a small stable id like Android's pointer ids.
    private var pointers: [ObjectIdentifier: Int32] = [:]

    /// "58 fps · 11.2 ms" in the corner, as the other screen has: frames the game finished per second, and the
    /// mean time one frame takes it. Refreshed once a second from the runtime's own counters.
    private let stats = UILabel()
    private var statsTimer: Timer?

    /// Foreground-recovery bookkeeping (1.0.9): an APK left in the background
    /// for a while sometimes came back frozen. On return the core re-claims
    /// JIT, resumes the engine, forces a surface re-tell, and then watches
    /// the frame counter: a healthy app draws again within seconds (resume
    /// schedules a traversal), so no advance at all means the surface or the
    /// pause state is stale and a pause/resume cycle is attempted.
    private var backgroundedAt: Date?
    private var framesAtForeground: UInt = 0
    private var lastFramesSample: UInt = 0
    private var foregroundChecks: [DispatchWorkItem] = []
    private var recoveryAttempts = 0

    /// Present-stall recovery (1.0.28): the EGL swap watchdog reports a swap
    /// blocked in ANGLE (drawable pool starved) and walks steps 1-3 here.
    /// One core process runs one app, so one recovery target is enough.
    nonisolated(unsafe) static weak var recoveryView: TLUnityUIView?
    /// Layer geometry last actually applied, so layout does not rewrite the
    /// layer (and churn its drawable pool) when nothing changed.
    private var appliedSurfacePt: CGSize = .zero
    private var appliedMode: PresentationMode?
    private var appliedRect: CGRect = .zero
    private var forceGeometry = false

    /// Tell the EGL layer whether presents can complete right now. While the
    /// layer is not presentable the swap wrapper skips ANGLE swaps instead
    /// of presenting into a pool CoreAnimation is not draining.
    func publishLayerState() {
        let attached = window != nil
        let visible = attached && UIApplication.shared.applicationState == .active && !isHidden && alpha > 0.01 && bounds.width > 0 && bounds.height > 0
        tl_egl_set_layer_state(attached ? 1 : 0, visible ? 1 : 0, Int32(presentationSurface.w), Int32(presentationSurface.h))
    }

    /// The swap watchdog's recovery ladder (steps from husk-tl-egl.c).
    /// Step 1: dump the layer/window/scene state, flush the CA transaction,
    /// re-apply geometry. Step 2: reset the drawable pool by re-attaching
    /// the layer. Step 3 is the model's (failure overlay + clean exit).
    /// Step 0: a blocked swap completed; recovery worked.
    func presentRecovery(step: Int32, swapNo: UInt, blocked: Double) {
        switch step {
        case 1:
            let scene = window?.windowScene.map { "\($0.activationState.rawValue)" } ?? "none"
            HuskLog.log("surface", "present recovery step1: swap #\(swapNo) blocked \(String(format: "%.1f", blocked))s; layer dump window=\(window != nil) sceneState=\(scene) appState=\(UIApplication.shared.applicationState.rawValue) hidden=\(isHidden) alpha=\(alpha) bounds=\(Int(bounds.width))x\(Int(bounds.height)) drawableSize=\(Int(metalLayer.drawableSize.width))x\(Int(metalLayer.drawableSize.height)) maxDrawables=\(metalLayer.maximumDrawableCount) presentsWithTransaction=\(metalLayer.presentsWithTransaction) inTree=\(metalLayer.superlayer != nil)")
            CATransaction.flush()
            forceGeometry = true
            setNeedsLayout()
            layoutIfNeeded()
            publishLayerState()
        case 2:
            HuskLog.log("surface", "present recovery step2: swap #\(swapNo) blocked \(String(format: "%.1f", blocked))s; resetting the drawable pool (layer re-attach)")
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            metalLayer.removeFromSuperlayer()
            layer.insertSublayer(metalLayer, at: 0)
            CATransaction.commit()
            forceGeometry = true
            setNeedsLayout()
            layoutIfNeeded()
            CATransaction.flush()
            publishLayerState()
        case 3:
            HuskLog.log("surface", "present recovery step3: swap #\(swapNo) blocked \(String(format: "%.1f", blocked))s; pool reset did not free a drawable")
        default:
            HuskLog.log("surface", "present recovered: swap #\(swapNo) completed after \(String(format: "%.1f", blocked))s blocked")
            publishLayerState()
        }
    }

    /// Called when three fingers tap at once: the way back to the interface while it is hidden.
    var onThreeFingerTap: (() -> Void)?
    /// The app hid/showed its system bars: the host (ZC) hides/shows its own chrome to match.
    var onBarsHidden: ((Bool) -> Void)?

    init(apk: String, extraApks: [String] = [], dataDir: String, sharedStorage: String = TranslationLayer.sharedStorage.path, engine: TLNativeEngine, portrait: Bool = false, scale: CGFloat = 2) {
        self.apk = apk
        self.portrait = portrait
        switch engine {
        case .cocos, .minecraft, .ue4, .gta:
            // Game engines declare their orientation in engine data, not
            // the manifest; the launch hint carries it.
            self.orientationClass = portrait ? .portraitOnly : .landscapeOnly
            self.fixedCaptured = true
        case .gamemaker:
            let gm = husk_gamemaker_orientation(apk)
            self.orientationClass = gm == 1 ? .portraitOnly : gm == 0 ? .landscapeOnly : Self.manifestClass(apk, portrait: portrait)
        default:
            self.orientationClass = Self.manifestClass(apk, portrait: portrait)
        }
        switch husk_apk_orientation_side(apk) {
        case 90: self.landscapeSide = .rotation90
        case 270: self.landscapeSide = .rotation270
        default: self.landscapeSide = .sensor
        }
        self.dataDir = dataDir
        self.sharedStorage = sharedStorage
        self.engine = engine
        self.extraApks = extraApks
        super.init(frame: .zero)
        backgroundColor = .black
        isMultipleTouchEnabled = true
        // Two pixels per point unless the game's settings say otherwise: sharp enough, and a third of the pixels a 3x phone would
        // ask the game for -- a 3D game is limited by fill rate, and ANGLE's translation costs on top.
        contentScaleFactor = scale
        metalLayer.pixelFormat = .bgra8Unorm
        metalLayer.framebufferOnly = true
        metalLayer.contentsScale = scale
        metalLayer.isOpaque = true
        // Present path (1.0.28): presentation must not wait for a CA
        // transaction commit, and the drawable pool size is stated rather
        // than assumed -- the swap watchdog's blocked-swap log names this
        // pool when it starves (frames stuck at the pool depth).
        metalLayer.presentsWithTransaction = false
        metalLayer.maximumDrawableCount = 3
        layer.addSublayer(metalLayer)
        TLUnityUIView.recoveryView = self
        tl_egl_set_present_recovery(eglPresentRecoveryCallback)
        let threeFingers = UITapGestureRecognizer(target: self, action: #selector(threeFingerTapped))
        threeFingers.numberOfTouchesRequired = 3
        threeFingers.cancelsTouchesInView = false
        threeFingers.delaysTouchesBegan = false
        threeFingers.delaysTouchesEnded = false
        addGestureRecognizer(threeFingers)

        stats.font = .monospacedSystemFont(ofSize: 10, weight: .medium)
        stats.textColor = .white
        stats.backgroundColor = UIColor.black.withAlphaComponent(0.55)
        stats.layer.cornerRadius = 4
        stats.layer.masksToBounds = true
        stats.textAlignment = .center
        stats.isUserInteractionEnabled = false
        stats.text = " "
        // The phone turning changes which way a rotated surface should face
        // even when the interface itself is locked; relayout picks the sign.
        UIDevice.current.beginGeneratingDeviceOrientationNotifications()
        NotificationCenter.default.addObserver(forName: UIDevice.orientationDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.setNeedsLayout()
        }
        if engine == .unity { addSubview(stats) }
        if engine == .unity {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installUnityKeyboardHandler()
        } else if engine == .cocos {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installKeyboardHandler()
        } else if engine == .sdl {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installSDLKeyboardHandler()
        } else if engine == .minecraft {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installGameActivityKeyboardHandler()
        } else if engine == .java {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installJavaHandlers()
            // The keyboard covers the bottom of the app: its views are told (an adjustResize window shrinks above it).
            for name in [UIResponder.keyboardWillChangeFrameNotification, UIResponder.keyboardWillHideNotification] {
                NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                    self?.keyboardMoved(note)
                }
            }
        } else if engine == .flutter {
            TLUnityUIView.cocosView = self
            TLUnityUIView.installFlutterHandlers()
            // The keyboard covers the bottom of the app: Flutter is told, and moves the focused field above it.
            for name in [UIResponder.keyboardWillChangeFrameNotification, UIResponder.keyboardWillHideNotification] {
                NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                    self?.keyboardMoved(note)
                }
            }
        }
        // Android's back gesture, from either edge, for every engine that can take a
        // KEYCODE_BACK (husk_native_back). GTA's wrapper has no back entry, so no
        // recognizers there: its edge touches stay the game's.
        if engine != .gta { installEdgeBack(on: self) }
        // The phone flipping light/dark reaches the app's configuration:
        // traitCollectionDidChange re-checks the screen's style, and the stats
        // timer re-checks too, so a host theme override on this view cannot
        // hide a system flip.
        // The GPU is not the app's while it is in the background: stop drawing, and carry on when it returns.
        // Coming back is more than unpausing: after a long background the JIT
        // mapping may need re-claiming (a restarted process), the pause flag
        // may have been set while this view had no window, and the surface
        // may be stale. foregroundRecovery handles all three and then
        // verifies frames actually advance again.
        NotificationCenter.default.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { _ in
            husk_unity_set_paused(true)
        }
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self else { return }
            self.backgroundedAt = Date()
            self.cancelForegroundChecks()
            self.publishLayerState()
            husk_unity_set_paused(true)
            HuskLog.log("surface", "entered background; engine paused (frames=\(husk_unity_frames()) state=\(husk_unity_state()) jitHeld=\(husk_ios_jit_mapping_held()))")
            // Flush now, not at exit (1.0.41): backgrounding is
            // the last moment the core is guaranteed to run
            // before a host kill, and the host's staging
            // writeback copies whatever is on disk when the
            // process dies. The pause above already queues the
            // activity's onPause (which flushes preferences);
            // this direct flush covers a pause queue that has
            // not drained yet. Off the main queue: it waits.
            DispatchQueue.global(qos: .utility).async {
                ZCDroidModel.flushGuestData(reason: "background")
            }
        }
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self else { return }
            let away = self.backgroundedAt.map { String(format: "%.0fs", Date().timeIntervalSince($0)) } ?? "unknown"
            HuskLog.log("surface", "returning to foreground after \(away) in background (frames=\(husk_unity_frames()) state=\(husk_unity_state()) jitHeld=\(husk_ios_jit_mapping_held()))")
            self.publishLayerState()
            ZCDroidJIT.claimIfNeeded()
            ZCDroidJIT.startClaiming()
        }
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            guard let self, self.window != nil else { return }
            self.publishLayerState()
            if self.launched { self.foregroundRecovery(reason: "didBecomeActive") }
            else { husk_unity_set_paused(false) }
        }
    }

    /// Resume after a background spell: re-claim JIT, unpause, force the
    /// surface size and insets to be told again (Java answers with
    /// onSurfaceChanged and a fresh traversal; Flutter with a metrics
    /// change), then verify frames advance.
    private func foregroundRecovery(reason: String) {
        ZCDroidJIT.claimIfNeeded()
        ZCDroidJIT.startClaiming()
        husk_unity_set_paused(false)
        framesAtForeground = husk_unity_frames()
        recoveryAttempts = 0
        forceSurfaceRefresh()
        HuskLog.log("surface", "foreground recovery (\(reason)): unpaused, surface re-told (frames=\(framesAtForeground) state=\(husk_unity_state()) jitHeld=\(husk_ios_jit_mapping_held()))")
        scheduleForegroundChecks()
    }

    private func forceSurfaceRefresh() {
        toldSurface = nil
        setNeedsLayout()
        layoutIfNeeded()
        applyInsets(force: true)
    }

    private func cancelForegroundChecks() {
        foregroundChecks.forEach { $0.cancel() }
        foregroundChecks = []
    }

    private func scheduleForegroundChecks() {
        cancelForegroundChecks()
        for delay in [2.5, 6.0, 12.0] {
            let item = DispatchWorkItem { [weak self] in self?.foregroundCheck(final: delay >= 12.0) }
            foregroundChecks.append(item)
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: item)
        }
    }

    private func foregroundCheck(final: Bool) {
        guard launched, window != nil, UIApplication.shared.applicationState == .active else { return }
        let frames = husk_unity_frames()
        if frames > framesAtForeground {
            HuskLog.log("surface", "frames advancing after foreground (\(framesAtForeground) -> \(frames)); recovery complete")
            cancelForegroundChecks()
            return
        }
        guard husk_unity_state() == Int32(HUSK_UNITY_RUNNING) else {
            HuskLog.log("surface", "no frames after foreground but engine state=\(husk_unity_state()); leaving to the exit path")
            cancelForegroundChecks()
            return
        }
        if final {
            HuskLog.log("surface", "foreground stall unrecovered after \(recoveryAttempts) attempt(s) (frames=\(frames) jitHeld=\(husk_ios_jit_mapping_held())); closing and reopening the window relaunches the same APK")
            return
        }
        recoveryAttempts += 1
        HuskLog.log("surface", "no frames since foreground (frames=\(frames)); recovery attempt \(recoveryAttempts): JIT re-claim + pause/resume cycle + surface re-tell")
        ZCDroidJIT.claimIfNeeded()
        husk_unity_set_paused(true)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self] in
            guard let self, self.window != nil, UIApplication.shared.applicationState == .active else { return }
            husk_unity_set_paused(false)
            self.forceSurfaceRefresh()
        }
    }

    @objc private func threeFingerTapped() { onThreeFingerTap?() }

    /// A Java app's WebViews (WKWebViews) live in a view right under this one, where the app's window leaves a hole for them.
    /// Touches on a page go straight to it, so the back swipe and the three-finger tap are on that view too.
    private var webHost: UIView?
    private func attachWebHost(fresh: Bool) {
        guard let superview else { return }
        webHost?.removeFromSuperview()
        let host = UIView(frame: frame)
        host.backgroundColor = .black
        superview.insertSubview(host, belowSubview: self)
        installEdgeBack(on: host)
        let threeFingers = UITapGestureRecognizer(target: self, action: #selector(threeFingerTapped))
        threeFingers.numberOfTouchesRequired = 3
        threeFingers.cancelsTouchesInView = false
        threeFingers.delaysTouchesBegan = false
        threeFingers.delaysTouchesEnded = false
        host.addGestureRecognizer(threeFingers)
        webHost = host
        husk_java_web_attach(Unmanaged.passUnretained(self).toOpaque(), Unmanaged.passUnretained(host).toOpaque(), Float(contentScaleFactor), fresh ? 1 : 0)
    }

    override func willMove(toSuperview newSuperview: UIView?) {
        super.willMove(toSuperview: newSuperview)
        if newSuperview == nil {
            webHost?.removeFromSuperview()
            tl_egl_set_layer_state(0, 0, Int32(presentationSurface.w), Int32(presentationSurface.h))
        }
    }

    /// Edge-swipe Back was removed in 1.0.8 (Jonny, 2026-12-20): swiping in
    /// from either edge during video playback crashed the TV app on the
    /// finish teardown race, and the gesture is not worth the risk. The
    /// recognizers are no longer installed; husk_native_back stays as the
    /// system-back entry (the host's back button), and launch.json's
    /// edgeBack is ignored.
    private func installEdgeBack(on view: UIView) {
        _ = view
    }

    /// Discrete commit, no following animation: on release, an inward drag past 15pt is Back.
    /// Dragging back under the threshold before release cancels, as does a system cancel.
    @objc private func edgeSwiped(_ g: UIScreenEdgePanGestureRecognizer) {
        guard g.state == .ended, abs(g.translation(in: g.view).x) > 15 else { return }
        HuskLog.log("tl", "edge back: \(g.edges == .right ? "right" : "left") edge, \(Int(g.translation(in: g.view).x))pt")
        husk_native_back()
    }

    /// The host window's chrome keeps its touches: in a floating window the top 44pt is ZC's
    /// drag strip and the bottom-right 68pt square is its resize handle and grab area, so an
    /// edge swipe starting there is the window's, not Back. Full screen has no chrome.
    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard edgeBackEnabled else { return false }
        guard windowed, let view = gestureRecognizer.view else { return true }
        let p = touch.location(in: view)
        if p.y < 44 { return false }
        if p.x > view.bounds.width - 68, p.y > view.bounds.height - 68 { return false }
        return true
    }

    /// The safe area as the surface sees it, in surface pixels (left, top, right,
    /// bottom): this view's own safeAreaInsets — in a maximized ZC window that is
    /// the iOS status bar and home indicator the content really runs under, in a
    /// floating window it is zero — turned with the surface when it is rotated.
    /// Reporting zero in a maximized window put app toolbars under the status
    /// bar, untappable.
    private func surfaceInsets() -> (Int32, Int32, Int32, Int32) {
        let s = safeAreaInsets, k = contentScaleFactor
        func px(_ v: CGFloat) -> Int32 { Int32((v * k).rounded()) }
        // The host's top safe area, reported as-is (1.0.18): ZC .36 sends
        // periphery top = the device safe area (59pt on iPhone 15 Pro Max),
        // and the app must lay out below the Dynamic Island. The old 24pt
        // cap put content at 24.0pt while the island ends at 46.9pt, so
        // app titles collided with it (MuHan, Jonny 07:45 CST). A 24pt
        // floor remains only for a smaller host inset (a floating window
        // or a phone without a cutout), so the app still sees at least an
        // Android status-bar-height inset.
        let topFloor: CGFloat = 24
        func floorTop(_ v: CGFloat) -> CGFloat { max(v, topFloor) }
        // The window's top edge carries the iOS status bar (59pt on
        // Dynamic Island phones): the guest view runs full-bleed under
        // it, so a component sourced from the top edge is floored at
        // the status bar's real height, not the 24pt Android default.
        // With only the 24pt floor the app padded 24dp and its header
        // slid under the status bar (TV app, Jonny 22:28 CST). In
        // landscape the status bar is hidden (height 0) and the 24pt
        // floor stands. Side-sourced surface-top components keep the
        // 24pt floor: no bar sits on a window side edge (1.0.32).
        let statusBarH = window?.windowScene?.statusBarManager?.statusBarFrame.height ?? 0
        let topEdge = max(s.top, statusBarH, topFloor)
        // The host's Android navigation bar is the surface's bottom inset,
        // as Android's nav bar is. The guest's bottom safe area already
        // carries the bar's whole reserved room (ZC 2.0.0.39 unified the
        // rule, 2.0.0.50 made maximized unconditional: 52pt at the screen's
        // bottom, 42pt floating, 0 folded or switched off), so it is
        // reported as-is (1.0.41). The 52pt floor from 1.0.32 predates
        // that contract -- the guest then reported only the home
        // indicator and dialogs slid under the bar (Wandoujia, Jonny
        // 22:11 CST) -- and now it invents a bar-height inset under a
        // folded bar and 10pt too much under a floating one.
        let sb = s.bottom
        switch presentationMode {
        case .rotatedTopRight:
            // Surface left = window top, surface top = window right.
            return (px(topEdge), px(floorTop(s.right)), px(sb), px(s.left))
        case .rotatedTopLeft:
            // Surface left = window bottom, surface top = window left.
            return (px(sb), px(floorTop(s.left)), px(topEdge), px(s.right))
        case .letterboxed, .stretchedFill:
            // The bars already clear the side insets; what remains of the
            // top/bottom insets scales with the surface (per-axis, so the
            // stretch-fill fallback stays exact too).
            let r = presentationRect
            guard r.width > 0, r.height > 0 else { return (0, 0, 0, 0) }
            let kx = CGFloat(presentationSurface.w) / r.width
            let ky = CGFloat(presentationSurface.h) / r.height
            func pxX(_ v: CGFloat) -> Int32 { Int32((max(0, v) * kx).rounded()) }
            func pxY(_ v: CGFloat) -> Int32 { Int32((max(0, v) * ky).rounded()) }
            return (pxX(s.left - r.minX), pxY(floorTop(topEdge - r.minY)),
                    pxX(s.right - (bounds.width - r.maxX)), pxY(sb - (bounds.height - r.maxY)))
        case .upright:
            // Scene-rotated presentation (1.0.32): the rect is transposed
            // and the scene carries the turn, so the surface's edges face
            // the window's side edges exactly as in the rotated modes;
            // report the matching rotated tuple.
            if presentationRect.width > 0, presentationRect != bounds {
                if window?.windowScene?.interfaceOrientation == .landscapeLeft {
                    return (px(sb), px(floorTop(s.left)), px(topEdge), px(s.right))
                }
                return (px(topEdge), px(floorTop(s.right)), px(sb), px(s.left))
            }
            return (px(s.left), px(topEdge), px(s.right), px(sb))
        }
    }

    private var toldInsets: (Int32, Int32, Int32, Int32)?
    private var imeCovered: Int32 = 0
    private func applyInsets(force: Bool = false) {
        let i = surfaceInsets()
        if !force, let t = toldInsets, t == i { return }
        toldInsets = i
        HuskLog.log("tl", String(format: "insets l=%d t=%d r=%d b=%d (host top %.1fpt, reported top %dpx = %.1fpt, floor 24)",
                                  i.0, i.1, i.2, i.3, Double(safeAreaInsets.top), i.1, Double(i.1) / Double(contentScaleFactor)))
        switch engine {
        case .java: husk_java_set_insets(i.0, i.1, i.2, i.3, imeCovered)
        case .flutter: husk_flutter_set_insets(i.1, i.2, i.3, i.0)
        case .sdl: husk_sdl_set_safe_insets(i.0, i.1, i.2, i.3)
        default: break
        }
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        if pendingKey != nil { setNeedsLayout(); return }
        applyInsets()
    }

    private func keyboardMoved(_ note: Notification) {
        guard let window, let end = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect else { return }
        let hiding = note.name == UIResponder.keyboardWillHideNotification
        let mine = convert(bounds, to: window)
        let covered = hiding ? 0 : max(0, mine.maxY - window.convert(end, from: nil).minY)
        if engine == .java {
            imeCovered = Int32((covered * contentScaleFactor).rounded())
            applyInsets(force: true)
            if hiding, isFirstResponder == false { husk_java_keyboard_closed() }
            return
        }
        husk_flutter_set_keyboard_inset(Int32((covered * contentScaleFactor).rounded()))
    }

    deinit { statsTimer?.invalidate(); foregroundChecks.forEach { $0.cancel() }; NotificationCenter.default.removeObserver(self) }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        applyAppearance()
    }

    private func updateStats() {
        applyAppearance()
        if engine == .java {
            Self.pollBarSample()
            // The app's main thread died on an uncaught exception: an app
            // crash, unrecoverable in this process. Mark it fatal (the
            // host stops relaunching instead of loop-restarting a crasher)
            // and exit promptly rather than lingering as a zombie window.
            if husk_java_ended() != 0 {
                if husk_java_clean_exit() != 0 {
                    HuskLog.markCleanExit("app-finished")
                    Darwin._exit(0)
                }
                let reason = husk_java_fatal_reason().map { String(cString: $0) } ?? "java main thread ended"
                HuskLog.markFatalExit(reason)
                Darwin._exit(70)
            }
        }
        lastFramesSample = husk_unity_frames()
        HuskLog.heartbeat(frames: lastFramesSample)
        var p = husk_unity_perf()
        husk_unity_perf_snapshot(&p)
        let text = p.fps > 0
            ? String(format: "%.0f fps · %.1f ms · max %.0f", p.fps, p.mean_ms, p.max_ms)
            : "starting"
        stats.text = text
        onStats?(text)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    /// Whether the phone is in dark mode as the app should see it: ZC's
    /// launch.json override when it says, else the screen's own style — not
    /// this view's trait, which the host window's dark theme would poison.
    private var effectiveNight: Bool {
        if let appearanceOverride {
            if appearanceOverride == "dark" { return true }
            if appearanceOverride == "light" { return false }
        }
        let screen = window?.screen ?? UIScreen.main
        return screen.traitCollection.userInterfaceStyle == .dark
    }

    private var toldNight: Bool?
    private func applyAppearance() {
        let night = effectiveNight
        if toldNight == night { return }
        toldNight = night
        if engine == .java { husk_java_set_night_mode(night ? 1 : 0) }
    }

    /// The manifest's orientation class (husk_apk_orientation: 1 portrait-only,
    /// 0 landscape-only, 2 sensor, -1 declared nothing). A declared-nothing
    /// app follows the window's shape (Android's unspecified: the system
    /// decides and the app re-lays out on the configuration change).
    private static func manifestClass(_ apk: String, portrait: Bool) -> OrientationClass {
        switch husk_apk_orientation(apk) {
        case 1: return .portraitOnly
        case 0: return .landscapeOnly
        case 2: return .sensor
        default: return .followWindow
        }
    }

    /// Capture a provisional fixed class from the interface orientation at
    /// first layout: the orientation the app actually launched in.
    private func captureFixedIfNeeded() {
        guard case .fixed = orientationClass, !fixedCaptured,
              let iface = window?.windowScene?.interfaceOrientation, iface != .unknown else { return }
        fixedCaptured = true
        orientationClass = .fixed(landscape: iface.isLandscape)
        HuskLog.log("tl", "orientation class fixed at launch: \(iface.isLandscape ? "landscape" : "portrait")")
        applyOrientationMask()
    }

    /// Whether the surface must be landscape-shaped right now, per class.
    /// Sensor apps take the interface's shape (the device's, as Android
    /// shows them); declared-nothing apps take the window's shape, so
    /// the surface always matches the window and the app re-lays out;
    /// declared classes are constant.
    private func demandedLandscape(windowLandscape: Bool) -> Bool {
        switch orientationClass {
        case .portraitOnly: return false
        case .landscapeOnly: return true
        case .fixed(let landscape): return landscape
        case .followWindow: return windowLandscape
        case .sensor:
            // The window's shape, not the interface's (1.0.20): in ZC window mode the guest
            // window can be portrait-shaped while the device interface is landscape; taking
            // the interface's shape demanded a landscape surface in a portrait window and
            // squeezed the app (ES File Explorer). Fullscreen, window and interface agree,
            // so sensor behaviour there is unchanged. A sensor app re-lays out on the
            // configuration change, as Android multi-window does.
            return windowLandscape
        }
    }

    /// The app called setRequestedOrientation (Android values: 0/6/8/11
    /// landscape-only, 1/7/9/12 portrait-only, 2/4/10/13 sensor, -1
    /// unspecified, 3 behind, 5 nosensor, 14 locked). Unspecified and
    /// behind drop the runtime override and the manifest class applies
    /// again (a fullscreen player releasing its landscape request returns
    /// to the app's declared class, never stuck); nosensor takes the
    /// system default (portrait on phones); locked pins the current
    /// surface orientation.
    func appAskedOrientation(_ orientation: Int) {
        // The side follows the raw value (1.0.29): reverseLandscape
        // faces ROTATION_270, landscape/userLandscape ROTATION_90,
        // sensorLandscape follows the device.
        switch orientation {
        case 8: landscapeSide = .rotation270
        case 0, 11: landscapeSide = .rotation90
        case 6, 2, 4, 10, 13: landscapeSide = .sensor
        default: break
        }
        let newClass: OrientationClass
        switch orientation {
        case 0, 6, 8, 11: newClass = .landscapeOnly
        case 1, 7, 9, 12: newClass = .portraitOnly
        case 2, 4, 10, 13: newClass = .sensor
        // Unspecified/behind from the top activity (1.0.20): the framework resolves -1 to the
        // activity's own manifest declaration before it reaches here, so a -1 here means the
        // activity declares nothing — the window decides, as Android's system does. Mapping
        // to the launcher's class locked unspecified sub-activities to the launcher's shape.
        case -1, 3: newClass = .followWindow
        case 5: newClass = .fixed(landscape: false)
        case 14:
            let landscape = presentationSurface.w != 0 ? presentationSurface.w > presentationSurface.h
                : (window?.windowScene?.interfaceOrientation.isLandscape ?? false)
            newClass = .fixed(landscape: landscape)
        default:
            return
        }
        if case .fixed = newClass { fixedCaptured = true }
        guard newClass != orientationClass else { return }
        orientationClass = newClass
        HuskLog.log("tl", "app orientation class -> \(newClass) (asked \(orientation))")
        applyOrientationMask()
        setNeedsLayout()
    }

    /// One rotation authority: the scene mask mirrors the app's class.
    /// Portrait-only, landscape-only and fixed apps pin the scene (the host
    /// turns the window when it can; the upright presentation covers the
    /// cases it cannot). Sensor and declared-nothing apps leave the mask
    /// standard so the window rotates with the phone and the surface
    /// resizes with a real configuration change, as on Android.
    private func applyOrientationMask() {
        switch orientationClass {
        case .portraitOnly: HuskOrientation.set(.portrait)
        case .landscapeOnly: HuskOrientation.set(.landscape)
        case .fixed(let landscape): HuskOrientation.set(landscape ? .landscape : .portrait)
        case .sensor, .followWindow: HuskOrientation.followHost()
        }
    }

    /// Which way a landscape surface faces in a portrait window
    /// (1.0.29). A pinned side (landscape / reverseLandscape) always
    /// faces its Android side. A sensor side follows the device: a
    /// counter-clockwise turn (device .landscapeLeft, home button on
    /// the right) reads upright with the surface top on the window's
    /// right -- Android's ROTATION_90; a clockwise turn mirrors it
    /// (ROTATION_270). Flat or portrait defaults to ROTATION_90, the
    /// emulator's landscape.
    private var tiltMode: PresentationMode = .rotatedTopRight
    private var tiltCandidate: PresentationMode?
    private var tiltSince: Date?
    private func rotatedMode() -> PresentationMode {
        switch landscapeSide {
        case .rotation90: return .rotatedTopRight
        case .rotation270: return .rotatedTopLeft
        case .sensor:
            // Hysteresis: a candidate side must hold 300 ms before the
            // picture flips, and a flat phone keeps the last facing
            // instead of snapping to ROTATION_90 (the direction
            // flip-flop Jonny saw in landscape video).
            let candidate: PresentationMode?
            switch UIDevice.current.orientation {
            case .landscapeLeft: candidate = .rotatedTopRight
            case .landscapeRight: candidate = .rotatedTopLeft
            default: candidate = nil
            }
            guard let candidate else { tiltCandidate = nil; tiltSince = nil; return tiltMode }
            if candidate == tiltMode { tiltCandidate = nil; tiltSince = nil; return tiltMode }
            if tiltCandidate != candidate { tiltCandidate = candidate; tiltSince = Date() }
            if let since = tiltSince, Date().timeIntervalSince(since) >= 0.3 {
                tiltMode = candidate; tiltCandidate = nil; tiltSince = nil
            } else {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.31) { [weak self] in self?.setNeedsLayout() }
            }
            return tiltMode
        }
    }

    /// The Surface.ROTATION_* value the app should hear for the
    /// current presentation (1.0.29), reported to the runtime so
    /// Display.getRotation agrees with what is on screen.
    private func surfaceRotation(mode: PresentationMode, surfaceLandscape: Bool) -> Int32 {
        switch mode {
        case .rotatedTopRight: return 1   // ROTATION_90
        case .rotatedTopLeft: return 3    // ROTATION_270
        case .letterboxed, .stretchedFill: return 0
        case .upright:
            if !surfaceLandscape { return 0 }
            return window?.windowScene?.interfaceOrientation == .landscapeLeft ? 3 : 1
        }
    }
    /// The presentation for the current bounds: surface size in pixels, the
    /// window-space rect it occupies, and how the layer turns it.
    /// One rule (1.0.20): the presentation NEVER squeezes. A declared
    /// class decides the surface shape; the window never overrides it.
    /// When the window's shape disagrees: a portrait surface is
    /// letterboxed upright — aspect-fit, fills the height, side bars; a
    /// landscape surface in a portrait window is presented ROTATED to
    /// fill the window (the surface is the window transposed, so the
    /// turn is exact — no anamorphic scale), and the user turns the
    /// phone to read it. The 1.0.15 stretch-fill squeezed MarcoTV's TV
    /// UI and ES File Explorer horizontally (Jonny 09:02/09:07 CST).
    /// Sensor and declared-nothing apps take the window's shape; both
    /// resize with a real configuration change and the app re-lays out,
    /// as on Android.
    private func presentation() -> (w: Int, h: Int, mode: PresentationMode, rect: CGRect) {
        let bw = Int((bounds.width * contentScaleFactor).rounded())
        let bh = Int((bounds.height * contentScaleFactor).rounded())
        guard bw != bh else { return (bw, bh, .upright, bounds) }
        captureFixedIfNeeded()
        let short = min(bw, bh), long = max(bw, bh)
        let windowLandscape = bw > bh
        let surfaceLandscape = demandedLandscape(windowLandscape: windowLandscape)
        if surfaceLandscape == windowLandscape {
            return (bw, bh, .upright, bounds)
        }
        // One rotation authority (1.0.32): when the scene's interface
        // orientation already disagrees with the window's shape, the host
        // has turned the scene content itself (ZC rotates the guest scene
        // and swaps the frame, so the bounds come back portrait-shaped
        // while the interface reads landscape). Rotating the layer on top
        // of that stacked two turns and cropped the edges (CarMore,
        // Jonny 22:09 CST). In that state the scene provides the turn:
        // present the surface upright in the transposed rect and let the
        // scene rotation carry it. Exactly one turn happens on every
        // path: host turns the window (upright above), scene turns the
        // content (here), or neither (rotated layer below).
        let ifaceLandscape = window?.windowScene?.interfaceOrientation.isLandscape ?? windowLandscape
        if ifaceLandscape == surfaceLandscape {
            let rect = CGRect(x: (bounds.width - bounds.height) / 2, y: (bounds.height - bounds.width) / 2,
                              width: bounds.height, height: bounds.width)
            return (surfaceLandscape ? long : short, surfaceLandscape ? short : long, .upright, rect)
        }
        if surfaceLandscape {
            // Landscape surface, portrait window: rotated to fill. The
            // side is Android's: ROTATION_90 (the surface top on the
            // window's right) is the default landscape and the side a
            // counter-clockwise device turn reads upright; ROTATION_270
            // is its mirror. The mapping was inverted before 1.0.29
            // (MarcoTV faced the opposite way from the emulator).
            return (long, short, rotatedMode(), bounds)
        }
        // Portrait surface, landscape window: aspect-fit, fill the
        // height, centred with side bars. Never stretched.
        let rectW = bounds.height * CGFloat(short) / CGFloat(long)
        let rect = CGRect(x: (bounds.width - rectW) / 2, y: 0, width: rectW, height: bounds.height)
        return (short, long, .letterboxed, rect)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        stats.frame = CGRect(x: bounds.width - 148, y: bounds.height - 22, width: 142, height: 16)
        guard bounds.width > 0, bounds.height > 0 else { return }
        let (w, h, mode, rect) = presentation()
        // One authority, debounced: during a turn, bounds/interface/safe-area
        // candidates arrive in sequence and each intermediate one used to be
        // applied at once -- the surface rotated twice and the insets
        // flip-flopped (l=118 t=48 <-> l=0 t=118 within milliseconds),
        // which is what broke immersive fill and safe-area following. A
        // changed presentation must hold for 100 ms before it applies; the
        // first one applies at once.
        if presentationApplied, mode != presentationMode || rect != presentationRect || presentationSurface.w != w || presentationSurface.h != h {
            let key = "\(w)x\(h)/\(mode)/\(rect)"
            if pendingKey != key { pendingKey = key; pendingSince = Date() }
            if let since = pendingSince, Date().timeIntervalSince(since) < 0.1 {
                if pendingWork == nil {
                    let work = DispatchWorkItem { [weak self] in self?.pendingWork = nil; self?.setNeedsLayout() }
                    pendingWork = work
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.11, execute: work)
                }
                return
            }
            pendingKey = nil; pendingSince = nil
        }
        if mode != presentationMode || rect != presentationRect || presentationSurface.w != w || presentationSurface.h != h {
            // Rotation re-registers input (1.0.32): a gesture that
            // straddles the turn has coordinates in the old
            // presentation; cancel it whole so neither side keeps a
            // half-dead pointer (touch died after landscape ->
            // portrait until reopen, Jonny 22:30 CST). The transform
            // itself is recomputed from the new presentation state
            // on every touch (surfacePoint reads it live).
            if !pointers.isEmpty {
                husk_unity_touch(3, pointers.values.first ?? 0, 0, 0)
                pointers.removeAll()
            }
            presentationMode = mode
            presentationRect = rect
            presentationSurface = (w, h)
            presentationApplied = true
            applyInsets(force: true)
            let iface = window?.windowScene?.interfaceOrientation.rawValue ?? -1
            HuskLog.log("tl", "surface presentation mode=\(mode) viewport=\(Int(bounds.width))x\(Int(bounds.height)) surface=\(w)x\(h) rect=\(Int(rect.minX)),\(Int(rect.minY)),\(Int(rect.width))x\(Int(rect.height)) class=\(orientationClass) manifest=\(husk_apk_orientation(apk)) side=\(husk_apk_orientation_side(apk)) iface=\(iface) device=\(UIDevice.current.orientation.rawValue)")
            if engine == .java {
                husk_java_set_rotation(surfaceRotation(mode: mode, surfaceLandscape: w > h))
            }
        }
        // The web host is a sibling: its frame is the presentation rect in
        // superview coordinates.
        let webFrame = CGRect(x: frame.minX + rect.minX, y: frame.minY + rect.minY, width: rect.width, height: rect.height)
        if let webHost, webHost.frame != webFrame { webHost.frame = webFrame }
        // The metal sublayer: bounds always surface-shaped (points), so
        // bounds x contentsScale == drawableSize == the EGL surface size
        // in every mode; the transform maps that onto the presentation
        // rect (a stretch for stretchedFill, a uniform scale for
        // letterboxed, identity for upright, a turn for the rotated
        // modes). Position is the rect's centre in bounds coordinates —
        // a sublayer's position lives in its superlayer's (this view's
        // bounds) space, so no frame-origin term belongs here.
        let k = contentScaleFactor
        let surfacePt = CGSize(width: CGFloat(w) / k, height: CGFloat(h) / k)
        // Touch the layer only when its geometry actually changes (1.0.28):
        // rewriting bounds/transform/drawableSize on every layout pass
        // queues implicit animations and churns the drawable pool ANGLE
        // presents from. Changes apply without animation, in one commit.
        if forceGeometry || appliedSurfacePt != surfacePt || appliedMode != mode || appliedRect != rect {
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            metalLayer.position = CGPoint(x: bounds.minX + rect.midX, y: bounds.minY + rect.midY)
            metalLayer.bounds = CGRect(origin: .zero, size: surfacePt)
            switch mode {
            case .rotatedTopRight:
                metalLayer.transform = CATransform3DMakeRotation(.pi / 2, 0, 0, 1)
            case .rotatedTopLeft:
                metalLayer.transform = CATransform3DMakeRotation(-.pi / 2, 0, 0, 1)
            case .upright, .letterboxed, .stretchedFill:
                metalLayer.transform = CATransform3DMakeScale(rect.width / surfacePt.width,
                                                              rect.height / surfacePt.height, 1)
            }
            // An Unreal game draws with MoltenVK, which sizes this layer itself to the swapchain it made; sizing it back here on every layout would leave the layer and the
            // swapchain disagreeing from then on.
            if !(engine == .ue4 && launched) { metalLayer.drawableSize = CGSize(width: w, height: h) }
            CATransaction.commit()
            appliedSurfacePt = surfacePt
            appliedMode = mode
            appliedRect = rect
            forceGeometry = false
        }
        // Flutter and Java lay themselves out again at any size, as an Android view does when its window changes: a window
        // being resized, the screen turning, the app asking for landscape.
        if launched, toldSurface == nil || toldSurface!.w != w || toldSurface!.h != h {
            toldSurface = (w, h)
            if engine == .flutter { husk_flutter_resize(Int32(w), Int32(h)) }
            if engine == .java { husk_java_resize(Int32(w), Int32(h)) }
        }
        applyInsets()
        // A landscape game is told its size once, when it starts, so it must not start while the screen is still
        // turning: wait for a surface that is wider than it is tall. In a window that cannot turn the rotated
        // presentation is that surface, so it is ready at once.
        // Unity games too: Fruit Ninja is a landscape one. If the screen has not turned after two seconds it is not going to,
        // and the game starts as it is rather than not at all.
        if firstLayout == nil, window != nil {
            firstLayout = Date()
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.1) { [weak self] in self?.setNeedsLayout() }
        }
        let waited = firstLayout.map { Date().timeIntervalSince($0) > 2 } ?? false
        // Ready when the surface shape matches the class demand; the
        // presentation guarantees it, so this only waits out a sensor
        // app whose interface orientation is still settling.
        let ready = demandedLandscape(windowLandscape: w > h) == (w > h) || waited
        publishLayerState()
        if !launched, window != nil, ready { launch(width: w, height: h) }
    }

    private var firstLayout: Date?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        statsTimer?.invalidate()
        statsTimer = nil
        if window != nil {
            applyOrientationMask()
            husk_unity_set_paused(false)
            statsTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in self?.updateStats() }
            // A window return after a background spell (minimized in ZC, or
            // didBecomeActive fired before the window was reattached) gets
            // the same recovery as an app-level foreground.
            if launched, backgroundedAt != nil {
                backgroundedAt = nil
                foregroundRecovery(reason: "window-return")
            }
        } else {
            backgroundedAt = Date()
            cancelForegroundChecks()
            husk_unity_set_paused(true)
            if isFirstResponder { resignFirstResponder() }
        }
        publishLayerState()
        setNeedsLayout()
    }

    private func launch(width: Int, height: Int) {
        husk_set_surface_density(Float(contentScaleFactor))
        launched = true
        launchedSize = bounds.size
        let angle = (Bundle.main.privateFrameworksPath ?? "") + "/libANGLE-shared.dylib"
        let ca = Bundle.main.path(forResource: "cacert", ofType: "pem") ?? ""
        try? FileManager.default.createDirectory(atPath: dataDir, withIntermediateDirectories: true)
        let layerPtr = Unmanaged.passUnretained(metalLayer).toOpaque()
        let loaded = husk_native_loaded_apk().map { String(cString: $0) }
        let st = husk_unity_state()
        if st != Int32(HUSK_UNITY_IDLE) {
            if loaded == apk, st == Int32(HUSK_UNITY_RUNNING) {
                HuskLog.log("tl", "unity: already started; resuming")
                if engine == .java { attachWebHost(fresh: false) }
                return
            }
            // APK switch (or a relaunch after the engine ended): clear the
            // old session first so the new app starts fresh. Unloading
            // joins engine threads, so it runs off the main thread; a
            // session stuck in guest code cannot be reused -- exit cleanly
            // and let the host relaunch a fresh core process.
            guard !switching else { return }
            switching = true
            HuskLog.log("tl", "native: switching from \(loaded ?? "ended session") to \(apk); unloading the old session")
            let w = width, h = height
            // Teardown is bounded twice over (1.0.28): the C unload has its
            // own deadlines, and this timer guarantees the switch completes
            // even if a guest thread wedges somewhere the C side cannot see.
            // _exit, not exit: atexit handlers and static destructors are
            // guest-adjacent code and must not get a chance to wedge the exit
            // (the log and death marker are already fsync'd by markCleanExit).
            let unloadTimeout = DispatchWorkItem { [weak self] in
                guard let self, self.switching else { return }
                HuskLog.log("tl", "native: unload exceeded 6s; exiting cleanly for a fresh core process")
                HuskLog.markCleanExit("apk switch: unload timeout")
                Darwin._exit(0)
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 6, execute: unloadTimeout)
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                let cleared = husk_native_unload()
                DispatchQueue.main.async {
                    unloadTimeout.cancel()
                    guard let self else { return }
                    self.switching = false
                    if cleared {
                        self.launched = false
                        self.launch(width: w, height: h)
                    } else {
                        HuskLog.log("tl", "native: old session stuck; exiting cleanly for a fresh core process")
                        HuskLog.markCleanExit("apk switch: stuck engine")
                        Darwin._exit(0)
                    }
                }
            }
            return
        }
        // The game plays through the silent switch, like the guest's own audio, and mixes with other audio. Unity games too:
        // they used to be left out, from before they had sound, and played through a session that was never set up.
        do {
            let session = AVAudioSession.sharedInstance()
            try? session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
            try? session.setActive(true)
        }
        HuskLog.log("tl", "native: launching \(apk) at \(width)x\(height) (\(engine == .cocos ? "cocos2d-x" : engine == .minecraft ? "gameactivity" : engine == .sdl ? "sdl" : engine == .ue4 ? "ue4" : engine == .gta ? "gta" : engine == .godot ? "godot" : engine == .nativeactivity ? "nativeactivity" : engine == .flutter ? "flutter" : engine == .gamemaker ? "gamemaker" : engine == .java ? "java" : "unity"))")
        // Splits and the asset pack are part of the app, whatever its engine; the game's libraries and data may be in any of
        // them (a Google Play install keeps a Unity game's libraries in one split and its data in an asset pack).
        JITLess.prepareLaunch()
        if extraApks.count > 15 {
            // The runtime takes at most 15 extra packages; say so instead of
            // silently dropping splits the app may need.
            HuskLog.log("tl", "warning: \(extraApks.count) split APKs, runtime accepts 15; dropping \(extraApks.count - 15): \(extraApks.dropFirst(15).joined(separator: ", "))")
        }
        for extra in extraApks.prefix(15) { husk_native_add_package(extra) }
        // Android's shared storage, one folder for every game: a game that keeps its data in a folder of its own on /sdcard finds it
        // under the shared root resolved at launch (1.0.41: the host layout's Android/Shared Storage, so the files live in the
        // host's permanent home and show in Files; the container folder only when the host root is out of the sandbox's reach).
        husk_native_set_shared_storage(sharedStorage)
        // The CA certificates and system fonts Android keeps under /system, as the app carries them.
        if let sys = Bundle.main.resourcePath.map({ $0 + "/android-system" }), FileManager.default.fileExists(atPath: sys) {
            husk_native_set_system_files(sys + "/cacerts", sys)
        }
        husk_native_set_extra_fonts(CJKFonts.directory.path)
        let started: Bool
        switch engine {
        case .sdl:
            // The notch and the rounded corners, in the surface's pixels: the game keeps its controls out of them.
            applyInsets(force: true)
            // Vulkan for the SDL games that draw with it (directly, or through DXVK): MoltenVK, as for Unreal.
            if let fw = Bundle.main.privateFrameworksPath { husk_ue4_set_vulkan(fw + "/MoltenVK.framework/MoltenVK") }
            started = husk_sdl_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .gta: started = husk_gta_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .godot: started = husk_godot_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .nativeactivity: started = husk_ue4_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)       // the NativeActivity driver; with no Unreal in the APK it runs the plain game
        case .ue4:
            // Unreal draws with Vulkan, which on this device is MoltenVK, a framework of the app's own.
            if let fw = Bundle.main.privateFrameworksPath { husk_ue4_set_vulkan(fw + "/MoltenVK.framework/MoltenVK") }
            started = husk_ue4_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .cocos:
            // Geode, when it is on for this game and downloaded: loaded into the game after its own libraries.
            let geode = GeodeSupport.files(appDir: (dataDir as NSString).deletingLastPathComponent)
            husk_cocos_set_geode(geode?.zip, geode?.launcher)
            if geode != nil { HuskLog.log("geode", "loading Geode into the game") }
            started = husk_cocos_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .java:
            // Husk's Dalvik runtime: libcore, ICU and Husk's Java framework, carried in the app.
            husk_java_set_runtime((Bundle.main.resourcePath ?? "") + "/java-runtime", Float(contentScaleFactor))
            husk_java_set_locale(localeTag ?? "")
            HuskLocationFeed.shared.start()
            husk_java_set_night_mode(effectiveNight ? 1 : 0)
            // The status bar, notch and home indicator, in surface pixels: the app's window keeps its content out of them.
            applyInsets(force: true)
            attachWebHost(fresh: true)
            started = husk_java_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .gamemaker: started = husk_gamemaker_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .flutter:
            // The screen's scale is the app's device pixel ratio, and the notch and home indicator its padding, in surface pixels.
            husk_flutter_set_pixel_ratio(Float(contentScaleFactor))
            applyInsets(force: true)
            started = husk_flutter_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .minecraft: started = husk_gameactivity_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        case .unity: started = husk_unity_launch(apk, dataDir, layerPtr, Int32(width), Int32(height), angle, ca)
        }
        if !started { HuskLog.log("tl", "native: launch refused") }
    }

    // MARK: keyboard (cocos2d-x and SDL games)

    /// A game asks for the keyboard when its text field is tapped. The keyboard belongs to this view; what it types goes
    /// to the game, and a strip above the keyboard shows the text, because in landscape the keyboard covers the game's field.
    override var canBecomeFirstResponder: Bool { engine == .cocos || engine == .sdl || engine == .minecraft || engine == .flutter || engine == .java || engine == .unity }
    var hasText: Bool { true }
    var autocorrectionType: UITextAutocorrectionType = .no
    var autocapitalizationType: UITextAutocapitalizationType = .none
    var spellCheckingType: UITextSpellCheckingType = .no
    var smartQuotesType: UITextSmartQuotesType = .no
    var smartDashesType: UITextSmartDashesType = .no
    var smartInsertDeleteType: UITextSmartInsertDeleteType = .no
    var keyboardType: UIKeyboardType = .default
    var keyboardAppearance: UIKeyboardAppearance = .dark
    var returnKeyType: UIReturnKeyType = .done
    var isSecureTextEntry = false

    private var typed = ""
    private lazy var typedLabel: UILabel = {
        let l = UILabel()
        l.font = .systemFont(ofSize: 17, weight: .medium)
        l.textColor = .white
        l.lineBreakMode = .byTruncatingHead
        return l
    }()
    private lazy var keyboardBar: UIView = {
        let bar = UIView(frame: CGRect(x: 0, y: 0, width: 100, height: 44))
        bar.backgroundColor = UIColor(white: 0.12, alpha: 1)
        bar.autoresizingMask = [.flexibleWidth]
        typedLabel.frame = CGRect(x: 16, y: 0, width: 100, height: 44)
        typedLabel.autoresizingMask = [.flexibleWidth]
        bar.addSubview(typedLabel)
        let done = UIButton(type: .system)
        done.setTitle("Done", for: .normal)
        done.titleLabel?.font = .systemFont(ofSize: 17, weight: .semibold)
        done.frame = CGRect(x: 100, y: 0, width: 80, height: 44)
        done.autoresizingMask = [.flexibleLeftMargin]
        done.addAction(UIAction { [weak self] _ in self?.finishTyping() }, for: .touchUpInside)
        bar.addSubview(done)
        return bar
    }()
    override var inputAccessoryView: UIView? { engine == .cocos || engine == .sdl || engine == .minecraft || engine == .unity ? keyboardBar : nil }

    /// The keyboard was opened from the screen's keyboard button, not by a field in the app: what is typed then is key presses for
    /// apps that read keys themselves (an SDL game's menus, a terminal), where the engine has keys to send.
    var openedByHand = false

    /// Whether the screen's keyboard button can do anything for this engine.
    var offersKeyboardButton: Bool { canBecomeFirstResponder }

    /// The keyboard button: opens the keyboard when it is away (for an app that never asks for it), puts it away when it is up.
    func toggleKeyboardByHand() {
        if isFirstResponder { _ = resignFirstResponder(); return }
        openedByHand = true
        keyboardType = .default
        isSecureTextEntry = false
        returnKeyType = .default
        setTyped("")
        if !becomeFirstResponder() { openedByHand = false }
    }

    /// Android key codes for what the keyboard types (US layout), with whether shift goes with it.
    private static func androidKey(_ ch: Character) -> (code: Int32, shift: Bool)? {
        if let a = ch.asciiValue {
            switch a {
            case 97...122: return (29 + Int32(a - 97), false)          // a-z
            case 65...90: return (29 + Int32(a - 65), true)           // A-Z
            case 48...57: return (7 + Int32(a - 48), false)           // 0-9
            default: break
            }
        }
        let shifted: [Character: Int32] = ["!": 8, "@": 9, "#": 10, "$": 11, "%": 12, "^": 13, "&": 14, "*": 15, "(": 16, ")": 7,
                                           "<": 55, ">": 56, "~": 68, "_": 69, "+": 70, "{": 71, "}": 72, "|": 73, ":": 74, "\"": 75, "?": 76]
        let plain: [Character: Int32] = [",": 55, ".": 56, "\t": 61, " ": 62, "\n": 66, "`": 68, "-": 69, "=": 70, "[": 71, "]": 72,
                                         "\\": 73, ";": 74, "'": 75, "/": 76]
        if let c = plain[ch] { return (c, false) }
        if let c = shifted[ch] { return (c, true) }
        return nil
    }
    private func pressSDLKeys(_ text: String) {
        for ch in text {
            guard let k = Self.androidKey(ch) else { continue }
            if k.shift { husk_sdl_key(59, 1) }                     // KEYCODE_SHIFT_LEFT
            husk_sdl_key(k.code, 1); husk_sdl_key(k.code, 0)
            if k.shift { husk_sdl_key(59, 0) }
        }
    }

    func insertText(_ text: String) {
        if openedByHand, engine == .sdl { pressSDLKeys(text); return }
        if engine == .java {
            // The app's own text field shows what is typed; Return is the field's action (a new line in a multi-line one).
            if text == "\n" { husk_java_text_action() } else { husk_java_insert_text(text) }
            return
        }
        if engine == .flutter {
            // Flutter's field draws the text itself: no strip over the keyboard, and Return is the field's action.
            if text == "\n", !husk_flutter_text_multiline() { husk_flutter_text_action() } else { husk_flutter_insert_text(text) }
            return
        }
        if text == "\n", !(engine == .unity && unityMultiline) { finishTyping(); return }
        if engine == .unity {
            // The game's field may refuse characters past its limit: the strip shows what the field holds.
            husk_unity_insert_text(text)
            var buf = [CChar](repeating: 0, count: 4096)
            husk_unity_text(&buf, UInt(buf.count))
            let field = String(cString: buf)
            setTyped(isSecureTextEntry ? String(repeating: "•", count: field.count) : field)
            return
        }
        typed += text
        typedLabel.text = typed
        if engine == .sdl { husk_sdl_commit_text(text) } else if engine == .minecraft { husk_ga_insert_text(text) } else { husk_cocos_insert_text(text) }
    }

    func deleteBackward() {
        if openedByHand, engine == .sdl { husk_sdl_key(67, 1); husk_sdl_key(67, 0); return }   // KEYCODE_DEL
        if engine == .java { husk_java_delete_backward(); return }
        if engine == .flutter { husk_flutter_delete_backward(); return }
        if engine == .unity { husk_unity_delete_backward() }
        if !typed.isEmpty { typed.removeLast() }
        typedLabel.text = typed
        if engine == .sdl { husk_sdl_key(67, 1); husk_sdl_key(67, 0) }   // KEYCODE_DEL
        else if engine == .minecraft { husk_ga_delete_backward() }
        else if engine != .unity { husk_cocos_delete_backward() }
    }

    private func setTyped(_ text: String) { typed = text; typedLabel.text = text }

    /// Return, or the Done button: what Android's "done" action does -- the game gets a newline, and the keyboard goes.
    private func finishTyping() {
        if engine == .unity { husk_unity_finish_text(1) }   // the dialog's OK: the field keeps the text, and the game hears it is done
        else if engine == .sdl { husk_sdl_key(66, 1); husk_sdl_key(66, 0) }   // KEYCODE_ENTER
        else if engine == .minecraft { husk_ga_editor_action() }        // the field's own action: send the chat, name the world
        else { husk_cocos_insert_text("\n") }
        resignFirstResponder()
    }

    /// A Flutter app's text fields ask for the keyboard (on its platform thread), and the app may close itself from its first screen.
    static func installFlutterHandlers() {
        husk_flutter_set_keyboard_handler { show, kind in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView, view.engine == .flutter else { return }
                if show != 0 {
                    switch kind & 0xF {
                    case 1: view.keyboardType = .numbersAndPunctuation
                    case 2: view.keyboardType = .emailAddress
                    case 3: view.keyboardType = .URL
                    default: view.keyboardType = .default
                    }
                    view.isSecureTextEntry = kind & 0x20 != 0
                    view.returnKeyType = kind & 0x10 != 0 ? .default : .done
                    view.autocapitalizationType = kind & 0xF == 0 && kind & 0x20 == 0 ? .sentences : .none
                    view.openedByHand = false; if view.isFirstResponder { view.reloadInputViews() } else { view.becomeFirstResponder() }
                } else {
                    view.resignFirstResponder()
                }
            }
        }
        husk_flutter_set_close_handler {
            DispatchQueue.main.async { NotificationCenter.default.post(name: TLUnityUIView.appClosedItself, object: nil) }
        }
    }

    /// A Java app's views (Husk's framework): a focused text field asks for the keyboard with Android's EditorInfo input type and
    /// IME options; the clipboard is the iPhone's; sharing opens the share sheet.
    static func installJavaHandlers() {
        husk_java_set_bars_host { hidden in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView else { return }
                HuskLog.log("tl", "java: the app \(hidden != 0 ? "hid" : "showed") the system bars")
                view.onBarsHidden?(hidden != 0)
                // The host (ZC) reads bar-colors.json, not this callback: a runtime hide (a video
                // player going fullscreen) reached onBarsHidden, which nothing assigns, and stopped
                // there. Record the runtime state and write it out with the declared colors (1.0.35).
                TLUnityUIView.barRuntimeHidden = hidden != 0
                TLUnityUIView.writeBarColors()
            }
        }
        husk_java_set_host({ show, inputType, imeOptions in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView, view.engine == .java else { return }
                guard show != 0 else { view.resignFirstResponder(); return }
                let cls = inputType & 0xF, variation = inputType & 0xFF0
                switch cls {
                case 2: view.keyboardType = variation == 0x10 ? .numberPad : .decimalPad           // number (password: digits only)
                case 3: view.keyboardType = .phonePad
                case 4: view.keyboardType = .numbersAndPunctuation
                default: view.keyboardType = variation == 0x20 || variation == 0xD0 ? .emailAddress : variation == 0x10 ? .URL : .default
                }
                view.isSecureTextEntry = (cls == 1 && (variation == 0x80 || variation == 0xE0)) || (cls == 2 && variation == 0x10)
                let multiLine = cls == 1 && inputType & 0x20000 != 0
                switch imeOptions & 0xFF {
                case 2: view.returnKeyType = .go
                case 3: view.returnKeyType = .search
                case 4: view.returnKeyType = .send
                case 5: view.returnKeyType = .next
                default: view.returnKeyType = multiLine ? .default : .done
                }
                let caps = inputType & 0x7000
                view.autocapitalizationType = cls != 1 || view.isSecureTextEntry ? .none : caps & 0x1000 != 0 ? .allCharacters : caps & 0x2000 != 0 ? .words : caps & 0x4000 != 0 ? .sentences : .none
                view.autocorrectionType = cls == 1 && inputType & 0x8000 != 0 ? .yes : .no
                view.openedByHand = false; if view.isFirstResponder { view.reloadInputViews() } else { view.becomeFirstResponder() }
            }
        }, { text in
            guard let text else { return }
            let s = String(cString: text)
            DispatchQueue.main.async { UIPasteboard.general.string = s }
        }, {
            guard let s = UIPasteboard.general.string else { return nil }
            return strdup(s)
        }, { text in
            guard let text else { return }
            let s = String(cString: text)
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView else { return }
                let sheet = UIActivityViewController(activityItems: [s], applicationActivities: nil)
                sheet.popoverPresentationController?.sourceView = view
                sheet.popoverPresentationController?.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
                HuskTop.present(sheet)
            }
        }, { orientation in
            HuskLog.log("tl", "java: the app asks for orientation \(orientation)")
            DispatchQueue.main.async {
                TLUnityUIView.cocosView?.appAskedOrientation(Int(orientation))
            }
        })
        husk_java_set_bar_colors { statusColor, navColor, lightStatus, lightNav, statusVisible, navVisible, statusSet, navSet in
            // The app's system-bar colors for the host's immersive bars: a
            // JSON file beside launch.json (the host reads the guest's
            // Documents/ZCModules/ZCDroid/), rewritten on every change.
            // statusBarColorSet / navigationBarColorSet say whether the app
            // explicitly set each color; the sampled edge colors (filled in
            // by pollBarSample) cover the bars it did not (1.0.18).
            TLUnityUIView.barDeclared = [
                "statusBarColor": String(format: "#%08X", UInt32(bitPattern: statusColor)),
                "navigationBarColor": String(format: "#%08X", UInt32(bitPattern: navColor)),
                "lightStatusBars": lightStatus != 0,
                "lightNavigationBars": lightNav != 0,
                "statusBarVisible": statusVisible != 0,
                "navigationBarVisible": navVisible != 0,
                "statusBarColorSet": statusSet != 0,
                "navigationBarColorSet": navSet != 0,
            ]
            HuskLog.log("tl", "bar colors status=\(TLUnityUIView.barDeclared!["statusBarColor"]!) nav=\(TLUnityUIView.barDeclared!["navigationBarColor"]!) statusSet=\(statusSet != 0) navSet=\(navSet != 0) lightStatus=\(lightStatus != 0) lightNav=\(lightNav != 0) statusVisible=\(statusVisible != 0) navVisible=\(navVisible != 0)")
            TLUnityUIView.writeBarColors()
        }
        husk_java_set_document_picker { mimeTypes, multiple in
            let types = TLUnityUIView.contentTypes(mimeTypes.map { String(cString: $0) } ?? "*/*")
            DispatchQueue.main.async {
                HuskFilePicker.present(types: types, multiple: multiple != 0, asCopy: true, onPick: { urls in
                    // copies in a folder of their own: the app reads them by path, long after the picker's access ends
                    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("picked/\(UUID().uuidString)", isDirectory: true)
                    try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                    var paths: [String] = []
                    for url in urls {
                        let scoped = url.startAccessingSecurityScopedResource()
                        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                        let dest = dir.appendingPathComponent(url.lastPathComponent)
                        do { try FileManager.default.copyItem(at: url, to: dest); paths.append(dest.path) }
                        catch { HuskLog.log("tl", "java: could not copy the picked \(url.lastPathComponent): \(error.localizedDescription)") }
                    }
                    TLUnityUIView.answerDocumentPicker(paths)
                }, onCancel: { TLUnityUIView.answerDocumentPicker([]) })
            }
        }
    }

    /// The picker's answer to the Java app (no paths: it was cancelled).
    private static func answerDocumentPicker(_ paths: [String]) {
        let c = paths.map { strdup($0) }
        defer { c.forEach { free($0) } }
        var ptrs = c.map { UnsafePointer<CChar>($0) }
        ptrs.withUnsafeMutableBufferPointer { husk_java_documents_picked($0.baseAddress, Int32(paths.count)) }
    }

    /// The document types for an intent's MIME types ("image/*,application/pdf"); anything unknown opens the picker to all files.
    private static func contentTypes(_ mimeTypes: String) -> [UTType] {
        var types: [UTType] = []
        for m in mimeTypes.split(separator: ",").map({ $0.trimmingCharacters(in: .whitespaces).lowercased() }) {
            switch m {
            case "*/*", "": return [.item]
            case "image/*": types.append(.image)
            case "video/*": types.append(.movie)
            case "audio/*": types.append(.audio)
            case "text/*": types.append(.text)
            case "application/*": types.append(.data)
            default:
                guard let t = UTType(mimeType: m) else { return [.item] }
                types.append(t)
            }
        }
        return types.isEmpty ? [.item] : types
    }

    /// The app's declared system-bar colors (its last report) and the rendered
    /// frame's sampled edge colors, merged into bar-colors.json for the host's
    /// immersive bars (1.0.18): on the host, an explicitly set color wins and
    /// the sampled edge color fills in for a bar the app set no color for.
    private static var barDeclared: [String: Any]?
    private static var barSampledTop: UInt32?
    private static var barSampledBottom: UInt32?
    private static var barSampleSeq: UInt = 0
    /// The app's runtime bar state (WindowInsetsController.hide/show through setBarsHidden):
    /// nil until the app first reports it. Merged over the declared visibility at write time --
    /// a runtime hide wins while it lasts, a runtime show hands visibility back to the
    /// declaration (a FLAG_FULLSCREEN window stays hidden) (1.0.35).
    private static var barRuntimeHidden: Bool?

    private static func writeBarColors() {
        guard barDeclared != nil || barRuntimeHidden != nil else { return }
        var payload = barDeclared ?? [:]
        if let hidden = barRuntimeHidden {
            payload["barsHidden"] = hidden
            if hidden {
                payload["statusBarVisible"] = false
                payload["navigationBarVisible"] = false
            } else if barDeclared == nil {
                payload["statusBarVisible"] = true
                payload["navigationBarVisible"] = true
            }
        }
        if let t = barSampledTop { payload["sampledTopColor"] = String(format: "#%08X", t) }
        if let b = barSampledBottom { payload["sampledBottomColor"] = String(format: "#%08X", b) }
        payload["updatedAt"] = ISO8601DateFormatter().string(from: Date())
        // Compatibility (1.0.28): additive contract fields so the host can
        // tell which bar-colors shape it is reading. Older hosts ignore
        // unknown keys; a host that needs a field an older core never
        // wrote treats its absence as "not reported", never as a color.
        payload["contractVersion"] = 1
        payload["coreVersion"] = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
        DispatchQueue.global(qos: .utility).async {
            let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("ZCModules/ZCDroid", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            if let data = try? JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys]) {
                try? data.write(to: dir.appendingPathComponent("bar-colors.json"), options: .atomic)
            }
        }
    }

    /// Pick up a fresh edge-color sample (the core samples the frame at swap
    /// time, at most twice a second); rewrite bar-colors.json only when a
    /// sampled color changed materially (a channel moved by more than 8).
    static func pollBarSample() {
        var top: Int32 = 0, bottom: Int32 = 0, seq: UInt = 0
        guard husk_bar_sample(&top, &bottom, &seq) != 0, seq != barSampleSeq else { return }
        barSampleSeq = seq
        let t = UInt32(bitPattern: top), b = UInt32(bitPattern: bottom)
        func material(_ old: UInt32?, _ new: UInt32) -> Bool {
            guard let old else { return true }
            for shift in [16, 8, 0] where abs(Int((old >> shift) & 0xFF) - Int((new >> shift) & 0xFF)) > 8 { return true }
            return false
        }
        guard material(barSampledTop, t) || material(barSampledBottom, b) else { return }
        barSampledTop = t; barSampledBottom = b
        HuskLog.log("tl", String(format: "bar colors sampled top=#%08X bottom=#%08X", t, b))
        writeBarColors()
    }

    /// A Flutter app closed itself (back on its first screen): whatever shows it closes.
    static let appClosedItself = Notification.Name("husk.tl.appClosedItself")
    /// The current translation-layer session was stopped so another app can start.
    static let huskStopPlaying = Notification.Name("husk.stopPlaying")

    /// The game's own requests, from its GL thread: 0 toggles, 1 shows, 2 hides.
    static func installKeyboardHandler() {
        // A link in the game (terms of use, the social buttons) opens in the browser.
        husk_cocos_set_open_url_handler { url in
            guard let url, let link = URL(string: String(cString: url)) else { return }
            DispatchQueue.main.async { UIApplication.shared.open(link) }
        }
        husk_cocos_set_keyboard_handler { action in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView else { return }
                let show = action == 1 || (action == 0 && !view.isFirstResponder)
                if show {
                    // Start the strip from what the game's field already holds, so editing a name shows the whole name.
                    husk_cocos_request_text { text in
                        let seed = text.map { String(cString: $0) } ?? ""
                        DispatchQueue.main.async { TLUnityUIView.cocosView?.setTyped(seed) }
                    }
                    view.becomeFirstResponder()
                } else {
                    view.resignFirstResponder()
                }
            }
        }
    }

    /// A GameActivity game's requests (Minecraft's text fields, through GameTextInput): 1 shows the keyboard, 2 hides it.
    static func installGameActivityKeyboardHandler() {
        husk_ga_set_keyboard_handler { action in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView else { return }
                if action == 1 {
                    var buf = [CChar](repeating: 0, count: 16384)
                    husk_ga_text(&buf, UInt(buf.count))
                    view.setTyped(String(cString: buf))
                    view.openedByHand = false
                    view.becomeFirstResponder()
                } else {
                    view.resignFirstResponder()
                }
            }
        }
    }

    /// Whether the Unity field that asked for the keyboard takes new lines (Return types one instead of finishing).
    private var unityMultiline = false

    /// A Unity game's requests (TouchScreenKeyboard.Open from an InputField, on its own thread): 1 shows the keyboard, 2 hides it.
    static func installUnityKeyboardHandler() {
        husk_unity_set_keyboard_handler { action, kind in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView, view.engine == .unity else { return }
                if action == 1 {
                    // TouchScreenKeyboardType
                    switch kind & 0xFF {
                    case 2: view.keyboardType = .numbersAndPunctuation
                    case 3: view.keyboardType = .URL
                    case 4: view.keyboardType = .numberPad
                    case 5: view.keyboardType = .phonePad
                    case 6: view.keyboardType = .namePhonePad
                    case 7: view.keyboardType = .emailAddress
                    case 8: view.keyboardType = .twitter
                    case 9: view.keyboardType = .webSearch
                    case 10: view.keyboardType = .decimalPad
                    case 1: view.keyboardType = .asciiCapable
                    default: view.keyboardType = .default
                    }
                    view.isSecureTextEntry = kind & 0x100 != 0
                    view.unityMultiline = kind & 0x200 != 0
                    var buf = [CChar](repeating: 0, count: 4096)
                    husk_unity_text(&buf, UInt(buf.count))
                    view.setTyped(view.isSecureTextEntry ? "" : String(cString: buf))
                    view.openedByHand = false; if view.isFirstResponder { view.reloadInputViews() } else { view.becomeFirstResponder() }
                } else {
                    view.resignFirstResponder()
                }
            }
        }
    }

    override func resignFirstResponder() -> Bool {
        openedByHand = false
        // Put away without Done (the game hid it, or the view went): the field is dismissed, as the dialog's back button does.
        if engine == .unity { husk_unity_finish_text(0) }
        return super.resignFirstResponder()
    }

    /// An SDL game's requests (SDL_StartTextInput / SDL_StopTextInput, from its main thread): 1 shows the keyboard, 2 hides it.
    static func installSDLKeyboardHandler() {
        husk_sdl_set_keyboard_handler { action in
            DispatchQueue.main.async {
                guard let view = TLUnityUIView.cocosView else { return }
                if action == 1 { view.openedByHand = false; view.setTyped(""); view.becomeFirstResponder() } else { view.resignFirstResponder() }
            }
        }
    }

    // MARK: touch

    private func id(for touch: UITouch) -> Int32 {
        let key = ObjectIdentifier(touch)
        if let existing = pointers[key] { return existing }
        var next: Int32 = 0
        while pointers.values.contains(next) { next += 1 }
        pointers[key] = next
        return next
    }

    /// A window-space point as surface pixels, through the current
    /// presentation. Rotated modes swap the axes (the surface's top edge
    /// lies on the window's right or left edge); letterboxed touches clamp
    /// into the surface rect.
    private func surfacePoint(_ p: CGPoint) -> (x: CGFloat, y: CGFloat) {
        let k = contentScaleFactor
        switch presentationMode {
        case .rotatedTopRight:
            return (p.y * k, (bounds.width - p.x) * k)
        case .rotatedTopLeft:
            return ((bounds.height - p.y) * k, p.x * k)
        case .letterboxed, .stretchedFill:
            // Rect-proportional on both axes: exact under aspect-fit and
            // under the stretch-fill fallback alike.
            let r = presentationRect
            guard r.width > 0, r.height > 0 else { return (0, 0) }
            let cx = min(max(p.x, r.minX), r.maxX)
            let cy = min(max(p.y, r.minY), r.maxY)
            return ((cx - r.minX) / r.width * CGFloat(presentationSurface.w),
                    (cy - r.minY) / r.height * CGFloat(presentationSurface.h))
        case .upright:
            // Rect-proportional (1.0.32): the scene-rotated presentation
            // draws upright into a transposed rect; touches and drawing
            // share the view's local space, so the rect mapping is exact
            // there too and reduces to p*k when the rect is the bounds.
            let r = presentationRect
            guard r.width > 0, r.height > 0 else { return (p.x * k, p.y * k) }
            return ((p.x - r.minX) / r.width * CGFloat(presentationSurface.w),
                    (p.y - r.minY) / r.height * CGFloat(presentationSurface.h))
        }
    }

    private func send(_ touches: Set<UITouch>, phase: Int32) {
        for t in touches {
            let p = t.location(in: self)
            let s = surfacePoint(p)
            let pid = id(for: t)
            husk_unity_touch(phase, pid, Float(s.x), Float(s.y))
            if phase == 2 || phase == 3 { pointers[ObjectIdentifier(t)] = nil }
        }
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?)     { send(touches, phase: 0) }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?)     { send(touches, phase: 1) }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?)     { send(touches, phase: 2) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        // A cancel is a cancel (1.0.32): sent as UP (phase 2) it left
        // the other pointers of a multi-touch gesture down in the
        // Java pointer table, so the next tap arrived as
        // POINTER_DOWN with no DOWN before it and every tap after a
        // rotation-cancel was dead until the app reopened. Phase 3
        // clears the whole gesture on the Java side.
        send(touches, phase: 3)
        pointers.removeAll()
    }
}

struct TLUnityScreen: UIViewRepresentable {
    let apk: String
    var extraApks: [String] = []
    let dataDir: String
    /// The /sdcard shared root resolved for this launch (1.0.41).
    var sharedStorage: String = TranslationLayer.sharedStorage.path
    var engine: TLNativeEngine = .unity
    var portrait = false
    var scale: CGFloat = 2
    /// ZC Droid runs inside a ZC window: no notch or home indicator insets.
    var windowed = false
    /// The edge-swipe Back: removed in 1.0.8; launch.json's `edgeBack` is ignored.
    var edgeBack = false
    /// ZC's launch.json `locale` / `appearance`; absent: the phone's own.
    var locale: String?
    var appearance: String?
    var onStats: ((String) -> Void)? = nil
    var onThreeFingerTap: (() -> Void)? = nil
    /// One view per game for the life of the process. The engine's GPU surface belongs to this view's layer and an
    /// engine cannot be started twice, so coming back to the game must show the same layer, not a new one.
    private static var shared: [String: TLUnityUIView] = [:]

    /// The game's one view, made the first time it is asked for.
    static func view(apk: String, extraApks: [String], dataDir: String, sharedStorage: String = TranslationLayer.sharedStorage.path, engine: TLNativeEngine, portrait: Bool, scale: CGFloat) -> TLUnityUIView {
        if let view = shared[apk] { return view }
        let view = TLUnityUIView(apk: apk, extraApks: extraApks, dataDir: dataDir, sharedStorage: sharedStorage, engine: engine, portrait: portrait, scale: scale)
        shared[apk] = view
        return view
    }

    func makeUIView(context: Context) -> TLUnityUIView {
        if let view = Self.shared[apk] {
            view.windowed = windowed
            view.edgeBackEnabled = edgeBack
            view.localeTag = locale
            view.appearanceOverride = appearance
            view.transform = .identity
            view.onStats = onStats; view.onThreeFingerTap = onThreeFingerTap; return view
        }
        let view = TLUnityUIView(apk: apk, extraApks: extraApks, dataDir: dataDir, sharedStorage: sharedStorage, engine: engine, portrait: portrait, scale: scale)
        view.windowed = windowed
        view.edgeBackEnabled = edgeBack
        view.localeTag = locale
        view.appearanceOverride = appearance
        view.onStats = onStats
        view.onThreeFingerTap = onThreeFingerTap
        Self.shared[apk] = view
        return view
    }
    func updateUIView(_ view: TLUnityUIView, context: Context) { view.windowed = windowed; view.edgeBackEnabled = edgeBack; view.localeTag = locale; view.appearanceOverride = appearance; view.onStats = onStats; view.onThreeFingerTap = onThreeFingerTap }
}

/// The EGL swap watchdog's host callback (husk-tl-egl.c): steps 1-2 nudge
/// the layer, step 3 declares present failure, step 0 reports recovery.
/// Runs on the watchdog thread; everything here hops to the main queue.
private let eglPresentRecoveryCallback: @convention(c) (Int32, UInt, Double) -> Void = { step, swapNo, blocked in
    DispatchQueue.main.async {
        TLUnityUIView.recoveryView?.presentRecovery(step: step, swapNo: swapNo, blocked: blocked)
        Task { @MainActor in TLUnityModel.active?.presentRecovery(step: step, swapNo: swapNo, blocked: blocked) }
    }
}

/// Polls the runtime for the status line and its log, ten times a second at most.
@MainActor
final class TLUnityModel: ObservableObject {
    /// The live model, for the present-recovery callback (one app per process).
    nonisolated(unsafe) static weak var active: TLUnityModel?
    @Published var state: Int32 = 0
    @Published var frames: UInt = 0
    /// A frame with actual content has been presented (1.0.29): the run
    /// view's loading overlay lifts on this instead of leaving the user
    /// staring at a black surface while the app initialises.
    @Published var firstFrame = false
    @Published var logText = ""
    /// A swap is blocked in ANGLE and recovery is walking its ladder: the
    /// run view shows a "recovering" pill instead of silent black.
    @Published var presentStalled = false
    /// Recovery exhausted: the run view shows the failure, then the core
    /// exits cleanly (retryable) so the window can be reopened.
    @Published var presentFailed = false
    private var timer: Timer?
    private var ticks = 0
    private var lastFrames: UInt = 0
    private var lastAdvance = Date()
    private var launchAt = Date()
    private var firstFrameDumped = false
    private var idleLogged = false
    private var framesAtFailure: UInt = 0
    private var exitWork: DispatchWorkItem?

    func start() {
        TLUnityModel.active = self
        launchAt = Date()
        lastAdvance = Date()
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.poll() }
        }
    }

    func stop() { timer?.invalidate(); timer = nil; exitWork?.cancel() }

    /// Present recovery, model side: steps 1-2 raise the recovering pill,
    /// step 3 declares failure and schedules the clean exit, step 0 (or
    /// frames advancing again) cancels it.
    func presentRecovery(step: Int32, swapNo: UInt, blocked: Double) {
        switch step {
        case 1, 2:
            presentStalled = true
        case 3:
            presentStalled = true
            presentFailed = true
            framesAtFailure = frames
            HuskLog.log("surface", "present failure declared (swap #\(swapNo) blocked \(String(format: "%.1f", blocked))s, frames=\(frames)); showing the failure and exiting cleanly in 2s -- reopen the window to retry")
            exitWork?.cancel()
            let work = DispatchWorkItem { [weak self] in
                guard let self, self.presentFailed else { return }
                HuskLog.markCleanExit("present-stalled")
                Darwin._exit(0)
            }
            exitWork = work
            DispatchQueue.main.asyncAfter(deadline: .now() + 2, execute: work)
        default:
            presentStalled = false
            if presentFailed {
                presentFailed = false
                exitWork?.cancel()
                HuskLog.log("surface", "present recovered after failure was declared; exit cancelled")
            }
        }
    }

    private func poll() {
        ticks += 1
        state = husk_unity_state()
        frames = husk_unity_frames()
        if !firstFrame, husk_unity_first_frame() != 0 {
            firstFrame = true
            HuskLog.bootStage("first-frame")
        }
        // Overlay fallback (1.0.30): swaps are completing -- something is
        // presenting -- but the native content signal never fired (a
        // present path the content check does not know). Lift the
        // loading overlay rather than masking a live app forever; the
        // 45 s no-frame watchdog below still owns the truly wedged case
        // (completed <= 1).
        if !firstFrame, state == Int32(HUSK_UNITY_RUNNING),
           Date().timeIntervalSince(launchAt) > 8, tl_egl_swap_completed() >= 3 {
            firstFrame = true
            HuskLog.log("surface", "first-frame fallback: swaps completing (completed=\(tl_egl_swap_completed())) without a content signal; lifting the loading overlay")
        }
        if frames != lastFrames {
            lastFrames = frames
            lastAdvance = Date()
            firstFrameDumped = false
            idleLogged = false
            if presentFailed {
                presentFailed = false
                presentStalled = false
                exitWork?.cancel()
                HuskLog.log("surface", "frames advancing again after present failure (frames=\(frames)); exit cancelled")
            } else if presentStalled {
                presentStalled = false
            }
        }
        if state == Int32(HUSK_UNITY_RUNNING) {
            let stalledFor = Date().timeIntervalSince(lastAdvance)
            let inflightMs = tl_egl_swap_inflight_ms()
            // A swap in flight for seconds is a present stall, not an idle
            // app: raise the recovering pill (the C watchdog drives the
            // ladder; this only mirrors it into the UI).
            if stalledFor > 6, inflightMs > 2000 { presentStalled = true }
            // First-frame watchdog: no frame 15 s after launch gets one
            // conclusive dump (swap counters say whether presents were
            // attempted, completed, skipped, or are blocked right now).
            if frames == 0, Date().timeIntervalSince(launchAt) > 15, !firstFrameDumped {
                firstFrameDumped = true
                HuskLog.log("surface", "first-frame stall dump: frames=0 attempts=\(tl_egl_swap_attempts()) completed=\(tl_egl_swap_completed()) skipped=\(tl_egl_swap_skipped()) inflightMs=\(inflightMs) presentFailed=\(tl_egl_present_failed()) jitHeld=\(husk_ios_jit_mapping_held())")
            }
            // No first frame in 45 s and nothing beyond the initial clear
            // ever presented: the engine is wedged before its render loop
            // (guest init deadlock, a loader wait). Declare startup
            // failure and exit cleanly (retryable) -- the alternative is
            // the silent black screen this line exists to kill. Swaps in
            // flight or repeatedly skipped (layer not presentable) are
            // the present path's business, not this one's; the initial
            // clear swap (1.0.29) completes once and must not mask a
            // wedge, hence completed <= 1 rather than attempts == 0.
            // A 32-bit guest still executing in the interpreter (a game
            // preloading assets inside nativeInit) is alive, not wedged:
            // its progress tick defers the verdict until 45 s after the
            // last tick, capped at 180 s from launch (the JNI budget).
            let a32Tick = tl_a32_progress_ms()
            let a32Alive = a32Tick > 0 && Date().timeIntervalSince(launchAt) < 180
                && (ProcessInfo.processInfo.systemUptime * 1000 - Double(a32Tick)) < 45000
            if frames == 0, !firstFrame, Date().timeIntervalSince(launchAt) > 45,
               tl_egl_swap_completed() <= 1, inflightMs == 0, !presentFailed, !a32Alive {
                presentFailed = true
                HuskLog.log("surface", "startup failure: no first frame in 45s and no swap attempted (jitHeld=\(husk_ios_jit_mapping_held())); exiting cleanly in 2s")
                framesAtFailure = frames
                let work = DispatchWorkItem {
                    HuskLog.markCleanExit("no-first-frame")
                    Darwin._exit(0)
                }
                exitWork = work
                DispatchQueue.main.asyncAfter(deadline: .now() + 2, execute: work)
            }
            // Frames stopped with no swap in flight is a static app waiting
            // for input, not a stall: say so once, never kill for it.
            if frames > 0, stalledFor > 30, inflightMs == 0, !idleLogged {
                idleLogged = true
                HuskLog.log("surface", "frames idle at \(frames) for \(Int(stalledFor))s (no swap in flight; static app or waiting for input)")
            }
        }
        if ticks % 4 == 0, let c = husk_tl_attempt_log() {
            let text = String(cString: c)
            free(c)
            if text != logText { logText = text }
        }
    }

    var statusText: String {
        switch state {
        case Int32(HUSK_UNITY_STARTING): return "Loading the engine…"
        case Int32(HUSK_UNITY_RUNNING):  return "Running"
        case Int32(HUSK_UNITY_FAILED):   return "Could not start — see the log"
        case Int32(HUSK_UNITY_ENDED):    return "The game exited"
        default:                         return "Starting"
        }
    }

    var subStatusText: String {
        switch state {
        case Int32(HUSK_UNITY_RUNNING): return "\(frames) frame(s) drawn · native runtime"
        case Int32(HUSK_UNITY_STARTING): return "Loading libraries and starting the engine"
        default: return "Native runtime"
        }
    }

    var statusColor: Color {
        switch state {
        case Int32(HUSK_UNITY_RUNNING):  return Color.green
        case Int32(HUSK_UNITY_FAILED):   return .red
        case Int32(HUSK_UNITY_ENDED):    return .orange
        default:                         return Color.blue
        }
    }
}

/// A cocos2d-x game's screen (Geometry Dash). These are landscape games: the app turns to landscape while this is up and
/// back afterwards, the game takes the whole screen, and a thin bar above it carries what the other runners show -- the
/// status, the frames per second and the time a frame takes -- and, with developer info on, the log beside the game.
