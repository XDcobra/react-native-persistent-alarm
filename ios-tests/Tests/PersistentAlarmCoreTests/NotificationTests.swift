import ObjectiveC
import UserNotifications
import XCTest

@testable import PersistentAlarmCore

/// Stands in for the notification center, which does not exist in a test process.
private final class FakeCenter: NotificationCenterClient {
  var categories: Set<UNNotificationCategory> = []
  var pending: [UNNotificationRequest] = []
  var delivered: [UNNotification] = []
  var categoriesSet = 0

  func getNotificationCategories(
    completionHandler: @escaping @Sendable (Set<UNNotificationCategory>) -> Void
  ) { completionHandler(categories) }

  func setNotificationCategories(_ categories: Set<UNNotificationCategory>) {
    self.categories = categories
    categoriesSet += 1
  }

  func getPendingNotificationRequests(
    completionHandler: @escaping @Sendable ([UNNotificationRequest]) -> Void
  ) { completionHandler(pending) }

  func getDeliveredNotifications(
    completionHandler: @escaping @Sendable ([UNNotification]) -> Void
  ) { completionHandler(delivered) }

  func add(
    _ request: UNNotificationRequest,
    withCompletionHandler completionHandler: (@Sendable (Error?) -> Void)?
  ) {
    pending.removeAll { $0.identifier == request.identifier }
    pending.append(request)
    completionHandler?(nil)
  }

  func removePendingNotificationRequests(withIdentifiers identifiers: [String]) {
    pending.removeAll { identifiers.contains($0.identifier) }
  }

  func removeDeliveredNotifications(withIdentifiers identifiers: [String]) {
    delivered.removeAll { identifiers.contains($0.request.identifier) }
  }
}

/// Only iOS creates these objects, so the tests build them without an initializer.
private func bare<T: AnyObject>(_ type: T.Type) -> T {
  class_createInstance(type, 0) as! T
}

private func notification(_ request: UNNotificationRequest) -> UNNotification {
  let result = bare(UNNotification.self)
  result.setValue(request, forKey: "request")
  result.setValue(Date(), forKey: "date")
  return result
}

private func response(
  _ request: UNNotificationRequest,
  _ action: String
) -> UNNotificationResponse {
  let result = bare(UNNotificationResponse.self)
  result.setValue(notification(request), forKey: "notification")
  result.setValue(action, forKey: "actionIdentifier")
  return result
}

private let foreign = UNNotificationRequest(
  identifier: "news", content: UNNotificationContent(), trigger: nil
)

final class NotificationTests: XCTestCase {
  private let now = Instant(Date())
  private var center: FakeCenter!
  private var system: NotificationCenterSystem!
  private var defaultZone: TimeZone!
  private var hasTone = true

  override func setUp() {
    defaultZone = NSTimeZone.default
    NSTimeZone.default = berlin
    center = FakeCenter()
    hasTone = true
    system = NotificationCenterSystem(
      center: center,
      texts: Texts(),
      allowed: { true },
      soundFile: { [unowned self] in
        if case .custom(let name) = $0 { return name == "gone" ? nil : "\(name).caf" }
        return hasTone ? AlarmTone.fileName : nil
      },
      now: { [now] in now }
    )
  }

  override func tearDown() {
    NSTimeZone.default = defaultZone
  }

  private func content(
    _ level: Level = .quiet,
    sound: Sound = .standard,
    actions: [Action] = [Action(id: "done", title: "Done", completes: true)],
    snoozeMinutes: Int? = 10
  ) -> AlertContent {
    let spec = ItemSpec(
      id: "plants",
      kind: .reminder,
      schedule: daily,
      stages: [Stage(afterMinutes: 0, title: "Water the plants", level: level)],
      actions: actions,
      sound: sound,
      snoozeMinutes: snoozeMinutes
    )
    return AlertContent(
      spec, occurrence: "2027-10-31T02:30", stageIndex: 0, repeatIndex: 0, level: level
    )
  }

  private func add(
    _ content: AlertContent,
    at: Instant? = nil,
    _ timing: Timing? = nil
  ) throws -> UNNotificationRequest {
    let at = at ?? now.adding(minutes: 60)
    try system.add(
      Trigger(
        system: .notification, nudge: 0, at: at, timing: timing ?? .moment(at), content: content
      )
    )
    return center.pending.last!
  }

  // What is handed to iOS

