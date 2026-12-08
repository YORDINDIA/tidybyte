import SwiftUI

// MARK: - Shared cleanup tool chrome
//
// The ten cleanup tools each hand-rolled the same three screens: an idle
// explainer, a determinate scan, and a skeleton while fetching. They drifted —
// progress read "42%" in one tool and "42% · 3 issues found" in another, cancel
// was a red pill in one and a grey one in the next, and two tools offered no
// cancel at all. These three views are that chrome, once.
//
// Deliberately NOT unified here: the results view. A grid of screenshots, a list
// of files, and a list of burst groups are genuinely different layouts, and
// forcing one abstraction over them would cost more than the duplication does.

/// The idle / "what does this tool do" screen.
///
/// Used by every tool that needs an explicit start action (the four scanning
/// tools) and by the fetch-first tools while they have nothing to show.
struct ToolIdleView<Options: View>: View {
    let icon: String
    let tint: Color
    /// `LocalizedStringKey` so the literal copy every tool passes here
    /// localizes. See `EmptyStateView` for the reasoning.
    let title: LocalizedStringKey
    let message: LocalizedStringKey
    let primaryTitle: LocalizedStringKey
    let primaryAction: () -> Void
    var primaryHint: LocalizedStringKey?
    var footnote: LocalizedStringKey?
    /// Tool-specific controls between the copy and the button, e.g. the
    /// duplicate scan-type picker.
    @ViewBuilder let options: () -> Options

    init(
        icon: String,
        tint: Color,
        title: LocalizedStringKey,
        message: LocalizedStringKey,
        primaryTitle: LocalizedStringKey,
        primaryHint: LocalizedStringKey? = nil,
        footnote: LocalizedStringKey? = nil,
        primaryAction: @escaping () -> Void,
        @ViewBuilder options: @escaping () -> Options
    ) {
        self.icon = icon
        self.tint = tint
        self.title = title
        self.message = message
        self.primaryTitle = primaryTitle
        self.primaryHint = primaryHint
        self.footnote = footnote
        self.primaryAction = primaryAction
        self.options = options
    }

    var body: some View {
        // Scrolls rather than centering, because at accessibility text sizes the
        // copy plus the button exceed a short screen and the button would
        // otherwise be pushed out of reach.
        ScrollView {
            VStack(spacing: Spacing.xl) {
                Spacer(minLength: Spacing.xxl)

                ToolStateGlyph(icon: icon, tint: tint)

                VStack(spacing: Spacing.sm) {
                    Text(title)
                        .font(.title2.bold())
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)

                    Text(message)
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }

                options()

                Button(action: primaryAction) {
                    PrimaryActionLabel(title: primaryTitle)
                }
                .scaleOnPress()
                .accessibilityHint(primaryHint ?? "")

                if let footnote {
                    Text(footnote)
                        .font(.caption2)
                        .foregroundStyle(Color.footnoteText)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }

                Spacer(minLength: Spacing.xxl)
            }
            .padding(.horizontal, Spacing.xxl)
            .frame(maxWidth: .infinity)
            .readableWidth()
        }
    }
}

extension ToolIdleView where Options == EmptyView {
    init(
        icon: String,
        tint: Color,
        title: LocalizedStringKey,
        message: LocalizedStringKey,
        primaryTitle: LocalizedStringKey,
        primaryHint: LocalizedStringKey? = nil,
        footnote: LocalizedStringKey? = nil,
        primaryAction: @escaping () -> Void
    ) {
        self.init(
            icon: icon,
            tint: tint,
            title: title,
            message: message,
            primaryTitle: primaryTitle,
            primaryHint: primaryHint,
            footnote: footnote,
            primaryAction: primaryAction,
            options: { EmptyView() }
        )
    }
}

