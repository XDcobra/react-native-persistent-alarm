import XCTest

@testable import PersistentAlarmCore

/// Reads the cases in `test-cases`, which Android has to pass as well.
final class SharedCasesTests: XCTestCase {
  private func read(_ name: String) throws -> Any {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
      .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    let file = root.appendingPathComponent("test-cases").appendingPathComponent(name)
    return try JSONSerialization.jsonObject(with: Data(contentsOf: file))
  }

  private func schedule(_ json: Any) throws -> Schedule {
    let item: [String: Any] = ["id": "x", "title": "x", "schedule": json]
    return try SpecParser().parse(.alarm, Json.text(item)).schedule
  }

  func testValidOptionsComeBackWithTheirDefaults() throws {
    let cases = try read("specs.json") as! [String: [[String: Any]]]
    for item in cases["valid"]! {
      let name = item["name"] as! String
      let kind = ItemKind(rawValue: item["kind"] as! String)!
      let spec = try SpecParser().parse(kind, Json.text(item["input"]!))
      XCTAssertEqual(Json.text(SpecWriter.write(spec)), Json.text(item["output"]!), name)
      let again = try SpecParser().parse(kind, Json.text(item["output"]!))
      XCTAssertEqual(again, spec, name)
    }
  }

  func testErrorsNameTheFieldAndTheReason() throws {
    let cases = try read("specs.json") as! [String: [[String: Any]]]
    for item in cases["invalid"]! {
      let kind = ItemKind(rawValue: item["kind"] as! String)!
      let message = item["message"] as! String
      XCTAssertThrowsError(try SpecParser().parse(kind, Json.text(item["input"]!)), message) {
        XCTAssertEqual(($0 as? SpecError)?.message, message)
      }
    }
  }

  func testOptionsOfTheTestRun() throws {
    let texts = TestTexts(title: "Test", body: "How it looks", action: "Done")
    let now = Instant(millis: moment("2026-12-22T07:00:00Z").millis + 500)
    let cases = try read("run-test.json") as! [String: [[String: Any]]]
    for item in cases["valid"]! {
      let name = item["name"] as! String
      let spec = try SpecParser().parseTest(Json.text(item["input"]!), texts, now: now)
      let written = Json.text(SpecWriter.write(spec))
      XCTAssertEqual(written, Json.text(item["output"]!), name)
      let stored = try SpecParser(rejectUnknownKeys: false).parse(.reminder, written)
      XCTAssertEqual(Json.text(SpecWriter.write(stored)), written, name)
    }
    for item in cases["invalid"]! {
      let message = item["message"] as! String
      let input = Json.text(item["input"]!)
      XCTAssertThrowsError(try SpecParser().parseTest(input, texts, now: now), message) {
        XCTAssertEqual(($0 as? SpecError)?.message, message)
      }
    }
  }

  func testNextOccurrences() throws {
    for item in try read("occurrences.json") as! [[String: Any]] {
      let name = item["name"] as! String
      let schedule = try schedule(item["schedule"]!)
      let zone = TimeZone(identifier: item["zone"] as! String)!
      let expected = item["next"] as! [[String: String]]
      var now = moment(item["after"] as! String)
      for next in expected {
        let found = OccurrenceCalculator.next(schedule, now, zone)
        XCTAssertEqual(found?.key, next["key"], name)
        XCTAssertEqual(found?.at, moment(next["at"]!), name)
        XCTAssertEqual(OccurrenceCalculator.find(schedule, next["key"]!, zone), found, name)
        now = found?.at ?? now
      }
      if item["ends"] != nil {
        XCTAssertNil(OccurrenceCalculator.next(schedule, now, zone), name)
      }
    }
  }

  func testChains() throws {
    let start = moment("2026-12-22T22:30:00Z")
    for item in try read("chains.json") as! [[String: Any]] {
      let stages = (item["stages"] as! [[String: Any]]).map {
        Stage(
          afterMinutes: $0["afterMinutes"] as! Int,
          title: "Water the plants",
          level: Level(rawValue: $0["level"] as! String)!,
          repeatEveryMinutes: $0["repeatEveryMinutes"] as? Int,
          repeatCount: $0["repeatCount"] as? Int
        )
      }
      let end = (item["endMinute"] as? Int).map { start.adding(minutes: $0) }
      let chain = StagePlanner.chain(stages, start: start, end: end).map {
        [Int(($0.at.millis - start.millis) / 60_000), $0.stageIndex, $0.repeatIndex]
      }
      let expected = (item["triggers"] as! [[String: Int]]).map {
        [$0["minute"]!, $0["stage"]!, $0["repeat"]!]
      }
      XCTAssertEqual(chain, expected, item["name"] as! String)
    }
  }

  private func moment(_ text: String) -> Instant {
    Instant(ISO8601DateFormatter().date(from: text)!)
  }
}
