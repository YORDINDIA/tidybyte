import Foundation

@MainActor
enum CardImageLoad {
    /// A cancelled Task may still start. Ignore it before it can claim the card's loading state.
    static func replacing(_ previous: Task<Void, Never>?, with load: @escaping @MainActor () async -> Void) -> Task<Void, Never> {
        previous?.cancel()
        return Task {
            guard !Task.isCancelled else { return }
            await load()
        }
    }

    static func run<Image>(
        target: CGSize,
        fetch: @MainActor (CGSize) async -> Image?,
        currentTarget: () -> CGSize,
        publish: (Image?, CGSize) -> Void
    ) async {
        var requested = target
        while !Task.isCancelled {
            let loaded = await fetch(requested)
            guard !Task.isCancelled else { return }
            publish(loaded, requested)
            // A resize during the download needs another decode at the latest measured size.
            let current = currentTarget()
            guard CardImageRequest.shouldReload(currentTarget: current, lastRequestedTarget: requested,
                                                hasImage: loaded != nil) else { return }
            requested = current
        }
    }
}
