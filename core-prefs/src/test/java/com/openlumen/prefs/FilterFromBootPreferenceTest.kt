package com.openlumen.prefs

import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * The switch puts a root script on this phone, written for this phone's kernel, so it starts off, survives a restart,
 * and never travels in a backup: an export says off and an import keeps what is already here.
 */
@RunWith(RobolectricTestRunner::class)
class FilterFromBootPreferenceTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val store by lazy { PreferencesStore(context, setOf("night", "amber")) }

    private fun seed(raw: String) = runBlocking {
        context.dataStore.edit { it[stringPreferencesKey("prefs-v1")] = raw }
    }

    @Test fun `a blob saved before the switch existed decodes with it off`() {
        seed("""{"schemaVersion":3,"activePresetKey":"night","dim":0.25}""")

        val loaded = runBlocking { store.flow.first() }

        assertThat(loaded.filterFromBoot).isFalse()
        // Positive control: the blob was read, not replaced by defaults.
        assertThat(loaded.dim).isEqualTo(0.25f)
    }

    @Test fun `a saved switch comes back on`() {
        seed("""{"schemaVersion":3,"filterFromBoot":true}""")

        assertThat(runBlocking { store.flow.first() }.filterFromBoot).isTrue()
    }

    @Test fun `an export leaves the switch off and an import keeps the one already here`() {
        runBlocking { store.update { it.copy(dim = 0.3f, filterFromBoot = true) } }
        val out = ByteArrayOutputStream()
        val exportUri = Uri.parse("content://test/early-boot-export.json")
        shadowOf(context.contentResolver).registerOutputStream(exportUri, out)
        runBlocking { store.exportTo(exportUri) }
        val exported = out.toString(Charsets.UTF_8.name())
        assertThat(exported).contains("\"filterFromBoot\": false")
        assertThat(exported).contains("\"dim\": 0.3")

        // A file from a phone that had it on does not turn it on here...
        val foreign = exported.replace("\"filterFromBoot\": false", "\"filterFromBoot\": true")
        assertThat(foreign).isNotEqualTo(exported)
        runBlocking { store.update { it.copy(filterFromBoot = false) } }
        val importOn = Uri.parse("content://test/early-boot-import-on.json")
        shadowOf(context.contentResolver).registerInputStream(importOn, foreign.byteInputStream(Charsets.UTF_8))
        assertThat(runBlocking { store.importFrom(importOn) }.isSuccess).isTrue()
        assertThat(runBlocking { store.flow.first() }.filterFromBoot).isFalse()

        // ...and a file that says off does not turn it off here.
        runBlocking { store.update { it.copy(filterFromBoot = true) } }
        val importOff = Uri.parse("content://test/early-boot-import-off.json")
        shadowOf(context.contentResolver).registerInputStream(importOff, exported.byteInputStream(Charsets.UTF_8))
        assertThat(runBlocking { store.importFrom(importOff) }.isSuccess).isTrue()
        assertThat(runBlocking { store.flow.first() }.filterFromBoot).isTrue()
    }
}
