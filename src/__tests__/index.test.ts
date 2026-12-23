import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import type { AlarmEvent, AlarmOptions, ReminderOptions } from '../types';

/** Behaves like the native side: events stay until they are acknowledged. */
const mockStore: AlarmEvent[] = [];
const mockListeners = new Set<(event: string) => void>();
const mockNative = {
  scheduleAlarm: jest.fn(async (options: string) =>
    JSON.stringify({ id: JSON.parse(options).id, warnings: [] })
  ),
  scheduleReminder: jest.fn(async (options: string) =>
    JSON.stringify({ id: JSON.parse(options).id, warnings: [] })
  ),
  complete: jest.fn(async (_id: string, _occurrence: string) => {}),
  undoComplete: jest.fn(async (_id: string, _occurrence: string) => {}),
  snooze: jest.fn(async (_id: string, _minutes: number) => {}),
  stopRinging: jest.fn(async () => {}),
  cancel: jest.fn(async (_id: string) => {}),
  getScheduled: jest.fn(async () => '[{"id":"plants"}]'),
  getEvents: jest.fn(async (limit: number) =>
    JSON.stringify(mockStore.slice(0, limit))
  ),
  acknowledgeEvents: jest.fn(async (eventIds: string) => {
    const ids: string[] = JSON.parse(eventIds);
    const rest = mockStore.filter((event) => !ids.includes(event.eventId));
    mockStore.splice(0, mockStore.length, ...rest);
  }),
  getReliability: jest.fn(async () => '[{"id":"notifications","status":"ok"}]'),
  openSettings: jest.fn(async (_target: string) => {}),
  runTest: jest.fn(async (_options: string) => '{"id":"__test"}'),
  requestNotificationPermission: jest.fn(async () => 'granted'),
  requestAlarmPermission: jest.fn(async () => 'unsupported'),
  onEvent: (listener: (event: string) => void) => {
    mockListeners.add(listener);
    return { remove: () => mockListeners.delete(listener) };
  },
};

jest.mock('../NativePersistentAlarm', () => ({
  __esModule: true,
  default: mockNative,
}));

const {
  addListener,
  cancel,
  complete,
  drainEvents,
  getReliability,
  getScheduled,
  openSettings,
  requestAlarmPermission,
  requestNotificationPermission,
  runTest,
  scheduleAlarm,
  scheduleReminder,
  snooze,
  stopRinging,
  undoComplete,
} = require('../index') as typeof import('../index');

const alarm: AlarmOptions = {
  id: 'wake-up',
  title: 'Wake up',
  schedule: { type: 'once', at: '2026-12-22T08:00' },
};
const reminder: ReminderOptions = {
  id: 'plants',
  schedule: { type: 'weekly', time: '08:00', days: ['mon'] },
  stages: [{ afterMinutes: 0, title: 'Water the plants', level: 'quiet' }],
  actions: [{ id: 'done', title: 'Done', completes: true }],
};

function addEvents(count: number, from = 0) {
  for (let index = from; index < from + count; index++) {
    mockStore.push({
      eventId: `e${index}`,
      type: 'fired',
      id: 'plants',
      at: 0,
    });
  }
}

beforeEach(() => {
  mockStore.length = 0;
  jest.clearAllMocks();
});

