import Foundation

struct SyncResult: Equatable {
  var coverage: [String: Coverage] = [:]
  /// Why at least one trigger could not be registered, or nil.
  var failure: String?
}

/// Brings what iOS has registered in line with what is planned.
///
/// Only the difference is changed. New triggers are added before old ones are removed, so a crash
/// in the middle never leaves less than before.
final class Registrar {
  /// A trigger that is due but still pending is about to be shown. It is left alone for so long.
  static let graceSeconds: Int64 = 5

  private let store: AlarmStore
  private let notifications: NotificationSystem
  private let alarms: AlarmSystem
  private let clock: EngineClock
  /// Lowered when AlarmKit has less room than expected. Tried again after the next start.
  private var alarmLimit = SupplyLimits.alarms

  init(
    store: AlarmStore,
    notifications: NotificationSystem,
    alarms: AlarmSystem,
    clock: EngineClock
  ) {
    self.store = store
    self.notifications = notifications
    self.alarms = alarms
    self.clock = clock
  }

  /// Plans everything after `now`, the time up to which the state of the items is current.
  /// `unreadable` are items of a newer app version. Their triggers stay as they are.
  func sync(_ items: [StoredItem], unreadable: Set<String>, now: Instant) throws -> SyncResult {
    let known = try store.transaction { try $0.registrations() }
    let states = Dictionary(uniqueKeysWithValues: items.map { ($0.spec.id, $0.state) })
    let change = Change(known: known, states: states, unreadable: unreadable, now: now)
    let pending = try notifications.pending()
    let reserved = known.filter { unreadable.contains($0.id) && $0.system == .notification }.count
    var limits = SupplyLimits(
      notifications: max(0, SupplyLimits.notifications(besides: pending.foreignCount) - reserved),
      alarms: alarms.access() == .allowed ? alarmLimit : 0
    )

    var failure: String?
    var plan = SupplyPlan()
    var planning = true
    while planning {
      plan = SupplyPlanner.plan(items, now: now, deviceZone: clock.zone(), limits: limits)
      // What AlarmKit does not take is planned again as notifications.
      switch try syncAlarms(plan, change) {
      case .done:
        planning = false
      case .limit(let accepted):
        alarmLimit = accepted
        limits.alarms = accepted
      case .failed(let reason, let accepted):
        failure = reason
        limits.alarms = accepted
      }
    }

    // Without permission iOS refuses every notification. They are planned once it is granted.
    if try notifications.isAllowed() {
      failure = try syncNotifications(plan, pending, change) ?? failure
    } else {
      try forget(known.filter { $0.system == .notification && !unreadable.contains($0.id) })
    }
    return SyncResult(coverage: plan.coverage, failure: failure)
  }

  /// Takes back the notifications of an occurrence that are still to come. Needs no answer: iOS does
  /// it as soon as it can, even when the app is no longer running by then.
  func withdraw(_ id: String, _ occurrence: String, after now: Instant) throws {
    let entries = try store.transaction { try $0.registrations() }.filter {
      $0.system == .notification && $0.id == id && $0.occurrence == occurrence && $0.at > now
    }
    try removePending(entries.map(\.identifier))
  }

  // Alarms

  private enum AlarmOutcome {
    case done
    /// With the number of alarms that AlarmKit has taken before.
    case limit(Int)
    case failed(String, Int)
  }

  private func syncAlarms(_ plan: SupplyPlan, _ change: Change) throws -> AlarmOutcome {
    guard alarms.access() == .allowed else {
      try forget(change.known.filter { $0.system == .alarm })
      return .done
    }
    let wanted = plan.triggers.filter { $0.system == .alarm }.sorted { $0.at < $1.at }
    let wantedIds = Set(wanted.map(\.identifier))
    let present = try alarms.alarms()
    var spare = present.keys.filter { identifier in
      !wantedIds.contains(identifier) && !change.isUntouchable(identifier)
    }

    // What must not ring any more goes first.
    for identifier in spare where change.isObsolete(identifier) {
      try removeAlarm(identifier, isRinging: present[identifier] == true)
    }
    spare.removeAll { change.isObsolete($0) }

    var outcome = AlarmOutcome.done
    var accepted = 0
    for trigger in wanted {
      if present[trigger.identifier] == nil && !hasJustFired(trigger, change) {
        do {
          do {
            try alarms.add(trigger)
          } catch is AlarmLimitReached where !spare.isEmpty {
            for identifier in spare { try removeAlarm(identifier, isRinging: false) }
            spare = []
            try alarms.add(trigger)
          }
        } catch is AlarmLimitReached {
          outcome = .limit(accepted)
          break
        } catch {
          outcome = .failed("alarm-kit: \(error)", accepted)
          break
        }
      }
      try remember(trigger)
      accepted += 1
    }
    for identifier in spare { try removeAlarm(identifier, isRinging: present[identifier] == true) }
    return outcome
  }

  private func removeAlarm(_ identifier: String, isRinging: Bool) throws {
    try store.transaction { try $0.deleteRegistrations([identifier]) }
    if isRinging { alarms.stop(identifier) }
    alarms.remove(identifier)
  }

  // Notifications

