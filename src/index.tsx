import { native } from './native';
import type {
  AlarmEvent,
  AlarmOptions,
  AlarmPermission,
  NotificationPermission,
  ReliabilityReport,
  ReminderOptions,
  ScheduledItem,
  ScheduleResult,
  SettingsTarget,
  Subscription,
  TestOptions,
} from './types';
import {
  validateAlarm,
  validateId,
  validateOccurrence,
  validateReminder,
  validateSnooze,
  validateTest,
} from './validation';

export type * from './types';
export { PersistentAlarmError } from './validation';

/**
 * Schedules an alarm or replaces the item with the same id.
 *
 * Check `precision` and `warnings` of the result. They say what the phone
 * currently does not allow.
 */
export async function scheduleAlarm(
  options: AlarmOptions
): Promise<ScheduleResult> {
  validateAlarm(options);
  return JSON.parse(await native.scheduleAlarm(JSON.stringify(options)));
}

/**
 * Schedules a reminder or replaces the item with the same id.
 *
 * Stages in the past do not fire, and an occurrence whose time has passed does
 * not start any more. One that is already running or completed stays so.
 */
export async function scheduleReminder(
  options: ReminderOptions
): Promise<ScheduleResult> {
  validateReminder(options);
  return JSON.parse(await native.scheduleReminder(JSON.stringify(options)));
}

/**
 * Completes an occurrence and ends its chain. Does nothing when it is already
 * completed. An occurrence in the future can be completed as well.
 */
export async function complete(id: string, occurrence: string): Promise<void> {
  validateId(id);
  validateOccurrence(occurrence);
  await native.complete(id, occurrence);
}

/**
 * Takes a completion back. Stages in the future are planned again, nothing
 * fires right away. Does nothing when the occurrence is not completed.
 */
export async function undoComplete(
  id: string,
  occurrence: string
): Promise<void> {
  validateId(id);
  validateOccurrence(occurrence);
  await native.undoComplete(id, occurrence);
}

/**
 * Hides the running occurrence and shows its latest stage again after the given
 * minutes, unless the next occurrence starts before. Rejects with
 * `E_NOTHING_TO_SNOOZE` when no occurrence is running.
 */
export async function snooze(id: string, minutes: number): Promise<void> {
  validateId(id);
  validateSnooze(minutes);
  await native.snooze(id, minutes);
}

/** Stops the item that is ringing. This never completes it. */
export async function stopRinging(): Promise<void> {
  await native.stopRinging();
}

/** Removes an item. Events that you have not received yet stay available. */
export async function cancel(id: string): Promise<void> {
  validateId(id);
  await native.cancel(id);
}

/** Everything that will still fire or has a running occurrence. */
export async function getScheduled(): Promise<ScheduledItem[]> {
  return JSON.parse(await native.getScheduled());
}

const EVENT_BATCH = 100;
/** Ends the loop in case events cannot be removed from the store. */
const MAX_BATCHES = 10_000;

let lastDrain: Promise<unknown> = Promise.resolve();

/**
 * Hands over all events since the last call, oldest first, in batches. This
 * includes everything that happened while the app was closed.
 *
 * A batch is removed after `handler` has finished. When it throws, the promise
 * rejects and the events are delivered again next time. The same event can
 * therefore arrive twice: skip an `eventId` you already know.
 *
 * Calls run one after the other, so do not wait for `drainEvents` inside of
 * `handler`. Resolves with the number of events.
 */
export function drainEvents(
  handler: (events: AlarmEvent[]) => void | Promise<void>
): Promise<number> {
  const drain = lastDrain.then(() => drainAll(handler));
  lastDrain = drain.catch(() => undefined);
  return drain;
}

async function drainAll(
  handler: (events: AlarmEvent[]) => void | Promise<void>
): Promise<number> {
  let delivered = 0;
  for (let batch = 0; batch < MAX_BATCHES; batch++) {
    const events: AlarmEvent[] = JSON.parse(
      await native.getEvents(EVENT_BATCH)
    );
    if (events.length === 0) break;
    await handler(events);
    await native.acknowledgeEvents(
      JSON.stringify(events.map((event) => event.eventId))
    );
    delivered += events.length;
  }
  return delivered;
}

/**
 * Calls `listener` for every event while the app is running, for example to
 * refresh the screen. The events also stay available for `drainEvents`.
 */
export function addListener(
  listener: (event: AlarmEvent) => void
): Subscription {
  return native.onEvent((event) => listener(JSON.parse(event)));
}

/** Checks everything that can keep an alarm from being on time and noticed. */
export async function getReliability(): Promise<ReliabilityReport> {
  return JSON.parse(await native.getReliability());
}

/** Opens the most specific settings page that the phone has. */
export async function openSettings(target: SettingsTarget): Promise<void> {
  await native.openSettings(target);
}

/**
 * Lets the user see and hear a level. The events carry the id `__test`.
 * `cancel('__test')` ends the test, whether it is planned or already rings.
 */
export async function runTest(options: TestOptions): Promise<ScheduleResult> {
  validateTest(options);
  return JSON.parse(await native.runTest(JSON.stringify(options)));
}

/** Asks for permission to show notifications. Needed since Android 13 and on iOS. */
export async function requestNotificationPermission(): Promise<NotificationPermission> {
  return (await native.requestNotificationPermission()) as NotificationPermission;
}

/**
 * Asks for permission to ring as an alarm. Shows a dialog on iOS 26 and newer.
 * Android has no dialog for it, there `openSettings('exact-alarms')` helps.
 */
export async function requestAlarmPermission(): Promise<AlarmPermission> {
  return (await native.requestAlarmPermission()) as AlarmPermission;
}
