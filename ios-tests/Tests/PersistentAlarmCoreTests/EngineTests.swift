import XCTest

@testable import PersistentAlarmCore

/// What Android tests for its engine, as far as it exists on iOS.
final class EngineTests: XCTestCase {
  private var h: Harness!
  private var engine: AlarmEngine { h.engine }
  private var phone: FakePhone { h.phone }

  override func setUpWithError() throws { h = try Harness() }

  private func done(_ occurrence: String = today, _ id: String = "plants") throws {
    try engine.act(
      id, occurrence, actionId: "done", completesHint: true, source: .notification, seen: h.seen(id)
    )
  }

  private func status(_ id: String, _ occurrence: String) throws -> OccurrenceStatus? {
    try h.state(id)?.occurrences[occurrence]?.status
  }

  // The normal course

  func testAReminderGoesThroughItsStagesUntilItIsCompleted() throws {
    let outcome = try engine.schedule(reminder())
    XCTAssertEqual(outcome.next?.at, instant(today))
    XCTAssertNil(outcome.failure)

    try h.run(until: "2026-12-22T08:45")
    XCTAssertEqual(try h.types(), ["fired", "fired"])
    // Only the latest stage stays visible.
    XCTAssertEqual(phone.visible.map(\.content.level), [.normal])
    XCTAssertEqual(h.minutes(of: today), [60, 90, 91, 92, 93, 94])

    try done()
    XCTAssertEqual(try h.types(), ["fired", "fired", "completed"])
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertEqual(h.minutes(of: tomorrow), [0, 30, 60, 90, 91, 92, 93, 94])

    h.pass(until: "2026-12-23T07:59")
    try h.restart()
    XCTAssertEqual(try h.events().count, 3)
  }

  func testEventsSayWhatWasPlannedAndWhatHappened() throws {
    _ = try engine.schedule(reminder())
    try h.open(at: "2026-12-22T08:10")
    let fired = try h.events()[0]
    XCTAssertEqual(fired["id"] as? String, "plants")
    XCTAssertEqual(fired["occurrence"] as? String, today)
    XCTAssertEqual(fired["plannedAt"] as? Int64, instant(today).millis)
    // iOS was on time, the library only learned about it later.
    XCTAssertEqual(fired["at"] as? Int64, instant(today).millis)
    XCTAssertEqual(fired["level"] as? String, "quiet")
    XCTAssertEqual(fired["stage"] as? Int, 0)
    XCTAssertEqual(fired["repeat"] as? Int, 0)
    XCTAssertNil(fired["merged"])
  }

