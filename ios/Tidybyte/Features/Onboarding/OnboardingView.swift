import SwiftUI

/// One page of the first-run flow.
struct OnboardingPage {
    var showsGestures = false
    let systemImage: String
    let tint: Color
    let title: String
    let message: String
}

/// Three-page first-run flow, shown once per install before the app asks for
/// library access.
///
/// The last page is the permission primer. iOS shows the system permission
/// prompt exactly once, and a denial is sticky until the user goes into
/// Settings, so the app spends that one chance only after explaining what the
/// access is for. Previously the prompt fired from an otherwise empty screen.
struct OnboardingView: View {
    let permission: PhotoPermissionState

    /// Called when the user finishes or skips. The caller records the flag and
    /// lets the cover dismiss.
    let onFinish: () -> Void
    /// Runs the system permission prompt. Called only from the final page.
    let onRequestAccess: () async -> Void

    @State private var pageIndex = 0
    @State private var isRequestingAccess = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.layoutDirection) private var layoutDirection

    /// Computed, not a `static let`.
    ///
    /// A `static let` would build this array once and cache the English for the
    /// life of the process, so the first-run flow would keep the launch-time
    /// language after a switch. Three small structs per access is free, and the
    /// flow is shown once per install.
    private var pages: [OnboardingPage] {
        let googleConfigured = GoogleAuthService.isConfigured
        return [
            OnboardingPage(
                showsGestures: true,
                systemImage: "rectangle.portrait.on.rectangle.portrait.angled",
                tint: .blue,
                title: L10n.string("Swipe Through Your Library"),
                message: L10n.string("Review one photo at a time. Swipe left to mark it for deletion, right to keep it, or up to choose an album. Nothing is deleted until you confirm.")
            ),
            OnboardingPage(
                systemImage: "lock.shield",
                tint: .green,
                title: googleConfigured ? L10n.string("All processing happens on your device.") : L10n.string("Nothing Leaves Your Device"),
                message: googleConfigured
                    ? L10n.string("TidyByte has no account and no servers. Your photos and activity never leave your device. TidyByte goes online only if you connect Google Photos, and then only to Google.")
                    : L10n.string("TidyByte has no account and no servers. Every scan, comparison, and analysis runs right here on this device.")
            ),
            Self.accessPage(for: permission)
        ]
    }

    static func accessPage(for permission: PhotoPermissionState) -> OnboardingPage {
        let presentation = permission.presentation
        let asks = presentation.action == .requestPermission
        return OnboardingPage(
            systemImage: "photo.on.rectangle.angled",
            tint: .orange,
            title: asks ? L10n.string("Access to Your Photos") : presentation.title,
            message: asks
                ? L10n.string("TidyByte reads your library to find duplicates, blurry shots, and oversized files. It only ever changes what you approve. iOS will ask for permission next.")
                : presentation.message
        )
    }

    private var isLastPage: Bool { pageIndex == pages.count - 1 }

    private var buttonTitle: LocalizedStringKey {
        guard isLastPage else { return "Continue" }
        switch permission.presentation.action {
        case .requestPermission: return "Allow Access"
        case .openSettings: return "Open Settings"
        case .none: return "Done"
        }
    }

    private var buttonHint: Text {
        guard isLastPage else { return Text("Shows the next page") }
        switch permission.presentation.action {
        case .requestPermission: return Text("Opens the iOS permission prompt for your photo library")
        case .openSettings: return Text("Opens iOS Settings, where you can turn photo access back on")
        case .none: return Text(verbatim: "")
        }
    }

    /// Reduce Motion keeps the page change but drops the slide.
    private var pageAnimation: Animation? {
        reduceMotion ? nil : .easeInOut(duration: 0.25)
    }

    var body: some View {
        VStack(spacing: 0) {
            skipBar

            TabView(selection: $pageIndex) {
                ForEach(Array(pages.enumerated()), id: \.offset) { index, page in
                    pageView(page)
                        .tag(index)
                }
            }
            .disabled(isRequestingAccess)
            .tabViewStyle(.page(indexDisplayMode: .never))
            .animation(pageAnimation, value: pageIndex)

            footer
        }
        .background(Color.appBackground)
    }

    // MARK: - Skip

    private var skipBar: some View {
        HStack {
            Spacer()
            Button("Skip") {
                HapticHelper.impact(.light)
                onFinish()
            }
            .disabled(isRequestingAccess)
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
            .accessibilityHint(
                permission.presentation.action == .requestPermission
                    ? Text("Skips the introduction and asks for photo access later")
                    : Text(verbatim: "")
            )
        }
        .padding(.horizontal, Spacing.lg)
        .padding(.top, Spacing.md)
    }

    // MARK: - Page

    private func pageView(_ page: OnboardingPage) -> some View {
        // Scrolls at large text sizes instead of pushing text off screen;
        // centered when it fits.
        GeometryReader { proxy in
            ScrollView {
                pageContent(page)
                    .frame(maxWidth: .infinity)
                    .frame(minHeight: proxy.size.height)
            }
        }
    }

    private func pageContent(_ page: OnboardingPage) -> some View {
        VStack(spacing: Spacing.xl) {
            Spacer()

            if page.showsGestures {
                gesturePreviewCard
            } else {
                Image(systemName: page.systemImage)
                    .scaledGlyph(ScaledSize.stateGlyph, weight: .light)
                    .foregroundStyle(page.tint)
                    .accessibilityHidden(true)
            }

            VStack(spacing: Spacing.md) {
                Text(page.title)
                    .font(.title.bold())
                    .accessibilityAddTraits(.isHeader)
                    .multilineTextAlignment(.center)

                Text(page.message)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, Spacing.xl)

            Spacer()
            Spacer()
        }
        .padding(.horizontal, Spacing.lg)
        .readableWidth()
    }

    /// These arrows name physical directions, matching SwipeDirection.resolve.
    static func gesturePreviewArrows(isRightToLeft: Bool) -> (delete: String, keep: String) {
        isRightToLeft ? ("arrow.right", "arrow.left") : ("arrow.left", "arrow.right")
    }

    private var gesturePreviewCard: some View {
        let arrows = Self.gesturePreviewArrows(isRightToLeft: layoutDirection == .rightToLeft)
        return HStack(spacing: Spacing.sm) {
            gesturePill(icon: arrows.delete, label: "Marked for deletion", color: .destructiveFill)
            gesturePill(icon: "arrow.up", label: "Choose Album", color: .actionFill)
            gesturePill(icon: arrows.keep, label: "Keep", color: .successFill)
        }
        .glassCard(padding: Spacing.md)
        .accessibilityHidden(true)
    }

    private func gesturePill(icon: String, label: LocalizedStringKey, color: Color) -> some View {
        VStack(spacing: Spacing.xs) {
            Image(systemName: icon)
                // The symbol already represents the physical direction.
                .environment(\.layoutDirection, .leftToRight)
                .font(.headline.bold())
                .foregroundStyle(.white)
                .scaledSquare(36)
                .background(color, in: Circle())
            Text(label)
                .font(.caption.bold())
                .foregroundStyle(.primary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: - Footer

    private var footer: some View {
        VStack(spacing: Spacing.lg) {
            HStack(spacing: Spacing.sm) {
                ForEach(pages.indices, id: \.self) { index in
                    Capsule()
                        .fill(index == pageIndex ? Color.accentColor : Color.secondary.opacity(0.3))
                        .frame(width: index == pageIndex ? 20 : 8, height: 8)
                }
            }
            .accessibilityElement()
            .accessibilityLabel("Page \(pageIndex + 1) of \(pages.count)")

            Button(action: advance) {
                PrimaryActionLabel(
                    title: buttonTitle,
                    isLoading: isRequestingAccess
                )
            }
            .disabled(isRequestingAccess)
            .scaleOnPress()
            // The permission gate behind this cover renders its own
            // "Allow Access" button, so UI tests scope to this one by id.
            .accessibilityIdentifier("onboardingPrimaryButton")
            .accessibilityHint(buttonHint)
        }
        .padding(.horizontal, Spacing.xxl)
        .padding(.bottom, Spacing.xxl)
        .readableWidth(560)
    }

    private func advance() {
        HapticHelper.impact(.light)
        guard isLastPage else {
            withAnimation(pageAnimation) {
                pageIndex += 1
            }
            return
        }
        guard !isRequestingAccess else { return }
        switch permission.presentation.action {
        case .none:
            onFinish()
            return
        case .openSettings:
            PhotoPermissionHandler.openSettings()
            return
        case .requestPermission:
            isRequestingAccess = true
        }
        Task { @MainActor in
            // Ask first, finish second: the cover stays up behind the system
            // alert, so the user isn't dropped into an unexplained screen
            // mid-prompt. The cover then dismisses either way — granted lands in
            // the app, denied lands on the actionable permission screen.
            //
            // `advance()` is not main-actor-isolated, so a bare `Task {}` here
            // would not inherit the main actor, yet `onFinish()` records the
            // `@AppStorage` completion flag.
            await onRequestAccess()
            isRequestingAccess = false
            onFinish()
        }
    }
}
