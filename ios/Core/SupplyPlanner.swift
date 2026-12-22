import Foundation

/// How many triggers may be registered at most.
struct SupplyLimits: Equatable {
  /// iOS keeps this many notifications per app and silently drops the rest.
  static let system = 64
  /// The library leaves some for the app.
  static let ownShare = 60

  /// Apple does not say how many alarms an app may have, only that there is a limit. This is a
  /// month of a daily alarm. More brings little, because the supply is refilled at every start.
  static let alarms = 32

  var notifications: Int
  /// 0 when AlarmKit cannot be used.
  var alarms: Int

  static func notifications(besides foreignCount: Int) -> Int {
    max(0, min(ownShare, system - foreignCount))
  }
}

/// How far the registered triggers of an item reach.
struct Coverage: Equatable {
  /// The last occurrence up to which every occurrence has at least one trigger.
  var lastOccurrence: String?
  var lastStart: Instant?
  /// Nothing is missing until the schedule ends, or for ever.
  var isComplete = false
  /// A weekly alarm of AlarmKit goes on without the app.
  var isEndless = false
  var hasNextTrigger = true
  /// Whether the next occurrence has all of its triggers.
  var hasNextChain = true
  /// Whether at least one trigger is an alarm of AlarmKit.
  var usesAlarms = false
}

struct SupplyPlan: Equatable {
  var triggers: [Trigger] = []
  var coverage: [String: Coverage] = [:]
}

/// Decides which triggers get one of the few places that iOS offers.
///
/// 1. Every item gets its next trigger.
/// 2. Four fifths of the remaining places go to complete chains in order of time.
/// 3. The rest gives later occurrences their first stage, so the supply reaches further.
enum SupplyPlanner {
  /// Without AlarmKit an alarm is repeated this often, one minute apart.
  static let nudges = 4

  static func plan(
    _ items: [StoredItem],
    now: Instant,
    deviceZone: TimeZone,
    limits: SupplyLimits
  ) -> SupplyPlan {
    var run = PlannerRun(limits)
    var cursors = items.map { item -> Cursor in
      let weekly = limits.alarms > 0 ? weeklyAlarm(item, now: now, deviceZone: deviceZone) : nil
      let endless = weekly.map { run.addWeekly($0) } ?? false
      return Cursor(item, now: now, deviceZone: deviceZone, onlyRunning: endless)
    }

    let byTime = cursors.indices.filter { cursors[$0].head != nil }
      .sorted { cursors[$0].time < cursors[$1].time }
    for index in byTime {
      run.addNext(cursors[index])
    }

    run.reserveForChains()
    while let index = cursors.indices.filter({ cursors[$0].head != nil })
      .min(by: { cursors[$0].time < cursors[$1].time })
    {
      if run.addChain(cursors[index]) { cursors[index].advance() } else { cursors[index].stop() }
    }
    for cursor in cursors where cursor.isExhausted {
      run.plan.coverage[cursor.id, default: Coverage()].isComplete = true
    }
    return run.plan
  }

  /// AlarmKit can repeat an alarm every week on its own. That works only as long as every
  /// occurrence is the same.
  private static func weeklyAlarm(
    _ item: StoredItem,
    now: Instant,
    deviceZone: TimeZone
  ) -> Trigger? {
    let spec = item.spec
    guard
      spec.kind == .alarm, spec.sound != .silent, spec.timeZone == .followDevice,
      case .weekly(let time, let days) = spec.schedule, time.second == 0
    else { return nil }
    let nowKey = LocalTimes.formatKey(OccurrenceCalculator.localUntil(now, deviceZone))
    if item.state.occurrences.keys.contains(where: { $0 > nowKey }) { return nil }
    return Trigger(
      system: .alarm,
      nudge: 0,
      at: now,
      timing: .weekly(time, days: days),
      content: AlertContent(spec, occurrence: nil, stageIndex: 0, repeatIndex: 0, level: .alarm)
    )
  }
}

/// Walks through the upcoming chains of one item.
private struct Cursor {
  let spec: ItemSpec
  let zone: TimeZone
  private let now: Instant
  private var chains: AnySequence<PlannedChain>.Iterator
  private(set) var head: PlannedChain?
  private(set) var isExhausted = false

  var id: String { spec.id }
  var time: Instant { head.flatMap { ($0.ringing ?? $0.triggers.first)?.at } ?? Instant(millis: 0) }

  init(_ item: StoredItem, now: Instant, deviceZone: TimeZone, onlyRunning: Bool) {
    spec = item.spec
    zone = item.spec.timeZone.zone(device: deviceZone)
    self.now = now
    let all = TriggerPlanner.chains(item.spec, item.state, now: now, deviceZone: deviceZone)
    chains = (onlyRunning ? AnySequence(all.prefix { $0.local == nil }) : all).makeIterator()
    advance()
  }

  mutating func advance() {
    head = chains.next()
    if head == nil { isExhausted = true }
  }

  /// No place is left for this item.
  mutating func stop() {
    head = nil
  }

