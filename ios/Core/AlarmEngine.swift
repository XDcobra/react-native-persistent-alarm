import Foundation

/// A request that cannot be fulfilled. `code` reaches JavaScript.
struct EngineError: Error, Equatable {
  enum Code: String {
    case unknownId = "E_UNKNOWN_ID"
    case unknownOccurrence = "E_UNKNOWN_OCCURRENCE"
    case noFutureOccurrence = "E_NO_FUTURE_OCCURRENCE"
    case nothingToSnooze = "E_NOTHING_TO_SNOOZE"
  }

  let code: Code
  let message: String
}

struct ScheduleOutcome: Equatable {
  let spec: ItemSpec
  let next: PlannedTrigger?
  let coverage: Coverage
  let failure: String?
}

/// A trigger that the user has reacted to, so it was certainly shown.
struct SeenTrigger: Equatable {
  let id: String
  let occurrence: String
  /// When it was planned.
  let at: Instant
  let system: TriggerSystem
}

/// The buttons of an alarm of AlarmKit.
enum AlarmReaction: Equatable {
  private static let actionPrefix = "action:"

  case stop
  case snooze
  case act(String)

  /// AlarmKit stores a text with the alarm and hands it back.
  init?(text: String) {
    switch text {
    case "stop": self = .stop
    case "snooze": self = .snooze
    default:
      guard text.hasPrefix(AlarmReaction.actionPrefix) else { return nil }
      self = .act(String(text.dropFirst(AlarmReaction.actionPrefix.count)))
    }
  }

  var text: String {
    switch self {
    case .stop: return "stop"
    case .snooze: return "snooze"
    case .act(let id): return AlarmReaction.actionPrefix + id
    }
  }
}

/// All state transitions of the library.
///
/// iOS runs no code when a notification is shown. So every call first finds out what was shown since
/// the last one and records it under the time at which it happened. Only then the call itself
/// changes something. Completing and taking it back do not wait for that when iOS gives no answer,
/// see `perform`. Every transition follows the same order: store the event and the new state in
/// one transaction, bring the registered triggers up to date, and only then show something. A crash
/// at any point leaves a state from which `process` continues.
///
/// The class knows neither UserNotifications nor AlarmKit, see `NotificationSystem` and
/// `AlarmSystem`. All calls have to come from one queue.
final class AlarmEngine {
  /// An alarm of AlarmKit without a reaction counts as over after this time.
  static let alarmSeconds: Int64 = 10 * 60
  /// Without AlarmKit an alarm is over when the sound of its last repeat has ended.
  static let nudgedSeconds = Int64(SupplyPlanner.nudges + 1) * 60

  /// Only used when the item was replaced by one without a snooze button.
  static let defaultSnoozeMinutes = 10
  private static let keptOccurrences = 200
  private static let maxAttempts = 5

  private let store: AlarmStore
  private let notifications: NotificationSystem
  private let alarms: AlarmSystem
  private let clock: EngineClock
  private let registrar: Registrar
  private let onEvents: ([AlarmEvent]) -> Void
  /// Items that could not be processed. The problem is reported once.
  private var failing: Set<String> = []

  init(
    store: AlarmStore,
    notifications: NotificationSystem,
    alarms: AlarmSystem,
    clock: EngineClock,
    onEvents: @escaping ([AlarmEvent]) -> Void
  ) {
    self.store = store
    self.notifications = notifications
    self.alarms = alarms
    self.clock = clock
    self.onEvents = onEvents
    registrar = Registrar(store: store, notifications: notifications, alarms: alarms, clock: clock)
  }

  // Requests of the app

  /// Adds an item or replaces the item with the same id.
  ///
  /// Stages in the past do not fire. The state of an occurrence that exists in the old and in the
  /// new schedule is kept, so a completed occurrence stays completed.
  func schedule(_ spec: ItemSpec) throws -> ScheduleOutcome {
    let (_, sync) = try perform { now in
      try change { tx in
        try store(tx, spec, now: now)
        try checkFuture(tx, spec, now: now)
      }
    }
    let item = try store.transaction { try $0.item(spec.id) }
    return ScheduleOutcome(
      spec: spec,
      next: item.flatMap { next($0) },
      coverage: sync.coverage[spec.id] ?? Coverage(),
      failure: sync.failure
    )
  }