  private func syncNotifications(
    _ plan: SupplyPlan,
    _ before: PendingNotifications,
    _ change: Change
  ) throws -> String? {
    let wanted = plan.triggers.filter { $0.system == .notification }.sorted { $0.at < $1.at }
    let wantedIds = Set(wanted.map(\.identifier))
    let unwanted = before.own.keys.filter { identifier in
      !wantedIds.contains(identifier) && !change.isUntouchable(identifier)
    }
    // What must not appear any more goes first.
    let obsolete = unwanted.filter { change.isObsolete($0) }
    try removePending(obsolete)
    // Of the rest the last ones in time are given up first when room is needed.
    var spare = unwanted.filter { !change.isObsolete($0) }
      .sorted { change.time(of: $0) < change.time(of: $1) }

    var room = SupplyLimits.system - before.foreignCount - (before.own.count - obsolete.count)
    let added = wanted.filter {
      before.own[$0.identifier] != $0.fingerprint && !hasJustFired($0, change)
    }
    try notifications.prepareActions(for: wanted.map(\.content))

    var failure: String?
    var refused: Set<String> = []
    for trigger in added {
      if before.own[trigger.identifier] == nil {
        if room == 0, let last = spare.popLast() {
          try removePending([last])
          room += 1
        }
        room -= 1
      }
      do {
        try notifications.add(trigger)
      } catch {
        failure = "notification: \(error)"
        refused.insert(trigger.identifier)
      }
    }
    try removePending(spare)

    // iOS drops notifications without an error, so only what it lists now counts as registered.
    let after = try notifications.pending().own
    let now = clock.now()
    var registered: [Trigger] = []
    for trigger in wanted where !refused.contains(trigger.identifier) {
      if after[trigger.identifier] == trigger.fingerprint || trigger.at <= now {
        registered.append(trigger)
      } else {
        failure = failure ?? "notification: not accepted"
      }
    }
    let registeredIds = Set(registered.map(\.identifier))
    let gone = change.known.filter {
      $0.system == .notification && !registeredIds.contains($0.identifier)
        && !change.isUntouchable($0.identifier)
    }
    try forget(gone)
    try store.transaction { tx in
      for trigger in registered { try tx.putRegistration(entry(trigger)) }
    }
    return failure
  }

  /// Its time came after the state was brought up to date. The next look records it.
  private func hasJustFired(_ trigger: Trigger, _ change: Change) -> Bool {
    trigger.at <= clock.now() && change.isKnown(trigger.identifier)
  }

  /// The database forgets first. Otherwise a crash in between would look like a shown notification.
  private func removePending(_ identifiers: [String]) throws {
    if identifiers.isEmpty { return }
    try store.transaction { try $0.deleteRegistrations(identifiers) }
    notifications.removePending(identifiers)
  }

  private func forget(_ entries: [Registration]) throws {
    if entries.isEmpty { return }
    try store.transaction { try $0.deleteRegistrations(entries.map(\.identifier)) }
  }

  private func remember(_ trigger: Trigger) throws {
    try store.transaction { try $0.putRegistration(entry(trigger)) }
  }

  private func entry(_ trigger: Trigger) -> Registration {
    var local: LocalDateTime?
    if case .deviceClock(let time) = trigger.timing { local = time }
    return Registration(
      identifier: trigger.identifier,
      system: trigger.system,
      id: trigger.content.id,
      occurrence: trigger.content.occurrence,
      nudge: trigger.nudge,
      at: trigger.at,
      local: local,
      zone: clock.zone().identifier
    )
  }
}

/// Tells what may happen to a registered trigger that is not planned any more.
private struct Change {
  let known: [Registration]
  private let entries: [String: Registration]
  private let states: [String: ItemState]
  private let unreadable: Set<String>
  private let now: Instant

  init(known: [Registration], states: [String: ItemState], unreadable: Set<String>, now: Instant) {
    self.known = known
    self.states = states
    self.unreadable = unreadable
    self.now = now
    entries = Dictionary(uniqueKeysWithValues: known.map { ($0.identifier, $0) })
  }

  func isKnown(_ identifier: String) -> Bool { entries[identifier] != nil }

  /// Belongs to an item that cannot be read, or is being shown at this moment.
  func isUntouchable(_ identifier: String) -> Bool {
    guard let entry = entries[identifier] else { return false }
    if unreadable.contains(entry.id) { return true }
    guard
      let state = states[entry.id],
      let occurrence = entry.occurrence.flatMap({ state.occurrences[$0] }),
      occurrence.status == .open, entry.at <= now
    else { return false }
    if entry.system == .alarm { return occurrence.ringing != nil }
    return entry.at > now.adding(seconds: -Registrar.graceSeconds)
  }

  /// Must not fire any more: the item is gone, or its occurrence was completed, ended or snoozed.
  /// Everything else is only less urgent than before, or replaced by something newer.
  func isObsolete(_ identifier: String) -> Bool {
    guard let entry = entries[identifier], let state = states[entry.id] else { return true }
    guard let occurrence = entry.occurrence else { return false }
    return state.occurrences[occurrence] != nil
  }

  func time(of identifier: String) -> Instant {
    entries[identifier]?.at ?? Instant(millis: .max)
  }
}
