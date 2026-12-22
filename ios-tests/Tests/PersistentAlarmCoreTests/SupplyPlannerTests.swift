import XCTest

@testable import PersistentAlarmCore

final class SupplyPlannerTests: XCTestCase {
  private let now = instant("2026-12-22T07:00")

  private func item(_ spec: ItemSpec, _ occurrences: OccurrenceState...) -> StoredItem {
    var state = ItemState(activeFrom: local("2026-12-22T07:00"))
    for occurrence in occurrences { state.occurrences[occurrence.key] = occurrence }
    return StoredItem(spec: spec, state: state)
  }

  private func plan(
    _ items: [StoredItem],
    notifications: Int = 60,
    alarms: Int = 0
  ) -> SupplyPlan {
    SupplyPlanner.plan(
      items, now: now, deviceZone: berlin,
      limits: SupplyLimits(notifications: notifications, alarms: alarms)
    )
  }

  private func occurrences(_ plan: SupplyPlan, _ id: String = "plants") -> [String: Int] {
    plan.triggers.filter { $0.content.id == id }
      .reduce(into: [:]) { $0[$1.content.occurrence ?? "weekly", default: 0] += 1 }
  }

  private func at(_ time: String) -> Schedule {
    .weekly(time: LocalTimes.parseTime(time)!, days: everyDay)
  }

  func testCompleteChainsComeFirstAndLaterOccurrencesGetTheirFirstStage() {
    // A chain has 4 stages and 4 repeats of the alarm.
    let plan = plan([item(reminder())])
    XCTAssertEqual(plan.triggers.count, 60)
    let counts = occurrences(plan).sorted { $0.key < $1.key }.map(\.value)
    XCTAssertEqual(counts, [8, 8, 8, 8, 8, 8] + Array(repeating: 1, count: 12))
    let coverage = plan.coverage["plants"]
    XCTAssertEqual(coverage?.lastOccurrence, "2027-01-08T08:00")
    XCTAssertEqual(coverage?.isComplete, false)
    XCTAssertEqual(coverage?.hasNextChain, true)
  }

  /// The README promises these numbers.
  func testHowFarTheSupplyOfADailyReminderReaches() {
    XCTAssertEqual(occurrences(plan([item(simple())])).count, 60)
    XCTAssertEqual(occurrences(plan([item(reminder())])).count, 18)
    // The last four only have their alarm, which has a place of its own.
    let withAlarmKit = plan([item(reminder())], alarms: 32)
    XCTAssertEqual(occurrences(withAlarmKit).count, 32)
    XCTAssertEqual(withAlarmKit.triggers.filter { $0.content.stageIndex == 0 }.count, 28)
  }

  func testEveryItemGetsAtLeastItsNextTrigger() {
    let items = (0..<50).map { index in
      item(reminder("plant-\(index)", schedule: at(index < 10 ? "0\(index):30" : "23:\(index)")))
    }
    let plan = plan(items)
    XCTAssertEqual(plan.triggers.count, 60)
    for item in items {
      XCTAssertGreaterThanOrEqual(occurrences(plan, item.spec.id).count, 1, item.spec.id)
      XCTAssertEqual(plan.coverage[item.spec.id]?.hasNextTrigger, true)
    }
  }

  func testWithMoreItemsThanPlacesTheNextOnesWin() {
    let items = (0..<59).map {
      item(simple("plant-\($0)", schedule: at("12:\($0 < 10 ? "0" : "")\($0)")))
    }
    let plan = plan(items, notifications: 40)
    XCTAssertEqual(plan.triggers.count, 40)
    XCTAssertEqual(plan.coverage["plant-39"]?.hasNextTrigger, true)
    XCTAssertEqual(plan.coverage["plant-40"]?.hasNextTrigger, false)
    XCTAssertEqual(plan.coverage["plant-40"]?.hasNextChain, false)
  }