  private func store(_ tx: AlarmStore.Transaction, _ spec: ItemSpec, now: Instant) throws {
    // An unreadable item is replaced like a missing one.
    let old = try? tx.item(spec.id)
    if old?.spec == spec { return }
    let zone = spec.timeZone.zone(device: clock.zone())
    try tx.putItem(spec, activeFrom: OccurrenceCalculator.localUntil(now, zone), now: now)
    guard let old, var open = old.state.open else { return }
    let isKept =
      old.spec.kind == spec.kind
      && OccurrenceCalculator.find(spec.schedule, open.key, zone) != nil
    if isKept {
      // Past stages count as shown. An alarm that rings goes on until somebody reacts.
      open.progressAt = now
      try tx.putOccurrence(spec.id, open, now: now)
      return
    }
    try tx.addEvent(
      AlarmEvent(
        type: .expired, id: spec.id, occurrence: open.key, at: now, plannedAt: open.startedAt,
        reason: "replaced"
      )
    )
    try close(tx, spec.id, open.key, .expired, startedAt: open.startedAt)
  }

  private func checkFuture(_ tx: AlarmStore.Transaction, _ spec: ItemSpec, now: Instant) throws {
    let state = try item(tx, spec.id).state
    let zone = spec.timeZone.zone(device: clock.zone())
    let future = OccurrenceCalculator.next(spec.schedule, now, zone)
    if future == nil && state.open == nil {
      throw EngineError(
        code: .noFutureOccurrence,
        message: "The schedule of \"\(spec.id)\" has no occurrence in the future"
      )
    }
    if let future, CatchUp.chain(of: spec, key: future.key, start: future.at, zone).isEmpty,
      TriggerPlanner.next(spec, state, now: now, deviceZone: clock.zone()) == nil
    {
      throw EngineError(
        code: .noFutureOccurrence,
        message: "The first stage of \"\(spec.id)\" would start after the next occurrence"
      )
    }
  }

  /// Removes an item. Events that the app has not received yet stay.
  func cancel(_ id: String) throws {
    try perform { _ in
      try stopAlarms(of: id)
      try change { try $0.deleteItem(id) }
    }
  }

  /// Completes an occurrence. Returns true when this call was the one that completed it.
  ///
  /// Works for an occurrence in the future too, which then does not fire.
  @discardableResult
  func complete(
    _ id: String,
    _ occurrence: String,
    source: EventSource,
    actionId: String? = nil
  ) throws -> Bool {
    try perform(evenWithoutAnswer: true) {
      try complete(id, occurrence, source, actionId, now: $0)
    }.0
  }

  private func complete(
    _ id: String,
    _ occurrence: String,
    _ source: EventSource,
    _ actionId: String?,
    now: Instant
  ) throws -> Bool {
    let (key, isFirst) = try change { tx in
      let key = try knownOccurrence(item(tx, id), occurrence)
      let isFirst = try tx.markCompleted(id, key, now: now)
      if isFirst {
        try tx.addEvent(
          AlarmEvent(
            type: .completed, id: id, occurrence: key, at: now, source: source, actionId: actionId
          )
        )
      }
      try tx.deleteWaiting(id, occurrence: key)
      return (key, isFirst)
    }
    try registrar.withdraw(id, key, after: now)
    try stopAlarms(of: id, key)
    return isFirst
  }

  /// Takes a completion back. Stages that are still in the future are planned again. Nothing fires
  /// right away. Returns false when the occurrence was not completed.
  @discardableResult
  func undoComplete(_ id: String, _ occurrence: String) throws -> Bool {
    try perform(evenWithoutAnswer: true) { now in
      try change { try reopen($0, id, occurrence, now: now) }
    }.0
  }

