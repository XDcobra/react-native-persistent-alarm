package com.persistentalarm.notify

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.text.format.DateUtils
import com.persistentalarm.R
import com.persistentalarm.core.Level
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.Sound
import com.persistentalarm.engine.AlertContent
import com.persistentalarm.schedule.AlarmIntents
import com.persistentalarm.schedule.Tap

internal enum class AlertStyle {
  NORMAL,

  /** Same content, but without sound. */
  SILENT,

  /** An alarm that did not ring or that nobody heard. */
  MISSED,

  /** Belongs to the ringing service, which plays the sound. */
  RINGING,

  /** Plays the alarm sound until the user reacts. */
  BACKUP,
}

/** Builds the notifications of the library. */
internal class AlertNotifications(
  private val context: Context,
  private val intents: AlarmIntents,
  private val channels: Channels,
) {

  fun build(content: AlertContent, style: AlertStyle): Notification {
    val rings = style == AlertStyle.RINGING || style == AlertStyle.BACKUP
    val builder =
      builder(content, style)
        .setContentTitle(content.title)
        .setContentText(content.body)
        .setDeleteIntent(intents.dismiss(content.tap()))
    if (content.body != null) {
      builder.setStyle(Notification.BigTextStyle().bigText(content.body))
    }
    if (style == AlertStyle.MISSED) {
      val time =
        DateUtils.formatDateTime(
          context,
          content.plannedAt.toEpochMilli(),
          DateUtils.FORMAT_SHOW_TIME,
        )
      builder.setSubText(context.getString(R.string.persistent_alarm_missed, time))
    }
    buttons(content, style).forEach { builder.addAction(it) }

    if (rings) {
      builder.setOngoing(true)
      if (content.level == Level.ALARM) builder.setFullScreenIntent(intents.fullScreenPending(), true)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
      }
    }
    when (content.lockScreen) {
      LockScreen.FULL -> builder.setVisibility(Notification.VISIBILITY_PUBLIC)
      LockScreen.TITLE_ONLY ->
        builder
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .setPublicVersion(builder(content, style).setContentTitle(content.title).build())
      LockScreen.HIDDEN ->
        if (rings) {
          // Something has to explain the sound, but without any content.
          builder
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
              builder(content, style)
                .setContentTitle(context.getString(R.string.persistent_alarm_ringing))
                .build()
            )
        } else {
          builder.setVisibility(Notification.VISIBILITY_SECRET)
        }
    }

    val notification = builder.build()
    if (style == AlertStyle.BACKUP) {
      notification.flags = notification.flags or Notification.FLAG_INSISTENT
    }
    return notification
  }

  /** The plainest possible notification, for the case that the full one is refused. */
  fun buildSimple(content: AlertContent, style: AlertStyle): Notification =
    builder(content, style)
      .setContentTitle(content.title.take(100))
      .setContentText(content.body?.take(200))
      .setVisibility(
        if (content.lockScreen == LockScreen.FULL) {
          Notification.VISIBILITY_PUBLIC
        } else {
          Notification.VISIBILITY_SECRET
        }
      )
      .build()

  /** Shown for a moment while the service finds out what it has to ring for. */
  fun buildPlaceholder(): Notification =
    Notification.Builder(context, channels.ensure(ChannelKind.ALARM))
      .setSmallIcon(R.drawable.persistent_alarm_notification)
      .setContentTitle(context.getString(R.string.persistent_alarm_ringing))
      .setCategory(Notification.CATEGORY_ALARM)
      .setContentIntent(intents.fullScreenPending())
      .build()

  private fun builder(content: AlertContent, style: AlertStyle): Notification.Builder {
    val rings = style == AlertStyle.RINGING || style == AlertStyle.BACKUP
    val builder =
      Notification.Builder(context, channels.ensure(channelOf(content, style)))
        .setSmallIcon(R.drawable.persistent_alarm_notification)
        .setCategory(if (rings) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
        .setWhen(content.plannedAt.toEpochMilli())
        .setShowWhen(true)
        .setContentIntent(if (rings) intents.fullScreenPending() else intents.launchPending())
    content.theme?.let { builder.setColor(it.accent) }
    return builder
  }

  private fun buttons(content: AlertContent, style: AlertStyle): List<Notification.Action> {
    val tap = content.tap()
    val rings = style == AlertStyle.RINGING || style == AlertStyle.BACKUP
    val stop =
      if (rings) {
        val text = content.buttonTexts.stop ?: context.getString(R.string.persistent_alarm_stop)
        listOf(button(text, intents.stop(tap)))
      } else {
        emptyList()
      }
    val actions =
      content.actions
        // A missed alarm can still be completed, everything else about it is over.
        .filter { style != AlertStyle.MISSED || it.completes }
        // There is room for three buttons. The one that completes must not fall off the end.
        .sortedByDescending { rings && it.completes }
        .map { action ->
          button(
            action.title,
            intents.act(
              tap.copy(actionId = action.id, completes = action.completes),
              action.opensApp,
            ),
          )
        }
    val minutes = content.snoozeMinutes
    val snooze =
      if (minutes != null && style != AlertStyle.MISSED) {
        listOf(
          button(
            content.buttonTexts.snooze ?: context.getString(R.string.persistent_alarm_snooze),
            intents.snooze(tap.copy(snoozeMinutes = minutes)),
          )
        )
      } else {
        emptyList()
      }
    return (stop + actions + snooze).take(MAX_BUTTONS)
  }

  private fun button(title: String, intent: PendingIntent): Notification.Action =
    Notification.Action.Builder(
        Icon.createWithResource(context, R.drawable.persistent_alarm_notification),
        title,
        intent,
      )
      .build()

  companion object {
    /** Android shows at most three buttons. The full screen view shows all of them. */
    private const val MAX_BUTTONS = 3

    fun channelOf(content: AlertContent, style: AlertStyle): ChannelKind =
      when (style) {
        AlertStyle.NORMAL,
        AlertStyle.RINGING ->
          // The sound belongs to this channel, for the other levels the ringing service plays it.
          if (content.level == Level.NORMAL && content.sound == Sound.Silent) {
            ChannelKind.QUIET
          } else {
            ChannelKind.of(content.level)
          }
        AlertStyle.SILENT,
        AlertStyle.MISSED -> ChannelKind.QUIET
        // An item that asked for silence must not become loud because the service could not start.
        AlertStyle.BACKUP ->
          when {
            content.sound != Sound.Silent -> ChannelKind.BACKUP
            content.vibrate -> ChannelKind.BACKUP_VIBRATION
            else -> ChannelKind.of(content.level)
          }
      }

    private fun AlertContent.tap() = Tap(id, occurrence)
  }
}
