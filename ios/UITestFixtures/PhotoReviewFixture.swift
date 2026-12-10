#if DEBUG
import os
import Photos
import SwiftData
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Hosts the actual swipe deck or thumbnail and creates its test media inside
/// the simulator. It never edits other photos or confirms any deletion.
struct PhotoReviewFixture: View {
    let isRightToLeft: Bool
    var editsPhoto = false
    @State private var libraryMonitor = LibraryChangeMonitor()
    @State private var model: SwipeSessionViewModel?
    @State private var container: ModelContainer?
    @State private var status = ""

    var body: some View {
        VStack(spacing: 8) {
            if editsPhoto, let id = model?.assets.first?.id {
                AsyncThumbnailView(assetId: id, photoService: .shared)
                    .frame(width: 220, height: 220)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(verbatim: "Thumbnail"))
                    .accessibilityIdentifier("photokit-thumbnail")
                    .environment(libraryMonitor)
                Button {
                    Task { await editFixturePhoto(id: id) }
                } label: {
                    Text(verbatim: "Edit simulator photo")
                }
                .accessibilityIdentifier("edit-simulator-photo")
                Text(verbatim: status)
            } else if let model {
                Text(verbatim: "Kept \(model.sessionStats.keptCount), marked \(model.pendingDeletionIds.count)")
                    .accessibilityIdentifier("keyboard-result")
                SwipeCardDeck(viewModel: model, onUndoHint: { _ in })
                    .environment(\.layoutDirection, isRightToLeft ? .rightToLeft : .leftToRight)
            } else {
                Button {
                    Task { await prepareDeck() }
                } label: {
                    Text(verbatim: "Prepare test photos")
                }
                .accessibilityIdentifier("prepare-photo-review")
                Text(verbatim: status)
            }
        }
        .padding()
    }

    private func prepareDeck() async {
        #if targetEnvironment(simulator)
        guard status.isEmpty else { return }
        status = "Preparing simulator photos"
        guard await PHPhotoLibrary.requestAuthorization(for: .readWrite) == .authorized else {
            status = "Full simulator Photos access was not granted"
            return
        }
        do {
            let service = PhotoLibraryService.shared
            let fixtureIDKey = "uitest.keyboard.fixture-identifiers"
            let previousIDs = UserDefaults.standard.stringArray(forKey: fixtureIDKey) ?? []
            let freshIDs: [String]
            if !editsPhoto, previousIDs.count == 2, service.fetchSummaries(for: previousIDs).count == 2 {
                freshIDs = previousIDs
            } else {
                let colors: [UIColor] = editsPhoto ? [.systemPink] : [.systemPurple, .systemIndigo]
                let fixtureDirectory = FileManager.default.temporaryDirectory
                    .appendingPathComponent(UUID().uuidString, isDirectory: true)
                try FileManager.default.createDirectory(at: fixtureDirectory, withIntermediateDirectories: true)
                defer { try? FileManager.default.removeItem(at: fixtureDirectory) }
                let jpegURLs = try colors.enumerated().map { index, color in
                    let url = fixtureDirectory.appendingPathComponent("TidyByteSimulatorFixture-\(index).jpg")
                    guard let data = Self.jpegFixture(color: color) else {
                        throw CocoaError(.fileWriteUnknown)
                    }
                    try data.write(to: url)
                    return url
                }
                let ids = OSAllocatedUnfairLock(initialState: [String]())
                try await PHPhotoLibrary.shared().performChanges {
                    for url in jpegURLs {
                        let request = PHAssetCreationRequest.forAsset()
                        let options = PHAssetResourceCreationOptions()
                        options.uniformTypeIdentifier = UTType.jpeg.identifier
                        options.originalFilename = url.lastPathComponent
                        request.addResource(with: .photo, fileURL: url, options: options)
                        if let id = request.placeholderForCreatedAsset?.localIdentifier {
                            ids.withLock { $0.append(id) }
                        }
                    }
                }
                freshIDs = ids.withLock { $0 }
                if !editsPhoto {
                    UserDefaults.standard.set(freshIDs, forKey: fixtureIDKey)
                }
            }
            let summaries = service.fetchSummaries(for: freshIDs)
            let cards = freshIDs.compactMap { summaries[$0] }
            guard cards.count == (editsPhoto ? 1 : 2) else {
                status = "Could not read the fixture photos"
                return
            }
            let schema = Schema([SwipeRecord.self, CompressionRecord.self, StorageSnapshot.self])
            let configuration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
            let store = try ModelContainer(for: schema, configurations: [configuration])
            let deck = SwipeSessionViewModel(filter: .allMedia, photoService: service, modelContext: store.mainContext)
            deck.assets = cards
            if editsPhoto { await libraryMonitor.start() }
            container = store
            model = deck
            status = ""
        } catch {
            status = error.localizedDescription
        }
        #else
        status = "Simulator only"
        #endif
    }

    private static func jpegFixture(color: UIColor) -> Data? {
        let size = CGSize(width: 400, height: 400)
        return UIGraphicsImageRenderer(size: size).image { context in
            color.setFill()
            context.fill(CGRect(origin: .zero, size: size))
        }.jpegData(compressionQuality: 0.9)
    }

    private func editFixturePhoto(id: String) async {
        #if targetEnvironment(simulator)
        guard editsPhoto, status.isEmpty, id == model?.assets.first?.id else { return }
        status = "Editing simulator photo"
        guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else {
            status = "Missing simulator photo"
            return
        }
        let input: PHContentEditingInput? = await withCheckedContinuation { continuation in
            asset.requestContentEditingInput(with: nil) { input, _ in
                continuation.resume(returning: input)
            }
        }
        guard let input, let jpeg = Self.jpegFixture(color: .systemTeal) else {
            status = "Could not prepare a PhotoKit edit"
            return
        }
        do {
            let output = PHContentEditingOutput(contentEditingInput: input)
            try jpeg.write(to: output.renderedContentURL)
            output.adjustmentData = PHAdjustmentData(formatIdentifier: "com.tidybyte.uitest.photo-edit",
                                                     formatVersion: "1", data: Data([1]))
            try await PHPhotoLibrary.shared().performChanges {
                PHAssetChangeRequest(for: asset).contentEditingOutput = output
            }
            status = "PhotoKit edit saved"
        } catch {
            status = error.localizedDescription
        }
        #endif
    }
}
#endif
