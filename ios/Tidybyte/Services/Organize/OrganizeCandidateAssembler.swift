import Foundation

/// Builds the Organize candidates from the listing and the analysis rows.
///
/// Label categories and screenshot topics come from `LabelCandidates`. Trips and
/// events come from the place engine. Only current rows count, so a stale row
/// never shapes an album. Pure: callers run it off the main actor.
enum OrganizeCandidateAssembler {
    static func candidates(listing: [OrganizeListedPhoto], rows: [String: LibraryAnalysisRecord],
                           index: PlaceIndex?, calendar: Calendar, locale: Locale,
                           assigner: PhotoCategoryAssigner = PhotoCategoryAssigner(),
                           pipelineVersion: Int = OrganizeAnalysis.pipelineVersion) -> [OrganizeCandidate] {
        var photos: [LabelCandidatePhoto] = []
        for photo in listing {
            guard let row = currentRow(photo, rows, pipelineVersion), !row.unavailable else { continue }
            photos.append(LabelCandidatePhoto(
                id: photo.id,
                createdAt: photo.creationDate,
                assignment: assigner.assign(scores: row.scores, isScreenshot: photo.isScreenshot),
                // Labels that pass the gate's leaf rule. Parents and generic labels are not mapped.
                labelIds: row.labels
                    .filter { TaxonomyTable.isMappedLeaf($0.key) && $0.value >= LabelGate.leafConfidence }
                    .map(\.key),
                screenshotTopic: photo.isScreenshot ? row.topic.flatMap(ScreenshotTopic.init(rawValue:)) : nil))
        }
        return LabelCandidates.make(photos)
            + tripsAndEvents(listing: listing, rows: rows, index: index, calendar: calendar, locale: locale,
                             pipelineVersion: pipelineVersion)
    }

    /// Trips, then events outside them. Every listed photo counts for trips, with or
    /// without an analysis row: place and date come from PhotoKit. Events vote on the
    /// labels of readable rows. Returns [] when the place index is missing.
    static func tripsAndEvents(listing: [OrganizeListedPhoto], rows: [String: LibraryAnalysisRecord],
                               index: PlaceIndex?, calendar: Calendar, locale: Locale,
                               pipelineVersion: Int = OrganizeAnalysis.pipelineVersion) -> [OrganizeCandidate] {
        guard let index else { return [] }
        let points = listing.map {
            PhotoPoint(id: $0.id, date: $0.creationDate, coordinate: $0.location, burstId: $0.burstIdentifier)
        }
        let trips = TripDetector.trips(photos: points, index: index, calendar: calendar, locale: locale)
        var labels: [String: [String: Float]] = [:]
        for photo in listing {
            guard let row = currentRow(photo, rows, pipelineVersion), !row.unavailable else { continue }
            labels[photo.id] = row.labels
        }
        let events = EventDetector.events(photos: points, excluding: trips.intervals, labels: labels,
                                          index: index, calendar: calendar, locale: locale)
        return trips.candidates + events
    }

    /// The shipped place index, or nil when the file is missing or damaged. A nil
    /// index skips trips and events, and the run still succeeds.
    static func loadPlaceIndex(bundle: Bundle = .main) -> PlaceIndex? {
        guard let url = bundle.url(forResource: "places-v1", withExtension: "bin") else {
            AppLog.app.error("Organize place index is missing. Trips and events are skipped.")
            return nil
        }
        do {
            return try PlaceIndex(fileURL: url)
        } catch {
            AppLog.app.error("Organize place index could not be read. Trips and events are skipped.")
            return nil
        }
    }

    private static func currentRow(_ photo: OrganizeListedPhoto, _ rows: [String: LibraryAnalysisRecord],
                                   _ pipelineVersion: Int) -> LibraryAnalysisRecord? {
        guard let row = rows[photo.id],
              OrganizePendingPlanner.isCurrent(row, for: photo, pipelineVersion: pipelineVersion) else { return nil }
        return row
    }
}
