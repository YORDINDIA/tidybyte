import Foundation

/// A GeoNames place, decoded from `places-v1.bin`.
struct Place: Sendable, Hashable {
    /// Row in the binary. Changes when the file is rebuilt, so never persist it.
    let row: Int
    let name: String
    let latitude: Double
    let longitude: Double
    let population: UInt32
    /// ISO 3166-1 alpha-2 code.
    let countryCode: String
    /// GeoNames continent code (AF, AN, AS, EU, NA, OC, SA), nil when unknown.
    let continentCode: String?
    /// For example "US.NY". Nil when GeoNames has none.
    let admin1Key: String?
    let admin1Name: String?
    let timeZoneId: String

    /// Survives rebuilds. Persisted candidate keys use this, not `row`.
    var stableId: String { "\(countryCode)|\(admin1Key ?? "")|\(name)" }
}

enum PlaceIndexError: Error, Equatable {
    case unreadable
    case badMagic
    case unsupportedVersion(UInt32)
    case truncated
    case corrupt(String)
}

/// The offline place table (`places-v1.bin`, TBPL v1). Memory-mapped and never
/// changed after it loads, so one instance is shared safely across threads.
struct PlaceIndex: Sendable {
    /// Kilometres per degree of latitude used to pick bands. 111.195 is the
    /// exact value for a 6,371 km radius; 111.0 pads it so the band window
    /// always contains the haversine circle. Membership is decided by the
    /// haversine test, never by this box.
    private static let kmPerLatitudeDegree = 111.0
    private static let bandSlots = 181
    private static let lastBand = 179
    private static let headerSize = 64

    private struct Country: Sendable {
        let code: String
        let continent: String
    }

    private struct Admin1: Sendable {
        let key: String
        let name: String
    }

    /// Byte offsets of each section, from the header.
    private struct Sections: Sendable {
        var latitude = 0, longitude = 0, population = 0, country = 0, admin1 = 0
        var zone = 0, feature = 0, nameOffset = 0, nameLength = 0, tables = 0, pool = 0
    }

    private let data: Data
    private let placeCount: Int
    private let bandStarts: [Int]
    private let sections: Sections
    private let poolLength: Int
    private let countries: [Country]
    private let zones: [String]
    private let admin1: [Admin1]

    /// Maps the file and checks the header, every section bound and every row
    /// index. Throws on any mismatch; a damaged file never returns partial data.
    init(fileURL: URL) throws {
        guard let mapped = try? Data(contentsOf: fileURL, options: .alwaysMapped) else {
            throw PlaceIndexError.unreadable
        }
        try self.init(data: mapped)
    }

    init(data: Data) throws {
        let parsed = try data.withUnsafeBytes { try Self.parse($0) }
        self.data = data
        placeCount = parsed.placeCount
        bandStarts = parsed.bandStarts
        sections = parsed.sections
        poolLength = parsed.poolLength
        countries = parsed.countries
        zones = parsed.zones
        admin1 = parsed.admin1
    }

    /// Time zone identifiers used by the table. Tests check each one resolves.
    var timeZoneIdentifiers: [String] { zones }

