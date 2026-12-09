import Foundation

/// Stall limit shared by the iCloud video load and the Live Photo still
/// download. A load fails only after this long with no progress, so a slow
/// download that keeps moving completes.
enum LoadStall {
    static let limit: Duration = .seconds(20)

    /// Reference point for exact, comparable elapsed durations.
    private static let origin = ContinuousClock.now

    /// Elapsed time since `origin` on the continuous clock. It keeps running while the
    /// device sleeps, as `Task.sleep` does, so the deadline and the sleep share
    /// one timebase. Uptime would pause during sleep and push a stall back by the sleep time.
    static func now(at instant: ContinuousClock.Instant = .now) -> Duration {
        origin.duration(to: instant)
    }
}

/// The deadline of a load that is still making progress. Pure: the caller
/// passes the time, so tests can feed fake timestamps.
struct StallDeadline: Sendable {
    let limit: Duration
    private(set) var lastProgress: Duration

    init(limit: Duration, startedAt now: Duration) {
        self.limit = limit
        self.lastProgress = now
    }

    /// Progress moves the deadline forward. A late, older timestamp cannot move it back.
    mutating func recordProgress(at now: Duration) {
        lastProgress = max(lastProgress, now)
    }

    /// Seconds left before the load counts as stalled. Zero means stalled.
    func remaining(at now: Duration) -> Duration {
        max(.zero, limit - (now - lastProgress))
    }
}

/// Holds a `StallDeadline` behind an actor. Progress callbacks run on
/// arbitrary queues, so they only hop into this actor.
actor StallWatch {
    private var deadline: StallDeadline
    private let clock: @Sendable () -> ContinuousClock.Instant

    init(limit: Duration = LoadStall.limit, clock: @escaping @Sendable () -> ContinuousClock.Instant = { .now }) {
        self.clock = clock
        deadline = StallDeadline(limit: limit, startedAt: LoadStall.now(at: clock()))
    }

    func recordProgress(at now: Duration) {
        deadline.recordProgress(at: now)
    }

    func remaining() -> Duration {
        deadline.remaining(at: LoadStall.now(at: clock()))
    }
}

/// Calls `onStall` once the watch runs out of time. Cancel the returned task to stop it.
func watchForStall(
    _ watch: StallWatch,
    sleep: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0, clock: .continuous) },
    onStall: @escaping @Sendable () -> Void
) -> Task<Void, Never> {
    Task {
        while !Task.isCancelled {
            let remaining = await watch.remaining()
            if remaining <= .zero {
                onStall()
                return
            }
            try? await sleep(remaining)
        }
    }
}

/// A value that callbacks on other queues read or write. PhotoKit completion
/// and cancel paths run on arbitrary queues, so every access takes the lock.
/// Never call PhotoKit while holding it: a synchronous callback would re-enter it.
final class LockedValue<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Value

    init(_ value: Value) {
        self.value = value
    }

    func withValue<Result>(_ body: (inout Value) -> Result) -> Result {
        lock.lock()
        defer { lock.unlock() }
        return body(&value)
    }
}
