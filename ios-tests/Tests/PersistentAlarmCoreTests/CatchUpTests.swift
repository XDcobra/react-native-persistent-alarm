import XCTest

@testable import PersistentAlarmCore

final class CatchUpTests: XCTestCase {
  private let dubai = TimeZone(identifier: "Asia/Dubai")!
  private let plants = reminder(stages: [
    Stage(afterMinutes: 0, title: "Water the plants", level: .quiet),
    Stage(afterMinutes: 30, title: "Water the plants", level: .normal),
    Stage(afterMinutes: 60, title: "Water the plants", level: .loud),
  ])
  private let wakeUp = alarm()
  private let fresh = ItemState(activeFrom: local("2026-12-21T12:00"))

  private func evaluate(
    _ spec: ItemSpec,
    _ state: ItemState,
    _ now: Instant,
    _ zone: TimeZone = berlin
  ) -> CatchUpPlan {
    CatchUp.evaluate(spec, state, now: now, deviceZone: zone)
  }

  private func next(
    _ spec: ItemSpec,
    _ state: ItemState,
    _ now: Instant,
    _ zone: TimeZone = berlin
  ) -> PlannedTrigger? {
    TriggerPlanner.next(spec, state, now: now, deviceZone: zone)
  }

  private func open(_ key: String, _ progress: String?, snoozed: String? = nil) -> OccurrenceState {
    OccurrenceState(
      key: key, status: .open, startedAt: instant(key), progressAt: progress.map { instant($0) },
      snoozedUntil: snoozed.map { instant($0) }
    )
  }

  private func with(_ occurrences: OccurrenceState...) -> ItemState {
    var state = fresh
    for occurrence in occurrences { state.occurrences[occurrence.key] = occurrence }
    return state
  }

  func testNothingHappensBeforeTheFirstOccurrence() {
    let now = instant("2026-12-22T07:59")
    XCTAssertEqual(evaluate(plants, fresh, now), CatchUpPlan())
    XCTAssertEqual(
      next(plants, fresh, now),
      PlannedTrigger(key: today, at: instant(today), stageIndex: 0, repeatIndex: 0, level: .quiet)
    )
  }

  func testAnOccurrenceOnTimeShowsItsFirstStage() {
    let plan = evaluate(plants, fresh, instant(today))
    XCTAssertEqual(plan.opened?.key, today)
    XCTAssertEqual(plan.due?.stageIndex, 0)
    XCTAssertEqual(plan.due?.merged, 0)
  }

  func testAfterDowntimeOnlyTheLatestDueStageIsShown() {
    let plan = evaluate(plants, with(open(today, today)), instant("2026-12-22T09:10"))
    XCTAssertEqual(plan.due?.stageIndex, 2)
    XCTAssertEqual(plan.due?.plannedAt, instant("2026-12-22T09:00"))
    XCTAssertEqual(plan.due?.merged, 1)
    XCTAssertTrue(plan.expired.isEmpty)
  }

  func testTheNextOccurrenceExpiresAnOpenChain() {
    let plan = evaluate(plants, with(open(today, "2026-12-22T09:00")), instant(tomorrow))
    XCTAssertEqual(plan.expired.map(\.key), [today])
    XCTAssertEqual(plan.due?.key, tomorrow)
  }

  func testDaysWithoutPowerExpireExceptForTheLatestOne() {
    let plan = evaluate(plants, fresh, instant("2026-12-25T08:05"))
    XCTAssertEqual(plan.expired.map(\.key), [today, tomorrow, "2026-12-24T08:00"])
    XCTAssertEqual(plan.due?.key, "2026-12-25T08:00")
  }