  private func reopen(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    _ occurrence: String,
    now: Instant
  ) throws -> Bool {
    let item = try item(tx, id)
    let key = try knownOccurrence(item, occurrence)
    guard var state = item.state.occurrences[key], state.status == .completed else { return false }
    let zone = item.spec.timeZone.zone(device: clock.zone())
    state.startedAt =
      state.startedAt ?? OccurrenceCalculator.find(item.spec.schedule, key, zone)?.at
    try tx.addEvent(AlarmEvent(type: .reopened, id: id, occurrence: key, at: now, source: .app))
    if let startedAt = state.startedAt, startedAt > now {
      try tx.deleteOccurrence(id, key)
      return true
    }
    let end = CatchUp.end(of: item.spec, key: key, zone)
    let isOver = state.startedAt == nil || end.map { $0 <= now } ?? false
    state.status = item.spec.kind == .alarm ? .ended : isOver ? .expired : .open
    state.progressAt = now
    try tx.putOccurrence(id, state, now: now)
    return true
  }

  /// Moves the next trigger of the running occurrence. The chain goes on afterwards. With
  /// `occurrence` only when that one is running, so an old notification never moves the next one.
  @discardableResult
  func snooze(
    _ id: String,
    _ occurrence: String? = nil,
    minutes: Int,
    source: EventSource,
    seen: SeenTrigger? = nil
  ) throws -> Instant {
    try perform(seen: seen) { now in
      let until = now.adding(minutes: minutes)
      let key = try change { tx -> String in
        guard var open = try item(tx, id).state.open,
          occurrence == nil || open.key == occurrence
        else {
          throw EngineError(
            code: .nothingToSnooze,
            message: "\"\(id)\" has no running occurrence that could be snoozed"
          )
        }
        try tx.addEvent(
          AlarmEvent(
            type: .snoozed, id: id, occurrence: open.key, at: now, source: source, until: until
          )
        )
        open.snoozedUntil = until
        open.ringing = nil
        try tx.putOccurrence(id, open, now: now)
        try tx.deleteWaiting(id)
        return open.key
      }
      try stopAlarms(of: id, key)
      return until
    }.0
  }

  /// Stops everything that rings at the moment, or only the given occurrence. Never completes
  /// anything. Returns false when nothing was ringing.
  @discardableResult
  func stop(
    source: EventSource,
    id: String? = nil,
    occurrence: String? = nil,
    seen: SeenTrigger? = nil
  ) throws -> Bool {
    try perform(seen: seen) { now in
      var stopped = false
      for item in try items() where id == nil || item.spec.id == id {
        guard let open = item.state.open, open.ringing != nil,
          occurrence == nil || open.key == occurrence
        else { continue }
        try change { try endRinging($0, item.spec, open, .stopped, source, at: now) }
        try stopAlarms(of: item.spec.id, open.key)
        stopped = true
      }
      return stopped
    }.0
  }

  func items() throws -> [StoredItem] {
    try readItems().items
  }

  func next(_ item: StoredItem) -> PlannedTrigger? {
    TriggerPlanner.next(item.spec, item.state, now: clock.now(), deviceZone: clock.zone())
  }

  /// The oldest undelivered events. They stay stored until `acknowledge` is called.
  func events(limit: Int) throws -> [StoredEvent] {
    try store.transaction { try $0.events(limit: limit) }
  }

  func acknowledge(_ eventIds: [String]) throws {
    try store.transaction { try $0.deleteEvents(eventIds) }
  }

  // Reactions on a notification or an alarm

