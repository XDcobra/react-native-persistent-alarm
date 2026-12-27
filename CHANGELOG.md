# Changelog

All notable changes to this project are documented in this file. The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-27

### Added

- Alarms and reminders with stages on Android and iOS. On iOS 26 and newer an alarm rings through AlarmKit when the user allows it.
- Events that are stored while the app is closed.
- The full screen view of an alarm can also open while the phone is in use, when the user allows the app to display over other apps (Android).
- A report of the phone settings that can delay or silence an alarm.
- `ringScreen` protects against careless taps on the full screen view: stop has to be slid, and the actions only appear after the stop (Android).
- `runTest` lets the user see and hear a level, with the texts, colors and sound of the app.
- `com.persistentalarm.PersistentAlarm` for native Android code of the app, for example a widget on the home screen.
- `PersistentAlarmNative` for native iOS code of the app, for example a widget on the home screen.
