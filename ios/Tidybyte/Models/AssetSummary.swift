import Foundation

enum MediaType: String, Sendable {
    case photo
    case video
    case audio
    case unknown
}

/// Where an asset most likely originated. Derived heuristically from PhotoKit
/// metadata (subtypes, location, original filename) — see
/// `PhotoLibraryService.detectOrigin`. Used by the Smart Categories tool to
/// surface media that wasn't captured with the camera (e.g. images saved from
/// messaging or social apps).
enum AssetOrigin: String, Sendable {
    case camera
    case savedFromApp
    case screenshot
    case unknown
}

/// Burst keeper hint from PhotoKit's `burstSelectionTypes`. Later cases are
/// a stronger reason to keep the frame.
enum BurstPick: Sendable, Hashable, Comparable {
    case none
    case iPhone
    case user
}

struct AssetSummary: Identifiable, Sendable, Hashable {
    let id: String
    let mediaType: MediaType
    let creationDate: Date?
    let modificationDate: Date?
    let pixelWidth: Int
    let pixelHeight: Int
    let duration: TimeInterval
    let fileSize: Int64
    let filename: String?
    let isFavorite: Bool
    let isBurst: Bool
    let burstIdentifier: String?
    let isLivePhoto: Bool
    let isScreenshot: Bool
    let isLocallyAvailable: Bool
    /// Captured with the Camera app's Portrait mode and its depth effect.
    var isPortraitMode = false
    var assetOrigin: AssetOrigin = .unknown
    /// The frame the user or the camera picked inside a burst. `.none` for
    /// every asset that is not a burst frame.
    var burstPick: BurstPick = .none
    var isScreenRecording = false
    var isCinematic = false
    var isSpatial = false
    /// Bytes of the one resource the exact-duplicate hash reads (the edited
    /// render when there is one, else the original). 0 when unknown or not
    /// yet read; deck listings never read it.
    var primaryResourceSize: Int64 = 0

    /// The original file is HEIC/HEIF (already an efficient format).
    var isHEIC: Bool {
        guard let filename else { return false }
        return Self.hasHEICExtension(filename)
    }

    /// True when `name` ends in `.heic` or `.heif`, ignoring ASCII case.
    /// Compares the last five UTF-8 bytes: no Foundation search, no
    /// allocation. This runs once per asset on 25,000+ item libraries.
    static func hasHEICExtension(_ name: String) -> Bool {
        let utf8 = name.utf8
        guard utf8.count >= 5 else { return false }
        func lowered(_ byte: UInt8) -> UInt8 {
            (byte >= 0x41 && byte <= 0x5A) ? byte | 0x20 : byte
        }
        let tail = utf8.suffix(5).lazy.map(lowered)
        return tail.elementsEqual(".heic".utf8) || tail.elementsEqual(".heif".utf8)
    }

    var resolution: String {
        "\(pixelWidth) × \(pixelHeight)"
    }

    /// `m:ss` under an hour, `h:mm:ss` from an hour up. Minutes past 59 would
    /// read as a longer clip ("75:00" for a 1 h 15 min video).
    var formattedDuration: String {
        guard duration > 0 else { return "" }
        let total = Int(duration)
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let seconds = total % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, seconds)
        }
        return String(format: "%d:%02d", minutes, seconds)
    }

    /// Human-readable size for labels/confirmations, tolerant of unavailable
    /// metadata: a 0 fileSize (iCloud-only or KVC-unreadable) renders as
    /// "Size unavailable" instead of a misleading "Zero KB" (SHARED-03/E1 —
    /// the old `formattedFileSize` duplicate that rendered "Zero KB" is gone;
    /// byte-level totals keep using `Int64.formattedFileSize`).
    var displaySize: String {
        fileSize == 0 ? L10n.string("Size unavailable") : fileSize.formattedFileSize
    }
}
