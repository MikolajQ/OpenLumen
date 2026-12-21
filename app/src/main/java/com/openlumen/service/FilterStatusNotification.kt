package com.openlumen.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.openlumen.MainActivity
import com.openlumen.R
import kotlin.math.roundToInt

/**
 * The service's own notification: what the filter is doing, a pause, the
 * switch, and the intensity of the preset on screen.
 *
 * It sits in the ordinary section of the shade, not among the silent ones at
 * the bottom: it is the filter's remote control, and a control nobody can
 * find is no control. The channel is default importance with no sound and no
 * vibration, so it never makes a noise or pops up; Android only lets an app
 * lower a channel's importance, which is why the channel has a new id and the
 * old low-importance one is deleted.
 */
internal object FilterStatusNotification {

    /** The low-importance channel the notification used before. */
    private const val LEGACY_CHANNEL_ID = "openlumen.filter"

    /** Ten cells on the bar: 10% to 100%. */
    private const val INTENSITY_STEPS = 10

    private const val RC_TAP = 0
    private const val RC_OFF = 1
    private const val RC_PAUSE_SHORT = 5
    private const val RC_PAUSE_LONG = 6
    private const val RC_RESUME = 7
    private const val RC_ON = 8
    private const val RC_STEP_BASE = 100

    const val PAUSE_SHORT_MINUTES = 15
    const val PAUSE_LONG_MINUTES = 30

    private val stepIds = intArrayOf(
        R.id.notif_step_1, R.id.notif_step_2, R.id.notif_step_3, R.id.notif_step_4, R.id.notif_step_5,
        R.id.notif_step_6, R.id.notif_step_7, R.id.notif_step_8, R.id.notif_step_9, R.id.notif_step_10
    )

    /**
     * What the notification says. [intensity] is the preset's intensity
     * (0..1) when the bar should show, which is while the preset is on
     * screen; null hides it, as in standby, during a pause and under the day
     * filter, whose strength is its own temperature.
     */
    data class Content(
        val title: String,
        val text: String,
        val pausedUntilMs: Long? = null,
        val canPause: Boolean = false,
        val intensity: Float? = null
    )

    /**
     * Register the channel, and drop the old one. Idempotent and cheap: the
     * service calls it before every foreground start, because the app's own
     * registration is skipped before the first unlock.
     *
     * Android refuses to delete a channel that holds a foreground service's
     * notification. The process that installs an update starts without one,
     * so the delete normally lands at once; when it does not, the next start
     * tries again.
     */
    fun ensureChannel(context: Context, tag: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            val id = context.getString(R.string.notif_channel_id)
            if (nm.getNotificationChannel(id) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        id,
                        context.getString(R.string.notif_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = context.getString(R.string.notif_channel_desc)
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                        enableLights(false)
                    }
                )
            }
        }.onFailure { Log.w(tag, "status channel: ${it.message}") }
        runCatching {
            if (nm.getNotificationChannel(LEGACY_CHANNEL_ID) != null) {
                nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            }
        }.onFailure { Log.i(tag, "old status channel kept for now: ${it.message}") }
    }

    fun build(context: Context, content: Content): Notification {
        val builder = NotificationCompat.Builder(context, context.getString(R.string.notif_channel_id))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(activity(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            // Nothing to do here while the phone is locked, so a secure lock
            // screen leaves it out; it is back the moment the phone unlocks.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        val paused = content.pausedUntilMs
        if (paused != null) {
            // The header counts down to the end of the pause by itself.
            builder.setWhen(paused)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
            builder.addAction(0, context.getString(R.string.notif_action_resume), service(context, RC_RESUME) {
                setAction(LumenService.ACTION_RESUME)
            })
        } else if (content.canPause) {
            builder.addAction(0, context.getString(R.string.notif_action_pause_15), pause(context, PAUSE_SHORT_MINUTES))
            builder.addAction(0, context.getString(R.string.notif_action_pause_30), pause(context, PAUSE_LONG_MINUTES))
        }
        builder.addAction(
            0,
            context.getString(R.string.notif_action_off),
            PendingIntent.getService(
                context, RC_OFF,
                LumenService.ordinaryTurnOffIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        content.intensity?.let { intensity ->
            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(textViews(context, content, R.layout.notification_filter_collapsed))
                .setCustomBigContentView(intensityViews(context, content, intensity))
        }
        return builder.build()
    }

    /**
     * What the notification's Turn off leaves behind. The service is gone by
     * then, so this one is not ongoing: a swipe is the user saying they are
     * done with it. The button starts the service, which Android allows from
     * the background for a tap on a notification.
     */
    fun buildOff(context: Context): Notification =
        NotificationCompat.Builder(context, context.getString(R.string.notif_channel_id))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notif_title_off))
            .setContentText(context.getString(R.string.notif_status_off))
            .setContentIntent(activity(context))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(
                0,
                context.getString(R.string.notif_action_on),
                PendingIntent.getForegroundService(
                    context, RC_ON,
                    LumenService.turnOnIntent(context),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun textViews(context: Context, content: Content, layout: Int): RemoteViews =
        RemoteViews(context.packageName, layout).apply {
            setTextViewText(R.id.notif_title, content.title)
            setTextViewText(R.id.notif_text, content.text)
        }

    private fun intensityViews(context: Context, content: Content, intensity: Float): RemoteViews {
        val percent = (intensity.coerceIn(0f, 1f) * 100f).roundToInt()
        return textViews(context, content, R.layout.notification_filter_expanded).apply {
            setTextViewText(R.id.notif_intensity_label, context.getString(R.string.notif_intensity_label))
            setTextViewText(R.id.notif_intensity_value, context.getString(R.string.home_percent_value, percent))
            setProgressBar(R.id.notif_intensity_bar, 100, percent, false)
            stepIds.forEachIndexed { index, id ->
                val stepPercent = (index + 1) * 100 / INTENSITY_STEPS
                setContentDescription(id, context.getString(R.string.notif_intensity_step, stepPercent))
                setOnClickPendingIntent(
                    id,
                    service(context, RC_STEP_BASE + index) {
                        setAction(LumenService.ACTION_SET_INTENSITY)
                        putExtra(LumenService.EXTRA_VALUE, stepPercent / 100f)
                    }
                )
            }
        }
    }

    private fun pause(context: Context, minutes: Int): PendingIntent =
        service(context, if (minutes == PAUSE_SHORT_MINUTES) RC_PAUSE_SHORT else RC_PAUSE_LONG) {
            setAction(LumenService.ACTION_PAUSE)
            putExtra(LumenService.EXTRA_MINUTES, minutes)
        }

    private fun activity(context: Context): PendingIntent = PendingIntent.getActivity(
        context, RC_TAP,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private inline fun service(context: Context, requestCode: Int, setup: Intent.() -> Unit): PendingIntent =
        PendingIntent.getService(
            context, requestCode,
            Intent(context, LumenService::class.java).apply(setup),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
