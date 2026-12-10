import SwiftData
import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class CleanupReviewControlTests: XCTestCase {
    func testConvertedLivePhotoThumbnailsUseTheCommittedStillAndOtherRowsKeepTheirOriginals() throws {
        let schema = Schema([CompressionRecord.self])
        let store = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let ids = ["a", "b", "c"]
        let attempts = try ids.map { id in
            let swap = try CompressionSwap(mediaType: .livePhoto, assetId: id, originalSize: 100, exportPreset: "still", modelContext: store.mainContext)
            swap.recordReplacement(id: "still-\(id)", size: 60)
            return PendingOriginal(assetId: id, originalSize: 100, compressedSize: 60, swap: swap)
        }
        let items = ids.map { id in
            let asset = AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                                     pixelWidth: 100, pixelHeight: 100, duration: 0, fileSize: 100, filename: nil,
                                     isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: true,
                                     isScreenshot: false, isLocallyAvailable: true)
            return LivePhotoItem(id: id, asset: asset)
        }
        for code in 0..<27 {
            var digits = code
            var committed: [PendingOriginal] = [], kept: [PendingOriginal] = [], failed: [PendingOriginal] = []
            for item in attempts {
                switch digits % 3 {
                case 0: committed.append(item)
                case 1: kept.append(item)
                default: failed.append(item)
                }
                digits /= 3
            }
            let model = LivePhotosConverterViewModel()
            model.items = items
            _ = model.applyOriginalCommit(.init(committed: committed, kept: kept, failed: failed))
            let committedIDs = Set(committed.map(\.assetId))
            for item in model.items {
                let thumbnail = LivePhotosConverterView.thumbnail(for: item, photoService: .shared)
                XCTAssertEqual(thumbnail.assetId, committedIDs.contains(item.id) ? "still-\(item.id)" : item.id)
            }
        }
    }

    func testMediaDeletionButtonsFollowTheCurrentOperationAtRenderAndAtActivation() {
        struct Probe: View {
            @Environment(\.isEnabled) var enabled
            let record: (Bool) -> Void
            var body: some View {
                let _ = record(enabled)
                Color.red.frame(width: 20, height: 20)
            }
        }
        for tool in [CleanupTool.screenRecordings, .chatMedia] {
            let model = MediaCleanerViewModel(tool: tool)
            for ids in [Set<String>(), ["a"], ["b", "c"]] {
                for busyWhenShown in [false, true] {
                    var enabled: [Bool] = []
                    var confirmations: [Set<String>] = []
                    model.isDeleting = busyWhenShown
                    let button = MediaDeletionButton(model: model, ids: ids, confirm: { confirmations.append($0) }) {
                        Probe { enabled.append($0) }
                    }
                    XCTAssertNotNil(ImageRenderer(content: button.buttonStyle(.plain)).uiImage)
                    XCTAssertEqual(Set(enabled), [!busyWhenShown])
                    for busyWhenActivated in [true, false] {
                        confirmations.removeAll()
                        model.isDeleting = busyWhenActivated
                        button.requestConfirmation()
                        XCTAssertEqual(confirmations, busyWhenActivated || ids.isEmpty ? [] : [ids])
                    }
                }
            }
        }
    }

    func testSimilarReviewLabelRetainsEachGroupsCountAndOptionalDate() {
        let dates: [Date?] = [nil, Date(timeIntervalSince1970: 1_600_000_000), Date(timeIntervalSince1970: 1_700_000_000)]
        for date in dates {
            for count in [1, 2, 17, 100] {
                let label = SimilarGroupReviewButton.reviewLabel(count: count, date: date)
                var parts = [L10n.string("Review"), L10n.format("%lld photos", count)]
                if let date { parts.append(Formatters.mediumDate(date)) }
                XCTAssertEqual(label, parts.joined(separator: ", "))
            }
        }
    }

    func testComparisonBarStacksBothControlGroupsAtNarrowAndAccessibilitySizes() throws {
        for type in [DynamicTypeSize.large, .accessibility1, .accessibility5] {
            for width: CGFloat in [100, 180, 320] {
                let layout = ComparisonActionLayout {
                    Color.red.frame(width: 80, height: 24)
                } actions: {
                    Color.blue.frame(width: 60, height: 30)
                }
                .environment(\.dynamicTypeSize, type)
                .frame(width: width)
                let image = try XCTUnwrap(ImageRenderer(content: layout).uiImage)
                if type.isAccessibilitySize || width < 140 + Spacing.sm * 2 {
                    XCTAssertGreaterThanOrEqual(image.size.height, 54)
                } else {
                    XCTAssertEqual(image.size.height, 30, accuracy: 1)
                }
            }
        }
    }

    func testComparisonPillFillIsIndependentOfTheUnderlyingPhoto() throws {
        func sample(_ color: Color, over backing: Color, scheme: ColorScheme) throws -> [UInt8] {
            let pill = ComparisonStatusPill(icon: "star.fill", text: "Keep", color: color, padding: 0)
                .background(backing)
                .environment(\.colorScheme, scheme)
            let renderer = ImageRenderer(content: pill)
            renderer.scale = 1
            let image = try XCTUnwrap(renderer.cgImage)
            // Sample three points from the left edge, before the icon and inside the capsule.
            let rect = CGRect(x: 3, y: CGFloat(image.height / 2), width: 1, height: 1)
            let pixel = try XCTUnwrap(image.cropping(to: rect))
            var rgba = [UInt8](repeating: 0, count: 4)
            try rgba.withUnsafeMutableBytes { buffer in
                let info = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
                let context = try XCTUnwrap(CGContext(data: buffer.baseAddress, width: 1, height: 1, bitsPerComponent: 8,
                                                      bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info))
                context.draw(pixel, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            }
            return rgba
        }
        for color in [Color.successFill, .destructiveFill] {
            for scheme in [ColorScheme.light, .dark] {
                let reference = try sample(color, over: .black, scheme: scheme)
                XCTAssertEqual(reference[3], 255)
                for backing in [Color.white, .yellow, .blue] {
                    XCTAssertEqual(try sample(color, over: backing, scheme: scheme), reference)
                }
            }
        }
    }
}
