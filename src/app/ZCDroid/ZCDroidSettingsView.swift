/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * The core's built-in settings page (1.0.29), opened by the host with
 * launch mode "settings": app management over the staged APKs (list,
 * clear data, uninstall), the font-size setting, and core version
 * info. Everything reads and writes the core's own Documents state
 * (ZCModules/ZCDroid/Apps/<pkg>/ and settings.json) -- no engine, no
 * JIT, no extra weight. App data itself sits at Data/Android/<pkg>
 * since ZC 2.0.0.57 (core 1.0.36): sizes, clear-data and uninstall
 * cover that folder and the pre-.57 in-container one alike, so a
 * not-yet-migrated app is managed exactly where its data still is.
 */
import SwiftUI

/// The core's own settings, persisted beside its other state.
enum ZCDroidSettingsStore {
    private static var url: URL {
        ZCDroidModel.documents.appendingPathComponent("ZCModules/ZCDroid/settings.json")
    }

    static var fontScale: Double? {
        guard let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        return (obj["fontScale"] as? NSNumber)?.doubleValue
    }

    static func setFontScale(_ value: Double) {
        var obj: [String: Any] = [:]
        if let data = try? Data(contentsOf: url),
           let existing = try? JSONSerialization.jsonObject(with: data) as? [String: Any] { obj = existing }
        obj["fontScale"] = value
        if let data = try? JSONSerialization.data(withJSONObject: obj) {
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
        }
        HuskLog.log("settings", "fontScale=\(value) saved")
    }
}

struct ZCDroidInstalledApp: Identifiable {
    let package: String
    let apkSize: Int64
    let dataSize: Int64
    let installedAt: Date?
    let icon: UIImage?
    var id: String { package }
    var totalSize: Int64 { apkSize + dataSize }
}

struct ZCDroidSettingsView: View {
    @ObservedObject var model: ZCDroidModel
    @State private var apps: [ZCDroidInstalledApp] = []
    @State private var shellDirs: [String: URL] = [:]
    @State private var fontScale: Double = ZCDroidSettingsStore.fontScale ?? 1.0
    @State private var toast: String?

    private static let fontSteps: [(label: String, value: Double)] = [
        ("小", 0.85), ("标准", 1.0), ("大", 1.15), ("特大", 1.3),
    ]

