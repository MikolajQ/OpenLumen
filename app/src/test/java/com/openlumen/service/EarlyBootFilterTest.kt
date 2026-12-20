package com.openlumen.service

import android.app.Application
import com.google.common.truth.Truth.assertThat
import com.openlumen.engine.EarlyBootScript
import com.openlumen.engine.LumenMatrix
import com.openlumen.engine.Presets
import com.openlumen.engine.Su
import com.openlumen.engine.engines.KcalEngine
import com.openlumen.prefs.DirectBootStep
import com.openlumen.prefs.toDto
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** When the script is written, when it is removed, and when root is left alone. */
@RunWith(RobolectricTestRunner::class)
class EarlyBootFilterTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val marker get() = File(app.createDeviceProtectedStorageContext().filesDir, EarlyBootFilter.MARKER_FILE)
    private val base = "/sys/class/mdnie/mdnie"
    private val target get() = EarlyBootScript.path(app.packageName)
    private val shells = CopyOnWriteArrayList<String>()
    private var exit = 0
    private var gate: CompletableDeferred<Unit>? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val removalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUp() {
        Su.setCachedAvailableForTest(true)
        Su.commandRunnerForTest = { command ->
            val there = command.contains(base) && !command.contains("$base/kcal_min")
            if (there) Su.SuResult(0, "ok", "") else Su.SuResult(1, "", "")
        }
        Su.shellRunnerForTest = { script ->
            shells += script
            gate?.await()
            exit
        }
        marker.delete()
        EarlyBootFilter.resetForTest()
    }

    @After fun tearDown() {
        scope.cancel()
        removalScope.cancel()
        Su.clearTestRunners()
        Su.setCachedAvailableForTest(null)
        marker.delete()
        EarlyBootFilter.resetForTest()
    }

    private fun filter(settleMs: Long = 1) = EarlyBootFilter(app, scope, removalScope, "test", settleMs)

    private val kcal by lazy { KcalEngine().also { runBlocking { it.isAvailable(app) } } }

    private fun EarlyBootFilter.on(matrix: LumenMatrix = Presets.RUBY, steps: List<DirectBootStep> = emptyList()) =
        update(on = true, kcal = kcal, active = true, matrix = matrix, upcoming = steps)

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!check()) {
            check(System.currentTimeMillis() < deadline) { "$what never happened; shells: $shells" }
            Thread.sleep(5)
        }
    }

    private fun settle() = Thread.sleep(200)

    private val writes get() = shells.filter { "cat > " in it }
    private val removals get() = shells.filter { it.startsWith("rm -f") }

    @Test fun `switched on, it writes the filter and the coming flips`() {
        val step = DirectBootStep(
            atEpochMs = 1_797_836_580_000,
            active = true,
            matrix = Presets.NIGHT.toDto(),
            amoledBlackClamp = false
        )
        filter().on(steps = listOf(step, step.copy(atEpochMs = 1_797_900_000_000, active = false)))

        await("the marker") { marker.exists() }
        val script = writes.single()
        assertThat(script).contains("value='${kcal.nodeValue(Presets.RUBY)}'")
        assertThat(script).contains("-ge 1797836580 ] && value='${kcal.nodeValue(Presets.NIGHT)}'")
        assertThat(script).contains("-ge 1797900000 ] && value=''")
        assertThat(script).contains("marker='${marker.path}'")
        assertThat(script).contains(target)
        assertThat(EarlyBootFilter.writeFailed.value).isFalse()
    }

    @Test fun `never switched on, it never asks for root`() {
        val filter = filter()
        filter.update(on = false, kcal = kcal, active = true, matrix = Presets.RUBY, upcoming = emptyList())
        filter.drop()
        settle()

        assertThat(shells).isEmpty()
    }

    @Test fun `a service that starts again with nothing changed leaves root alone`() {
        filter().on()
        await("the marker") { marker.exists() }
        shells.clear()

        filter().on()
        settle()

        assertThat(shells).isEmpty()
        // Positive control: a change is written.
        filter().on(Presets.NIGHT)
        await("the second write") { writes.size == 1 }
    }

    @Test fun `a slider drag is one write`() {
        val filter = filter(settleMs = 150)
        for (i in 1..20) filter.on(Presets.RUBY.copy(dim = i / 100f))

        await("the marker") { marker.exists() }
        settle()
        assertThat(writes).hasSize(1)
        assertThat(writes.single()).contains(kcal.nodeValue(Presets.RUBY.copy(dim = 0.2f)))
    }

    @Test fun `switched off, the marker goes at once and then the script`() {
        val filter = filter()
        filter.on()
        await("the marker") { marker.exists() }

        filter.update(on = false, kcal = kcal, active = true, matrix = Presets.RUBY, upcoming = emptyList())

        assertThat(marker.exists()).isFalse()
        await("the removal") { removals.size == 1 }
        assertThat(removals.single()).contains(target)
    }

    @Test fun `the filter going off and another driver both take the script away`() {
        val filter = filter()
        filter.on()
        await("the marker") { marker.exists() }
        filter.drop()
        await("the removal") { removals.size == 1 }

        filter.on()
        await("the marker") { marker.exists() }
        filter.update(on = true, kcal = null, active = true, matrix = Presets.RUBY, upcoming = emptyList())
        await("the second removal") { removals.size == 2 }
        assertThat(marker.exists()).isFalse()
    }

    @Test fun `switched off before the write it is never written`() {
        val filter = filter(settleMs = 100)
        filter.on()
        filter.drop()
        settle()

        assertThat(shells).isEmpty()
        assertThat(marker.exists()).isFalse()
    }

    @Test fun `switched off while the shell runs it is removed again`() {
        gate = CompletableDeferred()
        val filter = filter()
        filter.on()
        await("the write") { writes.size == 1 }
        filter.drop()
        gate!!.complete(Unit)

        await("the removal") { removals.size == 1 }
        assertThat(marker.exists()).isFalse()
    }

    @Test fun `a service stopped while the shell runs still leaves the marker its script needs`() {
        gate = CompletableDeferred()
        filter().on()
        await("the write") { writes.size == 1 }
        scope.cancel()
        gate!!.complete(Unit)

        await("the marker") { marker.exists() }
    }

    @Test fun `switched off and on again keeps the script`() {
        val filter = filter()
        filter.on()
        await("the marker") { marker.exists() }
        filter.drop()
        filter.on()

        await("the marker") { marker.exists() }
        settle()
        assertThat(marker.exists()).isTrue()
        assertThat(shells.last { true }).isEqualTo(writes.last())
    }

    @Test fun `a refused write is reported and tried again`() {
        exit = 1
        val filter = filter()
        filter.on()
        await("the failure") { EarlyBootFilter.writeFailed.value }
        assertThat(marker.exists()).isFalse()

        exit = 0
        Su.setCachedAvailableForTest(true)
        filter.on()
        await("the marker") { marker.exists() }
        await("the all-clear") { !EarlyBootFilter.writeFailed.value }
    }

    @Test fun `a driver that lost its nodes to a failed write keeps the script`() {
        val filter = filter()
        filter.on()
        await("the marker") { marker.exists() }
        shells.clear()

        filter.update(on = true, kcal = KcalEngine(), active = true, matrix = Presets.RUBY, upcoming = emptyList())
        settle()

        assertThat(marker.exists()).isTrue()
        assertThat(shells).isEmpty()
    }
}
