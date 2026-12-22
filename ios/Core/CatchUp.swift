import Foundation

/// Something that has to be shown or has to ring now.
struct DueTrigger: Equatable {
  let key: String
  /// Start of the occurrence.
  let startedAt: Instant
  /// The instant this trigger was planned for: the stage, or the end of a snooze.
  let plannedAt: Instant
  let stageIndex: Int
  let repeatIndex: Int
  let level: Level
  /// Number of earlier triggers of the same occurrence that are covered by this one.
  let merged: Int
}

/// An occurrence whose chain is over although nobody completed it.
struct ClosedOccurrence: Equatable {
  let key: String
  let plannedAt: Instant
}

/// What has to happen to bring the stored state up to the current time.
struct CatchUpPlan: Equatable {
  /// States that were recorded under a clock that was ahead. They are forgotten, so they fire again.
  var reset: [String] = []
  var expired: [ClosedOccurrence] = []
  var missed: [ClosedOccurrence] = []
  /// An occurrence that starts now.
  var opened: Occurrence?
  var due: DueTrigger?
  /// An alarm that is too late to ring. It gets a silent notification instead.
  var tooLate: DueTrigger?
  var activeFromLow: LocalDateTime?
}

/// Decides what to do with everything that became due up to now.
///
/// The same rules apply to a trigger that arrives on time, to one that arrives late, and to the time
/// after a restart or a clock change. That way no path can forget an occurrence.
enum CatchUp {
  /// An alarm still rings when it is at most this many seconds late.
  static let maxAlarmDelay: Int64 = 10 * 60

  /// Older occurrences are neither shown nor reported.
  static let lookBackDays = 45

  /// A clock before 2026-01-01 has not been set yet.
  private static let earliestPlausibleTime = Instant(seconds: 1_767_225_600)

  /// Small corrections of the clock do not reopen anything.
  private static let clockToleranceSeconds: Int64 = 60

  /// `replay` says that `now` is a moment in the past that is being caught up. The clock was not set
  /// back then, so nothing may be forgotten because of it.
  static func evaluate(
    _ spec: ItemSpec,
    _ state: ItemState,
    now: Instant,
    deviceZone: TimeZone,
    replay: Bool = false
  ) -> CatchUpPlan {
    let zone = spec.timeZone.zone(device: deviceZone)
    let clockCounts = now >= earliestPlausibleTime && !replay
    let nowLocal = OccurrenceCalculator.localUntil(now, zone)

    var current = state
    if clockCounts && state.activeFrom > nowLocal {
      current.activeFromLow = state.activeFromLow.map { min($0, nowLocal) } ?? nowLocal
    }
    var reset: [String] = []
    if clockCounts {
      let limit = now.adding(seconds: clockToleranceSeconds)
      reset = state.occurrences.values
        .filter { $0.status != .completed && ($0.startedAt.map { $0 > limit } ?? false) }
        .map(\.key).sorted()
      reset.forEach { current.occurrences[$0] = nil }
    }

    let from = max(
      current.effectiveFrom(nowLocal),
      nowLocal.adding(seconds: -Int64(lookBackDays) * 86_400)
    )
    let started = Array(
      OccurrenceCalculator.after(spec.schedule, from, zone).prefix { $0.at <= now }
    )
    let latest = started.last
    let open = current.open

    var opened: Occurrence?
    if let latest, current.occurrences[latest.key] == nil,
      open == nil || latest.key > open!.key
    {
      opened = latest
    }
    let passed =
      started
      .filter { current.occurrences[$0.key] == nil && $0 != opened }
      .map { ClosedOccurrence(key: $0.key, plannedAt: $0.at) }
    // The next occurrence ends a chain, even when that next occurrence is already completed.
    let superseded = current.occurrences.values
      .filter { $0.status == .open }
      .filter { $0.key != open?.key || (latest.map { $0.key > open!.key } ?? false) }
      .map { ClosedOccurrence(key: $0.key, plannedAt: $0.startedAt ?? now) }

    var plan = CatchUpPlan(
      reset: reset,
      expired: (superseded + (spec.kind == .reminder ? passed : [])).sorted { $0.key < $1.key },
      missed: spec.kind == .alarm ? passed : [],
      opened: opened,
      activeFromLow: current.activeFromLow
    )

    var running: OccurrenceState?
    if let opened {
      running = OccurrenceState(key: opened.key, status: .open, startedAt: opened.at)
    } else if !superseded.contains(where: { $0.key == open?.key }) {
      running = open
    }
    guard let running, let due = due(spec, running, now: now, zone) else { return plan }
    let late = now > due.plannedAt.adding(seconds: maxAlarmDelay)
    if spec.kind == .alarm && late { plan.tooLate = due } else { plan.due = due }
    return plan
  }

  private static func due(
    _ spec: ItemSpec,
    _ state: OccurrenceState,
    now: Instant,
    _ zone: TimeZone
  ) -> DueTrigger? {
    guard let start = state.startedAt else { return nil }
    if let snoozed = state.snoozedUntil, now < snoozed { return nil }

    let passed = chain(of: spec, key: state.key, start: start, zone).filter { $0.at <= now }
    let fresh = passed.filter { trigger in state.progressAt.map { trigger.at > $0 } ?? true }
    // Only the latest stage is shown. After a snooze that can be one that was shown before.
    guard let shown = state.snoozedUntil != nil ? passed.last : fresh.last else { return nil }
    return DueTrigger(
      key: state.key,
      startedAt: start,
      plannedAt: state.snoozedUntil ?? shown.at,
      stageIndex: shown.stageIndex,
      repeatIndex: shown.repeatIndex,
      level: shown.level,
      merged: fresh.filter { $0 != shown }.count
    )
  }

