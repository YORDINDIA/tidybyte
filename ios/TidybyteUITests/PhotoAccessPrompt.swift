import XCTest

extension XCUIApplication {
    /// Taps the app until the photo permission gate is gone for good. The caller
    /// has tapped `gate` and added the interruption monitor that answers the
    /// system prompt; a delayed prompt needs an interaction to reach the monitor.
    ///
    /// The gate can drop out of the hierarchy for a moment while the prompt comes
    /// up, so its absence counts only when no prompt follows within two seconds and
    /// it is still away.
    @MainActor
    func answerPhotoPrompt(gate: XCUIElement) {
        let prompt = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch
        for _ in 0..<10 {
            if gate.waitForNonExistence(timeout: 1), !prompt.waitForExistence(timeout: 2), !gate.exists { return }
            buttons["Swipe"].firstMatch.tap()
        }
    }
}
