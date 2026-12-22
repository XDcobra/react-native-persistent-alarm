package com.persistentalarm.core

import java.time.Instant
import java.util.UUID
import org.json.JSONObject

enum class EventType(val json: String) {
  /** A stage or an alarm became due and is being shown. */
  FIRED("fired"),

  /** The user or the app completed an occurrence. Exactly one per occurrence. */
  COMPLETED("completed"),

  /** `undoComplete` took a completion back. */
  REOPENED("reopened"),

  /** The user tapped an action that does not complete. */
  ACTION("action"),
  SNOOZED("snoozed"),
  STOPPED("stopped"),
  DISMISSED("dismissed"),

  /** An alarm rang until its time limit without any reaction. */
  TIMEOUT("timeout"),

  /** An alarm could not ring in time, for example because the phone was off. */
  MISSED("missed"),

  /** The chain of a reminder ended without completion. */
  EXPIRED("expired"),

  /** Something did not work as promised. `reason` says what. */
  DEGRADED("degraded"),
}

/** Where a reaction came from. */
enum class EventSource(val json: String) {
  APP("app"),
  NOTIFICATION("notification"),
  FULL_SCREEN("full-screen");

  companion object {
    fun fromJson(value: String?): EventSource =
      entries.firstOrNull { it.json == value } ?: NOTIFICATION
  }
}

data class AlarmEvent(
  val type: EventType,
  /** Null when the event concerns all items. */
  val id: String?,
  val occurrence: String? = null,
  /** When it happened. */
  val at: Instant,
  val plannedAt: Instant? = null,
  val stage: Int? = null,
  val repeat: Int? = null,
  val level: Level? = null,
  val merged: Int? = null,
  val source: EventSource? = null,
  val actionId: String? = null,
  val until: Instant? = null,
  val reason: String? = null,
  val eventId: String = UUID.randomUUID().toString(),
) {
  fun toJson(): JSONObject =
    JSONObject()
      .put("eventId", eventId)
      .put("type", type.json)
      .put("id", id ?: JSONObject.NULL)
      .put("at", at.toEpochMilli())
      .putOpt("occurrence", occurrence)
      .putOpt("plannedAt", plannedAt?.toEpochMilli())
      .putOpt("stage", stage)
      .putOpt("repeat", repeat)
      .putOpt("level", level?.json)
      .putOpt("merged", merged)
      .putOpt("source", source?.json)
      .putOpt("actionId", actionId)
      .putOpt("until", until?.toEpochMilli())
      .putOpt("reason", reason)
}