  func testAnAlarmRingsWhenItIsAtMostTenMinutesLate() {
    let onTime = evaluate(wakeUp, fresh, instant("2026-12-22T08:10"))
    XCTAssertEqual(onTime.due?.level, .alarm)
    XCTAssertNil(onTime.tooLate)
    let late = evaluate(wakeUp, fresh, instant("2026-12-22T08:10:01"))
    XCTAssertNil(late.due)
    XCTAssertEqual(late.tooLate?.key, today)
  }

  func testOlderAlarmsAreMissed() {
    let plan = evaluate(wakeUp, fresh, instant("2026-12-24T08:01"))
    XCTAssertEqual(plan.missed.map(\.key), [today, tomorrow])
    XCTAssertEqual(plan.due?.key, "2026-12-24T08:00")
  }

  func testACompletedOccurrenceNeverFiresAgainAfterATimeZoneChange() {
    let state = with(OccurrenceState(key: today, status: .completed, startedAt: instant(today)))
    // Flying west: it becomes 08:00 on the same day for a second time.
    let now = instant(today, newYork)
    let plan = evaluate(plants, state, now, newYork)
    XCTAssertNil(plan.due)
    XCTAssertNil(plan.opened)
    XCTAssertEqual(next(plants, state, now, newYork)?.at, instant(tomorrow, newYork))
  }

  func testAnOpenChainKeepsItsRhythmAfterATimeZoneChange() {
    let state = with(open(today, today))
    let now = instant("2026-12-22T08:10")
    XCTAssertNil(evaluate(plants, state, now, newYork).due)
    XCTAssertEqual(next(plants, state, now, newYork)?.at, instant("2026-12-22T08:30"))
  }

  func testFlyingEastPastThePlannedTimeShowsTheReminderAtOnce() {
    // 07:50 in Berlin is 10:50 in Dubai.
    let plan = evaluate(plants, fresh, instant("2026-12-22T07:50"), dubai)
    XCTAssertEqual(plan.due?.key, today)
    XCTAssertEqual(plan.due?.stageIndex, 2)
  }

  func testAnItemScheduledInTheEastFiresOnTheSameDayInTheWest() {
    var state = ItemState(activeFrom: local("2026-12-22T10:00"))
    let now = instant("2026-12-22T10:05")
    let plan = evaluate(plants, state, now, newYork)
    XCTAssertEqual(plan.activeFromLow, local("2026-12-22T04:05"))
    state.activeFromLow = plan.activeFromLow
    XCTAssertEqual(next(plants, state, now, newYork)?.key, today)
    let later = evaluate(plants, state, instant("2026-12-22T11:00", newYork), newYork)
    XCTAssertEqual(later.due?.key, today)
  }

  func testAFixedTimeZoneIgnoresTheDevice() {
    var fixed = plants
    fixed.timeZone = .fixed(name: "Europe/Berlin", zone: berlin)
    let trigger = next(fixed, fresh, instant("2026-12-22T07:00"), newYork)
    XCTAssertEqual(trigger?.at, instant(today))
  }

  func testAClockThatWasAheadDoesNotSwallowTheRealOccurrence() {
    // The clock was one day ahead, the alarm of tomorrow rang, then the clock was corrected.
    var state = with(OccurrenceState(key: tomorrow, status: .ended, startedAt: instant(tomorrow)))
    let now = instant("2026-12-22T09:00")
    XCTAssertEqual(evaluate(wakeUp, state, now).reset, [tomorrow])
    state.occurrences[tomorrow] = nil
    XCTAssertEqual(next(wakeUp, state, now)?.key, tomorrow)
  }

  func testAReplayedMomentForgetsNothing() {
    let state = with(open(tomorrow, tomorrow))
    let plan = CatchUp.evaluate(
      plants, state, now: instant(today), deviceZone: berlin, replay: true
    )
    XCTAssertEqual(plan.reset, [])
    XCTAssertNil(plan.activeFromLow)
  }

  func testAClockThatWasNotSetYetChangesNothing() {
    let plan = evaluate(plants, with(open(today, today)), Instant(seconds: 60))
    XCTAssertEqual(plan.reset, [])
    XCTAssertNil(plan.activeFromLow)
    XCTAssertNil(plan.due)
  }

