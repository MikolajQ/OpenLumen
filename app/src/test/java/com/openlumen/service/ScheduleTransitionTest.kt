package com.openlumen.service

import android.content.Context
import android.os.PowerManager
import com.google.common.truth.Truth.assertThat
import com.openlumen.PresetKeyResolver
import com.openlumen.engine.ColorEngine
import com.openlumen.engine.DriverProbe
import com.openlumen.engine.EngineCapability
import com.openlumen.engine.EngineKind
import com.openlumen.engine.EngineResult
import com.openlumen.engine.Kelvin
import com.openlumen.engine.LumenMatrix
import com.openlumen.prefs.EngineKindDto
import com.openlumen.prefs.MatrixDto
import com.openlumen.prefs.Preferences
import com.openlumen.prefs.PreferencesStore
import com.openlumen.prefs.ScheduleDto
import com.openlumen.prefs.ScheduleModeDto
import com.openlumen.schedule.isActive
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * The schedule transition runs on the clock: the screen shows how far along
 * the transition is at the moment it is looked at, not an animation that
 * only played for whoever had the screen on at the flip.
 */
@RunWith(RobolectricTestRunner::class)
class ScheduleTransitionTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val night = Kelvin.toRgb(2500)
    private val prefs = Preferences(
        enabled = true,
        engine = EngineKindDto.Overlay,
        activePresetKey = Preferences.CUSTOM_PRESET_KEY,
        customMatrix = MatrixDto(r = night.r, g = night.g, b = night.b),
        transitionDurationMs = 30 * 60_000L,
        schedule = ScheduleDto(
            mode = ScheduleModeDto.FixedTime,
            startHour = 20,
            endHour = 7,
            dayFilter = true,
            dayKelvin = 5500
        )
    )
    private val zone = ZoneId.of("Europe/Warsaw")
    private val mode = mapScheduleMode(prefs.schedule, nextAlarmAt = null)
    private fun at(h: Int, m: Int, day: Int = 14) = ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone)

    private fun transitionAt(now: ZonedDateTime, lightActive: Boolean = false, p: Preferences = prefs) =
        scheduleTransitionAt(
            p, mode,
            phase = filterPhase(p, mode, isActive(mode, now), lightActive, now),
            lightActive = lightActive,
            now = now
        )

    private val dayMatrix = phaseMatrix(prefs, FilterPhase.DAY, at(12, 0))
    private val nightMatrix = phaseMatrix(prefs, FilterPhase.NIGHT, at(21, 0))

    @After fun screenBackOn() {
        powerShadow().setIsInteractive(true)
    }

    private fun powerShadow() = shadowOf(context.getSystemService(PowerManager::class.java))

    @Test fun `ten minutes after the window opens the transition from the day filter runs`() {
        val t = transitionAt(at(20, 10))

        assertThat(t).isNotNull()
        assertThat(t!!.startedAt).isEqualTo(at(20, 0))
        assertThat(t.from).isEqualTo(dayMatrix)
        assertThat(t.durationMs).isEqualTo(30 * 60_000L)
    }

    @Test fun `the morning transition ends at the end of the window`() {
        val t = transitionAt(at(6, 40, day = 15))

        assertThat(t).isNotNull()
        assertThat(t!!.startedAt).isEqualTo(at(6, 30, day = 15))
        assertThat(t.durationMs).isEqualTo(30 * 60_000L)
        assertThat(t.from).isEqualTo(nightMatrix)
        assertThat(t.to).isEqualTo(dayMatrix)
        // On the flip the day filter is on screen already: nothing runs after.
        assertThat(transitionAt(at(7, 10, day = 15))).isNull()
        assertThat(transitionAt(at(6, 29, day = 15))).isNull()
    }

    @Test fun `the evening transition starts on the flip and names no other target`() {
        assertThat(transitionAt(at(20, 10))!!.to).isNull()
        assertThat(transitionAt(at(19, 45))).isNull()
    }

    @Test fun `the phase change after a transition that ended on it takes the short fade`() {
        assertThat(crossedLeadFlip(prefs, mode, at(7, 10, day = 15))).isTrue()
        assertThat(crossedLeadFlip(prefs, mode, at(20, 10))).isFalse()
        assertThat(crossedLeadFlip(prefs, mode, at(12, 0))).isFalse()
    }

    @Test fun `the schedule alarm wakes where the morning transition starts`() {
        assertThat(nextScheduleWake(prefs, mode, at(3, 0, day = 15))).isEqualTo(at(6, 30, day = 15))
        assertThat(nextScheduleWake(prefs, mode, at(6, 40, day = 15))).isEqualTo(at(7, 0, day = 15))
        assertThat(nextScheduleWake(prefs.copy(transitionDurationMs = 0L), mode, at(3, 0, day = 15)))
            .isEqualTo(at(7, 0, day = 15))
    }

    private fun withBedtime(hour: Int, minute: Int = 0) = prefs.copy(
        schedule = prefs.schedule.copy(
            bedtimeFilter = true,
            bedtimeHour = hour,
            bedtimeMinute = minute,
            bedtimePresetKey = "red"
        )
    )

    @Test fun `the bedtime preset is fully on at bedtime`() {
        val p = withBedtime(23)
        val bedtimeMatrix = phaseMatrix(p, FilterPhase.BEDTIME, at(23, 1))
        val t = transitionAt(at(22, 40), p = p)

        assertThat(t).isNotNull()
        assertThat(t!!.startedAt).isEqualTo(at(22, 30))
        assertThat(t.from).isEqualTo(phaseMatrix(p, FilterPhase.NIGHT, at(22, 30)))
        assertThat(t.to).isEqualTo(bedtimeMatrix)
        assertThat(transitionAt(at(23, 10), p = p)).isNull()
        assertThat(nextScheduleWake(p, mode, at(21, 0))).isEqualTo(at(22, 30))
    }

    @Test fun `a bedtime close to the evening flip makes one transition from it`() {
        val p = withBedtime(20, 45)
        val t = transitionAt(at(20, 10), p = p)

        assertThat(t).isNotNull()
        assertThat(t!!.startedAt).isEqualTo(at(20, 0))
        assertThat(t.durationMs).isEqualTo(45 * 60_000L)
        assertThat(t.from).isEqualTo(dayMatrix)
        assertThat(t.to).isEqualTo(phaseMatrix(p, FilterPhase.BEDTIME, at(20, 46)))
        // No wake before the evening flip for it.
        assertThat(nextScheduleWake(p, mode, at(19, 0))).isEqualTo(at(20, 0))
    }

    @Test fun `a bedtime just before the morning hands over to the morning transition`() {
        val p = withBedtime(6, 45)
        val bedtimeMatrix = phaseMatrix(p, FilterPhase.BEDTIME, at(6, 46, day = 15))
        val bedtime = transitionAt(at(6, 30, day = 15), p = p)!!
        assertThat(bedtime.startedAt).isEqualTo(at(6, 15, day = 15))
        assertThat(bedtime.to).isEqualTo(bedtimeMatrix)

        val morning = transitionAt(at(6, 50, day = 15), p = p)!!
        assertThat(morning.startedAt).isEqualTo(at(6, 45, day = 15))
        assertThat(morning.durationMs).isEqualTo(15 * 60_000L)
        assertThat(morning.from).isEqualTo(bedtimeMatrix)
        assertThat(morning.to).isEqualTo(dayMatrix)
    }

    @Test fun `a solar morning ends at sunrise`() {
        val solar = prefs.copy(
            schedule = prefs.schedule.copy(
                mode = ScheduleModeDto.Solar,
                latitude = 52.23,
                longitude = 21.01,
                locationZoneId = "Europe/Warsaw"
            )
        )
        val solarMode = mapScheduleMode(solar.schedule, nextAlarmAt = null)
        val sunrise = com.openlumen.schedule.nextTransition(solarMode, at(3, 0, day = 15))!!
        val now = sunrise.minusMinutes(10)
        val t = scheduleTransitionAt(
            solar, solarMode,
            phase = filterPhase(solar, solarMode, isActive(solarMode, now), false, now),
            lightActive = false,
            now = now
        )

        assertThat(t).isNotNull()
        assertThat(t!!.startedAt).isEqualTo(sunrise.minusMinutes(30))
        assertThat(t.to).isEqualTo(dayMatrix)
        assertThat(nextScheduleWake(solar, solarMode, at(3, 0, day = 15))).isEqualTo(sunrise.minusMinutes(30))
    }

    @Test fun `outside the stretch there is no transition`() {
        assertThat(transitionAt(at(19, 50))).isNull()
        assertThat(transitionAt(at(20, 31))).isNull()
        assertThat(transitionAt(at(12, 0))).isNull()
    }

    @Test fun `an instant transition never stretches`() {
        assertThat(transitionAt(at(20, 0).plusSeconds(5), p = prefs.copy(transitionDurationMs = 0L))).isNull()
    }

    @Test fun `a dark room that kept the preset on across the flip is not a transition`() {
        assertThat(transitionAt(at(20, 10), lightActive = true)).isNull()
    }

    @Test fun `the schedule alarm wakes at the end of a pause`() {
        val now = at(12, 0)
        val until = now.plusMinutes(15)
        val paused = prefs.copy(pausedUntilMs = until.toInstant().toEpochMilli())

        assertThat(paused.isPausedAt(now.toInstant().toEpochMilli())).isTrue()
        assertThat(nextScheduleWake(paused, mode, now)?.toInstant()).isEqualTo(until.toInstant())
        // Over: the next flip is the window's opening again.
        assertThat(nextScheduleWake(paused, mode, until.plusMinutes(1))).isEqualTo(at(20, 0))
        assertThat(nextScheduleWake(prefs, mode, now)).isEqualTo(at(20, 0))
    }

    @Test fun `the screen shows the point the clock has reached`() {
        val engine = ClockRecordingEngine()
        val controller = controllerFor(engine)
        val now = System.currentTimeMillis()
        // A third of the way through a long transition.
        val timed = EngineController.TimedTransition(dayMatrix, now - 600_000L, 1_800_000L)

        runBlocking {
            controller.ensureEngineFor(prefs)
            controller.applyIfNeeded(true, dayMatrix, transitionDurationMs = 0)
            controller.applyScheduleTransition(true, nightMatrix, timed, catchUpMs = 0L, snapIfRunning = true)
        }
        awaitApplied(engine, 2)

        val point = engine.applied[1]
        val expected = dayMatrix.lerp(nightMatrix, EngineController.easeInOut(1f / 3f))
        assertThat(point.r).isWithin(0.01f).of(expected.r)
        assertThat(point.g).isWithin(0.01f).of(expected.g)
        assertThat(point.b).isWithin(0.01f).of(expected.b)
        assertThat(point).isNotEqualTo(nightMatrix)
        runBlocking { controller.hardClearOutputs("test") }
    }

    @Test fun `a short transition follows the clock to the target`() {
        val engine = ClockRecordingEngine()
        val controller = controllerFor(engine)
        val timed = EngineController.TimedTransition(dayMatrix, System.currentTimeMillis(), 1_000L)

        runBlocking {
            controller.ensureEngineFor(prefs)
            controller.applyIfNeeded(true, dayMatrix, transitionDurationMs = 0)
            controller.applyScheduleTransition(true, nightMatrix, timed, catchUpMs = 0L, snapIfRunning = true)
        }
        awaitLast(engine, nightMatrix)

        assertThat(engine.applied.filter { it != dayMatrix && it != nightMatrix }).isNotEmpty()
        // Done: the same target again is a repeat.
        runBlocking { controller.applyIfNeeded(true, nightMatrix, transitionDurationMs = 0) }
        assertThat(engine.applied.last()).isEqualTo(nightMatrix)
    }

    @Test fun `with the screen off the point is set once and the screen-on picks it up`() {
        val engine = ClockRecordingEngine()
        val controller = controllerFor(engine)
        val now = System.currentTimeMillis()
        val timed = EngineController.TimedTransition(dayMatrix, now - 600_000L, 1_800_000L)

        runBlocking {
            controller.ensureEngineFor(prefs)
            controller.applyIfNeeded(true, dayMatrix, transitionDurationMs = 0)
        }
        powerShadow().setIsInteractive(false)
        runBlocking {
            controller.applyScheduleTransition(true, nightMatrix, timed, catchUpMs = 0L, snapIfRunning = true)
        }
        Thread.sleep(200)
        assertThat(engine.applied).hasSize(2)
        val dark = engine.applied[1]
        assertThat(dark).isNotEqualTo(nightMatrix)

        // After the transition is over, the screen-on lands on the target.
        powerShadow().setIsInteractive(true)
        runBlocking { controller.applyIfNeeded(true, nightMatrix, transitionDurationMs = 0, ramp = true) }
        awaitLast(engine, nightMatrix)
        runBlocking { controller.hardClearOutputs("test") }
    }

    private fun controllerFor(engine: ColorEngine) = EngineController(
        context = context,
        probe = DriverProbe(engines = listOf(engine)),
        prefs = PreferencesStore(context, PresetKeyResolver.knownKeys),
        scope = scope,
        isUserUnlocked = { true },
        logTag = "test"
    )

    private fun awaitApplied(engine: ClockRecordingEngine, count: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (engine.applied.size < count && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertThat(engine.applied.size).isAtLeast(count)
    }

    private fun awaitLast(engine: ClockRecordingEngine, target: LumenMatrix) {
        val deadline = System.currentTimeMillis() + 10_000
        while (engine.applied.lastOrNull() != target && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertThat(engine.applied.last()).isEqualTo(target)
    }
}

private class ClockRecordingEngine : ColorEngine {
    override val kind: EngineKind = EngineKind.OVERLAY
    override val capabilities: Set<EngineCapability> = emptySet()
    val applied = CopyOnWriteArrayList<LumenMatrix>()

    override suspend fun isAvailable(context: Context) = true

    override suspend fun apply(context: Context, matrix: LumenMatrix): EngineResult {
        applied += matrix
        return EngineResult.Success
    }

    override suspend fun clear(context: Context): EngineResult = EngineResult.Success
}
