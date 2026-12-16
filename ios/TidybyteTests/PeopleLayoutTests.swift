import SwiftUI
import XCTest
@testable import Tidybyte

/// Fits the confirm grid at the duo and iPad widths, the same way as `OrganizeLayoutTests`.
@MainActor
final class PeopleLayoutTests: XCTestCase {
    private static let widths: [CGFloat] = [466, 669, 744]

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

    func testConfirmGridFitsEachWidth() {
        let faces = (0..<24).map { n in
            FaceItem(key: "f\(n)", assetId: "p\(n)", box: CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2),
                     quality: 0.9, creationDate: nil)
        }
        for width in Self.widths {
            measure(
                PersonFaceGrid(faces: faces, markedWrong: ["f1", "f5"], onToggle: { _ in }, crop: { _ in nil }),
                width: width)
        }
    }
}
