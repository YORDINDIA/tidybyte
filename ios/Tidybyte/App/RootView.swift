import SwiftUI
import SwiftData

struct RootView: View {
    @EnvironmentObject private var shortcutScene: ShortcutSceneDelegate
    @State private var appNavigation = AppNavigation()
    @State private var permissionHandler = PhotoPermissionHandler()
    @State private var libraryMonitor = LibraryChangeMonitor()
    @State private var scanSessionCoordinator = ScanSessionCoordinator.shared
    /// Owned here rather than in `TidybyteApp` so the SwiftUI environment can
    /// carry it; the app's `init` cannot publish an observable into the view
    /// tree. Read by Settings to change the language, and by nothing else —
    /// every other view gets the language through the environment below.
    @State private var languageStore = LanguageStore()
    @AppStorage(AppPreferences.Key.hasCompletedOnboarding) private var hasCompletedOnboarding = false
    @AppStorage(AppPreferences.Key.largeFileThresholdMB) private var largeFileThreshold = AppPreferences.Default.largeFileThresholdMB
    /// Set once the limited-library picker has been offered automatically this
    /// launch, so a user who declines is not asked again on every foreground.
    /// Deliberately not persisted: a new launch with an empty selection is worth
    /// one more offer, and the system picker is dismissible.
    @State private var hasOfferedLimitedLibraryPicker = false
    #if DEBUG
    /// Set by the UI test launch argument. Evaluated once per view instance and
    /// kept in `@State` so it cannot change mid-session.
    @State private var forceOnboardingForUITests =
        ProcessInfo.processInfo.arguments.contains("-uitest-reset-onboarding")
    #endif
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.modelContext) private var modelContext
    /// Settings > Reduce Swipe Motion. Nil until the user picks: then iOS Reduce Motion decides.
    @AppStorage(AppPreferences.Key.reduceSwipeMotion) private var reduceSwipeMotionChoice: Bool?
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    @Environment(WidgetSnapshotCoordinator.self) private var widgetCoordinator

    init() {
        let appearance = UITabBarAppearance()
        appearance.configureWithDefaultBackground()
        appearance.backgroundColor = UIColor.systemBackground.withAlphaComponent(0.85)
        UITabBar.appearance().standardAppearance = appearance
        UITabBar.appearance().scrollEdgeAppearance = appearance
    }

    /// Settings > Reduce Swipe Motion, or iOS Reduce Motion until the user picks.
    private var reduceSwipeMotion: Bool {
        reduceSwipeMotionChoice ?? systemReduceMotion
    }

    /// Its own property: inside `body`, the tabs plus the long modifier chain
    /// were too slow for the type checker on CI.
    private var tabs: some View {
        TabView(selection: navigationTransitions.tabSelectionBinding) {
            NavigationStack {
                permissionGatedView { SwipeHomeView() }
                    .recentlyDeletedNoticeInset()
            }
            .tabItem {
                Label("Swipe", systemImage: "rectangle.portrait.on.rectangle.portrait.angled")
            }
            .tag(AppTab.swipe)

            NavigationStack(path: navigationTransitions.cleanupPathBinding) {
                MediaSourceGate(mode: .cleanup) { permissionGatedView { CleanupHomeView() } }
                    .recentlyDeletedNoticeInset()
                    .navigationDestination(for: CleanupTool.self) { tool in
                        permissionGatedView { CleanupDestinationHost(tool: tool) }
                            .recentlyDeletedNoticeInset()
                    }
            }
            .tabItem {
                Label("Cleanup", systemImage: "sparkles")
            }
            .tag(AppTab.cleanup)

            NavigationStack(path: storagePathBinding) {
                MediaSourceGate(mode: .storage) { permissionGatedView { StorageDashboardView() } }
                    .recentlyDeletedNoticeInset()
                    .navigationDestination(for: StorageRoute.self) { route in
                        switch route {
                        case .activity:
                            ActivityView()
                                .recentlyDeletedNoticeInset()
                        }
                    }
            }
            .tabItem {
                Label("Storage", systemImage: "chart.pie")
            }
            .tag(AppTab.storage)

            NavigationStack {
                SettingsView()
                    .recentlyDeletedNoticeInset()
            }
            .tabItem {
                Label("Settings", systemImage: "gear")
            }
            .tag(AppTab.settings)
        }
    }

    /// Keeps the environment modifier chain separate from the lifecycle
    /// modifiers below so older Swift compilers can type-check both quickly.
    private var baseContent: some View {
        tabs
            .adaptiveSidebarStyle()
            .environment(appNavigation)
            .environment(libraryMonitor)
            .environment(scanSessionCoordinator)
            .environment(permissionHandler)
            .modifier(RootLanguageEnvironment(languageStore: languageStore))
            .environment(\.reduceSwipeMotion, reduceSwipeMotion)
            .preferredColorScheme(languageStore.appearance.colorScheme?.swiftUI)
            .tint(.blue)
    }

    var body: some View {
        baseContent
        .fullScreenCover(isPresented: onboardingBinding) {
            OnboardingView(
                permission: .notDetermined,
                onFinish: { hasCompletedOnboarding = true },
                onRequestAccess: { await permissionHandler.requestPermission() }
            )
            .modifier(RootLanguageEnvironment(languageStore: languageStore))
        }
        .onChange(of: scenePhase) { _, newPhase in
            Self.saveCachedLibraryReads(on: newPhase)
            if newPhase == .active {
                permissionHandler.updateState()
                // A widget button tapped while the app was backgrounded queued
                // its route in the App Group; apply it on the way back up.
                applyPendingWidgetRoute()
                Task { await offerLimitedLibraryPickerIfNeeded() }
            }
        }
        .onChange(of: hasCompletedOnboarding) { _, _ in
            // Onboarding owns the screen until it is dismissed; the offer waits
            // rather than stacking on the cover (iOS ignores the second
            // presentation anyway, which would waste the one offer).
            Task { await offerLimitedLibraryPickerIfNeeded() }
        }
        .onChange(of: permissionHandler.permissionState) { _, newState in
            Task { await offerLimitedLibraryPickerIfNeeded() }
            libraryMonitor.permissionDidChange()
            // APP-02: a first-launch permission grant happens in-foreground, so
            // scenePhase never re-fires — run the daily scan on the grant. The
            // coordinator's isScanning guard dedupes against any activation
            // scan still in flight.
            if newState == .authorized || newState == .limited {
                Task { await libraryMonitor.start() }
                Task { await widgetCoordinator.runDailyScanIfNeeded(modelContext: modelContext) }
            } else {
                Task { await widgetCoordinator.refreshReminder() }
            }
        }
        .onChange(of: libraryMonitor.generation) { _, _ in
            // APP-03: in-app cleanups bump the generation — refresh the widget
            // snapshot (debounced + deduped inside the coordinator) and
            // reconcile the cached lifetime savings the widget reads.
            Task {
                await widgetCoordinator.refreshAfterLibraryChange(modelContext: modelContext)
            }
        }
        .onChange(of: largeFileThreshold) { _, _ in
            // Covers the threshold controls in both Settings and Large Files.
            Task {
                await widgetCoordinator.refreshAfterLibraryChange(modelContext: modelContext)
            }
        }
        .onChange(of: shortcutScene.pendingShortcut.link, initial: true) { _, _ in
            if let link = shortcutScene.pendingShortcut.consume() {
                appNavigation.handle(link)
            }
        }
        .onChange(of: PendingRoute.shared.link) { _, newLink in
            // An App Intent set a route while the app is alive (warm launch /
            // foreground). Apply and clear it.
            if newLink != nil, let link = PendingRoute.shared.consume() {
                appNavigation.handle(link)
            }
        }
        .onOpenURL { url in
            if let link = DeepLink.from(url: url) {
                appNavigation.handle(link)
            }
        }
        .modifier(navigationTransitions)
        .task {
            // Cold launch where the intent's perform() ran before the view
            // appeared (so .onChange never fired): drain any pending route.
            if let link = PendingRoute.shared.consume() {
                appNavigation.handle(link)
            }
            // Same for a widget button tapped while the app was not running.
            applyPendingWidgetRoute()
            #if DEBUG
            // UI tests that need a deep screen skip the tab-and-scroll walk:
            // `-uitest-open-cleanup <rawValue>` pushes the tool directly.
            // Scrolling to a card in the LazyVGrid is exactly the flakiness
            // this replaces — a card below the fold may not exist in the
            // accessibility tree for the swipe loop to find at all.
            if let raw = UserDefaults.standard.string(forKey: "uitest-open-cleanup"),
               let tool = CleanupTool(rawValue: raw) {
                appNavigation.showCleanup(tool: tool)
            }
            #endif
            // Registering the library observer before access is decided can
            // raise the one-time iOS photo prompt over onboarding. Start it
            // only once access exists (the onChange below covers a grant).
            if permissionHandler.permissionState == .authorized || permissionHandler.permissionState == .limited {
                await libraryMonitor.start()
            }
            await offerLimitedLibraryPickerIfNeeded()
        }
    }

    /// Offers the system "which photos can this app see" picker when the app
    /// opens to an empty library under limited access.
    ///
    /// This is the state that reads as a broken app: permission is granted, so
    /// no gate appears, but every fetch returns nothing and every tool is empty.
    /// The in-app banner's "Add More Photos" needs the user to find it; opening
    /// the picker once per launch puts the fix in front of them instead.
    ///
    /// Once per launch, only when there is genuinely nothing to read, and never
    /// on top of onboarding or a sheet.
    @MainActor
    private func offerLimitedLibraryPickerIfNeeded() async {
        guard !hasOfferedLimitedLibraryPicker else { return }
        guard permissionHandler.permissionState == .limited else { return }
        guard hasCompletedOnboarding, scenePhase == .active else { return }
        // Claimed before the first `await`: two launch-triggered calls otherwise
        // both pass the guard while the wait or the census is in flight, and the
        // loser's failure used to clear the flag, so the picker came back on a
        // later foreground.
        hasOfferedLimitedLibraryPicker = true

        // Waited for, not sampled: this runs the instant `hasCompletedOnboarding`
        // flips, which is while onboarding's cover is still dismissing. A single
        // check failed on that frame and nothing else re-triggers the offer, so
        // the launch's only offer was silently dropped.
        guard await PhotoPermissionHandler.waitUntilReadyToPresent() else {
            // Still covered after the wait: hand the offer back rather than
            // burn it, and a later foreground tries again.
            hasOfferedLimitedLibraryPicker = false
            return
        }

        guard await PhotoLibraryService.shared.totalAssetCount() == 0 else {
            // Nothing to recover: hand the offer back.
            hasOfferedLimitedLibraryPicker = false
            return
        }
        // Let the launch frame land first: presenting during the same update as
        // the first tab render is what UIKit ignores.
        try? await Task.sleep(for: .milliseconds(400))
        // The live app state, not `scenePhase`: that environment value was
        // captured in this Task's copy of the view before the sleep, so it still
        // reports the old phase and would present the picker over a backgrounded
        // app.
        guard UIApplication.shared.applicationState == .active else {
            // Skipped, not offered: hand it back rather than burn it.
            hasOfferedLimitedLibraryPicker = false
            return
        }
        // A plain check here, deliberately not a wait: something that appeared
        // during the census is a screen the user just opened, so covering it is
        // the one thing this must not do.
        guard permissionHandler.permissionState == .limited,
              PhotoPermissionHandler.isReadyToPresentLimitedLibraryPicker else {
            hasOfferedLimitedLibraryPicker = false
            return
        }
        PhotoPermissionHandler.presentLimitedLibraryPicker()
    }

    /// iOS can end the app while it is in the background. Write the cached
    /// library reads first, so the next launch does not read every asset again
    /// (docs/large-library-performance.md), and finish the saved-scan writes
    /// still queued. Both run off the main thread, under a background-task
    /// assertion so iOS lets them finish.
    @MainActor
    @discardableResult
    static func saveCachedLibraryReads(
        on phase: ScenePhase,
        begin: @MainActor (@escaping @MainActor @Sendable () -> Void) -> UIBackgroundTaskIdentifier = {
            UIApplication.shared.beginBackgroundTask(withName: "TidyByte library cache", expirationHandler: $0)
        },
        end: @escaping @MainActor (UIBackgroundTaskIdentifier) -> Void = { UIApplication.shared.endBackgroundTask($0) },
        save: @escaping @Sendable () -> Void = { PhotoLibraryService.shared.saveCachedResources() },
        flush: @escaping @Sendable () async -> Void = { await SavedScanStore.flush() }
    ) -> Task<Void, Never>? {
        guard phase == .background else { return nil }
        var id = UIBackgroundTaskIdentifier.invalid
        var endRequested = false
        let finish: @MainActor @Sendable () -> Void = {
            endRequested = true
            guard id != .invalid else { return }
            let current = id
            id = .invalid
            end(current)
        }
        id = begin(finish)
        // Expiration can request the end before begin has returned its identifier.
        if endRequested { finish() }
        return Task.detached(priority: .utility) {
            save()
            await flush()
            await finish()
        }
    }

    /// Applies a destination queued by an interactive-widget button. The widget
    /// target's intents can't reference `DeepLink`, so they write a
    /// `WidgetRoute` into the shared App Group instead; this is the only place
    /// that turns one into navigation. `consume` clears it, so a route can't
    /// replay on every activation.
    private func applyPendingWidgetRoute() {
        guard let route = AppGroupStore.consumePendingRoute() else { return }
        switch route {
        case .activity:
            appNavigation.handle(.activity)
        }
    }

    /// Drives the first-run cover.
    ///
    /// The decision itself lives in `AppPreferences.shouldPresentOnboarding` so
    /// the "fresh install only" rule is unit-tested rather than duplicated here.
    /// The setter records completion, so onboarding cannot reappear even if the
    /// user dismisses it via Skip.
    private var onboardingBinding: Binding<Bool> {
        Binding(
            get: {
                #if DEBUG
                // UI tests need a deterministic first-run screen: the simulator
                // persists its photo-permission grant across runs, so
                // `shouldPresentOnboarding` would otherwise return false after
                // any test that granted access.
                //
                // The force bypasses only the *permission* half of the gate, not
                // the completion flag — returning an unconditional true here
                // would make the cover impossible to dismiss, including via Skip.
                if forceOnboardingForUITests {
                    return !hasCompletedOnboarding
                }
                #endif
                return AppPreferences.shouldPresentOnboarding(
                    hasCompleted: hasCompletedOnboarding,
                    permissionState: permissionHandler.permissionState
                )
            },
            set: { isPresented in
                if !isPresented { hasCompletedOnboarding = true }
            }
        )
    }

    /// Custom binding whose setter is only invoked by user taps on a tab, so
    /// programmatic switches (deep links / App Intents) don't fire the
    /// selection haptic (APP-05).
    private var navigationTransitions: RootNavigationTransitions {
        RootNavigationTransitions(appNavigation: appNavigation, scanSessionCoordinator: scanSessionCoordinator)
    }

    private var storagePathBinding: Binding<[StorageRoute]> {
        Binding(
            get: { appNavigation.storagePath },
            set: { appNavigation.storagePath = $0 }
        )
    }

    @ViewBuilder
    private func permissionGatedView<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        switch permissionHandler.permissionState {
        case .authorized, .limited:
            content()
        default:
            PhotoPermissionView(permissionHandler: permissionHandler)
        }
    }
}

