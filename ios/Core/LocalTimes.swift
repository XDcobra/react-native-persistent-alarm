import Foundation

enum Weekday: Int, CaseIterable, Comparable {
  case monday = 1
  case tuesday, wednesday, thursday, friday, saturday, sunday

  static func < (left: Weekday, right: Weekday) -> Bool {
    left.rawValue < right.rawValue
  }
}

/// A date of the Gregorian calendar without a time zone.
struct LocalDate: Hashable, Comparable {
  /// Days since 1970-01-01.
  let epochDay: Int

  init(epochDay: Int) {
    self.epochDay = epochDay
  }

  /// Nil when the date does not exist.
  init?(year: Int, month: Int, day: Int) {
    // Counts from March, so the leap day is the last day of a year.
    let shifted = month > 2 ? year : year - 1
    let era = floorDivide(shifted, 400)
    let yearOfEra = shifted - era * 400
    let dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
    let dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    epochDay = era * 146_097 + dayOfEra - 719_468
    let (actualYear, actualMonth, actualDay) = components
    guard (actualYear, actualMonth, actualDay) == (year, month, day) else { return nil }
  }

  var components: (year: Int, month: Int, day: Int) {
    let shifted = epochDay + 719_468
    let era = floorDivide(shifted, 146_097)
    let dayOfEra = shifted - era * 146_097
    let yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    let shiftedMonth = (5 * dayOfYear + 2) / 153
    let day = dayOfYear - (153 * shiftedMonth + 2) / 5 + 1
    let month = shiftedMonth < 10 ? shiftedMonth + 3 : shiftedMonth - 9
    return (yearOfEra + era * 400 + (month <= 2 ? 1 : 0), month, day)
  }

  var weekday: Weekday {
    // 1970-01-01 was a Thursday.
    Weekday(rawValue: floorModulo(epochDay + 3, 7) + 1)!
  }

  func adding(days: Int) -> LocalDate {
    LocalDate(epochDay: epochDay + days)
  }

  static func < (left: LocalDate, right: LocalDate) -> Bool {
    left.epochDay < right.epochDay
  }
}

struct LocalTime: Hashable, Comparable {
  let secondOfDay: Int

  init(secondOfDay: Int) {
    self.secondOfDay = secondOfDay
  }

  /// Nil when the time does not exist.
  init?(hour: Int, minute: Int, second: Int = 0) {
    guard 0..<24 ~= hour, 0..<60 ~= minute, 0..<60 ~= second else { return nil }
    secondOfDay = hour * 3600 + minute * 60 + second
  }

  var hour: Int { secondOfDay / 3600 }
  var minute: Int { secondOfDay / 60 % 60 }
  var second: Int { secondOfDay % 60 }

  static func < (left: LocalTime, right: LocalTime) -> Bool {
    left.secondOfDay < right.secondOfDay
  }
}

/// A date and time as a clock on the wall shows it, without a time zone.
struct LocalDateTime: Hashable, Comparable {
  /// Seconds since 1970-01-01T00:00 on the same clock.
  let clockSeconds: Int64

  init(clockSeconds: Int64) {
    self.clockSeconds = clockSeconds
  }

  init(_ date: LocalDate, _ time: LocalTime) {
    clockSeconds = Int64(date.epochDay) * 86_400 + Int64(time.secondOfDay)
  }

  var date: LocalDate {
    LocalDate(epochDay: floorDivide(Int(clockSeconds), 86_400))
  }

  var time: LocalTime {
    LocalTime(secondOfDay: floorModulo(Int(clockSeconds), 86_400))
  }

  func adding(seconds: Int64) -> LocalDateTime {
    LocalDateTime(clockSeconds: clockSeconds + seconds)
  }

  static func < (left: LocalDateTime, right: LocalDateTime) -> Bool {
    left.clockSeconds < right.clockSeconds
  }
}

/// Text form of local dates and times.
///
/// The key of an occurrence is its planned LOCAL date and time, for example `2026-12-22T08:00`.
/// Seconds only appear when they are not zero. Keys sort chronologically as plain text.
enum LocalTimes {
  static func format(_ date: LocalDate) -> String {
    let (year, month, day) = date.components
    return "\(pad(year, 4))-\(pad(month, 2))-\(pad(day, 2))"
  }

  static func format(_ time: LocalTime) -> String {
    let base = "\(pad(time.hour, 2)):\(pad(time.minute, 2))"
    return time.second == 0 ? base : "\(base):\(pad(time.second, 2))"
  }

  static func formatKey(_ local: LocalDateTime) -> String {
    "\(format(local.date))T\(format(local.time))"
  }

  static func parseDate(_ text: String) -> LocalDate? {
    guard let parts = numbers(text, separator: "-", lengths: [4, 2, 2]) else { return nil }
    return LocalDate(year: parts[0], month: parts[1], day: parts[2])
  }

  static func parseTime(_ text: String) -> LocalTime? {
    guard
      let parts = numbers(text, separator: ":", lengths: [2, 2])
        ?? numbers(text, separator: ":", lengths: [2, 2, 2])
    else { return nil }
    return LocalTime(hour: parts[0], minute: parts[1], second: parts.count > 2 ? parts[2] : 0)
  }

  static func parseKey(_ text: String) -> LocalDateTime? {
    guard
      let separator = text.firstIndex(of: "T"),
      let date = parseDate(String(text[..<separator])),
      let time = parseTime(String(text[text.index(after: separator)...]))
    else { return nil }
    return LocalDateTime(date, time)
  }

  private static func numbers(_ text: String, separator: Character, lengths: [Int]) -> [Int]? {
    let parts = text.split(separator: separator, omittingEmptySubsequences: false)
    guard parts.map(\.utf8.count) == lengths else { return nil }
    let values = parts.compactMap { part in
      part.utf8.allSatisfy { 48...57 ~= $0 } ? Int(part) : nil
    }
    return values.count == lengths.count ? values : nil
  }

  private static func pad(_ value: Int, _ length: Int) -> String {
    let digits = String(value)
    return String(repeating: "0", count: max(0, length - digits.count)) + digits
  }
}

private func floorDivide(_ value: Int, _ divisor: Int) -> Int {
  (value - floorModulo(value, divisor)) / divisor
}

private func floorModulo(_ value: Int, _ divisor: Int) -> Int {
  let rest = value % divisor
  return rest < 0 ? rest + divisor : rest
}
