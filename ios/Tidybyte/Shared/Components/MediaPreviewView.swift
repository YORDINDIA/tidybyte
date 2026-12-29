import AVKit
import SwiftUI

/// An optional extra action shown in `MediaPreviewView`'s bottom bar (e.g.
/// "Review with Swipe"). The handler runs and then the preview dismisses, so
/// the presenting screen can react in `fullScreenCover`'s `onDismiss` to
/// navigate without fighting the cover's own dismissal animation.
struct AccessoryAction {
    let title: LocalizedStringKey
    let systemImage: String
    let handler: @MainActor () -> Void
}

/// Full-screen, horizontally-paged media viewer shared across the cleanup
/// screens. Shows photos (pinch- and double-tap-to-zoom), plays videos, and
/// plays Live Photos, with a top "i of N" bar and a bottom metadata card +
/// Delete action. Intentionally **ViewModel-agnostic**: it takes a plain
/// `[AssetSummary]` (or a closure that re-reads the caller's view model), a
/// start index, the `PhotoLibraryService`, and an optional `onDelete`
/// callback — so any screen can adopt it.
///
/// Clamps the page index after a delete and works for any media type. It reads the paged list **live**: either
/// the caller's `assets` array (recomputed by the caller each render) or an
/// `assetsProvider` closure that re-reads the presenting screen's view model.
/// When the caller's `onDelete` mutates the underlying source the preview
/// re-renders against the fresh list instead of a stale snapshot, and
/// `.onChange(of: assets)` fires because the list is re-evaluated per render
/// (COMP-05). Only the page cursor (`currentIndex`) is local state, re-clamped
/// via `.onChange(of: assets)` and after each delete.
struct MediaPreviewView: View {
    let photoService: PhotoLibraryService
    /// D5: returns whether the item actually left the caller's list, so the
    /// preview only celebrates real deletions.
    var onDelete: (@MainActor (AssetSummary) async -> Bool)?
    var accessory: AccessoryAction?
    /// Replace-flow Originals Kept alert (photo/video compression). Off by
    /// default so non-replace callers are unaffected; a replace screen passes a
    /// LIVE PROVIDER (`{ !viewModel.keptOriginals.isEmpty }`) plus its
    /// retry/remove handlers.
    ///
    /// A provider rather than a `Bool`: a stored value is fixed at construction
    /// and only updates if SwiftUI happens to re-invoke the cover's content
    /// closure, so a compression finishing while the preview is open could leave
    /// the alert hidden. Reading it here registers the observation dependency,
    /// exactly like `assetsProvider`.
    var showOriginalsKept: (() -> Bool)?
    var onRetryRemovingOriginals: (() -> Void)?
    var onRemoveCopies: (() -> Void)?
    var onKeepBoth: (() -> Void)?

    @Environment(\.dismiss) private var dismiss
    /// Read by the formatted values below: the environment is what makes this
    /// row re-render on a language change. `Formatters` resolves against
    /// `Locale.current` on its own, which never changes.
    @Environment(\.formattingLocale) private var locale
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    private let staticAssets: [AssetSummary]?
    private let assetsProvider: (() -> [AssetSummary])?
    @State private var currentIndex: Int
    @State private var showDeleteConfirm = false
    @State private var isDeleting = false
    @State private var showChrome = true
    /// The video the trim editor is open for.
    @State private var trimTarget: AssetSummary?
    @State private var toast: ToastMessage?

    /// The live paged list: the provider closure when given (re-read every
    /// render so deletes elsewhere re-render the pager), else the static array.
    private var assets: [AssetSummary] {
        assetsProvider?() ?? staticAssets ?? []
    }

