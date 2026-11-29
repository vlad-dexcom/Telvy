package tv.telvy.player.media3

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** AC-2: host tests run Robolectric offline and the fake upstream refuses anything it does not serve. */
@RunWith(AndroidJUnit4::class)
class OfflineTest {
    @Test
    fun ac2RobolectricRunsOfflineWithGradleResolvedJars() {
        assertEquals("true", System.getProperty("robolectric.offline"))
        assertTrue(System.getProperty("robolectric.dependency.dir").orEmpty().endsWith("robolectric-android-all"))
    }

    @Test
    fun ac2FakeUpstreamThrowsOnUnknownUrls() {
        val upstream = FakeUpstream()
        val url = "https://example.com/not-a-fixture"
        assertFailsWith<IOException> { upstream.createDataSource().open(DataSpec(Uri.parse(url))) }
        assertEquals(listOf(url), upstream.unknown)
    }
}