  func testAnItemScheduledWithAClockFarAheadStillFiresAfterTheCorrection() {
    var state = ItemState(activeFrom: local("2030-01-01T00:00"))
    let now = instant("2026-12-22T07:00")
    state.activeFromLow = evaluate(wakeUp, state, now).activeFromLow
    XCTAssertEqual(next(wakeUp, state, now)?.key, today)
    XCTAssertEqual(evaluate(wakeUp, state, instant(today)).due?.key, today)
  }

  func testASnoozeMovesTheNextTriggerAndThenTheChainGoesOn() {
    let state = with(open(today, today, snoozed: "2026-12-22T08:45"))
    let now = instant("2026-12-22T08:05")
    XCTAssertNil(evaluate(plants, state, instant("2026-12-22T08:31")).due)
    let plan = evaluate(plants, state, instant("2026-12-22T08:45"))
    XCTAssertEqual(plan.due?.stageIndex, 1)
    XCTAssertEqual(plan.due?.plannedAt, instant("2026-12-22T08:45"))
    // iOS needs the rest of the chain ahead, not only the next trigger.
    let chain = TriggerPlanner.chains(plants, state, now: now, deviceZone: berlin)
      .first { _ in true }
    XCTAssertEqual(
      chain?.triggers.map(\.at), [instant("2026-12-22T08:45"), instant("2026-12-22T09:00")]
    )
  }

  func testASnoozeNeverReachesPastTheNextOccurrence() {
    let state = with(open(today, today, snoozed: "2026-12-23T09:00"))
    XCTAssertEqual(next(plants, state, instant("2026-12-22T08:05"))?.key, tomorrow)
  }

  func testAnOccurrenceCompletedInAdvanceIsSkippedButStillEndsTheChainBeforeIt() {
    let state = with(
      open(today, "2026-12-22T09:00"), OccurrenceState(key: tomorrow, status: .completed)
    )
    XCTAssertEqual(next(plants, state, instant("2026-12-22T10:00"))?.key, "2026-12-24T08:00")
    let plan = evaluate(plants, state, instant(tomorrow))
    XCTAssertNil(plan.due)
    XCTAssertEqual(plan.expired.map(\.key), [today])
  }

  func testAFirstStageAfterThePlannedTimeOpensTheOccurrenceWithoutShowingIt() {
    let later = reminder(stages: [Stage(afterMinutes: 15, title: "Stand-up", level: .normal)])
    let state = with(open("2026-12-21T08:00", "2026-12-21T08:15"))
    let plan = evaluate(later, state, instant("2026-12-22T08:05"))
    XCTAssertEqual(plan.opened?.key, today)
    XCTAssertEqual(plan.expired.map(\.key), ["2026-12-21T08:00"])
    XCTAssertNil(plan.due)
  }

  func testTriggersOfAWholeYearNeverRepeatAndNeverSkipADay() {
    // Walks from trigger to trigger, through both daylight saving changes.
    let spec = alarm(
      schedule: .weekly(time: LocalTime(hour: 2, minute: 30)!, days: everyDay)
    )
    var state = ItemState(activeFrom: local("2026-01-01T00:00"))
    var now = instant("2026-01-01T00:00")
    var fired: [String] = []
    for _ in 0..<365 {
      let trigger = next(spec, state, now)!
      XCTAssertGreaterThan(trigger.at, now)
      now = trigger.at
      let due = evaluate(spec, state, now).due!
      fired.append(due.key)
      state.occurrences[due.key] = OccurrenceState(
        key: due.key, status: .ended, startedAt: due.startedAt, progressAt: now
      )
    }
    XCTAssertEqual(Set(fired).count, 365)
    XCTAssertEqual(fired.last, "2026-12-31T02:30")
  }
}