  /// The triggers of an occurrence, cut off where the next occurrence starts.
  static func chain(
    of spec: ItemSpec,
    key: String,
    start: Instant,
    _ zone: TimeZone
  ) -> [ChainTrigger] {
    StagePlanner.chain(spec.stages, start: start, end: end(of: spec, key: key, zone))
  }

  static func end(of spec: ItemSpec, key: String, _ zone: TimeZone) -> Instant? {
    guard let local = LocalTimes.parseKey(key) else { return nil }
    return OccurrenceCalculator.after(spec.schedule, local, zone).first { _ in true }?.at
  }
}

/// A moment at which an item has to be shown or has to ring.
struct PlannedTrigger: Equatable {
  let key: String
  let at: Instant
  let stageIndex: Int
  let repeatIndex: Int
  let level: Level
}

/// All triggers of one occurrence that are still to come.
struct PlannedChain: Equatable {
  let key: String
  /// Nil for an occurrence that is already running. Its triggers no longer follow the local time.
  let local: LocalDateTime?
  /// The next occurrence starts here and ends the chain.
  let end: Instant?
  /// The alarm that rings through notifications right now. It may have to be repeated.
  var ringing: PlannedTrigger?
  let triggers: [PlannedTrigger]
}

/// Lists what is still to come for an item, in order.
///
/// Android registers one trigger per item and plans again when it fires. iOS runs no code when a
/// notification is shown, so everything has to be registered ahead.
enum TriggerPlanner {
  /// Bounds the search when many upcoming occurrences were completed in advance.
  private static let maxSkipped = 1000

  static func next(
    _ spec: ItemSpec,
    _ state: ItemState,
    now: Instant,
    deviceZone: TimeZone
  ) -> PlannedTrigger? {
    chains(spec, state, now: now, deviceZone: deviceZone).lazy.compactMap(\.triggers.first)
      .first { _ in true }
  }

  /// Chains without anything left to show are left out.
  static func chains(
    _ spec: ItemSpec,
    _ state: ItemState,
    now: Instant,
    deviceZone: TimeZone
  ) -> AnySequence<PlannedChain> {
    let zone = spec.timeZone.zone(device: deviceZone)
    let nowLocal = OccurrenceCalculator.localUntil(now, zone)
    let from = max(state.effectiveFrom(nowLocal), nowLocal)
    // `lazy` has to come after `prefix`, which otherwise computes all of them at once.
    let upcoming = OccurrenceCalculator.after(spec.schedule, from, zone)
      .prefix(maxSkipped).lazy
      .filter { state.occurrences[$0.key] == nil }
      .map { occurrence -> PlannedChain in
        let end = CatchUp.end(of: spec, key: occurrence.key, zone)
        let chain = StagePlanner.chain(spec.stages, start: occurrence.at, end: end)
        return PlannedChain(
          key: occurrence.key,
          local: occurrence.local,
          end: end,
          triggers: chain.map { planned(occurrence.key, $0, at: $0.at) }
        )
      }
      .filter { !$0.triggers.isEmpty }
    guard let running = state.open.flatMap({ running(spec, $0, zone) }) else {
      return AnySequence(upcoming)
    }
    return AnySequence([AnySequence([running]), AnySequence(upcoming)].joined())
  }

  private static func running(
    _ spec: ItemSpec,
    _ state: OccurrenceState,
    _ zone: TimeZone
  ) -> PlannedChain? {
    guard let start = state.startedAt else { return nil }
    let end = CatchUp.end(of: spec, key: state.key, zone)
    let chain = StagePlanner.chain(spec.stages, start: start, end: end)
    var triggers: [PlannedTrigger]
    if let snoozed = state.snoozedUntil {
      // The next occurrence takes over when it starts before the snooze ends.
      if let end, snoozed >= end { return nil }
      guard let shown = chain.last(where: { $0.at <= snoozed }) else { return nil }
      triggers = [planned(state.key, shown, at: snoozed)]
      triggers += chain.filter { $0.at > snoozed }.map { planned(state.key, $0, at: $0.at) }
    } else {
      triggers =
        chain
        .filter { trigger in state.progressAt.map { trigger.at > $0 } ?? true }
        .map { planned(state.key, $0, at: $0.at) }
    }
    var ringing: PlannedTrigger?
    if let current = state.ringing, current.system == .notification {
      // Not `progressAt`, which moves when the item is scheduled again.
      let since = current.until.adding(seconds: -AlarmEngine.nudgedSeconds)
      ringing = chain.last { $0.at <= since }.map { planned(state.key, $0, at: since) }
    }
    if triggers.isEmpty && ringing == nil { return nil }
    return PlannedChain(
      key: state.key,
      local: nil,
      end: end,
      ringing: ringing,
      triggers: triggers
    )
  }

  private static func planned(_ key: String, _ trigger: ChainTrigger, at: Instant) -> PlannedTrigger {
    PlannedTrigger(
      key: key,
      at: at,
      stageIndex: trigger.stageIndex,
      repeatIndex: trigger.repeatIndex,
      level: trigger.level
    )
  }
}
