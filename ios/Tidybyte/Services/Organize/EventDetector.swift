import Foundation

/// The event types the detector can name. Each type has the Vision labels
/// that vote for it.
enum EventType: String, CaseIterable, Sendable {
    case birthday, wedding, concert, fireworks, christmas, graduation, parade

    var labels: Set<String> {
        switch self {
        case .birthday: return ["birthday_cake"]
        case .wedding: return ["wedding", "wedding_cake", "wedding_dress", "bride", "bridesmaid", "ceremony"]
        case .concert: return ["concert"]
        case .fireworks: return ["fireworks", "firecracker", "sparkler"]
        case .christmas: return ["christmas_tree", "christmas_decoration", "santa_claus"]
        case .graduation: return ["graduation"]
        case .parade: return ["parade", "dragon_parade", "carnival"]
        }
    }

    /// Localized name, used in titles.
    var name: String {
        switch self {
        case .birthday: return L10n.string("Birthday")
        case .wedding: return L10n.string("Wedding")
        case .concert: return L10n.string("Concert")
        case .fireworks: return L10n.string("Fireworks")
        case .christmas: return L10n.string("Christmas")
        case .graduation: return L10n.string("Graduation")
        case .parade: return L10n.string("Parade")
        }
    }
}

/// Finds one-off events (a party, a parade) from busy sessions of photos
/// outside trips. Bursts count once. A session must be busy for its day, and
/// a type must win a vote on the stored labels.
enum EventDetector {
    static let minimumMoments = 20
    static let minimumDuration: TimeInterval = 30 * 60
    static let sessionGap: TimeInterval = 3 * 3600
    static let sessionKm = 1.0
    static let mergeKm = 1.0
    static let maxEventDays = 3
    static let busyFactor = 3.0
    static let medianDays = 90
    static let minimumConfidence: Float = 0.20
    static let minimumShare = 0.25

    /// Event candidates. `labels` maps each analyzed photo id to its Vision
    /// labels and confidences. `intervals` are accepted trips, which are skipped.
    static func events(photos: [PhotoPoint], excluding intervals: [DateInterval],
                       labels: [String: [String: Float]], index: PlaceIndex,
                       calendar: Calendar, locale: Locale) -> [OrganizeCandidate] {
        let sorted = photos.sorted { ($0.date, $0.id) < ($1.date, $1.id) }
        let coordinates = TripDetector.locations(in: sorted)
        var cache = PlaceCache(index: index)

        // Located photos outside trips, in time order.
        var items: [Item] = []
        for i in sorted.indices {
            guard let c = coordinates[i], !intervals.contains(where: { $0.contains(sorted[i].date) }) else { continue }
            let zone = cache.timeZone(for: cache.place(latitude: c.latitude, longitude: c.longitude), fallback: calendar.timeZone)
            let (day, _) = LocalDay.of(sorted[i].date, in: zone)
            items.append(Item(photo: sorted[i], coordinate: c, day: day))
        }

        var momentsByDay: [Int: Set<String>] = [:]
        for item in items { momentsByDay[item.day, default: []].insert(momentKey(item.photo)) }

        // Sessions: a gap over 3 h, or a spot over 1 km from the session's first photo, starts a new one.
        var sessions: [[Int]] = []
        for k in items.indices {
            if let current = sessions.last, let previous = current.last {
                let first = items[current[0]], item = items[k]
                let gap = item.photo.date.timeIntervalSince(items[previous].photo.date)
                let distance = Geo.distanceKm(first.coordinate.latitude, first.coordinate.longitude,
                                              item.coordinate.latitude, item.coordinate.longitude)
                if gap <= sessionGap, distance <= sessionKm {
                    sessions[sessions.count - 1].append(k)
                    continue
                }
            }
            sessions.append([k])
        }

        // A busy session: enough moments, long enough, and its busiest day at least 3x the local median.
        var eligible: [Session] = []
        for members in sessions {
            let moments = Set(members.map { momentKey(items[$0].photo) })
            guard moments.count >= minimumMoments,
                  let firstIndex = members.first, let lastIndex = members.last,
                  items[lastIndex].photo.date.timeIntervalSince(items[firstIndex].photo.date) >= minimumDuration
            else { continue }

            var perDay: [Int: Set<String>] = [:]
            for k in members { perDay[items[k].day, default: []].insert(momentKey(items[k].photo)) }
            let peak = perDay.max { a, b in a.value.count != b.value.count ? a.value.count < b.value.count : a.key > b.key }?.key ?? items[firstIndex].day
            let busy = Double(momentsByDay[peak]?.count ?? 0)
            guard busy >= busyFactor * median(around: peak, momentsByDay) else { continue }
            eligible.append(Session(members: members, firstDay: items[firstIndex].day, lastDay: items[lastIndex].day,
                                    anchor: items[firstIndex].coordinate))
        }

        // Consecutive busy sessions at the same spot merge, up to 3 days.
        var groups: [Session] = []
        for session in eligible {
            if var group = groups.last,
               session.firstDay - group.lastDay == 1,
               Geo.distanceKm(group.anchor.latitude, group.anchor.longitude, session.anchor.latitude, session.anchor.longitude) <= mergeKm,
               session.lastDay - group.firstDay + 1 <= maxEventDays {
                group.members += session.members
                group.lastDay = session.lastDay
                groups[groups.count - 1] = group
            } else {
                groups.append(session)
            }
        }

        var candidates: [OrganizeCandidate] = []
        var keys = Set<String>()
        for group in groups {
            guard let event = vote(group.members, items: items, labels: labels) else { continue }
            let span = PlaceTitles.span(group.firstDay, group.lastDay, locale: locale)
            let ordered = group.members.sorted { items[$0].photo.date > items[$1].photo.date }
            candidates.append(OrganizeCandidate(
                kind: .event,
                key: TripDetector.uniqueKey("event.\(event.type.rawValue).\(LocalDay.iso(group.firstDay))", &keys),
                title: PlaceTitles.titled(event.type.name, span: span),
                assetIds: ordered.map { items[$0].photo.id },
                facts: OrganizeFacts(
                    placeName: nil,
                    firstDate: LocalDay.noon(group.firstDay),
                    lastDate: LocalDay.noon(group.lastDay),
                    topLabels: event.topLabels)))
        }
        return candidates
    }