    /// The nearest place within `maxKm`, scored as
    /// `km - kmPerDecade * log10(max(population, 500))`. The lowest score wins.
    /// A tie goes to the shorter distance. Returns nil when no place is in range.
    func nearest(to latitude: Double, longitude: Double, maxKm: Double = 50, kmPerDecade: Double = 5) -> Place? {
        guard latitude.isFinite, longitude.isFinite, abs(latitude) <= 90, maxKm >= 0, placeCount > 0 else {
            return nil
        }
        let lon = Self.wrapped(longitude)
        let span = maxKm / Self.kmPerLatitudeDegree
        let widestLatitude = min(abs(latitude) + span, 89.9) * .pi / 180
        let halfWidth = span / cos(widestLatitude)
        let wholeBands = halfWidth >= 180
        let s = sections
        let starts = bandStarts

        return data.withUnsafeBytes { raw -> Place? in
            var best: (row: Int, score: Double, km: Double)?

            func lonE5(_ row: Int) -> Int { Int(Self.int32(raw, s.longitude + 4 * row)) }

            func consider(_ row: Int) {
                let placeLatitude = Double(Self.int32(raw, s.latitude + 4 * row)) / 1e5
                guard abs(placeLatitude - latitude) * Geo.kmPerDegree <= maxKm else { return }
                let placeLongitude = Double(lonE5(row)) / 1e5
                let km = Geo.distanceKm(latitude, lon, placeLatitude, placeLongitude)
                guard km <= maxKm else { return }
                let score = Self.score(distanceKm: km,
                                       population: Self.uint32(raw, s.population + 4 * row),
                                       kmPerDecade: kmPerDecade)
                if let current = best, score > current.score || (score == current.score && km >= current.km) {
                    return
                }
                best = (row, score, km)
            }

            // Rows in one band are sorted by longitude, so a window is two binary searches.
            func scan(_ start: Int, _ end: Int, _ low: Int, _ high: Int) {
                var lo = start, hi = end
                while lo < hi {
                    let mid = (lo + hi) / 2
                    if lonE5(mid) < low { lo = mid + 1 } else { hi = mid }
                }
                var row = lo
                while row < end, lonE5(row) <= high {
                    consider(row)
                    row += 1
                }
            }

            func e5(_ degrees: Double) -> Int { Int((degrees * 1e5).rounded(.down)) }
            let lowerBand = Self.band(latitude - span)
            let upperBand = Self.band(latitude + span)
            for band in lowerBand...upperBand {
                let start = starts[band], end = starts[band + 1]
                guard start < end else { continue }
                if wholeBands {
                    scan(start, end, Int.min, Int.max)
                } else if lon - halfWidth < -180 {
                    scan(start, end, e5(lon - halfWidth + 360), e5(180))
                    scan(start, end, e5(-180), e5(lon + halfWidth))
                } else if lon + halfWidth > 180 {
                    scan(start, end, e5(lon - halfWidth), e5(180))
                    scan(start, end, e5(-180), e5(lon + halfWidth - 360))
                } else {
                    scan(start, end, e5(lon - halfWidth), e5(lon + halfWidth))
                }
            }
            guard let winner = best else { return nil }
            return Self.place(at: winner.row, raw, sections: s, countries: countries, zones: zones,
                              admin1: admin1, poolLength: poolLength)
        }
    }

    static func score(distanceKm: Double, population: UInt32, kmPerDecade: Double) -> Double {
        distanceKm - kmPerDecade * log10(Double(max(population, 500)))
    }

    static func band(_ latitude: Double) -> Int {
        min(max(Int(floor(latitude)) + 90, 0), lastBand)
    }

    static func wrapped(_ longitude: Double) -> Double {
        var value = longitude.truncatingRemainder(dividingBy: 360)
        if value >= 180 { value -= 360 } else if value < -180 { value += 360 }
        return value
    }

    // MARK: - Decoding

    private static func place(at row: Int, _ raw: UnsafeRawBufferPointer, sections s: Sections,
                              countries: [Country], zones: [String], admin1: [Admin1], poolLength: Int) -> Place {
        let country = countries[Int(uint16(raw, s.country + 2 * row))]
        let admin1Index = Int(uint16(raw, s.admin1 + 2 * row))
        let nameOffset = Int(uint32(raw, s.nameOffset + 4 * row))
        let nameLength = Int(uint16(raw, s.nameLength + 2 * row))
        let region = admin1Index == 0xffff ? nil : admin1[admin1Index]
        return Place(
            row: row,
            name: string(raw, s.pool + nameOffset, nameLength),
            latitude: Double(int32(raw, s.latitude + 4 * row)) / 1e5,
            longitude: Double(int32(raw, s.longitude + 4 * row)) / 1e5,
            population: uint32(raw, s.population + 4 * row),
            countryCode: country.code,
            continentCode: country.continent.isEmpty ? nil : country.continent,
            admin1Key: region?.key,
            admin1Name: region?.name,
            timeZoneId: zones[Int(uint16(raw, s.zone + 2 * row))]
        )
    }

    @inline(__always)
    private static func uint16(_ raw: UnsafeRawBufferPointer, _ at: Int) -> UInt16 {
        UInt16(littleEndian: raw.loadUnaligned(fromByteOffset: at, as: UInt16.self))
    }

