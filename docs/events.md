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

| Type        | Meaning                                                                    |
| ----------- | -------------------------------------------------------------------------- |
| `fired`     | A stage or an alarm was due. Compare `plannedAt` and `at` to see the delay |
| `completed` | The occurrence is done. Exactly one per occurrence until `undoComplete`    |
| `reopened`  | `undoComplete` took a completion back                                      |
| `action`    | Tap on an action without `completes`, see `actionId`                       |
| `snoozed`   | Snoozed until `until`                                                      |
| `stopped`   | Somebody stopped the sound. The occurrence is **not** completed            |
| `dismissed` | Somebody swiped the notification away. The occurrence is **not** completed |
| `timeout`   | An alarm rang for 10 minutes and nobody reacted                            |
| `missed`    | An alarm could not ring in time, for example because the phone was off     |
| `expired`   | A reminder ended without completion                                        |
| `degraded`  | Something did not work as promised, see `reason`                           |

The [API reference](api.md#alarmevent) lists all fields.

## Reasons of `degraded`

| Reason                                                                               | Meaning                                                  |
| ------------------------------------------------------------------------------------ | -------------------------------------------------------- |
| `notifications-disabled`, `channel-blocked`                                          | The user turned notifications off, completely or in part |
| `exact-alarms-not-allowed`                                                           | Android may deliver up to an hour late                   |
| `foreground-service-not-allowed`                                                     | An insistent notification rings instead of the service   |
| `alarm-volume-zero`                                                                  | The alarm volume is zero, nothing is audible             |
| `sound-not-found`, `sound-not-playable`, `built-in-tone`                             | Another sound plays instead of the chosen one            |
| `audio-blocked`, `sound-failed`                                                      | The service could not play a sound                       |
| `registration-failed`, `notification-failed`, `processing-failed`, `item-unreadable` | An error in Android or in the stored data                |

The [reliability report](reliability.md) helps to prevent most of them.