  /// The user tapped an action. `completesHint` is used when the item was replaced and no longer
  /// has this action.
  func act(
    _ id: String,
    _ occurrence: String,
    actionId: String,
    completesHint: Bool,
    source: EventSource,
    seen: SeenTrigger? = nil
  ) throws {
    let spec = (try? store.transaction { try $0.item(id) })?.spec
    let completes = spec?.actions.first { $0.id == actionId }?.completes ?? completesHint
    try perform(seen: seen, evenWithoutAnswer: completes) { now in
      guard let item = try store.transaction({ try $0.item(id) }) else { return }
      if completes {
        _ = try complete(id, occurrence, source, actionId, now: now)
        return
      }
      try change { tx in
        // One event per shown stage, even when the button is tapped twice.
        let shownAt = item.state.occurrences[occurrence]?.progressAt?.millis ?? 0
        try tx.addEvent(
          AlarmEvent(
            type: .action, id: id, occurrence: occurrence, at: now, source: source,
            actionId: actionId
          ),
          dedupeKey: "action|\(id)|\(occurrence)|\(actionId)|\(shownAt)"
        )
        if let open = item.state.open, open.key == occurrence, open.ringing != nil {
          try endRinging(tx, item.spec, open, nil, source, at: now)
        }
      }
      try stopAlarms(of: id, occurrence)
    }
  }

  /// The user swiped the notification away.
  func dismissed(_ id: String, _ occurrence: String, seen: SeenTrigger? = nil) throws {
    try perform(seen: seen) { now in
      try change { tx in
        guard let item = try tx.item(id) else { return }
        if let open = item.state.open, open.key == occurrence, open.ringing != nil {
          try endRinging(tx, item.spec, open, .dismissed, .notification, at: now)
          return
        }
        try tx.addEvent(
          AlarmEvent(
            type: .dismissed, id: id, occurrence: occurrence, at: now, source: .notification
          )
        )
      }
    }
  }

  /// The user touched an alarm of AlarmKit. A weekly alarm does not know its occurrence, which is
  /// then the latest one that has started.
  func reactToAlarm(_ id: String, _ occurrence: String?, _ reaction: AlarmReaction) throws {
    guard let item = try store.transaction({ try $0.item(id) }) else { return }
    guard let key = occurrence ?? latestStart(item.spec)?.key else { return }
    let zone = item.spec.timeZone.zone(device: clock.zone())
    let entry = try store.transaction { try $0.registrations() }.first {
      $0.system == .alarm && $0.id == id && $0.occurrence == key
    }
    let plannedAt = entry?.at ?? OccurrenceCalculator.find(item.spec.schedule, key, zone)?.at
    let seen = plannedAt.map {
      SeenTrigger(id: id, occurrence: key, at: $0, system: .alarm)
    }
    switch reaction {
    case .stop:
      try stop(source: .fullScreen, id: id, occurrence: key, seen: seen)
    case .snooze:
      let minutes = item.spec.snoozeMinutes ?? AlarmEngine.defaultSnoozeMinutes
      try snooze(id, key, minutes: minutes, source: .fullScreen, seen: seen)
    case .act(let actionId):
      try act(
        id, key, actionId: actionId, completesHint: true, source: .fullScreen, seen: seen
      )
    }
  }

  func degraded(_ id: String?, _ occurrence: String?, reason: String) throws {
    try change { tx in
      try tx.addEvent(
        AlarmEvent(type: .degraded, id: id, occurrence: occurrence, at: clock.now(), reason: reason)
      )
    }
  }

  // Processing of time

  /// Records what was shown in the meantime, shows what was forgotten and plans what comes next.
  ///
  /// Safe to call at any time and as often as wanted.
  @discardableResult
  func process(seen: SeenTrigger? = nil) throws -> SyncResult {
    try perform(seen: seen) { _ in }.1
  }

  /// Every call goes this way. Even when `work` fails, what was found out before is finished.
  ///
  /// With `evenWithoutAnswer` the work is done although iOS did not answer before, because what the
  /// user did must not get lost. The call still fails, and the next one brings the phone up to date.
  @discardableResult
  private func perform<T>(
    seen: SeenTrigger? = nil,
    evenWithoutAnswer: Bool = false,
    _ work: (Instant) throws -> T
  ) throws -> (T, SyncResult) {
    let now: Instant
    do {
      now = try catchUp(seen: seen)
    } catch {
      if evenWithoutAnswer { _ = try work(clock.now()) }
      throw error
    }
    let result = Result { try work(now) }
    let sync = try finish(now)
    return (try result.get(), sync)
  }

