import Foundation

/// How Start Over on the Cleanup home empties a partial saved scan.
///
/// A windowed tool (Blurry Photos, Text Photos, Smart Categories) that stopped at
/// a window keeps two files: a checkpoint, which Scan More and the next launch go
/// on from, and a saved scan with the results found so far. Start Over removes
/// the checkpoint (`ScanSessionCoordinator.startOver`), but the partial results
/// would still be on disk and come back as a scan to go on with, or for Text
/// Photos as a scan of the whole library.
///
/// The Cleanup home runs Start Over on a scan whose screen was popped, so the view
/// model that started the run is the only one that knows what its saved scan
/// holds. Each of the three registers a handler when a run begins. The handler
/// empties the saved scan when it is a partial one, and does nothing when it is a
/// finished scan of the whole library: those stay, as they do when Start Over is
/// tapped on the scan screen itself.
///
/// This is not `SavedScanStore.removeAll()`, which Settings > Clear Saved Scans
/// uses for every tool at once. Start Over concerns one tool.
@MainActor
enum PartialScanDiscard {
    private static var handlers: [CleanupTool: @MainActor () -> Void] = [:]

    /// Replaces the tool's handler. Handlers hold their view model weakly, so a
    /// finished view model that is gone leaves a handler that does nothing.
    static func register(_ tool: CleanupTool, handler: @escaping @MainActor () -> Void) {
        handlers[tool] = handler
    }

    /// Runs the tool's handler, if one is registered.
    static func discard(_ tool: CleanupTool) {
        handlers[tool]?()
    }

    /// Whether a handler is registered for `tool`. For tests.
    static func hasHandler(for tool: CleanupTool) -> Bool {
        handlers[tool] != nil
    }

    /// Forgets every handler. For tests.
    static func resetForTesting() {
        handlers.removeAll()
    }
}

extension ScanSessionCoordinator {
    /// Start Over on the Cleanup home: the tool's partial saved scan is emptied
    /// first, then the checkpoint is removed and the run cancelled
    /// (`startOver`). Both saved files go in one main-actor turn, before the
    /// screen that restores a saved scan can be built, and `SavedScanStore` runs
    /// them in call order ahead of that restore's read.
    func startOverDiscardingPartialScan(_ tool: CleanupTool) {
        PartialScanDiscard.discard(tool)
        startOver(tool)
    }
}