describe('requests', () => {
  it('passes options as JSON and returns the parsed result', async () => {
    await expect(scheduleAlarm(alarm)).resolves.toMatchObject({
      id: 'wake-up',
    });
    await expect(scheduleReminder(reminder)).resolves.toMatchObject({
      id: 'plants',
    });
    expect(JSON.parse(mockNative.scheduleAlarm.mock.calls[0]![0])).toEqual(
      alarm
    );
    expect(JSON.parse(mockNative.scheduleReminder.mock.calls[0]![0])).toEqual(
      reminder
    );
  });

  it('rejects invalid input before the native call', async () => {
    const code = 'E_INVALID_ARGUMENT';
    await expect(scheduleAlarm({ ...alarm, id: '' })).rejects.toMatchObject({
      code,
    });
    await expect(
      scheduleReminder({ ...reminder, stages: [] })
    ).rejects.toMatchObject({ code });
    await expect(complete('plants', 'today')).rejects.toMatchObject({ code });
    await expect(undoComplete('', '2026-12-22T08:00')).rejects.toMatchObject({
      code,
    });
    await expect(snooze('plants', 0)).rejects.toMatchObject({ code });
    await expect(
      runTest({ inSeconds: 0, level: 'quiet' })
    ).rejects.toMatchObject({ code });
    expect(mockNative.scheduleAlarm).not.toHaveBeenCalled();
    expect(mockNative.scheduleReminder).not.toHaveBeenCalled();
    expect(mockNative.complete).not.toHaveBeenCalled();
    expect(mockNative.undoComplete).not.toHaveBeenCalled();
    expect(mockNative.snooze).not.toHaveBeenCalled();
    expect(mockNative.runTest).not.toHaveBeenCalled();
  });

  it('passes errors of the native side on', async () => {
    mockNative.scheduleAlarm.mockRejectedValueOnce(
      Object.assign(new Error('nothing in the future'), {
        code: 'E_NO_FUTURE_OCCURRENCE',
      })
    );
    await expect(scheduleAlarm(alarm)).rejects.toMatchObject({
      code: 'E_NO_FUTURE_OCCURRENCE',
    });
  });

  it('forwards the simple calls', async () => {
    await complete('plants', '2026-12-22T08:00');
    await undoComplete('plants', '2026-12-22T08:00');
    await snooze('plants', 5);
    await stopRinging();
    await cancel('plants');
    await openSettings('exact-alarms');
    expect(mockNative.complete).toHaveBeenCalledWith(
      'plants',
      '2026-12-22T08:00'
    );
    expect(mockNative.undoComplete).toHaveBeenCalledTimes(1);
    expect(mockNative.snooze).toHaveBeenCalledWith('plants', 5);
    expect(mockNative.stopRinging).toHaveBeenCalledTimes(1);
    expect(mockNative.cancel).toHaveBeenCalledWith('plants');
    expect(mockNative.openSettings).toHaveBeenCalledWith('exact-alarms');
    await expect(getScheduled()).resolves.toEqual([{ id: 'plants' }]);
    await expect(getReliability()).resolves.toEqual([
      { id: 'notifications', status: 'ok' },
    ]);
    await expect(requestNotificationPermission()).resolves.toBe('granted');
    await expect(requestAlarmPermission()).resolves.toBe('unsupported');
    const test = { inSeconds: 10, level: 'loud', title: 'Hello' } as const;
    await expect(runTest(test)).resolves.toEqual({ id: '__test' });
    expect(JSON.parse(mockNative.runTest.mock.calls[0]![0])).toEqual(test);
    await cancel('__test');
    expect(mockNative.cancel).toHaveBeenCalledWith('__test');
  });
});

describe('drainEvents', () => {
  it('acknowledges only after the handler has finished', async () => {
    addEvents(1);
    let finish = () => {};
    const drain = drainEvents(
      () => new Promise<void>((resolve) => (finish = resolve))
    );
    await new Promise((resolve) => setTimeout(resolve, 10));
    expect(mockNative.acknowledgeEvents).not.toHaveBeenCalled();
    finish();
    await expect(drain).resolves.toBe(1);
    expect(mockNative.acknowledgeEvents).toHaveBeenCalledWith('["e0"]');
    expect(mockStore).toHaveLength(0);
  });

  it('keeps the events when the handler throws and delivers them again', async () => {
    addEvents(2);
    await expect(
      drainEvents(() => {
        throw new Error('disk full');
      })
    ).rejects.toThrow('disk full');
    expect(mockStore).toHaveLength(2);

    const seen: string[] = [];
    await drainEvents((events) => {
      seen.push(...events.map((event) => event.eventId));
    });
    expect(seen).toEqual(['e0', 'e1']);
    expect(mockStore).toHaveLength(0);
  });

  it('delivers in batches and in order', async () => {
    addEvents(250);
    const sizes: number[] = [];
    const seen: string[] = [];
    await expect(
      drainEvents((events) => {
        sizes.push(events.length);
        seen.push(...events.map((event) => event.eventId));
      })
    ).resolves.toBe(250);
    expect(sizes).toEqual([100, 100, 50]);
    expect(seen).toEqual(
      Array.from({ length: 250 }, (_, index) => `e${index}`)
    );
  });

  it('delivers an event once when two calls overlap', async () => {
    addEvents(3);
    const seen: string[] = [];
    const handler = async (events: AlarmEvent[]) => {
      await new Promise((resolve) => setTimeout(resolve, 5));
      seen.push(...events.map((event) => event.eventId));
    };
    await Promise.all([drainEvents(handler), drainEvents(handler)]);
    expect(seen).toEqual(['e0', 'e1', 'e2']);
  });

  it('includes events that arrive during the handler', async () => {
    addEvents(1);
    let calls = 0;
    await drainEvents(() => {
      calls += 1;
      if (calls === 1) addEvents(1, 1);
    });
    expect(calls).toBe(2);
    expect(mockStore).toHaveLength(0);
  });

  it('does not call the handler when there is nothing', async () => {
    const handler = jest.fn<() => void>();
    await expect(drainEvents(handler)).resolves.toBe(0);
    expect(handler).not.toHaveBeenCalled();
  });
});

describe('addListener', () => {
  it('delivers parsed events until it is removed', () => {
    const listener = jest.fn();
    const subscription = addListener(listener);
    mockListeners.forEach((emit) => emit('{"eventId":"e1","type":"fired"}'));
    expect(listener).toHaveBeenCalledWith({ eventId: 'e1', type: 'fired' });
    subscription.remove();
    expect(mockListeners.size).toBe(0);
  });
});
