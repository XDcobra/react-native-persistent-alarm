# react-native-persistent-alarm

Reliable local alarms and persistent multi-stage reminders for React Native. No Expo, no server.

- **Alarms** ring over the lock screen until somebody reacts, like in a clock app.
- **Reminders** go through stages, from a quiet notification to a ringing alarm, until somebody
  completes them.
- Everything is planned and stored on the phone. It works without JavaScript, after a reboot (also
  before the first unlock), after an app update and after a change of the clock or the time zone.
- Stopping, dismissing or snoozing never counts as completed. One occurrence gives exactly one
  `completed` event, and no event is lost while your app is closed.
- When the phone does not allow something, the library says so instead of failing silently.

| Platform | Status                                                         |
| -------- | -------------------------------------------------------------- |
| Android  | API level 26 (Android 8) and newer, New Architecture only      |
| iOS      | Not implemented yet. Every call rejects with `E_UNSUPPORTED`   |

> **In development.** There is no release on npm yet. Android has automated tests, the tests on real
> phones are not finished. iOS is being written.

## Installation

```sh
npm install react-native-persistent-alarm
```

Your app needs `minSdkVersion` 26 or higher.

### Permissions your app has to add

The library declares everything that is harmless for every app. Three permissions are up to you,
because app stores have rules for them. Add them to `android/app/src/main/AndroidManifest.xml`:

```xml
<!-- Exact alarms on Android 13 and newer. Granted at installation. -->
<uses-permission android:name="android.permission.USE_EXACT_ALARM" />
<!-- Exact alarms on Android 12, which does not know the permission above. -->
<uses-permission
    android:name="android.permission.SCHEDULE_EXACT_ALARM"
    android:maxSdkVersion="32" />
<!-- The full screen view of level "alarm". -->
<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />
```

