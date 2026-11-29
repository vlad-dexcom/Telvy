package tv.telvy

import android.app.Application
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** settings-feature AC-42: the foss variant packages its own generated license metadata (offline, AboutLibraries). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LicensesFlavorTest {
    @Test
    fun ac42GeneratedLicensesArePackaged() {
        val context = RuntimeEnvironment.getApplication()
        val json = context.resources.openRawResource(R.raw.aboutlibraries).use { it.readBytes().decodeToString() }
        assertTrue("\"libraries\"" in json && "androidx.activity" in json, "non-empty license metadata")
        assertFalse("com.google.firebase" in json, "foss lists no Firebase")
    }
}
