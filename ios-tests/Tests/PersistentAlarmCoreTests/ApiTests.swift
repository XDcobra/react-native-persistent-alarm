import XCTest

@testable import PersistentAlarmCore

/// The JSON that JavaScript sends and receives, the same as on Android.
final class ApiTests: XCTestCase {
  private var h: Harness!
  private var status = SystemStatus()
  private var api: LibraryApi!

  private let alarm = """
    {"id":"wake-up","title":"Wake up","snoozeMinutes":5,
     "schedule":{"type":"dates","time":"08:00","dates":["2090-01-01","2090-01-03"]}}
    """
  private let plants = """
    {"id":"plants","schedule":{"type":"weekly","time":"08:00","days":["mon"]},
     "stages":[{"afterMinutes":0,"title":"Water the plants","level":"quiet"}],
     "actions":[{"id":"done","title":"Done","completes":true}]}
    """

  override func setUpWithError() throws {
    h = try Harness()
    status = SystemStatus()
    h.phone.alarmAccess = .allowed
    api = LibraryApi(engine: h.engine, clock: h.phone) { [unowned self] in status }
  }

  private func object(_ text: String) -> [String: Any] {
    try! JSONSerialization.jsonObject(with: Data(text.utf8)) as! [String: Any]
  }

  private func list(_ text: String) -> [[String: Any]] {
    try! JSONSerialization.jsonObject(with: Data(text.utf8)) as! [[String: Any]]
  }

  private func warnings(_ result: [String: Any]) -> [String] {
    (result["warnings"] as! [[String: Any]]).map { $0["id"] as! String }
  }

  private func code<T>(_ call: @autoclosure () throws -> T) -> String? {
    do {
      _ = try call()
      return nil
    } catch {
      return ApiError(error).code
    }
  }

  func testTheResultOfAnAlarmSaysWhatToExpect() throws {
    let result = object(try api.scheduleAlarm(alarm))
    XCTAssertEqual(result["id"] as? String, "wake-up")
    XCTAssertEqual(result["precision"] as? String, "exact")
    XCTAssertEqual(result["breaksThroughSilent"] as? Bool, true)
    XCTAssertEqual(result["scheduledUntil"] as? String, "2090-01-03T08:00")
    XCTAssertEqual(result["nextOccurrence"] as? String, "2090-01-01T08:00")
    XCTAssertEqual(result["nextTriggerAt"] as? Int64, instant("2090-01-01T08:00").millis)
    XCTAssertEqual(warnings(result), [])
  }

  func testWithoutAlarmKitTheResultDoesNotPromiseAnything() throws {
    h.phone.alarmAccess = .denied
    status.alarms = .denied
    status.timeSensitive = .missing
    let result = object(try api.scheduleAlarm(alarm))
    XCTAssertEqual(result["breaksThroughSilent"] as? Bool, false)
    XCTAssertEqual(warnings(result), ["time-sensitive", "alarm-kit"])
  }

  func testWhereAlarmKitDoesNotExistItIsNoProblem() throws {
    h.phone.alarmAccess = .unsupported
    status.alarms = .unsupported
    let result = object(try api.scheduleAlarm(alarm))
    XCTAssertEqual(result["breaksThroughSilent"] as? Bool, false)
    XCTAssertEqual(warnings(result), [])
  }

  func testAWeeklyReminderSaysHowFarTheSupplyReaches() throws {
    let result = object(try api.scheduleReminder(plants))
    XCTAssertEqual(result["breaksThroughSilent"] as? Bool, false)
    XCTAssertEqual(result["scheduledUntil"] as? String, "2028-02-14T08:00")
    let weekly = """
      {"id":"early","title":"Wake up","schedule":{"type":"weekly","time":"06:00","days":["mon"]}}
      """
    XCTAssertTrue(object(try api.scheduleAlarm(weekly))["scheduledUntil"] is NSNull)
  }

  func testPlannedItemsComeBackWithTheirOptions() throws {
    _ = try api.scheduleAlarm(alarm)
    _ = try api.scheduleReminder(plants)
    let items = list(try api.getScheduled())
    XCTAssertEqual(items.map { $0["id"] as? String }, ["plants", "wake-up"])
    XCTAssertEqual(items[0]["type"] as? String, "reminder")
    XCTAssertEqual(items[0]["nextLevel"] as? String, "quiet")
    XCTAssertTrue(items[0]["openOccurrence"] is NSNull)
    let options = items[0]["options"] as! [String: Any]
    XCTAssertEqual((options["stages"] as! [[String: Any]])[0]["title"] as? String, "Water the plants")
  }

