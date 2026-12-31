import Foundation

/// What iOS currently allows.
struct SystemStatus: Equatable {
  enum Setting {
    case on, off
    /// The app lacks the entitlement.
    case missing
  }

  var notificationsAllowed = true
  /// The user has not been asked yet. Until then the settings have no page for notifications.
  var canAskForNotifications = false
  /// Whether they come at the planned time, as banners and on the lock screen. The scheduled summary
  /// of iOS would hold them back.
  var notificationsVisible = true
  var soundAllowed = true
  var timeSensitive = Setting.on
  var alarms = AlarmAccess.allowed
  /// Whether reactions on a notification reach the library.
  var receivesReactions = true
  /// For `standard` this is the tone of the library.
  var hasSoundFile: (Sound) -> Bool = { _ in true }

  static func == (left: SystemStatus, right: SystemStatus) -> Bool {
    left.notificationsAllowed == right.notificationsAllowed
      && left.canAskForNotifications == right.canAskForNotifications
      && left.notificationsVisible == right.notificationsVisible
      && left.soundAllowed == right.soundAllowed && left.timeSensitive == right.timeSensitive
      && left.alarms == right.alarms && left.receivesReactions == right.receivesReactions
  }
}

struct ReliabilityIssue: Equatable {
  enum Status: String {
    case ok, problem
  }

  let id: String
  let status: Status
  /// Nil when no settings page helps.
  var settings: String?

  var json: [String: Any] {
    var json: [String: Any] = ["id": id, "status": status.rawValue]
    json["settings"] = settings
    return json
  }
}

/// Checks everything that can keep an alarm from being on time and noticed.
struct Reliability {
  /// A supply that ends sooner than this can run out before the app is opened again.
  private static let shortSupplyHours: Int64 = 48

  let status: SystemStatus
  let now: Instant

  func report(_ coverage: some Collection<Coverage>) -> [ReliabilityIssue] {
    [notifications, sound(.standard), timeSensitive, alarmKit, supply(coverage), delegate]
      .compactMap { $0 }
  }

  /// The problems that affect one item. Reported right after scheduling it.
  func warnings(_ spec: ItemSpec, _ coverage: Coverage) -> [ReliabilityIssue] {
    let levels = Set(spec.stages.map(\.level))
    let isAudible = spec.sound != .silent
    let needsAlarm = levels.contains(.alarm) && isAudible
    // An alarm of AlarmKit needs neither the sound nor the priority of a notification.
    let ringsThroughNotifications =
      levels.contains(.loud) || levels.contains(.alarm) && !coverage.usesAlarms
    let hasNotifications = levels != [.alarm] || !coverage.usesAlarms
    // The level `normal` has the sound of iOS, unless the app chooses another one.
    let needsSoundFile = spec.sound != .standard || levels.contains(where: \.rings)
    let issues = [
      hasNotifications ? notifications : nil,
      isAudible && levels != [.quiet] ? sound(spec.sound, needsFile: needsSoundFile) : nil,
      ringsThroughNotifications ? timeSensitive : nil,
      needsAlarm ? alarmKit : nil,
      supply([coverage]),
      delegate,
    ]
    return issues.compactMap { $0 }.filter { $0.status == .problem }
  }

  private var notifications: ReliabilityIssue {
    issue(
      "notifications", status.notificationsAllowed && status.notificationsVisible,
      settings: status.canAskForNotifications ? nil : "notifications"
    )
  }

  private func sound(_ sound: Sound, needsFile: Bool = true) -> ReliabilityIssue {
    if needsFile && !status.hasSoundFile(sound) {
      return issue("sound", false, settings: nil)
    }
    // Without permission for notifications iOS reports every other setting as off, too.
    return issue(
      "sound", status.soundAllowed || !status.notificationsAllowed, settings: "notifications"
    )
  }

  private var timeSensitive: ReliabilityIssue {
    // The same as for `sound`: before the permission even an existing entitlement looks missing.
    issue(
      "time-sensitive",
      status.timeSensitive == .on || !status.notificationsAllowed,
      settings: status.timeSensitive == .missing ? nil : "notifications"
    )
  }

  private var alarmKit: ReliabilityIssue? {
    switch status.alarms {
    case .unsupported: return nil
    case .allowed: return issue("alarm-kit", true, settings: "app-details")
    // `requestAlarmPermission` still works, or the app has to declare why it needs alarms.
    case .notDetermined, .notDeclared: return issue("alarm-kit", false, settings: nil)
    case .denied: return issue("alarm-kit", false, settings: "app-details")
    }
  }

  /// iOS keeps only a limited number of notifications, see `SupplyPlanner`.
  private func supply(_ coverage: some Collection<Coverage>) -> ReliabilityIssue {
    let soon = now.adding(seconds: Reliability.shortSupplyHours * 3600)
    let isShort = coverage.contains { item in
      if item.isEndless { return false }
      let endsSoon = !item.isComplete && item.lastStart.map { $0 < soon } ?? true
      return !item.hasNextTrigger || !item.hasNextChain || endsSoon
    }
    return issue("notification-supply", !isShort, settings: nil)
  }

  private var delegate: ReliabilityIssue {
    issue("notification-delegate", status.receivesReactions, settings: nil)
  }

  private func issue(_ id: String, _ ok: Bool, settings: String?) -> ReliabilityIssue {
    ReliabilityIssue(id: id, status: ok ? .ok : .problem, settings: settings)
  }
}

/// The pages that an iPhone app can open.
enum SettingsPage {
  case notifications, app

  private static let pages: [String: SettingsPage] = [
    "notifications": .notifications,
    "channel-quiet": .notifications,
    "channel-normal": .notifications,
    "channel-loud": .notifications,
    "channel-alarm": .notifications,
    "channel-backup": .notifications,
    "channel-backup-vibration": .notifications,
    "sound": .notifications,
    "exact-alarms": .app,
    "full-screen-intent": .app,
    "display-over-other-apps": .app,
    "battery-optimization": .app,
    "vendor-sleep-list": .app,
    "app-details": .app,
  ]

  init(_ target: String) throws {
    guard let page = SettingsPage.pages[target] else {
      throw SpecError(path: "target", reason: "is not a known settings page: \"\(target)\"")
    }
    self = page
  }
}
