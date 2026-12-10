import Darwin
import Foundation

extension DuplicateDetector {
    /// Inode and status-change time from one lstat, with the time kept as integer
    /// nanoseconds. Nil when the file cannot be read.
    static func changeStamp(of url: URL) -> (inode: UInt64, changedAtNanoseconds: Int64)? {
        var info = stat()
        guard lstat(url.path, &info) == 0 else { return nil }
        let nanoseconds = Int64(info.st_ctimespec.tv_sec) * 1_000_000_000 + Int64(info.st_ctimespec.tv_nsec)
        return (UInt64(info.st_ino), nanoseconds)
    }
}
