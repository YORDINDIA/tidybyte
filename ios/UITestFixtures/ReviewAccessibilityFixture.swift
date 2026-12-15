#if DEBUG
import SwiftUI
import UIKit

/// Installed only by the review accessibility UI tests. Synthetic thumbnails
/// are cached before display so the local grid never needs Photos permission.
struct ReviewAccessibilityFixture: View {
    let example: String
    @State private var alternate = false
    @State private var selected = false
    @State private var cached = false
    @State private var result = ""

    private let revisionAssetId = "revision-fixture"
    private var revisionDate: Date { Date(timeIntervalSince1970: alternate ? 1_001 : 1_000) }

    private var asset: AssetSummary {
        AssetSummary(id: alternate ? "second.jpg" : "first.jpg", mediaType: .photo,
                     creationDate: Date(timeIntervalSince1970: alternate ? 1_700_000_000 : 1_600_000_000),
                     modificationDate: nil, pixelWidth: 200, pixelHeight: 100, duration: 0,
                     fileSize: alternate ? 7_000_000 : 2_000_000, filename: nil, isFavorite: false,
                     isBurst: false, burstIdentifier: nil, isLivePhoto: true, isScreenshot: false,
                     isLocallyAvailable: true)
    }

    var body: some View {
        VStack(spacing: 12) {
            switch example {
            case "albums":
                AlbumFooterFixture()
            case "live":
                LivePhotoReviewButton(asset: asset, disabled: false, review: preview) {
                    Color.gray
                }
                probe(.hint(alternate ? "2023" : "2020"))
            case "bursts":
                BurstCleanerView.compactSummary(for: burstModel)
                    .dynamicTypeSize(.accessibility5)
            case "activity":
                ForEach(["en_US", "de_DE", "fr_FR"], id: \.self) { identifier in
                    let start = Calendar.current.startOfDay(for: Date(timeIntervalSince1970: 1_700_000_000))
                    let event = CleanupEvent(kind: .swipe, itemCount: 2, freedBytes: 0,
                                             date: start.addingTimeInterval((alternate ? 13 : 12) * 3_600))
                    RecentCleanupRow(event: event, color: .blue)
                        .environment(\.locale, Locale(identifier: identifier))
                        .environment(\.formattingLocale, Locale(identifier: identifier))
                        .dynamicTypeSize(alternate ? .accessibility1 : .large)
                }
            case "stats":
                VStack {
                    SessionStatRow(icon: "trash", color: .red, label: "Deleted", value: "42")
                    Image(systemName: "trash")
                        .accessibilityLabel(Text(verbatim: "Reference image"))
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("sample-stats")
                .dynamicTypeSize(alternate ? .accessibility5 : .large)
                probe(.statRows)
            case "local":
                if cached {
                    SelectableMediaGridCell(asset: asset, isSelected: selected, itemName: "photo",
                                            onPreview: preview, onToggleSelection: { selected.toggle() })
                        .frame(width: 120, height: 120)
                }
                probe(.activate("Preview photo"))
            case "thumbnail-revision":
                if cached {
                    Text(verbatim: alternate ? "Edited photo" : "Original photo")
                        .font(.headline)
                    AsyncThumbnailView(assetId: revisionAssetId, modificationDate: revisionDate, photoService: .shared)
                        .frame(width: 220, height: 220)
                        .accessibilityLabel(Text(verbatim: "Thumbnail"))
                        .accessibilityIdentifier("revision-thumbnail")
                }
            case "cloud":
                let item = CloudMediaItem(id: asset.id, kind: alternate ? .video : .photo, createTime: nil,
                                         filename: asset.id, mimeType: alternate ? "video/mp4" : "image/jpeg",
                                         width: 200, height: 100, baseUrl: "", fileSize: asset.fileSize)
                CloudReviewTile(id: item.id, item: item, image: nil, badge: nil, selected: selected,
                                preview: preview, toggle: { selected.toggle() })
                probe(.activate(alternate ? "Preview video" : "Preview photo"))
            default:
                EmptyView()
            }
            Button {
                if example == "thumbnail-revision" {
                    Task { @MainActor in
                        let next = !alternate
                        await cacheRevision(edited: next)
                        alternate = next
                    }
                } else {
                    alternate.toggle()
                }
                selected = false
                result = ""
            } label: {
                Text(verbatim: "Next sample")
            }
            Text(verbatim: result).accessibilityIdentifier("probe-result")
        }
        .padding()
        .task {
            if example == "thumbnail-revision" {
                await cacheRevision(edited: false)
                cached = true
                return
            }
            guard example == "local" else { return }
            let image = UIGraphicsImageRenderer(size: CGSize(width: 2, height: 2)).image { $0.fill(CGRect(x: 0, y: 0, width: 2, height: 2)) }
            for id in ["first.jpg", "second.jpg"] {
                let key = ImageCache.key(for: id, size: CGSize(width: 200, height: 200))
                await ImageCache.shared.setImage(image, for: key)
            }
            cached = true
        }
    }

    private func cacheRevision(edited: Bool) async {
        let size = CGSize(width: 200, height: 200)
        let bounds = CGRect(origin: .zero, size: size)
        let image = UIGraphicsImageRenderer(size: size).image { context in
            let colors: [UIColor] = edited ? [.systemBlue, .systemTeal] : [.systemOrange, .systemPink]
            colors[0].setFill()
            context.fill(bounds)
            colors[1].setFill()
            context.cgContext.fillEllipse(in: bounds.insetBy(dx: 30, dy: 30))
        }
        let key = ImageCache.key(for: revisionAssetId,
                                 modificationDate: Date(timeIntervalSince1970: edited ? 1_001 : 1_000),
                                 size: size)
        await ImageCache.shared.setImage(image, for: key)
    }

    private var burstModel: BurstCleanerViewModel {
        let model = BurstCleanerViewModel()
        model.groups = (0..<(alternate ? 3 : 1)).map { index in
            BurstGroup(id: String(index), assets: [asset], bestAssetId: asset.id)
        }
        return model
    }

    private func preview() { result = "Opened " + asset.id }

    private func probe(_ operation: AccessibilityProbe.Operation) -> some View {
        AccessibilityProbe(operation: operation, report: { result = $0 })
            .frame(height: 44)
    }
}

/// XCTest taps inject touch events, and XCUIElement does not expose hints.
/// Ask the installed UIKit accessibility element itself for its default action
/// or hint. A missing element or an unhandled action is visible to the test.
private struct AccessibilityProbe: UIViewRepresentable {
    enum Operation {
        case hint(String), activate(String), statRows
    }

