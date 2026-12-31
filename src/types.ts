export type Weekday = 'mon' | 'tue' | 'wed' | 'thu' | 'fri' | 'sat' | 'sun';

/**
 * When something takes place, in local time without a time zone.
 *
 * Times look like `08:00` or `08:00:30`. A time that is skipped by a daylight
 * saving change moves to the first valid moment after the gap. A time that
 * happens twice means the first of the two.
 */
export type Schedule =
  /** Once, for example `2026-12-22T08:00`. */
  | { type: 'once'; at: string }
  /** Every week on the given days. */
  | { type: 'weekly'; time: string; days: Weekday[] }
  /** On the given dates, for example `2026-12-22`. For irregular patterns. */
  | { type: 'dates'; time: string; dates: string[] };

/**
 * `follow-device` keeps the local time when the user travels. A fixed IANA time
 * zone such as `{ fixed: 'Europe/Berlin' }` keeps the moment.
 */
export type TimeZonePolicy = 'follow-device' | { fixed: string };

/**
 * - `quiet`: notification without sound
 * - `normal`: notification with the usual notification sound
 * - `loud`: rings for 30 seconds, on Android even when the phone is silent
 * - `alarm`: rings until somebody reacts, for at most 10 minutes, with a full
 *   screen view over the lock screen
 *
 * On iOS `alarm` needs iOS 26 and `requestAlarmPermission`. Otherwise it is a
 * notification with a sound, repeated every minute for 5 minutes.
 */
export type Level = 'quiet' | 'normal' | 'loud' | 'alarm';

/** A button on the notification and on the full screen view. */
export interface Action {
  id: string;
  title: string;
  /** Completes the occurrence and ends its chain. Default: false. */
  completes?: boolean;
  /** Opens the app after the tap. Default: false. */
  opensApp?: boolean;
}

/** Colors like `#1A2B3C`. */
export interface Theme {
  background: string;
  text: string;
  accent: string;
}

/** Texts of the buttons that the library adds. */
export interface ButtonTexts {
  /** Since iOS 26.1 the system always uses its own text for alarms. */
  stop?: string;
  snooze?: string;
  /** Leaves the question of `actionsAfterStop` without an answer. Android only. */
  later?: string;
}

/** How the full screen view of a ringing item works. */
export interface RingScreen {
  /**
   * Stop has to be slid instead of tapped, so that nobody stops an alarm by
   * accident. Snooze becomes the largest button. Default: false.
   */
  slideToStop?: boolean;
  /**
   * Shows the body and the actions only after the alarm was stopped on this
   * view. Default: false.
   */
  actionsAfterStop?: boolean;
  /**
   * The line above the question of `actionsAfterStop`, which says that the
   * alarm is off. By default it follows the language of the phone.
   */
  stoppedText?: string;
}

interface CommonOptions {
  /** Your own name for the item, unique across alarms and reminders. */
  id: string;
  schedule: Schedule;
  /** Default: `follow-device`. */
  timeZone?: TimeZonePolicy;
  /**
   * `default` is the alarm sound of the phone, on iOS a tone of this library.
   * Otherwise the name of a file without its extension, in
   * `android/app/src/main/res/raw` and in the iOS app bundle (`caf`, `wav` or
   * `aiff`, less than 30 seconds). Android also takes a content URI.
   */
  sound?: 'default' | 'silent' | (string & {});
  /**
   * Whether the levels `loud` and `alarm` vibrate. Default: true. Android only,
   * on iOS the user decides in the settings of the phone.
   */
  vibrate?: boolean;
  /** Adds a snooze button. */
  snoozeMinutes?: number;
  /** What a locked phone shows. Default: `full`. Android only. */
  lockScreen?: 'full' | 'title-only' | 'hidden';
  /** Colors of the full screen view. iOS only uses `accent`. */
  theme?: Theme;
  /**
   * For an app with a language of its own. By default the texts follow the
   * language of the phone.
   */
  buttonTexts?: ButtonTexts;
  /** Android only, iOS draws a ringing alarm itself. */
  ringScreen?: RingScreen;
}

/** Rings once per occurrence. */
export interface AlarmOptions extends CommonOptions {
  title: string;
  body?: string;
  /** At most three. */
  actions?: Action[];
}

/** One step of a reminder chain. */
export interface Stage {
  /** Minutes after the planned time. */
  afterMinutes: number;
  title: string;
  body?: string;
  level: Level;
  /**
   * Shows the stage again every so many minutes, `repeatCount` more times.
   * Both have to be set together. The repeats go on when a later stage starts.
   */
  repeatEveryMinutes?: number;
  repeatCount?: number;
}

/** Reminds in stages until somebody completes the occurrence. */
export interface ReminderOptions extends CommonOptions {
  /** The chain ends early when the next occurrence starts. */
  stages: Stage[];
  /** At most three. Only an action with `completes` ends the chain. */
  actions: Action[];
}

export type SettingsTarget =
  | 'notifications'
  | 'channel-quiet'
  | 'channel-normal'
  | 'channel-loud'
  | 'channel-alarm'
  | 'channel-backup'
  | 'channel-backup-vibration'
  | 'exact-alarms'
  | 'full-screen-intent'
  | 'display-over-other-apps'
  | 'battery-optimization'
  | 'vendor-sleep-list'
  | 'sound'
  | 'app-details';

