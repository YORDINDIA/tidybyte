import Photos
import SwiftUI

struct AsyncThumbnailView: View {
    let assetId: String
    var modificationDate: Date? = nil
    let photoService: PhotoLibraryService
    var targetSize: CGSize = CGSize(width: 200, height: 200)
    var contentMode: ContentMode = .fill

    @State private var image: UIImage?
    @State private var hasLoaded = false
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor: LibraryChangeMonitor?
    @State private var loadedID: LoadID?
    /// Above zero while on screen. A count, not a flag: when the placeholder is
    /// swapped for the image, the new branch can appear before the old one goes.
    @State private var appearances = 0

    private struct LoadID: Equatable {
        let key: ImageCache.Key
        let libraryGeneration: Int?
    }

    private var loadID: LoadID {
        LoadID(key: cacheKey, libraryGeneration: libraryMonitor?.generation)
    }

    var photoContentMode: PHImageContentMode { contentMode == .fit ? .aspectFit : .aspectFill }

    var cacheKey: ImageCache.Key {
        ImageCache.key(for: assetId, modificationDate: modificationDate, size: targetSize, fit: photoContentMode == .aspectFit)
    }

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
                    .transition(.opacity.animation(.easeIn(duration: 0.2)))
            } else if hasLoaded {
                Rectangle()
                    .fill(Color.cardSurface)
                    .overlay {
                        Image(systemName: "photo")
                            .foregroundStyle(.secondary.opacity(0.5))
                    }
            } else {
                SkeletonView(cornerRadius: 0)
            }
        }
        .task(id: loadID) { [loadID] in
            // Keep the image on reappearance. A new asset, crop mode or size
            // class needs a different decode.
            guard loadID != loadedID, !Task.isCancelled else { return }
            let sharpKey = loadID.key
            let sameVariant = loadedID?.key == sharpKey
            loadedID = nil
            if !sameVariant {
                image = nil
                hasLoaded = false
            }

            // E4: consult the sharp key first, then the degraded one. A cached
            // soft placeholder no longer blocks a sharp re-fetch for the whole
            // session (residual SHARED-05).
            var showingDegraded = false
            if let cached = await ImageCache.shared.image(for: sharpKey) {
                guard !Task.isCancelled else { return }
                image = cached
                hasLoaded = true
                loadedID = loadID
                return
            }
            // A generation-only update may have selectively evicted this crop.
            guard !Task.isCancelled else { return }
            image = nil
            hasLoaded = false
            let degradedKey = sharpKey.degradedVariant
            if let cached = await ImageCache.shared.image(for: degradedKey) {
                guard !Task.isCancelled else { return }
                image = cached
                hasLoaded = true
                showingDegraded = true
            }

            // E5: an edit of THIS asset can land while the load is in flight,
            // which moves its cache stamp. Those bytes are pre-edit, so the
            // store refuses them — and showing them while pinning
            // loadedID would leave the edited image unseen for as long
            // as this view lives. Retry with a fresh stamp instead. The stamp is
            // per-asset, so an edit of a different asset neither refuses this
            // store nor costs a retry.
            let maxAttempts = 3
            for _ in 1...maxAttempts {
                let stamp = await ImageCache.shared.stamp(for: assetId)
                let (loaded, isDegraded) = await photoService.loadThumbnailWithQuality(
                    for: assetId,
                    size: targetSize,
                    contentMode: photoContentMode,
                    fallbackToLocalDecode: true
                )
                guard !Task.isCancelled else { return }
                guard let loaded else { break }
                if isDegraded {
                    // File the soft placeholder under the degraded key; never
                    // overwrite something sharper we're already showing. A soft
                    // preview follows the same edit-race guard as a sharp one.
                    guard !showingDegraded else { break }
                    let stored = await ImageCache.shared.setImage(loaded, for: degradedKey, ifStamp: stamp)
                    guard !Task.isCancelled else { return }
                    guard stored else { continue }
                    withAnimation(.easeIn(duration: 0.2)) { image = loaded }
                    break
                }
                if await ImageCache.shared.setImage(loaded, for: sharpKey, ifStamp: stamp) {
                    // The soft placeholder is superseded.
                    await ImageCache.shared.removeImage(for: degradedKey)
                    guard !Task.isCancelled else { return }
                    withAnimation(.easeIn(duration: 0.2)) { image = loaded }
                    break
                }
                // Refused: edited (or the cache flushed) mid-load, so these
                // bytes are stale. Loop and reload rather than displaying them,
                // unless this was the last attempt — a bound keeps a library
                // that is changing under us from spinning here.
            }
            guard !Task.isCancelled else { return }
            hasLoaded = true
            loadedID = loadID
        }
        .onAppear { appearances += 1 }
        .onDisappear { appearances -= 1 }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in
            // A lazy grid keeps this state for cells scrolled away, out of
            // reach of `ImageCache`. The task reloads the image on return.
            guard appearances <= 0, image != nil else { return }
            image = nil
            hasLoaded = false
            loadedID = nil
        }
    }
}

/// Bare heart drawn on a photo that is a favorite, so it is never deleted by
/// accident. No tile or pill behind it: a tight dark shadow keeps it legible
/// on light photos.
struct FavoriteMark: View {
    var font: Font = .caption

    var body: some View {
        Image(systemName: "heart.fill")
            .font(font)
            .foregroundStyle(.white)
            .shadow(color: .black.opacity(0.6), radius: 1, x: 0, y: 1)
            .accessibilityLabel("Favorite")
    }
}
