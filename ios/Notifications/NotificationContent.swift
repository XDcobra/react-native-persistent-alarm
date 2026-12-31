import Foundation
import UserNotifications

/// The texts that the library itself shows. An app can translate them in its `Localizable.strings`,
/// with the same names as on Android.
struct Texts {
  /// Returns the translation of a name, or the given English text.
  var translate: (_ name: String, _ english: String) -> String = { _, english in english }

  var stop: String { translate("persistent_alarm_stop", "Stop") }
  var snooze: String { translate("persistent_alarm_snooze", "Snooze") }

  func missed(at time: String) -> String {
    translate("persistent_alarm_missed", "Missed at %@")
      .replacingOccurrences(of: "%1$s", with: time)
      .replacingOccurrences(of: "%@", with: time)
  }

  var test: TestTexts {
    TestTexts(
      title: translate("persistent_alarm_test_title", "Test"),
      body: translate("persistent_alarm_test_body", "This is how it looks and sounds."),
      action: translate("persistent_alarm_test_action", "Done")
    )
  }
}

/// What a notification remembers about its trigger. Nothing else is needed to react to it, not even
/// the database.
struct NotificationInfo: Equatable {
  private static let key = "persistentAlarm"

  let id: String
  let occurrence: String
  /// When the stage was planned, also for the repeats of an alarm.
  let plannedAt: Instant
  let fingerprint: String
  let snoozeMinutes: Int?
  let completingActions: [String]
  /// The tone of the library did not exist when this was planned.
  let lacksTone: Bool

  init(
    _ content: AlertContent, plannedAt: Instant, fingerprint: String, lacksTone: Bool = false
  ) {
    id = content.id
    occurrence = content.occurrence ?? ""
    self.plannedAt = plannedAt
    self.fingerprint = fingerprint
    snoozeMinutes = content.snoozeMinutes
    completingActions = content.actions.filter(\.completes).map(\.id)
    self.lacksTone = lacksTone
  }

  init?(_ request: UNNotificationRequest) {
    guard
      request.identifier.hasPrefix(Trigger.identifierPrefix),
      let values = request.content.userInfo[NotificationInfo.key] as? [String: Any],
      let id = values["id"] as? String,
      let occurrence = values["occurrence"] as? String,
      let plannedAt = values["plannedAt"] as? NSNumber
    else { return nil }
    self.id = id
    self.occurrence = occurrence
    self.plannedAt = Instant(millis: plannedAt.int64Value)
    fingerprint = values["fingerprint"] as? String ?? ""
    snoozeMinutes = values["snoozeMinutes"] as? Int
    completingActions = values["completingActions"] as? [String] ?? []
    lacksTone = values["lacksTone"] as? Bool ?? false
  }

  var userInfo: [AnyHashable: Any] {
    var values: [String: Any] = [
      "id": id,
      "occurrence": occurrence,
      "plannedAt": NSNumber(value: plannedAt.millis),
      "fingerprint": fingerprint,
      "completingActions": completingActions,
    ]
    values["snoozeMinutes"] = snoozeMinutes
    if lacksTone { values["lacksTone"] = true }
    return [NotificationInfo.key: values]
  }

  var seen: SeenTrigger {
    SeenTrigger(id: id, occurrence: occurrence, at: plannedAt, system: .notification)
  }
}

/// What the user did with a notification of the library.
enum NotificationReaction: Equatable {
  /// A tap on the notification itself.
  case opened
  case dismissed
  case snooze
  case act(String)

  private static let snoozeId = "persistent-alarm|snooze"
  private static let actionPrefix = "persistent-alarm|action|"

  init?(actionIdentifier: String) {
    switch actionIdentifier {
    case UNNotificationDefaultActionIdentifier: self = .opened
    case UNNotificationDismissActionIdentifier: self = .dismissed
    case NotificationReaction.snoozeId: self = .snooze
    default:
      guard actionIdentifier.hasPrefix(NotificationReaction.actionPrefix) else { return nil }
      self = .act(String(actionIdentifier.dropFirst(NotificationReaction.actionPrefix.count)))
    }
  }

  var identifier: String {
    switch self {
    case .opened: return UNNotificationDefaultActionIdentifier
    case .dismissed: return UNNotificationDismissActionIdentifier
    case .snooze: return NotificationReaction.snoozeId
    case .act(let id): return NotificationReaction.actionPrefix + id
    }
  }
}

/// The buttons of a notification. iOS wants them registered under a name before they are used.
enum NotificationCategories {
  static let prefix = "persistent-alarm|"

  static func category(for content: AlertContent, _ texts: Texts) -> UNNotificationCategory {
    var actions = content.actions.map { action in
      UNNotificationAction(
        identifier: NotificationReaction.act(action.id).identifier,
        title: action.title,
        options: action.opensApp ? [.foreground] : []
      )
    }
    if content.snoozeMinutes != nil {
      actions.append(
        UNNotificationAction(
          identifier: NotificationReaction.snooze.identifier,
          title: content.buttonTexts.snooze ?? texts.snooze
        )
      )
    }
    let text = actions.map { "\($0.identifier)\u{1F}\($0.title)\u{1F}\($0.options.rawValue)" }
      .joined(separator: "\u{1E}")
    return UNNotificationCategory(
      identifier: prefix + String(StableHash.of(text), radix: 16),
      actions: actions,
      intentIdentifiers: [],
      // Without this iOS does not tell when the user swipes a notification away.
      options: [.customDismissAction]
    )
  }

  /// Setting categories replaces all of them, so those of the app have to be part of the new set.
  /// `used` are the names that planned or visible notifications still refer to.
  static func merge(
    _ existing: Set<UNNotificationCategory>,
    adding wanted: [String: UNNotificationCategory],
    used: Set<String>
  ) -> Set<UNNotificationCategory> {
    let kept = existing.filter { category in
      let name = category.identifier
      return !name.hasPrefix(prefix) || used.contains(name) && wanted[name] == nil
    }
    return kept.union(wanted.values)
  }
}