/// Determinate scan progress, with a cancel that is always present.
///
/// Every long-running scan gets an explicit way out — the earlier inconsistency
/// (two tools had none) is exactly how users get trapped on a screen with no
/// controls.
struct ToolScanningView: View {
    let icon: String
    let tint: Color
    let title: LocalizedStringKey
    let progress: Float
    /// Trailing detail after the percentage, e.g. "37 items found".
    ///
    /// A `String`, and the caller owns localizing it: every call site builds
    /// this with `L10n.format` and a counted catalog key, so the number and the
    /// noun around it come from the language's own entry. An interpolated
    /// literal here would ship English in all 20 languages: an interpolation
    /// cannot be a catalog key unless `Text` is what performs it, and the
    /// rendering below is verbatim on purpose (a runtime string must not go
    /// through Markdown parsing). Pass nil (not "") when there is nothing to
    /// report.
    var detail: String?
    var cancelTitle: LocalizedStringKey = "Cancel"
    let onCancel: () -> Void
    var startOverTitle: LocalizedStringKey = "Start Over"
    var onStartOver: (() -> Void)?
    /// The scan is paused by the user. Meaningful only with `onTogglePause`.
    var isPaused = false
    /// Pauses or resumes the scan. Nil leaves the button out.
    var onTogglePause: (() -> Void)?

    private let governor = ScanGovernor.shared

    /// The percentage alone. Language-independent, so it stays out of the
    /// catalog: a bare number is the same everywhere and needs no translation.
    private var percentLabel: String {
        "\(Int(progress * 100))%"
    }

    /// Percent plus detail, composed as text rather than concatenated strings.
    ///
    /// Two `Text` views joined with `+` keep each side intact: the percent is
    /// verbatim (a number needs no translation) and the detail renders exactly
    /// as the caller built it, already localized; see `detail`.
    private var progressLine: Text {
        guard let detail, !detail.isEmpty else {
            return Text(verbatim: percentLabel)
        }
        return Text(verbatim: percentLabel) + Text(verbatim: " \u{00B7} ") + Text(verbatim: detail)
    }

    /// The same content as a plain string, for the accessibility value.
    private var progressAccessibilityValue: String {
        guard let detail, !detail.isEmpty else { return percentLabel }
        return "\(percentLabel) \u{00B7} \(detail)"
    }

