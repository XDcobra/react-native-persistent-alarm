import XCTest

@testable import PersistentAlarmCore

final class StoreTests: XCTestCase {
  private struct Broken: Error {}

  private let now = instant("2026-12-22T07:00")
  private let from = local("2026-12-22T07:00")
  private let folder = FileManager.default.temporaryDirectory
    .appendingPathComponent("persistent-alarm-store-\(UUID().uuidString)")

  override func tearDown() {
    try? FileManager.default.removeItem(at: folder)
  }

  private func openStore() throws -> AlarmStore { AlarmStore(try Database.open(in: folder).database) }

  private var event: AlarmEvent { AlarmEvent(type: .fired, id: "plants", occurrence: today, at: now) }

  func testItemsAndEventsSurviveTheEndOfTheProcess() throws {
    let ringing = OccurrenceState(
      key: tomorrow, status: .open, startedAt: now, progressAt: now, snoozedUntil: now,
      stageIndex: 3, ringing: Ringing(until: now, system: .alarm)
    )
    let entry = Registration(
      identifier: "a", system: .notification, id: "plants", occurrence: today, nudge: 2, at: now,
      local: from, zone: "Europe/Berlin"
    )
    try openStore().transaction { tx in
      try tx.putItem(reminder(), activeFrom: from, now: now)
      _ = try tx.markCompleted("plants", today, now: now)
      try tx.putOccurrence("plants", ringing, now: now)
      try tx.putRegistration(entry)
      try tx.addEvent(event)
    }
    try openStore().transaction { tx in
      let item = try XCTUnwrap(tx.item("plants"))
      XCTAssertEqual(item.spec, reminder())
      XCTAssertEqual(item.state.activeFrom, from)
      XCTAssertEqual(item.state.occurrences[today]?.status, .completed)
      XCTAssertEqual(item.state.occurrences[tomorrow], ringing)
      XCTAssertEqual(try tx.registrations(), [entry])
      XCTAssertEqual(try tx.events(limit: 10).count, 1)
    }
  }

  func testAFailingTransactionLeavesNothingBehind() throws {
    let store = try openStore()
    XCTAssertThrowsError(
      try store.transaction { tx in
        try tx.putItem(reminder(), activeFrom: from, now: now)
        try tx.addEvent(event)
        throw Broken()
      }
    )
    try store.transaction { tx in
      XCTAssertNil(try tx.item("plants"))
      XCTAssertEqual(try tx.events(limit: 10), [])
    }
  }

  func testTheDatabaseLetsExactlyOneOfManyCallersCompleteAnOccurrence() throws {
    let stores = try (0..<8).map { _ in try openStore() }
    let lock = NSLock()
    for round in 0..<20 {
      var firsts = 0
      DispatchQueue.concurrentPerform(iterations: stores.count) { index in
        let first = try? stores[index].transaction { tx in
          try tx.markCompleted("plants", "occurrence-\(round)", now: now)
        }
        lock.withLock { firsts += first == true ? 1 : 0 }
      }
      XCTAssertEqual(firsts, 1)
    }
  }

  func testACompletedOccurrenceIsNeverDowngraded() throws {
    try openStore().transaction { tx in
      _ = try tx.markCompleted("plants", today, now: now)
      try tx.putItem(reminder(), activeFrom: from, now: now)
      try tx.setStatus("plants", today, .expired, now: now)
      XCTAssertEqual(try tx.item("plants")?.state.occurrences[today]?.status, .completed)
    }
  }

  func testAnEventWithAKnownKeyIsDroppedEvenAfterARestart() throws {
    XCTAssertTrue(try openStore().transaction { try $0.addEvent(event, dedupeKey: "key") })
    XCTAssertFalse(try openStore().transaction { try $0.addEvent(event, dedupeKey: "key") })
  }

