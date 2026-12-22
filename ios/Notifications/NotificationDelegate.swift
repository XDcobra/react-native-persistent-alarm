import Foundation
import UserNotifications

/// Receives the reactions on notifications of the library and passes on everything else.
///
/// iOS has room for a single delegate. This one takes that place and remembers the delegate that was
/// there before, so the app and other libraries still get everything that belongs to them.
final class NotificationDelegate: NSObject, UNUserNotificationCenterDelegate {
  typealias ReactionHandler =
    (NotificationInfo, NotificationReaction, _ completion: @escaping () -> Void) -> Void

  /// All delegates that were ever set. The center does not keep its delegate alive, and another
  /// library may have remembered an older one to pass its notifications on to it.
  private static var all: [NotificationDelegate] = []

  private weak var next: UNUserNotificationCenterDelegate?
  private let onShown: () -> Void
  private let onReaction: ReactionHandler
  /// Set while a call is passed on. Two delegates that point at each other would never end.
  private var isPassingOn = false

  private init(
    next: UNUserNotificationCenterDelegate?,
    onShown: @escaping () -> Void,
    onReaction: @escaping ReactionHandler
  ) {
    self.next = next
    self.onShown = onShown
    self.onReaction = onReaction
  }

  /// The delegate that has to be set to put the library in front of `current`. Nil when it already
  /// is there.
  static func inFront(
    of current: UNUserNotificationCenterDelegate?,
    onShown: @escaping () -> Void,
    onReaction: @escaping ReactionHandler
  ) -> NotificationDelegate? {
    if current is NotificationDelegate { return nil }
    if let current, let known = all.first(where: { $0.next === current }) { return known }
    let delegate = NotificationDelegate(next: current, onShown: onShown, onReaction: onReaction)
    all.append(delegate)
    return delegate
  }

  /// iOS asks which optional methods exist. This one only makes sense when the app has it.
  override func responds(to selector: Selector!) -> Bool {
    let openSettings = #selector(
      UNUserNotificationCenterDelegate.userNotificationCenter(_:openSettingsFor:)
    )
    if selector == openSettings { return next?.responds(to: selector) ?? false }
    return super.responds(to: selector)
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    willPresent notification: UNNotification,
    withCompletionHandler completionHandler:
      @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    if NotificationInfo(notification.request) != nil {
      completionHandler([.banner, .list, .sound])
      onShown()
      return
    }
    let isAnswered = passOn {
      $0.userNotificationCenter?(
        center, willPresent: notification, withCompletionHandler: completionHandler
      ) != nil
    }
    // The same as without this library: an app that is open shows nothing unless it wants to.
    if !isAnswered { completionHandler([]) }
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    didReceive response: UNNotificationResponse,
    withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    if let info = NotificationInfo(response.notification.request) {
      if let reaction = NotificationReaction(actionIdentifier: response.actionIdentifier) {
        onReaction(info, reaction, completionHandler)
      } else {
        completionHandler()
      }
      return
    }
    let isAnswered = passOn {
      $0.userNotificationCenter?(
        center, didReceive: response, withCompletionHandler: completionHandler
      ) != nil
    }
    if !isAnswered { completionHandler() }
  }

  func userNotificationCenter(
    _ center: UNUserNotificationCenter,
    openSettingsFor notification: UNNotification?
  ) {
    _ = passOn { $0.userNotificationCenter?(center, openSettingsFor: notification) != nil }
  }

  /// Returns false when nobody was there to take the call.
  private func passOn(_ call: (UNUserNotificationCenterDelegate) -> Bool) -> Bool {
    guard let next, !isPassingOn else { return false }
    isPassingOn = true
    defer { isPassingOn = false }
    return call(next)
  }
}
