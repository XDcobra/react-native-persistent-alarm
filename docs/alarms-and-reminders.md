# Alarms and reminders

An **alarm** rings once per occurrence. A **reminder** goes through stages until somebody completes
it. Both have an `id`, a schedule and up to three actions. Scheduling with an existing `id` replaces
the item and keeps the state of the current occurrence.

## Plan a schedule

```ts
import type { Schedule } from 'react-native-persistent-alarm';

const once: Schedule = { type: 'once', at: '2026-12-22T08:00' };
const weekly: Schedule = {
  type: 'weekly',
  time: '08:00',
  days: ['mon', 'fri'],
};
const dates: Schedule = {
  type: 'dates',
  time: '08:00',
  dates: ['2026-12-22', '2026-12-25'],
};
```

Use `dates` for irregular patterns. It ends with the last date, so schedule again in time.
`scheduledUntil` in the result says when that is.

### Time zones

All times are local times. By default they follow the phone when the user travels: 08:00 stays 08:00.
To keep the moment instead, fix the time zone:

```ts
import { scheduleAlarm } from 'react-native-persistent-alarm';

await scheduleAlarm({
  id: 'call',
  title: 'Team call',
  schedule: { type: 'weekly', time: '15:00', days: ['tue'] },
  timeZone: { fixed: 'Europe/Berlin' },
});
```

When a daylight saving change skips a time, it moves to the first valid moment after the gap. A time
that happens twice means the first one.

### Occurrences

One planned date and time is an occurrence. Its key is the planned local time, for example
`2026-12-22T08:00`. Events carry this key, and `complete(id, occurrence)` takes it.

## Choose a level