  /// Returns the time up to which the state is now current.
  private func catchUp(seen: SeenTrigger? = nil) throws -> Instant {
    let now = clock.now()
    let shown = try History(
      store: store, notifications: notifications, alarms: alarms, now: now, zone: clock.zone()
    ).shown(seen: seen)
    for id in try store.transaction({ try $0.ids() }) {
      // A single item that cannot be processed must not hold back the others.
      do {
        try change { try advance($0, id, shown[id] ?? [], now: now) }
        failing.remove(id)
      } catch is SpecError {
        // The item stays stored, because another app version may be able to read it.
        try change { tx in
          try tx.addEvent(
            AlarmEvent(type: .degraded, id: id, at: now, reason: "item-unreadable"),
            dedupeKey: "unreadable|\(id)"
          )
        }
      } catch {
        if failing.insert(id).inserted {
          try degraded(id, nil, reason: "processing-failed")
        }
      }
    }
    return now
  }

  /// Goes through everything that happened to an item, moment by moment.
  private func advance(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    _ shown: [ShownTrigger],
    now: Instant
  ) throws {
    guard let item = try tx.item(id) else { return }
    for moment in moments(item, shown, now: now) {
      try endOverdueRinging(tx, id, at: moment.at)
      try step(tx, id, at: moment.at, zone: moment.zone, shown: moment.shown, isReplay: true)
    }
    try endOverdueRinging(tx, id, at: now)
    try step(tx, id, at: now, zone: clock.zone(), shown: nil, isReplay: false)
    try tx.pruneOccurrences(id, keep: AlarmEngine.keptOccurrences)
  }

  private struct Moment {
    let at: Instant
    let zone: TimeZone
    let shown: ShownTrigger?
  }

  /// The triggers that were shown, and for reminders every start of an occurrence, because it ends
  /// the chain of the one before even when nothing was shown.
  private func moments(_ item: StoredItem, _ shown: [ShownTrigger], now: Instant) -> [Moment] {
    var moments = shown.map { Moment(at: $0.at, zone: $0.zone, shown: $0) }
    if item.spec.kind == .reminder {
      let zone = item.spec.timeZone.zone(device: clock.zone())
      let nowLocal = OccurrenceCalculator.localUntil(now, zone)
      let lookBack = nowLocal.adding(seconds: -Int64(CatchUp.lookBackDays) * 86_400)
      let from = max(item.state.effectiveFrom(nowLocal), lookBack)
      let known = Set(shown.map(\.at))
      let open = item.state.open
      moments += OccurrenceCalculator.after(item.spec.schedule, from, zone)
        .prefix { $0.at <= now }
        .filter { start in
          if known.contains(start.at) { return false }
          if let open { return start.key > open.key }
          return item.state.occurrences[start.key] == nil
        }
        .map { Moment(at: $0.at, zone: clock.zone(), shown: nil) }
    }
    return moments.sorted { $0.at < $1.at }
  }

  /// Applies the rules of `CatchUp` for one moment. A replayed moment only records what iOS has
  /// shown. Everything else is handled at the end, for the current time.
  private func step(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    at: Instant,
    zone: TimeZone,
    shown: ShownTrigger?,
    isReplay: Bool
  ) throws {
    guard let item = try tx.item(id) else { return }
    let plan = CatchUp.evaluate(item.spec, item.state, now: at, deviceZone: zone, replay: isReplay)

    for key in plan.reset { try tx.deleteOccurrence(id, key) }
    if let low = plan.activeFromLow, low != item.state.activeFromLow {
      try tx.setActiveFromLow(id, low)
    }
    for closed in plan.expired {
      let wasShown = item.state.occurrences[closed.key]?.progressAt != nil
      let type: EventType = item.spec.kind == .alarm && !wasShown ? .missed : .expired
      try tx.addEvent(
        AlarmEvent(
          type: type, id: id, occurrence: closed.key, at: at, plannedAt: closed.plannedAt
        )
      )
      try close(
        tx, id, closed.key, type == .missed ? .missed : .expired, startedAt: closed.plannedAt
      )
    }
    for closed in plan.missed {
      try tx.addEvent(
        AlarmEvent(
          type: .missed, id: id, occurrence: closed.key, at: at, plannedAt: closed.plannedAt
        )
      )
      try close(tx, id, closed.key, .missed, startedAt: closed.plannedAt)
    }
    if let opened = plan.opened {
      try tx.putOccurrence(
        id,
        OccurrenceState(key: opened.key, status: .open, startedAt: opened.at),
        now: at
      )
    }
    if let shown, let due = plan.due, due.key == shown.occurrence {
      try fire(tx, id, due, at: at, through: shown.system)
    } else if !isReplay {
      if let due = plan.due { try showLate(tx, item.spec, due, now: at) }
      if let due = plan.tooLate { try miss(tx, id, due, now: at) }
    }
  }

