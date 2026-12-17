import Foundation

/// A photo as the detectors read it. `OrganizeListing` builds these from
/// PhotoKit; tests build them directly.
struct PhotoPoint: Sendable, Hashable {
    let id: String
    let date: Date
    let coordinate: PhotoCoordinate?
    let burstId: String?
}

struct PhotoCoordinate: Sendable, Hashable {
    let latitude: Double
    let longitude: Double
    let horizontalAccuracy: Double
}

/// The result of one trip run.
struct TripDetection: Sendable {
    let candidates: [OrganizeCandidate]
    /// Absolute time ranges of the accepted trips. Event detection skips photos inside them.
    let intervals: [DateInterval]
}

enum TripDetector {
    static let awayKm = 50.0
    static let destinationMergeKm = 150.0
    static let jumpKm = 300.0
    static let jumpSeconds: TimeInterval = 36 * 3600
    static let nearestLocatedSeconds: TimeInterval = 12 * 3600
    static let maxSpeedKmh = 1000.0
    static let minimumAwayPhotos = 8
    static let minimumAwayDays = 2

    enum Status: Sendable { case home, away, unknown }

    /// Locations per photo in time order (`sorted` must already be sorted by
    /// date). Invalid coordinates and speed outliers give nil. A speed outlier
    /// is judged against the last kept location, so one bad fix does not drop
    /// the good fixes after it.
    static func locations(in sorted: [PhotoPoint]) -> [PhotoCoordinate?] {
        var kept: [PhotoCoordinate?] = []
        kept.reserveCapacity(sorted.count)
        var last: (coordinate: PhotoCoordinate, date: Date)?
        for photo in sorted {
            guard let c = photo.coordinate, isValid(c) else {
                kept.append(nil)
                continue
            }
            if let previous = last {
                let hours = photo.date.timeIntervalSince(previous.date) / 3600
                let km = Geo.distanceKm(previous.coordinate.latitude, previous.coordinate.longitude, c.latitude, c.longitude)
                let outlier = hours > 0 ? km / hours > maxSpeedKmh : km > 0
                if outlier {
                    kept.append(nil)
                    continue
                }
            }
            kept.append(c)
            last = (c, photo.date)
        }
        return kept
    }

    static func isValid(_ c: PhotoCoordinate) -> Bool {
        c.latitude.isFinite && c.longitude.isFinite && abs(c.latitude) <= 90 && abs(c.longitude) <= 180
            && !(c.latitude == 0 && c.longitude == 0) && c.horizontalAccuracy >= 0
    }

