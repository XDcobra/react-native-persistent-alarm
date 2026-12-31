import Foundation

/// The time as the engine sees it.
protocol EngineClock {
  func now() -> Instant
  func zone() -> TimeZone
}

/// Which part of iOS fires a trigger.
enum TriggerSystem: String {
  case notification
  /// AlarmKit, from iOS 26 on.
  case alarm
}

/// How the moment of a trigger is described to iOS.
enum Timing: Equatable {
  /// A local time, wherever the phone is then.
  case deviceClock(LocalDateTime)
  case zoneClock(LocalDateTime, zone: String)
  /// A moment that does not move with the time zone.
  case moment(Instant)
  case weekly(LocalTime, days: Set<Weekday>)

  fileprivate var text: String {
    switch self {
    case .deviceClock(let local): return LocalTimes.formatKey(local)
    case .zoneClock(let local, let zone): return "\(LocalTimes.formatKey(local)) \(zone)"
    case .moment(let at): return String(at.millis)
    case .weekly(let time, let days):
      return "\(LocalTimes.format(time)) \(days.sorted().map { String($0.rawValue) })"
    }
  }
}

/// Everything that a notification or an alarm shows.
struct AlertContent: Equatable {
  let id: String
  /// Nil for an alarm that repeats every week.
  let occurrence: String?
  let kind: ItemKind
  let stageIndex: Int
  let repeatIndex: Int
  let title: String
  let body: String?
  let level: Level
  let sound: Sound
  let actions: [Action]
  let snoozeMinutes: Int?
  let accent: Int?
  let buttonTexts: ButtonTexts

  init(_ spec: ItemSpec, occurrence: String?, stageIndex: Int, repeatIndex: Int, level: Level) {
    let stage = spec.stages.indices.contains(stageIndex) ? spec.stages[stageIndex] : spec.stages[0]
    id = spec.id
    self.occurrence = occurrence
    kind = spec.kind
    self.stageIndex = stageIndex
    self.repeatIndex = repeatIndex
    title = stage.title
    body = stage.body
    self.level = level
    sound = spec.sound
    actions = spec.actions
    snoozeMinutes = spec.snoozeMinutes
    accent = spec.theme?.accent
    buttonTexts = spec.buttonTexts
  }

  /// Everything that makes a difference on the screen.
  fileprivate var parts: [String] {
    let soundName: String
    switch sound {
    case .standard: soundName = "default"
    case .silent: soundName = "silent"
    case .custom(let name): soundName = "file \(name)"
    }
    let buttons = actions.flatMap { [$0.id, $0.title, "\($0.completes)", "\($0.opensApp)"] }
    return [
      id, occurrence ?? "", kind.rawValue, "\(stageIndex).\(repeatIndex)", title, body ?? "",
      level.rawValue, soundName, snoozeMinutes.map(String.init) ?? "",
      accent.map(String.init) ?? "", buttonTexts.stop ?? "", buttonTexts.snooze ?? "",
    ] + buttons
  }
}

/// Something that iOS has to fire later on.
struct Trigger: Equatable {
  /// Marks everything that belongs to the library among the notifications of the app.
  static let identifierPrefix = "persistent-alarm|"

  let system: TriggerSystem
  /// Counts the repeats of an alarm that rings through notifications. 0 is the alarm itself.
  let nudge: Int
  /// For a weekly alarm the time from which on it counts.
  let at: Instant
  let timing: Timing
  let content: AlertContent

  /// Stays the same when only the time or the text changes, so the new version replaces the old one.
  var name: String {
    let step = "\(content.stageIndex).\(content.repeatIndex).\(nudge)"
    return "\(Trigger.identifierPrefix)\(content.id)|\(content.occurrence ?? "weekly")|\(step)"
  }

  /// Changes with everything that iOS was told about this trigger.
  var fingerprint: String {
    let parts = [timing.text] + content.parts
    // The separator cannot be part of a text that comes from the keyboard.
    return String(StableHash.of(parts.joined(separator: "\u{1F}")), radix: 16)
  }

  /// AlarmKit does not tell what it has stored, so its identifier covers the content as well.
  var identifier: String {
    system == .notification ? name : AlarmIdentifier.make(name + fingerprint)
  }
}

/// AlarmKit only accepts UUIDs. The first digits mark the alarms of the library.
enum AlarmIdentifier {
  private static let prefix = "50414C4D-"

  static func make(_ text: String) -> String {
    let digits = [text, text + "|"].map { part -> String in
      let hash = String(StableHash.of(part), radix: 16, uppercase: true)
      return String(repeating: "0", count: 16 - hash.count) + hash
    }.joined()
    let groups = [(0, 4), (4, 4), (8, 4), (12, 12)].map { start, length -> Substring in
      digits.dropFirst(start).prefix(length)
    }
    return prefix + groups.joined(separator: "-")
  }

  static func isOwn(_ identifier: String) -> Bool { identifier.uppercased().hasPrefix(prefix) }
}

/// FNV-1a. Swift's own hash values change with every start of the process.
enum StableHash {
  static func of(_ text: String) -> UInt64 {
    text.utf8.reduce(0xcbf2_9ce4_8422_2325) { ($0 ^ UInt64($1)) &* 0x100_0000_01b3 }
  }
}

struct PendingNotifications {
  /// Fingerprints of the notifications of this library by identifier.
  var own: [String: String] = [:]
  /// How many the app has planned itself.
  var foreignCount = 0
}

struct ShownNotification: Equatable {
  let identifier: String
  let id: String
  let occurrence: String
  let shownAt: Instant
}

/// The notifications of iOS. All calls wait for the answer of the system and throw when none comes.
/// An empty list instead would look as if everything had been shown.
protocol NotificationSystem: AnyObject {
  /// Whether the user allows notifications.
  func isAllowed() throws -> Bool

  /// Called with everything that may be shown soon, before it is planned.
  func prepareActions(for contents: [AlertContent]) throws

  func pending() throws -> PendingNotifications

  /// Plans a notification or replaces the one with the same identifier.
  func add(_ trigger: Trigger) throws

  func removePending(_ identifiers: [String])

  /// Shows a notification right away. `missed` tells about an alarm that did not ring.
  func show(_ content: AlertContent, plannedAt: Instant, silent: Bool, missed: Bool) throws

  func shown() throws -> [ShownNotification]

  func removeShown(_ identifiers: [String])
}

enum AlarmAccess {
  /// Before iOS 26, and for an iPhone app on a Mac.
  case unsupported
  /// The app has no `NSAlarmKitUsageDescription`. iOS then refuses every alarm.
  case notDeclared
  case notDetermined
  case denied
  case allowed
}

/// AlarmKit says that no more alarms fit.
struct AlarmLimitReached: Error {}

/// The alarms of iOS 26 and newer. All calls wait for the answer of the system and throw when none
/// comes.
protocol AlarmSystem: AnyObject {
  func access() -> AlarmAccess

  /// Identifiers of the alarms of this library that iOS still knows, and whether they ring.
  func alarms() throws -> [String: Bool]

  /// Throws `AlarmLimitReached` when no more alarms fit.
  func add(_ trigger: Trigger) throws

  func remove(_ identifier: String)

  /// Ends the ringing. A weekly alarm stays planned.
  func stop(_ identifier: String)
}