    init(
        assets: [AssetSummary],
        startIndex: Int,
        photoService: PhotoLibraryService,
        onDelete: (@MainActor (AssetSummary) async -> Bool)? = nil,
        accessory: AccessoryAction? = nil,
        showOriginalsKept: (() -> Bool)? = nil,
        onRetryRemovingOriginals: (() -> Void)? = nil,
        onRemoveCopies: (() -> Void)? = nil,
        onKeepBoth: (() -> Void)? = nil
    ) {
        self.photoService = photoService
        self.onDelete = onDelete
        self.accessory = accessory
        self.showOriginalsKept = showOriginalsKept
        self.onRetryRemovingOriginals = onRetryRemovingOriginals
        self.onRemoveCopies = onRemoveCopies
        self.onKeepBoth = onKeepBoth
        self.staticAssets = assets
        self.assetsProvider = nil
        let clamped = max(0, min(startIndex, max(0, assets.count - 1)))
        _currentIndex = State(initialValue: clamped)
    }

    init(
        assetsProvider: @escaping () -> [AssetSummary],
        startIndex: Int,
        photoService: PhotoLibraryService,
        onDelete: (@MainActor (AssetSummary) async -> Bool)? = nil,
        accessory: AccessoryAction? = nil,
        showOriginalsKept: (() -> Bool)? = nil,
        onRetryRemovingOriginals: (() -> Void)? = nil,
        onRemoveCopies: (() -> Void)? = nil,
        onKeepBoth: (() -> Void)? = nil
    ) {
        self.photoService = photoService
        self.onDelete = onDelete
        self.accessory = accessory
        self.showOriginalsKept = showOriginalsKept
        self.onRetryRemovingOriginals = onRetryRemovingOriginals
        self.onRemoveCopies = onRemoveCopies
        self.onKeepBoth = onKeepBoth
        self.staticAssets = nil
        self.assetsProvider = assetsProvider
        let initial = assetsProvider()
        let clamped = max(0, min(startIndex, max(0, initial.count - 1)))
        _currentIndex = State(initialValue: clamped)
    }

    /// Reading the provider while constructing the alert registers the cover's
    /// observation of the presenting tool, even if the cover itself stays open.
    var originalsKeptPresentation: Binding<Bool> { .constant(showOriginalsKept?() ?? false) }

    var body: some View {
        // Read the live list once per evaluation and hand it down: the provider
        // can be a filter over the caller's whole list, and each read used to
        // run it again (body, topBar, pager, current item, onChange).
        let current = self.assets
        return ZStack {
            Color.black.ignoresSafeArea()
            if current.isEmpty {
                emptyState
            } else {
                contentView(assets: current)
            }
        }
        .statusBarHidden()
        .preferredColorScheme(.dark)
    }

    // MARK: - Content

