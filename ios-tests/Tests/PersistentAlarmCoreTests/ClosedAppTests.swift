import XCTest

@testable import PersistentAlarmCore

/// What only exists on iOS: nothing of the library runs when a notification is shown.
final class ClosedAppTests: XCTestCase {
  private struct ProcessDied: Error {}

  private var h: Harness!
  private var engine: AlarmEngine { h.engine }
  private var phone: FakePhone { h.phone }

  override func setUpWithError() throws { h = try Harness() }

  private func times(_ type: String) throws -> [Int64] {
    try h.events().filter { $0["type"] as? String == type }.map { $0["at"] as! Int64 }
  }

  // Finding out what happened

  func testEverythingShownWhileTheAppWasClosedBecomesAnEventAtItsOwnTime() throws {
    _ = try engine.schedule(reminder())
    try h.open(at: "2026-12-24T08:10")
    XCTAssertEqual(
      try h.types(),
      [
        "fired", "fired", "fired", "fired", "timeout", "expired",
        "fired", "fired", "fired", "fired", "timeout", "expired",
        "fired",
      ]
    )
    XCTAssertEqual(try times("expired"), [tomorrow, "2026-12-24T08:00"].map { instant($0).millis })
    XCTAssertEqual(try h.open()?.key, "2026-12-24T08:00")
    // Looking again brings nothing new.
    try engine.process()
    try h.restart()
    XCTAssertEqual(try h.events().count, 13)
  }

  func testNothingIsInventedWhenNotificationsWereNotAllowed() throws {
    _ = try engine.schedule(simple())
    phone.allowed = false
    try h.open(at: "2026-12-23T09:00")
    XCTAssertEqual(try h.count("fired"), 0)
    XCTAssertEqual(try h.types(), ["expired", "degraded"])
    XCTAssertEqual(try h.reasons(), ["notifications-disabled"])
    try engine.process()
    XCTAssertEqual(try h.count("degraded"), 1)
  }

  func testAnAlarmWithoutPermissionIsMissed() throws {
    phone.allowed = false
    _ = try engine.schedule(alarm())
    try h.open(at: "2026-12-22T08:01")
    XCTAssertEqual(try h.types(), ["missed"])
  }

  func testPermissionPlansEverythingThatWaited() throws {
    phone.allowed = false
    _ = try engine.schedule(simple())
    XCTAssertEqual(phone.planned, [:])
    phone.allowed = true
    try engine.process()
    XCTAssertEqual(h.plannedOccurrences().first, today)
    XCTAssertEqual(try h.events().count, 0)
  }

  func testANotificationThatHasVanishedIsPlannedAgainWithoutAnEvent() throws {
    _ = try engine.schedule(simple())
    phone.planned = [:]
    try engine.process()
    XCTAssertEqual(h.plannedOccurrences().first, today)
    XCTAssertEqual(try h.events().count, 0)
  }

  func testAReactionProvesThatTheNotificationWasShown() throws {
    _ = try engine.schedule(simple())
    h.pass(until: "2026-12-22T08:03")
    let seen = h.seen()
    // Nobody remembers that it was registered, for example after a crash.
    try h.store.transaction { tx in
      try tx.deleteRegistrations(tx.registrations().map(\.identifier))
    }
    try engine.act(
      "plants", today, actionId: "done", completesHint: true, source: .notification, seen: seen
    )
    XCTAssertEqual(try h.types(), ["fired", "completed"])
    XCTAssertEqual(try times("fired"), [instant(today).millis])
    XCTAssertEqual(phone.shows.count, 1)
  }

  func testAReactionOnAnOldNotificationDoesNotTouchTheNewOccurrence() throws {
    _ = try engine.schedule(simple())
    h.pass(until: "2026-12-22T08:03")
    let old = h.seen()
    try h.open(at: "2026-12-23T08:03")
    try engine.act(
      "plants", today, actionId: "done", completesHint: true, source: .notification, seen: old
    )
    XCTAssertEqual(try h.types(), ["fired", "expired", "fired", "completed"])
    XCTAssertEqual(try h.open()?.key, tomorrow)
  }

