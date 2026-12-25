package com.persistentalarm.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** When an item takes place, always in local wall clock time. */
sealed interface Schedule {
  data class Once(val at: LocalDateTime) : Schedule

  data class Weekly(val time: LocalTime, val days: Set<DayOfWeek>) : Schedule

  /** [dates] is sorted and free of duplicates. */
  data class Dates(val time: LocalTime, val dates: List<LocalDate>) : Schedule
}

/** Which time zone turns the local time of a schedule into an instant. */
sealed interface TimeZonePolicy {
  data object FollowDevice : TimeZonePolicy

  data class Fixed(val zone: ZoneId) : TimeZonePolicy

  fun zone(device: ZoneId): ZoneId =
    when (this) {
      is FollowDevice -> device
      is Fixed -> zone
    }
}

enum class Level(val json: String) {
  QUIET("quiet"),
  NORMAL("normal"),
  LOUD("loud"),
  ALARM("alarm");

  /** Levels that ring through the ringing service instead of a plain notification. */
  val rings: Boolean
    get() = this == LOUD || this == ALARM

  companion object {
    fun fromJson(value: String): Level? = entries.firstOrNull { it.json == value }
  }
}

enum class LockScreen(val json: String) {
  FULL("full"),
  TITLE_ONLY("title-only"),
  HIDDEN("hidden");

  companion object {
    fun fromJson(value: String): LockScreen? = entries.firstOrNull { it.json == value }
  }
}

sealed interface Sound {
  data object Default : Sound

  data object Silent : Sound

  /** Name of a raw resource of the app, or a `content://`, `android.resource://` or `file://` URI. */
  data class Custom(val value: String) : Sound
}

data class Theme(val background: Int, val text: Int, val accent: Int)

/** Texts of the buttons that the library adds. Null means the text in the language of the phone. */
data class ButtonTexts(
  val stop: String? = null,
  val snooze: String? = null,
  val later: String? = null,
)

/** How the full screen view of a ringing item works. */
data class RingScreen(
  /** Stop has to be slid instead of tapped. */
  val slideToStop: Boolean = false,
  /** Shows the body and the actions only after the item was stopped on this view. */
  val actionsAfterStop: Boolean = false,
  /** Says after the stop that the item is off. Null means the text in the language of the phone. */
  val stoppedText: String? = null,
)

data class Action(
  val id: String,
  val title: String,
  /** Ends the chain of this occurrence. Nothing else does. */
  val completes: Boolean = false,
  val opensApp: Boolean = false,
)

data class Stage(
  val afterMinutes: Int,
  val title: String,
  val body: String? = null,
  val level: Level,
  val repeatEveryMinutes: Int? = null,
  val repeatCount: Int? = null,
)

enum class ItemKind(val json: String) {
  ALARM("alarm"),
  REMINDER("reminder");

  companion object {
    fun fromJson(value: String): ItemKind? = entries.firstOrNull { it.json == value }
  }
}

sealed interface ItemSpec {
  val id: String
  val kind: ItemKind
  val schedule: Schedule
  val timeZone: TimeZonePolicy
  val stages: List<Stage>
  val actions: List<Action>
  val sound: Sound
  val vibrate: Boolean
  val snoozeMinutes: Int?
  val lockScreen: LockScreen
  val theme: Theme?
  val buttonTexts: ButtonTexts
  val ringScreen: RingScreen
}

data class AlarmSpec(
  override val id: String,
  override val schedule: Schedule,
  override val timeZone: TimeZonePolicy = TimeZonePolicy.FollowDevice,
  val title: String,
  val body: String? = null,
  override val sound: Sound = Sound.Default,
  override val vibrate: Boolean = true,
  override val snoozeMinutes: Int? = null,
  override val actions: List<Action> = emptyList(),
  override val lockScreen: LockScreen = LockScreen.FULL,
  override val theme: Theme? = null,
  override val buttonTexts: ButtonTexts = ButtonTexts(),
  override val ringScreen: RingScreen = RingScreen(),
) : ItemSpec {
  override val kind: ItemKind
    get() = ItemKind.ALARM

  /** An alarm is a chain with a single stage that rings at the planned time. */
  override val stages: List<Stage>
    get() = listOf(Stage(afterMinutes = 0, title = title, body = body, level = Level.ALARM))
}

data class ReminderSpec(
  override val id: String,
  override val schedule: Schedule,
  override val timeZone: TimeZonePolicy = TimeZonePolicy.FollowDevice,
  override val stages: List<Stage>,
  override val actions: List<Action>,
  override val sound: Sound = Sound.Default,
  override val vibrate: Boolean = true,
  override val snoozeMinutes: Int? = null,
  override val lockScreen: LockScreen = LockScreen.FULL,
  override val theme: Theme? = null,
  override val buttonTexts: ButtonTexts = ButtonTexts(),
  override val ringScreen: RingScreen = RingScreen(),
) : ItemSpec {
  override val kind: ItemKind
    get() = ItemKind.REMINDER
}