  /// A trigger that is due but was not shown by iOS, for example because the supply had run out.
  private func showLate(
    _ tx: AlarmStore.Transaction,
    _ spec: ItemSpec,
    _ due: DueTrigger,
    now: Instant
  ) throws {
    if try notifications.isAllowed() {
      try fire(tx, spec.id, due, at: now, through: .notification)
      try tx.putWaiting(
        spec.id, due.key, stageIndex: due.stageIndex, level: due.level, plannedAt: due.plannedAt
      )
    } else if spec.kind == .alarm {
      try miss(tx, spec.id, due, now: now)
    } else {
      try tx.addEvent(
        AlarmEvent(
          type: .degraded, id: spec.id, occurrence: due.key, at: now, plannedAt: due.plannedAt,
          stage: due.stageIndex, level: due.level, reason: "notifications-disabled"
        )
      )
      try tx.putOccurrence(spec.id, state(due, at: now), now: now)
    }
  }

  private func fire(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    _ due: DueTrigger,
    at: Instant,
    through system: TriggerSystem
  ) throws {
    try tx.addEvent(
      AlarmEvent(
        type: .fired, id: id, occurrence: due.key, at: at, plannedAt: due.plannedAt,
        stage: due.stageIndex, repeatIndex: due.repeatIndex, level: due.level,
        merged: due.merged > 0 ? due.merged : nil
      )
    )
    var state = state(due, at: at)
    if due.level == .alarm {
      let seconds = system == .alarm ? AlarmEngine.alarmSeconds : AlarmEngine.nudgedSeconds
      state.ringing = Ringing(until: at.adding(seconds: seconds), system: system)
    }
    try tx.putOccurrence(id, state, now: at)
  }

  private func state(_ due: DueTrigger, at: Instant) -> OccurrenceState {
    OccurrenceState(
      key: due.key,
      status: .open,
      startedAt: due.startedAt,
      progressAt: at,
      stageIndex: due.stageIndex
    )
  }

  /// An alarm that did not ring still leaves a silent notification.
  private func miss(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    _ due: DueTrigger,
    now: Instant
  ) throws {
    try tx.addEvent(
      AlarmEvent(type: .missed, id: id, occurrence: due.key, at: now, plannedAt: due.plannedAt)
    )
    try tx.setStatus(id, due.key, .missed, now: now)
    try tx.putWaiting(
      id, due.key, stageIndex: due.stageIndex, level: due.level, plannedAt: due.plannedAt,
      missed: true, silent: true
    )
  }

  private func close(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    _ key: String,
    _ status: OccurrenceStatus,
    startedAt: Instant?
  ) throws {
    let now = clock.now()
    if try tx.item(id)?.state.occurrences[key] != nil {
      try tx.setStatus(id, key, status, now: now)
    } else {
      let state = OccurrenceState(key: key, status: status, startedAt: startedAt)
      try tx.putOccurrence(id, state, now: now)
    }
    try tx.deleteWaiting(id, occurrence: key)
  }

  // Ringing