  func testAnAlarmThatNobodyStoppedEndsBeforeTheNextOne() throws {
    _ = try engine.schedule(alarm())
    try h.open(at: "2026-12-23T08:01")
    XCTAssertEqual(try h.types(), ["fired", "timeout", "fired"])
    XCTAssertNotNil(try h.open("wake-up")?.ringing)
    XCTAssertEqual(h.minutes(of: tomorrow, "wake-up"), [2, 3, 4])
  }

  // The end of the supply

  func testWhenTheSupplyHasRunOutTheLatestStageIsShownAtTheNextStart() throws {
    _ = try engine.schedule(simple())
    // Far beyond the 60 days that fit.
    try h.open(at: "2027-03-20T08:20")
    XCTAssertEqual(phone.visible.map(\.content.occurrence), ["2027-03-20T08:00"])
    let last = try h.events().last!
    XCTAssertEqual(last["type"] as? String, "fired")
    XCTAssertEqual(last["plannedAt"] as? Int64, instant("2027-03-20T08:00").millis)
    XCTAssertEqual(last["at"] as? Int64, instant("2027-03-20T08:20").millis)
    XCTAssertEqual(h.plannedOccurrences().first, "2027-03-21T08:00")
  }

  func testAnAlarmThatIsMuchTooLateOnlyLeavesASilentNotice() throws {
    phone.allowed = false
    _ = try engine.schedule(alarm(schedule: .once(local(today))))
    h.pass(until: "2026-12-22T08:30")
    phone.allowed = true
    try h.restart()
    XCTAssertEqual(try h.types(), ["missed"])
    XCTAssertEqual(phone.visible.map(\.missed), [true])
    XCTAssertEqual(phone.visible.map(\.silent), [true])
  }

  func testTheSupplyIsRefilledAtEveryStart() throws {
    let outcome = try engine.schedule(reminder())
    XCTAssertEqual(outcome.coverage.lastOccurrence, "2027-01-08T08:00")
    try h.open(at: "2026-12-29T12:00")
    let sync = try engine.process()
    XCTAssertEqual(sync.coverage["plants"]?.lastOccurrence, "2027-01-16T08:00")
  }

  // The limit of 64

  func testTheAppKeepsItsOwnNotifications() throws {
    phone.foreign = (1...20).map { instant("2026-12-25T10:00").adding(minutes: $0) }
    for index in 0..<8 { _ = try engine.schedule(reminder("plant-\(index)")) }
    XCTAssertEqual(phone.planned.count, 44)
    XCTAssertLessThanOrEqual(phone.mostPending, 64)
    XCTAssertNil(try engine.process().failure)
  }

  func testTheLimitHoldsWhileManyItemsComeAndGo() throws {
    for index in 0..<30 {
      let time = LocalTime(hour: 8 + index % 12, minute: index)!
      _ = try engine.schedule(
        reminder("plant-\(index)", schedule: .weekly(time: time, days: everyDay))
      )
      XCTAssertLessThanOrEqual(phone.planned.count, 60)
    }
    for index in 0..<30 {
      XCTAssertFalse(h.plannedOccurrences("plant-\(index)").isEmpty, "\(index)")
    }
    for index in 0..<30 { try engine.cancel("plant-\(index)") }
    XCTAssertEqual(phone.planned, [:])
    XCTAssertLessThanOrEqual(phone.mostPending, 64)
    XCTAssertEqual(try h.count("degraded"), 0)
  }

  func testAFullListOfTheAppIsReportedAndNothingIsPushedOut() throws {
    phone.foreign = (1...64).map { instant("2026-12-25T10:00").adding(minutes: $0) }
    let outcome = try engine.schedule(simple())
    XCTAssertEqual(outcome.coverage.hasNextTrigger, false)
    XCTAssertEqual(phone.planned, [:])
  }

  // Crashes

