import XCTest

@testable import PersistentAlarmCore

final class TimeTests: XCTestCase {
  func testEveryMomentOfAYearHasANextOccurrenceAtMostADayAway() {
    let schedule = Schedule.weekly(time: LocalTime(hour: 2, minute: 30)!, days: everyDay)
    var now = instant("2026-01-01T01:00")
    let end = instant("2027-01-01T01:00")
    var seen: Set<String> = []
    while now < end {
      let next = OccurrenceCalculator.next(schedule, now, berlin)!
      XCTAssertGreaterThan(next.at, now)
      XCTAssertLessThanOrEqual(next.at, now.adding(seconds: 25 * 3600))
      seen.insert(next.key)
      now = now.adding(minutes: 17)
    }
    XCTAssertEqual(seen.count, 366)
  }

  /// `Calendar` does the same with a lot more machinery, so it is a good judge.
  func testLocalTimesAgreeWithFoundation() {
    for zone in [berlin, newYork, tokyo, TimeZone(identifier: "Australia/Lord_Howe")!] {
      var calendar = Calendar(identifier: .gregorian)
      calendar.timeZone = zone
      var now = Instant(seconds: 1_767_225_600)
      for _ in 0..<2000 {
        let clock = OccurrenceCalculator.local(now, zone)
        let parts = calendar.dateComponents(
          [.year, .month, .day, .hour, .minute, .second, .weekday], from: now.date
        )
        let (year, month, day) = clock.date.components
        XCTAssertEqual([year, month, day], [parts.year!, parts.month!, parts.day!])
        XCTAssertEqual(
          [clock.time.hour, clock.time.minute, clock.time.second],
          [parts.hour!, parts.minute!, parts.second!]
        )
        XCTAssertEqual(clock.date.weekday.rawValue % 7 + 1, parts.weekday)
        XCTAssertLessThanOrEqual(OccurrenceCalculator.resolve(clock, zone), now)
        now = now.adding(seconds: 17 * 3600 + 1234)
      }
    }
  }

  func testDatesThatDoNotExistAreRefused() {
    XCTAssertNil(LocalTimes.parseDate("2026-02-29"))
    XCTAssertNil(LocalTimes.parseDate("2026-13-01"))
    XCTAssertNil(LocalTimes.parseDate("2026-00-10"))
    XCTAssertNil(LocalTimes.parseDate("2026-1-1"))
    XCTAssertNil(LocalTimes.parseDate("+026-01-01"))
    XCTAssertNotNil(LocalTimes.parseDate("2028-02-29"))
    XCTAssertNil(LocalTimes.parseKey("2026-12-22"))
    XCTAssertNil(LocalTimes.parseKey("2026-12-22T08:60"))
  }

  func testFindKnowsOnlyOccurrencesOfTheSchedule() {
    let schedule = Schedule.weekly(time: LocalTime(hour: 8, minute: 0)!, days: [.tuesday])
    XCTAssertNotNil(OccurrenceCalculator.find(schedule, "2026-12-22T08:00", berlin))
    for key in ["2026-12-23T08:00", "2026-12-22T08:01", "nonsense", "2026-02-30T08:00"] {
      XCTAssertNil(OccurrenceCalculator.find(schedule, key, berlin), key)
    }
  }

  func testTheClockIsNotFarBehindDuringTheSecondPassOfAnHour() {
    // 2026-10-25 in Berlin: 03:00 becomes 02:00.
    let secondPass = instant("2026-10-25T02:30").adding(minutes: 60)
    XCTAssertEqual(
      OccurrenceCalculator.localUntil(secondPass, berlin), local("2026-10-25T02:59:59")
    )
  }

  func testOffsetsAreElapsedMinutesAcrossADaylightSavingChange() {
    let start = instant("2026-03-29T01:30")
    let stage = Stage(afterMinutes: 60, title: "x", level: .normal)
    let chain = StagePlanner.chain([stage], start: start, end: nil)
    // 01:30 plus one hour is 03:30 on the clock, because 02:00 to 03:00 does not exist.
    XCTAssertEqual(OccurrenceCalculator.local(chain[0].at, berlin), local("2026-03-29T03:30"))
  }

  func testALargeChainStaysStrictlyOrdered() {
    let stages = [
      Stage(
        afterMinutes: 0, title: "x", level: .quiet, repeatEveryMinutes: 3, repeatCount: 400),
      Stage(
        afterMinutes: 1, title: "x", level: .normal, repeatEveryMinutes: 5, repeatCount: 400),
    ]
    let chain = StagePlanner.chain(stages, start: instant(today), end: nil)
    XCTAssertTrue(zip(chain, chain.dropFirst()).allSatisfy { $0.at < $1.at })
  }

  func testBrokenInputIsAnErrorAndNotACrash() {
    for text in ["", "[]", "null", "5", "{", "\u{0}"] {
      XCTAssertThrowsError(try SpecParser().parse(.alarm, text), text) {
        XCTAssertTrue(($0 as? SpecError)?.message.hasPrefix("must be a JSON object") ?? false)
      }
    }
  }

  func testAmbiguousAbbreviationsAreNoTimeZones() throws {
    func zone(_ name: String) throws -> TimeZonePolicy {
      try SpecParser().parse(
        .alarm,
        """
        {"id":"x","title":"x","timeZone":{"fixed":"\(name)"},
         "schedule":{"type":"once","at":"2026-12-22T08:00"}}
        """
      ).timeZone
    }
    XCTAssertThrowsError(try zone("PST"))
    XCTAssertThrowsError(try zone("IST"))
    XCTAssertEqual(try zone("UTC"), .fixed(name: "UTC", zone: TimeZone(identifier: "UTC")!))
    XCTAssertNoThrow(try zone("CET"))
    XCTAssertNoThrow(try zone("Asia/Calcutta"))
  }

  func testStoredItemsMayHaveOptionsOfANewerVersion() throws {
    let newer = """
      {"id":"x","title":"x","brandNew":true,"schedule":{"type":"once","at":"2026-12-22T08:00"}}
      """
    XCTAssertThrowsError(try SpecParser().parse(.alarm, newer))
    XCTAssertNoThrow(try SpecParser(rejectUnknownKeys: false).parse(.alarm, newer))
  }
}