  func testTheLevelDecidesAboutSoundAndPriority() throws {
    XCTAssertNil(try add(content(.quiet)).content.sound)
    XCTAssertNil(try add(content(.alarm, sound: .silent)).content.sound)
    XCTAssertEqual(try add(content(.normal)).content.sound, .default)
    XCTAssertEqual(try add(content(.normal)).content.interruptionLevel, .active)
    let tone = UNNotificationSound(named: UNNotificationSoundName(AlarmTone.fileName))
    XCTAssertEqual(try add(content(.loud)).content.sound, tone)
    XCTAssertEqual(try add(content(.loud)).content.interruptionLevel, .timeSensitive)
    let bells = UNNotificationSound(named: UNNotificationSoundName("bells.caf"))
    XCTAssertEqual(try add(content(.alarm, sound: .custom("bells"))).content.sound, bells)
    XCTAssertEqual(try add(content(.alarm, sound: .custom("gone"))).content.sound, tone)
  }

  func testWithoutTheToneNotificationsHaveTheSoundOfIOS() throws {
    hasTone = false
    XCTAssertEqual(try add(content(.loud)).content.sound, .default)
    XCTAssertEqual(try add(content(.alarm)).content.sound, .default)
    XCTAssertEqual(try add(content(.alarm, sound: .custom("gone"))).content.sound, .default)
    let bells = UNNotificationSound(named: UNNotificationSoundName("bells.caf"))
    XCTAssertEqual(try add(content(.alarm, sound: .custom("bells"))).content.sound, bells)
    XCTAssertNil(try add(content(.quiet)).content.sound)
    XCTAssertNil(try add(content(.alarm, sound: .silent)).content.sound)
  }

  func testANotificationIsPlannedAgainWhenTheToneComesOrGoes() throws {
    for hadTone in [false, true] {
      hasTone = hadTone
      center.pending = []
      let request = try add(content(.alarm))
      let fingerprint = try XCTUnwrap(NotificationInfo(request)).fingerprint
      XCTAssertEqual(try system.pending().own, [request.identifier: fingerprint])
      hasTone = !hadTone
      XCTAssertEqual(try system.pending().own, [request.identifier: ""])
    }
  }

  func testAReactionNeedsNothingButTheNotification() throws {
    let request = try add(content())
    let info = try XCTUnwrap(NotificationInfo(request))
    XCTAssertEqual(info.id, "plants")
    XCTAssertEqual(info.occurrence, "2027-10-31T02:30")
    XCTAssertEqual(info.plannedAt, now.adding(minutes: 60))
    XCTAssertEqual(info.snoozeMinutes, 10)
    XCTAssertEqual(info.completingActions, ["done"])
    XCTAssertEqual(try system.pending().own, [request.identifier: info.fingerprint])
    XCTAssertNil(NotificationInfo(foreign))
  }

  func testALocalTimeFollowsThePhoneAndAFixedZoneDoesNot() {
    let local = LocalTimes.parseKey("2027-06-01T08:00")!
    let device = NotificationCenterSystem.components(.deviceClock(local))
    XCTAssertNil(device.timeZone)
    XCTAssertEqual([device.year, device.month, device.day, device.hour], [2027, 6, 1, 8])
    let fixed = NotificationCenterSystem.components(.zoneClock(local, zone: "Asia/Tokyo"))
    XCTAssertEqual(fixed.timeZone?.identifier, "Asia/Tokyo")
  }

  func testIOSFiresAtTheMomentThatWasMeant() throws {
    // The hour that happens twice, the hour that is skipped, and an ordinary day.
    for key in ["2027-10-31T02:30", "2027-03-28T02:30", "2027-06-01T08:00"] {
      let local = LocalTimes.parseKey(key)!
      let at = OccurrenceCalculator.resolve(local, berlin)
      let trigger = try add(content(), at: at, .deviceClock(local)).trigger
      let calendar = try XCTUnwrap(trigger as? UNCalendarNotificationTrigger)
      XCTAssertEqual(calendar.nextTriggerDate().map { Instant($0) }, at, key)
      XCTAssertFalse(calendar.repeats)
    }
  }

  func testAMomentThatIsAlmostHereIsNotMissed() throws {
    let soon = try add(content(), at: now.adding(seconds: 1)).trigger
    XCTAssertEqual((soon as? UNTimeIntervalNotificationTrigger)?.timeInterval, 1)
    let past = try add(content(), at: now.adding(seconds: -5)).trigger
    XCTAssertEqual((past as? UNTimeIntervalNotificationTrigger)?.timeInterval, 0.1)
  }