    private func contentView(assets: [AssetSummary]) -> some View {
        // A delete shortens the list before `currentIndex` is corrected, so one
        // render would otherwise use a page that no longer exists.
        let current = PreviewPage.clampedIndex(currentIndex, count: assets.count)
        return VStack(spacing: 0) {
            if showChrome {
                topBar(current: current, count: assets.count)
                    .padding(.horizontal, Spacing.lg)
                    .padding(.top, Spacing.sm)
            }

            pagedViewer(assets: assets, current: current)
                .contentShape(Rectangle())
                .onTapGesture {
                    withAnimation(.easeInOut(duration: 0.2)) {
                        showChrome.toggle()
                    }
                }

            Spacer(minLength: 0)

            if showChrome {
                metadataAndActions(item: Self.item(at: current, in: assets))
            }
        }
        .alert("Delete Item?", isPresented: $showDeleteConfirm) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) {
                HapticHelper.notification(.warning)
                Task { await performDelete() }
            }
        } message: {
            Text("This deletes this item from your photo library. \(CleanupDeletion.recoverableNote)")
        }
        // Replace flows only: the list-level alert cannot present over this
        // cover, so the cover shows it.
        // No settable state backs this condition — keptOriginals is VM-owned —
        // so a constant binding, re-read from the live provider every render.
        .originalsKeptAlert(
            isPresented: originalsKeptPresentation,
            onTryAgain: { onRetryRemovingOriginals?() },
            onRemoveCopies: { onRemoveCopies?() },
            onKeepBoth: onKeepBoth
        )
        .fullScreenCover(item: $trimTarget) { original in
            VideoTrimEditorView(
                asset: original,
                // Replace deletes through the caller's own Delete, so its list,
                // stats and ledger update as for any delete. shortcut: the ledger
                // then counts the whole original, not original minus clip; pass
                // the freed size through `onDelete` if that matters.
                deleteOriginal: onDelete.map { delete in { _ in await delete(original) } },
                onFinish: { outcome in
                    toast = .success(text: outcome.message, systemImage: "scissors")
                }
            )
        }
        .toast($toast)
        .onChange(of: assets) { _, newAssets in
            if newAssets.isEmpty {
                dismiss()
            } else if currentIndex >= newAssets.count {
                currentIndex = newAssets.count - 1
            }
        }
    }

    private func topBar(current: Int, count: Int) -> some View {
        HStack {
            Button {
                HapticHelper.impact(.light)
                dismiss()
            } label: {
                Image(systemName: "xmark")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.white)
                    .frame(minWidth: 44, minHeight: 44)
                    .background(.white.opacity(0.12), in: Circle())
            }
            .accessibilityLabel("Close preview")

            Spacer()

            Text("\(current + 1) of \(count)")
                .font(.subheadline.bold())
                .foregroundStyle(.white)
                .padding(.horizontal, Spacing.md)
                .padding(.vertical, Spacing.xs)
                .background(.white.opacity(0.12), in: Capsule())
        }
    }

    private func pagedViewer(assets: [AssetSummary], current: Int) -> some View {
        // Read live: the pager can ask for the selection right after it set it.
        let count = assets.count
        let selection = Binding(
            get: { PreviewPage.clampedIndex(currentIndex, count: count) },
            set: { currentIndex = $0 }
        )
        return TabView(selection: selection) {
            // Pages keep the asset id as their identity (a delete slides the
            // next page in rather than re-using this one). `PreviewPage.pages`
            // pairs each asset with its index on demand, so no array of copied
            // assets is built per render.
            ForEach(PreviewPage.pages(of: assets), id: \.asset.id) { page in
                pageContent(for: page.asset, index: page.index, current: current)
                    .tag(page.index)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
    }

    @ViewBuilder
    private func pageContent(for asset: AssetSummary, index: Int, current: Int) -> some View {
        if asset.mediaType == .video {
            VideoPlayerPageView(
                assetId: asset.id,
                photoService: photoService,
                // Stops under the trim editor, which plays its own copy.
                isActive: index == current && trimTarget == nil
            )
        } else if asset.isLivePhoto {
            // COMP-14: pass page activity so the player tears down (nils its
            // live photo) as soon as the page stops being the visible one —
            // `dismantleUIView` alone never fires for off-screen pager pages.
            LivePhotoPlayerView(
                assetId: asset.id,
                photoService: photoService,
                targetSize: CGSize(width: 1200, height: 1200),
                isActive: index == current
            )
        } else {
            // The neighbours stay loaded so a page swipe shows a photo at once.
            ZoomableImageView(
                assetId: asset.id,
                photoService: photoService,
                isActive: PreviewPage.isNear(index, current: current)
            )
        }
    }

    private func metadataAndActions(item: AssetSummary?) -> some View {
        VStack(spacing: Spacing.md) {
            if let item {
                metadataCard(for: item)
            }
            actionBar(item: item)
        }
        .padding(.horizontal, Spacing.lg)
        .padding(.bottom, Spacing.lg)
    }

    @ViewBuilder
    private func metadataCard(for asset: AssetSummary) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            if let filename = asset.filename, !filename.isEmpty {
                Text(filename)
                    .font(.subheadline.bold())
                    .foregroundStyle(.white)
                    .lineLimit(1)
            }
            if let date = asset.creationDate {
                Text(Formatters.dateTime(date, in: locale))
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.85))
            }
            // Stacks at accessibility sizes: three labels side by side clip there.
            let row = dynamicTypeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: Spacing.xs))
                : AnyLayout(HStackLayout(spacing: Spacing.md))
            row {
                Label(asset.resolution, systemImage: "rectangle.grid.1x2")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.7))
                Label(asset.displaySize, systemImage: "internaldrive")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.7))
                if asset.mediaType == .video, !asset.formattedDuration.isEmpty {
                    Label(asset.formattedDuration, systemImage: "clock")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.7))
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Spacing.md)
        .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: CornerRadius.large))
    }

    private func actionBar(item: AssetSummary?) -> some View {
        let hasCurrentItem = item != nil
        // Buttons stack at accessibility sizes so each label keeps its full width.
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: Spacing.sm))
            : AnyLayout(HStackLayout(spacing: Spacing.sm))
        return layout {
            Button {
                HapticHelper.impact(.light)
                dismiss()
            } label: {
                Text("Done")
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, Spacing.md)
                    .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                    .foregroundStyle(.white)
            }
            .scaleOnPress()

            if let accessory {
                Button {
                    HapticHelper.impact(.light)
                    accessory.handler()
                    dismiss()
                } label: {
                    Label(accessory.title, systemImage: accessory.systemImage)
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Spacing.md)
                        .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                        .foregroundStyle(.white)
                }
                .scaleOnPress()
            }

            // Only screens that can delete offer Trim: Replace Original needs
            // their Delete to take the original out of their list.
            if onDelete != nil, let item, item.mediaType == .video {
                Button {
                    HapticHelper.impact(.light)
                    trimTarget = item
                } label: {
                    Label("Trim", systemImage: "scissors")
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Spacing.md)
                        .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                        .foregroundStyle(.white)
                }
                .scaleOnPress()
                .disabled(isDeleting)
                .accessibilityLabel("Trim Video")
            }

            if onDelete != nil {
                Button(role: .destructive) {
                    HapticHelper.impact(.medium)
                    showDeleteConfirm = true
                } label: {
                    Text("Delete")
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, Spacing.md)
                        .background(Color.red.opacity(0.85), in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                        .foregroundStyle(.white)
                }
                .scaleOnPress()
                .disabled(!hasCurrentItem || isDeleting)
                .accessibilityLabel("Delete item")
            }
        }
    }

    private var emptyState: some View {
        PreviewEmptyState(title: "No more items")
    }

    // MARK: - State

    /// Read live, for actions that run after the render (a delete).
    private var currentItem: AssetSummary? {
        Self.item(at: currentIndex, in: assets)
    }

    /// The asset at `index`, or `nil` when the cursor is outside the list.
    static func item(at index: Int, in assets: [AssetSummary]) -> AssetSummary? {
        guard index >= 0, index < assets.count else { return nil }
        return assets[index]
    }

    // MARK: - Actions

    private func performDelete() async {
        guard let item = currentItem, let onDelete, !isDeleting else { return }
        isDeleting = true
        let deletedIndex = currentIndex
        // D5: `onDelete` reports whether the item actually left the caller's
        // list — VMs catch their own errors, so without this the success
        // haptic fired even on a failed delete (and the pager advanced past
        // an item that still exists).
        let deleted = await onDelete(item)
        if deleted {
            HapticHelper.notification(.success)
        }
        isDeleting = false
        guard deleted else { return }
        // `assets` is the caller's recomputed list (item now removed). Clamp the
        // cursor; the `.onChange(of: assets)` re-clamps/dismisses once the fresh
        // array arrives, covering the main-actor render timing either way.
        if assets.isEmpty {
            dismiss()
        } else {
            currentIndex = max(0, min(deletedIndex, assets.count - 1))
        }
    }
}

