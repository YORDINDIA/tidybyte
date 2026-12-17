import SwiftUI
import XCTest
@testable import Tidybyte

/// Fits the organize views at the duo and iPad widths. The review list has no
/// fitted height outside a navigation stack, so the screenshots cover it.
@MainActor
final class OrganizeLayoutTests: XCTestCase {
    private static let widths: [CGFloat] = [466, 669, 744]

    private func reviewModel(writes: Bool = false) async -> OrganizeProposalsViewModel {
        let long = "Lisbon, Portugal and the coast, with a long album name that must wrap"
        let candidates = [
            OrganizeFixtures.candidate(key: "trip", title: long, ids: OrganizeFixtures.ids("t", 12)),
            OrganizeFixtures.candidate(key: "food", kind: .category, title: "Food", ids: OrganizeFixtures.ids("f", 5)),
            OrganizeFixtures.candidate(key: "pets", kind: .category, title: "Pets", ids: OrganizeFixtures.ids("p", 3))
        ]
        let service = FakeOrganizeService(
            proposals: candidates.map { OrganizeFixtures.proposal($0) },
            targets: [AlbumTargetInfo(id: "album-1", title: "Nature", count: 2)])
        let model = OrganizeProposalsViewModel(candidates: candidates, service: service, fetchSummaries: { _ in [:] })
        await model.load()
        if writes { await model.write() }
        return model
    }

    /// Fails if the view fits to no height, or to a width wider than the one offered.
    private func measure<V: View>(_ view: V, width: CGFloat, file: StaticString = #filePath, line: UInt = #line) {
        let root = view.environment(\.horizontalSizeClass, width < 600 ? .compact : .regular)
        let controller = UIHostingController(rootView: AnyView(root))
        controller.view.frame = CGRect(x: 0, y: 0, width: width, height: 1_024)
        controller.view.layoutIfNeeded()
        let size = controller.sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
        XCTAssertGreaterThan(size.height, 0, "height at \(width)", file: file, line: line)
        XCTAssertLessThanOrEqual(size.width, width + 0.5, "width overflows at \(width)", file: file, line: line)
    }

    func testProposalRowFitsEachWidth() async throws {
        let model = await reviewModel()
        let proposal = try XCTUnwrap(model.proposals.first)
        for width in Self.widths {
            measure(
                OrganizeProposalRow(
                    proposal: proposal,
                    onToggleSelection: {},
                    onRename: { _ in },
                    onOpenDetail: {},
                    onChangeTarget: {}),
                width: width)
        }
    }

    func testConfirmSheetFitsEachWidth() async {
        let model = await reviewModel()
        for width in Self.widths {
            measure(OrganizeConfirmSheet(viewModel: model, onCreate: {}), width: width)
        }
    }

    func testResultContentFitsEachWidth() async {
        let model = await reviewModel(writes: true)
        for width in Self.widths {
            measure(OrganizeResultView(viewModel: model), width: width)
        }
    }
}
