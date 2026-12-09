import Foundation

public struct FileSystemTrashProvider: TrashService {
    public init() {}
    public func trashItem(at url: URL) throws -> URL? {
        guard NSClassFromString("XCTestCase") == nil else {
            throw CocoaError(.featureUnsupported, userInfo: [NSFilePathErrorKey: url.path])
        }
        var result: NSURL?
        try FileManager.default.trashItem(at: url, resultingItemURL: &result)
        return result as URL?
    }
}
