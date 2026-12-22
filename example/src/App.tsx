import { useCallback, useEffect, useState } from 'react';
import {
  AppState,
  Pressable,
  ScrollView,
  StatusBar,
  StyleSheet,
  Switch,
  Text,
  View,
} from 'react-native';
import {
  addListener,
  cancel,
  complete,
  drainEvents,
  getReliability,
  getScheduled,
  openSettings,
  requestNotificationPermission,
  runTest,
  scheduleAlarm,
  scheduleReminder,
  undoComplete,
  type AlarmEvent,
  type ReliabilityIssue,
  type ScheduledItem,
  type ScheduleResult,
} from 'react-native-persistent-alarm';

const MAX_LOG = 200;

const theme = { background: '#102A43', text: '#F0F4F8', accent: '#F7C948' };

export default function App() {
  const [reliability, setReliability] = useState<ReliabilityIssue[]>([]);
  const [scheduled, setScheduled] = useState<ScheduledItem[]>([]);
  const [log, setLog] = useState<AlarmEvent[]>([]);
  const [message, setMessage] = useState('Ready');
  // On at first, so that trying the buttons does not startle anybody.
  const [silent, setSilent] = useState(true);
  const noise = silent ? ({ sound: 'silent', vibrate: false } as const) : {};

  const run = useCallback(async (work: () => Promise<string | void>) => {
    try {
      const result = await work();
      if (result) setMessage(result);
    } catch (error) {
      const { code, message: text } = error as { code?: string } & Error;
      setMessage(`${code ?? 'Error'}: ${text}`);
    }
  }, []);

  const refresh = useCallback(
    () =>
      run(async () => {
        // A real app would store the events here and wait until that is done.
        await drainEvents((events) => {
          setLog((known) => merge(known, events));
        });
        setScheduled(await getScheduled());
        setReliability(await getReliability());
      }),
    [run]
  );

  useEffect(() => {
    refresh();
    const live = addListener(() => refresh());
    const state = AppState.addEventListener('change', (next) => {
      if (next === 'active') refresh();
    });
    return () => {
      live.remove();
      state.remove();
    };
  }, [refresh]);

  const schedule = (work: () => Promise<ScheduleResult>) =>
    run(async () => {
      const result = await work();
      await refresh();
      return describe(result);
    });

  const alarmInOneMinute = () =>
    schedule(() =>
      scheduleAlarm({
        id: 'example-alarm',
        title: 'Wake up',
        body: 'This alarm was planned one minute ago.',
        schedule: { type: 'once', at: localTime(60) },
        actions: [{ id: 'up', title: 'I am up', completes: true }],
        snoozeMinutes: 1,
        theme,
        ...noise,
      })
    );

  const reminderChain = () =>
    schedule(() =>
      scheduleReminder({
        id: 'example-reminder',
        schedule: { type: 'once', at: localTime(10) },
        stages: [
          { afterMinutes: 0, title: 'Water the plants', level: 'quiet' },
          {
            afterMinutes: 1,
            title: 'Water the plants',
            level: silent ? 'quiet' : 'normal',
          },
          {
            afterMinutes: 2,
            title: 'The plants are still waiting',
            level: 'loud',
          },
          {
            afterMinutes: 3,
            title: 'The plants are really thirsty',
            body: 'This is the last stage.',
            level: 'alarm',
          },
        ],
        actions: [
          { id: 'done', title: 'Done', completes: true },
          { id: 'open', title: 'Open app', opensApp: true },
        ],
        snoozeMinutes: 1,
        theme,
        ...noise,
      })
    );

  const cancelAll = () =>
    run(async () => {
      const items = await getScheduled();
      for (const item of items) await cancel(item.id);
      await refresh();
      return `Cancelled ${items.length}`;
    });

  const toggle = (
    change: (id: string, occurrence: string) => Promise<void>,
    id: string,
    occurrence: string
  ) =>
    run(async () => {
      await change(id, occurrence);
      await refresh();
    });

  return (
    <ScrollView
      style={styles.screen}
      contentContainerStyle={styles.content}
      testID="screen"
    >
      <StatusBar barStyle="dark-content" />
      <Text style={styles.title}>Persistent Alarm</Text>
      <Text style={styles.message} testID="message">
        {message}
      </Text>

      <View style={styles.row}>
        <Text style={styles.rowText}>Silent, without vibration</Text>
        <Switch
          accessibilityLabel="Silent, without vibration"
          onValueChange={setSilent}
          testID="silent"
          value={silent}
        />
      </View>
      <Button
        id="alarm-in-1-minute"
        title="Alarm in 1 minute"
        onPress={alarmInOneMinute}
      />
      <Button
        id="reminder-chain"
        title="Reminder chain"
        onPress={reminderChain}
      />
      <Button
        id="test-in-10-seconds"
        title="Test in 10 seconds"
        onPress={() =>
          schedule(() =>
            runTest({ inSeconds: 10, level: silent ? 'quiet' : 'alarm' })
          )
        }
      />
      <Button id="cancel-all" title="Cancel all" onPress={cancelAll} />

      <Text style={styles.heading}>Reliability</Text>
      <Button
        id="request-notifications"
        title="Allow notifications"
        small
        onPress={() =>
          run(async () => {
            const result = await requestNotificationPermission();
            await refresh();
            return `Notifications: ${result}`;
          })
        }
      />
      {reliability.map(({ id, status, settings }) => (
        <View key={id} style={styles.row} testID={`reliability-${id}`}>
          <Text style={[styles.rowText, styles[status]]}>
            {id}: {status}
          </Text>
          {settings && status !== 'ok' ? (
            <Button
              id={`fix-${id}`}
              title="Fix"
              small
              onPress={() => run(() => openSettings(settings))}
            />
          ) : null}
        </View>
      ))}

      <Text style={styles.heading}>Planned</Text>
      <View testID="scheduled-list">
        {scheduled.length === 0 ? <Text>Nothing</Text> : null}
        {scheduled.map((item) => {
          const occurrence = item.openOccurrence ?? item.nextOccurrence;
          return (
            <View
              key={item.id}
              style={styles.row}
              testID={`scheduled-${item.id}`}
            >
              <Text style={styles.rowText}>
                {item.id} ({item.precision}){'\n'}
                next: {time(item.nextTriggerAt)} {item.nextLevel ?? ''}
                {'\n'}
                running: {item.openOccurrence ?? 'no'}
              </Text>
              {occurrence ? (
                <Button
                  id={`complete-${item.id}`}
                  title="Complete"
                  small
                  onPress={() => toggle(complete, item.id, occurrence)}
                />
              ) : null}
            </View>
          );
        })}
      </View>

      <Text style={styles.heading}>Events</Text>
      <Button
        id="clear-log"
        title="Clear log"
        small
        onPress={() => setLog([])}
      />
      <View testID="event-log">
        {log.map((event) => {
          const { eventId, id, occurrence } = event;
          return (
            <View key={eventId} style={styles.row} testID="event">
              <Text style={styles.rowText}>{line(event)}</Text>
              {event.type === 'completed' && id && occurrence ? (
                <Button
                  id={`undo-${eventId}`}
                  title="Undo"
                  small
                  onPress={() => toggle(undoComplete, id, occurrence)}
                />
              ) : null}
            </View>
          );
        })}
      </View>
    </ScrollView>
  );
}