  func testAChainThatIsTooLongIsCutAndReported() {
    let long = Stage(
      afterMinutes: 0, title: "x", level: .quiet, repeatEveryMinutes: 1, repeatCount: 500
    )
    let plan = plan([item(reminder(stages: [long]))])
    XCTAssertEqual(plan.triggers.count, 60)
    let first = plan.triggers.filter { $0.content.occurrence == today }.map(\.at)
    XCTAssertEqual(first.max(), instant("2026-12-22T08:47"))
    XCTAssertEqual(plan.coverage["plants"]?.hasNextChain, false)
  }

  func testAScheduleThatIsCoveredToItsEndIsComplete() {
    let once = plan([item(simple(schedule: .once(local(today))))])
    XCTAssertEqual(once.triggers.count, 1)
    XCTAssertEqual(once.coverage["plants"]?.isComplete, true)
  }

  func testAnAlarmWithoutAlarmKitIsRepeatedForFourMinutes() {
    let plan = plan([item(alarm(schedule: .once(local(today))))])
    XCTAssertEqual(plan.triggers.map(\.nudge), [0, 1, 2, 3, 4])
    XCTAssertEqual(plan.triggers.map(\.at), (0...4).map { instant(today).adding(minutes: $0) })
  }

  func testRepeatsEndWhenTheNextStageRings() {
    let stages = [0, 2].map { Stage(afterMinutes: $0, title: "x", level: .alarm) }
    let plan = plan([item(reminder(schedule: .once(local(today)), stages: stages))])
    let minutes = plan.triggers.map { ($0.at.millis - instant(today).millis) / 60_000 }
    XCTAssertEqual(minutes, [0, 1, 2, 3, 4, 5, 6])
    XCTAssertEqual(plan.triggers.map(\.content.stageIndex), [0, 0, 1, 1, 1, 1, 1])
  }

  func testAWeeklyAlarmNeedsOnlyOneAlarm() {
    let plan = plan([item(alarm())], alarms: 32)
    XCTAssertEqual(plan.triggers.count, 1)
    XCTAssertEqual(plan.triggers[0].system, .alarm)
    XCTAssertEqual(
      plan.triggers[0].timing, .weekly(LocalTime(hour: 8, minute: 0)!, days: everyDay)
    )
    XCTAssertEqual(plan.coverage["wake-up"]?.isEndless, true)
  }

  func testAnAlarmThatIsNotTheSameEveryWeekGetsSingleAlarms() {
    var fixed = alarm()
    fixed.timeZone = .fixed(name: "Europe/Berlin", zone: berlin)
    let seconds = alarm(schedule: at("08:00:30"))
    let ahead = item(alarm(), OccurrenceState(key: tomorrow, status: .completed))
    for item in [item(fixed), item(seconds), ahead] {
      let plan = plan([item], alarms: 5)
      let alarms = plan.triggers.filter { $0.system == .alarm }
      XCTAssertEqual(alarms.count, 5)
      XCTAssertTrue(alarms.allSatisfy { $0.timing == .moment($0.at) })
      XCTAssertEqual(plan.coverage["wake-up"]?.isEndless, false)
    }
    XCTAssertNil(occurrences(plan([ahead], alarms: 5), "wake-up")[tomorrow])
  }

  func testAlarmsBeyondTheLimitOfAlarmKitBecomeNotifications() {
    let plan = plan([item(alarm(schedule: at("08:00:30")))], notifications: 10, alarms: 2)
    let alarms = plan.triggers.filter { $0.system == .alarm }.map(\.content.occurrence)
    XCTAssertEqual(alarms, ["2026-12-22T08:00:30", "2026-12-23T08:00:30"])
    let notifications = plan.triggers.filter { $0.system == .notification }
    XCTAssertEqual(notifications.count, 10)
    XCTAssertEqual(notifications.first?.content.occurrence, "2026-12-24T08:00:30")
  }

