/// The wall-clock limits in these tests were measured on Apple silicon.
enum PerformanceLimit {
    /// CI's Intel Macs are slower: 0.104 s against the 0.1 s limit in
    /// `PlaceIndexTests`, 2.61 s against the 2 s limit in `TripDetectorTests`.
    /// Twice the limit still catches a quadratic regression.
    #if arch(x86_64)
    static let hostScale = 2.0
    #else
    static let hostScale = 1.0
    #endif
}
