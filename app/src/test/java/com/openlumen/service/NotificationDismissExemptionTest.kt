package com.openlumen.service

import android.app.AppOpsManager
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.openlumen.engine.EngineKind
import org.junit.Test

class NotificationDismissExemptionTest {

    private val android14 = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    @Test
    fun `a root driver on Android 14 asks for the exemption`() {
        assertThat(NotificationDismissExemption.needed(android14, EngineKind.SURFACE_FLINGER, AppOpsManager.MODE_DEFAULT)).isTrue()
        assertThat(NotificationDismissExemption.needed(android14, EngineKind.KCAL, null)).isTrue()
    }

    @Test
    fun `an exemption already held is not asked for again`() {
        assertThat(NotificationDismissExemption.needed(android14, EngineKind.SURFACE_FLINGER, AppOpsManager.MODE_ALLOWED)).isFalse()
    }

    @Test
    fun `no root driver means no su and no prompt`() {
        assertThat(NotificationDismissExemption.needed(android14, EngineKind.OVERLAY, AppOpsManager.MODE_DEFAULT)).isFalse()
        assertThat(NotificationDismissExemption.needed(android14, EngineKind.COLOR_DISPLAY_MANAGER, AppOpsManager.MODE_DEFAULT)).isFalse()
        assertThat(NotificationDismissExemption.needed(android14, null, AppOpsManager.MODE_DEFAULT)).isFalse()
    }

    @Test
    fun `before Android 14 an ongoing notification already stays`() {
        assertThat(NotificationDismissExemption.needed(Build.VERSION_CODES.TIRAMISU, EngineKind.SURFACE_FLINGER, null)).isFalse()
    }

    @Test
    fun `the command names the app's own user`() {
        assertThat(NotificationDismissExemption.command("com.openlumen", 10_158))
            .isEqualTo("cmd appops set --user 0 com.openlumen SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS allow")
        assertThat(NotificationDismissExemption.command("com.openlumen.debug", 1_010_158))
            .isEqualTo("cmd appops set --user 10 com.openlumen.debug SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS allow")
    }
}
