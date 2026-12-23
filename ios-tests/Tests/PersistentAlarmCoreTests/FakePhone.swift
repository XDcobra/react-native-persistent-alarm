import Foundation

@testable import PersistentAlarmCore

/// Behaves like iOS as far as the library can see: it shows what is pending when its time comes,
/// keeps the soonest 64 notifications and forgets a single alarm once it is over.
final class FakePhone: NotificationSystem, AlarmSystem, EngineClock {
  struct Shown: Equatable {
    let identifier: String
    let content: AlertContent
    let at: Instant
    var silent = false
    var missed = false
  }

  struct Refused: Error {}

  // Clock

  var time: Instant
  var timeZone: TimeZone

  init(_ time: Instant, _ zone: TimeZone) {
    self.time = time
    timeZone = zone
  }

  func now() -> Instant { time }
  func zone() -> TimeZone { timeZone }

  // Notifications

  var allowed = true
  var planned: [String: Trigger] = [:]
  /// Times of the notifications that the app has planned without the library.
  var foreign: [Instant] = []
  /// Everything that is visible at the moment.
  var visible: [Shown] = []
  /// Everything that was ever shown.
  var shows: [Shown] = []
  var addError: Error?
  var showError: Error?
  /// Called before every change, so a test can look at the state or end the process there.
  var beforeChange: (String) throws -> Void = { _ in }
  /// Runs right after iOS removed something, so that a test can end the process there.
  var afterRemove: () -> Void = {}
  /// The process ended. Calls no longer reach the system.
  var isDead = false
  /// iOS gives no answer. It still shows what is planned, and later does what it was told meanwhile.
  var isSilent = false {
    didSet {
      if isSilent { return }
      toldMeanwhile.forEach { planned[$0] = nil }
      toldMeanwhile = []
    }
  }
  private var toldMeanwhile: [String] = []
  private(set) var log: [String] = []
  private(set) var mostPending = 0

  private func answer() throws {
    if isSilent { throw SystemTimeout() }
  }

  func isAllowed() throws -> Bool {
    try answer()
    return allowed
  }

  func prepareActions(for contents: [AlertContent]) throws { try answer() }

  func pending() throws -> PendingNotifications {
    try answer()
    return PendingNotifications(
      own: planned.mapValues(\.fingerprint),
      foreignCount: foreign.filter { $0 > time }.count
    )
  }

  func add(_ trigger: Trigger) throws {
    if trigger.system == .alarm { return try addAlarm(trigger) }
    try beforeChange("add")
    if isDead { return }
    try answer()
    if let addError { throw addError }
    log.append("add")
    if trigger.at <= time {
      show(trigger)
      return
    }
    planned[trigger.identifier] = trigger
    let count = planned.count + foreign.filter { $0 > time }.count
    mostPending = max(mostPending, count)
    if count > 64, let last = planned.values.max(by: { $0.at < $1.at }) {
      planned[last.identifier] = nil
    }
  }

  func removePending(_ identifiers: [String]) {
    try? beforeChange("remove")
    if isDead { return }
    log.append("remove")
    if isSilent { return toldMeanwhile += identifiers }
    identifiers.forEach { planned[$0] = nil }
    afterRemove()
  }

  func show(_ content: AlertContent, plannedAt: Instant, silent: Bool, missed: Bool) throws {
    try beforeChange("show")
    if isDead { return }
    try answer()
    if let showError { throw showError }
    log.append("show")
    let shown = Shown(
      identifier: "now|\(content.id)", content: content, at: time, silent: silent, missed: missed
    )
    visible.removeAll { $0.identifier == shown.identifier }
    visible.append(shown)
    shows.append(shown)
  }

  func shown() throws -> [ShownNotification] {
    try answer()
    return visible.map {
      ShownNotification(
        identifier: $0.identifier, id: $0.content.id, occurrence: $0.content.occurrence ?? "",
        shownAt: $0.at
      )
    }
  }

  func removeShown(_ identifiers: [String]) {
    visible.removeAll { identifiers.contains($0.identifier) }
  }

  // Alarms

  var alarmAccess = AlarmAccess.unsupported
  var scheduledAlarms: [String: Trigger] = [:]
  var ringing: Set<String> = []
  var alarmRoom = 100
  var alarmError: Error?

  func access() -> AlarmAccess { alarmAccess }

  func alarms() throws -> [String: Bool] {
    try answer()
    return scheduledAlarms.reduce(into: [:]) { $0[$1.key] = ringing.contains($1.key) }
  }

  private func addAlarm(_ trigger: Trigger) throws {
    if let alarmError { throw alarmError }
    if scheduledAlarms.count >= alarmRoom { throw AlarmLimitReached() }
    scheduledAlarms[trigger.identifier] = trigger
  }

  func remove(_ identifier: String) {
    scheduledAlarms[identifier] = nil
    ringing.remove(identifier)
  }

  func stop(_ identifier: String) {
    ringing.remove(identifier)
    if case .weekly = scheduledAlarms[identifier]?.timing { return }
    scheduledAlarms[identifier] = nil
  }

  // Time

  /// Lets time pass while the app is not running.
  func pass(until end: Instant) {
    while let next = planned.values.min(by: { due($0) < due($1) }), due(next) <= end {
      time = max(time, due(next))
      planned[next.identifier] = nil
      show(next)
    }
    for (identifier, alarm) in scheduledAlarms {
      if case .weekly = alarm.timing { continue }
      if alarm.at <= end { ringing.insert(identifier) }
    }
    time = max(time, end)
  }

  /// When iOS shows a notification. One that follows the local time moves with the phone.
  func due(_ trigger: Trigger) -> Instant {
    if case .deviceClock(let local) = trigger.timing {
      return OccurrenceCalculator.resolve(local, timeZone)
    }
    return trigger.at.roundedUpToSecond
  }

  private func show(_ trigger: Trigger) {
    if !allowed { return }
    let shown = Shown(
      identifier: trigger.identifier, content: trigger.content, at: max(time, due(trigger))
    )
    visible.append(shown)
    shows.append(shown)
  }
}
