import Foundation

/// Local calendar days as integers: days since 1970-01-01 in the zone that
/// applies to the photo. Integers keep the detectors fast and make every
/// day comparison exact.
enum LocalDay {
    /// The local day of `date` in `zone`, and the zone's offset at that instant.
    static func of(_ date: Date, in zone: TimeZone) -> (day: Int, offset: Int) {
        let offset = zone.secondsFromGMT(for: date)
        let seconds = Int(date.timeIntervalSince1970.rounded(.down)) + offset
        return (Int((Double(seconds) / 86400).rounded(.down)), offset)
    }

    /// Day number of a proleptic Gregorian date (Howard Hinnant's days_from_civil).
    static func number(year: Int, month: Int, day: Int) -> Int {
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yearOfEra = y - era * 400
        let dayOfYear = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
        let dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era * 146_097 + dayOfEra - 719_468
    }

    /// The Gregorian date of a day number (Hinnant's civil_from_days).
    static func civil(_ day: Int) -> (year: Int, month: Int, day: Int) {
        let z = day + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let dayOfEra = z - era * 146_097
        let yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        let mp = (5 * dayOfYear + 2) / 153
        let d = dayOfYear - (153 * mp + 2) / 5 + 1
        let m = mp < 10 ? mp + 3 : mp - 9
        let y = yearOfEra + era * 400
        return (m <= 2 ? y + 1 : y, m, d)
    }

    /// Year and month packed as `year * 12 + month - 1`, for month caches.
    static func monthKey(_ day: Int) -> Int {
        let date = civil(day)
        return date.year * 12 + date.month - 1
    }

    /// The first day of the month that `monthKey` names.
    static func firstDay(ofMonthKey key: Int) -> Int {
        let year = Int((Double(key) / 12).rounded(.down))
        return number(year: year, month: key - year * 12 + 1, day: 1)
    }

    /// `yyyy-MM-dd`, independent of the user's locale and calendar.
    static func iso(_ day: Int) -> String {
        let date = civil(day)
        return String(format: "%04ld-%02ld-%02ld", date.year, date.month, date.day)
    }

    /// Midnight UTC of the day. Format with a UTC time zone so the output
    /// shows the same date everywhere.
    static func utcMidnight(_ day: Int) -> Date {
        Date(timeIntervalSince1970: Double(day) * 86400)
    }

    /// Noon UTC of the day. Stored in `OrganizeFacts`, so a UI in any zone
    /// from UTC-11 to UTC+11 still shows the same calendar date.
    static func noon(_ day: Int) -> Date {
        Date(timeIntervalSince1970: Double(day) * 86400 + 43200)
    }
}

/// Names, spans and title templates for trips and events.
enum PlaceTitles {
    /// Country name in `locale`, or the code when the locale has none.
    static func countryName(_ code: String, locale: Locale) -> String {
        locale.localizedString(forRegionCode: code) ?? code
    }

    /// Continent name for a GeoNames continent code, via the UN M49 region
    /// that matches it. GeoNames NA covers North and Central America and the
    /// Caribbean, so it maps to 019 (Americas).
    static func continentName(_ geonamesCode: String, locale: Locale) -> String? {
        let un: [String: String] = ["EU": "150", "AS": "142", "AF": "002", "NA": "019", "SA": "005", "OC": "009", "AN": "010"]
        return un[geonamesCode].flatMap { locale.localizedString(forRegionCode: $0) }
    }

    /// The date span of local days `first...last`, in the locale's words.
    ///
    /// - one day: "May 15, 2024"
    /// - one whole month: "May 2024"
    /// - a range: "May 10–15, 2024", "May 28 – Jun 3, 2024", "Dec 28, 2024 – Jan 3, 2025"
    static func span(_ first: Int, _ last: Int, locale: Locale) -> String {
        let start = LocalDay.utcMidnight(first), end = LocalDay.utcMidnight(last)
        if first == last {
            let formatter = DateFormatter()
            formatter.locale = locale
            formatter.timeZone = .gmt
            formatter.setLocalizedDateFormatFromTemplate("MMMd y")
            return formatter.string(from: start)
        }
        let a = LocalDay.civil(first), b = LocalDay.civil(last)
        let nextMonthStart = LocalDay.firstDay(ofMonthKey: LocalDay.monthKey(last) + 1)
        if a.year == b.year, a.month == b.month, a.day == 1, last == nextMonthStart - 1 {
            let formatter = DateFormatter()
            formatter.locale = locale
            formatter.timeZone = .gmt
            formatter.setLocalizedDateFormatFromTemplate("MMMMyyyy")
            return formatter.string(from: start)
        }
        let formatter = DateIntervalFormatter()
        formatter.locale = locale
        formatter.timeZone = .gmt
        formatter.dateTemplate = "MMMd y"   // numeric month in some locales if dateStyle is used
        return formatter.string(from: start, to: end)
    }

    /// "{name}, {span}"
    static func titled(_ name: String, span: String) -> String {
        L10n.format("%@, %@", name, span)
    }

    /// "{first} & {second}, {span}"
    static func titled(_ first: String, _ second: String, span: String) -> String {
        L10n.format("%@ & %@, %@", first, second, span)
    }

    /// "Trip, {span}", for trips with no name to show.
    static func untitledTrip(span: String) -> String {
        L10n.format("Trip, %@", span)
    }

    /// A city name with its region, to tell two same-named cities apart: "Springfield (Illinois)".
    static func qualified(_ name: String, region: String) -> String {
        L10n.format("%@ (%@)", name, region)
    }

    /// FNV-1a, 64 bit, as 16 hex digits. Unlike `Hasher`, the value is the same in every process.
    static func stableHash(_ text: String) -> String {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in text.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x0000_0100_0000_01b3
        }
        return String(format: "%016llx", hash)
    }
}
