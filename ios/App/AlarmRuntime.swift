import Foundation
import UIKit
import UserNotifications
import os

/// Everything that lives as long as the process of the app.
///
/// iOS starts the app in the background when the user reacts to a notification. That has to work
/// long before React Native is ready, so nothing in here needs JavaScript.
///
/// `@unchecked`, because the state is only touched on `queue`.
final class AlarmRuntime: @unchecked Sendable {
  static let shared = AlarmRuntime()

  private struct Parts {
    let engine: AlarmEngine
    let api: LibraryApi
  }

  private struct SystemClock: EngineClock {
    func now() -> Instant { Instant(Date()) }
    func zone() -> TimeZone { .current }
  }

  /// The engine expects one call after the other.
  private let queue = DispatchQueue(label: "persistent-alarm", qos: .userInitiated)
  private let center = UNUserNotificationCenter.current()
  private let log = Logger(subsystem: "persistent-alarm", category: "runtime")
  private let sounds = SoundFiles()
  private let texts = Texts { name, english in
    Bundle.main.localizedString(forKey: name, value: english, table: nil)
  }
  private let alarms: AlarmSystem

  // Only used on `queue`.
  private var parts: Parts?
  private var waitingForUnlock: [(AlarmEngine) -> Void] = []
  private var listener: ((String) -> Void)?
  private weak var listenerOwner: AnyObject?