    @inline(__always)
    private static func uint32(_ raw: UnsafeRawBufferPointer, _ at: Int) -> UInt32 {
        UInt32(littleEndian: raw.loadUnaligned(fromByteOffset: at, as: UInt32.self))
    }

    @inline(__always)
    private static func int32(_ raw: UnsafeRawBufferPointer, _ at: Int) -> Int32 {
        Int32(littleEndian: raw.loadUnaligned(fromByteOffset: at, as: Int32.self))
    }

    private static func string(_ raw: UnsafeRawBufferPointer, _ at: Int, _ length: Int) -> String {
        String(decoding: UnsafeRawBufferPointer(rebasing: raw[at..<(at + length)]), as: UTF8.self)
    }

    // MARK: - Parsing

    private struct Parsed {
        let placeCount: Int
        let bandStarts: [Int]
        let sections: Sections
        let poolLength: Int
        let countries: [Country]
        let zones: [String]
        let admin1: [Admin1]
    }

    private static func parse(_ raw: UnsafeRawBufferPointer) throws -> Parsed {
        guard raw.count >= headerSize else { throw PlaceIndexError.truncated }
        guard raw.loadUnaligned(fromByteOffset: 0, as: UInt32.self) == UInt32(littleEndian: 0x4c504254) else {
            throw PlaceIndexError.badMagic   // "TBPL" read as little-endian UInt32
        }
        let version = uint32(raw, 4)
        guard version == 1 else { throw PlaceIndexError.unsupportedVersion(version) }
        let n = Int(uint32(raw, 8))
        guard Int(uint32(raw, 12)) == bandSlots else { throw PlaceIndexError.corrupt("band count") }

        let offsets = (0..<12).map { Int(uint32(raw, 16 + 4 * $0)) }
        var s = Sections()
        s.latitude = offsets[1]; s.longitude = offsets[2]; s.population = offsets[3]
        s.country = offsets[4]; s.admin1 = offsets[5]; s.zone = offsets[6]; s.feature = offsets[7]
        s.nameOffset = offsets[8]; s.nameLength = offsets[9]; s.tables = offsets[10]; s.pool = offsets[11]
        let bandTable = offsets[0]

        // Each section must start after the header, on an 8-byte boundary, and fit in the file.
        func require(_ at: Int, _ bytes: Int, _ name: String) throws {
            guard at % 8 == 0, at >= headerSize, at + bytes <= raw.count else {
                throw at + bytes > raw.count ? PlaceIndexError.truncated : PlaceIndexError.corrupt(name)
            }
        }
        try require(bandTable, (bandSlots + 1) * 4, "band table")
        try require(s.latitude, 4 * n, "latitude")
        try require(s.longitude, 4 * n, "longitude")
        try require(s.population, 4 * n, "population")
        try require(s.country, 2 * n, "country")
        try require(s.admin1, 2 * n, "admin1")
        try require(s.zone, 2 * n, "time zone")
        try require(s.feature, n, "feature")
        try require(s.nameOffset, 4 * n, "name offset")
        try require(s.nameLength, 2 * n, "name length")
        try require(s.tables, 0, "tables")
        try require(s.pool, 0, "name pool")
        guard s.tables <= s.pool else { throw PlaceIndexError.corrupt("tables overlap name pool") }
        let poolLength = raw.count - s.pool

        // Tables: u16 count, then entries of 1-byte length + UTF-8.
        var p = s.tables
        func readString() throws -> String {
            guard p < s.pool else { throw PlaceIndexError.corrupt("table overrun") }
            let length = Int(raw[p])
            guard p + 1 + length <= s.pool else { throw PlaceIndexError.corrupt("table string overrun") }
            let value = string(raw, p + 1, length)
            p += 1 + length
            return value
        }
        func readCount() throws -> Int {
            guard p + 2 <= s.pool else { throw PlaceIndexError.corrupt("table count overrun") }
            let value = Int(uint16(raw, p))
            p += 2
            return value
        }
        let countryCount = try readCount()
        var countries: [Country] = []
        for _ in 0..<countryCount {
            let code = try readString()
            countries.append(Country(code: code, continent: try readString()))
        }
        let zoneCount = try readCount()
        let zones = try (0..<zoneCount).map { _ in try readString() }
        let featureCount = try readCount()
        let featureTable = try (0..<featureCount).map { _ in try readString() }
        let admin1Count = try readCount()
        var admin1: [Admin1] = []
        for _ in 0..<admin1Count {
            let key = try readString()
            admin1.append(Admin1(key: key, name: try readString()))
        }

        // Band starts: 181 slots plus the end, monotonic, from 0 to the row count.
        let starts = (0...bandSlots).map { Int(uint32(raw, bandTable + 4 * $0)) }
        guard starts.first == 0, starts.last == n, zip(starts, starts.dropFirst()).allSatisfy({ pair in pair.0 <= pair.1 }) else {
            throw PlaceIndexError.corrupt("band table")
        }

        // Every row must point inside the tables and the name pool.
        for row in 0..<n {
            let latitude = Int(int32(raw, s.latitude + 4 * row))
            let longitude = Int(int32(raw, s.longitude + 4 * row))
            guard abs(latitude) <= 9_000_000, abs(longitude) <= 18_000_000 else {
                throw PlaceIndexError.corrupt("coordinates in row \(row)")
            }
            guard Int(uint16(raw, s.country + 2 * row)) < countries.count,
                  Int(uint16(raw, s.zone + 2 * row)) < zones.count,
                  Int(raw[s.feature + row]) < featureTable.count else {
                throw PlaceIndexError.corrupt("table index in row \(row)")
            }
            let admin1Index = Int(uint16(raw, s.admin1 + 2 * row))
            guard admin1Index == 0xffff || admin1Index < admin1.count else {
                throw PlaceIndexError.corrupt("admin1 index in row \(row)")
            }
            let nameEnd = Int(uint32(raw, s.nameOffset + 4 * row)) + Int(uint16(raw, s.nameLength + 2 * row))
            guard nameEnd <= poolLength else { throw PlaceIndexError.corrupt("name in row \(row)") }
        }

        return Parsed(placeCount: n, bandStarts: starts, sections: s, poolLength: poolLength,
                      countries: countries, zones: zones, admin1: admin1)
    }
}

