import Foundation

/// One planned notification or ringing of an occurrence.
struct ChainTrigger: Equatable {
  let at: Instant
  let stageIndex: Int
  let repeatIndex: Int
  let level: Level
}

/// Lays the stages of an item out in time.
enum StagePlanner {
  /// All triggers of an occurrence that starts at `start`, in order.
  ///
  /// Offsets are elapsed minutes, so a chain is not stretched by a daylight saving change. The
  /// chain ends at `end`, the start of the next occurrence. When two stages meet at the same
  /// instant the louder one wins, and between equal levels the later one.
  static func chain(_ stages: [Stage], start: Instant, end: Instant?) -> [ChainTrigger] {
    var triggers: [Instant: ChainTrigger] = [:]
    for (index, stage) in stages.enumerated() {
      let every = stage.repeatEveryMinutes ?? 0
      let repeats = every > 0 ? stage.repeatCount ?? 0 : 0
      for step in 0...repeats {
        let at = start.adding(minutes: stage.afterMinutes + step * every)
        if let end, at >= end { break }
        let trigger = ChainTrigger(at: at, stageIndex: index, repeatIndex: step, level: stage.level)
        if let known = triggers[at], known.level > trigger.level { continue }
        triggers[at] = trigger
      }
    }
    return triggers.values.sorted { $0.at < $1.at }
  }
}
