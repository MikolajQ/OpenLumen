package com.openlumen.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.openlumen.engine.EarlyBootScript.Step
import com.openlumen.engine.engines.KcalEngine
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Runs the script in a real shell, with the phone's folders moved into a temporary one. It runs as root before Android
 * is up, where nobody sees it go wrong, so what it does matters more than how it reads.
 */
@RunWith(RobolectricTestRunner::class)
class EarlyBootScriptTest {

    @get:Rule val tmp = TemporaryFolder()

    private val pkg = "com.openlumen"
    private val adb by lazy { tmp.newFolder("adb") }
    private val appDir by lazy { File(tmp.root, "user_de/0/$pkg") }
    private val marker by lazy { File(appDir, "files/early-boot-filter") }
    private val packages by lazy { File(tmp.root, "packages.list") }
    private val value by lazy { File(tmp.root, "kcal_matrix") }
    private val enable by lazy { File(tmp.root, "kcal_enable") }
    private val script by lazy { File(adb, "post-fs-data.d/$pkg.sh") }

    @Before fun setUp() {
        Su.setCachedAvailableForTest(true)
        marker.parentFile!!.mkdirs()
        marker.writeText("x")
        value.writeText("untouched\n")
        enable.writeText("0\n")
    }

    @After fun tearDown() {
        Su.clearTestRunners()
        Su.setCachedAvailableForTest(null)
    }

    private fun text(now: String?, steps: List<Step> = emptyList()): String? =
        EarlyBootScript.text(pkg, marker.path, KcalEngine.Nodes(value.path, enable.path), now, steps)

    private fun moved(s: String) =
        s.replace("/data/adb", adb.path).replace("/data/system/packages.list", packages.path)

    private fun sh(s: String): Int {
        val p = ProcessBuilder("sh").redirectErrorStream(true).start()
        p.outputStream.use { it.write(s.toByteArray()) }
        val output = p.inputStream.bufferedReader().readText()
        assertThat(p.waitFor(10, TimeUnit.SECONDS)).isTrue()
        assertWithMessage("shell output").that(output).isEmpty()
        return p.exitValue()
    }

    /** Puts [text] where the root manager looks, the way the app does, and starts the phone. */
    private fun restartWith(text: String) {
        Su.shellRunnerForTest = { sh(moved(it)) }
        assertThat(runBlocking { EarlyBootScript.install(pkg, text) }).isTrue()
        assertThat(script.canExecute()).isTrue()
        assertThat(script.readText()).startsWith("#!/system/bin/sh\n")
        val p = ProcessBuilder("sh", script.path).redirectErrorStream(true).start()
        val output = p.inputStream.bufferedReader().readText()
        assertThat(p.waitFor(10, TimeUnit.SECONDS)).isTrue()
        assertWithMessage("script output").that(output).isEmpty()
        assertWithMessage("script exit").that(p.exitValue()).isEqualTo(0)
    }

    private val nowS get() = System.currentTimeMillis() / 1000L

    @Test fun `the filter that was on is on the panel after a restart`() {
        restartWith(text("2990 5870 1140 0 0 0 150 294 57")!!)

        assertThat(value.readText()).isEqualTo("2990 5870 1140 0 0 0 150 294 57\n")
        assertThat(enable.readText()).isEqualTo("1\n")
        assertThat(script.exists()).isTrue()
    }

    @Test fun `a flip of the schedule while the phone was off counts`() {
        restartWith(text("1 1 1", listOf(Step(nowS - 60, "2 2 2"), Step(nowS + 3600, "3 3 3")))!!)

        assertThat(value.readText()).isEqualTo("2 2 2\n")
    }

    @Test fun `the last flip that has passed wins, whatever order they came in`() {
        restartWith(text("1 1 1", listOf(Step(nowS - 60, "3 3 3"), Step(nowS - 7200, "2 2 2")))!!)

        assertThat(value.readText()).isEqualTo("3 3 3\n")
    }

    @Test fun `a filter that has ended by then leaves the panel alone`() {
        restartWith(text("1 1 1", listOf(Step(nowS - 60, null)))!!)

        assertThat(value.readText()).isEqualTo("untouched\n")
        assertThat(enable.readText()).isEqualTo("0\n")
        // Not a reason to go: the next evening needs it.
        assertThat(script.exists()).isTrue()
    }

    @Test fun `one that only starts later is set from then on`() {
        restartWith(text(null, listOf(Step(nowS + 3600, "2 2 2")))!!)
        assertThat(value.readText()).isEqualTo("untouched\n")

        restartWith(text(null, listOf(Step(nowS - 1, "2 2 2")))!!)
        assertThat(value.readText()).isEqualTo("2 2 2\n")
    }

    @Test fun `there is no script when no filter is due`() {
        assertThat(text(null)).isNull()
        assertThat(text(null, listOf(Step(5, null)))).isNull()
    }

    @Test fun `without its marker the script goes and sets nothing`() {
        val text = text("1 1 1")!!
        marker.delete()

        restartWith(text)

        assertThat(script.exists()).isFalse()
        assertThat(value.readText()).isEqualTo("untouched\n")
    }

    @Test fun `clearing the app's data takes the marker's folder and the script follows`() {
        val text = text("1 1 1")!!
        marker.parentFile!!.deleteRecursively()

        restartWith(text)

        assertThat(script.exists()).isFalse()
        assertThat(value.readText()).isEqualTo("untouched\n")
    }

    @Test fun `an uninstalled app takes its script along`() {
        val text = text("1 1 1")!!
        appDir.deleteRecursively()
        // A name that only differs where the dot is, and one that only starts the same.
        packages.writeText("comXopenlumen 10001 0 /data\ncom.openlumen.other 10002 0 /data\n")

        restartWith(text)

        assertThat(script.exists()).isFalse()
        assertThat(value.readText()).isEqualTo("untouched\n")
    }

    @Test fun `storage that is not readable yet is no reason to go`() {
        val text = text("1 1 1")!!
        appDir.deleteRecursively()
        packages.writeText("$pkg 10002 0 /data\n")
        restartWith(text)
        assertThat(value.readText()).isEqualTo("1 1 1\n")

        value.writeText("untouched\n")
        packages.delete()
        restartWith(text)
        assertThat(value.readText()).isEqualTo("1 1 1\n")
        assertThat(script.exists()).isTrue()
    }

    @Test fun `a kernel without the nodes any more is left alone`() {
        val text = text("1 1 1")!!
        value.delete()
        enable.delete()

        restartWith(text)

        assertThat(value.exists()).isFalse()
        assertThat(enable.exists()).isFalse()
    }

    @Test fun `installing replaces the old script and leaves nothing beside it`() {
        restartWith(text("1 1 1")!!)
        restartWith(text("2 2 2")!!)

        assertThat(value.readText()).isEqualTo("2 2 2\n")
        assertThat(script.parentFile!!.list()).asList().containsExactly("$pkg.sh")
        assertThat(script.readText()).isEqualTo(moved(text("2 2 2")!!))
    }

    @Test fun `removing it takes a half-written one too`() {
        restartWith(text("1 1 1")!!)
        File(script.path + ".new").writeText("half")

        assertThat(runBlocking { EarlyBootScript.remove(pkg) }).isTrue()

        assertThat(script.parentFile!!.list()).isEmpty()
    }

    @Test fun `a phone without a root manager's folder is a failure, not a new folder`() {
        adb.deleteRecursively()
        Su.shellRunnerForTest = { sh(moved(it)) }

        assertThat(runBlocking { EarlyBootScript.install(pkg, text("1 1 1")!!) }).isFalse()
        assertThat(adb.exists()).isFalse()
    }
}