export type ReliabilityIssueId =
  | 'notifications'
  | 'channel-quiet'
  | 'channel-normal'
  | 'channel-loud'
  | 'channel-alarm'
  | 'channel-backup'
  | 'channel-backup-vibration'
  | 'exact-alarms'
  | 'full-screen-intent'
  | 'display-over-other-apps'
  | 'battery-optimization'
  | 'vendor-sleep-list'
  | 'background-restricted'
  | 'alarm-volume'
  | 'sound'
  /** iOS: whether `loud` and `alarm` may break through a Focus. */
  | 'time-sensitive'
  /**
   * iOS 26 and newer, but not on a Mac: whether `alarm` may use the alarms of
   * the system.
   */
  | 'alarm-kit'
  /** iOS: a problem when the planned notifications end within two days. */
  | 'notification-supply'
  /** iOS: a problem when another delegate receives the taps on notifications. */
  | 'notification-delegate';

export interface ReliabilityIssue {
  id: ReliabilityIssueId;
  /** `unknown` means that the phone does not tell. */
  status: 'ok' | 'problem' | 'unknown';
  /** Pass it to `openSettings` to let the user fix it. */
  settings?: SettingsTarget;
}

export type ReliabilityReport = ReliabilityIssue[];

export interface ScheduleResult {
  id: string;
  /** `inexact` means that the phone may deliver up to an hour late. */
  precision: 'exact' | 'inexact';
  /** Whether at least one stage is audible while the phone is silent. */
  breaksThroughSilent: boolean;
  /**
   * The last occurrence, or null when the schedule never ends. iOS only keeps a
   * limited number of notifications, so there it is the occurrence up to which
   * everything is planned. Every start of the app plans further ahead.
   */
  scheduledUntil: string | null;
  /** The occurrence that fires next, or null when nothing is left to fire. */
  nextOccurrence: string | null;
  /** Milliseconds since 1970. */
  nextTriggerAt: number | null;
  /** Everything that currently keeps this item from working as intended. */
  warnings: ReliabilityIssue[];
}

export interface ScheduledItem {
  id: string;
  type: 'alarm' | 'reminder';
  nextOccurrence: string | null;
  /** Milliseconds since 1970. */
  nextTriggerAt: number | null;
  nextLevel: Level | null;
  precision: 'exact' | 'inexact';
  /** The occurrence that has started and is not completed yet. */
  openOccurrence: string | null;
  /** Milliseconds since 1970. */
  snoozedUntil: number | null;
  /** The options it was scheduled with, including defaults. */
  options: AlarmOptions | ReminderOptions;
}

export type AlarmEventType =
  /** Shown or ringing. */
  | 'fired'
  /** Completed. Exactly one per occurrence until `undoComplete` is called. */
  | 'completed'
  /** Taken back with `undoComplete`. */
  | 'reopened'
  /** Tap on an action without `completes`. */
  | 'action'
  | 'snoozed'
  | 'stopped'
  | 'dismissed'
  /**
   * An alarm rang for 10 minutes without a reaction. On iOS without
   * `requestAlarmPermission` it rings for 5 minutes.
   */
  | 'timeout'
  /** An alarm could not ring in time, for example because the phone was off. */
  | 'missed'
  /** The chain of a reminder ended without completion. */
  | 'expired'
  /** Something did not work as promised, see `reason`. */
  | 'degraded';

export interface AlarmEvent {
  /** Unique. Events can arrive more than once, so skip ids you know. */
  eventId: string;
  type: AlarmEventType;
  /** Null when the event concerns all items. */
  id: string | null;
  /** Planned local time, for example `2026-12-22T08:00`. */
  occurrence?: string;
  /** When it happened, in milliseconds since 1970. */
  at: number;
  /** When it was planned, in milliseconds since 1970. */
  plannedAt?: number;
  /** Index in `stages`. */
  stage?: number;
  /** 0 for the stage itself, then 1, 2, … for its repeats. */
  repeat?: number;
  level?: Level;
  /** Number of earlier stages that were due as well and are covered by this one. */
  merged?: number;
  source?: 'app' | 'notification' | 'full-screen';
  actionId?: string;
  /** End of a snooze, in milliseconds since 1970. */
  until?: number;
  /** Set for `degraded` and for some `expired` events. */
  reason?: string;
}

export interface Subscription {
  remove(): void;
}

/** Without the optional fields the test has the defaults of an alarm. */
export interface TestOptions extends Pick<
  CommonOptions,
  'sound' | 'vibrate' | 'lockScreen' | 'theme' | 'buttonTexts' | 'ringScreen'
> {
  /** 1 to 3600. */
  inSeconds: number;
  level: Level;
  /** By default the texts follow the language of the phone. */
  title?: string;
  body?: string;
  /** The button that completes the test. */
  doneText?: string;
}

/**
 * - `granted`: notifications are allowed
 * - `denied`: refused, but the app may ask again
 * - `blocked`: only the user can change it, see `openSettings('notifications')`
 */
export type NotificationPermission = 'granted' | 'denied' | 'blocked';

/**
 * - `granted`: alarms ring on time and while the phone is silent
 * - `denied`: not allowed yet, but the app may ask again
 * - `blocked`: only the user can change it, see `openSettings('exact-alarms')`
 * - `unsupported`: iOS before 26, an iPhone app on a Mac, or
 *   `NSAlarmKitUsageDescription` is missing in the Info.plist. The level `alarm`
 *   then uses notifications.
 */
export type AlarmPermission = NotificationPermission | 'unsupported';
