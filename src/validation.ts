import type { AlarmOptions, ReminderOptions } from './types';

/** An error with a stable `code`, like the errors of the native side. */
export class PersistentAlarmError extends Error {
  readonly code: string;

  constructor(code: string, message: string) {
    super(message);
    this.name = 'PersistentAlarmError';
    this.code = code;
  }
}

export const LIMITS = {
  idLength: 128,
  titleLength: 200,
  bodyLength: 2000,
  stages: 50,
  actions: 3,
  dates: 1000,
  afterMinutes: 30 * 24 * 60,
  repeatEveryMinutes: 24 * 60,
  repeatCount: 500,
  chainTriggers: 1000,
  snoozeMinutes: 24 * 60,
  testSeconds: 3600,
} as const;

const WEEKDAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
const LEVELS = ['quiet', 'normal', 'loud', 'alarm'];
const LOCK_SCREEN = ['full', 'title-only', 'hidden'];
const PRESENTATION_KEYS = [
  'sound',
  'vibrate',
  'lockScreen',
  'theme',
  'buttonTexts',
  'ringScreen',
];
const COMMON_KEYS = [
  ...PRESENTATION_KEYS,
  'id',
  'schedule',
  'timeZone',
  'actions',
  'snoozeMinutes',
];

type Fields = Record<string, unknown>;

export function validateAlarm(options: AlarmOptions): void {
  const root = object(options, 'options');
  onlyKeys(root, '', [...COMMON_KEYS, 'title', 'body']);
  text(root.title, 'title', LIMITS.titleLength);
  optional(root.body, 'body', (value, path) =>
    text(value, path, LIMITS.bodyLength)
  );
  optional(root.actions, 'actions', validateActions);
  validateCommon(root);
}

export function validateReminder(options: ReminderOptions): void {
  const root = object(options, 'options');
  onlyKeys(root, '', [...COMMON_KEYS, 'stages']);
  const stages = list(root.stages, 'stages', 1, LIMITS.stages);
  let triggers = 0;
  stages.forEach((stage, index) => {
    triggers += 1 + validateStage(stage, `stages[${index}]`);
  });
  if (triggers > LIMITS.chainTriggers) {
    fail(
      'stages',
      `must not add up to more than ${LIMITS.chainTriggers} notifications per occurrence`
    );
  }
  validateActions(root.actions, 'actions');
  validateCommon(root);
}

export function validateId(value: unknown, path = 'id'): void {
  text(value, path, LIMITS.idLength);
}

export function validateOccurrence(value: unknown): void {
  if (typeof value !== 'string' || !isLocalDateTime(value)) {
    fail(
      'occurrence',
      'must be the planned local time of an occurrence, like 2026-12-22T08:00'
    );
  }
}

export function validateSnooze(minutes: unknown): void {
  integer(minutes, 'minutes', 1, LIMITS.snoozeMinutes);
}

export function validateTest(options: unknown): void {
  const root = object(options, 'options');
  onlyKeys(root, '', [
    ...PRESENTATION_KEYS,
    'inSeconds',
    'level',
    'title',
    'body',
    'doneText',
  ]);
  integer(root.inSeconds, 'inSeconds', 1, LIMITS.testSeconds);
  oneOf(root.level, 'level', LEVELS);
  optional(root.title, 'title', (value, path) =>
    text(value, path, LIMITS.titleLength)
  );
  optional(root.body, 'body', (value, path) =>
    text(value, path, LIMITS.bodyLength)
  );
  optional(root.doneText, 'doneText', (value, path) =>
    text(value, path, LIMITS.titleLength)
  );
  validatePresentation(root);
}

function validateCommon(root: Fields) {
  validateId(root.id);
  if ((root.id as string).startsWith('__')) {
    fail('id', 'must not start with __');
  }
  validateSchedule(root.schedule);
  optional(root.timeZone, 'timeZone', (value, path) => {
    if (value === 'follow-device') return;
    if (typeof value !== 'object') {
      fail(path, 'must be "follow-device" or { fixed: "Area/City" }');
    }
    const zone = object(value, path);
    onlyKeys(zone, path, ['fixed']);
    text(zone.fixed, `${path}.fixed`, 100);
  });
  optional(root.snoozeMinutes, 'snoozeMinutes', (value, path) =>
    integer(value, path, 1, LIMITS.snoozeMinutes)
  );
  validatePresentation(root);
}

