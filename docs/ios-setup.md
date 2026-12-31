# iOS setup

Reminders and alarms work from iOS 15.1 on. An alarm that rings like in the clock app, also while the
iPhone is silent, needs iOS 26 or newer. Both Swift Package Manager and CocoaPods work.

> [!NOTE]
> The alarms of iOS 26 have not rung on a real iPhone yet. So far only planning them is tested, in the
> simulator. Test them on your own iPhone before you rely on them, and please report what you see.

## Alarms that ring while the iPhone is silent

iOS 26 has a framework for alarms, AlarmKit. Say in `Info.plist` why your app needs it:

```xml
<key>NSAlarmKitUsageDescription</key>
<string>Alarms ring at the planned time, even when your iPhone is silent.</string>
```

Then ask the user. iOS shows the dialog only once:

```ts
import {
  openSettings,
  requestAlarmPermission,
} from 'react-native-persistent-alarm';

const permission = await requestAlarmPermission();
if (permission === 'blocked') await openSettings('exact-alarms');
```

Without this permission, and before iOS 26, the level `alarm` is a notification with a sound that
comes again after 1, 2, 3 and 4 minutes until somebody reacts. It is not audible while the iPhone is
silent. `breaksThroughSilent` in the result of every schedule call tells which of the two you get.

## Notifications during a Focus

The levels `loud` and `alarm` may break through a Focus when your app has the capability "Time
Sensitive Notifications". Add it in Xcode, or write it into the `.entitlements` file:

```xml
<key>com.apple.developer.usernotifications.time-sensitive</key>
<true/>
```

## If your app has its own notification delegate

The `AppDelegate` needs no change. The library puts itself in front of the notification delegate of
your app and passes on everything that does not belong to it.

Only when your app sets `UNUserNotificationCenter.current().delegate` later than in
`application:didFinishLaunchingWithOptions:`, add one line after it:

```swift
import PersistentAlarm

PersistentAlarmNotifications.receiveReactions()
```

`getReliability` reports `notification-delegate` when this is missing.

`setNotificationCategories` replaces the buttons of all notifications. When your app calls it, read
the existing categories first and add yours to them.

## How far ahead iOS plans

iOS keeps at most 64 planned notifications per app and runs no code when it shows one. The library
uses up to 60 of them, and fewer when your app plans more than 4 itself. It fills them up again at
every start, whenever the app comes to the foreground, and after every reaction.

| One reminder per day                               | Lasts without opening the app  |
| -------------------------------------------------- | ------------------------------ |
| One stage                                          | 60 days                        |
| Four stages, `quiet`, `normal`, `loud` and `alarm` | 18 days, 32 days with AlarmKit |

An alarm that repeats every week goes on for ever with AlarmKit, as long as it follows the time zone
of the phone and starts at a whole minute. All other alarms are planned one by one, at most 32.

`scheduledUntil` says how far an item is planned. `getReliability` reports `notification-supply` when
less than 48 hours are left.

## On a Mac

An iPhone app can also run on a Mac with Apple silicon. AlarmKit does not work there (macOS 27.3), so
the library treats a Mac like an iPhone before iOS 26: `requestAlarmPermission` resolves with
`unsupported`, and the level `alarm` is a notification. Do not rely on it while the Mac sleeps.

The library cannot install its tone on a Mac either, so the file has to be in your app. CocoaPods adds
it, except with dynamic frameworks. Otherwise add
`node_modules/react-native-persistent-alarm/ios/Resources/persistent-alarm-1.wav` to the target of
your app in Xcode. Without the file a Mac uses the default sound of the system, and `getReliability`
reports `sound`.

## Next

[Check the reliability](reliability.md) on a real iPhone, and read which
[events](events.md#on-ios) arrive later than on Android.