/// Great-circle distance. The detectors use this for every distance check.
enum Geo {
    static let earthRadiusKm = 6371.0
    /// Kilometres per degree along a meridian for `earthRadiusKm`.
    static let kmPerDegree = earthRadiusKm * .pi / 180

    static func distanceKm(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let phi1 = lat1 * .pi / 180, phi2 = lat2 * .pi / 180
        let dPhi = phi2 - phi1, dLambda = (lon2 - lon1) * .pi / 180
        let h = sin(dPhi / 2) * sin(dPhi / 2) + cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * earthRadiusKm * asin(min(1, sqrt(h)))
    }
}

/// Resolves coordinates to places. Each 0.01° cell is looked up once, at the
/// cell centre, so the answer does not depend on the order photos arrive.
// shortcut: one lookup per 0.01° cell (about 1.1 km), so a photo near a place boundary can take a neighbour's name, upgrade to a per-photo lookup if titles must follow exact positions
struct PlaceCache {
    private struct Cell: Hashable {
        let latitude: Int
        let longitude: Int
    }

    private let index: PlaceIndex
    private var places: [Cell: Place?] = [:]
    private var zones: [String: TimeZone?] = [:]

    init(index: PlaceIndex) {
        self.index = index
    }

    mutating func place(latitude: Double, longitude: Double) -> Place? {
        let cell = Cell(latitude: Int((latitude * 100).rounded(.down)), longitude: Int((longitude * 100).rounded(.down)))
        if let cached = places[cell] { return cached }
        let found = index.nearest(to: (Double(cell.latitude) + 0.5) / 100, longitude: (Double(cell.longitude) + 0.5) / 100)
        places[cell] = .some(found)   // a bare nil would remove the key, not cache a miss
        return found
    }

    /// The place's zone, or `fallback` when there is no place or its zone id does not resolve.
    mutating func timeZone(for place: Place?, fallback: TimeZone) -> TimeZone {
        guard let id = place?.timeZoneId else { return fallback }
        if let cached = zones[id] { return cached ?? fallback }
        let zone = TimeZone(identifier: id)
        zones[id] = .some(zone)
        return zone ?? fallback
    }
}
