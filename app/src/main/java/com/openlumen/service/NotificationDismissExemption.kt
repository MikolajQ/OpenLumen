package com.openlumen.service

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.openlumen.engine.EngineKind
import com.openlumen.engine.Su

/**
 * Keeps the status notification in the shade on Android 14 and later.
 *
 * From Android 14 a swipe dismisses even an ongoing notification. Only calls,
 * media, a device owner's apps and apps holding one system app-op stay put,
 * and an app cannot set the system's no-dismiss flag itself. The intensity bar
 * invites a sideways drag, the shade takes it for a dismissal, and the
 * filter's controls are gone until its status next changes.
 *
 * A root driver already runs `su`, so the service grants the app that app-op,
 * once; the next post of the notification carries the flag, and the grant
 * lasts until the app is uninstalled. Without a root driver nothing is asked
 * for: a probe for root would put a grant prompt in front of someone who
 * never chose root.
 */
internal object NotificationDismissExemption {

    /** `AppOpsManager.OPSTR_SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS`, a system API. */
    private const val OP = "android:system_exempt_from_dismissible_notifications"

    /** The same op as `cmd appops` names it. */
    private const val OP_SHELL_NAME = "SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS"

    /** `UserHandle.PER_USER_RANGE`: an app's uid divided by it is its user. */
    private const val PER_USER_RANGE = 100_000

    enum class Outcome { NOT_NEEDED, GRANTED, FAILED }

    /** [mode] is the app-op's current mode, null when it could not be read. */
    fun needed(sdk: Int, engine: EngineKind?, mode: Int?): Boolean =
        sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            engine?.requiresRoot == true &&
            mode != AppOpsManager.MODE_ALLOWED

    fun command(packageName: String, uid: Int): String =
        "cmd appops set --user ${uid / PER_USER_RANGE} $packageName $OP_SHELL_NAME allow"

    suspend fun grantIfNeeded(context: Context, engine: EngineKind?): Outcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return Outcome.NOT_NEEDED
        if (!needed(Build.VERSION.SDK_INT, engine, currentMode(context))) return Outcome.NOT_NEEDED
        val result = Su.runCommand(command(context.packageName, Process.myUid()))
        return if (result.exitCode == 0) Outcome.GRANTED else Outcome.FAILED
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun currentMode(context: Context): Int? = runCatching {
        context.getSystemService(AppOpsManager::class.java)
            ?.unsafeCheckOpNoThrow(OP, Process.myUid(), context.packageName)
    }.getOrNull()
}