  /// Ends the ringing of `open`. An alarm is over with that, the chain of a reminder goes on.
  private func endRinging(
    _ tx: AlarmStore.Transaction,
    _ spec: ItemSpec,
    _ open: OccurrenceState,
    _ type: EventType?,
    _ source: EventSource?,
    at: Instant
  ) throws {
    if let type {
      try tx.addEvent(
        AlarmEvent(
          type: type, id: spec.id, occurrence: open.key, at: at, stage: open.stageIndex,
          level: .alarm, source: source
        )
      )
    }
    if spec.kind == .alarm {
      // The notification of an alarm that nobody heard stays, all others go.
      try tx.setStatus(spec.id, open.key, type == .timeout ? .missed : .ended, now: at)
      return
    }
    // AlarmKit leaves nothing behind. The reminder stays visible with its actions.
    if type == .stopped && open.ringing?.system == .alarm {
      try tx.putWaiting(
        spec.id, open.key, stageIndex: open.stageIndex, level: .alarm,
        plannedAt: open.progressAt ?? at, silent: true
      )
    }
    var quiet = open
    quiet.ringing = nil
    try tx.putOccurrence(spec.id, quiet, now: at)
  }

  private func endOverdueRinging(
    _ tx: AlarmStore.Transaction,
    _ id: String,
    at: Instant
  ) throws {
    guard let item = try tx.item(id), let open = item.state.open, let ringing = open.ringing,
      ringing.until <= at
    else { return }
    if ringing.system == .alarm,
      try !ringingAlarms(tx.registrations(), of: item, open.key).isEmpty
    {
      return
    }
    try endRinging(tx, item.spec, open, .timeout, nil, at: ringing.until)
  }

  /// Stops what rings for an item, or only for one of its occurrences.
  private func stopAlarms(of id: String, _ occurrence: String? = nil) throws {
    let (item, entries) = try store.transaction { (try? $0.item(id), try $0.registrations()) }
    let ringing: [String]
    if let item, let occurrence {
      ringing = try ringingAlarms(entries, of: item, occurrence)
    } else {
      ringing = try ringingAlarms(entries) { $0.id == id }
    }
    ringing.forEach(alarms.stop)
  }

  private func ringingAlarms(
    _ entries: [Registration],
    of item: StoredItem,
    _ occurrence: String
  ) throws -> [String] {
    // A weekly alarm does not know its occurrence.
    let latest = latestStart(item.spec)?.key
    return try ringingAlarms(entries) {
      $0.id == item.spec.id && ($0.occurrence ?? latest) == occurrence
    }
  }

  private func ringingAlarms(
    _ entries: [Registration],
    where matches: (Registration) -> Bool
  ) throws -> [String] {
    let candidates = entries.filter { $0.system == .alarm && matches($0) }
    if candidates.isEmpty { return [] }
    let present = try alarms.alarms()
    return candidates.map(\.identifier).filter { present[$0] == true }
  }

  /// The latest occurrence that has started, when that was in the last week.
  private func latestStart(_ spec: ItemSpec) -> Occurrence? {
    let zone = spec.timeZone.zone(device: clock.zone())
    let now = OccurrenceCalculator.localUntil(clock.now(), zone)
    let week = now.adding(seconds: -7 * 86_400)
    return Array(OccurrenceCalculator.after(spec.schedule, week, zone).prefix { $0.local <= now })
      .last
  }

  // After a transaction

  /// Brings the triggers up to date first, and only then shows what is waiting.
  private func finish(_ now: Instant) throws -> SyncResult {
    let (items, unreadable) = try readItems()
    let result = try registrar.sync(items, unreadable: unreadable, now: now)
    try reportRegistration(result)
    try showWaiting()
    try tidyUp(items, unreadable)
    return result
  }

  private func reportRegistration(_ result: SyncResult) throws {
    try change { tx in
      let state = result.failure == nil ? "" : "failed"
      if try tx.meta("registration") ?? "" == state { return }
      try tx.setMeta("registration", state)
      if result.failure != nil {
        try tx.addEvent(
          AlarmEvent(type: .degraded, id: nil, at: clock.now(), reason: "registration-failed")
        )
      }
    }
  }