  /// The triggers of the head in the order in which they are needed. Those in `known` already have
  /// a place.
  func triggers(alarmsLeft: Int, known: [String: TriggerSystem]) -> [Trigger] {
    guard let head else { return [] }
    var alarms = spec.sound == .silent ? 0 : alarmsLeft
    var result = head.ringing.map { nudges($0, head) } ?? []
    for planned in head.triggers {
      let notification = trigger(planned, .notification, at: planned.at, nudge: 0, head)
      let place = known[notification.name]
      if planned.level == .alarm && (place == .alarm || place == nil && alarms > 0) {
        if place == nil { alarms -= 1 }
        result.append(trigger(planned, .alarm, at: planned.at, nudge: 0, head))
        continue
      }
      result.append(notification)
      if planned.level == .alarm { result += nudges(planned, head) }
    }
    return result.sorted { $0.at < $1.at }
  }

  /// The repeats of an alarm, until the next stage rings or the chain ends.
  private func nudges(_ planned: PlannedTrigger, _ chain: PlannedChain) -> [Trigger] {
    let nextRing = chain.triggers.first { $0.at > planned.at && $0.level.rings }?.at
    let end = [nextRing, chain.end].compactMap { $0 }.min()
    return (1...SupplyPlanner.nudges).compactMap { step in
      let at = planned.at.adding(minutes: step)
      if at <= now { return nil }
      if let end, at >= end { return nil }
      return trigger(planned, .notification, at: at, nudge: step, chain)
    }
  }

  private func trigger(
    _ planned: PlannedTrigger,
    _ system: TriggerSystem,
    at: Instant,
    nudge: Int,
    _ chain: PlannedChain
  ) -> Trigger {
    Trigger(
      system: system,
      nudge: nudge,
      at: at,
      // AlarmKit has no single alarm that follows the local time for longer than a day.
      timing: timing(at, isFixed: chain.local == nil || system == .alarm),
      content: AlertContent(
        spec,
        occurrence: planned.key,
        stageIndex: planned.stageIndex,
        repeatIndex: planned.repeatIndex,
        level: planned.level
      )
    )
  }

  private func timing(_ at: Instant, isFixed: Bool) -> Timing {
    let local = OccurrenceCalculator.local(at, zone)
    // A running chain keeps its rhythm. In an hour that happens twice a local time is ambiguous.
    if isFixed || OccurrenceCalculator.resolve(local, zone) != at.roundedUpToSecond {
      return .moment(at)
    }
    switch spec.timeZone {
    case .followDevice: return .deviceClock(local)
    case .fixed(let name, _): return .zoneClock(local, zone: name)
    }
  }
}

/// The places that are taken so far.
private struct PlannerRun {
  var plan = SupplyPlan()
  private let limits: SupplyLimits
  private var places: [String: TriggerSystem] = [:]
  private var notifications = 0
  private var alarms = 0
  /// Complete chains may use the places up to here.
  private var chainLimit = 0
  private var completing = true

  init(_ limits: SupplyLimits) {
    self.limits = limits
  }

  /// Returns whether the alarm got a place.
  mutating func addWeekly(_ trigger: Trigger) -> Bool {
    guard add(trigger, limit: limits.notifications) else { return false }
    plan.coverage[trigger.content.id] = Coverage(isEndless: true, usesAlarms: true)
    return true
  }

  mutating func addNext(_ cursor: Cursor) {
    let alarmsLeft = limits.alarms - alarms
    guard let first = cursor.triggers(alarmsLeft: alarmsLeft, known: places).first else { return }
    let added = add(first, limit: limits.notifications)
    plan.coverage[cursor.id, default: Coverage()].hasNextTrigger = added
    if !added { plan.coverage[cursor.id]?.hasNextChain = false }
  }

  mutating func reserveForChains() {
    chainLimit = notifications + (limits.notifications - notifications) * 4 / 5
  }

  /// Adds the head of the cursor as far as places are left. Returns false when it got none.
  mutating func addChain(_ cursor: Cursor) -> Bool {
    let known = places
    let triggers = cursor.triggers(alarmsLeft: limits.alarms - alarms, known: known)
    var registered = 0
    var missing = 0
    for (index, trigger) in triggers.enumerated() {
      if known[trigger.name] != nil {
        registered += 1
        continue
      }
      if completing && add(trigger, limit: chainLimit) {
        registered += 1
        continue
      }
      // From here on every occurrence only gets its first stage, and alarms while they last.
      completing = false
      let isWanted = index == 0 || trigger.system == .alarm
      if isWanted && add(trigger, limit: limits.notifications) {
        registered += 1
      } else {
        missing += 1
      }
    }
    guard registered > 0, let head = cursor.head else { return false }

    var coverage = plan.coverage[cursor.id] ?? Coverage()
    if coverage.lastOccurrence == nil { coverage.hasNextChain = missing == 0 }
    coverage.lastOccurrence = head.key
    coverage.lastStart = head.triggers.first?.at ?? head.ringing?.at
    plan.coverage[cursor.id] = coverage
    return true
  }

  private mutating func add(_ trigger: Trigger, limit: Int) -> Bool {
    switch trigger.system {
    case .alarm:
      guard alarms < limits.alarms else { return false }
      alarms += 1
      plan.coverage[trigger.content.id, default: Coverage()].usesAlarms = true
    case .notification:
      guard notifications < limit else { return false }
      notifications += 1
    }
    places[trigger.name] = trigger.system
    plan.triggers.append(trigger)
    return true
  }
}
