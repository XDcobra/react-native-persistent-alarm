#if canImport(AlarmKit)
  import ActivityKit
  import AlarmKit
  import AppIntents
  import Foundation
  import SwiftUI

  /// Rings through AlarmKit, which breaks through silent mode and Focus.
  @available(iOS 26.0, *)
  final class AlarmKitSystem: AlarmSystem {
    private static let usageKey = "NSAlarmKitUsageDescription"
    private static let defaultTint = 0xFF9500

    private struct Details: AlarmMetadata {}

    private let texts: Texts
    private let soundFile: (Sound) -> String?

    private var manager: AlarmManager { .shared }

    init(texts: Texts, soundFile: @escaping (Sound) -> String?) {
      self.texts = texts
      self.soundFile = soundFile
    }

    func access() -> AlarmAccess {
      let reason = Bundle.main.object(forInfoDictionaryKey: AlarmKitSystem.usageKey) as? String
      // Without a reason AlarmKit must not be touched at all.
      if reason?.isEmpty ?? true { return .notDeclared }
      switch manager.authorizationState {
      case .notDetermined: return .notDetermined
      case .authorized: return .allowed
      case .denied: return .denied
      @unknown default: return .denied
      }
    }

    /// Asks the user, but only when that has not happened yet.
    func requestAccess() async throws -> AlarmAccess {
      if access() == .notDetermined { _ = try await manager.requestAuthorization() }
      return access()
    }

    func alarms() throws -> [String: Bool] {
      if access() != .allowed { return [:] }
      let own = try manager.alarms.filter { AlarmIdentifier.isOwn($0.id.uuidString) }
      return Dictionary(
        own.map { ($0.id.uuidString, $0.state == .alerting) }, uniquingKeysWith: { $0 || $1 }
      )
    }

    func add(_ trigger: Trigger) throws {
      // Planning an alarm without permission would open the permission dialog.
      guard access() == .allowed, let id = UUID(uuidString: trigger.identifier) else {
        throw ApiError(code: "E_INTERNAL", message: "AlarmKit is not available")
      }
      let configuration = configuration(trigger)
      do {
        _ = try waitForSystem {
          try await AlarmManager.shared.schedule(id: id, configuration: configuration)
        }
      } catch AlarmManager.AlarmError.maximumLimitReached {
        throw AlarmLimitReached()
      }
    }

    func remove(_ identifier: String) {
      guard access() == .allowed, let id = UUID(uuidString: identifier) else { return }
      try? manager.cancel(id: id)
    }

    func stop(_ identifier: String) {
      guard access() == .allowed, let id = UUID(uuidString: identifier) else { return }
      try? manager.stop(id: id)
    }

    private func configuration(_ trigger: Trigger) -> AlarmManager.AlarmConfiguration<Details> {
      let content = trigger.content
      let button = secondButton(content)
      let attributes = AlarmAttributes<Details>(
        presentation: AlarmPresentation(alert: alert(content, button?.look)),
        tintColor: color(content.accent ?? AlarmKitSystem.defaultTint)
      )
      return .alarm(
        schedule: schedule(trigger),
        attributes: attributes,
        stopIntent: PersistentAlarmIntent(content, .stop),
        secondaryIntent: button?.intent,
        sound: .named(soundFile(content.sound) ?? AlarmTone.fileName)
      )
    }

    private func schedule(_ trigger: Trigger) -> Alarm.Schedule {
      guard case .weekly(let time, let days) = trigger.timing else {
        return .fixed(trigger.at.date)
      }
      return .relative(
        Alarm.Schedule.Relative(
          time: .init(hour: time.hour, minute: time.minute),
          repeats: .weekly(days.sorted().map(\.locale))
        )
      )
    }

    /// iOS draws the button for stopping and leaves room for a single one of the app.
    private func secondButton(
      _ content: AlertContent
    ) -> (look: AlarmButton, intent: any LiveActivityIntent)? {
      if let action = content.actions.first(where: \.completes) {
        let look = button(action.title, "checkmark")
        return action.opensApp
          ? (look, PersistentAlarmOpenIntent(content, .act(action.id)))
          : (look, PersistentAlarmIntent(content, .act(action.id)))
      }
      if content.snoozeMinutes == nil { return nil }
      return (
        button(content.buttonTexts.snooze ?? texts.snooze, "zzz"),
        PersistentAlarmIntent(content, .snooze)
      )
    }

    private func button(_ title: String, _ image: String) -> AlarmButton {
      AlarmButton(text: plain(title), textColor: .white, systemImageName: image)
    }

    private func alert(
      _ content: AlertContent,
      _ button: AlarmButton?
    ) -> AlarmPresentation.Alert {
      // `.countdown` would need a widget extension in the app, so the intent plans a new alarm.
      let behavior: AlarmPresentation.Alert.SecondaryButtonBehavior? = button == nil ? nil : .custom
      if #available(iOS 26.1, *) {
        return AlarmPresentation.Alert(
          title: plain(content.title), secondaryButton: button, secondaryButtonBehavior: behavior
        )
      }
      return AlarmPresentation.Alert(
        title: plain(content.title),
        stopButton: self.button(content.buttonTexts.stop ?? texts.stop, "stop.fill"),
        secondaryButton: button,
        secondaryButtonBehavior: behavior
      )
    }

    /// The text of the app as it is. As a literal it would be looked up as a key for a translation.
    private func plain(_ text: String) -> LocalizedStringResource { "\(text)" }

    private func color(_ rgb: Int) -> Color {
      let part = { (shift: Int) in Double(rgb >> shift & 0xFF) / 255 }
      return Color(red: part(16), green: part(8), blue: part(0))
    }
  }

  @available(iOS 26.0, *)
  extension Weekday {
    fileprivate var locale: Locale.Weekday {
      switch self {
      case .monday: return .monday
      case .tuesday: return .tuesday
      case .wednesday: return .wednesday
      case .thursday: return .thursday
      case .friday: return .friday
      case .saturday: return .saturday
      case .sunday: return .sunday
      }
    }
  }
#endif

/// Stands in where AlarmKit does not exist.
final class NoAlarms: AlarmSystem {
  func access() -> AlarmAccess { .unsupported }
  func alarms() -> [String: Bool] { [:] }
  func add(_ trigger: Trigger) throws { throw AlarmLimitReached() }
  func remove(_ identifier: String) {}
  func stop(_ identifier: String) {}
}