- `USE_EXACT_ALARM` is meant for apps whose core function is an alarm clock, a timer or a calendar.
  Google Play [checks this](https://support.google.com/googleplay/android-developer/answer/16558241)
  and refuses other apps.
- Other apps use `SCHEDULE_EXACT_ALARM` without `maxSdkVersion`. From Android 14 on the user has to
  allow it: `openSettings('exact-alarms')` opens the page.
- Without either permission everything still works, but **the phone may deliver up to an hour late**
  and, from Android 14 on, alarms ring through an insistent notification instead of the ringing
  service. The result then says `precision: 'inexact'`.
- From Android 14 on `USE_FULL_SCREEN_INTENT` is granted automatically only to
  [alarm and calling apps](https://support.google.com/googleplay/android-developer/answer/13392821).
  For others the user has to allow it: `openSettings('full-screen-intent')`.

Ask for the permission to show notifications at a suitable moment:

```ts
const permission = await requestNotificationPermission(); // 'granted' | 'denied' | 'blocked'
```

### Before the first unlock

After a reboot Android starts your app process for an alarm even if the phone is still locked. Then
`Application.onCreate` runs while the normal storage is not available. Code there must not touch
`SharedPreferences`, databases or files in the normal storage without checking
`UserManager.isUserUnlocked` first, or the process crashes and the alarm with it. This includes
libraries that start themselves through a `ContentProvider` with `directBootAware="true"`.

React Native itself does not need the normal storage as long as native libraries are loaded directly
from the APK. That is the default, `useLegacyPackaging = true` in your Gradle files changes it.

## Usage

### An alarm

```ts
import { scheduleAlarm } from 'react-native-persistent-alarm';

const result = await scheduleAlarm({
  id: 'wake-up',
  title: 'Wake up',
  schedule: { type: 'weekly', time: '07:30', days: ['mon', 'tue', 'wed'] },
  actions: [{ id: 'up', title: 'I am up', completes: true }],
  snoozeMinutes: 10,
});

if (result.precision === 'inexact' || result.warnings.length > 0) {
  // Tell the user, see "Reliability".
}
```

### A reminder with stages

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

Only an action with `completes: true` or a call of `complete()` ends the chain. Otherwise it ends
when the next occurrence starts, with an `expired` event.

| Level    | What happens                                                                              |
| -------- | ----------------------------------------------------------------------------------------- |
| `quiet`  | Notification without sound                                                                |
| `normal` | Notification with the notification sound                                                  |
| `loud`   | Rings for 30 seconds with the alarm volume, also when the phone is silent                 |
| `alarm`  | Rings for up to 10 minutes with the alarm volume and a full screen view on a locked phone |

### Schedules and time zones

```ts
{ type: 'once', at: '2026-12-22T08:00' }
{ type: 'weekly', time: '08:00', days: ['mon', 'fri'] }
{ type: 'dates', time: '08:00', dates: ['2026-12-22', '2026-12-25'] }
```

All times are local times. By default they follow the phone when the user travels. Use
`timeZone: { fixed: 'Europe/Berlin' }` to keep the moment instead. A time that a daylight saving
change skips moves to the first valid moment after the gap. A time that happens twice means the
first one.

An occurrence is identified by its planned local time, such as `2026-12-22T08:00`. That is what
`complete(id, occurrence)` and `undoComplete(id, occurrence)` take and what events carry.

`dates` ends with its last date. Schedule again in time, `scheduledUntil` in the result says when.

### Events

```ts
import { addListener, drainEvents } from 'react-native-persistent-alarm';

async function sync() {
  await drainEvents(async (events) => {
    for (const event of events) {
      if (event.type === 'completed') await save(event.eventId, event.occurrence);
    }
  });
}

sync(); // at every start of the app
const subscription = addListener(() => sync()); // while it is running
```

Events are stored on the phone before anything else happens. `drainEvents` removes them only after
your handler has finished. If it throws or the app dies, they are delivered again, so skip an
`eventId` you already know.

| Type                                              | Meaning                                                   |
| ------------------------------------------------- | --------------------------------------------------------- |
| `fired`                                           | A stage or an alarm was due, compare `plannedAt` and `at` |
| `completed`, `reopened`                           | Completed, or taken back with `undoComplete`              |
| `action`                                          | Tap on an action without `completes`                      |
| `snoozed`, `stopped`, `dismissed`, `timeout`      | Reactions, or none. The occurrence is **not** completed   |
| `missed`                                          | An alarm could not ring in time, for example phone off    |
| `expired`                                         | A chain ended without completion                          |
| `degraded`                                        | Something did not work as promised, see `reason`          |

After downtime a reminder shows only the latest stage that is due (`merged` counts the others) and
goes on from there. An alarm still rings when it is at most 10 minutes late after a restart, or 70
minutes when the phone delivers it late. Otherwise it leaves a silent notification and a `missed`
event.

### Reliability

```ts
import { getReliability, openSettings, runTest } from 'react-native-persistent-alarm';

const report = await getReliability();
// [{ id: 'exact-alarms', status: 'problem', settings: 'exact-alarms' }, ...]
const problems = report.filter((issue) => issue.status !== 'ok');

// For example when the user taps "Fix" next to a problem:
await openSettings('exact-alarms');

await runTest({ inSeconds: 10, level: 'alarm' });
```

`vendor-sleep-list` is `unknown` on phones of vendors that put apps to sleep on their own terms,
because no app can read that list. See [dontkillmyapp.com](https://dontkillmyapp.com) for what
users can do there.

After "Force stop" in the settings Android deletes all alarms of an app and does not start it again
until the user opens it. No library can change that. Everything is planned again at the next start.

### All functions

| Function                                    |                                                                     |
| ------------------------------------------- | ------------------------------------------------------------------- |
| `scheduleAlarm(options)`                    | Adds or replaces an alarm                                           |
| `scheduleReminder(options)`                 | Adds or replaces a reminder. The state of its occurrence stays      |
| `complete(id, occurrence)`                  | Completes an occurrence, also one in the future                     |
| `undoComplete(id, occurrence)`              | Takes it back and plans future stages again. Nothing fires at once  |
| `snooze(id, minutes)`                       | Moves the next stage of the running occurrence                      |
| `stopRinging()`                             | Stops the sound, completes nothing                                  |
| `cancel(id)`                                | Removes an item. Events you have not received yet stay              |
| `getScheduled()`                            | Everything that is planned or running                               |
| `drainEvents(handler)`, `addListener(...)`  | See [Events](#events)                                               |
| `getReliability()`, `openSettings(target)`  | See [Reliability](#reliability)                                     |
| `runTest({ inSeconds, level })`             | Shows one level soon. Its events carry the id `__test`              |
| `requestNotificationPermission()`           | Needed since Android 13                                             |

Errors have a `code`: `E_INVALID_ARGUMENT`, `E_UNKNOWN_ID`, `E_UNKNOWN_OCCURRENCE`,
`E_NO_FUTURE_OCCURRENCE`, `E_NOTHING_TO_SNOOZE`, `E_NO_ACTIVITY`, `E_UNSUPPORTED` or `E_INTERNAL`.

### Look, sound and texts

- `theme` sets the colors of the full screen view. The action that completes uses `accent`.
- `sound` is `default`, `silent`, the name of a file in `android/app/src/main/res/raw` or a content
  URI. Raw resources also work before the first unlock.
- `lockScreen` is `full`, `title-only` or `hidden`. A ringing alarm with `hidden` shows a neutral
  text on the lock screen.
- Every text of the library can be replaced or translated with a string of the same name in your
  app, see [strings.xml](android/src/main/res/values/strings.xml). A drawable with the name
  `persistent_alarm_notification` replaces the icon.

### Limits

At most 50 stages, 3 actions and 1000 notifications per occurrence, and 1000 entries in `dates`.
Android accepts 500 alarms per app. The library registers the 400 nearest items and moves the others
up in time. A notification has room for three buttons, the full screen view shows all.

Several alarms at the same time ring one after the other. While a stage with level `loud` or `alarm`
is planned next, Android shows the alarm symbol in the status bar.

## Contributing

- [Development workflow](CONTRIBUTING.md#development-workflow)
- [Sending a pull request](CONTRIBUTING.md#sending-a-pull-request)
- [Code of conduct](CODE_OF_CONDUCT.md)

## License

MIT

---

Made with [create-react-native-library](https://github.com/callstack/react-native-builder-bob)
