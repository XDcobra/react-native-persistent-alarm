import XCTest

@testable import PersistentAlarmCore

/// What the user did counts, even when iOS does not answer.
final class NoAnswerTests: XCTestCase {
  private var h: Harness!
  private var engine: AlarmEngine { h.engine }
  private var phone: FakePhone { h.phone }

  override func setUpWithError() throws { h = try Harness() }

  private func timesOut<T>(_ call: @autoclosure () throws -> T, line: UInt = #line) {
    XCTAssertThrowsError(try call(), line: line) {
      XCTAssertTrue($0 is SystemTimeout, "\($0)", line: line)
    }
  }

  private func tapDone(_ occurrence: String = today) throws {
    try engine.act(
      "plants", occurrence, actionId: "done", completesHint: true, source: .notification,
      seen: h.seen()
    )
  }

  private func events() throws -> [String] {
    try h.events().map {
      let at = LocalTimes.formatKey(
        OccurrenceCalculator.local(Instant(millis: $0["at"] as! Int64), berlin)
      )
      return "\($0["type"]!) \($0["occurrence"] as? String ?? "-") at \(at)"
    }
  }

  func testACompletionIsStoredAndReported() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    phone.isSilent = true
    timesOut(try engine.complete("plants", today, source: .app))
    XCTAssertEqual(h.live.map(\.type), [.completed])
    XCTAssertEqual(try h.state("plants")?.occurrences[today]?.status, .completed)
    // Repeating it changes nothing, but the phone is still not up to date.
    timesOut(try engine.complete("plants", today, source: .app))
    XCTAssertEqual(h.live.count, 1)
  }

  func testTheNotificationsGoAsSoonAsIosAnswers() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    phone.isSilent = true
    timesOut(try engine.complete("plants", today, source: .app))
    XCTAssertFalse(h.minutes(of: today).isEmpty)
    // Nothing of the library has to run for that.
    phone.isSilent = false
    XCTAssertEqual(h.minutes(of: today), [])
    try engine.process()
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(h.minutes(of: tomorrow).count, 8)
  }

  func testLookingAgainLaterLeavesTheCompletionAlone() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:35")
    phone.isSilent = true
    timesOut(try engine.complete("plants", today, source: .app))
    phone.isSilent = false
    try h.open(at: "2026-12-22T10:00")
    try engine.process()
    XCTAssertEqual(try events(), ["completed \(today) at 2026-12-22T08:35"])
    XCTAssertEqual(try h.state("plants")?.occurrences[today]?.status, .completed)
    XCTAssertNil(try h.open())
    XCTAssertEqual(phone.shows.count, 2)
    XCTAssertEqual(h.plannedOccurrences().first, tomorrow)
  }

  func testTheDaysBeforeAreStillRecordedLater() throws {
    _ = try engine.schedule(simple())
    h.pass(until: "2026-12-23T08:05")
    phone.isSilent = true
    timesOut(try engine.complete("plants", tomorrow, source: .app))
    phone.isSilent = false
    try h.restart()
    XCTAssertEqual(
      try events(),
      [
        "completed \(tomorrow) at 2026-12-23T08:05",
        "fired \(today) at \(today)",
        "expired \(today) at \(tomorrow)",
      ]
    )
    XCTAssertEqual(try h.state("plants")?.occurrences[tomorrow]?.status, .completed)
  }

  func testACompletionAheadOfTimeStaysQuiet() throws {
    _ = try engine.schedule(reminder())
    phone.isSilent = true
    timesOut(try engine.complete("plants", today, source: .app))
    phone.isSilent = false
    try h.open(at: "2026-12-22T12:00")
    XCTAssertEqual(try h.types(), ["completed"])
    XCTAssertEqual(phone.shows, [])
  }

  func testTheButtonOfANotificationIsStoredAndReported() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    phone.isSilent = true
    timesOut(try tapDone())
    XCTAssertEqual(h.live.map(\.type), [.completed])
    XCTAssertEqual(h.live.map(\.source), [.notification])
    XCTAssertEqual(h.live.map(\.actionId), ["done"])
    phone.isSilent = false
    try engine.process()
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(try h.types(), ["completed"])
  }

  func testAnActionThatCompletesNothingWaitsForAnAnswer() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    let before = h.minutes(of: today)
    phone.isSilent = true
    timesOut(
      try engine.act(
        "plants", today, actionId: "later", completesHint: true, source: .notification,
        seen: h.seen()
      )
    )
    XCTAssertEqual(h.live, [])
    phone.isSilent = false
    XCTAssertEqual(h.minutes(of: today), before)
  }

  func testTakingACompletionBackIsStoredAndPlannedLater() throws {
    _ = try engine.schedule(reminder())
    let later = Schedule.weekly(time: LocalTime(hour: 8, minute: 7)!, days: everyDay)
    _ = try engine.schedule(simple("cat", schedule: later))
    try h.open(at: "2026-12-22T08:05")
    try engine.complete("plants", today, source: .app)
    // The notification of the cat is a reason to ask iOS first.
    h.pass(until: "2026-12-22T08:10")
    phone.isSilent = true
    timesOut(try engine.undoComplete("plants", today))
    XCTAssertEqual(h.live.map(\.type), [.fired, .completed, .reopened])
    XCTAssertEqual(try h.open()?.key, today)
    phone.isSilent = false
    try engine.process()
    XCTAssertEqual(h.minutes(of: today).first, 30)
    XCTAssertEqual(phone.shows.count, 2)
    try h.open(at: "2026-12-22T08:31")
    XCTAssertEqual(try h.types(), ["fired", "completed", "reopened", "fired", "fired"])
  }

  func testCompletingAndTakingItBackBothWithoutAnAnswer() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    let before = h.minutes(of: today)
    phone.isSilent = true
    timesOut(try engine.complete("plants", today, source: .app))
    timesOut(try engine.undoComplete("plants", today))
    phone.isSilent = false
    try engine.process()
    XCTAssertEqual(h.minutes(of: today), before)
    XCTAssertEqual(try h.open()?.key, today)
    XCTAssertEqual(phone.shows.count, 1)
    XCTAssertEqual(try h.count("expired") + h.count("missed"), 0)
  }

  func testAnAlarmThatIsCompletedIsNeverMissed() throws {
    _ = try engine.schedule(alarm())
    h.pass(until: "2026-12-22T08:01")
    phone.isSilent = true
    timesOut(
      try engine.act(
        "wake-up", today, actionId: "up", completesHint: true, source: .notification,
        seen: h.seen("wake-up")
      )
    )
    phone.isSilent = false
    try h.open(at: "2026-12-22T12:00")
    XCTAssertEqual(try h.types(), ["completed"])
    XCTAssertEqual(try h.state("wake-up")?.occurrences[today]?.status, .completed)
    XCTAssertNil(try h.state("wake-up")?.occurrences[today]?.ringing)
    XCTAssertEqual(h.plannedOccurrences("wake-up").first, tomorrow)
  }

  func testARefusalIsStillARefusal() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:05")
    phone.isSilent = true
    XCTAssertThrows(.unknownId, try engine.complete("nobody", today, source: .app))
    XCTAssertThrows(
      .unknownOccurrence, try engine.undoComplete("plants", "2026-12-22T08:01")
    )
    XCTAssertEqual(h.live, [])
  }
}
