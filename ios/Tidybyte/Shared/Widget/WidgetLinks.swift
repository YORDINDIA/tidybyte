import Foundation

/// URLs used by widget taps and parsed by the app.
enum WidgetLinks {
    static let scheme = "tidybyte"
    static let storageHost = "storage"
    static let cleanupHost = "cleanup"

    static let swipe = URL(string: "\(scheme)://swipe")!
    static let duplicates = URL(string: "\(scheme)://\(cleanupHost)/duplicates")!
    static let storage = URL(string: "\(scheme)://\(storageHost)")!
    static let screenshots = URL(string: "\(scheme)://\(cleanupHost)/screenshots")!
    static let largeFiles = URL(string: "\(scheme)://\(cleanupHost)/largeFiles")!
}
