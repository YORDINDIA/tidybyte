import Foundation

public enum SlaneTool: String, CaseIterable, Identifiable, Equatable, Sendable {
    case systemData
    case cloudCleanup
    case maintenance
    case updates
    case extensions
    case security
    case malwareRemoval
    case privacy
    case shredder

    public var id: String { rawValue }

    public var titleKey: String {
        switch self {
        case .systemData: L10n.key("System Data")
        case .cloudCleanup: L10n.key("Cloud Cleanup")
        case .maintenance: L10n.key("Maintenance")
        case .updates: L10n.key("Updates")
        case .extensions: L10n.key("Extensions")
        case .security: L10n.key("Security")
        case .malwareRemoval: L10n.key("Malware Removal")
        case .privacy: L10n.key("Privacy")
        case .shredder: L10n.key("Shredder")
        }
    }

    public var title: String {
        L10n.string(titleKey)
    }

    public var icon: String {
        switch self {
        case .systemData: "chart.bar.xaxis"
        case .cloudCleanup: "icloud"
        case .maintenance: "wrench.and.screwdriver"
        case .updates: "arrow.down.circle"
        case .extensions: "puzzlepiece.extension"
        case .security: "checkmark.shield"
        case .malwareRemoval: "ladybug"
        case .privacy: "hand.raised"
        case .shredder: "flame"
        }
    }

    public var scanMode: ScanMode? {
        switch self {
        case .systemData: .deepSystem
        case .cloudCleanup: .cloudStorage
        case .privacy: .browsers
        case .maintenance, .updates, .extensions, .security, .malwareRemoval, .shredder: nil
        }
    }
}

public enum SlaneToolItemState: String, Sendable {
    case safe
    case review
    case enabled
    case unavailable
    case information
}

public struct SlaneToolItem: Identifiable, Sendable {
    public let id: String
    public let title: String
    public let detail: String
    public let value: String?
    public let state: SlaneToolItemState
    public let url: URL?

    public init(
        id: String,
        title: String,
        detail: String,
        value: String? = nil,
        state: SlaneToolItemState = .information,
        url: URL? = nil
    ) {
        self.id = id
        self.title = title
        self.detail = detail
        self.value = value
        self.state = state
        self.url = url
    }
}

public struct SlaneToolReport: Sendable {
    public let tool: SlaneTool
    public let generatedAt: Date
    public let summary: String
    public let items: [SlaneToolItem]

    public init(tool: SlaneTool, summary: String, items: [SlaneToolItem]) {
        self.tool = tool
        self.generatedAt = Date()
        self.summary = summary
        self.items = items
    }
}

public enum MaintenanceCommand: String, CaseIterable, Identifiable, Sendable {
    case flushDNS
    case reindexSpotlight

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .flushDNS: String(localized: "Flush DNS cache")
        case .reindexSpotlight: String(localized: "Reindex Spotlight")
        }
    }
}

public struct MaintenanceResult: Sendable {
    public let command: MaintenanceCommand
    public let succeeded: Bool
    public let message: String
}

private struct SystemDataLocation {
    let title: String
    let detail: String
    let url: URL
    let state: SlaneToolItemState
}

private struct SecurityCheck {
    let title: String
    let command: URL
    let arguments: [String]
}

