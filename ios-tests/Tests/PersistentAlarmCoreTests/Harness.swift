import Foundation
import XCTest

@testable import PersistentAlarmCore

let berlin = TimeZone(identifier: "Europe/Berlin")!
let newYork = TimeZone(identifier: "America/New_York")!
let tokyo = TimeZone(identifier: "Asia/Tokyo")!
let utc = TimeZone(secondsFromGMT: 0)!

func local(_ text: String) -> LocalDateTime { LocalTimes.parseKey(text)! }

func instant(_ text: String, _ zone: TimeZone = berlin) -> Instant {
  OccurrenceCalculator.resolve(local(text), zone)
}

let everyDay = Set(Weekday.allCases)
let daily = Schedule.weekly(time: LocalTime(hour: 8, minute: 0)!, days: everyDay)
let today = "2026-12-22T08:00"
let tomorrow = "2026-12-23T08:00"

func reminder(
  _ id: String = "plants",
  schedule: Schedule = daily,
  stages: [Stage] = [
    Stage(afterMinutes: 0, title: "Water the plants", level: .quiet),
    Stage(afterMinutes: 30, title: "Water the plants", level: .normal),
    Stage(afterMinutes: 60, title: "Water the plants", level: .loud),
    Stage(afterMinutes: 90, title: "Water the plants", level: .alarm),
  ],
  timeZone: TimeZonePolicy = .followDevice,
  snoozeMinutes: Int? = 10
) -> ItemSpec {
  ItemSpec(
    id: id,
    kind: .reminder,
    schedule: schedule,
    timeZone: timeZone,
    stages: stages,
    actions: [
      Action(id: "done", title: "Done", completes: true),
      Action(id: "later", title: "Remind me later"),
    ],
    snoozeMinutes: snoozeMinutes
  )
}

/// A reminder with one quiet stage.
func simple(_ id: String = "plants", schedule: Schedule = daily) -> ItemSpec {
  reminder(
    id,
    schedule: schedule,
    stages: [Stage(afterMinutes: 0, title: "Water the plants", level: .quiet)]
  )
}

func alarm(_ id: String = "wake-up", schedule: Schedule = daily) -> ItemSpec {
  ItemSpec(
    id: id,
    kind: .alarm,
    schedule: schedule,
    stages: [Stage(afterMinutes: 0, title: "Wake up", level: .alarm)],
    actions: [Action(id: "up", title: "I am up", completes: true)],
    snoozeMinutes: 10
  )
}

/// The real engine and the real database on a phone made for tests.
final class Harness {
  let phone: FakePhone
  let folder: URL
  private(set) var store: AlarmStore
  private(set) var engine: AlarmEngine
  private(set) var live: [AlarmEvent] = []

  init(at time: String = "2026-12-22T07:00", _ zone: TimeZone = berlin) throws {
    phone = FakePhone(instant(time, zone), zone)
    folder = FileManager.default.temporaryDirectory
      .appendingPathComponent("persistent-alarm-\(UUID().uuidString)")
    store = AlarmStore(try Database.open(in: folder).database)
    engine = AlarmEngine(
      store: store, notifications: phone, alarms: phone, clock: phone, onEvents: { _ in }
    )
    try restart()
  }

  deinit {
    try? FileManager.default.removeItem(at: folder)
  }

  /// Ends the process at the current step. What the code still does afterwards has no effect.
  func crash() {
    phone.isDead = true
    try? FileManager.default.copyItem(at: file, to: lastState)
  }

  private var file: URL { folder.appendingPathComponent("persistent-alarm.db") }
  private var lastState: URL { folder.appendingPathComponent("last-state.db") }

  /// The process ended and a new one starts. Only the database and iOS remember something.
  func restart() throws {
    if FileManager.default.fileExists(atPath: lastState.path) {
      _ = try FileManager.default.replaceItemAt(file, withItemAt: lastState)
    }
    phone.isDead = false
    phone.beforeChange = { _ in }
    phone.afterRemove = {}
    store = AlarmStore(try Database.open(in: folder).database)
    engine = AlarmEngine(store: store, notifications: phone, alarms: phone, clock: phone) {
      [weak self] events in self?.live += events
    }
    try engine.process()
  }

  /// Lets time pass with the app closed.
  func pass(until time: String) {
    phone.pass(until: instant(time, phone.timeZone))
  }

  /// Lets time pass with the app closed and then opens it.
  func open(at time: String) throws {
    pass(until: time)
    try restart()
  }

  /// Lets time pass while the app is open. iOS then tells the library about every notification.
  func run(until time: String) throws {
    let end = instant(time, phone.timeZone)
    while let next = phone.planned.values.map(phone.due).min(), next <= end {
      phone.pass(until: next)
      try engine.process()
    }
    phone.pass(until: end)
    try engine.process()
  }

  /// The user taps something on the newest visible notification of the item.
  func seen(_ id: String = "plants") -> SeenTrigger {
    let shown = phone.visible.last { $0.content.id == id }!
    return SeenTrigger(
      id: id, occurrence: shown.content.occurrence!, at: shown.at, system: .notification
    )
  }

  func events() throws -> [[String: Any]] {
    try engine.events(limit: 1000).map {
      try JSONSerialization.jsonObject(with: Data($0.json.utf8)) as! [String: Any]
    }
  }

  func types() throws -> [String] { try events().map { $0["type"] as! String } }

  func count(_ type: String) throws -> Int { try types().filter { $0 == type }.count }

  func reasons() throws -> [String] { try events().compactMap { $0["reason"] as? String } }

  func open(_ id: String = "plants") throws -> OccurrenceState? { try state(id)?.open }

  func state(_ id: String) throws -> ItemState? {
    try engine.items().first { $0.spec.id == id }?.state
  }

  /// The planned notifications of an occurrence in order, as minutes after its start.
  func minutes(of occurrence: String, _ id: String = "plants") -> [Int] {
    let start = instant(occurrence, phone.timeZone)
    return phone.planned.values
      .filter { $0.content.id == id && $0.content.occurrence == occurrence }
      .map { Int(($0.at.millis - start.millis) / 60_000) }
      .sorted()
  }

  func plannedOccurrences(_ id: String = "plants") -> [String] {
    Set(phone.planned.values.filter { $0.content.id == id }.compactMap(\.content.occurrence))
      .sorted()
  }
}

func XCTAssertThrows<T>(
  _ code: EngineError.Code,
  _ block: @autoclosure () throws -> T,
  file: StaticString = #filePath,
  line: UInt = #line
) {
  XCTAssertThrowsError(try block(), file: file, line: line) {
    XCTAssertEqual(($0 as? EngineError)?.code, code, file: file, line: line)
  }
}
