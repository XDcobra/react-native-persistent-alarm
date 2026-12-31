import Foundation

enum AlarmKitSupport {
  /// The result of `alarmKit` where AlarmKit works, otherwise `NoAlarms`.
  ///
  /// An iPhone app on a Mac finds AlarmKit as well. But macOS refuses to ask the user, and the
  /// access stays `notDetermined` for ever. So a Mac is treated like an iPhone before iOS 26.
  static func alarms(
    isOnMac: Bool = ProcessInfo.processInfo.isiOSAppOnMac,
    _ alarmKit: () -> AlarmSystem
  ) -> AlarmSystem {
    isOnMac ? NoAlarms() : alarmKit()
  }
}

/// Stands in where AlarmKit does not exist or does not work.
final class NoAlarms: AlarmSystem {
  func access() -> AlarmAccess { .unsupported }
  func alarms() -> [String: Bool] { [:] }
  func add(_ trigger: Trigger) throws { throw AlarmLimitReached() }
  func remove(_ identifier: String) {}
  func stop(_ identifier: String) {}
}