enum AppTab: Hashable {
    case swipe
    case cleanup
    case storage
    case settings
}

private extension View {
    /// Adopts the platform's own adaptive tab style on iOS 18+, and stays a
    /// plain tab bar everywhere else.
    ///
    /// Deliberately NOT a `NavigationSplitView` rewrite: the four sections each
    /// carry their own `NavigationStack` with its own typed path, and rebuilding
    /// that by hand would put the iPhone navigation — deep links, App Intents,
    /// widget routes, the swipe-session deletion gate — at risk for no user
    /// benefit. `sidebarAdaptable` is the platform's own answer: the same
    /// `TabView` renders as a tab bar on iPhone and a collapsible sidebar where
    /// there is room for one, with keyboard navigation for free. Which pose that
    /// is follows the available space, not the device, so a foldable resizing
    /// into or out of a sidebar pose is handled by the style itself.
    ///
    /// The `#available` split exists because the style is iOS 18+ and the app
    /// targets iOS 17. On 17 the tab bar stays, which is exactly what it shipped
    /// with — a graceful degradation rather than a reason to raise the
    /// deployment target.
    @ViewBuilder
    func adaptiveSidebarStyle() -> some View {
        if #available(iOS 18.0, *) {
            self.tabViewStyle(.sidebarAdaptable)
        } else {
            self
        }
    }
}