| Level    | Android                                                                                                                                                                | iOS                                                                                       |
| -------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| `quiet`  | Notification without sound                                                                                                                                             | The same                                                                                  |
| `normal` | Notification with the notification sound                                                                                                                               | The same                                                                                  |
| `loud`   | Rings for 30 seconds with the alarm volume, also when the phone is silent                                                                                              | Notification with a sound of 29 seconds. Not audible while the iPhone is silent           |
| `alarm`  | Rings for up to 10 minutes with the alarm volume and a full screen view on a locked phone, [optionally also on one in use](android-setup.md#while-the-phone-is-in-use) | iOS 26: rings like an alarm of the clock app. Otherwise like `loud`, 5 times in 5 minutes |

Alarms always use the level `alarm`. Stages of a reminder choose their own. Try a level on the
phone with `runTest({ inSeconds: 10, level: 'alarm' })`.

## Build a chain of stages

`afterMinutes` counts from the planned time. A stage can repeat:

```ts
import { scheduleReminder } from 'react-native-persistent-alarm';

await scheduleReminder({
  id: 'plants',
  schedule: { type: 'weekly', time: '18:00', days: ['mon', 'thu'] },
  stages: [
    { afterMinutes: 0, title: 'Water the plants', level: 'quiet' },
    {
      afterMinutes: 30,
      title: 'Water the plants',
      level: 'normal',
      repeatEveryMinutes: 15,
      repeatCount: 3,
    },
    { afterMinutes: 120, title: 'They are still thirsty', level: 'alarm' },
  ],
  actions: [
    { id: 'done', title: 'Done', completes: true },
    { id: 'open', title: 'Open app', opensApp: true },
  ],
});
```

The chain ends when the occurrence is completed or when the next occurrence starts.

## Complete an occurrence

Only two things complete an occurrence: an action with `completes: true`, or a call of `complete()`.
Stopping the sound, dismissing the notification and snoozing never do.

```ts
import { complete, undoComplete } from 'react-native-persistent-alarm';

await complete('plants', '2026-12-24T18:00'); // also possible ahead of time
await undoComplete('plants', '2026-12-24T18:00'); // plans the remaining stages again
```

## Snooze and stop

`snoozeMinutes` adds a snooze button. From your own screen, call `snooze(id, minutes)` or
`stopRinging()`.

### Protect against careless taps (Android)

Somebody who has just been woken up presses whatever ends the noise. `ringScreen` changes the full
screen view so that this neither stops the alarm for good nor completes anything by accident:

```ts
import { scheduleAlarm } from 'react-native-persistent-alarm';

await scheduleAlarm({
  id: 'morning',
  title: 'Alarm',
  body: 'Water the plants',
  schedule: { type: 'weekly', time: '07:00', days: ['mon', 'fri'] },
  snoozeMinutes: 9,
  actions: [{ id: 'done', title: 'Done', completes: true }],
  ringScreen: { slideToStop: true, actionsAfterStop: true },
});
```

- `slideToStop`: Snooze is the largest button and has the accent color. The alarm only stops when a
  handle is slid to the other side. A tap shows how it works. A click of a screen reader, a switch or
  a keyboard stops as usual.
- `actionsAfterStop`: While it rings, the view shows neither the body nor the actions. After the stop
  it asks: the body is the headline, with the actions and "Later" below it.

The alarm is really over before the question appears, with a `stopped` event. An action then counts
like one on a ringing alarm. "Later", going back, turning the screen off or a minute without a touch
close the question and record nothing. There is no question when the alarm was stopped on the
notification or by the app, when the next alarm already rings, or on a locked phone with
`lockScreen: 'hidden'`. The buttons of the notification stay the same.

iOS draws a ringing alarm itself and ignores the option.

## After downtime

- A reminder shows only the latest stage that is due and goes on from there.
- An alarm still rings when it is at most 10 minutes late after a restart, or 70 minutes when the
  phone delivers it late. Otherwise it leaves a silent notification and a `missed` event.

## Change look, sound and texts

- **Colors:** `theme` sets the colors of the full screen view. The action that completes uses
  `accent`. iOS only uses `accent`.
- **Sound:** `default` is the alarm sound of the phone, on iOS a tone of this library. `silent` turns
  the sound of all levels off. Or use the name of a file without its extension. On Android it lies in
  `android/app/src/main/res/raw`, also works before the first unlock, and only applies to `loud` and
  `alarm`. On iOS it is a `caf`, `wav` or `aiff` file of less than 30 seconds in the app bundle.
  Android also takes a content URI.
- **Vibration and lock screen (Android):** `vibrate` turns the vibration of `loud` and `alarm` off.
  `lockScreen` is `full`, `title-only` or `hidden`. A ringing alarm with `hidden` shows a neutral
  text. On iOS the user decides both in the settings of the phone.
- **Buttons:** `buttonTexts` names the buttons for stopping and snoozing, and `later` the one that
  [leaves the question](#protect-against-careless-taps-android). The line above that question is
  `ringScreen.stoppedText`. Use them when your app has a language setting of its own. From iOS 26.1
  on, "Stop" on an alarm always follows the language of the iPhone.
- **Other texts:** Declare a string with the same name in your app to replace or translate a text of
  [strings.xml](../android/src/main/res/values/strings.xml). On iOS put these names into the
  `Localizable.strings` of your app: `persistent_alarm_stop`, `persistent_alarm_snooze`,
  `persistent_alarm_missed` (with `%@` for the time), `persistent_alarm_test_title`,
  `persistent_alarm_test_body` and `persistent_alarm_test_action`.
  [`runTest`](api.md#runtest) also takes the texts of the test as options.
- **Icon (Android):** A drawable with the name `persistent_alarm_notification` replaces the icon.

### Alarms of iOS 26

iOS draws these alarms itself. They show the title but not the body, and have room for one button
next to "Stop": the first action with `completes`, otherwise snooze. "Stop" only stops the sound. A
reminder then stays in the list of notifications with all of its actions. Several alarms can ring at
the same time, and `stopRinging` stops all of them. With `sound: 'silent'` an alarm is always a
notification, because these alarms cannot be silent.

## Limits

| What                                | Limit |
| ----------------------------------- | ----- |
| Stages per reminder                 | 50    |
| Notifications per occurrence        | 1000  |
| Actions per item                    | 3     |
| Entries in `dates`                  | 1000  |
| Items registered at once (Android)  | 400   |
| Notifications planned at once (iOS) | 60    |

iOS plans less far ahead than Android, see
[How far ahead iOS plans](ios-setup.md#how-far-ahead-ios-plans).

Android accepts 500 alarms per app. The library registers the 400 nearest items and moves the others
up in time. A notification has room for three buttons, the full screen view shows all of them.

Several alarms at the same time ring one after the other. While a stage with level `loud` or `alarm`
comes next, Android shows the alarm symbol in the status bar.