function Button(props: {
  id: string;
  title: string;
  small?: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      onPress={props.onPress}
      style={({ pressed }) => [
        styles.button,
        props.small && styles.small,
        pressed && styles.pressed,
      ]}
      testID={props.id}
    >
      <Text style={styles.buttonText}>{props.title}</Text>
    </Pressable>
  );
}

/** Newest first. An event can arrive twice, so known ones are skipped. */
function merge(known: AlarmEvent[], events: AlarmEvent[]): AlarmEvent[] {
  const ids = new Set(known.map((event) => event.eventId));
  const added = events.filter((event) => !ids.has(event.eventId));
  return [...added.reverse(), ...known].slice(0, MAX_LOG);
}

function describe(result: ScheduleResult): string {
  const warnings = result.warnings.map((issue) => issue.id).join(', ');
  return (
    `${result.id}: ${result.precision}, next ${time(result.nextTriggerAt)}` +
    (warnings ? `, warnings: ${warnings}` : '')
  );
}

function line(event: AlarmEvent): string {
  const details = [
    event.id,
    event.level,
    event.stage === undefined ? undefined : `stage ${event.stage}`,
    event.actionId,
    event.source,
    event.reason,
  ].filter(Boolean);
  const planned =
    event.plannedAt === undefined
      ? ''
      : `\nplanned ${time(event.plannedAt)}, difference ${event.at - event.plannedAt} ms`;
  return `${event.type} at ${time(event.at)}\n${details.join(' · ')}${planned}`;
}

const pad = (value: number, length = 2) => String(value).padStart(length, '0');

function time(millis: number | null): string {
  if (millis === null) return '–';
  const date = new Date(millis);
  return (
    `${pad(date.getHours())}:${pad(date.getMinutes())}:` +
    `${pad(date.getSeconds())}.${pad(date.getMilliseconds(), 3)}`
  );
}

/** The local time in some seconds, like 2026-12-22T08:00:30. */
function localTime(inSeconds: number): string {
  const date = new Date(Date.now() + inSeconds * 1000);
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: '#FFFFFF' },
  content: {
    gap: 8,
    paddingHorizontal: 16,
    paddingTop: (StatusBar.currentHeight ?? 48) + 16,
    paddingBottom: 64,
  },
  title: { fontSize: 24, fontWeight: '700', color: '#102A43' },
  heading: {
    marginTop: 16,
    fontSize: 18,
    fontWeight: '600',
    color: '#102A43',
  },
  message: { color: '#334E68' },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    minHeight: 48,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: '#BCCCDC',
  },
  rowText: { flex: 1, fontSize: 13, color: '#243B53' },
  button: {
    minHeight: 48,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 12,
    paddingHorizontal: 16,
    backgroundColor: '#243B53',
  },
  small: { alignSelf: 'center' },
  pressed: { opacity: 0.7 },
  buttonText: { color: '#FFFFFF', fontWeight: '600' },
  ok: { color: '#0F7B4B' },
  problem: { color: '#BA2525', fontWeight: '600' },
  unknown: { color: '#8D5B00' },
});
