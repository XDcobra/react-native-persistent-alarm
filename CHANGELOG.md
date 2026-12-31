# Changelog

All notable changes to this project are documented in this file. The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.1] - 2026-12-31

### Fixed

- An iPhone app on a Mac with Apple silicon no longer reports `alarm-kit` as a problem for ever, and `requestAlarmPermission` answers `unsupported` there instead of failing. AlarmKit does not work on a Mac, so alarms are notifications.
- The tone of the library is now a file in the app bundle (1.3 MB), because it cannot be installed on a Mac. CocoaPods adds it. With Swift Package Manager or dynamic frameworks, [add it yourself](docs/ios-setup.md#on-a-mac) when your app also runs on a Mac.
- When the tone is missing, notifications use the default sound of the system, and `getReliability` reports `sound` (iOS).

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
