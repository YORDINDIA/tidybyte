import Photos
import XCTest
@testable import Tidybyte

final class AlbumMembershipPropertyTests: XCTestCase {
    private struct Album {
        let id: String
        let members: [String]
    }

    /// Model PhotoKit's default of returning only the representative burst
    /// frame. Record the options received at each collection's asset fetch.
    private final class AlbumFetches {
        let albums: [Album]
        var enumerations = 0
        var fetched: [String] = []
        var options: [PHFetchOptions] = []

        init(_ albums: [Album]) {
            self.albums = albums
        }

        func enumerate(_ visit: @escaping (String, PhotoLibraryService.AlbumMembers) -> Void) {
            enumerations += 1
            for album in albums {
                visit(album.id) { options, member in
                    self.fetched.append(album.id)
                    self.options.append(options)
                    for id in album.members where options.includeAllBurstAssets || !id.hasPrefix("extra-") {
                        member(id)
                    }
                }
            }
        }

        func assertFetches(skipped: Bool = false, file: StaticString = #filePath, line: UInt = #line) {
            XCTAssertEqual(enumerations, skipped ? 0 : 1, file: file, line: line)
            XCTAssertEqual(fetched, skipped ? [] : albums.map(\.id), file: file, line: line)
            for option in options {
                XCTAssertTrue(option.includeAllBurstAssets, file: file, line: line)
                XCTAssertTrue(option === options.first, file: file, line: line)
            }
        }
    }

    @MainActor
    func testAlbumLookupsIncludeEveryBurstFrameAndFetchEachAlbumOnce() async {
        await Self.checkMemberships(in: .shared)
    }

    private static func checkMemberships(in service: isolated PhotoLibraryService) {
        let assets = ["single", "representative", "extra-a", "extra-b"]
        func subset(_ ids: [String], mask: Int) -> [String] {
            ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
        }

        var libraries: [[Album]] = [[]]
        for first in 0..<16 {
            for second in 0..<16 {
                let a = subset(assets, mask: first)
                let b = subset(assets, mask: second)
                libraries.append([
                    Album(id: "A", members: a + a.reversed()),
                    Album(id: "B", members: b + b.reversed())
                ])
            }
        }

        for library in libraries {
            let scan = AlbumFetches(library)
            let filed = service.collectAssetsInUserAlbums(in: scan.enumerate)
            XCTAssertEqual(filed, Set(library.flatMap(\.members)))
            scan.assertFetches()

            let candidates = assets + ["absent"]
            for mask in 0..<(1 << candidates.count) {
                let request = Set(subset(candidates, mask: mask))
                let fetches = AlbumFetches(library)
                let actual = service.userAlbumIdentifiers(for: request, in: fetches.enumerate)
                let expected = Dictionary(uniqueKeysWithValues: request.map { id in
                    (id, library.filter { $0.members.contains(id) }.map(\.id))
                })
                XCTAssertEqual(actual, expected)
                fetches.assertFetches(skipped: request.isEmpty)
            }
        }
    }
}