    static func trips(photos: [PhotoPoint], index: PlaceIndex, calendar: Calendar, locale: Locale) -> TripDetection {
        let sorted = photos.sorted { ($0.date, $0.id) < ($1.date, $1.id) }
        let coordinates = locations(in: sorted)
        var cache = PlaceCache(index: index)
        var entries = sorted.indices.map { i -> Entry in Entry(photo: sorted[i], coordinate: coordinates[i]) }
        for i in entries.indices {
            guard let c = entries[i].coordinate else { continue }
            entries[i].place = cache.place(latitude: c.latitude, longitude: c.longitude)
            // No city within 50 km gives no place zone, so the local day uses the device zone (`calendar`).
            let zone = cache.timeZone(for: entries[i].place, fallback: calendar.timeZone)
            (entries[i].day, entries[i].offset) = LocalDay.of(entries[i].photo.date, in: zone)
        }
        let located = entries.indices.filter { entries[$0].coordinate != nil }
        guard !located.isEmpty else { return TripDetection(candidates: [], intervals: []) }

        // Home places per month, from distinct local days (the set per day, not the photo count).
        let homeDays = HomeInference.homeDays(located.map { (day: entries[$0].day, place: entries[$0].place.map(PlaceAnchor.init)) })
        var usualByMonth: [Int: [UsualPlace]] = [:]
        for i in located {
            let key = LocalDay.monthKey(entries[i].day)
            if usualByMonth[key] == nil {
                usualByMonth[key] = HomeInference.usualPlaces(monthStart: LocalDay.firstDay(ofMonthKey: key), days: homeDays)
            }
        }

        for i in located {
            let usual = usualByMonth[LocalDay.monthKey(entries[i].day)] ?? []
            entries[i].status = classify(entries[i], usual: usual)
        }

        // A day is away if any photo is away, home if all are home, otherwise neutral.
        var awayDays = Set<Int>(), notHomeDays = Set<Int>()
        for i in located where entries[i].status != .home {
            notHomeDays.insert(entries[i].day)
            if entries[i].status == .away { awayDays.insert(entries[i].day) }
        }
        func dayClass(_ day: Int) -> DayClass {
            awayDays.contains(day) ? .away : (notHomeDays.contains(day) ? .neutral : .home)
        }

        // Segments split on 2 quiet days, 2 home-only days, or a far jump after a long gap.
        var segment = 0
        var pendingBreak = false
        var homeRun = 0
        var segmentOf: [Int: Int] = [:]
        var previous: Int?
        for i in located {
            if let p = previous {
                let q = entries[p], e = entries[i]
                if e.day != q.day {
                    if e.day - q.day - 1 >= 2 { pendingBreak = true }
                    let consecutiveHome = e.day == q.day + 1 && dayClass(q.day) == .home && dayClass(e.day) == .home
                    homeRun = consecutiveHome ? homeRun + 1 : (dayClass(e.day) == .home ? 1 : 0)
                    if homeRun >= 2 { pendingBreak = true }
                }
                if isFarJump(q, e) { pendingBreak = true }
            } else {
                homeRun = dayClass(entries[i].day) == .home ? 1 : 0
            }
            if entries[i].status == .away && pendingBreak {
                segment += 1
                pendingBreak = false
            }
            segmentOf[i] = segment
            previous = i
        }

        // Location-less photos copy the nearest located photo's status when it is within 12 h. So a
        // location-less photo joins a trip exactly when its nearest located photo is away. Otherwise
        // it stays unknown and does not join.
        let times = located.map { entries[$0].photo.date.timeIntervalSince1970 }
        for i in entries.indices where entries[i].coordinate == nil {
            let t = entries[i].photo.date.timeIntervalSince1970
            var lo = 0, hi = times.count
            while lo < hi {
                let mid = (lo + hi) / 2
                if times[mid] < t { lo = mid + 1 } else { hi = mid }
            }
            // Nearest in time. A tie goes to the earlier photo.
            let k = lo == 0 ? 0 : (lo == times.count ? lo - 1 : (t - times[lo - 1] <= times[lo] - t ? lo - 1 : lo))
            let neighbour = located[k]
            entries[i].neighbour = neighbour
            if abs(times[k] - t) <= nearestLocatedSeconds {
                entries[i].status = entries[neighbour].status
                entries[i].offset = entries[neighbour].offset
                let seconds = Int(t.rounded(.down)) + entries[neighbour].offset
                entries[i].day = Int((Double(seconds) / 86400).rounded(.down))
            }
        }

        // Away photos, grouped by segment. Copied away photos join their neighbour's segment.
        var segmentAway: [Int: [Int]] = [:]
        for i in entries.indices where entries[i].status == .away {
            let seg = entries[i].coordinate != nil ? segmentOf[i] : entries[i].neighbour.flatMap { segmentOf[$0] }
            if let seg { segmentAway[seg, default: []].append(i) }
        }
        var candidates: [OrganizeCandidate] = []
        var intervals: [DateInterval] = []
        var keys = Set<String>()
        for seg in segmentAway.keys.sorted() {
            let away = segmentAway[seg] ?? []
            let days = Set(away.map { entries[$0].day })
            guard away.count >= minimumAwayPhotos, days.count >= minimumAwayDays,
                  let firstAway = away.first, let lastAway = away.last else { continue }

            let members = away

            var counts: [Int: Int] = [:]
            var places: [Int: Place] = [:]
            for j in members where entries[j].status == .away {
                guard let place = entries[j].place else { continue }
                counts[place.row, default: 0] += 1
                places[place.row] = place
            }
            let destinations = mergedDestinations(counts: counts, places: places)
            let firstDay = days.min() ?? 0, lastDay = days.max() ?? 0
            let span = PlaceTitles.span(firstDay, lastDay, locale: locale)
            let top = destinations.prefix(3).map { $0.place.stableId }.sorted()
            let key = uniqueKey("trip." + PlaceTitles.stableHash(LocalDay.iso(firstDay) + "|" + top.joined(separator: ";")), &keys)

            let ordered = members.sorted { entries[$0].photo.date > entries[$1].photo.date }
            candidates.append(OrganizeCandidate(
                kind: .trip,
                key: key,
                title: title(for: destinations, span: span, locale: locale),
                assetIds: ordered.map { entries[$0].photo.id },
                facts: OrganizeFacts(
                    placeName: destinations.first?.place.name,
                    firstDate: LocalDay.noon(firstDay),
                    lastDate: LocalDay.noon(lastDay))))
            // Trip days run from local midnight of the first day to local midnight after the last, in each zone.
            intervals.append(DateInterval(
                start: Date(timeIntervalSince1970: Double(firstDay * 86400 - entries[firstAway].offset)),
                end: Date(timeIntervalSince1970: Double((lastDay + 1) * 86400 - entries[lastAway].offset))))
        }
        return TripDetection(candidates: candidates, intervals: intervals)
    }

