package com.openlumen.engine.engines

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.openlumen.engine.EngineCapability
import com.openlumen.engine.EngineResult
import com.openlumen.engine.LumenMatrix
import com.openlumen.engine.Presets
import com.openlumen.engine.Su
import com.openlumen.engine.unsupportedBy
import com.openlumen.engine.withContrast
import com.openlumen.engine.withGrayscale
import com.openlumen.engine.withLevels
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The `kcal_matrix` node some kernels put next to `kcal`. A preset that mixes
 * channels used to reach the panel as its channel scales alone, which for Ruby
 * is the red channel of the picture: a white symbol on a red icon vanishes and
 * a blue icon turns black.
 */
@RunWith(RobolectricTestRunner::class)
class KcalMatrixTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val base = "/sys/class/mdnie/mdnie"
    private val scripts = mutableListOf<String>()
    private var kernelHasMatrix = true
    private var shellExit = 0

    @Before fun installScriptedShell() {
        Su.setCachedAvailableForTest(true)
        Su.commandRunnerForTest = { command ->
            when {
                command.contains("$base/kcal_matrix") ->
                    if (kernelHasMatrix) Su.SuResult(0, "ok", "") else Su.SuResult(1, "", "")
                command.contains("$base/kcal_min") -> Su.SuResult(1, "", "")
                command.contains("$base/kcal_enable") -> Su.SuResult(0, "ok", "")
                else -> Su.SuResult(1, "", "")
            }
        }
        Su.shellRunnerForTest = { script ->
            scripts += script
            shellExit
        }
    }

    @After fun removeScriptedShell() {
        Su.clearTestRunners()
        Su.setCachedAvailableForTest(null)
    }

    /** What SurfaceFlinger shows for [rgb], which is what the panel is compared with. */
    private fun compositor(m: LumenMatrix, rgb: FloatArray): FloatArray {
        val sf = m.toSurfaceFlinger16()
        return FloatArray(3) { out ->
            (sf[out] * rgb[0] + sf[4 + out] * rgb[1] + sf[8 + out] * rgb[2] + sf[12 + out])
                .coerceIn(0f, 1f)
        }
    }

    /** What a kernel that does as `kcal_matrix` says makes of [rgb]. */
    private fun panel(m: LumenMatrix, rgb: FloatArray): FloatArray {
        val k = KcalEngine.toKcalMatrix(m)
        return FloatArray(3) { out ->
            ((k[out * 3] * rgb[0] + k[out * 3 + 1] * rgb[1] + k[out * 3 + 2] * rgb[2]) /
                KcalEngine.MATRIX_ONE).coerceIn(0f, 1f)
        }
    }

    private fun assertSame(m: LumenMatrix, rgb: FloatArray, what: String) {
        val want = compositor(m, rgb)
        val got = panel(m, rgb)
        for (i in 0..2) {
            assertWithMessage("$what, channel $i of ${rgb.toList()}")
                .that(abs(want[i] - got[i]) * 255f).isLessThan(0.5f)
        }
    }

    private val samples = listOf(
        floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f), floatArrayOf(0.5f, 0.5f, 0.5f),
        floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f),
        floatArrayOf(0.9f, 0.3f, 0.1f), floatArrayOf(0.1f, 0.4f, 0.8f)
    )

    @Test fun `every preset without an offset looks as it does on SurfaceFlinger`() {
        for (entry in Presets.ALL.filterNot { it.matrix.hasMatrixOffset }) {
            for (rgb in samples) {
                assertSame(entry.matrix, rgb, entry.key)
                assertSame(entry.matrix.copy(dim = 0.4f), rgb, entry.key)
                assertSame(entry.matrix.withGrayscale(1f), rgb, entry.key)
            }
        }
    }

    @Test fun `ruby keeps a white symbol apart from a red icon`() {
        val white = panel(Presets.RUBY, floatArrayOf(1f, 1f, 1f))[0]
        val red = panel(Presets.RUBY, floatArrayOf(1f, 0f, 0f))[0]
        val blue = panel(Presets.RUBY, floatArrayOf(0f, 0f, 1f))[0]

        assertThat(white - red).isGreaterThan(0.6f)
        assertThat(blue).isGreaterThan(0.1f)
    }

    @Test fun `contrast keeps white where SurfaceFlinger puts it and black at black`() {
        for (contrast in listOf(0.7f, 1.3f)) {
            val m = Presets.RUBY.withContrast(contrast)
            assertSame(m, floatArrayOf(1f, 1f, 1f), "white at $contrast")
            for (v in panel(m, floatArrayOf(0f, 0f, 0f))) assertThat(v).isWithin(0f).of(0f)
        }
    }

    @Test fun `a plain scale with contrast has the white point kcal gets`() {
        val m = Presets.AMBER.withContrast(0.8f)
        val white = panel(m, floatArrayOf(1f, 1f, 1f))
        m.scalarRgb().forEachIndexed { i, want -> assertThat(white[i]).isWithin(0.001f).of(want) }
    }

    @Test fun `smart dark keeps its channel scales because the node has no offset`() {
        val s = Presets.SMART_DARK.scalarRgb()
        val k = KcalEngine.toKcalMatrix(Presets.SMART_DARK)

        assertThat(k.filterIndexed { i, _ -> i % 4 != 0 }.all { it == 0 }).isTrue()
        for (c in 0..2) assertThat(k[c * 4] / 10_000f).isWithin(0.001f).of(s[c])
    }

    @Test fun `entries are finite and inside what the kernel takes`() {
        val wild = LumenMatrix(
            hasColorMatrix = true,
            matrixRr = Float.NaN,
            matrixGg = 100f,
            matrixBr = -100f,
            biasR = Float.NaN
        )
        for (v in KcalEngine.toKcalMatrix(wild)) assertThat(v).isIn(-40_000..40_000)
    }

    @Test fun `a kernel with the node gets one matrix write and no channel write`() = runBlocking {
        val engine = KcalEngine()
        assertThat(engine.capabilities).doesNotContain(EngineCapability.COLOR_MATRIX)

        assertThat(engine.isAvailable(context)).isTrue()
        assertThat(engine.capabilities).contains(EngineCapability.COLOR_MATRIX)
        assertThat(Presets.RUBY.unsupportedBy(engine.capabilities)).isEmpty()
        assertThat(Presets.SMART_DARK.unsupportedBy(engine.capabilities))
            .containsExactly(EngineCapability.OFFSET)
        assertThat(LumenMatrix.IDENTITY.withLevels(0.1f, 1f).unsupportedBy(engine.capabilities))
            .containsExactly(EngineCapability.OFFSET)

        assertThat(engine.apply(context, Presets.RUBY)).isEqualTo(EngineResult.Success)
        assertThat(scripts.single())
            .contains("echo '2990 5870 1140 0 0 0 150 294 57' > '$base/kcal_matrix'")
        assertThat(scripts.single()).contains("echo '1' > '$base/kcal_enable'")
        assertThat(scripts.single()).doesNotContain("$base/kcal'")
    }

    @Test fun `clear replaces the matrix through kcal`() = runBlocking {
        val engine = KcalEngine()
        engine.apply(context, Presets.RUBY)
        scripts.clear()

        assertThat(engine.clear(context)).isEqualTo(EngineResult.Success)
        assertThat(scripts.single()).contains("echo '255 255 255' > '$base/kcal'")
        assertThat(scripts.single()).contains("echo '0' > '$base/kcal_enable'")
    }

    @Test fun `a kernel without the node keeps the channel scales`() = runBlocking {
        kernelHasMatrix = false
        val engine = KcalEngine()

        assertThat(engine.apply(context, Presets.RUBY.copy(amoledClamp = true)))
            .isEqualTo(EngineResult.Success)
        assertThat(engine.capabilities).doesNotContain(EngineCapability.COLOR_MATRIX)
        assertThat(scripts.single()).contains("echo '255 0 12' > '$base/kcal'")
        assertThat(scripts.single()).doesNotContain("kcal_matrix")
    }

    @Test fun `a failed write is reported and does not change what the driver can show`() = runBlocking {
        val engine = KcalEngine()
        engine.isAvailable(context)
        shellExit = 1

        assertThat(engine.apply(context, Presets.RUBY)).isInstanceOf(EngineResult.Failure::class.java)
        assertThat(engine.capabilities).contains(EngineCapability.COLOR_MATRIX)
    }

    @Test fun `the early boot script gets the numbers the driver writes`() {
        for (hasMatrix in listOf(true, false)) {
            kernelHasMatrix = hasMatrix
            scripts.clear()
            val engine = KcalEngine()
            assertThat(engine.nodes).isNull()
            assertThat(engine.nodeValue(Presets.RUBY)).isNull()

            runBlocking { assertThat(engine.apply(context, Presets.RUBY)).isEqualTo(EngineResult.Success) }

            val nodes = checkNotNull(engine.nodes)
            assertThat(nodes.value).isEqualTo(if (hasMatrix) "$base/kcal_matrix" else "$base/kcal")
            assertThat(nodes.enable).isEqualTo("$base/kcal_enable")
            assertThat(scripts.last()).contains("echo '${engine.nodeValue(Presets.RUBY)}' > '${nodes.value}'")
        }
    }
}
