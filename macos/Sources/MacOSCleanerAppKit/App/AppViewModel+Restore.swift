import Foundation
import MacOSCleanerCore
import os

/// Session restore: rebuilds the last finished scan from the store so
/// reopening the app shows the same results and review decisions instead of
/// an empty workspace.
@MainActor
extension AppViewModel {
    private static let restoreLogger = Logger(
        subsystem: AppIdentity.bundleIdentifier, category: "SessionRestore")

    /// No-op when a scan already produced in-memory results (this launch's
    /// own scan always wins over a restored one).
    func restoreLastSession() async {
        guard canRestoreLastSession else { return }
        do {
            try await store.failStaleRunningSessions(olderThan: Date().addingTimeInterval(-600))
            guard let session = try await store.latestRestorableScanSession() else { return }
            guard let restoredOutcome = try await loadRestoredOutcome(for: session) else { return }
            let restoredPlan = try await store.latestPlan(for: session.id)
            // Actor isolation does not pin state across store reads. A scan started
            // since launch owns the workspace even if it has not finished yet.
            guard canRestoreLastSession else { return }
            apply(restoredOutcome, plan: restoredPlan, session: session)
            let scannedAt = session.completedAt ?? session.startedAt
            let formattedTime = scannedAt.formatted(date: .abbreviated, time: .shortened)
            statusMessage = L10n.format(
                "Restored your last scan from %@.",
                language: languageStore.activeOverride,
                formattedTime
            )
            Self.restoreLogger.info(
                "Restored scan session \(session.id) (\(restoredOutcome.files.count) files, \(restoredOutcome.findings.count) findings)")
        } catch {
            Self.restoreLogger.warning("Session restore failed: \(error.localizedDescription)")
        }
    }

    private var canRestoreLastSession: Bool { scanGeneration == 0 && !isScanning && outcome == nil && plan == nil }

    private func loadRestoredOutcome(for session: ScanSession) async throws -> ScanOutcome? {
        let files = try await store.loadFileRecords(for: session.id)
        let findings = try await store.loadFindings(for: session.id)
        guard !files.isEmpty || !findings.isEmpty else { return nil }
        let projects = try await store.loadProjects(for: session.id)
        let snapshot = try await store.storageSnapshot(id: session.id)
            ?? StorageSnapshot.forScan(session, files: files, findings: findings, projects: projects)
        return ScanOutcome(
            session: session,
            files: files,
            fingerprints: try await store.loadFingerprints(forSession: session.id),
            contentSummaries: try await store.loadContentSummaries(for: session.id),
            projects: projects,
            edges: try await store.loadRelationshipEdges(for: session.id),
            findings: findings,
            recommendations: try await store.loadRecommendations(for: session.id),
            snapshot: snapshot,
            packageCandidates: session.packageCandidates ?? [],
            wasCancelled: session.status == .cancelled,
            notices: session.notices ?? [])
    }

    private func apply(_ restoredOutcome: ScanOutcome, plan restoredPlan: Plan?, session: ScanSession) {
        outcome = restoredOutcome
        plan = restoredPlan
        reviewRiskFilter = nil
        selectedActionID = restoredPlan?.actions.first(where: { $0.executedAt == nil })?.id
            ?? restoredPlan?.actions.first?.id
        selectedActionIDs = selectedActionID.map { [$0] } ?? []
        markOnboardingImplicitlyDismissed()
        dismissedScanNoticeIDs = loadDismissedNoticeIDs(sessionID: session.id)
    }
}
