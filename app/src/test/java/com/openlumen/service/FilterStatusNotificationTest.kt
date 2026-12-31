package com.openlumen.service

import android.app.Notification
import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.openlumen.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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

    /**
     * Anything in the notification that is not a cell opens the app, and the
     * buttons sit right under the custom view, so a finger aimed at the bar
     * needs room on every side of it. A phone's density, because the cells
     * round to whole pixels and at 160 dpi that adds up to more than 2dp.
     */
    @Config(qualifiers = "420dpi")
    @Test fun `a tap that lands beside the bar still sets the intensity`() {
        val n = build(FilterStatusNotification.Content("t", "x", canPause = true, intensity = 0.7f))
        val density = context.resources.displayMetrics.density
        val root = FrameLayout(context)
        root.addView(checkNotNull(n.bigContentView).apply(context, root))
        root.measure(
            View.MeasureSpec.makeMeasureSpec((290 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)

        val bar = root.boundsOf(R.id.notif_intensity_bar)
        val label = root.boundsOf(R.id.notif_intensity_label)
        val cells = STEP_IDS.map { root.boundsOf(it) }
        for (cell in cells) {
            assertThat(cell.top).isEqualTo(root.boundsOf(R.id.notif_text).bottom)
            assertThat(cell.top).isLessThan(label.top)
            assertThat(cell.bottom).isEqualTo(root.height)
            assertThat(cell.bottom - bar.bottom).isAtLeast((20 * density).toInt())
        }
        assertThat(cells.first().left).isEqualTo(0)
        assertThat(cells.last().right).isEqualTo(root.width)
        assertThat(bar.left).isAtLeast((12 * density).toInt())
        assertThat(root.width - bar.right).isAtLeast((12 * density).toInt())
        // No gap between two cells, and each one ends where its value does.
        cells.zipWithNext { a, b -> assertThat(b.left).isEqualTo(a.right) }
        cells.dropLast(1).forEachIndexed { index, cell ->
            val value = bar.left + bar.width() * (index + 1) / 10f
            assertThat(cell.right.toFloat()).isWithin(2 * density).of(value)
        }
    }

    private fun ViewGroup.boundsOf(id: Int): Rect {
        val view = findViewById<View>(id)
        return Rect(0, 0, view.width, view.height).also { offsetDescendantRectToMyCoords(view, it) }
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

    private companion object {
        val STEP_IDS = intArrayOf(
            R.id.notif_step_1, R.id.notif_step_2, R.id.notif_step_3, R.id.notif_step_4, R.id.notif_step_5,
            R.id.notif_step_6, R.id.notif_step_7, R.id.notif_step_8, R.id.notif_step_9, R.id.notif_step_10
        )
    }
}