/** What alarms, reminders and the test have in common. */
function validatePresentation(root: Fields) {
  optional(root.sound, 'sound', (value, path) => text(value, path, 1000));
  optional(root.vibrate, 'vibrate', bool);
  optional(root.lockScreen, 'lockScreen', (value, path) =>
    oneOf(value, path, LOCK_SCREEN)
  );
  optional(root.theme, 'theme', (value, path) => {
    const theme = object(value, path);
    onlyKeys(theme, path, ['background', 'text', 'accent']);
    for (const name of ['background', 'text', 'accent']) {
      const color = theme[name];
      if (typeof color !== 'string' || !/^#[0-9a-f]{6}$/i.test(color)) {
        fail(`${path}.${name}`, 'must be a color like #1A2B3C');
      }
    }
  });
  optional(root.buttonTexts, 'buttonTexts', (value, path) => {
    const texts = object(value, path);
    onlyKeys(texts, path, ['stop', 'snooze', 'later']);
    for (const name of ['stop', 'snooze', 'later']) {
      optional(texts[name], `${path}.${name}`, (entry, entryPath) =>
        text(entry, entryPath, LIMITS.titleLength)
      );
    }
  });
  optional(root.ringScreen, 'ringScreen', (value, path) => {
    const screen = object(value, path);
    onlyKeys(screen, path, ['slideToStop', 'actionsAfterStop', 'stoppedText']);
    optional(screen.slideToStop, `${path}.slideToStop`, bool);
    optional(screen.actionsAfterStop, `${path}.actionsAfterStop`, bool);
    optional(screen.stoppedText, `${path}.stoppedText`, (entry, entryPath) =>
      text(entry, entryPath, LIMITS.titleLength)
    );
  });
}

function validateSchedule(value: unknown) {
  const schedule = object(value, 'schedule');
  switch (schedule.type) {
    case 'once':
      onlyKeys(schedule, 'schedule', ['type', 'at']);
      if (typeof schedule.at !== 'string' || !isLocalDateTime(schedule.at)) {
        fail(
          'schedule.at',
          'must be a local date and time without a time zone, like 2026-12-22T08:00'
        );
      }
      return;
    case 'weekly': {
      onlyKeys(schedule, 'schedule', ['type', 'time', 'days']);
      time(schedule.time, 'schedule.time');
      const days = list(schedule.days, 'schedule.days', 1, 7);
      days.forEach((day, index) =>
        oneOf(day, `schedule.days[${index}]`, WEEKDAYS)
      );
      if (new Set(days).size !== days.length) {
        fail('schedule.days', 'must not contain a day twice');
      }
      return;
    }
    case 'dates':
      onlyKeys(schedule, 'schedule', ['type', 'time', 'dates']);
      time(schedule.time, 'schedule.time');
      list(schedule.dates, 'schedule.dates', 1, LIMITS.dates).forEach(
        (date, index) => {
          if (typeof date !== 'string' || !isDate(date)) {
            fail(
              `schedule.dates[${index}]`,
              'must be an existing date like 2026-12-22'
            );
          }
        }
      );
      return;
    default:
      fail('schedule.type', 'must be one of once, weekly, dates');
  }
}

/** Returns the number of repeats. */
function validateStage(value: unknown, path: string): number {
  const stage = object(value, path);
  onlyKeys(stage, path, [
    'afterMinutes',
    'title',
    'body',
    'level',
    'repeatEveryMinutes',
    'repeatCount',
  ]);
  integer(stage.afterMinutes, `${path}.afterMinutes`, 0, LIMITS.afterMinutes);
  text(stage.title, `${path}.title`, LIMITS.titleLength);
  optional(stage.body, `${path}.body`, (body, bodyPath) =>
    text(body, bodyPath, LIMITS.bodyLength)
  );
  oneOf(stage.level, `${path}.level`, LEVELS);
  const every = stage.repeatEveryMinutes ?? undefined;
  const count = stage.repeatCount ?? undefined;
  if (every === undefined && count === undefined) return 0;
  if (every === undefined) {
    fail(`${path}.repeatEveryMinutes`, 'is required when repeatCount is set');
  }
  if (count === undefined) {
    fail(`${path}.repeatCount`, 'is required when repeatEveryMinutes is set');
  }
  integer(every, `${path}.repeatEveryMinutes`, 1, LIMITS.repeatEveryMinutes);
  integer(count, `${path}.repeatCount`, 1, LIMITS.repeatCount);
  return count as number;
}

