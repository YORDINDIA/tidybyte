import Foundation
@testable import MacOSCleanerCore
import XCTest

final class ProcessReadingPropertyTests: XCTestCase {
    func testOnlyMatchingKnownProcessIdentitiesCanProduceRates() {
        let starts: [Date?] = [nil, Date(timeIntervalSince1970: 1), Date(timeIntervalSince1970: 1.001)]
        func counters(start: Date?, total: Int64) -> ProcessProbe.ProcessUsageCounters {
            .init(cpuTimeSeconds: 0, diskReadBytes: total, diskWrittenBytes: 0, wakeups: 0, energy: 0, startedAt: start)
        }
        for previousStart in starts {
            for currentStart in starts {
                for bytes: Int64 in [0, 80, 144] {
                    let rates = ProcessProbe.tickRates(
                        previous: counters(start: previousStart, total: 80),
                        current: counters(start: currentStart, total: bytes), interval: 2)
                    let expected = currentStart != nil && previousStart == currentStart ? Double(max(0, bytes - 80)) / 2 : nil
                    XCTAssertEqual(rates?.diskReadPerSecond, expected)
                }
            }
        }
    }

    func testQuotedNettopProcessFieldsRoundTripWithRatesAndCounters() throws {
        let atoms = ["app", ",", "\"", "猫", ".helper"]
        let layouts = [
            (["bytes_in", "bytes_out"], ["789", "45"], 789.0, 45.0),
            (["bytes_out", "bytes_in"], ["45", "789"], 789.0, 45.0),
            (["bytes_in", "bytes_out", "bytes_out_per_s", "bytes_in_per_s"], ["789", "45", "2", "1"], 1.0, 2.0)
        ]
        for first in atoms {
            for last in atoms {
                let name = first + last
                for pid: Int32 in [1, 123, .max] {
                    let escaped = name.replacingOccurrences(of: "\"", with: "\"\"")
                    for (columns, values, download, upload) in layouts {
                        let header = (["time", "process"] + columns).joined(separator: ",")
                        let line = (["t", "\"\(escaped).\(pid)\""] + values).joined(separator: ",")
                        let rows = MonitoringEngine.parseNettopCSV(header + "\n" + line)
                        let row = try XCTUnwrap(rows.first)
                        XCTAssertEqual(rows.count, 1)
                        XCTAssertEqual(row.name, name)
                        XCTAssertEqual(row.pid, pid)
                        XCTAssertEqual(row.downloadPerSecond, download)
                        XCTAssertEqual(row.uploadPerSecond, upload)
                    }
                }
            }
        }
    }

    func testInvalidProcessOutputPreservesBothAdjacentUTF8Fragments() {
        let fragments = ["", "log ", "é", "e\u{301}", "猫", "📄"]
        let invalid: [([UInt8], String)] = [([0xff], "�"), ([0xc0, 0xaf], "��"), ([0xe2, 0x82], "�")]
        for prefix in fragments {
            for suffix in fragments {
                for (invalidBytes, replacement) in invalid {
                    let data = Data(Array(prefix.utf8) + invalidBytes + Array(suffix.utf8))
                    XCTAssertEqual(Array(ProcessRunner.readableText(data).utf8), Array((prefix + replacement + suffix).utf8))
                }
            }
        }
    }

    func testNarrowMonitorIntegersRoundTripAsJSONNumbers() throws {
        var input: [Any] = []
        var expected: [Int] = []
        for byte in UInt8.min...UInt8.max {
            let signed = Int8(bitPattern: byte)
            input.append(contentsOf: [signed as Any, byte as Any])
            expected.append(contentsOf: [Int(signed), Int(byte)])
            for high: UInt16 in [0x00, 0x7f, 0x80, 0xff] {
                let word = (high << 8) | UInt16(byte)
                let signedWord = Int16(bitPattern: word)
                input.append(contentsOf: [signedWord as Any, word as Any])
                expected.append(contentsOf: [Int(signedWord), Int(word)])
            }
        }
        let data = try XCTUnwrap(JSONSanitizing.data(["readings": input]))
        let decoded = try JSONDecoder().decode([String: [Int]].self, from: data)
        XCTAssertEqual(decoded["readings"], expected)
    }
}
