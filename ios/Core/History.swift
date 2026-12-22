import Foundation

/// A trigger that iOS has fired while no code of the app was running.
struct ShownTrigger: Equatable {
  let occurrence: String
  /// The time for which it was planned. iOS is on time, so this is also when it fired.
  let at: Instant
  let zone: TimeZone
  let system: TriggerSystem
}

/// Finds out what iOS has shown since the last look.
///
/// A trigger that was registered, whose time has passed and that is no longer pending was shown.
/// When notifications are not allowed nothing was, no matter what is gone.
struct History {
  let store: AlarmStore
  let notifications: NotificationSystem
  let alarms: AlarmSystem
  let now: Instant
  let zone: TimeZone

  /// The shown triggers of each item in order of time. `seen` was certainly shown.
  func shown(seen: SeenTrigger?) throws -> [String: [ShownTrigger]] {
    let entries = try store.transaction { try $0.registrations() }.filter { $0.nudge == 0 }
    var result = try shownNotifications(entries.filter { $0.system == .notification })
    for (id, shown) in try shownAlarms(entries.filter { $0.system == .alarm }) {
      result[id, default: []] += shown
    }
    if let seen, seen.at <= now {
      let isKnown = result[seen.id]?.contains { $0.occurrence == seen.occurrence && $0.at == seen.at }
      if isKnown != true {
        let entry = entries.first { $0.id == seen.id && $0.occurrence == seen.occurrence }
        result[seen.id, default: []].append(
          ShownTrigger(
            occurrence: seen.occurrence,
            at: seen.at,
            zone: entry.flatMap { TimeZone(identifier: $0.zone) } ?? zone,
            system: seen.system
          )
        )
      }
    }
    return result.mapValues { $0.sorted { $0.at < $1.at } }
  }

  private func shownNotifications(_ entries: [Registration]) throws -> [String: [ShownTrigger]] {
    let candidates = entries.map { ($0, moments(of: $0)) }.filter { !$0.1.isEmpty }
    if try candidates.isEmpty || !notifications.isAllowed() { return [:] }
    let pending = try notifications.pending().own
    let visible = Dictionary(
      try notifications.shown().map { ($0.identifier, $0.shownAt) }, uniquingKeysWith: max
    )
    var result: [String: [ShownTrigger]] = [:]
    for (entry, moments) in candidates {
      guard let occurrence = entry.occurrence,
        let moment = choose(moments, shownAt: visible[entry.identifier])
      else { continue }
      // iOS may need a moment to show what has just become due.
      let isBeingShown = moment.at > now.adding(seconds: -Registrar.graceSeconds)
      if pending[entry.identifier] != nil && !isBeingShown { continue }
      result[entry.id, default: []].append(
        ShownTrigger(
          occurrence: occurrence, at: moment.at, zone: moment.zone, system: .notification
        )
      )
    }
    return result
  }

  private struct Moment {
    let at: Instant
    let zone: TimeZone
    /// Belongs to the time zone in which the phone is now, not to the one before.
    let isAfterMove: Bool
  }

  /// When the trigger was due. After a journey a local time can mean two moments.
  private func moments(of entry: Registration) -> [Moment] {
    let before = Moment(
      at: entry.at, zone: TimeZone(identifier: entry.zone) ?? zone, isAfterMove: false
    )
    var moments = [before]
    if let local = entry.local, entry.zone != zone.identifier {
      let at = OccurrenceCalculator.resolve(local, zone)
      moments.append(Moment(at: at, zone: zone, isAfterMove: true))
    }
    return moments.filter { $0.at <= now }
  }

  private func choose(_ moments: [Moment], shownAt: Instant?) -> Moment? {
    if let shownAt {
      return moments.min { abs($0.at.millis - shownAt.millis) < abs($1.at.millis - shownAt.millis) }
    }
    // Flying east can jump over a planned time. iOS then drops the notification, so without a sign
    // of it on the screen it counts as not shown.
    return moments.first { !$0.isAfterMove }
  }

  private func shownAlarms(_ entries: [Registration]) throws -> [String: [ShownTrigger]] {
    let due = entries.filter { $0.at <= now }
    if due.isEmpty || alarms.access() != .allowed { return [:] }
    let present = try alarms.alarms()
    var result: [String: [ShownTrigger]] = [:]
    for entry in due {
      if let occurrence = entry.occurrence {
        // AlarmKit forgets a single alarm once it is over.
        if present[entry.identifier] == false { continue }
        result[entry.id, default: []].append(
          ShownTrigger(
            occurrence: occurrence,
            at: entry.at,
            zone: TimeZone(identifier: entry.zone) ?? zone,
            system: .alarm
          )
        )
      } else if present[entry.identifier] != nil {
        result[entry.id, default: []] += try weekly(entry)
      }
    }
    return result
  }

  /// A weekly alarm that is still registered has rung at every occurrence since the last look.
  private func weekly(_ entry: Registration) throws -> [ShownTrigger] {
    guard let item = (try? store.transaction { try $0.item(entry.id) }) else { return [] }
    let from = OccurrenceCalculator.localUntil(entry.at, zone)
    return OccurrenceCalculator.after(item.spec.schedule, from, zone).prefix { $0.at <= now }
      .suffix(CatchUp.lookBackDays)
      .map { ShownTrigger(occurrence: $0.key, at: $0.at, zone: zone, system: .alarm) }
  }
}
