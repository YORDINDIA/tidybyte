import Foundation

/// A place a photo resolved to. Identified by row, with its coordinates for distance checks.
struct PlaceAnchor: Sendable, Hashable {
    let row: Int
    let latitude: Double
    let longitude: Double
}

extension PlaceAnchor {
    init(_ place: Place) {
        row = place.row
        latitude = place.latitude
        longitude = place.longitude
    }
}

/// One local day with located photos, and the places those photos resolved to.
/// `places` is empty when the day has located photos but none resolved.
struct HomeDay: Sendable, Hashable {
    let day: Int
    let places: Set<PlaceAnchor>
}

/// A place the user returns to. Places within 50 km of each other form one.
struct UsualPlace: Sendable, Hashable {
    /// The member with the most days. Named in titles and facts.
    let anchor: PlaceAnchor
    let members: [PlaceAnchor]
    let dayCount: Int
    let stretchCount: Int
}

enum HomeInference {
    static let windowDays = 180
    static let stretchDays = 30
    static let minimumDays = 10
    static let minimumStretches = 3
    static let mergeKm = 50.0

    /// One `HomeDay` per local day with a located photo. Photos on one day count once.
    static func homeDays(_ observations: [(day: Int, place: PlaceAnchor?)]) -> [HomeDay] {
        var placesByDay: [Int: Set<PlaceAnchor>] = [:]
        for observation in observations {
            var places = placesByDay[observation.day] ?? []
            if let place = observation.place { places.insert(place) }
            placesByDay[observation.day] = places
        }
        return placesByDay.map { HomeDay(day: $0.key, places: $0.value) }
    }

    /// Usual places in the window of 180 days either side of `monthStart`, a
    /// day number. A place qualifies with at least 10 distinct days, at least
    /// 25% of the located days in the window, and days in 3 distinct 30-day
    /// stretches. Callers cache this per month.
    static func usualPlaces(monthStart anchor: Int, days: [HomeDay]) -> [UsualPlace] {
        let start = anchor - windowDays, end = anchor + windowDays
        let window = days.filter { $0.day >= start && $0.day <= end }
        let locatedDays = Set(window.map(\.day)).count

        var daysByPlace: [PlaceAnchor: Set<Int>] = [:]
        for entry in window {
            for place in entry.places { daysByPlace[place, default: []].insert(entry.day) }
        }
        let places = daysByPlace.keys.sorted { $0.row < $1.row }

        // Merge places within 50 km (union-find). Rows are sorted, so the result is deterministic.
        var parent = Array(places.indices)
        func root(_ i: Int) -> Int {
            var i = i
            while parent[i] != i {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        for i in places.indices {
            for j in places.indices where j > i {
                let a = places[i], b = places[j]
                if Geo.distanceKm(a.latitude, a.longitude, b.latitude, b.longitude) <= mergeKm {
                    parent[root(j)] = root(i)
                }
            }
        }

        var members: [Int: [Int]] = [:]
        for i in places.indices { members[root(i), default: []].append(i) }

        var result: [UsualPlace] = []
        for group in members.values {
            var groupDays = Set<Int>()
            for i in group { groupDays.formUnion(daysByPlace[places[i]] ?? []) }
            guard groupDays.count >= minimumDays, groupDays.count * 4 >= locatedDays else { continue }
            let stretches = Set(groupDays.map { ($0 - start) / stretchDays }).count
            guard stretches >= minimumStretches else { continue }
            // The most-visited member names the group. Among equal counts, the lower row wins.
            let anchorIndex = group.max { a, b in
                let da = daysByPlace[places[a]]?.count ?? 0, db = daysByPlace[places[b]]?.count ?? 0
                return da != db ? da < db : places[a].row > places[b].row
            } ?? group[0]
            result.append(UsualPlace(
                anchor: places[anchorIndex],
                members: group.map { places[$0] },
                dayCount: groupDays.count,
                stretchCount: stretches))
        }
        return result.sorted { $0.dayCount != $1.dayCount ? $0.dayCount > $1.dayCount : $0.anchor.row < $1.anchor.row }
    }
}
