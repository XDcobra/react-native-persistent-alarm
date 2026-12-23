# Android setup

Set `minSdkVersion` to 26 or higher. The library declares every permission that is harmless for all
apps. Three permissions are up to you, because app stores have rules for them.

## Exact alarms

Without a permission for exact alarms, Android may deliver **up to an hour late**. There are two
permissions, and which one you may use depends on your app.

**Your app is an alarm clock, a timer or a calendar.** Use `USE_EXACT_ALARM`. Android grants it at
installation. Google Play [checks the use](https://support.google.com/googleplay/android-developer/answer/16558241)
and refuses other apps. Android 12 does not know this permission and needs the older one:

```xml
<uses-permission android:name="android.permission.USE_EXACT_ALARM" />
<uses-permission
    android:name="android.permission.SCHEDULE_EXACT_ALARM"
    android:maxSdkVersion="32" />
```

**Any other app.** Use only `SCHEDULE_EXACT_ALARM`. From Android 14 on, the user has to allow it:

```xml
<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
```

```ts
import { openSettings, scheduleAlarm } from 'react-native-persistent-alarm';

const result = await scheduleAlarm({
  id: 'wake-up',
  title: 'Wake up',
  schedule: { type: 'once', at: '2026-12-22T07:30' },
});

if (result.precision === 'inexact') {
  // Explain why first, then:
  await openSettings('exact-alarms');
}
```

Without permission, alarms on Android 14 and newer also ring through an insistent notification
instead of the ringing service.

## Full screen view

The level `alarm` opens a full screen view on a locked phone. It needs this permission:

```xml
<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />
```

From Android 14 on, only [alarm and calling apps](https://support.google.com/googleplay/android-developer/answer/13392821)
get it automatically. In other apps the user has to allow it: `openSettings('full-screen-intent')`.
Without it the alarm still rings and shows a notification.

### While the phone is in use

On an unlocked phone, Android only shows a notification for the ringing alarm. Some Samsung phones
shrink it to a small icon after a moment, and the user has to pull down the notifications to find the
buttons. To open the full screen view there as well, add this permission:

```xml
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
```

The user has to allow it on a settings page, `openSettings('display-over-other-apps')`. From Android
11 on this page is a list of all apps, so tell the user to look for yours. From Android 15 on, an app
that was not installed from a store may first need "Allow restricted settings" in the menu of its app
info. The [reliability report](reliability.md) contains the permission as soon as the app declares it.
Debug builds of React Native always do.

The view does not cover a call. Phones with little memory (Android Go) do not have this permission.

## Notifications

Since Android 13 the user has to allow notifications. Ask at a moment when it is clear why:

```ts
import {
  openSettings,
  requestNotificationPermission,
} from 'react-native-persistent-alarm';

const permission = await requestNotificationPermission();
if (permission === 'blocked') await openSettings('notifications');
```

## Before the first unlock

After a reboot, Android starts your app process for an alarm even while the phone is still locked.
`Application.onCreate` then runs while the normal storage is not available.

Code that runs there must not touch `SharedPreferences`, databases or files without checking
`UserManager.isUserUnlocked` first. Otherwise the process crashes, and the alarm with it. The same
goes for libraries that start themselves through a `ContentProvider` with `directBootAware="true"`.

React Native itself does not need the normal storage, as long as native libraries are loaded directly
from the APK. That is the default. `useLegacyPackaging = true` in your Gradle files changes it.

## Next

[Check the reliability](reliability.md) on real phones. Some vendors put apps to sleep on their own
terms.