// MARK: - Pager data

/// One pager page: an asset and its position.
struct PreviewPage {
    let index: Int
    let asset: AssetSummary

    /// The pager's pages, built on demand. The result is a lazy view over the
    /// array, so no copy of the assets is made per render, where
    /// `Array(assets.enumerated())` copied every asset each time.
    static func pages(of assets: [AssetSummary]) -> LazyMapCollection<Range<Int>, PreviewPage> {
        assets.indices.lazy.map { PreviewPage(index: $0, asset: assets[$0]) }
    }

    /// `index` moved into a list of `count` pages (0 when it is empty).
    static func clampedIndex(_ index: Int, count: Int) -> Int {
        max(0, min(index, count - 1))
    }

    /// Whether a page is the visible one or right beside it.
    static func isNear(_ index: Int, current: Int) -> Bool {
        abs(index - current) <= 1
    }
}

// MARK: - Zoomable photo page

/// A pinch- and double-tap-zoomable full-size photo, backed by `UIScrollView`
/// so zoom/pan coexists with the enclosing `TabView` page gesture (the scroll
/// view consumes the pan only while zoomed in; at minimum zoom the page swipe
/// takes over). Loads a high-resolution image directly via the service —
/// deliberately **not** through `ImageCache.shared`, whose entries are keyed
/// for 200px thumbnails.
struct ZoomableImageView: UIViewRepresentable {
    let assetId: String
    let photoService: PhotoLibraryService
    var targetSize: CGSize = CGSize(width: 2048, height: 2048)
    /// False drops the image. A pager never dismantles its off-screen pages, so
    /// each visited photo would otherwise keep its full decode.
    var isActive = true

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> CenteringScrollView {
        let scrollView = CenteringScrollView()
        scrollView.configure()
        return scrollView
    }

