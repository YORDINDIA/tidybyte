import SwiftUI
import SwiftData

struct CleanupHomeView: View {
    @Environment(AppNavigation.self) private var appNavigation
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.locale) private var locale
    @State private var query = ""
    @State private var searching = false
    @State private var viewModel = CleanupHomeViewModel()

    /// Replacement-copy ids persisted by the compression flows. The badge must
    /// exclude them exactly like `PhotoCompressionPolicy.candidates` does,
    /// or the home screen shows a stale nonzero badge after compression.
    private func savedReplacementIds() -> Set<String> {
        CompressionJournal.savedCopyIds(modelContext: modelContext)
    }

    private var columns: [GridItem] {
        dynamicTypeSize.isAccessibilitySize ? [GridItem(.flexible())] : ResponsiveGrid.card()
    }

    /// The single tool to point at first: the biggest pile in the group the user
    /// can act on immediately. Nil until counts land, and nil when nothing in
    /// that group has anything to clean — a "Start here" badge on a zero would
    /// be worse than none.
    private var startHereTool: CleanupTool? {
        CleanupToolCategory.freeUpSpace.tools
            .compactMap { tool -> (CleanupTool, Int)? in
                guard let count = viewModel.info(for: tool)?.count, count > 0 else { return nil }
                return (tool, count)
            }
            .max { $0.1 < $1.1 }?
            .0
    }

    private enum ScrollTarget: Hashable { case top }

    var body: some View {
        ScrollViewReader { reader in
            ScrollView {
                content.id(ScrollTarget.top)
            }
            // The user might have been browsing the last group, or scrolled
            // down a longer results list before refining the query.
            .onChange(of: query) { _, _ in
                reader.scrollTo(ScrollTarget.top, anchor: .top)
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .localizedNavigationTitle("Cleanup")
        .searchable(
            text: $query,
            isPresented: $searching,
            placement: .navigationBarDrawer(displayMode: .always),
            prompt: Text("Search cleanup tools")
        )
        .autocorrectionDisabled()
        .onChange(of: searching) { _, presented in
            if !presented { query = "" }
        }
        .onChange(of: locale) { _, _ in endSearch() }
        .pullToRefresh {
            await viewModel.refreshCounts(excludingCompressedCopies: savedReplacementIds())
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.sync(to: libraryMonitor.generation, excludingCompressedCopies: savedReplacementIds)
        }
        .onAppear {
            // Back from a scan tool: show its fresh result.
            if viewModel.hasLoadedCounts { viewModel.applyScanResults() }
        }
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: Spacing.xl) {
            // Limited access is the state that makes every tool look broken,
            // so it is surfaced before the tools themselves.
            LimitedLibraryBanner()

            if let results = CleanupToolSearch.results(for: query, locale: locale) {
                searchResults(results)
            } else {
                if viewModel.hasLoadedCounts, viewModel.reclaimableBytes > 0 {
                    ReclaimableHeroCard(
                        bytes: viewModel.reclaimableBytes,
                        itemCount: viewModel.reclaimableItemCount
                    )
                    .fadeSlideIn()
                }

                ForEach(CleanupToolCategory.allCases) { category in
                    section(for: category)
                }
            }
        }
        .padding(Spacing.lg)
        .readableWidth(920)
    }

    private func endSearch() {
        searching = false
        query = ""
    }

    @ViewBuilder
    private func searchResults(_ results: [CleanupToolSearch.Match]) -> some View {
        if results.isEmpty {
            VStack(spacing: Spacing.md) {
                // The query is still in the field. Repeating a long paste here
                // can put the recovery button below the keyboard.
                Label("Try a different search term.", systemImage: "magnifyingglass")
                    .font(.subheadline)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("cleanup.noMatches")
                Button(action: endSearch) {
                    PrimaryActionLabel(title: "Show All")
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("cleanup.showAll")
            }
            .readableWidth(440)
        } else {
            VStack(spacing: Spacing.md) {
                ForEach(results) { match in
                    if let info = viewModel.info(for: match.tool) {
                        toolButton(info, match: match)
                    }
                }
            }
            .readableWidth()
        }
    }

    // MARK: - Section

    private func section(for category: CleanupToolCategory) -> some View {
        VStack(alignment: .leading, spacing: Spacing.md) {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: category.title)
                    .font(.title3.bold())

                Text(verbatim: category.subtitle)
                    .font(.caption)
                    .foregroundStyle(Color.footnoteText)
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)

            LazyVGrid(columns: columns, spacing: Spacing.md) {
                ForEach(Array(category.tools.enumerated()), id: \.element) { index, tool in
                    if let info = viewModel.info(for: tool) {
                        toolButton(info)
                            .fadeSlideIn(delay: Double(index) * 0.04)
                    }
                }
            }
        }
    }

    // MARK: - Card

    private func toolButton(_ info: CleanupToolInfo, match: CleanupToolSearch.Match? = nil) -> some View {
        let isResult = match != nil
        let recommended = !isResult && info.tool == startHereTool
        // The last scan status can replace a tool's explanation in the grid.
        // Search always shows the description that was indexed.
        let item = isResult
            ? CleanupToolInfo(tool: info.tool, count: info.count, isLoading: info.isLoading)
            : info
        return Button {
            endSearch()
            appNavigation.showCleanup(tool: info.tool)
        } label: {
            if isResult {
                searchResultRow(item, context: match?.context)
            } else {
                cleanupToolCard(item, isStartHere: recommended)
            }
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityAddTraits(.isButton)
        .accessibilityLabel(accessibilityName(item, isStartHere: recommended, context: match?.context))
        .accessibilityValue(countLabel(item))
        .accessibilityIdentifier("cleanup.\(item.tool.rawValue)")
        .scaleOnPress()
    }

    private func searchResultRow(_ item: CleanupToolInfo, context: String?) -> some View {
        HStack(spacing: Spacing.md) {
            // At the largest text sizes preserve horizontal space for the
            // matching description, including in long translations.
            if !dynamicTypeSize.isAccessibilitySize {
                toolIcon(item)
            }
            VStack(alignment: .leading, spacing: Spacing.xs) {
                toolDetails(item)
                if let context {
                    Text(verbatim: context)
                        .font(.caption)
                        .foregroundStyle(Color.actionText)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if item.isLoading {
                    badgeView(for: item)
                } else {
                    Text(verbatim: countLabel(item))
                        .font(.caption.bold())
                        .foregroundStyle(Color.footnoteText)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "chevron.forward")
                .font(.caption.bold())
                .foregroundStyle(Color.footnoteText)
        }
        .multilineTextAlignment(.leading)
        .glassCard()
        .contentShape(Rectangle())
    }

    private func toolIcon(_ tool: CleanupToolInfo) -> some View {
        Image(systemName: tool.icon)
            .font(.title2)
            .foregroundStyle(tool.color)
            .scaledSquare(32)
            .accessibilityHidden(true)
    }

    private func toolDetails(_ tool: CleanupToolInfo) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            Text(verbatim: tool.name)
                .font(.subheadline.bold())
            Text(verbatim: tool.description)
                .font(.caption)
                .foregroundStyle(Color.footnoteText)
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    /// The VoiceOver name for a tool card: an optional "Start here." marker in
    /// front of the tool's own name and description.
    ///
    /// The marker is a separate key rather than a prefix glued onto the name, so
    /// a language can place it wherever it belongs. `info.name` and
    /// `info.description` are already resolved through `L10n`.
    private func accessibilityName(_ info: CleanupToolInfo, isStartHere: Bool, context: String?) -> String {
        let marker = isStartHere ? L10n.string("Start here. ") : ""
        return marker + [info.name, info.description, context].compactMap { $0 }.joined(separator: ", ")
    }

    /// Shared by VoiceOver and the visible status on search results.
    ///
    /// Built as a `String` on purpose: `accessibilityValue` accepts a
    /// `LocalizedStringKey` too, but a ternary whose branches mix a literal with
    /// an already-computed `String` resolves to the `StringProtocol` overload and
    /// renders verbatim — so the three states are resolved through `L10n` here.
    private func countLabel(_ info: CleanupToolInfo) -> String {
        if info.isLoading { return L10n.string("Loading") }
        guard let count = info.count else { return L10n.string("Not scanned") }
        return L10n.format("%lld item", fallback: "%lld items", count)
    }

    private func cleanupToolCard(_ tool: CleanupToolInfo, isStartHere: Bool) -> some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            HStack {
                toolIcon(tool)
                Spacer()
                badgeView(for: tool)
            }

            toolDetails(tool)

            Spacer(minLength: 0)

            HStack(alignment: .center, spacing: Spacing.sm) {
                if isStartHere {
                    Label("Start here", systemImage: "arrow.forward.circle.fill")
                        .font(.caption2.bold())
                        .foregroundStyle(Color.actionText)
                }

                Spacer(minLength: 0)

                // Signals "this opens a tool" rather than "this starts a scan" —
                // which the "Not scanned" badge alone left ambiguous.
                Image(systemName: "chevron.forward")
                    .font(.caption.bold())
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
        }
        // Every card fills its grid row, so neighbours share top and bottom
        // edges even when one title wraps.
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .glassCard()
    }

    /// Plain text, not a colored pill: the number in the primary ink, the
    /// "nothing yet" states in secondary.
    @ViewBuilder
    private func badgeView(for tool: CleanupToolInfo) -> some View {
        if tool.isLoading {
            SkeletonView(cornerRadius: CornerRadius.small)
                .frame(width: 36, height: 20)
        } else if let count = tool.count, count > 0 {
            Text("\(count)")
                .font(.headline.monospacedDigit())
                .foregroundStyle(.primary)
        } else if tool.count == 0 {
            Text("None")
                .font(.caption.bold())
                .foregroundStyle(Color.footnoteText)
        } else {
            // These four tools cost a full scan to count, so the badge promises
            // a scan instead of implying the library contains none.
            Text("Not scanned")
                .font(.caption.bold())
                .foregroundStyle(Color.footnoteText)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