    let operation: Operation
    let report: (String) -> Void

    func makeUIView(context: Context) -> UIButton {
        let button = UIButton(type: .system)
        button.setTitle("Probe accessibility", for: .normal)
        return button
    }

    func updateUIView(_ button: UIButton, context: Context) {
        let identifier = UIAction.Identifier("probe")
        button.removeAction(identifiedBy: identifier, for: .touchUpInside)
        button.addAction(UIAction(identifier: identifier) { [weak button] _ in
            guard let window = button?.window else { return }
            var visited = Set<ObjectIdentifier>()
            var targets: [NSObject] = []
            func visit(_ node: NSObject) {
                guard visited.insert(ObjectIdentifier(node)).inserted, !node.accessibilityElementsHidden else { return }
                if node.isAccessibilityElement {
                    targets.append(node)
                    // For a focus traversal, an element represents its children.
                    if case .statRows = operation { return }
                }
                if let children = node.accessibilityElements as? [NSObject] {
                    children.forEach(visit)
                } else {
                    let count = node.accessibilityElementCount()
                    if count > 0, count != NSNotFound {
                        for index in 0..<count {
                            if let child = node.accessibilityElement(at: index) as? NSObject { visit(child) }
                        }
                    }
                    if let view = node as? UIView { view.subviews.forEach(visit) }
                }
            }
            visit(window)
            switch operation {
            case .statRows:
                let labels = targets.compactMap { element -> String? in
                    guard let label = element.accessibilityLabel,
                          ["Deleted", "42", "Trash", "Reference image"].contains(label)
                            || element.accessibilityTraits.contains(.image) else { return nil }
                    return "\(label)=\(element.accessibilityValue ?? "")"
                }
                report(labels.sorted().joined(separator: "|"))
            case .hint(let fragment), .activate(let fragment):
                guard let element = targets.first(where: {
                    $0.accessibilityTraits.contains(.button) && $0.accessibilityLabel?.contains(fragment) == true
                }) else {
                    report("Missing element")
                    return
                }
                if case .hint = operation {
                    report(element.accessibilityHint ?? "Missing hint")
                } else if !element.accessibilityActivate() {
                    report("Unhandled action")
                }
            }
        }, for: .touchUpInside)
    }
}
#endif