function validateActions(value: unknown, path: string) {
  const actions = list(value, path, 0, LIMITS.actions);
  const ids = new Set<unknown>();
  actions.forEach((entry, index) => {
    const actionPath = `${path}[${index}]`;
    const action = object(entry, actionPath);
    onlyKeys(action, actionPath, ['id', 'title', 'completes', 'opensApp']);
    validateId(action.id, `${actionPath}.id`);
    text(action.title, `${actionPath}.title`, LIMITS.titleLength);
    optional(action.completes, `${actionPath}.completes`, bool);
    optional(action.opensApp, `${actionPath}.opensApp`, bool);
    if (ids.has(action.id)) {
      fail(path, `must have unique ids, but "${action.id}" repeats`);
    }
    ids.add(action.id);
  });
}

function fail(path: string, reason: string): never {
  throw new PersistentAlarmError('E_INVALID_ARGUMENT', `${path}: ${reason}`);
}

function optional(
  value: unknown,
  path: string,
  check: (value: unknown, path: string) => void
) {
  if (value !== undefined && value !== null) check(value, path);
}

function object(value: unknown, path: string): Fields {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    fail(path, 'must be an object');
  }
  return value as Fields;
}

function onlyKeys(value: Fields, path: string, keys: string[]) {
  for (const key of Object.keys(value)) {
    if (!keys.includes(key) && value[key] !== undefined) {
      fail(path === '' ? key : `${path}.${key}`, 'is not a known option');
    }
  }
}

function list(
  value: unknown,
  path: string,
  min: number,
  max: number
): unknown[] {
  if (!Array.isArray(value)) fail(path, 'must be a list');
  const entries = value as unknown[];
  if (entries.length < min || entries.length > max) {
    fail(
      path,
      `must have between ${min} and ${max} entries, but has ${entries.length}`
    );
  }
  return entries;
}

function text(value: unknown, path: string, maxLength: number) {
  if (value === undefined || value === null) fail(path, 'is required');
  if (typeof value !== 'string') fail(path, 'must be a string');
  const content = value as string;
  if (content.trim() === '') fail(path, 'must not be empty');
  if (content.length > maxLength) {
    fail(path, `must not be longer than ${maxLength} characters`);
  }
}

function bool(value: unknown, path: string) {
  if (typeof value !== 'boolean') fail(path, 'must be true or false');
}

function integer(value: unknown, path: string, min: number, max: number) {
  if (
    typeof value !== 'number' ||
    !Number.isInteger(value) ||
    value < min ||
    value > max
  ) {
    fail(path, `must be a whole number between ${min} and ${max}`);
  }
}

function oneOf(value: unknown, path: string, allowed: string[]) {
  if (typeof value !== 'string' || !allowed.includes(value)) {
    fail(path, `must be one of ${allowed.join(', ')}`);
  }
}

function time(value: unknown, path: string) {
  if (typeof value !== 'string' || !isTime(value)) {
    fail(path, 'must be a time between 00:00 and 23:59, like 08:00');
  }
}

function isTime(value: string): boolean {
  return /^([01]\d|2[0-3]):[0-5]\d(:[0-5]\d)?$/.test(value);
}

function isDate(value: string): boolean {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;
  const [year, month, day] = [match[1], match[2], match[3]].map(Number) as [
    number,
    number,
    number,
  ];
  const date = new Date(0);
  date.setUTCFullYear(year, month - 1, day);
  return (
    date.getUTCFullYear() === year &&
    date.getUTCMonth() === month - 1 &&
    date.getUTCDate() === day
  );
}

function isLocalDateTime(value: string): boolean {
  const separator = value.indexOf('T');
  return (
    separator > 0 &&
    isDate(value.slice(0, separator)) &&
    isTime(value.slice(separator + 1))
  );
}
