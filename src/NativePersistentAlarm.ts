import {
  TurboModuleRegistry,
  type CodegenTypes,
  type TurboModule,
} from 'react-native';

/**
 * Options and results are JSON strings, so Android and iOS share one format.
 * Use the typed functions of `index` instead of this module.
 */
export interface Spec extends TurboModule {
  scheduleAlarm(options: string): Promise<string>;
  scheduleReminder(options: string): Promise<string>;
  complete(id: string, occurrence: string): Promise<void>;
  undoComplete(id: string, occurrence: string): Promise<void>;
  snooze(id: string, minutes: number): Promise<void>;
  stopRinging(): Promise<void>;
  cancel(id: string): Promise<void>;
  getScheduled(): Promise<string>;
  getEvents(limit: number): Promise<string>;
  acknowledgeEvents(eventIds: string): Promise<void>;
  getReliability(): Promise<string>;
  openSettings(target: string): Promise<void>;
  runTest(options: string): Promise<string>;
  requestNotificationPermission(): Promise<string>;
  requestAlarmPermission(): Promise<string>;

  readonly onEvent: CodegenTypes.EventEmitter<string>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('PersistentAlarm');