    var body: some View {
        VStack(spacing: Spacing.xl) {
            Spacer()

            // Bare glyph, no glow halo behind it.
            Image(systemName: icon)
                .scaledGlyph(ScaledSize.stateGlyph / 2, weight: .light)
                .foregroundStyle(tint.opacity(0.8))
                .symbolEffect(.pulse)
                .accessibilityHidden(true)

            VStack(spacing: Spacing.md) {
                Text(title)
                    .font(.headline)

                ProgressView(value: progress)
                    .tint(tint)

                progressLine
                    .font(.title3.bold().monospacedDigit())
                    .foregroundStyle(tint)
                    .contentTransition(.numericText())
            }
            .glassCard()
            .padding(.horizontal, Spacing.lg)
            .readableWidth()

            // Live region so VoiceOver reports progress without the user having
            // to hunt for the changed value.
            .accessibilityElement(children: .combine)
            .accessibilityLabel(title)
            .accessibilityValue(progressAccessibilityValue)

            // Why the scan is not at full speed. Literal `Text` per case, so each
            // sentence is a catalog key.
            Group {
                if isPaused {
                    Text("Paused")
                } else {
                    switch governor.level {
                    case .normal: EmptyView()
                    case .halted: Text("Paused while this device cools down")
                    case let .slowed(reason, _):
                        switch reason {
                        case .thermal: Text("Slowed down to keep this device cool")
                        case .lowPower: Text("Slowed down to save battery")
                        case .memory: Text("Slowed down to free up memory")
                        }
                    }
                }
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)

            if let onTogglePause {
                Button(action: onTogglePause) {
                    // Two literals, not a ternary: a ternary of literals is a
                    // `String`, which `Text` shows verbatim and never translates.
                    Group {
                        if isPaused { Text("Resume") } else { Text("Pause") }
                    }
                    .font(.subheadline.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .scaleOnPress()
            }

            Button(role: .destructive, action: onCancel) {
                Text(cancelTitle)
                    .font(.headline)
                    .padding(.horizontal, Spacing.xxxl)
                    .padding(.vertical, Spacing.md)
                    .background(Color.destructive.opacity(0.12))
                    .foregroundStyle(Color.destructiveText)
                    .clipShape(RoundedRectangle(cornerRadius: CornerRadius.medium))
            }
            .scaleOnPress()

            if let onStartOver {
                Button(role: .destructive, action: onStartOver) {
                    Text(startOverTitle)
                        .font(.subheadline.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .scaleOnPress()
            }

            Spacer()
        }
        .padding(.horizontal, Spacing.lg)
    }
}

/// A compact scan status strip shown above results that are already on screen.
///
/// `ToolScanningView` fills the screen, which hides everything the scan has
/// found so far. Once a scan has results, this strip takes its place at the top
/// of the results so the user can browse them while the scan keeps going. The
/// results are read-only until the scan finishes: selecting and deleting while
/// the list is still growing would act on a moving target.
struct ToolScanningBanner: View {
    let tint: Color
    let progress: Float
    /// Already localized by the caller, like `ToolScanningView.detail`.
    var detail: String?
    var isPaused = false
    var onTogglePause: (() -> Void)?
    let onCancel: () -> Void
    /// Discards the saved progress and stops. Nil leaves the button out.
    var onStartOver: (() -> Void)?

    private var progressLine: String {
        let percent = "\(Int(progress * 100))%"
        guard let detail, !detail.isEmpty else { return percent }
        return "\(percent) \u{00B7} \(detail)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            ProgressView(value: progress)
                .tint(tint)
            AdaptiveRow(spacing: Spacing.sm) {
                Text(verbatim: progressLine)
                    .font(.subheadline.weight(.semibold).monospacedDigit())
                    .foregroundStyle(tint)
                    .contentTransition(.numericText())
                AdaptiveSpacer()
                if let onTogglePause {
                    Button(action: onTogglePause) {
                        Group {
                            if isPaused { Text("Resume") } else { Text("Pause") }
                        }
                        .font(.subheadline.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                }
                Button(role: .destructive, action: onCancel) {
                    Text("Cancel")
                        .font(.subheadline.weight(.semibold))
                }
                .buttonStyle(.bordered)
            }
            AdaptiveRow(spacing: Spacing.sm) {
                Group {
                    if isPaused {
                        Text("Paused")
                    } else {
                        Text("Select and delete once the scan finishes.")
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                AdaptiveSpacer()
                if let onStartOver {
                    Button(role: .destructive, action: onStartOver) {
                        Text("Start Over")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.borderless)
                }
            }
        }
        .glassCard(padding: Spacing.md)
        .padding(.horizontal, Spacing.lg)
        .padding(.top, Spacing.sm)
        .accessibilityElement(children: .contain)
    }
}

/// The end of a windowed scan's results: how much of the library has been
/// scanned, and the way to scan more.
///
/// With `autoScan` (the default), `onScanMore` also fires when the footer
/// appears, so a user who reaches the end of the results gets the next window
/// without asking. The button stays for VoiceOver, for a tab with nothing in it,
/// and for a user who stopped scrolling. A caller passes `autoScan: false` where
/// a scan must wait for a tap: after runs the system ended
/// (`ScanRunner.mayAutoResume`), and over results a search has filtered. The
/// button calls `onScanMore` either way. The caller ignores the call while a
/// scan is running.
struct ScanMoreFooter: View {
    let scanned: Int
    let total: Int
    var autoScan = true
    let onScanMore: () -> Void

    var body: some View {
        VStack(spacing: Spacing.sm) {
            Text(verbatim: L10n.format("Photos scanned: %lld of %lld", scanned, total))
                .font(.caption)
                .foregroundStyle(.secondary)
            Button(action: onScanMore) {
                Text("Scan More")
                    .font(.subheadline.weight(.semibold))
            }
            .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, Spacing.lg)
        .onAppear {
            if autoScan { onScanMore() }
        }
    }
}

/// Indeterminate skeleton while the initial fetch runs.
///
/// `onCancel` is optional because cancellation is a property of the view model,
/// not of the screen: a tool whose fetch runs inside a `ScanRunner` can be
/// stopped, and one whose fetch is a single awaited call cannot. Passing nil
/// omits the button rather than showing one that does nothing.
struct ToolLoadingView<Skeleton: View>: View {
    /// `LocalizedStringKey`, not `String`.
    ///
    /// The sibling scaffold above declares the same property this way, and this
    /// one did not: `Text(cancelTitle)` on a `String` renders it verbatim, so
    /// the Cancel button on every tool's loading state read "Cancel" in all 21
    /// languages. No call site passes this explicitly, so the default is the
    /// only value that ever reaches the screen.
    var cancelTitle: LocalizedStringKey = "Cancel"
    var onCancel: (() -> Void)?
    @ViewBuilder let skeleton: () -> Skeleton

    init(
        cancelTitle: LocalizedStringKey = "Cancel",
        onCancel: (() -> Void)? = nil,
        @ViewBuilder skeleton: @escaping () -> Skeleton
    ) {
        self.cancelTitle = cancelTitle
        self.onCancel = onCancel
        self.skeleton = skeleton
    }

    var body: some View {
        skeleton()
            .overlay(alignment: .bottom) {
                if let onCancel {
                    Button(action: onCancel) {
                        Text(cancelTitle)
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, Spacing.lg)
                            .padding(.vertical, Spacing.sm)
                            // 44 pt tap target: the padded label alone is about 36 pt.
                            .frame(minHeight: 44)
                            .background(.ultraThinMaterial)
                            .clipShape(Capsule())
                    }
                    .scaleOnPress()
                    .padding(.bottom, Spacing.lg)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Loading")
    }
}

/// Re-entry screen for a scan that is still running after its destination was
/// popped. The scan keeps running automatically. Start Over cancels it before
/// the normal idle screen is shown.
struct ScanSessionContinuationView: View {
    let tool: CleanupTool
    let session: ScanSessionSnapshot

    @Environment(ScanSessionCoordinator.self) private var scanCoordinator

    var body: some View {
        ScrollView {
            VStack(spacing: Spacing.xl) {
                Spacer(minLength: Spacing.xxl)

                ToolStateGlyph(icon: tool.icon, tint: tool.color)

                VStack(spacing: Spacing.sm) {
                    Text(tool.name)
                        .font(.title2.bold())
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)

                    Text("Scanning…")
                        .font(.headline)

                    if session.progress > 0 {
                        ProgressView(value: session.progress)
                            .tint(tool.color)
                    } else {
                        ProgressView()
                            .tint(tool.color)
                    }
                }
                .glassCard()
                .padding(.horizontal, Spacing.lg)
                .readableWidth()

                Button("Start Over", role: .destructive) {
                    scanCoordinator.startOverDiscardingPartialScan(tool)
                }
                .buttonStyle(.bordered)
                .scaleOnPress()

                Spacer(minLength: Spacing.xxl)
            }
            .padding(.horizontal, Spacing.xxl)
            .frame(maxWidth: .infinity)
            .readableWidth()
        }
        .localizedNavigationTitle(tool.nameKey)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(tool.name)
        .accessibilityValue("Scanning…")
    }
}

/// The skeleton list shared by the row-backed tools (bursts, large files, live
/// photos, both compression flows) — four byte-identical copies before this.
struct ToolSkeletonList: View {
    var rows: Int = 6

    var body: some View {
        List {
            ForEach(0..<rows, id: \.self) { _ in
                SkeletonRow()
            }
            .listRowSeparator(.hidden)
        }
        .listStyle(.plain)
    }
}

/// The bare-glyph motif shared by the idle and empty states.
///
/// A single SF Symbol with no halo or bloom, so the glyph alone carries the
/// meaning at loading and empty sizes.
struct ToolStateGlyph: View {
    let icon: String
    let tint: Color

    var body: some View {
        // Bare glyph: no glow halo, no bloom shadow.
        Image(systemName: icon)
            .scaledGlyph(ScaledSize.stateGlyph, weight: .light)
            .foregroundStyle(tint.opacity(0.8))
            .accessibilityHidden(true)
    }
}