    // MARK: - Helpers

    private struct Entry {
        let photo: PhotoPoint
        let coordinate: PhotoCoordinate?
        var place: Place?
        var day = 0
        var offset = 0
        var status = Status.unknown
        var neighbour: Int?
    }

    private enum DayClass { case home, away, neutral }

    private static func classify(_ entry: Entry, usual: [UsualPlace]) -> Status {
        guard let c = entry.coordinate, !usual.isEmpty else { return .unknown }
        let near = usual.contains { place in
            place.members.contains { Geo.distanceKm(c.latitude, c.longitude, $0.latitude, $0.longitude) <= awayKm }
        }
        return near ? .home : .away
    }

    private static func isFarJump(_ a: Entry, _ b: Entry) -> Bool {
        guard let ca = a.coordinate, let cb = b.coordinate else { return false }
        return b.photo.date.timeIntervalSince(a.photo.date) >= jumpSeconds
            && Geo.distanceKm(ca.latitude, ca.longitude, cb.latitude, cb.longitude) >= jumpKm
    }

    /// Destinations within 150 km of each other merge. The one with the most
    /// photos names the group. Result: by photo count, then row.
    private static func mergedDestinations(counts: [Int: Int], places: [Int: Place]) -> [(place: Place, count: Int)] {
        let items: [(place: Place, count: Int)] = counts.keys.sorted().compactMap { row in
            places[row].map { (place: $0, count: counts[row] ?? 0) }
        }
        var parent = Array(items.indices)
        func root(_ i: Int) -> Int {
            var i = i
            while parent[i] != i { i = parent[i] }
            return i
        }
        for i in items.indices {
            for j in items.indices where j > i {
                let a = items[i].place, b = items[j].place
                if Geo.distanceKm(a.latitude, a.longitude, b.latitude, b.longitude) <= destinationMergeKm {
                    parent[root(j)] = root(i)
                }
            }
        }
        var groups: [Int: [Int]] = [:]
        for i in items.indices { groups[root(i), default: []].append(i) }
        let merged: [(place: Place, count: Int)] = groups.values.map { group in
            let representative = group.max { items[$0].count != items[$1].count ? items[$0].count < items[$1].count : items[$0].place.row > items[$1].place.row } ?? group[0]
            return (place: items[representative].place, count: group.reduce(0) { $0 + items[$1].count })
        }
        return merged.sorted { $0.count != $1.count ? $0.count > $1.count : $0.place.row < $1.place.row }
    }

    /// The title rules, in order: one city; two cities in one country; one
    /// country; two countries; three or more countries in one continent; else "Trip".
    private static func title(for destinations: [(place: Place, count: Int)], span: String, locale: Locale) -> String {
        guard let first = destinations.first else { return PlaceTitles.untitledTrip(span: span) }
        let names = destinations.map { $0.place.name }
        let repeated = Set(names.filter { name in names.filter { $0 == name }.count > 1 })
        func cityName(_ place: Place) -> String {
            if repeated.contains(place.name), let region = place.admin1Name { return PlaceTitles.qualified(place.name, region: region) }
            return place.name
        }
        var countries: [String] = []
        var continentByCountry: [String: String?] = [:]
        for d in destinations {
            let code = d.place.countryCode
            if continentByCountry[code] == nil {
                countries.append(code)
                continentByCountry[code] = .some(d.place.continentCode)
            }
        }

        if destinations.count == 1 { return PlaceTitles.titled(cityName(first.place), span: span) }
        if countries.count == 1 {
            if destinations.count == 2 {
                return PlaceTitles.titled(cityName(destinations[0].place), cityName(destinations[1].place), span: span)
            }
            return PlaceTitles.titled(PlaceTitles.countryName(countries[0], locale: locale), span: span)
        }
        if countries.count == 2 {
            return PlaceTitles.titled(PlaceTitles.countryName(countries[0], locale: locale),
                                      PlaceTitles.countryName(countries[1], locale: locale), span: span)
        }
        let continents = countries.compactMap { continentByCountry[$0] ?? nil }
        if continents.count == countries.count, Set(continents).count == 1,
           let name = PlaceTitles.continentName(continents[0], locale: locale) {
            return PlaceTitles.titled(name, span: span)
        }
        return PlaceTitles.untitledTrip(span: span)
    }

    /// Adds the "-2", "-3" suffix when two candidates would share a key.
    static func uniqueKey(_ key: String, _ used: inout Set<String>) -> String {
        var candidate = key, n = 2
        while used.contains(candidate) {
            candidate = "\(key)-\(n)"
            n += 1
        }
        used.insert(candidate)
        return candidate
    }
}
