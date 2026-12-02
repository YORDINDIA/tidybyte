import Foundation

public enum CloudProvider: String, CaseIterable, Codable, Identifiable, Sendable {
    case dropbox
    case googleDrive
    case oneDrive
    case box

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .dropbox: String(localized: "Dropbox")
        case .googleDrive: String(localized: "Google Drive")
        case .oneDrive: String(localized: "OneDrive")
        case .box: String(localized: "Box")
        }
    }

    public var icon: String {
        switch self {
        case .dropbox: "shippingbox"
        case .googleDrive: "externaldrive"
        case .oneDrive: "cloud"
        case .box: "archivebox"
        }
    }

    public var authorizationEndpoint: URL {
        switch self {
        case .dropbox: URL(string: "https://www.dropbox.com/oauth2/authorize") ?? URL(fileURLWithPath: "/")
        case .googleDrive: URL(string: "https://accounts.google.com/o/oauth2/v2/auth") ?? URL(fileURLWithPath: "/")
        case .oneDrive: URL(string: "https://login.microsoftonline.com/common/oauth2/v2.0/authorize") ?? URL(fileURLWithPath: "/")
        case .box: URL(string: "https://account.box.com/api/oauth2/authorize") ?? URL(fileURLWithPath: "/")
        }
    }

    public var tokenEndpoint: URL {
        switch self {
        case .dropbox: URL(string: "https://api.dropboxapi.com/oauth2/token") ?? URL(fileURLWithPath: "/")
        case .googleDrive: URL(string: "https://oauth2.googleapis.com/token") ?? URL(fileURLWithPath: "/")
        case .oneDrive: URL(string: "https://login.microsoftonline.com/common/oauth2/v2.0/token") ?? URL(fileURLWithPath: "/")
        case .box: URL(string: "https://api.box.com/oauth2/token") ?? URL(fileURLWithPath: "/")
        }
    }

    public var scopes: String {
        switch self {
        case .dropbox: "account_info.read files.metadata.read"
        case .googleDrive: "openid email profile https://www.googleapis.com/auth/drive.metadata.readonly"
        case .oneDrive: "User.Read Files.Read offline_access"
        case .box: "root_readonly offline_access"
        }
    }

    public var tokenKeychainAccount: String { "cloud." + rawValue + ".oauth" }

    public var accountKeychainAccount: String { "cloud." + rawValue + ".account" }
}

public struct CloudOAuthToken: Codable, Sendable, Equatable {
    public var accessToken: String
    public var refreshToken: String?
    public var tokenType: String
    public var expiresAt: Date?
    public var scope: String?

    public init(
        accessToken: String,
        refreshToken: String? = nil,
        tokenType: String = "Bearer",
        expiresAt: Date? = nil,
        scope: String? = nil
    ) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.tokenType = tokenType
        self.expiresAt = expiresAt
        self.scope = scope
    }

    public var needsRefresh: Bool {
        guard let expiresAt else { return false }
        return expiresAt <= Date().addingTimeInterval(60)
    }
}

public struct CloudAccount: Codable, Sendable, Equatable, Identifiable {
    public let provider: CloudProvider
    public let displayName: String
    public let email: String?
    public let usedBytes: Int64?
    public let totalBytes: Int64?
    public let connectedAt: Date

    public var id: String { provider.id }

    public init(
        provider: CloudProvider,
        displayName: String,
        email: String? = nil,
        usedBytes: Int64? = nil,
        totalBytes: Int64? = nil,
        connectedAt: Date = Date()
    ) {
        self.provider = provider
        self.displayName = displayName
        self.email = email
        self.usedBytes = usedBytes
        self.totalBytes = totalBytes
        self.connectedAt = connectedAt
    }

    public var usageSummary: String? {
        guard let usedBytes, let totalBytes, totalBytes > 0 else { return nil }
        return "\(usedBytes.formattedByteCount) / \(totalBytes.formattedByteCount)"
    }
}
