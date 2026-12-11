import PhotosUI
import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class LivePhotoRenderingTests: XCTestCase {
    private func window<V: View>(showing view: V) throws -> UIWindow {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view)
        window.isHidden = false
        window.layoutIfNeeded()
        return window
    }

    private func descendant<T: UIView>(_ type: T.Type, in view: UIView) -> T? {
        if let match = view as? T { return match }
        for child in view.subviews {
            if let match = descendant(type, in: child) { return match }
        }
        return nil
    }

    private func waitForLayout(_ condition: () -> Bool) async -> Bool {
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(3))
        while !condition() && clock.now < deadline {
            try? await Task.sleep(for: .milliseconds(20))
        }
        return condition()
    }

    func testStillStaysMountedAndAlignedWithThePlayerThroughPlaybackZoomAndPan() async throws {
        let state = CanvasState()
        let window = try window(showing: MountedCanvas(state: state))
        defer { window.isHidden = true }
        let ready = await waitForLayout {
            guard let still = self.descendant(StillView.self, in: window) else { return false }
            let rect = still.convert(still.bounds, to: window)
            return abs(rect.width - 84) < 1 && abs(rect.height - 56) < 1
        }
        XCTAssertTrue(ready)
        let still = try XCTUnwrap(descendant(StillView.self, in: window))
        func bounds(_ view: UIView) -> CGRect { view.convert(view.bounds, to: window) }
        let original = bounds(still)

        for scale: CGFloat in [1, 1.5, 2] {
            for offset in [CGSize.zero, CGSize(width: 13, height: -7)] {
                state.scale = scale
                state.offset = offset
                state.play = true
                let aligned = await waitForLayout {
                    guard let player = self.descendant(PHLivePhotoView.self, in: window) else { return false }
                    let a = bounds(still), b = bounds(player)
                    return abs(a.width - original.width * scale) < 1 && abs(a.height - original.height * scale) < 1
                        && abs(a.midX - original.midX - offset.width) < 1 && abs(a.midY - original.midY - offset.height) < 1
                        && abs(a.midX - b.midX) < 1 && abs(a.midY - b.midY) < 1
                        && abs(a.width - b.width) < 1 && abs(a.height - b.height) < 1
                }
                XCTAssertTrue(aligned, "scale \(scale), offset \(offset)")
                let player = try XCTUnwrap(descendant(PHLivePhotoView.self, in: window))
                XCTAssertEqual(player.backgroundColor, .clear)
                XCTAssertNil(player.livePhoto)
                let center = CGPoint(x: bounds(still).midX, y: bounds(still).midY)
                let pixel = samplePixel(window, at: center)
                XCTAssertGreaterThan(pixel[0], 200)
                XCTAssertLessThan(pixel[1], 60)
                XCTAssertLessThan(pixel[2], 60)
                let hit = try XCTUnwrap(window.hitTest(center, with: nil))
                XCTAssertFalse(hit === player || hit.isDescendant(of: player))
                XCTAssertTrue(descendant(StillView.self, in: window) === still)

                state.play = false
                let stopped = await waitForLayout { self.descendant(PHLivePhotoView.self, in: window) == nil }
                XCTAssertTrue(stopped)
                XCTAssertTrue(descendant(StillView.self, in: window) === still)
            }
        }
    }

    private func solid(_ color: UIColor) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 12, height: 8)).image { context in
            color.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 12, height: 8))
        }
    }

    // Render one pixel of the mounted SwiftUI view into explicit RGBA.
    private func samplePixel(_ view: UIView, at point: CGPoint) -> [UInt8] {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let sample = UIGraphicsImageRenderer(size: CGSize(width: 1, height: 1), format: format).image { context in
            context.cgContext.translateBy(x: -point.x, y: -point.y)
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: true)
        }
        var pixel: [UInt8] = [0, 0, 0, 0]
        pixel.withUnsafeMutableBytes { bytes in
            let info = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
            if let image = sample.cgImage, let context = CGContext(data: bytes.baseAddress, width: 1, height: 1,
                bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info) {
                context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            }
        }
        return pixel
    }

    func testMountedThumbnailSwitchesCropModeAndSizeWithoutChangingTheAsset() async throws {
        let state = ThumbnailState()
        let id = UUID().uuidString
        let small = CGSize(width: 96, height: 96), large = CGSize(width: 420, height: 320)
        let variants: [(CGSize, ContentMode, UIColor, Int)] = [
            (small, .fill, .red, 0), (small, .fit, .green, 1),
            (large, .fill, .blue, 2), (large, .fit, .red, 0)
        ]
        // Populate the cache with distinct decoded images before mounting. No
        // Photos-library lookup is needed for any of the transitions.
        let ordered = [2, 3, 0, 1] // Large fills may evict a superseded small fill.
        for index in ordered {
            let (size, mode, color, _) = variants[index]
            let thumbnail = AsyncThumbnailView(assetId: id, photoService: .shared, targetSize: size, contentMode: mode)
            XCTAssertEqual(thumbnail.photoContentMode, mode == .fit ? .aspectFit : .aspectFill)
            await ImageCache.shared.setImage(solid(color), for: thumbnail.cacheKey)
        }
        let window = try window(showing: MountedThumbnail(state: state, assetId: id))
        defer { window.isHidden = true }
        let host = try XCTUnwrap(window.rootViewController?.view)
        for indices in [[0, 1, 2, 3], [3, 2, 1, 0]] {
            for index in indices {
                let (size, mode, _, channel) = variants[index]
                state.size = size
                state.mode = mode
                let updated = await waitForLayout {
                    let pixel = self.samplePixel(host, at: CGPoint(x: host.bounds.midX, y: host.bounds.midY))
                    return pixel[channel] > 200 && (0..<3).allSatisfy { $0 == channel || pixel[$0] < 60 }
                }
                XCTAssertTrue(updated, "thumbnail variant \(index)")
            }
        }
        await ImageCache.shared.removeAllVariants(of: id)
    }

    func testMountedThumbnailRefreshesWhenModificationDateChangesWithTheSameID() async throws {
        let state = ThumbnailState()
        let id = UUID().uuidString
        let original = Date(timeIntervalSince1970: 1_000)
        let edited = Date(timeIntervalSince1970: 1_001)
        state.modificationDate = original
        let originalKey = ImageCache.key(for: id, modificationDate: original, size: state.size)
        await ImageCache.shared.setImage(solid(.red), for: originalKey)

        let window = try window(showing: MountedThumbnail(state: state, assetId: id))
        defer { window.isHidden = true }
        let host = try XCTUnwrap(window.rootViewController?.view)
        func waitForColor(channel: Int) async -> Bool {
            await waitForLayout {
                let pixel = self.samplePixel(host, at: CGPoint(x: host.bounds.midX, y: host.bounds.midY))
                return pixel[channel] > 200 && (0..<3).allSatisfy { $0 == channel || pixel[$0] < 60 }
            }
        }

        let originalAppeared = await waitForColor(channel: 0)
        XCTAssertTrue(originalAppeared)
        let editedKey = ImageCache.key(for: id, modificationDate: edited, size: state.size)
        await ImageCache.shared.setImage(solid(.blue), for: editedKey)
        state.modificationDate = edited
        let editedAppeared = await waitForColor(channel: 2)
        XCTAssertTrue(editedAppeared, "Same asset ID must render the edited image")
        await ImageCache.shared.removeAllVariants(of: id)
    }

    func testOuterCardPlaybackActionActivatesOnlyForLeadingLivePhotosAndVideos() async throws {
        for isTop in [false, true] {
            for type in [MediaType.photo, .video] {
                for isLive in [false, true] {
                    var activations = 0
                    let action = SwipeCardDeck.playbackAction(isTop: isTop, mediaType: type, isLivePhoto: isLive) {
                        activations += 1
                    }
                    if isTop && (isLive || type == .video) {
                        let button = try XCTUnwrap(action)
                        let window = try window(showing: button.buttonStyle(ActivateOnAppearance()))
                        let activated = await waitForLayout { activations == 1 }
                        window.isHidden = true
                        XCTAssertTrue(activated)
                    } else {
                        XCTAssertNil(action)
                        XCTAssertEqual(activations, 0)
                    }
                }
            }
        }
    }

    func testReusedPlayerAppliesEachBackgroundAndRetriesOnlyWhileActive() async {
        for active in [false, true] {
            let view = PHLivePhotoView()
            let coordinator = LivePhotoPlayerView.Coordinator()
            var requested: [String] = []
            for color: UIColor in [.black, .clear, .red, .clear] {
                for id in ["a", "b", "b"] {
                    let page = LivePhotoPlayerView(assetId: id, photoService: .shared, isActive: active, backgroundColor: color)
                    let before = requested.count
                    page.update(view, coordinator: coordinator) { id, _ in
                        requested.append(id)
                        return nil
                    }
                    await coordinator.loadTask?.value
                    XCTAssertEqual(requested.count, before + (active ? 1 : 0))
                    if active { XCTAssertEqual(requested.last, id) }
                    XCTAssertEqual(view.backgroundColor, color)
                    XCTAssertNil(view.livePhoto)
                    XCTAssertNil(coordinator.loadedAssetId)
                    XCTAssertFalse(coordinator.hasAutoPlayed)
                }
            }
        }
    }
}

