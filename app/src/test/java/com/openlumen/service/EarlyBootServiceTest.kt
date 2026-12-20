package com.openlumen.service

import android.app.ActivityManager
import android.app.Application
import androidx.lifecycle.Lifecycle
import com.google.common.truth.Truth.assertThat
import com.openlumen.engine.EarlyBootScript
import com.openlumen.engine.Su
import com.openlumen.prefs.EngineKindDto
import com.openlumen.prefs.Preferences
import com.openlumen.prefs.PreferencesStore
import com.openlumen.prefs.ScheduleDto
import com.openlumen.prefs.ScheduleModeDto
import com.openlumen.testing.updateWhileLooping
import com.openlumen.widget.widgetPreferencesStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowAlarmManager

/** "Filter before the lock screen" through the real service: what it runs as root, and when. */
@RunWith(RobolectricTestRunner::class)
class EarlyBootServiceTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs: PreferencesStore get() = widgetPreferencesStore(app)
    private val services = mutableListOf<ServiceController<LumenService>>()
    private val marker get() = File(app.createDeviceProtectedStorageContext().filesDir, EarlyBootFilter.MARKER_FILE)
    private val shells = CopyOnWriteArrayList<String>()
    private val writes get() = shells.filter { "cat > " in it }
    private val removals get() = shells.filter { it.startsWith("rm -f '${EarlyBootScript.path(app.packageName)}'") }

    @Before fun setUp() {
        LumenService.resetForegroundStateForTest()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        Su.setCachedAvailableForTest(true)
        Su.commandRunnerForTest = { command ->
            when {
                command == "id" -> Su.SuResult(0, "uid=0(root)", "")
                command.contains("/sys/class/mdnie/mdnie") && !command.contains("kcal_min") -> Su.SuResult(0, "ok", "")
                else -> Su.SuResult(1, "", "")
            }
        }
        Su.shellRunnerForTest = { script ->
            shells += script
            0
        }
        marker.delete()
        EarlyBootFilter.resetForTest()
    }

    @After fun tearDown() {
        shadowOf(app.mainLooper).idle()
        services.filter { it.get().lifecycle.currentState != Lifecycle.State.DESTROYED }.forEach { it.destroy() }
        prefs.updateWhileLooping { Preferences() }
        Su.clearTestRunners()
        Su.setCachedAvailableForTest(null)
        marker.delete()
        LumenService.resetForegroundStateForTest()
        shadowOf(app.getSystemService(ActivityManager::class.java)).setServices(emptyList())
    }

    private fun start(filterFromBoot: Boolean) {
        prefs.updateWhileLooping {
            Preferences(
                enabled = true,
                engine = EngineKindDto.Kcal,
                fadeDurationMs = 0,
                schedule = ScheduleDto(mode = ScheduleModeDto.AlwaysOn),
                filterFromBoot = filterFromBoot
            )
        }
        val controller = Robolectric.buildService(LumenService::class.java)
        services += controller
        controller.create().startCommand(0, 1)
    }

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!check()) {
            check(System.currentTimeMillis() < deadline) { "$what never happened; shells: $shells" }
            shadowOf(app.mainLooper).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(10)
        }
    }

    /** The panel value the driver wrote last. */
    private fun panelValue(): String {
        val driver = shells.last { "kcal_matrix'" in it && "cat > " !in it }
        return Regex("echo '([-0-9]+(?: [-0-9]+){8})'").find(driver)!!.groupValues[1]
    }

    @Test fun `the script gets what the driver puts on the panel, and goes with the filter`() {
        start(filterFromBoot = true)
        await("the marker") { marker.exists() }

        assertThat(writes.single()).contains("value='${panelValue()}'")

        prefs.updateWhileLooping { it.copy(enabled = false) }
        await("the removal") { removals.isNotEmpty() }
        assertThat(marker.exists()).isFalse()
    }

    @Test fun `turning only the switch off takes the script and leaves the filter`() {
        start(filterFromBoot = true)
        await("the marker") { marker.exists() }

        prefs.updateWhileLooping { it.copy(filterFromBoot = false) }

        await("the removal") { removals.isNotEmpty() }
        assertThat(marker.exists()).isFalse()
        assertThat(LumenService.running).isTrue()
    }

    @Test fun `with the switch off there is no script`() {
        start(filterFromBoot = false)
        await("the filter") { shells.any { "kcal_matrix'" in it } }
        shadowOf(app.mainLooper).idleFor(java.time.Duration.ofSeconds(5))
        Thread.sleep(300)

        assertThat(writes).isEmpty()
        assertThat(removals).isEmpty()
    }
}
