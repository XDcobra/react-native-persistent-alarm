# Example app

Shows every function of `react-native-persistent-alarm` on one screen: schedule an alarm or a
reminder with four stages, look at what is planned, follow the events and check the phone settings.

<p>
  <img src="screenshots/app.png" width="250" alt="Example app with planned reminders and events">
  <img src="screenshots/reminder.png" width="250" alt="Notification of a reminder with the buttons Done, Open app and Snooze">
  <img src="screenshots/alarm.png" width="250" alt="Full screen view of a ringing alarm with the button Snooze and the slider Slide to stop">
</p>

The switch "Silent, without vibration" is on at first, so nothing startles you. Turn it off to hear
the alarms.

## Run it

From the root of the repository:

```sh
yarn
yarn example start
yarn example android
```

Or on iOS:

```sh
yarn example react-native spm
yarn example ios
```

[CONTRIBUTING.md](../CONTRIBUTING.md) describes the development workflow.