  private init() {
    #if canImport(AlarmKit)
      if #available(iOS 26.0, *) {
        alarms = AlarmKitSupport.alarms { [texts, sounds] in
          AlarmKitSystem(texts: texts, soundFile: sounds.file)
        }
        return
      }
    #endif
    alarms = NoAlarms()
  }

  // Start

  /// Called once while the app launches.
  @MainActor
  func start() {
    receiveReactions()
    // Whatever happened in the meantime is found out now, and the supply is filled up again.
    let reasons = [
      UIApplication.willEnterForegroundNotification,
      UIApplication.significantTimeChangeNotification,
      UIApplication.protectedDataDidBecomeAvailableNotification,
      .NSSystemTimeZoneDidChange,
      .NSSystemClockDidChange,
    ]
    for reason in reasons {
      NotificationCenter.default.addObserver(forName: reason, object: nil, queue: nil) { _ in
        self.process()
      }
    }
    process()
  }

  /// Puts the library in front of the current delegate of the notification center. Safe to repeat.
  @MainActor
  func receiveReactions() {
    let delegate = NotificationDelegate.inFront(
      of: center.delegate,
      onShown: { self.process() },
      onReaction: { info, reaction, completion in
        let onMain = DispatchWorkItem(block: completion)
        self.handle(info, reaction) { DispatchQueue.main.async(execute: onMain) }
      }
    )
    if let delegate { center.delegate = delegate }
  }

  func process() {
    execute {
      do {
        try self.open().engine.process()
      } catch {
        self.log.error("Processing failed: \(error)")
      }
    }
  }

  /// iOS did not answer or refused something. One more try brings the phone up to date, unless iOS
  /// still does not answer. `process` never leads to another one.
  private func tryAgain(after error: Error) {
    if ApiError(error).code == "E_INTERNAL" { process() }
  }

  // Reactions of the user

  private func handle(
    _ info: NotificationInfo,
    _ reaction: NotificationReaction,
    completion: @escaping () -> Void
  ) {
    let (id, occurrence, seen) = (info.id, info.occurrence, info.seen)
    react(completion) { engine in
      switch reaction {
      case .opened:
        try engine.stop(source: .notification, id: id, occurrence: occurrence, seen: seen)
      case .dismissed:
        try engine.dismissed(id, occurrence, seen: seen)
      case .snooze:
        let minutes = info.snoozeMinutes ?? AlarmEngine.defaultSnoozeMinutes
        try engine.snooze(id, occurrence, minutes: minutes, source: .notification, seen: seen)
      case .act(let actionId):
        try engine.act(
          id, occurrence, actionId: actionId,
          completesHint: info.completingActions.contains(actionId), source: .notification,
          seen: seen
        )
      }
    }
  }

  /// A reaction on an alarm of AlarmKit. Returns when everything is stored and planned.
  func handle(_ reaction: AlarmReaction, id: String, occurrence: String?) async {
    await withCheckedContinuation { continuation in
      react({ continuation.resume() }) { try $0.reactToAlarm(id, occurrence, reaction) }
    }
  }

  private func react(
    _ completion: @escaping () -> Void,
    _ work: @escaping (AlarmEngine) throws -> Void
  ) {
    let attempt = { (engine: AlarmEngine) in
      do {
        try work(engine)
      } catch {
        self.log.error("A reaction was not finished: \(error)")
        self.tryAgain(after: error)
      }
    }
    execute {
      do {
        attempt(try self.open().engine)
      } catch {
        // After a restart the database stays closed until the phone is unlocked for the first time.
        self.waitingForUnlock.append(attempt)
        self.log.error("A reaction has to wait: \(error)")
      }
      completion()
    }
  }

  // Requests of the app

  /// Runs `work` on the queue of the library.
  func call<T>(
    _ work: @escaping (AlarmEngine, LibraryApi) throws -> T,
    _ done: @escaping (Result<T, Error>) -> Void
  ) {
    execute {
      let result = Result {
        let parts = try self.open()
        return try work(parts.engine, parts.api)
      }
      if case .failure(let error) = result { self.tryAgain(after: error) }
      done(result)
    }
  }

  /// `listener` gets every new event as JSON, as long as `owner` exists.
  func listen(_ owner: AnyObject, _ listener: @escaping (String) -> Void) {
    queue.async {
      self.listenerOwner = owner
      self.listener = listener
    }
  }

  func requestNotificationPermission(_ done: @escaping (Result<String, Error>) -> Void) {
    center.getNotificationSettings { settings in
      if settings.authorizationStatus != .notDetermined {
        return done(.success(settings.allowsNotifications ? "granted" : "blocked"))
      }
      self.center.requestAuthorization(options: [.alert, .sound]) { granted, error in
        if let error { return done(.failure(error)) }
        self.process()
        // iOS asks only once. After a refusal only the settings help.
        done(.success(granted ? "granted" : "blocked"))
      }
    }
  }

  func requestAlarmPermission(_ done: @escaping (Result<String, Error>) -> Void) {
    #if canImport(AlarmKit)
      if #available(iOS 26.0, *), let alarms = alarms as? AlarmKitSystem {
        Task {
          do {
            let access = try await alarms.requestAccess()
            self.process()
            done(.success(self.permission(access)))
          } catch {
            done(.failure(error))
          }
        }
        return
      }
    #endif
    done(.success(permission(alarms.access())))
  }

  private func permission(_ access: AlarmAccess) -> String {
    switch access {
    case .allowed: return "granted"
    case .notDetermined: return "denied"
    case .denied: return "blocked"
    case .unsupported: return "unsupported"
    case .notDeclared:
      log.error("NSAlarmKitUsageDescription is missing in the Info.plist, so no alarm can ring")
      return "unsupported"
    }
  }

  @MainActor
  func openSettings(_ target: String, _ done: @escaping (Result<Void, Error>) -> Void) {
    do {
      let address: String
      if #available(iOS 16.0, *), try SettingsPage(target) == .notifications {
        address = UIApplication.openNotificationSettingsURLString
      } else {
        _ = try SettingsPage(target)
        address = UIApplication.openSettingsURLString
      }
      UIApplication.shared.open(URL(string: address)!) { isOpen in
        let error = ApiError(code: "E_INTERNAL", message: "No settings page could be opened")
        done(isOpen ? .success(()) : .failure(error))
      }
    } catch {
      done(.failure(error))
    }
  }

  // Helpers

  /// Runs `work` on the queue. iOS lets the app finish it when the user leaves the app meanwhile,
  /// also when it still has to wait for its turn.
  private func execute(_ work: @escaping () -> Void) {
    let activity = BackgroundActivity()
    queue.async {
      work()
      activity.end()
    }
  }

  private func open() throws -> Parts {
    if let parts { return parts }
    let folder = try FileManager.default.url(
      for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
    )
    let (database, wasDamaged) = try Database.open(
      in: folder.appendingPathComponent("persistent-alarm")
    )
    do { try sounds.install() } catch { log.error("The sound is missing: \(error)") }

    let clock = SystemClock()
    let notifications = NotificationCenterSystem(
      center: center,
      texts: texts,
      allowed: { try self.settings().allowsNotifications },
      soundFile: sounds.file
    )
    let engine = AlarmEngine(
      store: AlarmStore(database),
      notifications: notifications,
      alarms: alarms,
      clock: clock,
      onEvents: { events in
        PersistentAlarmNative.deliver(events)
        guard self.listenerOwner != nil, let listener = self.listener else { return }
        events.forEach { listener(Json.text($0.json)) }
      }
    )
    let api = LibraryApi(engine: engine, clock: clock, texts: texts.test, status: status)
    let parts = Parts(engine: engine, api: api)
    self.parts = parts
    if wasDamaged { try engine.degraded(nil, nil, reason: "storage-damaged") }
    let waiting = waitingForUnlock
    waitingForUnlock = []
    waiting.forEach { $0(engine) }
    return parts
  }

  private func settings() throws -> UNNotificationSettings {
    try waitForSystem { center.getNotificationSettings(completionHandler: $0) }
  }

  private func status() throws -> SystemStatus {
    let settings = try settings()
    return SystemStatus(
      notificationsAllowed: settings.allowsNotifications,
      canAskForNotifications: settings.authorizationStatus == .notDetermined,
      notificationsVisible: settings.alertSetting != .disabled
        && settings.lockScreenSetting != .disabled
        && settings.scheduledDeliverySetting != .enabled,
      soundAllowed: settings.soundSetting == .enabled,
      timeSensitive: timeSensitive(settings),
      alarms: alarms.access(),
      receivesReactions: center.delegate is NotificationDelegate,
      hasSoundFile: { self.sounds.file(for: $0) != nil }
    )
  }

  private func timeSensitive(_ settings: UNNotificationSettings) -> SystemStatus.Setting {
    switch settings.timeSensitiveSetting {
    case .enabled: return .on
    case .notSupported: return .missing
    default: return .off
    }
  }
}

extension UNNotificationSettings {
  fileprivate var allowsNotifications: Bool {
    switch authorizationStatus {
    case .authorized, .provisional, .ephemeral: return true
    default: return false
    }
  }
}

/// Asks iOS for time while the app is in the background.
private final class BackgroundActivity {
  private var identifier = UIBackgroundTaskIdentifier.invalid

  init() {
    identifier = UIApplication.shared.beginBackgroundTask(withName: "persistent-alarm") {
      self.end()
    }
  }

  func end() {
    UIApplication.shared.endBackgroundTask(identifier)
  }
}
