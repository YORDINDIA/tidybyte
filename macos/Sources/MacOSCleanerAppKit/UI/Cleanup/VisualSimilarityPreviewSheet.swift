import CoreGraphics
import MacOSCleanerCore
import SwiftUI

/// The only result consumer is a read-only sheet. Nothing here can register a
/// cleanup selection, alter a keeper, or hand off a candidate for removal.
struct VisualSimilarityPreviewSheet: View {
    let model: CleanupModel
    @Environment(\.dismiss) private var dismiss
    @State private var sensitivity: VisualPreviewSensitivity = .balanced
    @State private var request: UUID?
    @State private var pairs: [DisplayPair]?

    private struct DisplayPair: Identifiable {
        let match: VisualPreviewPair
        let leftName: String
        let rightName: String
        var id: [String] { match.id }
    }
    @State private var failed = false

    private var currentResult: AnalysisResult? {
        guard let result = model.result, result.isFresh, result.scopeID == model.scope.id else { return nil }
        return result
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.elementNormal) {
            Text(String(localized: "Visual Similarity Preview")).font(.title2.weight(.semibold))
            Text(String(localized: "Compare up to 250 local photos from the current scan. This preview cannot select or remove files."))
                .foregroundStyle(.secondary)
            HStack {
                Picker(String(localized: "Visual Similarity Preview"), selection: $sensitivity) {
                    Text(String(localized: "Conservative")).tag(VisualPreviewSensitivity.conservative)
                    Text(String(localized: "Balanced")).tag(VisualPreviewSensitivity.balanced)
                    Text(String(localized: "Broad")).tag(VisualPreviewSensitivity.broad)
                }
                .labelsHidden()
                Button(String(localized: "Analyze Preview")) { request = UUID() }
                    .disabled(currentResult == nil || request != nil || model.isBusy)
                Spacer()
                Button(String(localized: "Done")) { dismiss() }
                    .keyboardShortcut(.cancelAction)
            }
            previewContent
        }
        .padding(Spacing.cardPadding)
        .frame(minWidth: 570, idealWidth: 690, minHeight: 360, idealHeight: 520)
        .presentationSizing(.page)
        .task(id: request) {
            guard let id = request else { return }
            await analyze(request: id)
        }
        .onChange(of: sensitivity) { clearPreview() }
        .onChange(of: currentResult?.generation) { clearPreview() }
    }

    @ViewBuilder private var previewContent: some View {
        if request != nil {
            ProgressView(String(localized: "Scanning…", comment: "Media scan in progress"))
        } else if currentResult == nil {
            Text(String(localized: "Run a scan to refresh this tool.")).foregroundStyle(.secondary)
        } else if failed {
            Text(String(localized: "Preview unavailable")).foregroundStyle(.secondary)
        } else if let pairs, pairs.isEmpty {
            Text(String(localized: "No visual matches in this preview.")).foregroundStyle(.secondary)
        } else if let pairs {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: Spacing.elementNormal) {
                    ForEach(pairs) { pair in
                        HStack(alignment: .top, spacing: Spacing.elementNormal) {
                            readOnlyPhoto(pair.leftName, thumbnail: pair.match.leftThumbnail)
                            readOnlyPhoto(pair.rightName, thumbnail: pair.match.rightThumbnail)
                        }
                    }
                }
            }
        }
    }

    private func readOnlyPhoto(_ name: String, thumbnail: CGImage?) -> some View {
        VStack(alignment: .leading, spacing: Spacing.elementTight) {
            Group {
                if let thumbnail {
                    Image(decorative: thumbnail, scale: 1).resizable().scaledToFit()
                } else {
                    Image(systemName: "photo").foregroundStyle(.secondary).accessibilityHidden(true)
                }
            }
            .frame(height: 145)
            .frame(maxWidth: .infinity)
            Text(name).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func analyze(request id: UUID) async {
        defer { if request == id { request = nil } }
        guard let result = currentResult else { return }
        let requestedSensitivity = sensitivity
        pairs = nil
        failed = false
        do {
            let matches = try await measure(result.items, roots: model.scope.roots, sensitivity: requestedSensitivity)
            guard !Task.isCancelled, request == id,
                currentResult?.generation == result.generation, requestedSensitivity == sensitivity
            else { return }
            switch matches {
            case .insufficientPhotos:
                failed = true
            case .compared(let matches):
                pairs = Self.resolve(matches, in: result.items)
            }
        } catch is CancellationError {
            return
        } catch {
            if request == id { failed = true }
        }
    }

    private func measure(
        _ items: [ReviewItem], roots: [URL], sensitivity: VisualPreviewSensitivity
    ) async throws -> VisualPreviewResult {
        var grants: [URL] = []
        defer { for grant in grants { grant.stopAccessingSecurityScopedResource() } }
        for root in roots {
            try Task.checkCancellation()
            grants.append(try await model.access.acquire(root))
        }
        return try await VisualSimilarityPreview().analyze(
            items: items, approvedRoots: grants, photos: model.photos, sensitivity: sensitivity)
    }

    private static func resolve(_ matches: [VisualPreviewPair], in items: [ReviewItem]) -> [DisplayPair] {
        var needed = Set(matches.flatMap(\.id))
        var found: [String: String] = [:]
        for item in items {
            if needed.isEmpty { break }
            if item.kind == .image, item.canAnalyze, needed.remove(item.id) != nil {
                found[item.id] = item.name
            }
        }
        return matches.compactMap { pair in
            guard let left = found[pair.leftID], let right = found[pair.rightID] else { return nil }
            return DisplayPair(match: pair, leftName: left, rightName: right)
        }
    }

    private func clearPreview() {
        request = nil
        pairs = nil
        failed = false
    }
}
