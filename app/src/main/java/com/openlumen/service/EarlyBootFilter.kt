package com.openlumen.service

import android.content.Context
import android.util.Log
import com.openlumen.diagnostics.DiagnosticsLog
import com.openlumen.engine.EarlyBootScript
import com.openlumen.engine.LumenMatrix
import com.openlumen.engine.engines.KcalEngine
import com.openlumen.prefs.DirectBootStep
import com.openlumen.prefs.toMatrix
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * "Filter before the lock screen": keeps [EarlyBootScript] in step with what the Locked Boot mirror says.
 *
 * The marker the script looks for holds the script's own text, so a service that starts again with nothing changed
 * sees that and leaves root alone. The marker only appears once the script is in place, and it goes first when the
 * filter is switched off, which needs no root: a script whose removal then fails deletes itself at the next start.
 */
internal class EarlyBootFilter(
    context: Context,
    /** Writes wait here for the settings to hold still; it ends with the service. */
    private val scope: CoroutineScope,
    /** Removals run here, since most of them come from a service on its way out. */
    private val removalScope: CoroutineScope,
    private val logTag: String,
    private val settleMs: Long = SETTLE_MS
) {
    private val appContext = context.applicationContext
    private val packageName = appContext.packageName
    private val marker = File(appContext.createDeviceProtectedStorageContext().filesDir, MARKER_FILE)
    private val fileMutex = Mutex()
    private var pending: Job? = null

    /** The text the script should have; null while there should be none. */
    @Volatile private var wanted: String? = null

    /**
     * [on] is the switch and [kcal] the driver when it is the one running: [matrix] goes on the panel now when
     * [active], and [upcoming] says what each coming flip changes. Any other driver has nothing to set so early, and
     * a script left behind would tint under it.
     */
    @Synchronized
    fun update(
        on: Boolean,
        kcal: KcalEngine?,
        active: Boolean,
        matrix: LumenMatrix,
        upcoming: List<DirectBootStep>
    ) {
        val nodes = if (on) kcal?.nodes else null
        // KCAL is running but a failed write made it forget where its nodes are. It looks again at the next write, and
        // until then nothing here says the script is wrong.
        if (on && kcal != null && nodes == null) return
        val text = nodes?.let {
            EarlyBootScript.text(
                packageName = packageName,
                markerPath = marker.path,
                nodes = it,
                now = if (active) kcal?.nodeValue(matrix) else null,
                steps = upcoming.map { step ->
                    EarlyBootScript.Step(
                        fromEpochS = step.atEpochMs / 1000L,
                        value = if (step.active) kcal?.nodeValue(step.matrix.toMatrix(step.amoledBlackClamp)) else null
                    )
                }
            )
        }
        if (text == null) {
            drop()
            return
        }
        if (text == wanted) return
        wanted = text
        pending?.cancel()
        // A slider drag is dozens of these, and each one would be a root shell and a write to flash.
        pending = scope.launch {
            delay(settleMs)
            // Whole once begun: a cancelled shell could leave a script nobody keeps track of.
            withContext(NonCancellable) { fileMutex.withLock { write(text) } }
        }
    }

    /** The filter or the switch went off, or another driver took over. */
    @Synchronized
    fun drop() {
        wanted = null
        pending?.cancel()
        pending = null
        _writeFailed.value = false
        if (!marker.exists()) return
        marker.delete()
        removalScope.launch {
            fileMutex.withLock {
                // Back on meanwhile, and already written again: that script is the one to keep.
                if (marker.exists()) return@withLock
                if (!EarlyBootScript.remove(packageName)) {
                    Log.w(logTag, "early boot script not removed; it deletes itself at the next start")
                }
            }
        }
    }

    private suspend fun write(text: String) {
        if (wanted != text) return
        if (runCatching { marker.readText() }.getOrNull() == text) return
        val ok = EarlyBootScript.install(packageName, text) &&
            runCatching { marker.writeText(text) }.isSuccess
        if (wanted == null) {
            // Switched off while the shell ran. [drop] may have seen no marker, so the removal falls to this side.
            marker.delete()
            EarlyBootScript.remove(packageName)
            return
        }
        // Once per service and when it changes, not on every step of the schedule.
        if (logged != ok) {
            logged = ok
            DiagnosticsLog.log(
                appContext,
                if (ok) DiagnosticsLog.Level.INFO else DiagnosticsLog.Level.WARN,
                DiagnosticsLog.Category.SERVICE,
                if (ok) "early boot script written" else "could not write the early boot script"
            )
        }
        _writeFailed.value = !ok
        // Forgotten, so the next apply tries again even if nothing changed.
        if (!ok && wanted == text) wanted = null
    }

    private var logged: Boolean? = null

    companion object {
        const val MARKER_FILE = "early-boot-filter"
        private const val SETTLE_MS = 2_000L

        private val _writeFailed = MutableStateFlow(false)

        /** The last attempt to write the script failed. For the Driver tab, which runs in the same process. */
        val writeFailed: StateFlow<Boolean> = _writeFailed.asStateFlow()

        internal fun resetForTest() {
            _writeFailed.value = false
        }
    }
}
