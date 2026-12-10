import Foundation

/// Keeps one value that is built from localized strings, and builds it again
/// when the app language changes.
///
/// A plain `static let` would serve the launch-time language for the life of
/// the process, because the user can switch language while the app runs
/// (`LanguageStore.setLanguage`, which writes `LanguagePreferenceStore`). A
/// computed property that rebuilds on every access is correct but costs a set of
/// bundle lookups per call, and lists call it once per row. This cache holds the
/// value for the language it was built in: a read compares the language
/// (`L10n.currentOverride`: two `UserDefaults` string reads) and returns the
/// stored value.
///
/// The language is part of the key, not a notification, so a change made by any
/// path (the store, a test, another process through the App Group) is seen on
/// the next read. With no override the app follows the device, and the device
/// language cannot change inside a running process, so the key stays constant.
///
/// Thread-safe: presets are read from the main actor, from actors, and from
/// detached tasks. The lock is held while building, so two threads that miss
/// at once build the value once.
final class LocalizedValueCache<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: (language: String, value: Value)?
    private let language: @Sendable () -> String
    private let build: @Sendable () -> Value

    /// - Parameters:
    ///   - build: Builds the value. It must not read this cache.
    ///   - language: The key the value depends on. Defaults to the app
    ///     language override, the same input `L10n.string` resolves against.
    init(
        build: @escaping @Sendable () -> Value,
        language: @escaping @Sendable () -> String = { L10n.currentOverride?.rawValue ?? "" }
    ) {
        self.language = language
        self.build = build
    }

    var value: Value {
        let key = language()
        lock.lock()
        defer { lock.unlock() }
        if let stored, stored.language == key { return stored.value }
        let built = build()
        stored = (key, built)
        return built
    }
}
