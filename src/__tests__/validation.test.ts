import { describe, expect, it } from '@jest/globals';
import type { AlarmOptions, ReminderOptions } from '../types';
import {
  PersistentAlarmError,
  validateAlarm,
  validateOccurrence,
  validateReminder,
  validateSnooze,
  validateTest,
} from '../validation';

const alarm: AlarmOptions = {
  id: 'wake-up',
  title: 'Wake up',
  schedule: { type: 'once', at: '2026-12-22T08:00' },
};

const reminder: ReminderOptions = {
  id: 'plants',
  schedule: { type: 'weekly', time: '08:00', days: ['mon', 'sun'] },
  timeZone: { fixed: 'Europe/Berlin' },
  stages: [
    { afterMinutes: 0, title: 'Water the plants', level: 'quiet' },
    {
      afterMinutes: 30,
      title: 'Still thirsty',
      body: 'All of them',
      level: 'alarm',
      repeatEveryMinutes: 5,
      repeatCount: 3,
    },
  ],
  actions: [{ id: 'done', title: 'Done', completes: true }],
  sound: 'chime',
  vibrate: false,
  snoozeMinutes: 10,
  lockScreen: 'title-only',
  theme: { background: '#102030', text: '#ffffff', accent: '#00FF00' },
  buttonTexts: { stop: 'Quiet', snooze: 'Later', later: 'Not now' },
  ringScreen: {
    slideToStop: true,
    actionsAfterStop: false,
    stoppedText: 'All quiet',
  },
};

function errorOf(run: () => void): string {
  try {
    run();
  } catch (error) {
    expect(error).toBeInstanceOf(PersistentAlarmError);
    expect((error as PersistentAlarmError).code).toBe('E_INVALID_ARGUMENT');
    return (error as Error).message;
  }
  return 'no error';
}

/** Calls the validation the way untyped JavaScript would. */
const alarmError = (change: object) =>
  errorOf(() => validateAlarm({ ...alarm, ...change } as AlarmOptions));
const reminderError = (change: object) =>
  errorOf(() =>
    validateReminder({ ...reminder, ...change } as ReminderOptions)
  );
const stage = { afterMinutes: 0, title: 'Water the plants', level: 'quiet' };

