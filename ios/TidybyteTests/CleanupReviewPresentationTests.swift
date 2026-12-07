import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class CleanupReviewPresentationTests: XCTestCase {
    func testHistoryOnlyOffersPopulatedCategoriesAndRecoversAnAbsentSelection() {
        typealias Filter = CompressionHistoryView.HistoryFilter
        let kinds: [(stored: String, category: Filter)] = [
            ("photo", .photo), ("video", .video), ("livePhoto", .livePhoto), ("legacy", .video), ("photo", .photo)
        ]
        let records = kinds.enumerated().map { index, kind in
            CompressionRecord(assetLocalIdentifier: String(index), originalSizeBytes: 2, compressedSizeBytes: 1,
                              exportPreset: "test", mediaType: kind.stored)
        }
        for mask in 0..<(1 << records.count) {
            let indices = kinds.indices.filter { mask & (1 << $0) != 0 }
            let present = Set(indices.map { kinds[$0].category })
            let input = indices.map { records[$0] }
            for selected in Filter.allCases {
                let history = selected.presentation(for: input)
                let expected: Filter = present.contains(selected) ? selected : .all
                XCTAssertEqual(history.options, [.all, .photo, .video, .livePhoto].filter { $0 == .all || present.contains($0) })
                XCTAssertEqual(history.selection, expected)
                let visible = indices.filter { expected == .all || kinds[$0].category == expected }
                XCTAssertEqual(history.rows.map(\.assetLocalIdentifier), visible.map { String($0) })
            }
        }
    }

    func testDefaultGridLabelsIdentifyPhotosAndVideosInEveryAppLanguage() throws {
        func rendered(_ key: LocalizedStringKey, language: AppLanguage) throws -> Data {
            let content = Text(key).environment(\.locale, Locale(identifier: language.rawValue)).fixedSize()
            return try XCTUnwrap(ImageRenderer(content: content).uiImage?.pngData())
        }

        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            for kind in [MediaType.photo, .video] {
                for bytes: Int64 in [0, 4_500_000] {
                    let asset = AssetSummary(id: "item", mediaType: kind, creationDate: nil, modificationDate: nil,
                                             pixelWidth: 100, pixelHeight: 100, duration: 0, fileSize: bytes, filename: nil,
                                             isFavorite: false, isBurst: false, burstIdentifier: nil,
                                             isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true)
                    let cell = SelectableMediaGridCell<EmptyView>(asset: asset, isSelected: false,
                                                                 onPreview: {}, onToggleSelection: {})
                    let expected: LocalizedStringKey = kind == .video ? "Preview video, \(asset.displaySize)" : "Preview photo, \(asset.displaySize)"
                    XCTAssertEqual(try rendered(cell.previewAccessibilityLabel, language: language),
                                   try rendered(expected, language: language),
                                   "\(language.rawValue), \(kind), \(bytes) bytes")
                    XCTAssertEqual(cell.itemName, L10n.string(kind == .video ? "Video" : "Photo", language: language))
                }
            }
        }
    }

    func testMediaDeletionConfirmationUsesTheCardinalityOfThePendingRequest() {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            for count in [1, 2, 3, 100] {
                let key = count == 1 ? "This item will be deleted from Photos." : "The selected items will be deleted from Photos."
                let phrase = L10n.string(key, language: language)
                XCTAssertEqual(MediaCleanerView.deletionMessage(count: count), CleanupDeletion.confirmMessage(phrase))
            }
        }
    }
}
