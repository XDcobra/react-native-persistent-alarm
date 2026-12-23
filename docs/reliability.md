# Reliability

Phones have many settings that delay or silence an alarm. The library cannot change them, but it
knows most of them and opens the page to fix each one.

## Show problems to the user

```ts
import { getReliability, openSettings } from 'react-native-persistent-alarm';

const report = await getReliability();
const problems = report.filter((issue) => issue.status === 'problem');

// When the user taps "Fix" next to a problem:
const settings = problems[0]?.settings;
if (settings) await openSettings(settings);
```

Every schedule call also returns `warnings`, the problems that affect this one item. Check them right
after scheduling.

### On Android

| Id                                                                                                               | Checks                                                                                                                               |
| ---------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| `notifications`                                                                                                  | Notifications are allowed                                                                                                            |
| `channel-quiet`, `channel-normal`, `channel-loud`, `channel-alarm`, `channel-backup`, `channel-backup-vibration` | The user has not turned the channel off or down                                                                                      |
| `exact-alarms`                                                                                                   | Android delivers on time                                                                                                             |
| `full-screen-intent`                                                                                             | The full screen view may open                                                                                                        |
| `display-over-other-apps`                                                                                        | The full screen view may open while the phone is in use. Only when the app [asks for it](android-setup.md#while-the-phone-is-in-use) |
| `battery-optimization`                                                                                           | The app is exempt from battery optimization                                                                                          |
| `vendor-sleep-list`                                                                                              | The vendor does not put the app to sleep                                                                                             |
| `background-restricted`                                                                                          | The user has not restricted the app in the background                                                                                |
| `alarm-volume`                                                                                                   | The alarm volume is not zero                                                                                                         |
| `sound`                                                                                                          | The chosen sound exists. Only in `warnings`                                                                                          |

### On iOS

| Id                      | Checks                                                                                                                                                              |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `notifications`         | Notifications are allowed, as banners and on the lock screen, and not held back for the scheduled summary. Without `settings`, call `requestNotificationPermission` |
| `sound`                 | Sounds are allowed, and the chosen sound exists                                                                                                                     |
| `time-sensitive`        | `loud` and `alarm` may break through a Focus. Without `settings` the app lacks the [capability](ios-setup.md#notifications-during-a-focus)                          |
| `alarm-kit`             | Alarms may ring while the iPhone is silent. Only from iOS 26 on. Without `settings`, call `requestAlarmPermission`                                                  |
| `notification-supply`   | At least 48 hours are planned. Opening the app helps                                                                                                                |
| `notification-delegate` | Reactions reach the library, see [iOS setup](ios-setup.md#if-your-app-has-its-own-notification-delegate)                                                            |

## Test on the phone

`runTest` shows one level soon, so the user can see and hear it:

```ts
import { runTest } from 'react-native-persistent-alarm';

await runTest({ inSeconds: 10, level: 'alarm' });
```

Its events carry the id `__test`. An app with its own language or colors passes them along, with the
same options as for an alarm:

```ts
await runTest({
  inSeconds: 10,
  level: 'alarm',
  title: 'Test alarm',
  body: 'This is how it looks and sounds.',
  doneText: 'Done',
  buttonTexts: { stop: 'Stop' },
  theme: { background: '#102030', text: '#FFFFFF', accent: '#FF9500' },
});
```

When the user answers in your app whether it rang, end the test. `cancel` stops one that rings, and
one that is still planned never starts:

```ts
import { cancel } from 'react-native-persistent-alarm';

await cancel('__test');
```

## What no library can change

- **Silent mode before iOS 26.** No app can ring while the iPhone is silent.
- **An unlocked iPhone before iOS 26.** The sound of a notification stops when its banner goes away,
  after about 7 seconds. On a locked iPhone it plays to its end.
- **Vendor sleep lists (Android).** Samsung, Xiaomi, Huawei and others put apps to sleep on their own terms. No
  app can read that list, so the status is `unknown`. See
  [dontkillmyapp.com](https://dontkillmyapp.com) for what users can do.
- **Force stop (Android).** After "Force stop" in the settings, Android deletes all alarms of the app and does
  not start it again until the user opens it. Everything is planned again at the next start.
