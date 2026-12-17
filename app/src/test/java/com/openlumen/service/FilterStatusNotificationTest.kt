package com.openlumen.service

import android.app.Notification
import android.content.Context
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.openlumen.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The notification's custom views go through the same inflation SystemUI
 * gives them, which refuses any view class a RemoteViews may not carry. A
 * refused layout is not a blank notification: Android kills the app that
 * posted it, and with it the filter.
 */
@RunWith(RobolectricTestRunner::class)
class FilterStatusNotificationTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun build(content: FilterStatusNotification.Content): Notification {
        FilterStatusNotification.ensureChannel(context, "test")
        return FilterStatusNotification.build(context, content)
    }

    @Test fun `the intensity bar inflates and shows the intensity`() {
        val n = build(
            FilterStatusNotification.Content(
                title = "OpenLumen filtering",
                text = "Filtering active",
                canPause = true,
                intensity = 0.7f
            )
        )
        val parent = FrameLayout(context)
        val big = checkNotNull(n.bigContentView).apply(context, parent)
        val small = checkNotNull(n.contentView).apply(context, parent)

        assertThat(big.findViewById<ProgressBar>(R.id.notif_intensity_bar).progress).isEqualTo(70)
        assertThat(big.findViewById<TextView>(R.id.notif_intensity_value).text.toString()).isEqualTo("70%")
        assertThat(big.findViewById<TextView>(R.id.notif_title).text.toString()).isEqualTo("OpenLumen filtering")
        assertThat(small.findViewById<TextView>(R.id.notif_text).text.toString()).isEqualTo("Filtering active")
        assertThat(big.findViewById<FrameLayout>(R.id.notif_step_10).hasOnClickListeners()).isTrue()

        val platform = Notification.Builder.recoverBuilder(context, n)
        checkNotNull(platform.createBigContentView()).apply(context, parent)
        checkNotNull(platform.createContentView()).apply(context, parent)
    }

    @Test fun `pause buttons replace the preset button, resume replaces them while paused`() {
        val active = build(FilterStatusNotification.Content("t", "x", canPause = true))
        assertThat(active.actions.map { it.title.toString() })
            .containsExactly("Pause 15 min", "Pause 30 min", "Turn off").inOrder()

        val paused = build(
            FilterStatusNotification.Content("t", "x", pausedUntilMs = System.currentTimeMillis() + 60_000L)
        )
        assertThat(paused.actions.map { it.title.toString() }).containsExactly("Resume", "Turn off").inOrder()
        assertThat(paused.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)).isTrue()
    }

    @Test fun `a secure lock screen hides the status`() {
        val n = build(FilterStatusNotification.Content("t", "x", canPause = true))
        assertThat(n.visibility).isEqualTo(Notification.VISIBILITY_SECRET)
    }

    @Test fun `no bar without an intensity`() {
        val n = build(FilterStatusNotification.Content("t", "x", canPause = true))
        assertThat(n.bigContentView).isNull()
    }

    @Test fun `the status channel makes no sound and is not silent`() {
        FilterStatusNotification.ensureChannel(context, "test")
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        val channel = nm.getNotificationChannel(context.getString(R.string.notif_channel_id))
        assertThat(channel.importance).isEqualTo(android.app.NotificationManager.IMPORTANCE_DEFAULT)
        assertThat(channel.sound).isNull()
        assertThat(channel.shouldVibrate()).isFalse()
    }
}
