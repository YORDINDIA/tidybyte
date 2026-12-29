/// Decides whether a library fetch may still replace a tool's rows. A fetch that
/// started before the rows last changed holds a list from before that change:
/// showing it would bring a deleted item back, and a delete or a batch that
/// starts from such a row fails.
struct ListFetchOrder {
    private var started = 0
    private var settled = 0

    /// Call before the fetch, and pass the result to `accept`.
    mutating func begin() -> Int {
        started += 1
        return started
    }

    /// True when nothing newer has settled the rows. The caller then shows the
    /// fetch, so an older one that is still running is refused.
    mutating func accept(_ fetch: Int) -> Bool {
        guard fetch > settled else { return false }
        settled = fetch
        return true
    }

    /// The rows changed: every fetch still running is out of date.
    mutating func rowsChanged() {
        settled = started
    }
}