    func updateUIView(_ scrollView: CenteringScrollView, context: Context) {
        update(scrollView, coordinator: context.coordinator) { id, size in
            await photoService.loadImage(for: id, targetSize: size, contentMode: .aspectFit)
        }
    }

    func update(
        _ scrollView: CenteringScrollView, coordinator: Coordinator,
        load: @escaping @MainActor (String, CGSize) async -> UIImage?
    ) {
        guard isActive else {
            coordinator.cancelLoads()
            coordinator.loadedAssetId = nil
            scrollView.setImage(nil)
            return
        }
        guard coordinator.loadedAssetId != assetId else { return }
        coordinator.cancelLoads()
        coordinator.loadedAssetId = assetId
        scrollView.setImage(nil)
        // At rest `targetSize` is enough. Zooming in needs more pixels, held only
        // while zoomed.
        scrollView.onZoomChange = { [assetId, weak scrollView, weak coordinator] isZoomedIn in
            coordinator?.sharpTask?.cancel()
            coordinator?.sharpTask = nil
            guard isZoomedIn, let coordinator, let scrollView else { return }
            let edge = PhotoLibraryService.maxDecodedEdge
            coordinator.sharpTask = Task { @MainActor in
                let image = await load(assetId, CGSize(width: edge, height: edge))
                guard !Task.isCancelled, coordinator.loadedAssetId == assetId, let image else { return }
                scrollView.sharpen(with: image)
            }
        }
        coordinator.loadTask = Task { @MainActor in
            let image = await load(assetId, targetSize)
            guard !Task.isCancelled, coordinator.loadedAssetId == assetId else { return }
            scrollView.setImage(image)
            // A failed load can retry on the next render.
            if image == nil { coordinator.loadedAssetId = nil }
        }
    }

    static func dismantleUIView(_ uiView: CenteringScrollView, coordinator: Coordinator) {
        coordinator.cancelLoads()
        uiView.setImage(nil)
    }

