// swift-tools-version: 6.0

import PackageDescription

/// `APP_STORE=1 swift build -Xswiftc -DAPP_STORE --scratch-path .build/app-store-scratch` builds the sandboxed
/// channel. Direct builds update themselves through Sparkle.
let appStore = Context.environment["APP_STORE"] == "1"
let channelSettings: [SwiftSetting] = appStore ? [.define("APP_STORE")] : []

let package = Package(
    name: "Tidybyte",
    defaultLocalization: "en",
    platforms: [
        .macOS("26.0")
    ],
    products: [
        .library(name: "MacOSCleanerCore", targets: ["MacOSCleanerCore"]),
        .executable(name: "Tidybyte", targets: ["MacOSCleaner"]),
        .executable(name: "tidybyte-mcp", targets: ["MacOSCleanerMCP"])
    ],
    dependencies: appStore ? [] : [.package(url: "https://github.com/sparkle-project/Sparkle", from: "2.10.1")],
    targets: [
        .target(
            name: "MacOSCleanerCore",
            path: "Sources/MacOSCleanerCore",
            swiftSettings: [
                .swiftLanguageMode(.v6)
            ] + channelSettings,
            linkerSettings: [
                .linkedLibrary("sqlite3")
            ],
            plugins: ["LocalizationCatalog"]
        ),
        .target(
            name: "MacOSCleanerAppKit",
            dependencies: ["MacOSCleanerCore"],
            path: "Sources/MacOSCleanerAppKit",
            swiftSettings: [
                .swiftLanguageMode(.v6)
                // The monitor menu bar scenes read system-wide state, which the
                // sandboxed App Store build cannot, so they only compile for
                // the direct channel.
            ] + channelSettings + (appStore ? [] : [.define("MONITOR_SCENES")]),
            plugins: ["LocalizationCatalog"]
        ),
        .executableTarget(
            name: "MacOSCleaner",
            dependencies: ["MacOSCleanerCore", "MacOSCleanerAppKit"]
                + (appStore ? [] : [.product(name: "Sparkle", package: "Sparkle")]),
            path: "Sources/MacOSCleaner",
            swiftSettings: [
                .swiftLanguageMode(.v6)
            ] + channelSettings
        ),
        .target(
            name: "MacOSCleanerMCPLibrary",
            dependencies: ["MacOSCleanerCore"],
            path: "Sources/MacOSCleanerMCPLibrary",
            swiftSettings: [
                .swiftLanguageMode(.v6)
            ] + channelSettings
        ),
        .executableTarget(
            name: "MacOSCleanerMCP",
            dependencies: ["MacOSCleanerCore", "MacOSCleanerMCPLibrary"],
            path: "Sources/MacOSCleanerMCP",
            swiftSettings: [
                .swiftLanguageMode(.v6)
            ] + channelSettings
        ),
        .plugin(name: "LocalizationCatalog", capability: .buildTool()),
        .testTarget(
            name: "MacOSCleanerTests",
            // The MCP server logic lives in a library target: test bundles
            // cannot link against an executable target under xcodebuild.
            dependencies: ["MacOSCleanerCore", "MacOSCleanerAppKit", "MacOSCleanerMCPLibrary"],
            exclude: [
                "UserStories/UX/UX_USER_BEHAVIOR_TEST_CASES.md",
                "UserStories/UX/README.md"
            ],
            swiftSettings: [
                .swiftLanguageMode(.v6)
            ] + channelSettings
        )
    ]
)
