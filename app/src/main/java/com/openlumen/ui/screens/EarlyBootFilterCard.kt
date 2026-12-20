package com.openlumen.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openlumen.R
import com.openlumen.service.EarlyBootFilter
import com.openlumen.viewmodel.OpenLumenScreenModel

/**
 * "Filter before the lock screen". Shown while KCAL is the driver: it is the only one whose filter is a plain kernel
 * value that a script can set before Android runs. It says in so many words that a file goes outside the app, since
 * nothing else in OpenLumen does that.
 */
@Composable
internal fun EarlyBootFilterCard(vm: OpenLumenScreenModel, on: Boolean) {
    val writeFailed by EarlyBootFilter.writeFailed.collectAsStateWithLifecycle()
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DriverSwitchRow(
                title = stringResource(R.string.driver_early_boot_title),
                checked = on,
                enabled = true,
                onChange = { vm.setFilterFromBoot(it) }
            )
            CardNote(stringResource(R.string.driver_early_boot_body))
            if (on && writeFailed) {
                Text(
                    stringResource(R.string.driver_early_boot_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}
