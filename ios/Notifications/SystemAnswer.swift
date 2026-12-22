import Foundation

struct SystemTimeout: Error, CustomStringConvertible {
  var description: String { "iOS did not answer in time" }
}

/// Waits for a system function that answers through a callback, so the engine can work step by step.
/// Must not be used on the main thread, because some answers arrive there.
func waitForSystem<T>(_ start: (@escaping @Sendable (T) -> Void) -> Void) throws -> T {
  let answer = Answer<T>()
  start { answer.set($0) }
  return try answer.wait()
}

/// The same for a function that is `async`.
func waitForSystem<T>(_ work: @escaping () async throws -> T) throws -> T {
  let result: Result<T, Error> = try waitForSystem { done in
    Task.detached {
      do { done(.success(try await work())) } catch { done(.failure(error)) }
    }
  }
  return try result.get()
}

private final class Answer<T>: @unchecked Sendable {
  private let arrived = DispatchSemaphore(value: 0)
  private let lock = NSLock()
  private var value: T?

  func set(_ value: T) {
    lock.withLock { self.value = value }
    arrived.signal()
  }

  func wait() throws -> T {
    guard arrived.wait(timeout: .now() + 10) == .success, let value = lock.withLock({ value })
    else { throw SystemTimeout() }
    return value
  }
}
