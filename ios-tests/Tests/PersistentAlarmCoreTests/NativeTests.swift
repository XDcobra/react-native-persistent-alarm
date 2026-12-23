import XCTest

@testable import PersistentAlarmCore

/// What native code of the app can do without React Native.
final class NativeTests: XCTestCase {
  private typealias Native = PersistentAlarmNative

  private final class Box: @unchecked Sendable {
    var events: [PersistentAlarmNative.Event] = []
  }

  private var h: Harness!
  private var engine: AlarmEngine!
  private var tokens: [Native.ListenerToken] = []
  private let box = Box()

  override func setUpWithError() throws {
    h = try Harness()
    engine = AlarmEngine(
      store: h.store, notifications: h.phone, alarms: h.phone, clock: h.phone,
      onEvents: Native.deliver
    )
    _ = try engine.schedule(reminder())
    listen { [box] in box.events.append($0) }
  }

  override func tearDown() {
    tokens.forEach(Native.removeListener)
  }

  private func listen(_ listener: @escaping @Sendable (Native.Event) -> Void) {
    tokens.append(Native.addListener(listener))
  }

  private func complete(_ id: String = "plants", _ occurrence: String = today) throws -> Bool {
    try Native.ifKnown { try engine.complete(id, occurrence, source: .app) }
  }

  private func undoComplete(_ occurrence: String = today) throws -> Bool {
    try Native.ifKnown { try engine.undoComplete("plants", occurrence) }
  }

  func testCompletesAndTakesItBackEachOnlyOnce() throws {
    XCTAssertTrue(try complete())
    XCTAssertEqual(h.minutes(of: today), [])
    XCTAssertFalse(try complete())
    XCTAssertTrue(try undoComplete())
    XCTAssertEqual(h.minutes(of: today).first, 0)
    XCTAssertFalse(try undoComplete())
    XCTAssertEqual(box.events.map(\.type), ["completed", "reopened"])
    XCTAssertEqual(box.events.map(\.source), ["app", "app"])
  }

  func testChangesNothingForAnItemOrAnOccurrenceThatThePhoneDoesNotKnow() throws {
    XCTAssertFalse(try complete("nobody"))
    XCTAssertFalse(try complete("plants", "2026-12-22T08:01"))
    XCTAssertFalse(try undoComplete("not a time"))
    XCTAssertEqual(box.events, [])
  }

  func testAFailureOfThePhoneIsNotHidden() throws {
    struct Broken: Error {}
    XCTAssertThrowsError(try Native.ifKnown { throw Broken() }) { XCTAssertTrue($0 is Broken) }
  }

  func testTellsAboutATapOnANotification() throws {
    try engine.act(
      "plants", today, actionId: "done", completesHint: true, source: .notification
    )
    let event = try XCTUnwrap(box.events.first)
    XCTAssertEqual(box.events.count, 1)
    XCTAssertEqual(event.type, "completed")
    XCTAssertEqual(event.id, "plants")
    XCTAssertEqual(event.occurrence, today)
    XCTAssertEqual(event.at, instant("2026-12-22T07:00").millis)
    XCTAssertEqual(event.source, "notification")
    XCTAssertEqual(event.actionId, "done")
    // JavaScript gets the same event later.
    XCTAssertEqual(try h.events().map { $0["eventId"] as? String }, [event.eventId])
  }

  func testAlsoTellsWhatHappenedWhileTheAppWasClosed() throws {
    h.pass(until: "2026-12-22T08:10")
    try engine.process()
    XCTAssertEqual(box.events.map(\.type), ["fired"])
    XCTAssertEqual(box.events.map(\.at), [instant(today).millis])
    XCTAssertEqual(box.events.map(\.source), [nil])
  }

  func testEveryListenerGetsTheEventUntilItIsRemoved() throws {
    let second = Box()
    listen { second.events.append($0) }
    XCTAssertTrue(try complete())
    Native.removeListener(tokens[0])
    XCTAssertTrue(try undoComplete())
    XCTAssertEqual(box.events.map(\.type), ["completed"])
    XCTAssertEqual(second.events.map(\.type), ["completed", "reopened"])
  }
}
