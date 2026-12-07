#if DEBUG
import SwiftUI

/// Only the album fetch is substituted. The sheet runs its normal load,
/// recovery views, button callback and dismissal for every sample.
struct AlbumFooterFixture: View {
    private enum Sample: String, Identifiable, CaseIterable {
        case loading, empty, noSelection, limitedAlbums, inaccessible, populated
        var id: Self { self }

        func fetch() async -> (albums: [AlbumInfo], emptyReason: AlbumListEmptyReason?) {
            switch self {
            case .loading:
                while !Task.isCancelled { try? await Task.sleep(for: .seconds(60)) }
                return ([], nil)
            case .empty: return ([], nil)
            case .noSelection: return ([], .limitedNoSelection)
            case .limitedAlbums: return ([], .limitedCannotUseAlbums)
            case .inaccessible: return ([], .accessReturnedNothing)
            case .populated: return ([AlbumInfo(id: "fixture", title: "Fixture album", count: 1, type: .userAlbum)], nil)
            }
        }
    }

    @State private var monitor = LibraryChangeMonitor()
    @State private var sample: Sample?
    @State private var outcome = ""

    var body: some View {
        VStack {
            ForEach(Sample.allCases) { example in
                Button { sample = example } label: { Text(verbatim: example.rawValue) }
            }
            Text(verbatim: outcome).accessibilityIdentifier("album-outcome")
        }
        .sheet(item: $sample) { example in
            AlbumPickerSheet(photoService: .shared, onAlbumSelected: { _ in
                outcome = "Filed"
                return nil
            }, onSkip: { outcome = "Kept " + example.rawValue }, fetchAlbums: { _ in await example.fetch() })
                .environment(monitor)
                .presentationDetents([.medium, .large])
        }
    }
}
#endif