  func testAnItemWrittenByANewerVersionKeepsWorking() throws {
    let store = try openStore()
    try store.transaction { try $0.putItem(simple(), activeFrom: from, now: now) }
    let database = try Database(path: folder.appendingPathComponent("persistent-alarm.db").path)
    try database.run(#"UPDATE specs SET json = replace(json, '{"actions"', '{"new":1,"actions"')"#)
    XCTAssertEqual(try store.transaction { try $0.item("plants")?.spec }, simple())
  }

  func testAnEmptyFileGetsTheTablesOfTheCurrentVersion() throws {
    _ = try openStore()
    let database = try Database(path: folder.appendingPathComponent("persistent-alarm.db").path)
    let version = try database.query("PRAGMA user_version") { $0.int(0) }
    XCTAssertEqual(version, [Database.schemaVersion])
  }

  /// The file in `Fixtures` was written by version 1. It has to stay readable for ever.
  func testDataOfVersion1IsKept() throws {
    let fixture = try XCTUnwrap(Bundle.module.url(forResource: "version-1", withExtension: "sql"))
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let file = folder.appendingPathComponent("persistent-alarm.db")
    let tool = Process()
    tool.executableURL = URL(fileURLWithPath: "/usr/bin/sqlite3")
    tool.arguments = [file.path, ".read \(fixture.path)"]
    try tool.run()
    tool.waitUntilExit()

    try openStore().transaction { tx in
      let item = try XCTUnwrap(tx.item("plants"))
      XCTAssertEqual(item.spec, simple())
      XCTAssertEqual(item.state.open?.key, tomorrow)
      XCTAssertEqual(item.state.open?.ringing, Ringing(until: now, system: .alarm))
      XCTAssertEqual(item.state.occurrences[today]?.status, .completed)
      XCTAssertEqual(try tx.registrations().map(\.identifier), ["persistent-alarm|plants"])
      XCTAssertEqual(try tx.waiting().map(\.occurrence), [tomorrow])
      XCTAssertEqual(try tx.events(limit: 10).map(\.eventId), ["event-1"])
      XCTAssertEqual(try tx.meta("registration"), "failed")
    }
  }

  func testANewerSchemaIsLeftAlone() throws {
    try openStore().transaction { try $0.putItem(simple(), activeFrom: from, now: now) }
    let path = folder.appendingPathComponent("persistent-alarm.db").path
    try Database(path: path).run("ALTER TABLE specs ADD COLUMN future TEXT")
    try Database(path: path).run("PRAGMA user_version = 99")
    XCTAssertEqual(try openStore().transaction { try $0.ids() }, ["plants"])
    let version = try Database(path: path).query("PRAGMA user_version") { $0.int(0) }
    XCTAssertEqual(version, [99])
  }

  func testADamagedDatabaseIsReplacedAndKeptAsACopy() throws {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let file = folder.appendingPathComponent("persistent-alarm.db")
    try Data(repeating: 7, count: 5000).write(to: file)
    let (database, wasDamaged) = try Database.open(in: folder)
    XCTAssertTrue(wasDamaged)
    XCTAssertEqual(try AlarmStore(database).transaction { try $0.ids() }, [])
    XCTAssertTrue(
      FileManager.default.fileExists(atPath: file.appendingPathExtension("corrupt").path)
    )
    XCTAssertFalse(try Database.open(in: folder).wasDamaged)
  }

  func testALockedFileIsAnErrorAndNotReplaced() throws {
    _ = try openStore()
    let file = folder.appendingPathComponent("persistent-alarm.db")
    // Before the first unlock iOS refuses to open the file.
    try FileManager.default.setAttributes([.posixPermissions: 0], ofItemAtPath: file.path)
    XCTAssertThrowsError(try Database.open(in: folder)) {
      XCTAssertEqual(($0 as? DatabaseError)?.isDamage, false)
    }
    try FileManager.default.setAttributes([.posixPermissions: 0o644], ofItemAtPath: file.path)
    XCTAssertFalse(try Database.open(in: folder).wasDamaged)
  }

  func testTheFolderIsNotPartOfBackups() throws {
    _ = try openStore()
    let values = try URL(fileURLWithPath: folder.path)
      .resourceValues(forKeys: [.isExcludedFromBackupKey])
    XCTAssertEqual(values.isExcludedFromBackup, true)
  }

  func testOnlyTheNewestClosedOccurrencesAreKept() throws {
    try openStore().transaction { tx in
      try tx.putItem(simple(), activeFrom: from, now: now)
      try tx.putOccurrence(
        "plants", OccurrenceState(key: "2026-01-01T08:00", status: .open, startedAt: now), now: now
      )
      for day in 10...20 { _ = try tx.markCompleted("plants", "2026-11-\(day)T08:00", now: now) }
      try tx.pruneOccurrences("plants", keep: 3)
      XCTAssertEqual(
        try tx.item("plants")?.state.occurrences.keys.sorted(),
        ["2026-01-01T08:00", "2026-11-18T08:00", "2026-11-19T08:00", "2026-11-20T08:00"]
      )
    }
  }
}