  private func showWaiting() throws {
    for waiting in try store.transaction({ try $0.waiting() }) {
      guard let spec = (try? store.transaction { try $0.item(waiting.id) })?.spec else {
        try change { try $0.deleteWaiting(seq: waiting.seq) }
        continue
      }
      let content = AlertContent(
        spec, occurrence: waiting.occurrence, stageIndex: waiting.stageIndex, repeatIndex: 0,
        level: waiting.level
      )
      do {
        try notifications.prepareActions(for: [content])
        try notifications.show(
          content, plannedAt: waiting.plannedAt, silent: waiting.silent, missed: waiting.missed
        )
        try change { try $0.deleteWaiting(seq: waiting.seq) }
      } catch {
        try change { tx in
          try tx.addEvent(
            AlarmEvent(
              type: .degraded, id: waiting.id, occurrence: waiting.occurrence, at: clock.now(),
              stage: waiting.stageIndex, level: waiting.level, reason: "notification-failed"
            )
          )
          if waiting.attempts + 1 < AlarmEngine.maxAttempts {
            try tx.countAttempt(seq: waiting.seq)
          } else {
            try tx.deleteWaiting(seq: waiting.seq)
          }
        }
      }
    }
  }

  /// Removes notifications that are no longer true. Only the latest one of each item stays.
  private func tidyUp(_ items: [StoredItem], _ unreadable: Set<String>) throws {
    let now = clock.now()
    var latest: Set<String> = []
    var old: [String] = []
    let states = Dictionary(uniqueKeysWithValues: items.map { ($0.spec.id, $0.state) })
    for shown in try notifications.shown().sorted(by: { $0.shownAt > $1.shownAt })
    where !unreadable.contains(shown.id) {
      let state = states[shown.id]?.occurrences[shown.occurrence]
      let isSnoozed = state?.snoozedUntil.map { $0 > now } ?? false
      let stillTrue =
        states[shown.id] != nil && !isSnoozed
        && (state == nil || state?.status == .open || state?.status == .missed)
      if !stillTrue || !latest.insert(shown.id).inserted { old.append(shown.identifier) }
    }
    if !old.isEmpty { notifications.removeShown(old) }
  }

  // Helpers

  private func readItems() throws -> (items: [StoredItem], unreadable: Set<String>) {
    try store.transaction { tx in
      var items: [StoredItem] = []
      var unreadable: Set<String> = []
      for id in try tx.ids() {
        do {
          if let item = try tx.item(id) { items.append(item) }
        } catch is SpecError {
          unreadable.insert(id)
        }
      }
      return (items, unreadable)
    }
  }

  private func item(_ tx: AlarmStore.Transaction, _ id: String) throws -> StoredItem {
    guard let item = try tx.item(id) else {
      throw EngineError(code: .unknownId, message: "Nothing is scheduled with the id \"\(id)\"")
    }
    return item
  }

  private func knownOccurrence(_ item: StoredItem, _ occurrence: String) throws -> String {
    let zone = item.spec.timeZone.zone(device: clock.zone())
    if let key = LocalTimes.parseKey(occurrence).map({ LocalTimes.formatKey($0) }),
      item.state.occurrences[key] != nil
        || OccurrenceCalculator.find(item.spec.schedule, key, zone) != nil
    {
      return key
    }
    throw EngineError(
      code: .unknownOccurrence,
      message: "\"\(item.spec.id)\" has no occurrence \"\(occurrence)\""
    )
  }

  /// Runs a transaction and tells the app about the new events once they are stored.
  @discardableResult
  private func change<T>(_ block: (AlarmStore.Transaction) throws -> T) throws -> T {
    var events: [AlarmEvent] = []
    let result = try store.transaction { tx -> T in
      let result = try block(tx)
      events = tx.events
      return result
    }
    if !events.isEmpty { onEvents(events) }
    return result
  }
}
