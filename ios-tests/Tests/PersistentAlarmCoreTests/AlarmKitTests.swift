import XCTest

@testable import PersistentAlarmCore

final class AlarmKitTests: XCTestCase {
  private var h: Harness!
  private var engine: AlarmEngine { h.engine }
  private var phone: FakePhone { h.phone }

  override func setUpWithError() throws {
    h = try Harness()
    phone.alarmAccess = .allowed
  }

  private func seen(_ occurrence: String = today) -> SeenTrigger {
    SeenTrigger(id: "wake-up", occurrence: occurrence, at: instant(occurrence), system: .alarm)
  }

  private var weekly: String { phone.scheduledAlarms.first { $0.value.content.occurrence == nil }!.key }

  func testAWeeklyAlarmGoesOnWithoutTheApp() throws {
    let outcome = try engine.schedule(alarm())
    XCTAssertEqual(phone.scheduledAlarms.count, 1)
    XCTAssertEqual(phone.planned, [:])
    XCTAssertTrue(outcome.coverage.isEndless)
    XCTAssertTrue(outcome.coverage.usesAlarms)
    let identifier = weekly
    try h.open(at: "2026-12-24T12:00")
    XCTAssertEqual(
      try h.types(), ["fired", "timeout", "fired", "timeout", "fired", "timeout"]
    )
    XCTAssertEqual(weekly, identifier)
    try engine.process()
    XCTAssertEqual(try h.events().count, 6)
  }

  func testStopOnlyStops() throws {
    _ = try engine.schedule(alarm())
    h.pass(until: "2026-12-22T08:01")
    phone.ringing = [weekly]
    XCTAssertTrue(
      try engine.stop(source: .fullScreen, id: "wake-up", occurrence: today, seen: seen())
    )
    XCTAssertEqual(try h.types(), ["fired", "stopped"])
    XCTAssertEqual(try h.events()[1]["source"] as? String, "full-screen")
    XCTAssertEqual(phone.ringing, [])
    XCTAssertEqual(phone.scheduledAlarms.count, 1)
    XCTAssertNil(try h.open("wake-up"))
  }

  func testAnAlarmThatStillRingsHasNotTimedOut() throws {
    _ = try engine.schedule(alarm())
    h.pass(until: "2026-12-22T08:12")
    phone.ringing = [weekly]
    try h.restart()
    XCTAssertEqual(try h.types(), ["fired"])
    XCTAssertTrue(try engine.stop(source: .app))
    XCTAssertEqual(phone.ringing, [])
  }

  func testSnoozePlansASingleAlarmAndKeepsTheWeeklyOne() throws {
    _ = try engine.schedule(alarm())
    h.pass(until: "2026-12-22T08:01")
    phone.ringing = [weekly]
    try engine.snooze("wake-up", minutes: 10, source: .fullScreen, seen: seen())
    XCTAssertEqual(phone.ringing, [])
    XCTAssertEqual(phone.scheduledAlarms.count, 2)
    let single = phone.scheduledAlarms.values.first { $0.content.occurrence == today }
    XCTAssertEqual(single?.timing, .moment(instant("2026-12-22T08:11")))
    h.pass(until: "2026-12-22T08:12")
    try h.restart()
    XCTAssertEqual(try h.types(), ["fired", "snoozed", "fired"])
  }

  func testAnAlarmCompletedAheadIsReplacedBySingleAlarmsUntilItHasPassed() throws {
    _ = try engine.schedule(alarm())
    try engine.complete("wake-up", tomorrow, source: .app)
    let occurrences = phone.scheduledAlarms.values.compactMap(\.content.occurrence)
    XCTAssertEqual(occurrences.count, SupplyLimits.alarms)
    XCTAssertFalse(occurrences.contains(tomorrow))
    XCTAssertTrue(occurrences.contains(today))
    try h.open(at: "2026-12-23T08:30")
    XCTAssertEqual(phone.scheduledAlarms.count, 1)
    XCTAssertNotNil(weekly)
  }

  func testWithoutRoomTheRestBecomesNotifications() throws {
    phone.alarmRoom = 3
    let outcome = try engine.schedule(
      alarm(schedule: .weekly(time: LocalTimes.parseTime("08:00:30")!, days: everyDay))
    )
    XCTAssertNil(outcome.failure)
    XCTAssertEqual(phone.scheduledAlarms.count, 3)
    XCTAssertEqual(h.plannedOccurrences("wake-up").first, "2026-12-25T08:00:30")
  }

