package com.persistentalarm

import com.facebook.react.bridge.ReactApplicationContext

class PersistentAlarmModule(reactContext: ReactApplicationContext) :
  NativePersistentAlarmSpec(reactContext) {

  override fun multiply(a: Double, b: Double): Double {
    return a * b
  }

  companion object {
    const val NAME = NativePersistentAlarmSpec.NAME
  }
}