public actor SlaneToolService {
    private let fileManager: FileManager
    private let home: URL

    public init(fileManager: FileManager = .default, home: URL = PathSafetyPolicy.realHomeDirectory) {
        self.fileManager = fileManager
        self.home = home
    }

    public func report(for tool: SlaneTool) async -> SlaneToolReport {
        switch tool {
        case .systemData: systemDataReport()
        case .cloudCleanup: cloudReport()
        case .maintenance: maintenanceReport()
        case .updates: await updatesReport()
        case .extensions: extensionsReport()
        case .security: await securityReport()
        case .malwareRemoval: await malwareReport()
        case .privacy: privacyReport()
        case .shredder: shredderReport()
        }
    }

    public func run(_ command: MaintenanceCommand) async -> MaintenanceResult {
        switch command {
        case .flushDNS:
            let first = await ProcessRunner.run(
                URL(fileURLWithPath: "/usr/bin/dscacheutil"),
                arguments: ["-flushcache"],
                timeout: 15
            )
            let second = await ProcessRunner.run(
                URL(fileURLWithPath: "/usr/bin/killall"),
                arguments: ["-HUP", "mDNSResponder"],
                timeout: 15
            )
            let succeeded = first.exitCode == 0 && second.exitCode == 0
            return MaintenanceResult(
                command: command,
                succeeded: succeeded,
                message: succeeded
                    ? String(localized: "DNS cache flushed.")
                    : String(localized: "macOS could not flush the DNS cache.")
            )
        case .reindexSpotlight:
            let result = await ProcessRunner.run(
                URL(fileURLWithPath: "/usr/bin/mdutil"),
                arguments: ["-E", "/"],
                timeout: 60
            )
            return MaintenanceResult(
                command: command,
                succeeded: result.exitCode == 0,
                message: result.exitCode == 0
                    ? String(localized: "Spotlight reindex started.")
                    : String(localized: "macOS could not start a Spotlight reindex.")
            )
        }
    }

    public func removePermanently(urls: [URL]) -> String {
        // shortcut: APFS flash storage cannot guarantee forensic erasure, use a platform erase API when one is available.
        let policy = PathSafetyPolicy()
        var removed = 0
        for url in urls {
            let isDirectory = (try? url.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true
            guard url.isFileURL,
                  policy.decide(target: url, isDirectory: isDirectory, descendants: isDirectory) == .allow,
                  fileManager.fileExists(atPath: url.path) else { continue }
            do {
                try fileManager.removeItem(at: url)
                removed += 1
            } catch {
                continue
            }
        }
        return removed == 1
            ? String(localized: "1 item permanently removed.")
            : String(localized: "\(removed) items permanently removed.")
    }
}

private extension SlaneToolService {
    private func systemDataReport() -> SlaneToolReport {
        let locations = [
            SystemDataLocation(
                title: String(localized: "Local snapshots"),
                detail: String(localized: "Time Machine snapshots retained on this Mac."),
                url: URL(fileURLWithPath: "/.com.apple.TimeMachine.localsnapshots"),
                state: .review
            ),
            SystemDataLocation(
                title: "Application Support",
                detail: String(localized: "Application data that can remain after an app is removed."),
                url: home.appendingPathComponent("Library/Application Support", isDirectory: true),
                state: .review
            ),
            SystemDataLocation(
                title: String(localized: "Developer caches"),
                detail: String(localized: "Xcode, simulator, and package caches that can be rebuilt."),
                url: home.appendingPathComponent("Library/Developer", isDirectory: true),
                state: .safe
            ),
            SystemDataLocation(
                title: String(localized: "Swap and temporary files"),
                detail: String(localized: "Virtual memory and temporary data managed by macOS."),
                url: URL(fileURLWithPath: "/private/var/vm"),
                state: .information
            )
        ]
        let items = locations.map { location in
            SlaneToolItem(
                id: location.url.path,
                title: location.title,
                detail: location.detail,
                value: directorySize(location.url).map { $0.formattedByteCount },
                state: location.state,
                url: location.url
            )
        }
        return SlaneToolReport(
            tool: .systemData,
            summary: String(localized: "System Data is grouped by source so every reclaimable area has an explanation."),
            items: items
        )
    }

    private func cloudReport() -> SlaneToolReport {
        let root = home.appendingPathComponent("Library/CloudStorage", isDirectory: true)
        let providerURLs = (try? fileManager.contentsOfDirectory(at: root, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        let iCloud = home.appendingPathComponent("Library/Mobile Documents/com~apple~CloudDocs", isDirectory: true)
        let all = providerURLs + (fileManager.fileExists(atPath: iCloud.path) ? [iCloud] : [])
        let items = all.map { url in
            SlaneToolItem(
                id: url.path,
                title: url.lastPathComponent,
                detail: String(
                    localized: "Review files already stored with this provider and use its native controls to make them online-only."
                ),
                value: directorySize(url).map { $0.formattedByteCount },
                state: .review,
                url: url
            )
        }
        return SlaneToolReport(
            tool: .cloudCleanup,
            summary: items.isEmpty
                ? String(localized: "No mounted cloud providers were found.")
                : String(localized: "Mounted cloud providers are ready for provider-native online-only review."),
            items: items
        )
    }

    private func maintenanceReport() -> SlaneToolReport {
        SlaneToolReport(
            tool: .maintenance,
            summary: String(localized: "Run small macOS maintenance tasks with an explicit confirmation."),
            items: MaintenanceCommand.allCases.map {
                SlaneToolItem(
                    id: $0.id,
                    title: $0.title,
                    detail: String(localized: "This action runs the macOS command and cannot be undone."),
                    state: .review
                )
            }
        )
    }

    private func updatesReport() async -> SlaneToolReport {
        let apps = applicationURLs()
        var items: [SlaneToolItem] = []
        for app in apps {
            guard let info = NSDictionary(contentsOf: app.appendingPathComponent("Contents/Info.plist")) as? [String: Any],
                  let name = info["CFBundleDisplayName"] as? String ?? info["CFBundleName"] as? String,
                  let current = info["CFBundleShortVersionString"] as? String else { continue }
            guard let feedString = info["SUFeedURL"] as? String, let feedURL = URL(string: feedString) else { continue }
            let latest = await sparkleVersion(at: feedURL)
            let hasUpdate = latest.map { $0.compare(current, options: .numeric) == .orderedDescending } ?? false
            items.append(
                SlaneToolItem(
                    id: app.path,
                    title: name,
                    detail: latest.map { "\(current) → \($0)" } ?? String(localized: "Update feed unavailable."),
                    value: current,
                    state: hasUpdate ? .review : .safe,
                    url: app
                )
            )
        }
        return SlaneToolReport(
            tool: .updates,
            summary: items.isEmpty
                ? String(localized: "No Sparkle update feeds were found in installed applications.")
                : String(localized: "Installed applications with Sparkle feeds were checked."),
            items: items
        )
    }

    private func extensionsReport() -> SlaneToolReport {
        let roots = [
            home.appendingPathComponent("Library/Safari/Extensions", isDirectory: true),
            home.appendingPathComponent("Library/Application Support/Google/Chrome/Default/Extensions", isDirectory: true),
            home.appendingPathComponent("Library/Application Support/Firefox/Profiles", isDirectory: true),
            home.appendingPathComponent("Library/QuickLook", isDirectory: true),
            URL(fileURLWithPath: "/Library/QuickLook", isDirectory: true)
        ]
        let items = roots.flatMap { root -> [SlaneToolItem] in
            let children = (try? fileManager.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
            return children.map { child in
                SlaneToolItem(
                    id: child.path,
                    title: child.deletingPathExtension().lastPathComponent,
                    detail: root.lastPathComponent,
                    value: child.pathExtension.uppercased(),
                    state: .review,
                    url: child
                )
            }
        }
        return SlaneToolReport(
            tool: .extensions,
            summary: items.isEmpty
                ? String(localized: "No browser extensions or Quick Look plug-ins were found.")
                : String(localized: "Review browser extensions and plug-ins by source."),
            items: items
        )
    }

    private func securityReport() async -> SlaneToolReport {
        let checks = [
            SecurityCheck(title: "FileVault", command: URL(fileURLWithPath: "/usr/bin/fdesetup"), arguments: ["status"]),
            SecurityCheck(title: "Gatekeeper", command: URL(fileURLWithPath: "/usr/sbin/spctl"), arguments: ["--status"]),
            SecurityCheck(
                title: String(localized: "System Integrity Protection"),
                command: URL(fileURLWithPath: "/usr/bin/csrutil"),
                arguments: ["status"]
            ),
            SecurityCheck(
                title: String(localized: "Application Firewall"),
                command: URL(fileURLWithPath: "/usr/libexec/ApplicationFirewall/socketfilterfw"),
                arguments: ["--getglobalstate"]
            )
        ]
        var items: [SlaneToolItem] = []
        for check in checks {
            let result = await ProcessRunner.run(check.command, arguments: check.arguments, timeout: 10)
            let output = (result.stdout + result.stderr).trimmingCharacters(in: .whitespacesAndNewlines)
            let enabled = output.localizedCaseInsensitiveContains("on")
                || output.localizedCaseInsensitiveContains("enabled")
                || output.localizedCaseInsensitiveContains("active")
            items.append(
                SlaneToolItem(
                    id: check.title,
                    title: check.title,
                    detail: output.isEmpty ? String(localized: "macOS did not return a status.") : output,
                    state: enabled ? .enabled : .review
                )
            )
        }
        return SlaneToolReport(
            tool: .security,
            summary: String(localized: "Security posture is read from macOS without changing settings."),
            items: items
        )
    }

    private func malwareReport() async -> SlaneToolReport {
        var items: [SlaneToolItem] = []
        for app in malwareTargets() {
            let result = await ProcessRunner.run(
                URL(fileURLWithPath: "/usr/sbin/spctl"),
                arguments: ["--assess", "--type", "execute", app.path],
                timeout: 15
            )
            items.append(
                SlaneToolItem(
                    id: app.path,
                    title: app.deletingPathExtension().lastPathComponent,
                    detail: result.exitCode == 0
                        ? String(localized: "Accepted by Gatekeeper.")
                        : result.stderr.isEmpty ? String(localized: "Gatekeeper rejected this app.") : result.stderr,
                    state: result.exitCode == 0 ? .safe : .review,
                    url: app
                )
            )
        }
        return SlaneToolReport(
            tool: .malwareRemoval,
            summary: String(localized: "Applications and downloaded app bundles were assessed with Gatekeeper."),
            items: items
        )
    }

    private func privacyReport() -> SlaneToolReport {
        let paths = [
            (String(localized: "Safari history"), home.appendingPathComponent("Library/Safari/History.db")),
            (String(localized: "Chrome cache"), home.appendingPathComponent("Library/Caches/Google/Chrome")),
            (String(localized: "Firefox profiles"), home.appendingPathComponent("Library/Application Support/Firefox/Profiles")),
            (String(localized: "Recent items"), home.appendingPathComponent("Library/Application Support/com.apple.sharedfilelist")),
            (
                String(localized: "Saved Wi-Fi networks"),
                URL(fileURLWithPath: "/Library/Preferences/SystemConfiguration/com.apple.airport.preferences.plist")
            )
        ]
        let items = paths.map { title, url in
            SlaneToolItem(
                id: url.path,
                title: title,
                detail: String(localized: "Review before removing private activity."),
                value: directorySize(url).map { $0.formattedByteCount },
                state: fileManager.fileExists(atPath: url.path) ? .review : .information,
                url: url
            )
        }
        return SlaneToolReport(
            tool: .privacy,
            summary: String(localized: "Browser traces and recent activity stay on this Mac."),
            items: items
        )
    }

    private func shredderReport() -> SlaneToolReport {
        SlaneToolReport(
            tool: .shredder,
            summary: String(localized: "Choose files for permanent filesystem removal. APFS may retain recoverable blocks."),
            items: [
                SlaneToolItem(
                    id: "shredder-info",
                    title: String(localized: "Permanent filesystem removal"),
                    detail: String(
                        localized: "Protected paths are refused. Files bypass the Trash. APFS does not guarantee forensic erasure."
                    ),
                    state: .review
                )
            ]
        )
    }

    private func applicationURLs() -> [URL] {
        var roots = [home.appendingPathComponent("Applications", isDirectory: true)]
        if home.standardizedFileURL == PathSafetyPolicy.realHomeDirectory.standardizedFileURL {
            roots.insert(URL(fileURLWithPath: "/Applications", isDirectory: true), at: 0)
        }
        return roots.flatMap { root in
            (try? fileManager.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        }.filter { $0.pathExtension == "app" }
    }

    private func malwareTargets() -> [URL] {
        let downloads = home.appendingPathComponent("Downloads", isDirectory: true)
        let downloadedApps = (try? fileManager.contentsOfDirectory(at: downloads, includingPropertiesForKeys: nil)) ?? []
        return applicationURLs() + downloadedApps.filter { $0.pathExtension.lowercased() == "app" }
    }

    private func directorySize(_ url: URL) -> Int64? {
        guard fileManager.fileExists(atPath: url.path) else { return nil }
        if let values = try? url.resourceValues(forKeys: [.fileSizeKey]), let fileSize = values.fileSize {
            return Int64(fileSize)
        }
        guard let enumerator = fileManager.enumerator(
            at: url,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else { return nil }
        var total: Int64 = 0
        for case let child as URL in enumerator {
            guard let values = try? child.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                  values.isRegularFile == true,
                  let size = values.fileSize else { continue }
            total += Int64(size)
        }
        return total
    }

    private func sparkleVersion(at url: URL) async -> String? {
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let xml = String(data: data, encoding: .utf8) else { return nil }
        let pattern = #"sparkle:version\s*=\s*[\"']([^\"']+)[\"']"#
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: xml, range: NSRange(xml.startIndex..., in: xml)),
              let range = Range(match.range(at: 1), in: xml) else { return nil }
        return String(xml[range])
    }
}
