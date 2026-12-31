import Foundation
import UserNotifications

/// The part of `UNUserNotificationCenter` that the library uses, so tests can replace it.
protocol NotificationCenterClient: AnyObject {
  func getNotificationCategories(
    completionHandler: @escaping @Sendable (Set<UNNotificationCategory>) -> Void
  )
  func setNotificationCategories(_ categories: Set<UNNotificationCategory>)
  func getPendingNotificationRequests(
    completionHandler: @escaping @Sendable ([UNNotificationRequest]) -> Void
  )
  func getDeliveredNotifications(completionHandler: @escaping @Sendable ([UNNotification]) -> Void)
  func add(
    _ request: UNNotificationRequest,
    withCompletionHandler completionHandler: (@Sendable (Error?) -> Void)?
  )
  func removePendingNotificationRequests(withIdentifiers identifiers: [String])
  func removeDeliveredNotifications(withIdentifiers identifiers: [String])
}

extension UNUserNotificationCenter: NotificationCenterClient {}

/// Shows notifications through UserNotifications.
final class NotificationCenterSystem: NotificationSystem {
  /// A calendar trigger whose time passes while iOS is told about it never fires.
  private static let safeDistanceMillis: Int64 = 3000

  private let center: NotificationCenterClient
  private let texts: Texts
  private let allowed: () throws -> Bool
  /// Returns the file name of a sound, or nil when there is no such file.
  private let soundFile: (Sound) -> String?
  private let now: () -> Instant

  init(
    center: NotificationCenterClient,
    texts: Texts,
    allowed: @escaping () throws -> Bool,
    soundFile: @escaping (Sound) -> String?,
    now: @escaping () -> Instant = { Instant(Date()) }
  ) {
    self.center = center
    self.texts = texts
    self.allowed = allowed
    self.soundFile = soundFile
    self.now = now
  }

  func isAllowed() throws -> Bool { try allowed() }

  func prepareActions(for contents: [AlertContent]) throws {
    var wanted: [String: UNNotificationCategory] = [:]
    for content in contents {
      let category = NotificationCategories.category(for: content, texts)
      wanted[category.identifier] = category
    }
    let existing = try waitForSystem { center.getNotificationCategories(completionHandler: $0) }
    let inUse = try requests() + delivered().map(\.request)
    let merged = NotificationCategories.merge(
      existing, adding: wanted, used: Set(inUse.map(\.content.categoryIdentifier))
    )
    // The name of a category covers its content, so equal names mean equal categories.
    if Set(merged.map(\.identifier)) != Set(existing.map(\.identifier)) {
      center.setNotificationCategories(merged)
    }
  }

  func pending() throws -> PendingNotifications {
    var result = PendingNotifications()
    let lacksTone = soundFile(.standard) == nil
    for request in try requests() {
      if let info = NotificationInfo(request) {
        // Without its fingerprint it is planned again, now with the sound that exists.
        result.own[request.identifier] = info.lacksTone == lacksTone ? info.fingerprint : ""
      } else {
        result.foreignCount += 1
      }
    }
    return result
  }

  func add(_ trigger: Trigger) throws {
    let info = NotificationInfo(
      trigger.content,
      plannedAt: trigger.at.adding(minutes: -trigger.nudge),
      fingerprint: trigger.fingerprint,
      lacksTone: soundFile(.standard) == nil
    )
    try add(trigger.identifier, content(trigger.content, info), systemTrigger(trigger))
  }

  func removePending(_ identifiers: [String]) {
    center.removePendingNotificationRequests(withIdentifiers: identifiers)
  }

  func show(_ alert: AlertContent, plannedAt: Instant, silent: Bool, missed: Bool) throws {
    let content = content(
      alert, NotificationInfo(alert, plannedAt: plannedAt, fingerprint: "")
    )
    if silent {
      content.sound = nil
      // Goes into the list without interrupting anybody.
      content.interruptionLevel = .passive
    }
    if missed {
      let time = DateFormatter.localizedString(
        from: plannedAt.date, dateStyle: .none, timeStyle: .short
      )
      content.body = texts.missed(at: time)
    }
    let trigger = Trigger(
      system: .notification, nudge: 0, at: plannedAt, timing: .moment(plannedAt), content: alert
    )
    try add(trigger.identifier, content, nil)
  }