@MainActor @Observable
private final class CanvasState {
    var scale: CGFloat = 1
    var offset = CGSize.zero
    var play = false
}

private final class StillView: UIView {}

private struct Still: UIViewRepresentable {
    func makeUIView(context: Context) -> StillView {
        let view = StillView()
        view.backgroundColor = .red
        return view
    }
    func updateUIView(_ view: StillView, context: Context) {}
}

private struct MountedCanvas: View {
    let state: CanvasState
    var body: some View {
        SwipePhotoCanvas(size: CGSize(width: 84, height: 56), scale: state.scale, offset: state.offset) {
            Still()
        } playback: {
            if state.play {
                LivePhotoPlayerView(assetId: "synthetic", photoService: .shared, isActive: false, backgroundColor: .clear)
            }
        }
    }
}


@MainActor @Observable
private final class ThumbnailState {
    var size = CGSize(width: 96, height: 96)
    var mode = ContentMode.fill
    var modificationDate: Date?
}

private struct MountedThumbnail: View {
    let state: ThumbnailState
    let assetId: String
    var body: some View {
        AsyncThumbnailView(assetId: assetId, modificationDate: state.modificationDate, photoService: .shared, targetSize: state.size, contentMode: state.mode)
            .frame(width: 72, height: 72)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .ignoresSafeArea()
    }
}


private struct ActivateOnAppearance: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.onAppear { configuration.trigger() }
    }
}
