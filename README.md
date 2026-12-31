# react-native-persistent-alarm

<div align="center">

[![npm version](https://img.shields.io/npm/v/react-native-persistent-alarm.svg)](https://www.npmjs.com/package/react-native-persistent-alarm)
[![npm downloads](https://img.shields.io/npm/dm/react-native-persistent-alarm.svg)](https://www.npmjs.com/package/react-native-persistent-alarm)
[![License](https://img.shields.io/github/license/XDcobra/react-native-persistent-alarm.svg)](https://github.com/XDcobra/react-native-persistent-alarm/blob/main/LICENSE)
[![CI](https://github.com/XDcobra/react-native-persistent-alarm/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/XDcobra/react-native-persistent-alarm/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-Supported-green)](https://www.android.com/)
[![iOS](https://img.shields.io/badge/iOS-Supported-blue)](https://www.apple.com/ios/)

</div>

Reliable local alarms, notifications and multi-stage reminders for React Native. No Expo, no server.

|                                                                                                              Alarm                                                                                                               |                                                                                                   Notification                                                                                                    |                                                                                     Example app                                                                                      |
| :------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------: | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------: | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------: |
| <img src="https://raw.githubusercontent.com/XDcobra/react-native-persistent-alarm/main/example/screenshots/alarm.png" width="250" alt="Full screen view of a ringing alarm with the button Snooze and the slider Slide to stop"> | <img src="https://raw.githubusercontent.com/XDcobra/react-native-persistent-alarm/main/example/screenshots/reminder.png" width="250" alt="Notification of a reminder with the buttons Done, Open app and Snooze"> | <img src="https://raw.githubusercontent.com/XDcobra/react-native-persistent-alarm/main/example/screenshots/app.png" width="250" alt="Example app with planned reminders and events"> |

## Features

- **Alarms** that ring over the lock screen until somebody reacts, like in a clock app. On iOS from
  iOS 26 on.
- **Notifications** with your own buttons and snooze, which also work while the app is closed.
- **Reminders in stages**, from a quiet notification to a ringing alarm, until somebody completes
  them.
- **Works without your app running.** Alarms survive a closed app, a reboot, an app update and a
  change of the clock or the time zone.
- **No lost reactions.** What the user taps while the app is closed is stored and handed over at the
  next start.
- **Ready for your own widgets.** Kotlin and Swift code of your app can complete a reminder and hear
  about every change while React Native is not running. The widget itself is yours to build, see
  [native code](docs/events.md#native-code-on-android).
- **Tells you what is wrong.** A report lists every phone setting that can delay or silence an alarm
  and opens the page to fix it.

## Requirements

- React Native with the New Architecture, tested with 0.89
- Android 8.0 (API level 26) or newer
- iOS 15.1 or newer. Alarms that ring while the iPhone is silent need iOS 26. On a Mac with Apple
  silicon an iPhone app only gets [notifications](docs/ios-setup.md#on-a-mac)

> [!NOTE]
> The alarms of iOS 26 have not been verified on a real iPhone yet. Reminders and alarms through
> notifications were tested on an iPhone with iOS 16.

## Installation

```sh
npm install react-native-persistent-alarm
```

**Android:** Add the permissions for exact alarms and for the full screen view to
`android/app/src/main/AndroidManifest.xml`:

```xml
<uses-permission android:name="android.permission.USE_EXACT_ALARM" />
<uses-permission
    android:name="android.permission.SCHEDULE_EXACT_ALARM"
    android:maxSdkVersion="32" />
<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />
```

Google Play allows `USE_EXACT_ALARM` only for some kinds of apps. Read
[Android setup](docs/android-setup.md) before you publish yours.

**iOS:** Say in `Info.plist` why your app needs alarms:

```xml
<key>NSAlarmKitUsageDescription</key>
<string>Alarms ring at the planned time, even when your iPhone is silent.</string>
```

[iOS setup](docs/ios-setup.md) shows how notifications get through a Focus.

## Quick start

Ask for permission, then schedule an alarm:

```ts
import {
  requestAlarmPermission,
  requestNotificationPermission,
  scheduleAlarm,
} from 'react-native-persistent-alarm';

await requestNotificationPermission();
await requestAlarmPermission(); // shows a dialog on iOS 26 and newer

const result = await scheduleAlarm({
  id: 'wake-up',
  title: 'Wake up',
  schedule: { type: 'weekly', time: '07:30', days: ['mon', 'tue', 'wed'] },
  actions: [{ id: 'up', title: 'I am up', completes: true }],
  snoozeMinutes: 10,
});

console.log(result.nextOccurrence, result.warnings);
```

Or a reminder that gets louder until it is completed:

```ts
import { scheduleReminder } from 'react-native-persistent-alarm';

await scheduleReminder({
  id: 'plants',
  schedule: { type: 'weekly', time: '18:00', days: ['mon', 'thu'] },
  stages: [
    { afterMinutes: 0, title: 'Water the plants', level: 'quiet' },
    { afterMinutes: 30, title: 'Water the plants', level: 'normal' },
    { afterMinutes: 120, title: 'They are still thirsty', level: 'alarm' },
  ],
  actions: [{ id: 'done', title: 'Done', completes: true }],
});
```

Collect what happened, also while the app was closed:

```ts
import { drainEvents } from 'react-native-persistent-alarm';

await drainEvents((events) => {
  for (const event of events) {
    if (event.type === 'completed') console.log(event.id, event.occurrence);
  }
});
```

## Documentation

| Guide                                                | Read it to                                               |
| ---------------------------------------------------- | -------------------------------------------------------- |
| [Android setup](docs/android-setup.md)               | Choose the permissions and prepare your app for a reboot |
| [iOS setup](docs/ios-setup.md)                       | Allow alarms and see how far ahead iOS plans             |
| [Alarms and reminders](docs/alarms-and-reminders.md) | Use schedules, stages, levels, snooze, sounds and colors |
| [Events](docs/events.md)                             | Store reactions safely and react while the app is open   |
| [Reliability](docs/reliability.md)                   | Find and fix settings that delay or silence alarms       |
| [API reference](docs/api.md)                         | Look up every function, option, event and error          |

## Example app

The [example app](example) shows every function on one screen. Run it with `yarn` and
`yarn example android` or `yarn example ios`.

## Contributing

Bug reports and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) explains the setup and
the tests, [CHANGELOG.md](CHANGELOG.md) lists what changed. Everybody follows the
[code of conduct](CODE_OF_CONDUCT.md).

## License

[MIT](LICENSE)
