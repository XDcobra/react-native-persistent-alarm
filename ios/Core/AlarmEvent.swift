import Foundation

enum EventType: String {
  /// A stage or an alarm became due and was shown.
  case fired

  /// The user or the app completed an occurrence. Exactly one per occurrence.
  case completed

  /// `undoComplete` took a completion back.
  case reopened

  /// The user tapped an action that does not complete.
  case action
  case snoozed
  case stopped
  case dismissed

  /// An alarm rang until its time limit without any reaction.
  case timeout

  /// An alarm could not ring in time.
  case missed

  /// The chain of a reminder ended without completion.
  case expired

  /// Something did not work as promised. `reason` says what.
  case degraded
}

/// Where a reaction came from.
enum EventSource: String {
  case app
  case notification
  /// The view that iOS shows for an alarm of AlarmKit.
  case fullScreen = "full-screen"
}

struct AlarmEvent: Equatable {
  var eventId = UUID().uuidString.lowercased()
  let type: EventType
  /// Nil when the event concerns all items.
  let id: String?
  var occurrence: String?
  /// When it happened.
  let at: Instant
  var plannedAt: Instant?
  var stage: Int?
  var repeatIndex: Int?
  var level: Level?
  var merged: Int?
  var source: EventSource?
  var actionId: String?
  var until: Instant?
  var reason: String?

  var json: [String: Any] {
    var json: [String: Any] = [
      "eventId": eventId,
      "type": type.rawValue,
      "id": id ?? NSNull(),
      "at": at.millis,
    ]
    json["occurrence"] = occurrence
    json["plannedAt"] = plannedAt?.millis
    json["stage"] = stage
    json["repeat"] = repeatIndex
    json["level"] = level?.rawValue
    json["merged"] = merged
    json["source"] = source?.rawValue
    json["actionId"] = actionId
    json["until"] = until?.millis
    json["reason"] = reason
    return json
  }
}