  func testAMissedAlarmIsShownWithoutSound() throws {
    try system.show(content(.alarm), plannedAt: now, silent: true, missed: true)
    let shown = try XCTUnwrap(center.pending.last)
    XCTAssertNil(shown.trigger)
    XCTAssertNil(shown.content.sound)
    XCTAssertEqual(shown.content.interruptionLevel, .passive)
    XCTAssertTrue(shown.content.body.hasPrefix("Missed at "))
    XCTAssertFalse(shown.content.body.contains("%"))
  }

  // The app and other libraries

  func testNotificationsOfTheAppAreCountedAndNeverListed() throws {
    center.pending = [foreign]
    center.delivered = [notification(foreign)]
    _ = try add(content())
    XCTAssertEqual(try system.pending().foreignCount, 1)
    XCTAssertEqual(try system.pending().own.count, 1)
    XCTAssertEqual(try system.shown(), [])
  }

  func testCategoriesOfTheAppStay() throws {
    let own = UNNotificationCategory(identifier: "news", actions: [], intentIdentifiers: [])
    center.categories = [own]
    try system.prepareActions(for: [content()])
    XCTAssertEqual(center.categories.count, 2)
    XCTAssertTrue(center.categories.contains(own))

    let mine = try XCTUnwrap(center.categories.first { $0.identifier != "news" })
    XCTAssertEqual(mine.actions.map(\.title), ["Done", "Snooze"])
    XCTAssertTrue(mine.options.contains(.customDismissAction))
    XCTAssertEqual(try add(content()).content.categoryIdentifier, mine.identifier)
  }

  func testTheAppCanNameTheSnoozeButton() throws {
    var spec = alarm()
    let before = AlertContent(spec, occurrence: today, stageIndex: 0, repeatIndex: 0, level: .alarm)
    spec.buttonTexts = ButtonTexts(snooze: "Schlummern")
    let after = AlertContent(spec, occurrence: today, stageIndex: 0, repeatIndex: 0, level: .alarm)
    try system.prepareActions(for: [after])
    XCTAssertEqual(center.categories.first?.actions.map(\.title), ["I am up", "Schlummern"])
    // iOS has to be told about the new text of what is already planned.
    let triggers = [before, after].map {
      Trigger(system: .alarm, nudge: 0, at: instant(today), timing: .moment(instant(today)), content: $0)
    }
    XCTAssertNotEqual(triggers[0].identifier, triggers[1].identifier)
  }

  func testTheOptionsForAndroidPlanNothingAgain() throws {
    var spec = alarm()
    let before = AlertContent(spec, occurrence: today, stageIndex: 0, repeatIndex: 0, level: .alarm)
    spec.ringScreen = RingScreen(slideToStop: true, actionsAfterStop: true, stoppedText: "All quiet")
    let after = AlertContent(spec, occurrence: today, stageIndex: 0, repeatIndex: 0, level: .alarm)
    XCTAssertEqual(before, after)
  }

  func testCategoriesAreOnlySetWhenSomethingChanges() throws {
    try system.prepareActions(for: [content()])
    try system.prepareActions(for: [content()])
    XCTAssertEqual(center.categoriesSet, 1)
  }

  func testACategoryStaysAsLongAsANotificationNeedsIt() throws {
    let old = content(snoozeMinutes: nil)
    try system.prepareActions(for: [old])
    let request = try add(old)
    try system.prepareActions(for: [content()])
    XCTAssertEqual(center.categories.count, 2)
    system.removePending([request.identifier])
    try system.prepareActions(for: [content()])
    XCTAssertEqual(center.categories.count, 1)
  }
}

/// What an app might do with its notifications.
private final class AppDelegate: NSObject, UNUserNotificationCenterDelegate {
  var presented = 0
  var received: [String] = []
  /// Another library that passes on what it does not know.
  weak var previous: UNUserNotificationCenterDelegate?

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    willPresent notification: UNNotification,
    withCompletionHandler completionHandler:
      @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    presented += 1
    completionHandler([.list])
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    didReceive response: UNNotificationResponse,
    withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    received.append(response.notification.request.identifier)
    if let previous {
      previous.userNotificationCenter?(
        center, didReceive: response, withCompletionHandler: completionHandler
      )
    } else {
      completionHandler()
    }
  }
}

private final class SettingsDelegate: NSObject, UNUserNotificationCenterDelegate {
  var opened = 0

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    openSettingsFor notification: UNNotification?
  ) { opened += 1 }
}

final class NotificationDelegateTests: XCTestCase {
  /// Kept for ever, because iOS does not expect it to be released.
  private static let center = bare(UNUserNotificationCenter.self)
  private var center: UNUserNotificationCenter { NotificationDelegateTests.center }
  private var reactions: [NotificationReaction] = []
  private var shown = 0

