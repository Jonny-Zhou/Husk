// SPDX-License-Identifier: GPL-2.0-or-later
// ZC Droid: minimal stand-ins for the Husk shell services TLUnityView.swift calls.
// Each keeps Husk's signature so the copied view code is unchanged; the behaviour is
// the smallest correct one for a core guest (ZC provides the real shell around it).
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Husk's JIT-less mode (JITLess.swift) converts libraries to signed dylibs ahead of
/// time. ZC Droid never does: ZCJIT pre-attaches a debugger to the guest process, so
/// executable memory comes from the JIT region claimed in ZCDroidApp. Preparing a
/// launch is therefore a no-op.
enum JITLess {
    static func prepareLaunch() {
        HuskLog.log("tl", "JIT-less: off in ZC Droid (ZCJIT pre-attaches; the JIT region is claimed at startup)")
    }
}

/// Geode (the Geometry Dash mod loader) is a Husk shell download; the core carries
/// none, so a cocos2d-x game launches without it.
enum GeodeSupport {
    static func files(appDir: String) -> (zip: String, launcher: String)? { nil }
}

/// Extra CJK fonts an app may draw with, in Documents/CJKFonts (Husk downloads
/// NotoSansCJK there on request; ZC or the user can drop font files in the same
/// place and the runtime picks them up through husk_native_set_extra_fonts).
enum CJKFonts {
    static var directory: URL {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("CJKFonts", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}

/// Which way the app may turn (Husk's HuskOrientation, HuskApp.swift): the device
/// orientation, except while a landscape game is on screen.
enum HuskOrientation {
    static var standard: UIInterfaceOrientationMask {
        UIDevice.current.userInterfaceIdiom == .pad ? .all : [.portrait, .landscapeLeft, .landscapeRight]
    }
    static var mask: UIInterfaceOrientationMask = standard

    /// Follow the host's orientation (1.0.9): ZC owns the guest scene's
    /// geometry, so the core never requests a turn of its own — requesting
    /// landscape while also rotating the surface made the two rotations
    /// stack when the phone turned. The mask stays the standard set and
    /// the surface presentation compensates any shape mismatch.
    @MainActor static func followHost() {
        mask = standard
        guard #available(iOS 16, *) else {
            UIViewController.attemptRotationToDeviceOrientation()
            return
        }
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            var vc = scene.keyWindow?.rootViewController
            while let v = vc { v.setNeedsUpdateOfSupportedInterfaceOrientations(); vc = v.presentedViewController }
        }
    }

    /// Allow only `new`, and turn the screen to it if it is not already there.
    /// A refusal (the window is still being presented) is retried a few times.
    @MainActor static func set(_ new: UIInterfaceOrientationMask, attempt: Int = 0) {
        mask = new
        guard #available(iOS 16, *) else {
            UIViewController.attemptRotationToDeviceOrientation()
            return
        }
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            var vc = scene.keyWindow?.rootViewController
            while let v = vc { v.setNeedsUpdateOfSupportedInterfaceOrientations(); vc = v.presentedViewController }
            scene.requestGeometryUpdate(.iOS(interfaceOrientations: new)) { error in
                HuskLog.log("ui", "orientation change refused (attempt \(attempt + 1)): \(error.localizedDescription)")
                guard attempt < 5 else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                    if mask == new { set(new, attempt: attempt + 1) }
                }
            }
        }
    }
}

/// The one place a UIKit popup is presented from (Husk's HuskTop, HuskFilePicker.swift,
/// without the springboard route host the core does not have): the front-most
/// controller of the key window, never one on its way out.
@MainActor
enum HuskTop {
    static func present(_ controller: UIViewController, animated: Bool = true) {
        guard let presenter = self.controller() else {
            HuskLog.log("ui", "nothing to present \(type(of: controller)) from")
            return
        }
        HuskLog.log("ui", "presenting \(type(of: controller)) from \(type(of: presenter))")
        presenter.present(controller, animated: animated)
    }

    static func controller() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let window = scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.flatMap(\.windows).first
        guard let window, let root = window.rootViewController else { return nil }
        var top: UIViewController = root
        while let presented = top.presentedViewController, !presented.isBeingDismissed {
            top = presented
        }
        return top
    }
}

/// The system's file picker, presented from UIKit (Husk's HuskFilePicker, unchanged
/// apart from the top-controller lookup above). A Java app's document intents land here.
@MainActor
enum HuskFilePicker {
    private static var live: Coordinator?

    static func present(types: [UTType] = [.item], multiple: Bool = true, asCopy: Bool = false,
                        onPick: @escaping ([URL]) -> Void, onFail: ((String) -> Void)? = nil,
                        onCancel: (() -> Void)? = nil) {
        if let previous = live {
            previous.replace()
            live = nil
            if let shown = previous.picker, shown.presentingViewController != nil {
                shown.dismiss(animated: false)
            }
        }
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: asCopy)
        picker.allowsMultipleSelection = multiple
        if #available(iOS 16.0, *) { picker.shouldShowFileExtensions = true }
        let coordinator = Coordinator(picker: picker, onPick: onPick, onCancel: onCancel)
        picker.delegate = coordinator
        live = coordinator
        guard HuskTop.controller() != nil else {
            live = nil
            onFail?("There is no screen to show the file picker on.")
            onCancel?()
            return
        }
        HuskTop.present(picker)
    }

    private static func clear(_ coordinator: Coordinator) {
        if live === coordinator { live = nil }
    }

    private final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPick: ([URL]) -> Void
        let onCancel: (() -> Void)?
        weak var picker: UIDocumentPickerViewController?
        private var finished = false
        init(picker: UIDocumentPickerViewController, onPick: @escaping ([URL]) -> Void, onCancel: (() -> Void)?) {
            self.picker = picker
            self.onPick = onPick
            self.onCancel = onCancel
        }

        func replace() {
            guard !finished else { return }
            finished = true
            onCancel?()
        }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            HuskLog.log("ui", "file picker: \(urls.count) picked: " + urls.map(\.lastPathComponent).joined(separator: ", "))
            finishPick(controller, urls)
        }

        /// iOS 14 and some later builds call only the singular method.
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentAt url: URL) {
            HuskLog.log("ui", "file picker: picked \(url.lastPathComponent)")
            finishPick(controller, [url])
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            HuskLog.log("ui", "file picker: cancelled")
            finishCancel()
        }

        private func finishPick(_ controller: UIDocumentPickerViewController, _ urls: [URL]) {
            guard !finished else { return }
            finished = true
            let pick = onPick
            let cancel = onCancel
            Self.afterPickerGone(controller) {
                HuskFilePicker.clear(self)
                if urls.isEmpty { cancel?(); return }
                pick(urls)
            }
        }

        private func finishCancel() {
            guard !finished else { return }
            finished = true
            HuskFilePicker.clear(self)
            onCancel?()
        }

        /// The system usually dismisses the picker itself. Dismiss only that controller, never its presenter.
        private static func afterPickerGone(_ controller: UIViewController, _ work: @escaping () -> Void) {
            let run = { DispatchQueue.main.async(execute: work) }
            if controller.presentingViewController != nil, !controller.isBeingDismissed {
                controller.dismiss(animated: true, completion: run)
            } else {
                run()
            }
        }
    }
}
