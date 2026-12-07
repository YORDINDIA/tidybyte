@testable import MacOSCleanerAppKit
import MacOSCleanerCore
import XCTest

final class MaintenanceConfirmationTests: XCTestCase {
    private enum Event {
        case request(MaintenanceCommand)
        case confirm(MaintenanceCommand)
        case cancel
    }

    func testOnlyTheCurrentlyRequestedMaintenanceCommandCanRunOnce() {
        let events: [Event] = [.cancel] + MaintenanceCommand.allCases.flatMap { [.request($0), .confirm($0)] }
        var traces: [[Event]] = [[]]
        for _ in 0..<4 {
            traces = traces.flatMap { trace in events.map { trace + [$0] } }
        }
        for trace in traces {
            var confirmation = MaintenanceCommandConfirmation()
            var pending: MaintenanceCommand?
            var authorized: [MaintenanceCommand] = []
            var dispatched: [MaintenanceCommand] = []
            for event in trace {
                switch event {
                case .request(let command):
                    confirmation.request(command)
                    pending = command
                case .confirm(let command):
                    confirmation.confirm(command) { dispatched.append($0) }
                    if command == pending {
                        authorized.append(command)
                        pending = nil
                    }
                case .cancel:
                    confirmation.cancel()
                    pending = nil
                }
                XCTAssertEqual(confirmation.isPresented, pending != nil, "\(trace)")
                XCTAssertEqual(confirmation.pending, pending, "\(trace)")
                XCTAssertEqual(dispatched, authorized, "\(trace)")
            }
        }
    }
}