  private let own: UNNotificationRequest = {
    let spec = reminder(stages: [Stage(afterMinutes: 0, title: "Water the plants", level: .quiet)])
    let alert = AlertContent(
      spec, occurrence: "2027-06-01T08:00", stageIndex: 0, repeatIndex: 0, level: .quiet
    )
    let content = UNMutableNotificationContent()
    content.userInfo =
      NotificationInfo(alert, plannedAt: Instant(seconds: 1), fingerprint: "").userInfo
    return UNNotificationRequest(
      identifier: Trigger.identifierPrefix + "plants", content: content, trigger: nil
    )
  }()

  private func inFront(of other: UNUserNotificationCenterDelegate?) -> NotificationDelegate? {
    NotificationDelegate.inFront(
      of: other,
      onShown: { self.shown += 1 },
      onReaction: { _, reaction, completion in
        self.reactions.append(reaction)
        completion()
      }
    )
  }

  private func receive(
    _ delegate: UNUserNotificationCenterDelegate,
    _ request: UNNotificationRequest,
    _ action: String = UNNotificationDefaultActionIdentifier
  ) -> Int {
    var completions = 0
    delegate.userNotificationCenter?(
      center, didReceive: response(request, action), withCompletionHandler: { completions += 1 }
    )
    return completions
  }

  private func present(
    _ delegate: UNUserNotificationCenterDelegate,
    _ request: UNNotificationRequest
  ) -> [UNNotificationPresentationOptions] {
    var answers: [UNNotificationPresentationOptions] = []
    delegate.userNotificationCenter?(
      center, willPresent: notification(request), withCompletionHandler: { answers.append($0) }
    )
    return answers
  }

  func testTheAppGetsItsOwnNotificationsAndNotOurs() throws {
    let app = AppDelegate()
    let delegate = try XCTUnwrap(inFront(of: app))
    XCTAssertEqual(receive(delegate, foreign), 1)
    XCTAssertEqual(present(delegate, foreign), [[.list]])
    XCTAssertEqual(app.received, ["news"])
    XCTAssertEqual(reactions, [])

    let actions = [
      UNNotificationDefaultActionIdentifier, UNNotificationDismissActionIdentifier,
      NotificationReaction.snooze.identifier, NotificationReaction.act("done").identifier,
    ]
    for action in actions { XCTAssertEqual(receive(delegate, own, action), 1) }
    XCTAssertEqual(reactions, [.opened, .dismissed, .snooze, .act("done")])
    XCTAssertEqual(present(delegate, own), [[.banner, .list, .sound]])
    XCTAssertEqual(shown, 1)
    XCTAssertEqual(app.received, ["news"])
    XCTAssertEqual(app.presented, 1)
  }

  func testWithoutADelegateOfTheAppEveryCallIsAnswered() throws {
    let delegate = try XCTUnwrap(inFront(of: nil))
    XCTAssertEqual(receive(delegate, foreign), 1)
    XCTAssertEqual(present(delegate, foreign), [[]])
    let silent = try XCTUnwrap(inFront(of: SettingsDelegate()))
    XCTAssertEqual(receive(silent, foreign), 1)
  }

  func testTheLibraryStaysInFrontOnce() throws {
    let app = AppDelegate()
    let first = try XCTUnwrap(inFront(of: app))
    XCTAssertNil(inFront(of: first))
    // The app sets its delegate again.
    XCTAssertTrue(try XCTUnwrap(inFront(of: app)) === first)
  }

  func testTwoDelegatesThatPointAtEachOtherComeToAnEnd() throws {
    let app = AppDelegate()
    let delegate = try XCTUnwrap(inFront(of: app))
    app.previous = delegate
    XCTAssertEqual(receive(delegate, foreign), 1)
    XCTAssertEqual(app.received, ["news"])
    XCTAssertEqual(receive(app, own), 1)
    XCTAssertEqual(reactions, [.opened])
  }

  func testTheSettingsButtonOnlyExistsWhenTheAppHasOne() throws {
    let selector = #selector(
      UNUserNotificationCenterDelegate.userNotificationCenter(_:openSettingsFor:)
    )
    let app = AppDelegate()
    XCTAssertFalse(try XCTUnwrap(inFront(of: app)).responds(to: selector))
    let settings = SettingsDelegate()
    let delegate = try XCTUnwrap(inFront(of: settings))
    XCTAssertTrue(delegate.responds(to: selector))
    delegate.userNotificationCenter(center, openSettingsFor: nil)
    XCTAssertEqual(settings.opened, 1)
  }
}
