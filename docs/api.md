# API reference

All functions are named exports of `react-native-persistent-alarm`. Every type on this page is
exported as well.

- [Schedule](#schedule): [`scheduleAlarm`](#schedulealarm), [`scheduleReminder`](#schedulereminder),
  [`cancel`](#cancel), [`getScheduled`](#getscheduled)
- [React](#react): [`complete`](#complete), [`undoComplete`](#undocomplete), [`snooze`](#snooze),
  [`stopRinging`](#stopringing)
- [Events](#events): [`drainEvents`](#drainevents), [`addListener`](#addlistener)
- [Phone settings](#phone-settings): [`requestNotificationPermission`](#requestnotificationpermission),
  [`requestAlarmPermission`](#requestalarmpermission), [`getReliability`](#getreliability), [`openSettings`](#opensettings), [`runTest`](#runtest)
- [Types](#types)
- [Errors](#errors)

## Schedule

### scheduleAlarm

```ts
function scheduleAlarm(options: AlarmOptions): Promise<ScheduleResult>;
```

Schedules an alarm, or replaces the item with the same `id`. Takes the
[common options](#common-options) and:

| Option    | Type                  | Default  | Description   |
| --------- | --------------------- | -------- | ------------- |
| `title`   | `string`              | required | The headline  |
| `body`    | `string`              |          | A second line |
| `actions` | [`Action[]`](#action) | `[]`     | At most three |

### scheduleReminder

```ts
function scheduleReminder(options: ReminderOptions): Promise<ScheduleResult>;
```

Schedules a reminder, or replaces the item with the same `id`. Stages in the past do not fire. An
occurrence whose time has passed does not start any more, not even with its later stages. An
occurrence that is already running or completed stays so. Takes the
[common options](#common-options) and:

| Option    | Type                  | Default  | Description                                             |
| --------- | --------------------- | -------- | ------------------------------------------------------- |
| `stages`  | [`Stage[]`](#stage)   | required | 1 to 50 stages                                          |
| `actions` | [`Action[]`](#action) | required | At most three. Only one with `completes` ends the chain |

### Common options

| Option          | Type                                     | Default           | Description                                                                                    |
| --------------- | ---------------------------------------- | ----------------- | ---------------------------------------------------------------------------------------------- |
| `id`            | `string`                                 | required          | Your own name, unique across alarms and reminders. Not starting with `__`                      |
| `schedule`      | [`Schedule`](#schedule-1)                | required          | When it takes place                                                                            |
| `timeZone`      | `'follow-device'` or `{ fixed: string }` | `'follow-device'` | Keeps the local time, or the moment in an IANA time zone                                       |
| `sound`         | `string`                                 | `'default'`       | `'default'`, `'silent'` or an [own sound](alarms-and-reminders.md#change-look-sound-and-texts) |
| `vibrate`       | `boolean`                                | `true`            | Whether `loud` and `alarm` vibrate. Android only                                               |
| `snoozeMinutes` | `number`                                 |                   | Adds a snooze button. 1 to 1440                                                                |
| `lockScreen`    | `'full'`, `'title-only'` or `'hidden'`   | `'full'`          | What a locked phone shows. Android only                                                        |
| `theme`         | `{ background, text, accent }`           |                   | Colors of the full screen view, like `#1A2B3C`. iOS only uses `accent`                         |
| `buttonTexts`   | `{ stop?, snooze?, later? }`             |                   | Texts of the buttons that the library adds. By default they follow the language of the phone   |
| `ringScreen`    | [`RingScreen`](#ringscreen)              |                   | How the full screen view of a ringing item works. Android only                                 |

### cancel

```ts
function cancel(id: string): Promise<void>;
```

Removes an item. Does nothing when the `id` is unknown. Events you have not received yet stay
available.

### getScheduled

```ts
function getScheduled(): Promise<ScheduledItem[]>;
```

Returns every [item](#scheduleditem) that will still fire or has a running occurrence.

## React

### complete

```ts
function complete(id: string, occurrence: string): Promise<void>;
```

Completes an occurrence and ends its chain. Also works ahead of time, the occurrence then does not
fire. Does nothing when it is already completed.

### undoComplete

```ts
function undoComplete(id: string, occurrence: string): Promise<void>;
```

Takes a completion back. Stages in the future are planned again, nothing fires right away. Does
nothing when the occurrence is not completed.

### snooze

```ts
function snooze(id: string, minutes: number): Promise<void>;
```

Hides the running occurrence and shows its latest stage again in 1 to 1440 minutes. The chain goes on
afterwards. When the next occurrence starts before that, the snoozed one does not come again. Rejects
with `E_NOTHING_TO_SNOOZE` when no occurrence is running. An occurrence runs until it is completed or
the next one starts, so it can also be one from yesterday: check `openOccurrence` of
[`getScheduled`](#getscheduled) when that matters.

### stopRinging

```ts
function stopRinging(): Promise<void>;
```

Stops what is ringing. Never completes it.

## Events

### drainEvents

```ts
function drainEvents(
  handler: (events: AlarmEvent[]) => void | Promise<void>
): Promise<number>;
```

Hands over all stored events, oldest first, in batches of up to 100, and removes each batch after
`handler` has finished. Resolves with the number of events. Rejects when `handler` throws, the
events then arrive again next time. See [Events](events.md).

### addListener

```ts
function addListener(listener: (event: AlarmEvent) => void): Subscription;
```

Calls `listener` for every event while the app is running. The events also stay available for
`drainEvents`. Call `remove()` on the result to stop.

## Phone settings

### requestNotificationPermission

```ts
function requestNotificationPermission(): Promise<NotificationPermission>;
```

| Result      | Meaning                                                          |
| ----------- | ---------------------------------------------------------------- |
| `'granted'` | Notifications are allowed                                        |
| `'denied'`  | Refused, but the app may ask again                               |
| `'blocked'` | Only the user can change it, see `openSettings('notifications')` |

### requestAlarmPermission

```ts
function requestAlarmPermission(): Promise<AlarmPermission>;
```

Asks for permission to ring as an alarm. iOS 26 and newer show a dialog. Android has none and only
tells whether exact alarms are allowed.

| Result          | Meaning                                                                                                                    |
| --------------- | -------------------------------------------------------------------------------------------------------------------------- |
| `'granted'`     | Alarms ring on time and while the phone is silent                                                                          |
| `'denied'`      | Not allowed yet, but the app may ask again                                                                                 |
| `'blocked'`     | Only the user can change it, see `openSettings('exact-alarms')`                                                            |
| `'unsupported'` | iOS before 26, an iPhone app [on a Mac](ios-setup.md#on-a-mac), or [`NSAlarmKitUsageDescription`](ios-setup.md) is missing |

### getReliability

```ts
function getReliability(): Promise<ReliabilityIssue[]>;
```

Checks everything that can keep an alarm from being on time and noticed. The ids are explained in
[Reliability](reliability.md).

| Field      | Type                               | Description                                       |
| ---------- | ---------------------------------- | ------------------------------------------------- |
| `id`       | `string`                           | What was checked                                  |
| `status`   | `'ok'`, `'problem'` or `'unknown'` | `unknown` means that the phone does not tell      |
| `settings` | `SettingsTarget`                   | Pass it to `openSettings`. Missing without a page |

### openSettings

```ts
function openSettings(target: SettingsTarget): Promise<void>;
```

Opens the most specific settings page that the phone has. Targets: `notifications`, `channel-quiet`,
`channel-normal`, `channel-loud`, `channel-alarm`, `channel-backup`, `channel-backup-vibration`,
`exact-alarms`, `full-screen-intent`, `display-over-other-apps`, `battery-optimization`,
`vendor-sleep-list`, `sound` and `app-details`. iOS has two pages: the notification settings of the app for everything about
notifications, channels and sound, and the settings of the app for the rest.

### runTest

```ts
function runTest(options: TestOptions): Promise<ScheduleResult>;
```

Shows one level soon, so the user can see and hear it. Its events carry the id `__test`. Call
`cancel('__test')` to end the test. That stops one that rings and removes one that is still planned.

| Option        | Type                                   | Default                      | Description                                               |
| ------------- | -------------------------------------- | ---------------------------- | --------------------------------------------------------- |
| `inSeconds`   | `number`                               | required                     | When it starts, 1 to 3600                                 |
| `level`       | [`Level`](#level)                      | required                     | The level to show                                         |
| `title`       | `string`                               | In the language of the phone | The headline                                              |
| `body`        | `string`                               | In the language of the phone | A second line                                             |
| `doneText`    | `string`                               | In the language of the phone | The text of the button that completes the test            |
| `sound`       | `string`                               | `'default'`                  | Like in the [common options](#common-options)             |
| `vibrate`     | `boolean`                              | `true`                       | Like in the common options                                |
| `lockScreen`  | `'full'`, `'title-only'` or `'hidden'` | `'full'`                     | Like in the common options                                |
| `theme`       | `{ background, text, accent }`         |                              | Like in the common options                                |
| `buttonTexts` | `{ stop?, snooze?, later? }`           |                              | Like in the common options. The test has no snooze button |
| `ringScreen`  | [`RingScreen`](#ringscreen)            |                              | Like in the common options                                |

## Types

### Schedule

| Type                                       | Takes place                                   |
| ------------------------------------------ | --------------------------------------------- |
| `{ type: 'once', at: '2026-12-22T08:00' }` | Once                                          |
| `{ type: 'weekly', time: '08:00', days }`  | Every week on `days`, from `'mon'` to `'sun'` |
| `{ type: 'dates', time: '08:00', dates }`  | On up to 1000 `dates` like `'2026-12-22'`     |

Times are local and may contain seconds, like `08:00:30`.

### Level

`'quiet'`, `'normal'`, `'loud'` or `'alarm'`. See
[Choose a level](alarms-and-reminders.md#choose-a-level).

### RingScreen

| Field              | Type      | Default                      | Description                                                                                    |
| ------------------ | --------- | ---------------------------- | ---------------------------------------------------------------------------------------------- |
| `slideToStop`      | `boolean` | `false`                      | Stop has to be slid instead of tapped, and snooze becomes the largest button                   |
| `actionsAfterStop` | `boolean` | `false`                      | The body and the actions only appear after the alarm was stopped on this view. Needs `actions` |
| `stoppedText`      | `string`  | In the language of the phone | The line above the question of `actionsAfterStop` that says that the alarm is off              |

See [Protect against careless taps](alarms-and-reminders.md#protect-against-careless-taps-android).

### Stage

| Field                | Type              | Default  | Description                                           |
| -------------------- | ----------------- | -------- | ----------------------------------------------------- |
| `afterMinutes`       | `number`          | required | Minutes after the planned time, 0 to 43200            |
| `title`              | `string`          | required | The headline                                          |
| `body`               | `string`          |          | A second line                                         |
| `level`              | [`Level`](#level) | required | How insistent it is                                   |
| `repeatEveryMinutes` | `number`          |          | Shows the stage again, 1 to 1440. Needs `repeatCount` |
| `repeatCount`        | `number`          |          | How many more times, 1 to 500                         |

Repeats go on when a later stage starts.

### Action

| Field       | Type      | Default  | Description                                 |
| ----------- | --------- | -------- | ------------------------------------------- |
| `id`        | `string`  | required | Returned as `actionId` in the event         |
| `title`     | `string`  | required | The text of the button                      |
| `completes` | `boolean` | `false`  | Completes the occurrence and ends the chain |
| `opensApp`  | `boolean` | `false`  | Opens the app after the tap                 |

### ScheduleResult

| Field                 | Type                                    | Description                                                                                                                                  |
| --------------------- | --------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- |
| `id`                  | `string`                                | The item                                                                                                                                     |
| `precision`           | `'exact'` or `'inexact'`                | `inexact` means up to an hour late                                                                                                           |
| `breaksThroughSilent` | `boolean`                               | Whether at least one stage is audible while the phone is silent                                                                              |
| `scheduledUntil`      | `string` or `null`                      | The last occurrence, `null` when the schedule never ends. On iOS the last one that is [planned so far](ios-setup.md#how-far-ahead-ios-plans) |
| `nextOccurrence`      | `string` or `null`                      | The occurrence that fires next                                                                                                               |
| `nextTriggerAt`       | `number` or `null`                      | When it fires, in milliseconds since 1970                                                                                                    |
| `warnings`            | [`ReliabilityIssue[]`](#getreliability) | Everything that keeps this item from working as intended                                                                                     |

### ScheduledItem

| Field            | Type                                | Description                                              |
| ---------------- | ----------------------------------- | -------------------------------------------------------- |
| `id`             | `string`                            | The item                                                 |
| `type`           | `'alarm'` or `'reminder'`           |                                                          |
| `nextOccurrence` | `string` or `null`                  | The occurrence that fires next                           |
| `nextTriggerAt`  | `number` or `null`                  | When it fires, in milliseconds since 1970                |
| `nextLevel`      | [`Level`](#level) or `null`         | The level that comes next                                |
| `precision`      | `'exact'` or `'inexact'`            | `inexact` means up to an hour late                       |
| `openOccurrence` | `string` or `null`                  | The occurrence that has started and is not completed yet |
| `snoozedUntil`   | `number` or `null`                  | End of a snooze, in milliseconds since 1970              |
| `options`        | `AlarmOptions` or `ReminderOptions` | What you scheduled, including defaults                   |

### AlarmEvent

`eventId`, `type`, `id` and `at` are always present, the others when they apply.

| Field        | Type                                       | Description                                                      |
| ------------ | ------------------------------------------ | ---------------------------------------------------------------- |
| `eventId`    | `string`                                   | Unique. Skip ids you already know                                |
| `type`       | `string`                                   | See [Events](events.md#types)                                    |
| `id`         | `string` or `null`                         | The item. `null` when the event concerns all items               |
| `occurrence` | `string`                                   | Planned local time, like `2026-12-22T08:00`                      |
| `at`         | `number`                                   | When it happened, in milliseconds since 1970                     |
| `plannedAt`  | `number`                                   | When it was planned, in milliseconds since 1970                  |
| `stage`      | `number`                                   | Index in `stages`                                                |
| `repeat`     | `number`                                   | 0 for the stage itself, then 1, 2 and so on for its repeats      |
| `level`      | [`Level`](#level)                          | The level that was shown                                         |
| `merged`     | `number`                                   | Earlier stages that were due as well and are covered by this one |
| `source`     | `'app'`, `'notification'`, `'full-screen'` | Where somebody reacted                                           |
| `actionId`   | `string`                                   | The action that was tapped                                       |
| `until`      | `number`                                   | End of a snooze, in milliseconds since 1970                      |
| `reason`     | `string`                                   | Set for `degraded` and for some `expired` events                 |

## Errors

Rejections carry a stable `code`.

| Code                     | Meaning                                                          |
| ------------------------ | ---------------------------------------------------------------- |
| `E_INVALID_ARGUMENT`     | An option is wrong. The message names it, like `stages[0].level` |
| `E_UNKNOWN_ID`           | Nothing is scheduled with this `id`                              |
| `E_UNKNOWN_OCCURRENCE`   | The schedule does not contain this occurrence                    |
| `E_NO_FUTURE_OCCURRENCE` | The schedule has no occurrence in the future                     |
| `E_NOTHING_TO_SNOOZE`    | No occurrence is running                                         |
| `E_NO_ACTIVITY`          | The permission dialog needs the app to be open                   |
| `E_UNSUPPORTED`          | The platform or its version does not support this                |
| `E_INTERNAL`             | An error in the phone or in the library                          |
