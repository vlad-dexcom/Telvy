package tv.telvy.core.settings

import app.cash.turbine.test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DataStoreSettingsTest {
    private val dir = Files.createTempDirectory("settings-test")
    private val path = dir.resolve("telvy.preferences_pb").toOkioPath()

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Test
    fun ac22_getSetObserveAndReset() = runTest {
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
    fun ac23_valuesPersistAcrossDataStoreInstances() = runTest {
        val first = newScope()
        DataStoreSettings(createSettingsDataStore(path, first)).apply {
            set(AppSettings.DeArrowEnabled, false)
            set(AppSettings.PlaybackSpeed, 1.25f)
        }
        first.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()

        val second = newScope()
        DataStoreSettings(createSettingsDataStore(path, second)).apply {
            assertEquals(false, get(AppSettings.DeArrowEnabled))
            assertEquals(1.25f, get(AppSettings.PlaybackSpeed))
            assertEquals(true, get(AppSettings.ReturnDislikeEnabled))
        }
        second.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }
}