    var body: some View {
        NavigationView {
            List {
                Section("应用管理") {
                    if apps.isEmpty {
                        Text("暂无已装应用").foregroundStyle(.secondary)
                    }
                    ForEach(apps) { app in
                        appRow(app)
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                Button(role: .destructive) { uninstall(app) } label: {
                                    Label("卸载", systemImage: "trash")
                                }
                                Button { clearData(app) } label: {
                                    Label("清除数据", systemImage: "eraser")
                                }
                                .tint(.orange)
                            }
                    }
                }
                Section("显示") {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("字体大小")
                        Picker("字体大小", selection: $fontScale) {
                            ForEach(Self.fontSteps, id: \.value) { step in
                                Text(step.label).tag(step.value)
                            }
                        }
                        .pickerStyle(.segmented)
                        Text("预览文字 Preview 123")
                            .font(.system(size: 17 * fontScale))
                            .foregroundStyle(.secondary)
                        Text("下次打开应用时生效。")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                }
                Section("关于") {
                    infoRow("核心版本", "\(coreVersion) (\(coreBuild))")
                    infoRow("启动契约", "\(contractVersion)")
                    infoRow("最低宿主版本", minHostVersion)
                    infoRow("已装应用", "\(apps.count)")
                }
            }
            .navigationTitle("安卓设置")
            .navigationBarItems(trailing: Button("完成") {
                HuskLog.markCleanExit("settings-close")
                Darwin._exit(0)
            })
        }
        .onAppear { reloadApps() }
        .onChange(of: fontScale) { value in ZCDroidSettingsStore.setFontScale(value) }
        .overlay(alignment: .bottom) {
            if let toast {
                Text(toast)
                    .font(.subheadline)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.black.opacity(0.75), in: Capsule())
                    .foregroundStyle(.white)
                    .padding(.bottom, 20)
                    .transition(.opacity)
            }
        }
    }

    private func infoRow(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title)
            Spacer()
            Text(value).foregroundStyle(.secondary)
        }
    }

    private func appRow(_ app: ZCDroidInstalledApp) -> some View {
        HStack(spacing: 12) {
            if let icon = app.icon {
                Image(uiImage: icon)
                    .resizable()
                    .frame(width: 40, height: 40)
                    .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
            } else {
                Image(systemName: "app")
                    .font(.system(size: 28))
                    .frame(width: 40, height: 40)
                    .foregroundStyle(.green)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(app.package).font(.body).lineLimit(1)
                Text(detailLine(app)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .padding(.vertical, 2)
    }

    private func detailLine(_ app: ZCDroidInstalledApp) -> String {
        var parts = ["应用 \(Self.sizeText(app.apkSize))", "数据 \(Self.sizeText(app.dataSize))"]
        if let date = app.installedAt {
            parts.append(Self.dateFormatter.string(from: date))
        }
        return parts.joined(separator: " · ")
    }

    private static func sizeText(_ bytes: Int64) -> String {
        let mb = Double(bytes) / 1_000_000
        if mb >= 100 { return String(format: "%.0f MB", mb) }
        if mb >= 1 { return String(format: "%.1f MB", mb) }
        return String(format: "%.0f KB", Double(bytes) / 1000)
    }

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd"
        return f
    }()

    private var coreVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
    }
    private var coreBuild: String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "?"
    }
    private var contractVersion: Int {
        Bundle.main.infoDictionary?["ZCDroidContractVersion"] as? Int ?? 1
    }
    private var minHostVersion: String {
        Bundle.main.infoDictionary?["ZCDroidMinHostVersion"] as? String ?? "?"
    }

    // MARK: - Installed apps

    private var appsRoot: URL {
        ZCDroidModel.documents.appendingPathComponent("ZCModules/ZCDroid/Apps")
    }

    /// Every folder one package's data may sit in (1.0.39):
    /// Android/data/<pkg> (ZC 2.0.0.57+) and the pre-.57
    /// in-container Apps/<pkg>/data. Sizes sum both;
    /// clear-data removes both, so no layout leaves
    /// data behind.
    private func dataDirs(package: String) -> [URL] {
        [
            ZCDroidModel.androidDataDir(package: package),
            appsRoot.appendingPathComponent(package).appendingPathComponent("data"),
        ]
    }

    private func reloadApps() {
        let fm = FileManager.default
        // Installed apps live as shells in Android/Apps
        // since 1.0.39 (base.apk inside the shell; the
        // package reads from the shell's LCAppInfo.plist).
        // The pre-.57 Apps root still lists apps whose
        // first open hasn't migrated them yet. The new
        // root wins a package listed in both.
        var byPackage: [String: ZCDroidInstalledApp] = [:]
        var shellDirs: [String: URL] = [:]
        let shells = (try? fm.contentsOfDirectory(at: ZCDroidModel.androidAppsRoot, includingPropertiesForKeys: nil)) ?? []
        for shell in shells where shell.pathExtension == "app" {
            let apk = shell.appendingPathComponent("base.apk")
            guard fm.fileExists(atPath: apk.path) else { continue }
            let info = NSDictionary(contentsOf: shell.appendingPathComponent("LCAppInfo.plist"))
            guard let package = info?["apkPackage"] as? String, !package.isEmpty else { continue }
            let attrs = try? fm.attributesOfItem(atPath: apk.path)
            let icon = UIImage(contentsOfFile: shell.appendingPathComponent("LCAppHomeScreenIconLight.png").path)
            shellDirs[package] = shell
            byPackage[package] = ZCDroidInstalledApp(
                package: package,
                apkSize: (attrs?[.size] as? NSNumber)?.int64Value ?? 0,
                dataSize: dataDirs(package: package).reduce(0) { $0 + Self.directorySize($1) },
                installedAt: attrs?[.modificationDate] as? Date,
                icon: icon)
        }
        let kids = (try? fm.contentsOfDirectory(at: appsRoot, includingPropertiesForKeys: nil)) ?? []
        for dir in kids where byPackage[dir.lastPathComponent] == nil {
            let apk = dir.appendingPathComponent("base.apk")
            guard fm.fileExists(atPath: apk.path) else { continue }
            let attrs = try? fm.attributesOfItem(atPath: apk.path)
            let icon = UIImage(contentsOfFile: dir.appendingPathComponent("icon.png").path)
            byPackage[dir.lastPathComponent] = ZCDroidInstalledApp(
                package: dir.lastPathComponent,
                apkSize: (attrs?[.size] as? NSNumber)?.int64Value ?? 0,
                dataSize: dataDirs(package: dir.lastPathComponent).reduce(0) { $0 + Self.directorySize($1) },
                installedAt: attrs?[.modificationDate] as? Date,
                icon: icon)
        }
        self.shellDirs = shellDirs
        apps = byPackage.values.sorted { $0.package < $1.package }
    }

    private static func directorySize(_ url: URL) -> Int64 {
        let fm = FileManager.default
        guard let walker = fm.enumerator(at: url, includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        var total: Int64 = 0
        for case let file as URL in walker {
            total += Int64((try? file.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
        }
        return total
    }

    private func uninstall(_ app: ZCDroidInstalledApp) {
        let dir = appsRoot.appendingPathComponent(app.package)
        try? FileManager.default.removeItem(at: dir)
        // The shell in Android/Apps and the data in
        // Android/data/<pkg> (1.0.39) go with it: an
        // uninstall leaves no orphaned Android files
        // behind.
        if let shell = shellDirs[app.package] {
            try? FileManager.default.removeItem(at: shell)
        }
        try? FileManager.default.removeItem(at: ZCDroidModel.androidDataDir(package: app.package))
        ZCDroidModel.pruneScanCache(package: app.package)
        HuskLog.log("settings", "uninstalled \(app.package)")
        reloadApps()
        showToast("已卸载 \(app.package)")
    }

    private func clearData(_ app: ZCDroidInstalledApp) {
        // Both layouts (1.0.36), recreated empty: whichever
        // folder the next launch resolves, it starts clean
        // instead of resurrecting the copy left behind.
        for data in dataDirs(package: app.package) {
            try? FileManager.default.removeItem(at: data)
            try? FileManager.default.createDirectory(at: data, withIntermediateDirectories: true)
        }
        HuskLog.log("settings", "cleared data of \(app.package)")
        reloadApps()
        showToast("已清除 \(app.package) 的数据")
    }

    private func showToast(_ text: String) {
        withAnimation { toast = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.6) {
            withAnimation { toast = nil }
        }
    }
}