    // MARK: - Helpers

    private struct Item {
        let photo: PhotoPoint
        let coordinate: PhotoCoordinate
        let day: Int
    }

    private struct Session {
        var members: [Int]
        var firstDay: Int
        var lastDay: Int
        let anchor: PhotoCoordinate
    }

    private static func momentKey(_ photo: PhotoPoint) -> String {
        photo.burstId.map { "b:" + $0 } ?? "p:" + photo.id
    }

    /// The median of the busy days (days with at least one moment) in the 90 days around `day`.
    /// Zero days are left out, or a sparse library would make the median 0.
    private static func median(around day: Int, _ momentsByDay: [Int: Set<String>]) -> Double {
        let values = ((day - medianDays / 2)..<(day + medianDays / 2)).compactMap { momentsByDay[$0]?.count }.sorted()
        guard !values.isEmpty else { return 0 }
        let mid = values.count / 2
        return values.count % 2 == 1 ? Double(values[mid]) : Double(values[mid - 1] + values[mid]) / 2
    }

    /// The type that wins the vote, with its matched labels. A type wins with
    /// at least 25% of the analyzed photos carrying one of its labels at 0.20 or more.
    /// Two winners go to the higher confidence sum.
    private static func vote(_ members: [Int], items: [Item], labels: [String: [String: Float]])
        -> (type: EventType, topLabels: [String])? {
        let analyzed = members.compactMap { k -> [String: Float]? in labels[items[k].photo.id] }
        guard !analyzed.isEmpty else { return nil }

        var best: (type: EventType, sum: Double, topLabels: [String])?
        for type in EventType.allCases {
            var hits = 0
            var sum = 0.0
            var matched: [String: Int] = [:]
            for photoLabels in analyzed {
                let winning = type.labels.filter { (photoLabels[$0] ?? 0) >= minimumConfidence }
                guard !winning.isEmpty else { continue }
                hits += 1
                sum += Double(winning.compactMap { photoLabels[$0] }.max() ?? 0)
                for label in winning { matched[label, default: 0] += 1 }
            }
            guard hits > 0, Double(hits) >= minimumShare * Double(analyzed.count) else { continue }
            if let current = best, sum <= current.sum { continue }
            let top = matched.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(3).map(\.key)
            best = (type, sum, top)
        }
        return best.map { (type: $0.type, topLabels: $0.topLabels) }
    }
}
