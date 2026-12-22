import type { Spec } from './NativePersistentAlarm';

/** Used on platforms without a native implementation, for example the web. */
export const native: Spec = new Proxy({} as Spec, {
  get() {
    return () => {
      throw new Error(
        "'react-native-persistent-alarm' is only supported on native platforms."
      );
    };
  },
});