  func testASilentAlarmNeverUsesAlarmKit() {
    var silent = alarm()
    silent.sound = .silent
    let plan = plan([item(silent)], alarms: 32)
    XCTAssertTrue(plan.triggers.allSatisfy { $0.system == .notification })
    XCTAssertEqual(plan.coverage["wake-up"]?.usesAlarms, false)
  }

  func testAStageOfLevelAlarmUsesAlarmKitAndTheOthersDoNot() {
    let plan = plan([item(reminder(schedule: .once(local(today))))], alarms: 32)
    XCTAssertEqual(
      plan.triggers.map(\.system), [.notification, .notification, .notification, .alarm]
    )
    XCTAssertEqual(plan.coverage["plants"]?.usesAlarms, true)
  }

  func testTheTimeFollowsThePhoneExceptWhenItCannot() {
    let follow = plan([item(simple())]).triggers[0]
    XCTAssertEqual(follow.timing, .deviceClock(local(today)))

    var fixed = simple()
    fixed.timeZone = .fixed(name: "Asia/Tokyo", zone: tokyo)
    XCTAssertEqual(
      plan([item(fixed)]).triggers[0].timing,
      .zoneClock(local("2026-12-23T08:00"), zone: "Asia/Tokyo")
    )

    // A running chain keeps its rhythm on a journey.
    let running = OccurrenceState(
      key: "2026-12-21T08:00", status: .open, startedAt: instant("2026-12-22T06:45"),
      progressAt: instant("2026-12-22T06:45")
    )
    let open = plan([item(reminder(), running)]).triggers[0]
    XCTAssertEqual(open.timing, .moment(instant("2026-12-22T07:15")))
  }

  func testAStageInTheSecondPassOfAnHourIsAMoment() {
    // 2026-10-25 in Berlin: 03:00 becomes 02:00, so 02:30 means two moments.
    let stages = [0, 60].map { Stage(afterMinutes: $0, title: "x", level: .quiet) }
    let start = local("2026-10-25T02:30")
    let state = ItemState(activeFrom: local("2026-10-24T12:00"))
    let plan = SupplyPlanner.plan(
      [StoredItem(spec: reminder(schedule: .once(start), stages: stages), state: state)],
      now: instant("2026-10-24T12:00"), deviceZone: berlin,
      limits: SupplyLimits(notifications: 60, alarms: 0)
    )
    let first = instant("2026-10-25T02:30")
    XCTAssertEqual(
      plan.triggers.map(\.timing), [.deviceClock(start), .moment(first.adding(minutes: 60))]
    )
  }

  func testNamesStayTheSameAndFingerprintsDoNot() {
    let one = plan([item(simple())]).triggers[0]
    var changed = simple()
    changed.sound = .silent
    let two = plan([item(changed)]).triggers[0]
    XCTAssertEqual(one.identifier, two.identifier)
    XCTAssertNotEqual(one.fingerprint, two.fingerprint)
    XCTAssertEqual(one.fingerprint, plan([item(simple())]).triggers[0].fingerprint)
  }

  func testIdentifiersOfAlarmsAreUUIDsThatCanBeRecognised() {
    let triggers = plan([item(alarm(schedule: at("08:00:30")))], alarms: 20).triggers
      .filter { $0.system == .alarm }
    XCTAssertEqual(Set(triggers.map(\.identifier)).count, 20)
    for trigger in triggers {
      XCTAssertEqual(UUID(uuidString: trigger.identifier)?.uuidString, trigger.identifier)
      XCTAssertTrue(AlarmIdentifier.isOwn(trigger.identifier))
    }
    XCTAssertFalse(AlarmIdentifier.isOwn(UUID().uuidString))
  }

  func testPlanningManyItemsIsFast() {
    let items = (0..<300).map { item(reminder("plant-\($0)", schedule: at("0\($0 % 10):30"))) }
    let start = Date()
    XCTAssertEqual(plan(items).triggers.count, 60)
    XCTAssertLessThan(Date().timeIntervalSince(start), 2)
  }
}
