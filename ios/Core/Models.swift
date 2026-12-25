import Foundation

/// When an item takes place, always in local wall clock time.
enum Schedule: Equatable {
  case once(LocalDateTime)
  case weekly(time: LocalTime, days: Set<Weekday>)
  /// The dates are sorted and free of duplicates.
  case dates(time: LocalTime, dates: [LocalDate])
}

/// Which time zone turns the local time of a schedule into an instant.
enum TimeZonePolicy: Equatable {
  case followDevice
  /// `name` is what the app asked for. Foundation renames some zones, for example `UTC` to `GMT`.
  case fixed(name: String, zone: TimeZone)

  func zone(device: TimeZone) -> TimeZone {
    switch self {
    case .followDevice: return device
    case .fixed(_, let zone): return zone
    }
  }
}

enum Level: String, CaseIterable, Comparable {
  case quiet, normal, loud, alarm

  /// Levels that are meant to be heard from the next room.
  var rings: Bool { self >= .loud }

  static func < (left: Level, right: Level) -> Bool {
    allCases.firstIndex(of: left)! < allCases.firstIndex(of: right)!
  }
}

/// Only Android can control this. iOS keeps the value, so both platforms report the same options.
enum LockScreen: String, CaseIterable {
  case full
  case titleOnly = "title-only"
  case hidden
}

enum Sound: Equatable {
  case standard
  case silent
  /// Name of a file in the app bundle, with or without its extension.
  case custom(String)
}

/// Colors as `0xRRGGBB`.
struct Theme: Equatable {
  let background: Int
  let text: Int
  let accent: Int
}

/// Texts of the buttons that the library adds. Nil means the text in the language of the phone.
struct ButtonTexts: Equatable {
  var stop: String?
  var snooze: String?
  /// Only Android has this button.
  var later: String?
}

/// Only Android can control this. iOS keeps the values, so both platforms report the same options.
struct RingScreen: Equatable {
  var slideToStop = false
  var actionsAfterStop = false
  var stoppedText: String?
}

struct Action: Equatable {
  let id: String
  let title: String
  /// Ends the chain of this occurrence. Nothing else does.
  var completes = false
  var opensApp = false
}

struct Stage: Equatable {
  let afterMinutes: Int
  let title: String
  var body: String?
  let level: Level
  var repeatEveryMinutes: Int?
  var repeatCount: Int?
}

enum ItemKind: String {
  case alarm, reminder
}

struct ItemSpec: Equatable {
  let id: String
  let kind: ItemKind
  var schedule: Schedule
  var timeZone = TimeZonePolicy.followDevice
  /// An alarm is a chain with a single stage that rings at the planned time.
  var stages: [Stage]
  var actions: [Action] = []
  var sound = Sound.standard
  var vibrate = true
  var snoozeMinutes: Int?
  var lockScreen = LockScreen.full
  var theme: Theme?
  var buttonTexts = ButtonTexts()
  var ringScreen = RingScreen()
}