  func testAnErrorOfAlarmKitFallsBackToNotifications() throws {
    phone.alarmError = FakePhone.Refused()
    let outcome = try engine.schedule(alarm())
    XCTAssertNotNil(outcome.failure)
    XCTAssertFalse(outcome.coverage.usesAlarms)
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [0, 1, 2, 3, 4])
  }

  func testASingleRefusedAlarmLeavesTheOthersToAlarmKit() throws {
    let daily30 = Schedule.weekly(time: LocalTimes.parseTime("08:00:30")!, days: everyDay)
    _ = try engine.schedule(alarm(schedule: daily30))
    // Once the first one has rung there is room for a new one at the end, and iOS refuses it.
    phone.scheduledAlarms = phone.scheduledAlarms.filter { $0.value.at > instant(tomorrow) }
    let before = Set(phone.scheduledAlarms.keys)
    phone.time = instant("2026-12-22T12:00")
    phone.alarmError = FakePhone.Refused()
    try engine.process()
    XCTAssertEqual(before.count, SupplyLimits.alarms - 1)
    XCTAssertEqual(Set(phone.scheduledAlarms.keys), before)
    XCTAssertEqual(try h.reasons(), ["registration-failed"])
    XCTAssertFalse(phone.planned.isEmpty)
  }

  func testNewDatesDoNotSilenceAnAlarmThatRings() throws {
    let time = LocalTime(hour: 8, minute: 0)!
    let dates = [local(today).date, local(tomorrow).date]
    _ = try engine.schedule(alarm(schedule: .dates(time: time, dates: dates)))
    h.pass(until: "2026-12-22T08:01")
    let ringing = phone.ringing
    XCTAssertEqual(ringing.count, 1)
    let more = dates + [local("2026-12-24T08:00").date]
    _ = try engine.schedule(alarm(schedule: .dates(time: time, dates: more)))
    XCTAssertEqual(phone.ringing, ringing)
    XCTAssertTrue(try engine.stop(source: .app))
    XCTAssertEqual(phone.ringing, [])
    XCTAssertEqual(try h.types(), ["fired", "stopped"])
  }

  func testPermissionMovesAlarmsFromNotificationsToAlarmKitAndBack() throws {
    phone.alarmAccess = .notDetermined
    _ = try engine.schedule(alarm())
    XCTAssertEqual(h.minutes(of: today, "wake-up").count, 5)
    phone.alarmAccess = .allowed
    try engine.process()
    XCTAssertEqual(phone.planned, [:])
    XCTAssertEqual(phone.scheduledAlarms.count, 1)
    phone.alarmAccess = .denied
    phone.scheduledAlarms = [:]
    try engine.process()
    XCTAssertEqual(h.minutes(of: today, "wake-up").count, 5)
    XCTAssertEqual(try h.events().count, 0)
  }

  func testAMacCountsAsAPhoneWithoutAlarmKit() throws {
    let onMac = AlarmKitSupport.alarms(isOnMac: true) {
      XCTFail("AlarmKit must not be touched")
      return phone
    }
    XCTAssertEqual(onMac.access(), .unsupported)
    XCTAssertEqual(try onMac.alarms(), [:])
    XCTAssertTrue(AlarmKitSupport.alarms(isOnMac: false) { phone } === phone)
  }

  func testCancelRemovesTheAlarm() throws {
    _ = try engine.schedule(alarm())
    try engine.cancel("wake-up")
    XCTAssertEqual(phone.scheduledAlarms, [:])
  }

  func testTheButtonsOfAWeeklyAlarmMeanTheLatestOccurrence() throws {
    _ = try engine.schedule(alarm())
    h.pass(until: "2026-12-23T08:01")
    phone.ringing = [weekly]
    try engine.reactToAlarm("wake-up", nil, .snooze)
    XCTAssertEqual(try h.types(), ["fired", "timeout", "fired", "snoozed"])
    XCTAssertEqual(try h.open("wake-up")?.snoozedUntil, instant("2026-12-23T08:11"))
    XCTAssertEqual(phone.ringing, [])

    h.pass(until: "2026-12-23T08:12")
    try engine.reactToAlarm("wake-up", tomorrow, .act("up"))
    XCTAssertEqual(try h.types().suffix(2), ["fired", "completed"])
    XCTAssertEqual(try h.events().last?["source"] as? String, "full-screen")
    XCTAssertEqual(phone.scheduledAlarms.count, 1)
    try engine.reactToAlarm("unknown", nil, .stop)
  }

  func testAReactionSurvivesTheWayThroughAlarmKit() {
    for reaction in [AlarmReaction.stop, .snooze, .act("up"), .act("stop"), .act("action:x")] {
      XCTAssertEqual(AlarmReaction(text: reaction.text), reaction)
    }
    XCTAssertNil(AlarmReaction(text: "something else"))
  }

  func testAStoppedReminderStaysVisibleWithItsActions() throws {
    let stage = Stage(afterMinutes: 0, title: "Water the plants", level: .alarm)
    _ = try engine.schedule(reminder(stages: [stage]))
    h.pass(until: "2026-12-22T08:01")
    XCTAssertEqual(phone.shows, [])
    try engine.stop(
      source: .fullScreen, id: "plants", occurrence: today,
      seen: SeenTrigger(id: "plants", occurrence: today, at: instant(today), system: .alarm)
    )
    XCTAssertEqual(try h.types(), ["fired", "stopped"])
    XCTAssertEqual(phone.visible.map(\.silent), [true])
    XCTAssertEqual(try h.open()?.key, today)
  }

  func testASingleAlarmMovesWhenTheAppStartsInAnotherTimeZone() throws {
    _ = try engine.schedule(alarm(schedule: .once(local(tomorrow))))
    phone.timeZone = newYork
    try h.restart()
    XCTAssertEqual(phone.scheduledAlarms.values.map(\.at), [instant(tomorrow, newYork)])
  }
}
