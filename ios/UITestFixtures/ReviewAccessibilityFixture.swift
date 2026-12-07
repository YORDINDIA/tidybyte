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
                probe(labelContaining: alternate ? "2023" : "2020", readHint: true)
            case "bursts":
                BurstCleanerView.compactSummary(for: burstModel)
                    .dynamicTypeSize(.accessibility5)
            case "stats":
                VStack {
                    SessionStatRow(icon: "trash", color: .red, label: "Deleted", value: "42")
                    Image(systemName: "trash")
                        .accessibilityLabel(Text(verbatim: "Reference image"))
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("sample-stats")
                .dynamicTypeSize(alternate ? .accessibility5 : .large)
            case "local":
                if cached {
                    SelectableMediaGridCell(asset: asset, isSelected: selected, itemName: "photo",
                                            onPreview: preview, onToggleSelection: { selected.toggle() })
                        .frame(width: 120, height: 120)
                }
                probe(labelContaining: "Preview photo", readHint: false)
            case "cloud":
                let item = CloudMediaItem(id: asset.id, kind: alternate ? .video : .photo, createTime: nil,
                                         filename: asset.id, mimeType: alternate ? "video/mp4" : "image/jpeg",
                                         width: 200, height: 100, baseUrl: "", fileSize: asset.fileSize)
                CloudReviewTile(id: item.id, item: item, image: nil, badge: nil, selected: selected,
                                preview: preview, toggle: { selected.toggle() })
                probe(labelContaining: alternate ? "Preview video" : "Preview photo", readHint: false)
            default:
                EmptyView()
            }
            Button {
                alternate.toggle()
                selected = false
                result = ""
            } label: {
                Text(verbatim: "Next sample")
            }
            Text(verbatim: result).accessibilityIdentifier("probe-result")
        }
        .padding()
        .task {
            guard example == "local" else { return }
            let image = UIGraphicsImageRenderer(size: CGSize(width: 2, height: 2)).image { $0.fill(CGRect(x: 0, y: 0, width: 2, height: 2)) }
            for id in ["first.jpg", "second.jpg"] {
                let key = ImageCache.key(for: id, size: CGSize(width: 200, height: 200))
                await ImageCache.shared.setImage(image, for: key)
            }
            cached = true
        }
    }

    private var burstModel: BurstCleanerViewModel {
        let model = BurstCleanerViewModel()
        model.groups = (0..<(alternate ? 3 : 1)).map { index in
            BurstGroup(id: String(index), assets: [asset], bestAssetId: asset.id)
        }
        return model
    }

    private func preview() { result = "Opened " + asset.id }

    private func probe(labelContaining fragment: String, readHint: Bool) -> some View {
        AccessibilityProbe(fragment: fragment, readHint: readHint, report: { result = $0 })
            .frame(height: 44)
    }
}

/// XCTest taps inject touch events, and XCUIElement does not expose hints.
/// Ask the installed UIKit accessibility element itself for its default action
/// or hint. A missing element or an unhandled action is visible to the test.
private struct AccessibilityProbe: UIViewRepresentable {
    let fragment: String
    let readHint: Bool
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
            func find(_ node: NSObject) -> NSObject? {
                guard visited.insert(ObjectIdentifier(node)).inserted, !node.accessibilityElementsHidden else { return nil }
                if node.isAccessibilityElement, node.accessibilityTraits.contains(.button),
                   node.accessibilityLabel?.contains(fragment) == true { return node }
                if let children = node.accessibilityElements as? [NSObject] {
                    for child in children { if let found = find(child) { return found } }
                } else {
                    let count = node.accessibilityElementCount()
                    if count > 0, count != NSNotFound {
                        for index in 0..<count {
                            if let child = node.accessibilityElement(at: index) as? NSObject,
                               let found = find(child) { return found }
                        }
                    }
                    if let view = node as? UIView {
                        for child in view.subviews { if let found = find(child) { return found } }
                    }
                }
                return nil
            }
            guard let element = find(window) else {
                report("Missing element")
                return
            }
            if readHint {
                report(element.accessibilityHint ?? "Missing hint")
            } else if !element.accessibilityActivate() {
                report("Unhandled action")
            }
        }, for: .touchUpInside)
    }
}
#endif
