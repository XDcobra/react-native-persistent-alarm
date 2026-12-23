import Foundation

/// For native code of the app that has to work while React Native is not running, for example a
/// widget on the home screen.
///
/// It is not called `PersistentAlarm`, because the module has that name already.
public enum PersistentAlarmNative {
  /// An event as JavaScript gets it. The types and sources are the same strings.
  public struct Event: Equatable, Sendable {
    public let eventId: String
    public let type: String
    /// Nil when the event concerns all items.
    public let id: String?
    public let occurrence: String?
    /// When it happened, in milliseconds since 1970.
    public let at: Int64
    /// `app` is the answer to a call of the app, from JavaScript or from here.
    public let source: String?
    public let actionId: String?

    init(_ event: AlarmEvent) {
      eventId = event.eventId
      type = event.type.rawValue
      id = event.id
      occurrence = event.occurrence
      at = event.at.millis
      source = event.source?.rawValue
      actionId = event.actionId
    }
  }

  /// What `addListener` returns. Only needed to remove the listener again.
  public struct ListenerToken: Hashable, Sendable {
    fileprivate let number: Int
  }

  private static let listeners = Listeners()

  /// Calls `listener` for every event as long as the process lives. iOS starts the app in the
  /// background for a tap on a notification, so add it in
  /// `application:didFinishLaunchingWithOptions:`. JavaScript gets the events as well.
  ///
  /// It runs on the queue of the library, so it has to be quick. The event is stored already.
  @discardableResult
  public static func addListener(_ listener: @escaping @Sendable (Event) -> Void) -> ListenerToken {
    listeners.add(listener)
  }

  public static func removeListener(_ token: ListenerToken) {
    listeners.remove(token)
  }

  static func deliver(_ events: [AlarmEvent]) {
    for event in events.map(Event.init) {
      for listener in listeners.all { listener(event) }
    }
  }

  /// For native code it is no error when the phone does not know the item or the occurrence.
  static func ifKnown(_ change: () throws -> Bool) throws -> Bool {
    do { return try change() } catch is EngineError { return false }
  }
}

/// `@unchecked`, because the state is only touched while the lock is held.
private final class Listeners: @unchecked Sendable {
  typealias Token = PersistentAlarmNative.ListenerToken
  typealias Listener = @Sendable (PersistentAlarmNative.Event) -> Void

  private let lock = NSLock()
  private var entries: [(token: Token, listener: Listener)] = []
  private var count = 0

  /// In the order in which they were added.
  var all: [Listener] { lock.withLock { entries.map(\.listener) } }

  func add(_ listener: @escaping Listener) -> Token {
    lock.withLock {
      count += 1
      let token = Token(number: count)
      entries.append((token, listener))
      return token
    }
  }

  func remove(_ token: Token) {
    lock.withLock { entries.removeAll { $0.token == token } }
  }
}