describe('validation', () => {
  it('accepts complete options', () => {
    expect(errorOf(() => validateAlarm(alarm))).toBe('no error');
    expect(errorOf(() => validateReminder(reminder))).toBe('no error');
  });

  it('treats undefined and null like a missing option', () => {
    expect(alarmError({ body: undefined, theme: null })).toBe('no error');
    expect(alarmError({ ringScreen: null })).toBe('no error');
    expect(alarmError({ ringScreen: { slideToStop: null } })).toBe('no error');
    expect(alarmError({ ringScreen: { stoppedText: null } })).toBe('no error');
    expect(alarmError({ unknown: undefined })).toBe('no error');
  });

  it('names the field and the reason', () => {
    expect(alarmError({ title: undefined })).toBe('title: is required');
    expect(alarmError({ title: ' ' })).toBe('title: must not be empty');
    expect(alarmError({ id: 5 })).toBe('id: must be a string');
    expect(alarmError({ id: '__test' })).toBe('id: must not start with __');
    expect(alarmError({ tittle: 'x' })).toBe('tittle: is not a known option');
    expect(alarmError({ vibrate: 'yes' })).toBe(
      'vibrate: must be true or false'
    );
    expect(alarmError({ snoozeMinutes: 1.5 })).toBe(
      'snoozeMinutes: must be a whole number between 1 and 1440'
    );
    expect(alarmError({ lockScreen: 'secret' })).toBe(
      'lockScreen: must be one of full, title-only, hidden'
    );
    expect(alarmError({ timeZone: 'Europe/Berlin' })).toBe(
      'timeZone: must be "follow-device" or { fixed: "Area/City" }'
    );
    expect(alarmError({ buttonTexts: { stop: ' ' } })).toBe(
      'buttonTexts.stop: must not be empty'
    );
    expect(alarmError({ buttonTexts: { cancel: 'x' } })).toBe(
      'buttonTexts.cancel: is not a known option'
    );
    expect(alarmError({ buttonTexts: { later: 5 } })).toBe(
      'buttonTexts.later: must be a string'
    );
    expect(alarmError({ ringScreen: true })).toBe(
      'ringScreen: must be an object'
    );
    expect(alarmError({ ringScreen: { slideToStop: 1 } })).toBe(
      'ringScreen.slideToStop: must be true or false'
    );
    expect(reminderError({ ringScreen: { actionsAfterStop: 'yes' } })).toBe(
      'ringScreen.actionsAfterStop: must be true or false'
    );
    expect(alarmError({ ringScreen: { stoppedText: ' ' } })).toBe(
      'ringScreen.stoppedText: must not be empty'
    );
    expect(alarmError({ ringScreen: { stoppedText: 'x'.repeat(201) } })).toBe(
      'ringScreen.stoppedText: must not be longer than 200 characters'
    );
    expect(alarmError({ ringScreen: { slide: true } })).toBe(
      'ringScreen.slide: is not a known option'
    );
    expect(reminderError({ theme: { background: 'red' } })).toBe(
      'theme.background: must be a color like #1A2B3C'
    );
  });

  it('checks schedules', () => {
    expect(alarmError({ schedule: { type: 'daily' } })).toBe(
      'schedule.type: must be one of once, weekly, dates'
    );
    for (const at of [
      '2026-12-22T08:00Z',
      '2026-12-22',
      '2026-02-29T08:00',
      '2026-12-22T24:00',
      new Date(0),
    ]) {
      expect(alarmError({ schedule: { type: 'once', at } })).toContain(
        'schedule.at: must be a local date and time'
      );
    }
    const weekly = { type: 'weekly', time: '08:00', days: ['mon'] };
    expect(alarmError({ schedule: { ...weekly, days: [] } })).toBe(
      'schedule.days: must have between 1 and 7 entries, but has 0'
    );
    expect(alarmError({ schedule: { ...weekly, days: ['mon', 'mon'] } })).toBe(
      'schedule.days: must not contain a day twice'
    );
    expect(alarmError({ schedule: { ...weekly, days: ['monday'] } })).toBe(
      'schedule.days[0]: must be one of mon, tue, wed, thu, fri, sat, sun'
    );
    expect(alarmError({ schedule: { ...weekly, time: '8:00' } })).toBe(
      'schedule.time: must be a time between 00:00 and 23:59, like 08:00'
    );
    const dates = { type: 'dates', time: '08:00:30' };
    expect(alarmError({ schedule: { ...dates, dates: ['2028-02-29'] } })).toBe(
      'no error'
    );
    expect(
      alarmError({
        schedule: { ...dates, dates: ['2026-12-22', '2026-13-01'] },
      })
    ).toBe('schedule.dates[1]: must be an existing date like 2026-12-22');
  });

  it('checks stages', () => {
    expect(reminderError({ stages: [] })).toBe(
      'stages: must have between 1 and 50 entries, but has 0'
    );
    expect(reminderError({ stages: [{ ...stage, level: 'extreme' }] })).toBe(
      'stages[0].level: must be one of quiet, normal, loud, alarm'
    );
    expect(reminderError({ stages: [{ ...stage, afterMinutes: -1 }] })).toBe(
      'stages[0].afterMinutes: must be a whole number between 0 and 43200'
    );
    expect(
      reminderError({ stages: [{ ...stage, repeatEveryMinutes: 5 }] })
    ).toBe('stages[0].repeatCount: is required when repeatEveryMinutes is set');
    expect(reminderError({ stages: [{ ...stage, repeatCount: 5 }] })).toBe(
      'stages[0].repeatEveryMinutes: is required when repeatCount is set'
    );
    const many = { ...stage, repeatEveryMinutes: 1, repeatCount: 500 };
    expect(reminderError({ stages: [many, many] })).toBe(
      'stages: must not add up to more than 1000 notifications per occurrence'
    );
  });

  it('checks actions', () => {
    const done = { id: 'done', title: 'Done' };
    expect(reminderError({ actions: undefined })).toBe(
      'actions: must be a list'
    );
    expect(reminderError({ actions: [done, done] })).toBe(
      'actions: must have unique ids, but "done" repeats'
    );
    expect(reminderError({ actions: [{ ...done, completes: 1 }] })).toBe(
      'actions[0].completes: must be true or false'
    );
  });

  it('checks the arguments of the other functions', () => {
    expect(errorOf(() => validateOccurrence('2026-12-22T08:00'))).toBe(
      'no error'
    );
    expect(errorOf(() => validateOccurrence('today'))).toContain('occurrence:');
    expect(errorOf(() => validateSnooze(Number.NaN))).toContain('minutes:');
    expect(errorOf(() => validateTest({ inSeconds: 0, level: 'loud' }))).toBe(
      'inSeconds: must be a whole number between 1 and 3600'
    );
  });

  it('checks the options of the test like those of an alarm', () => {
    const testError = (change: object) =>
      errorOf(() => validateTest({ inSeconds: 10, level: 'alarm', ...change }));
    const { sound, vibrate, lockScreen, theme, buttonTexts, ringScreen } =
      reminder;
    const look = { sound, vibrate, lockScreen, theme, buttonTexts, ringScreen };
    expect(testError({})).toBe('no error');
    expect(
      testError({ ...look, title: 'Test', body: 'Hello', doneText: 'Done' })
    ).toBe('no error');
    expect(testError({ title: '' })).toBe('title: must not be empty');
    expect(testError({ body: 5 })).toBe('body: must be a string');
    expect(testError({ doneText: 'x'.repeat(201) })).toBe(
      'doneText: must not be longer than 200 characters'
    );
    expect(testError({ vibrate: 'no' })).toBe('vibrate: must be true or false');
    expect(testError({ theme: { ...theme, accent: 'red' } })).toBe(
      'theme.accent: must be a color like #1A2B3C'
    );
    expect(testError({ snoozeMinutes: 5 })).toBe(
      'snoozeMinutes: is not a known option'
    );
  });
});