  /// Ends the process at every single step of a call and checks what is left.
  func testACrashAtAnyPointNeverLeavesLessThanBeforeOrAfter() throws {
    let nine = Schedule.weekly(time: LocalTime(hour: 9, minute: 0)!, days: everyDay)
    for step in 0..<140 {
      h = try Harness()
      _ = try engine.schedule(reminder())
      var calls = 0
      var died = false
      phone.beforeChange = { [h] _ in
        calls += 1
        if calls > step {
          if !died { h!.crash() }
          died = true
          throw ProcessDied()
        }
      }
      _ = try? engine.schedule(reminder(schedule: nine))
      // The next day is safe in one of the two versions, whatever was done so far.
      let old = h.minutes(of: tomorrow)
      let new = h.minutes(of: "2026-12-23T09:00")
      XCTAssertTrue(old.count >= 8 || new.count >= 8, "step \(step): \(old) \(new)")
      try h.restart()
      XCTAssertEqual(h.minutes(of: tomorrow), [], "step \(step)")
      XCTAssertEqual(h.minutes(of: "2026-12-23T09:00").count, 8, "step \(step)")
      if !died { return }
    }
    XCTFail("The call never ended")
  }

  func testACrashRightAfterARemovalInventsNoNotification() throws {
    _ = try engine.schedule(simple())
    let last = try XCTUnwrap(h.plannedOccurrences().last)
    phone.afterRemove = { [h] in
      if !h!.phone.isDead { h!.crash() }
    }
    // The second reminder needs room, so the first one gives up its last day.
    _ = try? engine.schedule(reminder("second"))
    XCTAssertTrue(phone.isDead)
    XCTAssertFalse(h.plannedOccurrences().contains(last))
    h.pass(until: "\(last.prefix(10))T08:30")
    try h.restart()
    XCTAssertFalse(try times("fired").contains(instant(last).millis))
  }

  func testACrashBetweenStoringAndPlanningIsRepaired() throws {
    _ = try engine.schedule(reminder())
    h.pass(until: "2026-12-22T08:03")
    phone.beforeChange = { [h] _ in
      if !h!.phone.isDead { h!.crash() }
      throw ProcessDied()
    }
    try? engine.act(
      "plants", today, actionId: "done", completesHint: true, source: .notification, seen: h.seen()
    )
    XCTAssertFalse(h.minutes(of: today).isEmpty)
    try h.restart()
    XCTAssertEqual(try h.types(), ["fired", "completed"])
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertEqual(phone.visible, [])
  }

  func testACrashBetweenStoringAndShowingLosesNothing() throws {
    phone.allowed = false
    _ = try engine.schedule(simple())
    try h.open(at: "2026-12-22T07:59")
    phone.time = instant(today)
    phone.allowed = true
    phone.beforeChange = { [h] call in
      if call == "show" {
        h!.crash()
        throw ProcessDied()
      }
    }
    _ = try? engine.process()
    XCTAssertEqual(phone.visible, [])
    try h.restart()
    XCTAssertEqual(phone.visible.map(\.content.occurrence), [today])
    XCTAssertEqual(try h.count("fired"), 1)
  }

  // Problems

  func testARefusedRegistrationIsReportedOnceAndTriedAgain() throws {
    phone.addError = FakePhone.Refused()
    XCTAssertNotNil(try engine.schedule(simple()).failure)
    try engine.process()
    XCTAssertEqual(try h.reasons(), ["registration-failed"])
    phone.addError = nil
    XCTAssertNil(try engine.process().failure)
    XCTAssertEqual(h.plannedOccurrences().first, today)
  }

  func testANotificationThatNeverWorksIsGivenUp() throws {
    phone.allowed = false
    _ = try engine.schedule(simple())
    phone.time = instant("2026-12-22T08:01")
    phone.allowed = true
    phone.showError = FakePhone.Refused()
    for _ in 0..<10 { try engine.process() }
    XCTAssertEqual(try h.reasons(), Array(repeating: "notification-failed", count: 5))
    XCTAssertEqual(h.plannedOccurrences().first, tomorrow)
  }

