/// Waits for a mounted view to reach a state.
///
/// A time limit alone is not enough. A busy CI simulator can block the main
/// thread for longer than the whole limit (27 s in one run), and the wait then
/// ends before SwiftUI had a turn to render. So this gives up only after the
/// time is over and the main actor was also free 100 times.
@MainActor
func waitForRender(
    seconds: Int = 3,
    beforeEachCheck: () -> Void = {},
    until condition: () -> Bool
) async -> Bool {
    let clock = ContinuousClock()
    let deadline = clock.now.advanced(by: .seconds(seconds))
    var turns = 0
    while true {
        beforeEachCheck()
        if condition() { return true }
        guard turns < 100 || clock.now < deadline else { return false }
        // A cancelled sleep returns at once, so going on would spin until the deadline.
        do { try await Task.sleep(for: .milliseconds(10)) } catch { return false }
        turns += 1
    }
}