struct FormattingLocaleKey: EnvironmentKey {
    static let defaultValue = Locale.current
}

extension EnvironmentValues {
    var formattingLocale: Locale {
        get { self[FormattingLocaleKey.self] }
        set { self[FormattingLocaleKey.self] = newValue }
    }
}

struct RootLanguageEnvironment: ViewModifier {
    let languageStore: LanguageStore

    func body(content: Content) -> some View {
        content
            .environment(languageStore)
            .environment(\.locale, languageStore.locale)
            .environment(\.formattingLocale, languageStore.formattingLocale)
            .environment(\.layoutDirection, languageStore.layoutDirection)
    }
}

/// Both user actions and programmatic routes notify the scan coordinator after
/// SwiftUI has applied the change. A binding setter only updates navigation.
struct RootNavigationTransitions: ViewModifier {
    let appNavigation: AppNavigation
    let scanSessionCoordinator: ScanSessionCoordinator

    var tabSelectionBinding: Binding<AppTab> {
        Binding(
            get: { appNavigation.selectedTab },
            set: { newTab in
                // A tap on a tab is the user naming a destination, so it also
                // retires any request parked behind a session's pending
                // deletions — otherwise that older request could replay much
                // later and undo the choice they just made.
                appNavigation.selectTabManually(newTab)
                HapticHelper.selection()
            }
        )
    }

    var cleanupPathBinding: Binding<[CleanupTool]> {
        Binding(
            get: { appNavigation.cleanupPath },
            set: { newPath in
                appNavigation.cleanupPath = newPath
            }
        )
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: appNavigation.cleanupPath) { oldPath, newPath in
                scanSessionCoordinator.prepareForNavigation(from: oldPath, to: newPath)
                // The Cleanup stack can host a swipe session (Screenshots, Blurry,
                // Smart Categories). A navigation request parked behind that
                // session's pending deletions replays only once the stack is no
                // longer holding it — leaving the stack by any route (a commit, a
                // discard, the back button) is the signal. The replayed link is
                // itself guarded, so an early call is a no-op.
                appNavigation.applyDeferredLinkIfPossible()
            }
            .onChange(of: appNavigation.selectedTab) { oldTab, newTab in
                scanSessionCoordinator.prepareForTabChange(
                    from: oldTab,
                    to: newTab,
                    path: appNavigation.cleanupPath
                )
            }
    }
}