  func testOneBrokenItemDoesNotHoldBackTheOthersAndKeepsItsNotifications() throws {
    _ = try engine.schedule(simple("a"))
    _ = try engine.schedule(simple("b"))
    let before = h.plannedOccurrences("a")
    let database = try Database(path: h.folder.appendingPathComponent("persistent-alarm.db").path)
    try database.run("UPDATE specs SET json = '{}' WHERE id = 'a'")
    try h.open(at: today)
    try engine.process()
    XCTAssertEqual(try h.reasons(), ["item-unreadable"])
    XCTAssertEqual(h.plannedOccurrences("a"), Array(before.dropFirst()))
    XCTAssertEqual(try h.open("b")?.key, today)
    XCTAssertTrue(try h.store.transaction { try $0.exists("a") })
  }

  // Time zones and daylight saving

  func testFlyingWestKeepsTheLocalTime() throws {
    _ = try engine.schedule(simple())
    phone.timeZone = newYork
    h.pass(until: "2026-12-22T08:05")
    try h.restart()
    XCTAssertEqual(phone.shows.map(\.at), [instant(today, newYork)])
    XCTAssertEqual(try times("fired"), [instant(today, newYork).millis])
  }

  func testAnOccurrenceShownBeforeTheFlightDoesNotComeAgain() throws {
    _ = try engine.schedule(simple())
    h.pass(until: "2026-12-22T09:00")
    phone.timeZone = newYork
    // It is 03:00 in New York, so 08:00 comes for a second time.
    try h.restart()
    h.pass(until: "2026-12-22T09:00")
    try h.restart()
    XCTAssertEqual(phone.shows.count, 1)
    XCTAssertEqual(try times("fired"), [instant(today).millis])
    XCTAssertEqual(h.plannedOccurrences().first, tomorrow)
  }

  func testFlyingEastPastThePlannedTimeShowsItAtTheNextStart() throws {
    _ = try engine.schedule(simple())
    // 07:00 in Berlin is 15:00 in Tokyo. iOS drops what lies in the past now.
    phone.timeZone = tokyo
    phone.planned = phone.planned.filter { phone.due($0.value) > phone.time }
    try h.restart()
    XCTAssertEqual(phone.visible.map(\.content.occurrence), [today])
    XCTAssertEqual(try times("fired"), [instant("2026-12-22T07:00").millis])
  }

  func testARunningChainKeepsItsRhythmOnAJourney() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: today)
    phone.timeZone = tokyo
    try h.restart()
    phone.pass(until: instant("2026-12-22T08:31"))
    try h.restart()
    XCTAssertEqual(try h.types(), ["fired", "fired"])
    XCTAssertEqual(try times("fired").last, instant("2026-12-22T08:30").millis)
  }

  func testBothDaylightSavingChangesShowOneReminderPerDay() throws {
    for start in ["2026-03-27T12:00", "2026-10-23T12:00"] {
      h = try Harness(at: start)
      let schedule = Schedule.weekly(time: LocalTime(hour: 2, minute: 30)!, days: everyDay)
      _ = try engine.schedule(simple(schedule: schedule))
      phone.pass(until: phone.time.adding(minutes: 4 * 1440))
      try h.restart()
      XCTAssertEqual(phone.shows.count, 4, start)
      let fired = try h.events().filter { $0["type"] as? String == "fired" }
      XCTAssertEqual(Set(fired.map { $0["occurrence"] as! String }).count, 4, start)
      XCTAssertEqual(try times("fired"), phone.shows.map(\.at.millis), start)
    }
  }

  func testAChainAcrossMidnightBelongsToTheDayBefore() throws {
    let stages = [0, 60].map { Stage(afterMinutes: $0, title: "x", level: .quiet) }
    let late = Schedule.weekly(time: LocalTime(hour: 23, minute: 30)!, days: everyDay)
    _ = try engine.schedule(reminder(schedule: late, stages: stages))
    try h.open(at: "2026-12-23T00:31")
    XCTAssertEqual(try h.types(), ["fired", "fired"])
    XCTAssertEqual(try h.open()?.key, "2026-12-22T23:30")
  }

  func testAClockSetBackDuringAnAlarmDoesNotKeepItRinging() throws {
    _ = try engine.schedule(alarm())
    try h.run(until: today)
    phone.time = instant("2026-12-22T07:30")
    try engine.process()
    XCTAssertNil(try h.open("wake-up"))
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [0, 1, 2, 3, 4])
  }
}
