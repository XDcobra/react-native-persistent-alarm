# Events

The library stores every event on the phone before anything else happens. Your app collects them when
it runs.

## Collect events

Call `drainEvents` at every start, and again whenever something happens while the app is open:

```ts
import {
  addListener,
  drainEvents,
  type AlarmEvent,
} from 'react-native-persistent-alarm';

declare function save(event: AlarmEvent): Promise<void>;

async function sync() {
  await drainEvents(async (events) => {
    for (const event of events) {
      if (event.type === 'completed') await save(event);
    }
  });
}

sync();
const subscription = addListener(() => sync());
```

`drainEvents` removes events only after your handler has finished. When the handler throws or the app
dies, the same events arrive again. **Skip an `eventId` you already know.**

Do not wait for `drainEvents` inside its own handler. Calls run one after the other.

## Types

| Type        | Meaning                                                                            |
| ----------- | ---------------------------------------------------------------------------------- |
| `fired`     | A stage or an alarm was due. Compare `plannedAt` and `at` to see the delay         |
| `completed` | The occurrence is done. Exactly one per occurrence until `undoComplete`            |
| `reopened`  | `undoComplete` took a completion back                                              |
| `action`    | Tap on an action without `completes`, see `actionId`                               |
| `snoozed`   | Snoozed until `until`                                                              |
| `stopped`   | Somebody stopped the sound. The occurrence is **not** completed                    |
| `dismissed` | Somebody swiped the notification away. The occurrence is **not** completed         |
| `timeout`   | An alarm rang for 10 minutes and nobody reacted, 5 minutes on iOS without AlarmKit |
| `missed`    | An alarm could not ring in time, for example because the phone was off             |
| `expired`   | A reminder ended without completion                                                |
| `degraded`  | Something did not work as promised, see `reason`                                   |

The [API reference](api.md#alarmevent) lists all fields.

## Native code on Android

A widget on the home screen has to work while React Native is not running. For that, Kotlin and Java
code of your app can use `com.persistentalarm.PersistentAlarm`:

```kotlin
class MainApplication : Application(), ReactApplication {
  override fun onCreate() {
    super.onCreate()
    PersistentAlarm.addListener { event ->
      if (event.type == "completed") updateWidget(event.id, event.occurrence)
    }
  }
}
```

- `addListener` reports every event, also for a tap on a notification while the app is closed. The
  listener has to be quick. The phone [may still be locked](android-setup.md#before-the-first-unlock)
  after a reboot.
- `complete(context, id, occurrence)` and `undoComplete(context, id, occurrence)` do the same as in
  JavaScript, with the source `app`. Call them on a background thread. They return `false` when
  nothing changed, for example because the phone does not know the occurrence.

`drainEvents` delivers all these events as well.

## Native code on iOS

Swift code of your app can do the same with `PersistentAlarmNative`:

```swift
import PersistentAlarm // PersistentAlarmSwift with Swift Package Manager

@main
class AppDelegate: UIResponder, UIApplicationDelegate {
  func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    PersistentAlarmNative.addListener { event in
      if event.type == "completed" { updateWidget(event.id, event.occurrence) }
    }
    return true
  }
}
```

- `addListener` reports every event, also for a tap on a notification while the app is closed. Add it
  while the app launches. The listener runs on a background queue and has to be quick.
- `complete(id, occurrence:)` and `undoComplete(id, occurrence:)` do the same as in JavaScript, with
  the source `app`. Call them with `try await`. They return `false` when nothing changed, for example
  because the phone does not know the occurrence. When they return, the planned notifications and
  alarms are up to date. When they throw because iOS did not answer, the change is stored all the
  same, see [below](#on-ios).
- All of it has to run in the process of the app. A widget extension has a process of its own, so the
  button of a widget needs a `LiveActivityIntent` that belongs to the app and to the extension.

`drainEvents` delivers all these events as well.

## On iOS

iOS runs no code when it shows a notification, and it does not tell whether the user saw it.

- While the app is closed, `fired`, `timeout` and `expired` are found out later: at the next start, on
  return to the foreground, or when the user reacts. `at` is then the planned time.
- Without permission for notifications there is no `fired`.
- When the user reacts while the app is closed, iOS starts the whole app in the background, including
  its JavaScript. So `drainEvents` can already run there. Store the events in the handler, do not only
  keep them in memory.
- `source` is `full-screen` for reactions on an alarm of iOS 26.
- A tap on an action always removes the notification. The next stage still comes unless the action
  has `completes`.
- Sometimes iOS does not answer for a while, for example right after a restart. `complete`,
  `undoComplete` and an action with `completes` are stored and reported even then, but the `fired`
  events before them can be missing. The call rejects with `E_INTERNAL`, because the notifications
  may not be up to date yet. The library tries once more on its own, and again at the next start or
  return to the foreground.

## Reasons of `degraded`

| Reason                                                                               | Meaning                                                  |
| ------------------------------------------------------------------------------------ | -------------------------------------------------------- |
| `notifications-disabled`, `channel-blocked`                                          | The user turned notifications off, completely or in part |
| `storage-damaged`                                                                    | The stored data was unusable. Schedule everything again  |
| `exact-alarms-not-allowed`                                                           | Android may deliver up to an hour late                   |
| `foreground-service-not-allowed`                                                     | An insistent notification rings instead of the service   |
| `alarm-volume-zero`                                                                  | The alarm volume is zero, nothing is audible             |
| `sound-not-found`, `sound-not-playable`, `built-in-tone`                             | Another sound plays instead of the chosen one            |
| `audio-blocked`, `sound-failed`                                                      | The service could not play a sound                       |
| `registration-failed`, `notification-failed`, `processing-failed`, `item-unreadable` | An error in the system or in the stored data             |

The [reliability report](reliability.md) helps to prevent most of them.