    @MainActor
    final class Coordinator {
        fileprivate var loadedAssetId: String?
        fileprivate(set) var loadTask: Task<Void, Never>?
        fileprivate(set) var sharpTask: Task<Void, Never>?

        fileprivate func cancelLoads() {
            loadTask?.cancel()
            loadTask = nil
            sharpTask?.cancel()
            sharpTask = nil
        }
    }
}

/// `UIScrollView` subclass that displays one image at its natural aspect ratio,
/// fully visible and centered with black letterbox/pillarbox bars, and supports
/// pinch / double-tap zoom. Acts as its own delegate.
///
/// The image view is sized to the image's pixel dimensions (not the scroll
/// bounds), and `minimumZoomScale` is the scale that makes the whole image fit —
/// so at rest the complete photo is shown, and zooming/panning operate on the
/// image itself rather than on a bounds-sized frame padded with empty space
/// (the previous approach, which made zoom focal points and panning misbehave).
final class CenteringScrollView: UIScrollView, UIScrollViewDelegate {
    let imageView = UIImageView()
    /// Set when a new image is installed; consumed once bounds are known so the
    /// initial fit happens even if the view isn't laid out yet (off-screen page).
    private var needsInitialFit = false
    /// The image the content is sized to. `imageView` shows a sharper decode of
    /// the same photo while zoomed in.
    private var restingImage: UIImage?
    private var isZoomedIn = false
    /// Called when the user zooms in from the fitted size, and back out to it.
    var onZoomChange: ((Bool) -> Void)?

    func configure() {
        delegate = self
        minimumZoomScale = 1
        maximumZoomScale = 1
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        backgroundColor = .black
        contentInsetAdjustmentBehavior = .never
        bouncesZoom = true
        decelerationRate = .fast

        imageView.contentMode = .scaleAspectFit
        imageView.backgroundColor = .clear
        addSubview(imageView)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        addGestureRecognizer(doubleTap)
    }

    /// Installs a freshly-loaded image (or clears it). Sizes the content to the
    /// image's natural dimensions and schedules a fit-to-bounds reset.
    func setImage(_ image: UIImage?) {
        restingImage = image
        isZoomedIn = false
        imageView.image = image
        guard let image, image.size.width > 0, image.size.height > 0 else {
            contentSize = .zero
            needsInitialFit = false
            return
        }
        // Reset any prior zoom from a recycled view, then size to the image.
        minimumZoomScale = 1
        maximumZoomScale = 1
        zoomScale = 1
        imageView.frame = CGRect(origin: .zero, size: image.size)
        contentSize = image.size
        needsInitialFit = true
        setNeedsLayout()
        fitIfNeeded()
    }

    /// Swaps in a sharper decode of the same photo without moving the zoom: the
    /// image view keeps its frame and scales the new image into it.
    func sharpen(with image: UIImage) {
        guard isZoomedIn, let restingImage,
              image.size.width * image.scale > restingImage.size.width * restingImage.scale else { return }
        imageView.image = image
    }

    /// The zoom scale at which the whole image fits inside the current bounds.
    private var fitScale: CGFloat {
        guard let image = restingImage,
              image.size.width > 0, image.size.height > 0,
              bounds.width > 0, bounds.height > 0 else { return 1 }
        return min(bounds.width / image.size.width, bounds.height / image.size.height)
    }

    private func fitIfNeeded() {
        guard needsInitialFit, imageView.image != nil,
              bounds.width > 0, bounds.height > 0 else { return }
        let scale = fitScale
        minimumZoomScale = scale
        maximumZoomScale = scale * 4
        zoomScale = scale
        needsInitialFit = false
        centerImage()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if needsInitialFit {
            fitIfNeeded()
        } else if imageView.image != nil, abs(zoomScale - minimumZoomScale) < 0.0001 {
            // Already fitted and the user isn't zoomed in: keep it fitted across
            // bounds changes (e.g. rotation) without fighting an active zoom.
            let scale = fitScale
            if abs(minimumZoomScale - scale) > 0.0001 {
                minimumZoomScale = scale
                maximumZoomScale = scale * 4
                zoomScale = scale
            }
        }
        centerImage()
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        centerImage()
        let zoomedIn = restingImage != nil && !needsInitialFit && zoomScale > minimumZoomScale + 0.0001
        guard zoomedIn != isZoomedIn else { return }
        isZoomedIn = zoomedIn
        if !zoomedIn { imageView.image = restingImage }
        onZoomChange?(zoomedIn)
    }

