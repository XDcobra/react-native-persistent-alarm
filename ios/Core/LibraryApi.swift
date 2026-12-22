import Foundation

/// How an error reaches JavaScript.
struct ApiError: Error, Equatable {
  let code: String
  let message: String

  init(code: String, message: String) {
    self.code = code
    self.message = message
  }

  init(_ error: Error) {
    switch error {
    case let error as ApiError: self = error
    case let error as SpecError: self.init(code: "E_INVALID_ARGUMENT", message: error.message)
    case let error as EngineError: self.init(code: error.code.rawValue, message: error.message)
    default: self.init(code: "E_INTERNAL", message: "\(error)")
    }
  }
}

/// The texts of the test run. The app can translate them.
struct TestTexts {
  var title = "Test"
  var body = "This is how it looks and sounds."
  var action = "Done"
}

/// The functions of the library with JSON as input and output, the same as on Android.
final class LibraryApi {
  static let testId = SpecLimits.reservedIdPrefix + "test"
  private static let maxEvents = 500
  private static let maxTestSeconds = 3600

  private let engine: AlarmEngine
  private let clock: EngineClock
  private let texts: TestTexts
  private let status: () throws -> SystemStatus

  init(
    engine: AlarmEngine,
    clock: EngineClock,
    texts: TestTexts = TestTexts(),
    status: @escaping () throws -> SystemStatus
  ) {
    self.engine = engine
    self.clock = clock
    self.texts = texts
    self.status = status
  }

  func scheduleAlarm(_ options: String) throws -> String {
    try schedule(try SpecParser().parse(.alarm, options))
  }

  func scheduleReminder(_ options: String) throws -> String {
    try schedule(try SpecParser().parse(.reminder, options))
  }

  func snooze(_ id: String, minutes: Double) throws {
    guard let whole = Int(exactly: minutes), 1...SpecLimits.maxSnoozeMinutes ~= whole else {
      throw SpecError(
        path: "minutes",
        reason: "must be a whole number between 1 and \(SpecLimits.maxSnoozeMinutes)"
      )
    }
    try engine.snooze(id, minutes: whole, source: .app)
  }

  func getScheduled() throws -> String {
    let items = try engine.items().map { (item: $0, next: engine.next($0)) }
    return Json.text(
      items.filter { $0.next != nil || $0.item.state.open != nil }.map { describe($0, next: $1) }
    )
  }

  func getEvents(limit: Double) throws -> String {
    let limit = Int(max(1, min(Double(LibraryApi.maxEvents), limit.isNaN ? 1 : limit)))
    return "[" + (try engine.events(limit: limit).map(\.json).joined(separator: ",")) + "]"
  }

  func acknowledgeEvents(_ eventIds: String) throws {
    guard let ids = try? JSONSerialization.jsonObject(with: Data(eventIds.utf8)) as? [String] else {
      throw SpecError(path: "", reason: "must be a JSON list of event ids")
    }
    try engine.acknowledge(ids)
  }

  func getReliability() throws -> String {
    let coverage = try engine.process().coverage
    let report = Reliability(status: try status(), now: clock.now()).report(coverage.values)
    return Json.text(report.map(\.json))
  }

  func runTest(_ options: String) throws -> String {
    let parsed = try? JSONSerialization.jsonObject(with: Data(options.utf8))
    guard let json = parsed as? [String: Any] else {
      throw SpecError(path: "", reason: "must be a JSON object")
    }
    guard
      let seconds = (json["inSeconds"] as? Double).flatMap({ Int(exactly: $0) }),
      1...LibraryApi.maxTestSeconds ~= seconds
    else {
      throw SpecError(
        path: "inSeconds",
        reason: "must be a whole number between 1 and \(LibraryApi.maxTestSeconds)"
      )
    }
    guard let level = (json["level"] as? String).flatMap(Level.init) else {
      let names = Level.allCases.map(\.rawValue).joined(separator: ", ")
      throw SpecError(path: "level", reason: "must be one of \(names)")
    }
    return try schedule(testSpec(seconds: seconds, level: level))
  }

  /// The test uses UTC, so it also works in an hour that happens twice.
  private func testSpec(seconds: Int, level: Level) -> ItemSpec {
    let utc = TimeZone(secondsFromGMT: 0)!
    let at = Instant(seconds: clock.now().seconds).adding(seconds: Int64(seconds) + 1)
    return ItemSpec(
      id: LibraryApi.testId,
      kind: .reminder,
      schedule: .once(OccurrenceCalculator.local(at, utc)),
      timeZone: .fixed(name: "UTC", zone: utc),
      stages: [Stage(afterMinutes: 0, title: texts.title, body: texts.body, level: level)],
      actions: [Action(id: "done", title: texts.action, completes: true)]
    )
  }

  private func schedule(_ spec: ItemSpec) throws -> String {
    let outcome = try engine.schedule(spec)
    if let failure = outcome.failure {
      throw ApiError(code: "E_INTERNAL", message: "iOS refused the alarm: \(failure)")
    }
    return Json.text(try describe(outcome))
  }

  private func describe(_ outcome: ScheduleOutcome) throws -> [String: Any] {
    let coverage = outcome.coverage
    let end = OccurrenceCalculator.last(outcome.spec.schedule).map { LocalTimes.formatKey($0) }
    // Null means that it goes on for ever. That is only true without the help of the app.
    let until = coverage.isEndless ? nil : coverage.isComplete ? end : coverage.lastOccurrence
    let warnings = Reliability(status: try status(), now: clock.now()).warnings(outcome.spec, coverage)
    return [
      "id": outcome.spec.id,
      // Notifications and alarms of iOS are always on time.
      "precision": "exact",
      "breaksThroughSilent": coverage.usesAlarms,
      "scheduledUntil": until ?? NSNull(),
      "nextOccurrence": outcome.next?.key ?? NSNull(),
      "nextTriggerAt": outcome.next?.at.millis ?? NSNull(),
      "warnings": warnings.map(\.json),
    ]
  }

  private func describe(_ item: StoredItem, next: PlannedTrigger?) -> [String: Any] {
    let open = item.state.open
    return [
      "id": item.spec.id,
      "type": item.spec.kind.rawValue,
      "nextOccurrence": next?.key ?? NSNull(),
      "nextTriggerAt": next?.at.millis ?? NSNull(),
      "nextLevel": next?.level.rawValue ?? NSNull(),
      "precision": "exact",
      "openOccurrence": open?.key ?? NSNull(),
      "snoozedUntil": open?.snoozedUntil?.millis ?? NSNull(),
      "options": SpecWriter.write(item.spec),
    ]
  }
}