  func testEventsAreDeliveredUntilTheyAreAcknowledged() throws {
    _ = try api.scheduleAlarm(alarm)
    try h.engine.complete("wake-up", "2090-01-01T08:00", source: .app)
    let events = list(try api.getEvents(limit: 100))
    XCTAssertEqual(events.map { $0["type"] as? String }, ["completed"])
    XCTAssertEqual(events[0]["source"] as? String, "app")
    try api.acknowledgeEvents(Json.text([events[0]["eventId"]!]))
    XCTAssertEqual(try api.getEvents(limit: 100), "[]")
  }

  func testErrorsHaveStableCodes() {
    XCTAssertEqual(code(try api.scheduleAlarm("{}")), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.scheduleAlarm("nonsense")), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.acknowledgeEvents("nonsense")), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.snooze("wake-up", minutes: 1.5)), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.snooze("wake-up", minutes: .nan)), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.snooze("wake-up", minutes: 5)), "E_UNKNOWN_ID")
    XCTAssertEqual(code(try SettingsPage("nowhere")), "E_INVALID_ARGUMENT")
    XCTAssertNil(code(try SettingsPage("exact-alarms")))
    let past = alarm.replacingOccurrences(of: "2090", with: "2020")
    XCTAssertEqual(code(try api.scheduleAlarm(past)), "E_NO_FUTURE_OCCURRENCE")
    h.phone.addError = FakePhone.Refused()
    XCTAssertEqual(code(try api.scheduleReminder(plants)), "E_INTERNAL")
  }

  func testATestIsPlannedWithinTheRequestedTime() throws {
    let result = object(try api.runTest(#"{"inSeconds":10,"level":"quiet"}"#))
    XCTAssertEqual(result["id"] as? String, "__test")
    let wait = result["nextTriggerAt"] as! Int64 - h.phone.time.millis
    XCTAssertTrue(9_000...11_500 ~= wait, "\(wait)")
    XCTAssertEqual(code(try api.runTest(#"{"inSeconds":10,"level":"x"}"#)), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.runTest(#"{"inSeconds":0,"level":"quiet"}"#)), "E_INVALID_ARGUMENT")
    XCTAssertEqual(code(try api.runTest("[]")), "E_INVALID_ARGUMENT")
  }

  func testATestHasTheTextsOfThePhoneOrThoseOfTheApp() throws {
    let texts = TestTexts(title: "Prueba", body: "Así suena", action: "Listo")
    api = LibraryApi(engine: h.engine, clock: h.phone, texts: texts) { [unowned self] in status }
    _ = try api.runTest(#"{"inSeconds":10,"level":"alarm"}"#)
    XCTAssertEqual(try h.engine.items()[0].spec.stages[0].title, "Prueba")
    XCTAssertEqual(try h.engine.items()[0].spec.stages[0].body, "Así suena")
    XCTAssertEqual(try h.engine.items()[0].spec.actions[0].title, "Listo")
    let own = #"{"inSeconds":10,"level":"alarm","title":"Probe","doneText":"Ok"}"#
    _ = try api.runTest(own)
    let alarms = h.phone.scheduledAlarms.values.map(\.content)
    XCTAssertEqual(alarms.map(\.title), ["Probe"])
    XCTAssertEqual(alarms.map { $0.actions[0].title }, ["Ok"])
    // AlarmKit cannot be silent, so a silent test uses notifications.
    _ = try api.runTest(own.replacingOccurrences(of: "}", with: #","sound":"silent"}"#))
    XCTAssertEqual(h.phone.scheduledAlarms, [:])
    XCTAssertEqual(Set(h.phone.planned.values.map(\.content.title)), ["Probe"])
    XCTAssertTrue(h.phone.planned.values.allSatisfy { $0.content.sound == .silent })
  }

  func testCancelEndsATestWhetherItRingsOrIsPlanned() throws {
    let test = #"{"inSeconds":10,"level":"alarm"}"#
    for access in [AlarmAccess.allowed, .denied] {
      h.phone.alarmAccess = access
      // Two minutes in, a test without AlarmKit is visible and has repeats that are still to come.
      _ = try api.runTest(test)
      h.phone.pass(until: h.phone.time.adding(minutes: 2))
      XCTAssertEqual(h.phone.ringing.isEmpty, access == .denied)
      XCTAssertEqual(h.phone.visible.isEmpty, access == .allowed)
      XCTAssertEqual(h.phone.planned.isEmpty, access == .allowed)
      try h.engine.cancel("__test")
      XCTAssertEqual(h.phone.ringing, [])
      XCTAssertEqual(h.phone.scheduledAlarms, [:])
      XCTAssertEqual(h.phone.visible, [])
      XCTAssertEqual(h.phone.planned, [:])

      _ = try api.runTest(test)
      try h.engine.cancel("__test")
      let shows = h.phone.shows.count
      h.phone.pass(until: h.phone.time.adding(minutes: 10))
      XCTAssertEqual(h.phone.ringing, [])
      XCTAssertEqual(h.phone.shows.count, shows)
    }
  }

  func testTheReportListsOnlyWhatExistsOnIOS() throws {
    let ids = list(try api.getReliability()).map { $0["id"] as! String }
    XCTAssertEqual(
      ids,
      [
        "notifications", "sound", "time-sensitive", "alarm-kit", "notification-supply",
        "notification-delegate",
      ]
    )
    status.alarms = .unsupported
    XCTAssertFalse(list(try api.getReliability()).contains { $0["id"] as? String == "alarm-kit" })
  }

  func testProblemsAreReported() throws {
    status.notificationsAllowed = false
    // This is what iOS answers before the permission. Only the permission is worth reporting.
    status.soundAllowed = false
    status.timeSensitive = .missing
    status.receivesReactions = false
    let report = list(try api.getReliability())
    let problems = report.filter { $0["status"] as? String == "problem" }
    XCTAssertEqual(
      problems.map { $0["id"] as? String }, ["notifications", "notification-delegate"]
    )
    XCTAssertEqual(problems[0]["settings"] as? String, "notifications")
  }

  func testBeforeTheFirstQuestionNoSettingsPageHelps() throws {
    status.notificationsAllowed = false
    status.canAskForNotifications = true
    let issue = list(try api.getReliability())[0]
    XCTAssertEqual(issue["id"] as? String, "notifications")
    XCTAssertEqual(issue["status"] as? String, "problem")
    XCTAssertNil(issue["settings"])
  }

  func testNotificationsThatNobodySeesAreAProblem() throws {
    status.notificationsVisible = false
    let problems = list(try api.getReliability()).filter { $0["status"] as? String == "problem" }
    XCTAssertEqual(problems.map { $0["id"] as? String }, ["notifications"])
    XCTAssertEqual(problems[0]["settings"] as? String, "notifications")
  }

  func testAMissingSoundFileIsAWarning() throws {
    status.hasSoundFile = { $0 == .custom("chime") }
    let missing = alarm.replacingOccurrences(of: "\"snooze", with: "\"sound\":\"gong\",\"snooze")
    XCTAssertEqual(warnings(object(try api.scheduleAlarm(missing))), ["sound"])
    let known = missing.replacingOccurrences(of: "gong", with: "chime")
    XCTAssertEqual(warnings(object(try api.scheduleAlarm(known))), [])
  }

  func testAMissingToneIsAProblemOnlyWhereItIsUsed() throws {
    status.hasSoundFile = { $0 != .standard }
    let sound = list(try api.getReliability()).first { $0["id"] as? String == "sound" }
    XCTAssertEqual(sound?["status"] as? String, "problem")
    XCTAssertNil(sound?["settings"])
    XCTAssertEqual(warnings(object(try api.scheduleAlarm(alarm))), ["sound"])
    let own = alarm.replacingOccurrences(of: "\"snooze", with: "\"sound\":\"chime\",\"snooze")
    XCTAssertEqual(warnings(object(try api.scheduleAlarm(own))), [])
    for (level, expected) in [("quiet", []), ("normal", []), ("loud", ["sound"])] {
      let reminder = plants.replacingOccurrences(of: "quiet", with: level)
      XCTAssertEqual(warnings(object(try api.scheduleReminder(reminder))), expected, level)
    }
  }

  func testAShortSupplyIsAWarning() throws {
    let busy = """
      {"id":"plants","schedule":{"type":"weekly","time":"08:00","days":["tue"]},"actions":[],
       "stages":[{"afterMinutes":0,"title":"x","level":"quiet",
                  "repeatEveryMinutes":1,"repeatCount":100}]}
      """
    XCTAssertEqual(warnings(object(try api.scheduleReminder(busy))), ["notification-supply"])
  }
}