    /// Centers the (possibly smaller-than-bounds) content with symmetric insets —
    /// this is what produces the black bars when the image doesn't fill the frame.
    private func centerImage() {
        let offsetX = max((bounds.width - contentSize.width) * 0.5, 0)
        let offsetY = max((bounds.height - contentSize.height) * 0.5, 0)
        contentInset = UIEdgeInsets(top: offsetY, left: offsetX, bottom: offsetY, right: offsetX)
    }

    @objc private func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
        if zoomScale > minimumZoomScale + 0.0001 {
            setZoomScale(minimumZoomScale, animated: true)
        } else {
            let target = min(maximumZoomScale, minimumZoomScale * 3)
            let point = gesture.location(in: imageView)
            let width = bounds.width / target
            let height = bounds.height / target
            zoom(to: CGRect(x: point.x - width / 2, y: point.y - height / 2, width: width, height: height), animated: true)
        }
    }
}

// MARK: - Video page

/// Plays a video asset with AVKit's standard transport controls. Loads the
/// `AVPlayerItem` lazily via the service, auto-plays only while it is the
/// active page, pauses when scrolled off, and tears the player down on
/// disappear so neighbouring pages in the pager don't pin decode buffers.
struct VideoPlayerPageView: View {
    let assetId: String
    let photoService: PhotoLibraryService
    let isActive: Bool

    @State private var player: AVPlayer?
    @State private var loadFailed = false
    /// Bumped when a torn-down page becomes active again. `assetId` alone is a
    /// stable task id, so D6's teardown (`player = nil`) would otherwise never
    /// be followed by a reload: the page would render its spinner forever.
    @State private var reloadToken = 0

    var body: some View {
        ZStack {
            Color.black
            if let player {
                VideoPlayer(player: player)
            } else if loadFailed {
                unavailable
            } else {
                ProgressView()
                    .tint(.white)
            }
        }
        .task(id: "\(assetId)#\(reloadToken)") {
            loadFailed = false
            let box = await photoService.loadPlayerItem(for: assetId)
            guard !Task.isCancelled else { return }
            if let box {
                let newPlayer = AVPlayer(playerItem: box.value)
                player = newPlayer
                if isActive { newPlayer.play() }
            } else {
                loadFailed = true
            }
        }
        .onChange(of: isActive) { _, active in
            if active {
                if let player {
                    player.play()
                } else {
                    // D6 tore the player down while this page was off-screen —
                    // reload it (see reloadToken).
                    loadFailed = false
                    reloadToken += 1
                }
            } else {
                player?.pause()
                // D6: an inactive page in a TabView pager never gets
                // `onDisappear` — unload here so swiping through a video list
                // doesn't accumulate paused AVPlayerItems holding decoded
                // resources. Reloading on reactivation is cheap.
                player?.replaceCurrentItem(with: nil)
                player = nil
            }
        }
        .onDisappear {
            player?.pause()
            player?.replaceCurrentItem(with: nil)
            player = nil
            loadFailed = false
        }
    }

    private var unavailable: some View {
        VStack(spacing: Spacing.sm) {
            Image(systemName: "video.slash")
                .font(.largeTitle)
                .foregroundStyle(.white.opacity(0.6))
            Text("Video unavailable")
                .font(.subheadline)
                .foregroundStyle(.white.opacity(0.6))
        }
    }
}