  func testAnAlarmIsRepeatedUntilItIsStopped() throws {
    _ = try engine.schedule(alarm())
    try h.run(until: "2026-12-22T08:01")
    XCTAssertEqual(phone.shows.count, 2)
    XCTAssertEqual(try h.types(), ["fired"])
    XCTAssertTrue(try engine.stop(source: .notification, id: "wake-up", occurrence: today))
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [])
    XCTAssertEqual(try status("wake-up", today), .ended)
    XCTAssertEqual(h.minutes(of: tomorrow, "wake-up"), [0, 1, 2, 3, 4])
    XCTAssertFalse(try engine.stop(source: .app))
  }

  func testStopDismissSnoozeAndTimeoutNeverComplete() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: "2026-12-22T09:30")
    XCTAssertTrue(try engine.stop(source: .notification, id: "plants", occurrence: today))
    try engine.dismissed("plants", today)
    try engine.snooze("plants", minutes: 5, source: .notification)
    try h.run(until: "2026-12-22T09:45")
    XCTAssertEqual(try h.count("completed"), 0)
    for type in ["stopped", "dismissed", "snoozed", "timeout"] {
      XCTAssertEqual(try h.count(type), 1, type)
    }
    XCTAssertEqual(try status("plants", today), .open)
  }

  func testAnActionWithoutCompletesDoesNotEndTheChain() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: today)
    for _ in 0..<2 {
      try engine.act(
        "plants", today, actionId: "later", completesHint: false, source: .notification
      )
    }
    XCTAssertEqual(try h.types(), ["fired", "action"])
    XCTAssertEqual(try status("plants", today), .open)
    XCTAssertEqual(h.minutes(of: today).first, 30)
  }

  func testAnAlarmNobodyHeardTimesOutAndStaysVisible() throws {
    _ = try engine.schedule(alarm(schedule: .once(local(today))))
    try h.open(at: "2026-12-22T09:00")
    XCTAssertEqual(try h.types(), ["fired", "timeout"])
    XCTAssertEqual(try h.events()[1]["at"] as? Int64, instant("2026-12-22T08:05").millis)
    XCTAssertEqual(phone.visible.count, 1)
    XCTAssertEqual(phone.shows.count, 5)
    XCTAssertThrows(.nothingToSnooze, try engine.snooze("wake-up", minutes: 5, source: .app))
  }

  // Exactly one completed event

  func testEveryWayToCompleteCountsOnlyOnce() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: "2026-12-22T09:30")
    try done()
    try engine.act("plants", today, actionId: "done", completesHint: true, source: .fullScreen)
    XCTAssertFalse(try engine.complete("plants", today, source: .app))
    XCTAssertFalse(try engine.stop(source: .notification, id: "plants", occurrence: today))
    XCTAssertEqual(try h.count("completed"), 1)
    XCTAssertEqual(try h.count("stopped"), 0)
  }

  func testAnOccurrenceCanBeCompletedBeforeItStarts() throws {
    _ = try engine.schedule(reminder())
    XCTAssertTrue(try engine.complete("plants", today, source: .app))
    XCTAssertEqual(h.minutes(of: today), [])
    try h.open(at: "2026-12-22T12:00")
    XCTAssertEqual(try h.types(), ["completed"])
    XCTAssertEqual(phone.shows, [])
  }

  func testUnknownItemsAndOccurrencesAreRefused() throws {
    _ = try engine.schedule(reminder())
    XCTAssertThrows(.unknownId, try engine.complete("other", today, source: .app))
    XCTAssertThrows(
      .unknownOccurrence, try engine.complete("plants", "2026-12-22T08:01", source: .app)
    )
    XCTAssertThrows(.nothingToSnooze, try engine.snooze("plants", minutes: 5, source: .app))
  }

  // Undo

  func testUndoPlansTheNextFutureStageAndShowsNothingRightAway() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: "2026-12-22T08:10")
    try engine.complete("plants", today, source: .app)
    // The stage at 08:30 passes while the occurrence is completed.
    try h.run(until: "2026-12-22T08:40")
    let shown = phone.shows.count
    XCTAssertTrue(try engine.undoComplete("plants", today))
    try engine.process()
    XCTAssertEqual(phone.shows.count, shown)
    XCTAssertEqual(h.minutes(of: today), [60, 90, 91, 92, 93, 94])
    XCTAssertEqual(try h.types(), ["fired", "completed", "reopened"])

    try h.run(until: "2026-12-22T09:00")
    XCTAssertEqual(phone.visible.map(\.content.level), [.loud])
    try engine.complete("plants", today, source: .app)
    XCTAssertEqual(try h.count("completed"), 2)
  }

  func testUndoOfAnOccurrenceInTheFutureRestoresItCompletely() throws {
    _ = try engine.schedule(reminder())
    try engine.complete("plants", today, source: .app)
    XCTAssertTrue(try engine.undoComplete("plants", today))
    XCTAssertEqual(h.minutes(of: today).count, 8)
    XCTAssertFalse(try engine.undoComplete("plants", today))
    XCTAssertEqual(try h.count("reopened"), 1)
  }

  func testUndoOfAnOldOccurrenceBringsNoOldStagesBack() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: today)
    try engine.complete("plants", today, source: .app)
    try h.run(until: "2026-12-23T08:10")
    try engine.undoComplete("plants", today)
    XCTAssertEqual(try status("plants", today), .expired)
    XCTAssertEqual(try status("plants", tomorrow), .open)
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertEqual(h.minutes(of: tomorrow).first, 30)
  }

  func testUndoOfAnAlarmDoesNotRingAgain() throws {
    _ = try engine.schedule(alarm())
    try h.run(until: today)
    try engine.complete("wake-up", today, source: .notification)
    try engine.undoComplete("wake-up", today)
    try h.run(until: "2026-12-22T09:00")
    XCTAssertEqual(phone.shows.count, 1)
    XCTAssertEqual(h.plannedOccurrences("wake-up").first, tomorrow)
  }

  // Scheduling again

  func testSchedulingAgainDoesNotShowPastStages() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: "2026-12-22T08:10")
    let stages = [(0, Level.quiet), (5, .alarm), (45, .normal)].map {
      Stage(afterMinutes: $0.0, title: "Changed", level: $0.1)
    }
    _ = try engine.schedule(reminder(stages: stages))
    try engine.process()
    XCTAssertEqual(phone.shows.count, 1)
    XCTAssertEqual(try h.count("fired"), 1)
    XCTAssertEqual(h.minutes(of: today), [45])
    XCTAssertTrue(phone.planned.values.allSatisfy { $0.content.title == "Changed" })
  }

  func testNewDatesDoNotSilenceAnAlarmThatRings() throws {
    let time = LocalTime(hour: 8, minute: 0)!
    let dates = [local(today).date, local(tomorrow).date]
    _ = try engine.schedule(alarm(schedule: .dates(time: time, dates: dates)))
    try h.open(at: "2026-12-22T08:01:30")
    let more = dates + [local("2026-12-24T08:00").date]
    _ = try engine.schedule(alarm(schedule: .dates(time: time, dates: more)))
    // The repeats stay at the minutes at which they were planned.
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [2, 3, 4])
    XCTAssertTrue(try engine.stop(source: .app))
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [])
    XCTAssertEqual(try h.types(), ["fired", "stopped"])
  }

  func testSchedulingAgainKeepsTheCompletionOfTheCurrentOccurrence() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: today)
    try engine.complete("plants", today, source: .app)
    try h.run(until: "2026-12-22T08:05")
    _ = try engine.schedule(simple())
    XCTAssertEqual(try status("plants", today), .completed)
    XCTAssertEqual(h.plannedOccurrences().first, tomorrow)
  }

  func testTheSameOptionsChangeNothing() throws {
    _ = try engine.schedule(reminder())
    try h.open(at: "2026-12-22T08:00:01")
    let calls = phone.log.count
    _ = try engine.schedule(reminder())
    XCTAssertEqual(try h.count("fired"), 1)
    XCTAssertEqual(phone.log.count, calls)
  }

  func testANewScheduleWithoutTheRunningOccurrenceClosesIt() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: "2026-12-22T08:05")
    let nine = Schedule.weekly(time: LocalTime(hour: 9, minute: 0)!, days: everyDay)
    _ = try engine.schedule(reminder(schedule: nine))
    XCTAssertEqual(phone.visible, [])
    let expired = try h.events().last!
    XCTAssertEqual(expired["type"] as? String, "expired")
    XCTAssertEqual(expired["reason"] as? String, "replaced")
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertEqual(h.minutes(of: "2026-12-22T09:00").count, 8)
  }

  func testAScheduleWithoutAFutureIsRefusedAndChangesNothing() throws {
    _ = try engine.schedule(reminder())
    let before = phone.planned
    let past = reminder(schedule: .once(local("2026-12-22T06:59")))
    XCTAssertThrows(.noFutureOccurrence, try engine.schedule(past))
    XCTAssertEqual(try engine.items().map(\.spec), [reminder()])
    XCTAssertEqual(phone.planned, before)
    // The next occurrence comes first, every day. UTC has no day of 25 hours.
    let unreachable = reminder(
      stages: [Stage(afterMinutes: 1440, title: "x", level: .quiet)],
      timeZone: .fixed(name: "UTC", zone: utc)
    )
    XCTAssertThrows(.noFutureOccurrence, try engine.schedule(unreachable))
  }

  func testAOneTimeItemIsOverAfterItsLastStage() throws {
    _ = try engine.schedule(simple(schedule: .once(local(today))))
    try h.open(at: "2026-12-22T12:00")
    XCTAssertEqual(phone.planned, [:])
    XCTAssertTrue(try engine.complete("plants", today, source: .app))
  }

  // Cancel and events

  func testCancelRemovesEverythingButTheEvents() throws {
    _ = try engine.schedule(reminder())
    try h.run(until: today)
    try engine.cancel("plants")
    XCTAssertEqual(phone.planned, [:])
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(try engine.items(), [])
    XCTAssertEqual(try h.types(), ["fired"])
    try engine.cancel("plants")
  }

  func testEventsStayUntilTheyAreAcknowledged() throws {
    _ = try engine.schedule(reminder())
    try h.open(at: "2026-12-22T08:35")
    let ids = try engine.events(limit: 10).map(\.eventId)
    XCTAssertEqual(Set(ids).count, 2)
    XCTAssertEqual(h.live.map(\.eventId), ids)
    try engine.acknowledge([ids[0]])
    try h.restart()
    XCTAssertEqual(try engine.events(limit: 10).map(\.eventId), [ids[1]])
  }

  func testASnoozedAlarmRingsAgain() throws {
    _ = try engine.schedule(alarm())
    try h.run(until: today)
    try engine.snooze("wake-up", minutes: 10, source: .notification)
    XCTAssertEqual(phone.visible, [])
    XCTAssertEqual(h.minutes(of: today, "wake-up"), [10, 11, 12, 13, 14])
    h.pass(until: "2026-12-22T08:11")
    try h.restart()
    XCTAssertEqual(try h.types(), ["fired", "snoozed", "fired"])
    let again = try h.events()[2]
    XCTAssertEqual(again["plannedAt"] as? Int64, instant("2026-12-22T08:10").millis)
  }

  func testSnoozeOnAnOldNotificationDoesNotMoveTheRunningOccurrence() throws {
    _ = try engine.schedule(simple())
    try h.run(until: "2026-12-23T08:01")
    XCTAssertThrows(
      .nothingToSnooze,
      try engine.snooze("plants", today, minutes: 10, source: .notification)
    )
    XCTAssertNil(try h.open()?.snoozedUntil)
  }

  func testASnoozePastTheNextOccurrenceGivesWayToIt() throws {
    let hourly = Stage(afterMinutes: 0, title: "x", level: .quiet)
    let dates = Schedule.weekly(time: LocalTime(hour: 8, minute: 0)!, days: everyDay)
    _ = try engine.schedule(reminder(schedule: dates, stages: [hourly]))
    try h.run(until: "2026-12-22T20:00")
    try engine.snooze("plants", minutes: 1440, source: .app)
    XCTAssertEqual(h.minutes(of: today), [])
    try h.open(at: tomorrow)
    XCTAssertEqual(try h.types(), ["fired", "snoozed", "expired", "fired"])
    XCTAssertEqual(try h.open()?.key, tomorrow)
  }

  func testAYearOfDailyRemindersGivesOneCompletedEventPerDay() throws {
    _ = try engine.schedule(simple())
    for day in 0..<365 {
      let key = LocalTimes.formatKey(local(today).adding(seconds: Int64(day) * 86_400))
      h.pass(until: key)
      try done(key)
      try engine.acknowledge(engine.events(limit: 10).filter { !$0.json.contains("completed") }
        .map(\.eventId))
    }
    XCTAssertEqual(try h.count("completed"), 365)
    XCTAssertEqual(phone.shows.count, 365)
    XCTAssertLessThanOrEqual(try h.state("plants")!.occurrences.count, 200)
  }
}
