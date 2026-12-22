import Foundation

#if SWIFT_PACKAGE
  import PersistentAlarm
#endif

/// The functions for the Objective-C++ side, which finds this class by its name.
@objc(PersistentAlarmLibrary)
final class PersistentAlarmLibrary: NSObject, PersistentAlarmBridging {
  typealias Resolve = PersistentAlarmResolve
  typealias Reject = PersistentAlarmReject

  private static var runtime: AlarmRuntime { .shared }

  @MainActor static func start() { runtime.start() }

  @MainActor static func receiveReactions() { runtime.receiveReactions() }

  static func connect(_ owner: Any, listener: @escaping (String) -> Void) {
    runtime.listen(owner as AnyObject, listener)
    // An app that sets its own delegate while it launches replaces the one of the library.
    DispatchQueue.main.async { runtime.receiveReactions() }
    runtime.process()
  }

  static func scheduleAlarm(
    _ options: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in try api.scheduleAlarm(options) }
  }

  static func scheduleReminder(
    _ options: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in try api.scheduleReminder(options) }
  }

  static func complete(
    _ id: String, occurrence: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { engine, _ in
      try engine.complete(id, occurrence, source: .app)
      return nil
    }
  }

  static func undoComplete(
    _ id: String, occurrence: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { engine, _ in
      try engine.undoComplete(id, occurrence)
      return nil
    }
  }

  static func snooze(
    _ id: String, minutes: Double, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in
      try api.snooze(id, minutes: minutes)
      return nil
    }
  }

  static func stopRinging(_ resolve: @escaping Resolve, reject: @escaping Reject) {
    answer(resolve, reject) { engine, _ in
      try engine.stop(source: .app)
      return nil
    }
  }

  static func cancel(
    _ id: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { engine, _ in
      try engine.cancel(id)
      return nil
    }
  }

  static func getScheduled(_ resolve: @escaping Resolve, reject: @escaping Reject) {
    answer(resolve, reject) { _, api in try api.getScheduled() }
  }

  static func getEvents(
    _ limit: Double, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in try api.getEvents(limit: limit) }
  }

  static func acknowledgeEvents(
    _ eventIds: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in
      try api.acknowledgeEvents(eventIds)
      return nil
    }
  }

  static func getReliability(_ resolve: @escaping Resolve, reject: @escaping Reject) {
    answer(resolve, reject) { _, api in try api.getReliability() }
  }

  static func runTest(
    _ options: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    answer(resolve, reject) { _, api in try api.runTest(options) }
  }

  static func openSettings(
    _ target: String, resolve: @escaping Resolve, reject: @escaping Reject
  ) {
    DispatchQueue.main.async {
      runtime.openSettings(target) { finish($0.map { nil }, resolve, reject) }
    }
  }

  static func requestNotificationPermission(_ resolve: @escaping Resolve, reject: @escaping Reject) {
    runtime.requestNotificationPermission { finish($0.map { $0 }, resolve, reject) }
  }

  static func requestAlarmPermission(_ resolve: @escaping Resolve, reject: @escaping Reject) {
    runtime.requestAlarmPermission { finish($0.map { $0 }, resolve, reject) }
  }

  private static func answer(
    _ resolve: @escaping Resolve,
    _ reject: @escaping Reject,
    _ work: @escaping (AlarmEngine, LibraryApi) throws -> String?
  ) {
    runtime.call(work) { finish($0, resolve, reject) }
  }

  private static func finish(
    _ result: Result<String?, Error>,
    _ resolve: Resolve,
    _ reject: Reject
  ) {
    switch result {
    case .success(let value):
      resolve(value)
    case .failure(let error):
      let readable = ApiError(error)
      reject(readable.code, readable.message, error)
    }
  }
}
