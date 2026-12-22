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

| Level    | What happens                                                                              |
| -------- | ----------------------------------------------------------------------------------------- |
| `quiet`  | Notification without sound                                                                |
| `normal` | Notification with the notification sound                                                  |
| `loud`   | Rings for 30 seconds with the alarm volume, also when the phone is silent                 |
| `alarm`  | Rings for up to 10 minutes with the alarm volume and a full screen view on a locked phone |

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

## After downtime

- A reminder shows only the latest stage that is due and goes on from there.
- An alarm still rings when it is at most 10 minutes late after a restart, or 70 minutes when the
  phone delivers it late. Otherwise it leaves a silent notification and a `missed` event.

## Change look, sound and texts

- **Colors:** `theme` sets the colors of the full screen view. The action that completes uses
  `accent`.
- **Sound:** `default` is the alarm sound of the phone. Use `silent`, the name of a file in
  `android/app/src/main/res/raw`, or a content URI. Files in `raw` also work before the first unlock.
- **Lock screen:** `lockScreen` is `full`, `title-only` or `hidden`. A ringing alarm with `hidden`
  shows a neutral text.
- **Texts and icon:** Declare a string with the same name in your app to replace or translate a text
  of [strings.xml](../android/src/main/res/values/strings.xml). A drawable with the name
  `persistent_alarm_notification` replaces the icon.

## Limits

| What                              | Limit |
| --------------------------------- | ----- |
| Stages per reminder               | 50    |
| Notifications per occurrence      | 1000  |
| Actions per item                  | 3     |
| Entries in `dates`                | 1000  |
| Items registered at the same time | 400   |

Android accepts 500 alarms per app. The library registers the 400 nearest items and moves the others
up in time. A notification has room for three buttons, the full screen view shows all of them.

Several alarms at the same time ring one after the other. While a stage with level `loud` or `alarm`
comes next, Android shows the alarm symbol in the status bar.
