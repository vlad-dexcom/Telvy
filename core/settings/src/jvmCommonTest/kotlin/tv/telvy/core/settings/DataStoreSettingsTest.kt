package tv.telvy.core.settings

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.cash.turbine.test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DataStoreSettingsTest {
    private val dir = Files.createTempDirectory("settings-test")
    private val path = dir.resolve("telvy.preferences_pb").toOkioPath()

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Test
    fun ac22GetSetObserveAndReset() = runTest {
        val scope = newScope()
        val settings = DataStoreSettings(createSettingsDataStore(path, scope))
        val speed = AppSettings.PlaybackSpeed
        assertEquals(1.0f, settings.get(speed))
        assertEquals(true, settings.get(AppSettings.SponsorBlockEnabled))
        assertEquals("", settings.get(AppSettings.PreferredCodec))

        settings.observe(speed).test {
            assertEquals(1.0f, awaitItem())
            settings.set(speed, 1.5f)
            assertEquals(1.5f, awaitItem())
            settings.set(speed, 2.0f)
            assertEquals(2.0f, awaitItem())
            settings.reset(speed)
            assertEquals(1.0f, awaitItem())
        }
        val count = SettingKey.IntKey("history_size", 10)
        settings.set(count, 25)
        assertEquals(25, settings.get(count))
        settings.set(AppSettings.PreferredCodec, "VP9")
        assertEquals("VP9", settings.get(AppSettings.PreferredCodec))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }

    @Test
    fun ac23ValuesPersistAcrossDataStoreInstances() = runTest {
        val first = newScope()
        DataStoreSettings(createSettingsDataStore(path, first)).apply {
            set(AppSettings.DeArrowEnabled, true)
            set(AppSettings.PlaybackSpeed, 1.25f)
        }
        first.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()

        val second = newScope()
        DataStoreSettings(createSettingsDataStore(path, second)).apply {
            assertEquals(true, get(AppSettings.DeArrowEnabled))
            assertEquals(1.25f, get(AppSettings.PlaybackSpeed))
            assertEquals(false, get(AppSettings.ReturnDislikeEnabled))
        }
        second.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }

    /**
     * settings-feature AC-4: one `edit` is one DataStore transaction: every raw snapshot of `DataStore.data` holds
     * none or all of its changes, and a block that throws leaves the file unchanged.
     */
    @Test
    fun settingsAc4EditCommitsAtomically() = runTest {
        val scope = newScope()
        val dataStore = createSettingsDataStore(path, scope)
        val settings = DataStoreSettings(dataStore)
        settings.set(AppSettings.PreferredCodec, "VP9")
        val speedKey = floatPreferencesKey("playback_speed")
        val autoplayKey = booleanPreferencesKey("autoplay_next")
        val codecKey = stringPreferencesKey("preferred_codec")
        val snapshots = mutableListOf<Preferences>()
        val collector = scope.launch { dataStore.data.collect { synchronized(snapshots) { snapshots += it } } }
        settings.edit {
            this[AppSettings.PlaybackSpeed] = 1.75f
            this[AppSettings.AutoplayNext] = false
            reset(AppSettings.PreferredCodec)
        }
        assertEquals(1.75f, settings.get(AppSettings.PlaybackSpeed))
        assertEquals(false, settings.get(AppSettings.AutoplayNext))
        assertEquals("", settings.get(AppSettings.PreferredCodec))
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                while (synchronized(snapshots) { snapshots.none { it[speedKey] != null } }) yield()
            }
        }
        collector.cancelAndJoin()
        synchronized(snapshots) {
            snapshots.forEach { snapshot ->
                val applied = listOf(
                    snapshot[speedKey] == 1.75f,
                    snapshot[autoplayKey] == false,
                    snapshot[codecKey] == null,
                )
                assertTrue(applied.all { it } || applied.none { it }, "partial snapshot $snapshot")
            }
        }
        val before = Files.readAllBytes(path.toNioPath())
        assertFailsWith<IllegalStateException> {
            settings.edit {
                this[AppSettings.PlaybackSpeed] = 0.5f
                error("boom")
            }
        }
        assertContentEquals(before, Files.readAllBytes(path.toNioPath()))
        assertEquals(1.75f, settings.get(AppSettings.PlaybackSpeed))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }

    /** settings-feature AC-1: a value stored under `update_auto_check` before the key moved is read unchanged. */
    @Test
    fun settingsAc1StoredUpdateAutoCheckSurvives() = runTest {
        val scope = newScope()
        val settings = DataStoreSettings(createSettingsDataStore(path, scope))
        settings.set(SettingKey.BooleanKey("update_auto_check", true), false)
        assertEquals(false, settings.get(AppSettings.UpdateAutoCheck))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }
}
