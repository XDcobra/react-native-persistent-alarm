import Foundation

/// One planned date and time of a schedule.
struct Occurrence: Equatable {
  let key: String
  let local: LocalDateTime
  let at: Instant
}

/// Turns schedules into occurrences.
enum OccurrenceCalculator {
  /// Later years do not fit the four digit form of a key.
  private static let lastDate = LocalDate(year: 9999, month: 12, day: 31)!

  /// The instant of a local time.
  ///
  /// A local time that is skipped by a daylight saving change moves to the first valid instant
  /// after the gap. A local time that happens twice means the first of the two.
  static func resolve(_ local: LocalDateTime, _ zone: TimeZone) -> Instant {
    // No offset is larger than 14 hours, so these two lie safely before and after the local time.
    let before = offset(local.clockSeconds - 86_400, zone)
    let after = offset(local.clockSeconds + 86_400, zone)
    let candidates = [local.clockSeconds - before, local.clockSeconds - after]
    if let first = candidates.filter({ $0 + offset($0, zone) == local.clockSeconds }).min() {
      return Instant(seconds: first)
    }
    return Instant(seconds: change(between: candidates.min()!, and: candidates.max()!, zone))
  }

  /// The local time that a clock shows at `instant`.
  static func local(_ instant: Instant, _ zone: TimeZone) -> LocalDateTime {
    LocalDateTime(clockSeconds: instant.seconds + offset(instant.seconds, zone))
  }

  /// The latest local time that is not in the future at `now`, in the sense of `resolve`.
  ///
  /// This is the local clock time, except in the second pass of an hour that happens twice: every
  /// local time in that hour already took place in the first pass.
  static func localUntil(_ now: Instant, _ zone: TimeZone) -> LocalDateTime {
    let clock = local(now, zone)
    let first = resolve(clock, zone).seconds
    guard first < now.seconds else { return clock }
    let end = change(between: first, and: now.seconds, zone)
    return LocalDateTime(clockSeconds: end + offset(first, zone) - 1)
  }

  /// All occurrences with a local time after `after`, in order. Computed one by one on demand.
  static func after(
    _ schedule: Schedule,
    _ after: LocalDateTime,
    _ zone: TimeZone
  ) -> AnySequence<Occurrence> {
    AnySequence(localTimes(schedule, after).lazy.map { occurrence($0, zone) })
  }

  /// The first occurrence whose instant is after `now`.
  static func next(_ schedule: Schedule, _ now: Instant, _ zone: TimeZone) -> Occurrence? {
    after(schedule, localUntil(now, zone), zone).first { _ in true }
  }

  /// The occurrence for a key, or nil when the schedule does not contain it.
  static func find(_ schedule: Schedule, _ key: String, _ zone: TimeZone) -> Occurrence? {
    guard let local = LocalTimes.parseKey(key) else { return nil }
    let contained: Bool
    switch schedule {
    case .once(let at):
      contained = at == local
    case .weekly(let time, let days):
      contained = time == local.time && days.contains(local.date.weekday)
    case .dates(let time, let dates):
      contained = time == local.time && dates.contains(local.date)
    }
    return contained ? occurrence(local, zone) : nil
  }

  /// The local time of the last occurrence, or nil when the schedule never ends.
  static func last(_ schedule: Schedule) -> LocalDateTime? {
    switch schedule {
    case .once(let at): return at
    case .weekly: return nil
    case .dates(let time, let dates): return dates.last.map { LocalDateTime($0, time) }
    }
  }

  private static func occurrence(_ local: LocalDateTime, _ zone: TimeZone) -> Occurrence {
    Occurrence(key: LocalTimes.formatKey(local), local: local, at: resolve(local, zone))
  }

  private static func localTimes(
    _ schedule: Schedule,
    _ after: LocalDateTime
  ) -> AnySequence<LocalDateTime> {
    switch schedule {
    case .once(let at):
      return AnySequence([at].filter { $0 > after })
    case .dates(let time, let dates):
      return AnySequence(dates.lazy.map { LocalDateTime($0, time) }.filter { $0 > after })
    case .weekly(let time, let days):
      if days.isEmpty { return AnySequence([]) }
      let allDays = sequence(first: after.date) { $0 < lastDate ? $0.adding(days: 1) : nil }
      return AnySequence(
        allDays.lazy
          .filter { days.contains($0.weekday) }
          .map { LocalDateTime($0, time) }
          .filter { $0 > after }
      )
    }
  }

  private static func offset(_ seconds: Int64, _ zone: TimeZone) -> Int64 {
    Int64(zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(seconds))))
  }

  /// The first second with the new offset, when the offset changes once in this period.
  private static func change(between start: Int64, and end: Int64, _ zone: TimeZone) -> Int64 {
    let old = offset(start, zone)
    var (before, after) = (start, end)
    while after - before > 1 {
      let middle = before + (after - before) / 2
      if offset(middle, zone) == old { before = middle } else { after = middle }
    }
    return after
  }
}
