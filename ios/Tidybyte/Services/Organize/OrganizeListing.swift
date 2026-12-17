import Photos

/// One photo as the Organize listing sees it. Built from PHAsset properties only.
/// `location` is kept in memory for the trip and event detectors and never stored.
struct OrganizeListedPhoto: Sendable, Equatable {
    let id: String
    let creationDate: Date
    let modificationDate: Date?
    let isScreenshot: Bool
    let burstIdentifier: String?
    let location: PhotoCoordinate?
}

enum OrganizeListing {
    /// Every photo in the fetch, in its order (newest first). Reads properties
    /// only, never `PHAssetResource`, so it costs no Photos round trip per asset.
    /// Assets without a creation date are skipped. Run it off the main actor.
    static func read(_ fetch: PHFetchResult<PHAsset>) -> [OrganizeListedPhoto] {
        var photos: [OrganizeListedPhoto] = []
        photos.reserveCapacity(fetch.count)
        fetch.enumerateObjects { asset, _, _ in
            guard asset.mediaType == .image, let created = asset.creationDate else { return }
            let location = asset.location.map {
                PhotoCoordinate(latitude: $0.coordinate.latitude, longitude: $0.coordinate.longitude,
                                horizontalAccuracy: $0.horizontalAccuracy)
            }
            photos.append(OrganizeListedPhoto(
                id: asset.localIdentifier,
                creationDate: created,
                modificationDate: asset.modificationDate,
                isScreenshot: asset.mediaSubtypes.contains(.photoScreenshot),
                burstIdentifier: asset.burstIdentifier,
                location: location))
        }
        return photos
    }
}

/// How far the analysis of a library has got. Shown on the Organize screen.
struct OrganizeLibraryStatus: Equatable, Sendable {
    /// Photos with a current row that has an image.
    let analyzed: Int
    /// Photos whose current row found no image (iCloud-only). Retried on each run.
    let onlyInICloud: Int
    /// Photos with no row at all.
    let neverAnalyzed: Int
    /// Photos with a row from an older modification date or pipeline version.
    let changed: Int

    /// Photos the next run analyzes.
    var pending: Int { neverAnalyzed + changed + onlyInICloud }
    /// Photos added or edited since the last analysis. The screen's "N new photos since".
    var newSinceLastRun: Int { neverAnalyzed + changed }
}

/// Decides which photos need analysis, and reports the status.
enum OrganizePendingPlanner {
    /// A row is current when this pipeline version wrote it for the photo's present modification date.
    static func isCurrent(_ row: LibraryAnalysisRecord, for photo: OrganizeListedPhoto, pipelineVersion: Int) -> Bool {
        row.pipeline == pipelineVersion && row.modified == photo.modificationDate
    }

    /// The photos to analyze, in listing order (newest first). A photo is pending
    /// when it has no row, a stale row, an older pipeline's row, or an unavailable
    /// row (retried once per run).
    static func pending(_ photos: [OrganizeListedPhoto], rows: [String: LibraryAnalysisRecord],
                        pipelineVersion: Int) -> [OrganizeListedPhoto] {
        photos.filter { photo in
            guard let row = rows[photo.id], isCurrent(row, for: photo, pipelineVersion: pipelineVersion) else { return true }
            return row.unavailable
        }
    }

    static func status(_ photos: [OrganizeListedPhoto], rows: [String: LibraryAnalysisRecord],
                       pipelineVersion: Int) -> OrganizeLibraryStatus {
        var analyzed = 0, onlyInICloud = 0, neverAnalyzed = 0, changed = 0
        for photo in photos {
            guard let row = rows[photo.id] else {
                neverAnalyzed += 1
                continue
            }
            guard isCurrent(row, for: photo, pipelineVersion: pipelineVersion) else {
                changed += 1
                continue
            }
            if row.unavailable { onlyInICloud += 1 } else { analyzed += 1 }
        }
        return OrganizeLibraryStatus(analyzed: analyzed, onlyInICloud: onlyInICloud,
                                     neverAnalyzed: neverAnalyzed, changed: changed)
    }
}
