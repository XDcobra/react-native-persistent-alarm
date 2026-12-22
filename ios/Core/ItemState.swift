import Foundation

enum OccurrenceStatus: String {
  /// The chain has started and nobody has completed it yet.
  case open

  /// A completing action or `complete()` ended it.
  case completed

  /// An alarm that rang and was stopped, dismissed or timed out. Not completed.
  case ended

  /// The next occurrence started before anybody completed this one.
  case expired

  /// An alarm that could not ring in time.
  case missed
}

/// An alarm that rings at the moment.
struct Ringing: Equatable {
  /// The end of its time limit.
  var until: Instant
  var system: TriggerSystem
}

/// What is known about an occurrence that has started or was completed early.
struct OccurrenceState: Equatable {
  let key: String
  var status: OccurrenceStatus
  /// The instant the chain is based on. It stays the same when the time zone changes later, so
  /// stages neither repeat nor jump. Nil when the occurrence was completed before it started.
  var startedAt: Instant?
  /// Triggers up to and including this instant have been shown or skipped.
  var progressAt: Instant?
  var snoozedUntil: Instant?
  /// Index of the stage that was shown last.
  var stageIndex = 0
  var ringing: Ringing?
}

/// The stored state of one item.
struct ItemState: Equatable {
  /// Occurrences at or before this local time were already over when the item was scheduled.
  var activeFrom: LocalDateTime
  /// Replaces `activeFrom` while the local time is earlier than `activeFrom`, which happens when the
  /// device travels west or a wrong clock is corrected.
  var activeFromLow: LocalDateTime?
  var occurrences: [String: OccurrenceState] = [:]

  /// The occurrence whose chain is running.
  var open: OccurrenceState? {
    occurrences.values.filter { $0.status == .open }.max { $0.key < $1.key }
  }

  /// Start of the period in which occurrences count, seen from `nowLocal`.
  func effectiveFrom(_ nowLocal: LocalDateTime) -> LocalDateTime {
    if let low = activeFromLow,
      activeFrom > nowLocal || low >= activeFrom.adding(seconds: -27 * 3600)
    {
      return min(low, activeFrom)
    }
    return min(activeFrom, nowLocal)
  }
}
