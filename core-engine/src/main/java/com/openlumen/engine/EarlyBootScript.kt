package com.openlumen.engine

import com.openlumen.engine.engines.KcalEngine

/**
 * A script that puts the KCAL filter on the panel before Android starts.
 *
 * An app cannot run before the system lets it: LOCKED_BOOT_COMPLETED reaches OpenLumen a few seconds after the lock
 * screen is up, so a restart at night shows it in full white first. Magisk, KernelSU and APatch all run the scripts in
 * [DIR] before the boot animation, and the kernel's panel nodes are there by then.
 *
 * Everything the script needs is written into it: the value to send now, and the one to send from each coming flip of
 * the schedule on. It computes nothing, and it never asks the app.
 *
 * It must not outlive the app or a filter that was switched off, because a restart would then no longer clear the
 * screen. So it looks for a marker file in the app's device-protected storage and deletes itself when that is gone.
 * The app can always remove its own file, root or not, and clearing the app's data removes it as well. Where that
 * storage cannot be read so early the script asks the package list instead, which still covers an uninstall.
 */
object EarlyBootScript {

    /** Where all three root managers look for scripts to run before the boot animation. */
    const val DIR = "/data/adb/post-fs-data.d"

    /** From [fromEpochS] on, [value] is what the panel gets. Null is no filter. */
    data class Step(val fromEpochS: Long, val value: String?)

    fun path(packageName: String): String = "$DIR/$packageName.sh"

    /** The script, or null when no filter is due now or at any of [steps], so there is nothing for it to do. */
    fun text(
        packageName: String,
        markerPath: String,
        nodes: KcalEngine.Nodes,
        now: String?,
        steps: List<Step>
    ): String? {
        if (now == null && steps.all { it.value == null }) return null
        val self = path(packageName)
        val listed = packageName.replace(".", "\\.")
        return buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# Written by OpenLumen: Driver tab, \"Filter before the lock screen\".")
            appendLine("# Sets the KCAL filter before Android starts. OpenLumen keeps this file current and")
            appendLine("# removes it. Without OpenLumen or its marker file it removes itself.")
            appendLine("self='$self'")
            appendLine("marker='$markerPath'")
            // The app's own folder, not the one the marker is in: clearing the data takes that one away.
            appendLine("if [ -d \"\${marker%/*/*}\" ]; then")
            appendLine("  [ -f \"\$marker\" ] || { rm -f \"\$self\"; exit 0; }")
            appendLine("elif [ -s /data/system/packages.list ]; then")
            appendLine("  grep -q '^$listed ' /data/system/packages.list || { rm -f \"\$self\"; exit 0; }")
            appendLine("fi")
            appendLine("value='${now.orEmpty()}'")
            if (steps.isNotEmpty()) appendLine("time=\$(date +%s)")
            for (step in steps.sortedBy { it.fromEpochS }) {
                appendLine("[ \"\$time\" -ge ${step.fromEpochS} ] && value='${step.value.orEmpty()}'")
            }
            appendLine("[ -n \"\$value\" ] && [ -e '${nodes.value}' ] || exit 0")
            // The order the driver writes them in. Nothing to flash past: the kernel starts with no filter set.
            appendLine("echo 1 > '${nodes.enable}'")
            appendLine("echo \"\$value\" > '${nodes.value}'")
        }
    }

    /**
     * Put [text] in place. Written beside the target and moved over it, so a restart in the middle finds the old
     * script or the new one. False when root was refused or this root manager has no such folder to offer.
     */
    suspend fun install(packageName: String, text: String): Boolean {
        val target = path(packageName)
        // Not a .sh and not executable until it is moved: the manager runs what it can execute.
        val exit = Su.runShell(
            buildString {
                append("set -e\n")
                append("[ -d /data/adb ]\n")
                append("mkdir -p '").append(DIR).append("'\n")
                append("cat > '").append(target).append(".new' <<'").append(END).append("'\n")
                append(text)
                append(END).append("\n")
                append("chmod 755 '").append(target).append(".new'\n")
                append("mv -f '").append(target).append(".new' '").append(target).append("'\n")
            }
        )
        Su.resetCacheIfSuLikelyFailed(exit)
        return exit == 0
    }

    suspend fun remove(packageName: String): Boolean {
        val target = path(packageName)
        val exit = Su.runShell("rm -f '$target' '$target.new'\n")
        Su.resetCacheIfSuLikelyFailed(exit)
        return exit == 0
    }

    private const val END = "OPENLUMEN_END"
}
