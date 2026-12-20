package com.openlumen.ui.screens

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import com.google.common.truth.Truth.assertThat
import com.openlumen.MainActivity
import com.openlumen.R
import com.openlumen.engine.Su
import com.openlumen.prefs.EngineKindDto
import com.openlumen.prefs.PreferencesStore
import com.openlumen.service.LumenService
import com.openlumen.testing.updateWhileLooping
import com.openlumen.ui.ComposeSemantics
import com.openlumen.widget.widgetPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowSettings

/** "Filter before the lock screen" on the Driver tab: only where KCAL is the driver, and the switch saves. */
@RunWith(RobolectricTestRunner::class)
class EarlyBootDriverTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs: PreferencesStore get() = widgetPreferencesStore(app)
    private var controller: ActivityController<MainActivity>? = null
    private val title get() = app.getString(R.string.driver_early_boot_title)

    @Before fun setUp() {
        LumenService.resetForegroundStateForTest()
        Su.setCachedAvailableForTest(true)
        Su.commandRunnerForTest = { command ->
            when {
                command == "id" -> Su.SuResult(0, "uid=0(root)", "")
                command.contains("/sys/class/mdnie/mdnie") && !command.contains("kcal_min") -> Su.SuResult(0, "ok", "")
                else -> Su.SuResult(1, "", "")
            }
        }
        Su.shellRunnerForTest = { 0 }
    }

    @After fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        ComposeSemantics.settle()
        prefs.updateWhileLooping { it.copy(engine = EngineKindDto.Auto, filterFromBoot = false) }
        Su.clearTestRunners()
        Su.setCachedAvailableForTest(null)
        LumenService.resetForegroundStateForTest()
    }

    private fun driverTab(engine: EngineKindDto): MainActivity {
        // Off, so opening the app does not try to restart a filter.
        prefs.updateWhileLooping { it.copy(enabled = false, engine = engine, filterFromBoot = false) }
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller = c
        val tab = app.getString(R.string.nav_driver)
        await("the tab") { tab in ComposeSemantics.texts(c.get()) }
        ComposeSemantics.click(c.get(), tab)
        // The probe is in: its result is what decides whether the card shows.
        await("the probe") { app.getString(R.string.driver_refresh) in ComposeSemantics.texts(c.get()) }
        return c.get()
    }

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!check()) {
            ComposeSemantics.settle()
            check(System.currentTimeMillis() < deadline) { "$what never came: ${ComposeSemantics.texts(controller!!.get())}" }
            Thread.sleep(20)
        }
    }

    private fun saved(): Boolean {
        val read = CoroutineScope(Dispatchers.IO).async { prefs.flow.first() }
        while (!read.isCompleted) {
            shadowOf(app.mainLooper).idle()
            Thread.sleep(5)
        }
        return runBlocking { read.await() }.filterFromBoot
    }

    private fun toggle(activity: MainActivity) = ComposeSemantics.nodes(activity)
        .single { title in it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
        .config.getOrNull(SemanticsProperties.ToggleableState)

    @Test fun `on KCAL the switch is there, off, and saves the choice`() {
        val activity = driverTab(EngineKindDto.Kcal)
        await("the card") { title in ComposeSemantics.texts(activity) }
        assertThat(toggle(activity)).isEqualTo(ToggleableState.Off)
        assertThat(ComposeSemantics.texts(activity)).contains(app.getString(R.string.driver_early_boot_body))
        assertThat(ComposeSemantics.texts(activity)).doesNotContain(app.getString(R.string.driver_early_boot_failed))

        ComposeSemantics.click(activity, title)

        await("the saved switch") { saved() }
        await("the moved switch") { toggle(activity) == ToggleableState.On }
    }

    @Test fun `on another driver there is nothing to switch`() {
        // Granted, or the app would drop the choice and Auto would pick KCAL.
        ShadowSettings.setCanDrawOverlays(true)
        val activity = driverTab(EngineKindDto.Overlay)
        await("the KCAL row") { app.getString(R.string.driver_available) in ComposeSemantics.texts(activity) }

        assertThat(ComposeSemantics.texts(activity)).doesNotContain(title)
    }
}