  func shown() throws -> [ShownNotification] {
    try delivered().compactMap { notification in
      NotificationInfo(notification.request).map {
        ShownNotification(
          identifier: notification.request.identifier,
          id: $0.id,
          occurrence: $0.occurrence,
          shownAt: Instant(notification.date)
        )
      }
    }
  }

  func removeShown(_ identifiers: [String]) {
    center.removeDeliveredNotifications(withIdentifiers: identifiers)
  }

  private func requests() throws -> [UNNotificationRequest] {
    try waitForSystem { center.getPendingNotificationRequests(completionHandler: $0) }
  }

  private func delivered() throws -> [UNNotification] {
    try waitForSystem { center.getDeliveredNotifications(completionHandler: $0) }
  }

  private func add(
    _ identifier: String,
    _ content: UNNotificationContent,
    _ trigger: UNNotificationTrigger?
  ) throws {
    let request = UNNotificationRequest(
      identifier: identifier, content: content, trigger: trigger
    )
    let error: Error? = try waitForSystem { center.add(request, withCompletionHandler: $0) }
    if let error { throw error }
  }

  private func content(
    _ alert: AlertContent,
    _ info: NotificationInfo
  ) -> UNMutableNotificationContent {
    let content = UNMutableNotificationContent()
    content.title = alert.title
    content.body = alert.body ?? ""
    content.categoryIdentifier = NotificationCategories.category(for: alert, texts).identifier
    content.threadIdentifier = Trigger.identifierPrefix + alert.id
    content.userInfo = info.userInfo
    content.interruptionLevel = alert.level.rings ? .timeSensitive : .active
    content.sound = sound(alert)
    return content
  }

  private func sound(_ alert: AlertContent) -> UNNotificationSound? {
    if alert.level == .quiet || alert.sound == .silent { return nil }
    if alert.level == .normal && alert.sound == .standard { return .default }
    // A name without a file could mean silence.
    guard let file = soundFile(alert.sound) ?? soundFile(.standard) else { return .default }
    return UNNotificationSound(named: UNNotificationSoundName(file))
  }

  private func systemTrigger(_ trigger: Trigger) -> UNNotificationTrigger {
    let wait = trigger.at.millis - now().millis
    if wait < NotificationCenterSystem.safeDistanceMillis {
      return UNTimeIntervalNotificationTrigger(
        timeInterval: max(0.1, Double(wait) / 1000), repeats: false
      )
    }
    return calendarTrigger(trigger)
      ?? UNCalendarNotificationTrigger(
        dateMatching: NotificationCenterSystem.components(.moment(trigger.at)), repeats: false
      )
  }

  /// Nil when iOS reads the local time in another way than the library, for example in the hour that
  /// happens twice. The moment is then more important than following the time zone.
  private func calendarTrigger(_ trigger: Trigger) -> UNCalendarNotificationTrigger? {
    let result = UNCalendarNotificationTrigger(
      dateMatching: NotificationCenterSystem.components(trigger.timing), repeats: false
    )
    return result.nextTriggerDate().map { Instant($0) } == trigger.at ? result : nil
  }

  /// Without a time zone iOS uses the one in which the phone is when the time comes.
  static func components(_ timing: Timing) -> DateComponents {
    switch timing {
    case .deviceClock(let local):
      return components(local, zone: nil)
    case .zoneClock(let local, let zone):
      return components(local, zone: TimeZone(identifier: zone))
    case .moment(let at):
      let utc = TimeZone(secondsFromGMT: 0)!
      return components(OccurrenceCalculator.local(at.roundedUpToSecond, utc), zone: utc)
    case .weekly(let time, _):
      return DateComponents(hour: time.hour, minute: time.minute, second: time.second)
    }
  }

  private static func components(_ local: LocalDateTime, zone: TimeZone?) -> DateComponents {
    let (year, month, day) = local.date.components
    var components = DateComponents()
    // The calendar of the phone may be another one, for example the Buddhist calendar.
    components.calendar = Calendar(identifier: .gregorian)
    components.timeZone = zone
    components.year = year
    components.month = month
    components.day = day
    components.hour = local.time.hour
    components.minute = local.time.minute
    components.second = local.time.second
    return components
  }
}
