import Foundation

extension PersistentAlarmNative {
  /// Like `complete` in JavaScript. Returns false when nothing changed: the occurrence is completed
  /// already, or the phone does not know the item or the occurrence.
  ///
  /// When it returns, everything is stored and the planned notifications and alarms are up to date.
  /// Throws only when the phone could not do that. When iOS did not answer, the change is stored all
  /// the same, and the library tries once more to bring the notifications and alarms up to date.
  @discardableResult
  public static func complete(_ id: String, occurrence: String) async throws -> Bool {
    try await change { try $0.complete(id, occurrence, source: .app) }
  }

  /// Like `undoComplete` in JavaScript. Returns false when nothing changed: the occurrence is not
  /// completed, or the phone does not know the item or the occurrence.
  @discardableResult
  public static func undoComplete(_ id: String, occurrence: String) async throws -> Bool {
    try await change { try $0.undoComplete(id, occurrence) }
  }

  private static func change(
    _ work: @escaping (AlarmEngine) throws -> Bool
  ) async throws -> Bool {
    try await withCheckedThrowingContinuation { continuation in
      AlarmRuntime.shared.call({ engine, _ in try ifKnown { try work(engine) } }) {
        continuation.resume(with: $0)
      }
    }
  }
}
