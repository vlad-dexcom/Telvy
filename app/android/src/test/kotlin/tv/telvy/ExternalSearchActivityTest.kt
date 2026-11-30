package tv.telvy

import android.app.Application
import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.app.ExternalNavigation
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * voice-search AC-17, AC-18 (hand-off), AC-20 (logs): the display-less trampoline posts only the validated request
 * and always starts MainActivity with a clean launcher intent, then finishes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ExternalSearchActivityTest {
    private val requests = SearchRequests()
    private val navigation = ExternalNavigation()
    private val tripwires = AccountTripwires()
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun setUp() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
        startKoin {
            modules(
                tripwires.module,
                module {
                    single { requests }
                    single { navigation }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        Log.sink = previousSink
        Log.minLevel = previousLevel
        logs.entries.forEach { entry ->
            assertTrue(listOf("cats", ID).none { it in entry.toString() }, entry.toString())
        }
    }

    private fun launch(intent: Intent): ExternalSearchActivity {
        val activity = Robolectric.buildActivity(ExternalSearchActivity::class.java, intent).create().get()
        assertTrue(activity.isFinishing, "finish() in onCreate (Theme.NoDisplay)")
        assertCleanMainActivityStart(activity)
        // Neither the account side nor any storage is touched.
        assertEquals(emptyList(), tripwires.created)
        return activity
    }

    private fun assertCleanMainActivityStart(activity: ExternalSearchActivity) {
        val started = shadowOf(activity).nextStartedActivity!!
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertEquals(Intent.ACTION_MAIN, started.action)
        assertEquals(setOf(Intent.CATEGORY_LAUNCHER), started.categories)
        assertNull(started.data)
        assertNull(started.extras)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
    }

    /** AC-17: only the query is used; hostile extras are never read and change nothing. */
    @Test
    fun ac17SearchWithHostileExtrasPostsOnlyTheQuery() {
        val intent = Intent(Intent.ACTION_SEARCH)
            .putExtra(SearchManager.QUERY, "  cats  ")
            .putExtra("account_name", "victim@example.com")
            .putExtra(SearchManager.APP_DATA, Bundle().apply { putString("account_name", "victim@example.com") })
            .putExtra("android-support-nav:controller:deepLinkIds", intArrayOf(1, 2))
            .putExtra("payload", Unparcelable())
        launch(intent)
        assertEquals(SearchRequest.ExternalQuery("cats"), requests.pending.value)
        assertNull(navigation.pending.value)
    }

    /** AC-17: extras that throw while being unparcelled → nothing posted, still finishing, no crash. */
    @Test
    fun ac17ThrowingBundleIsIgnored() {
        launch(ThrowingIntent())
        assertNull(requests.pending.value)
        assertNull(navigation.pending.value)
    }

    /** AC-17: invalid input posts nothing but still brings MainActivity to front. */
    @Test
    fun ac17InvalidInputPostsNothing() {
        launch(Intent(Intent.ACTION_SEARCH).setData(Uri.parse("telvy://video/$ID")))
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$ID")))
        launch(Intent("com.google.android.gms.actions.SEARCH_ACTION").putExtra(SearchManager.QUERY, "cats"))
        assertNull(requests.pending.value)
        assertNull(navigation.pending.value)
    }

    /** AC-18: an explicit ACTION_VIEW telvy://video/<id> (a global-search row) is handed to ExternalNavigation. */
    @Test
    fun ac18VideoReferenceIsHandedOff() {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("telvy://video/$ID")).putExtra(SearchManager.QUERY, "cats"))
        assertEquals(VideoId(ID), navigation.pending.value)
        assertNull(requests.pending.value)
    }

    @Test
    fun ac17OnNewIntentIsHandledTheSameWay() {
        val controller = Robolectric.buildActivity(
            ExternalSearchActivity::class.java,
            Intent(Intent.ACTION_MAIN)
        ).create()
        shadowOf(controller.get()).nextStartedActivity
        controller.newIntent(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, "cats"))
        assertEquals(SearchRequest.ExternalQuery("cats"), requests.pending.value)
        assertCleanMainActivityStart(controller.get())
    }

    /** A Parcelable that cannot be recreated (no CREATOR); harmless as long as the extras are never unparcelled. */
    private class Unparcelable : Parcelable {
        override fun describeContents(): Int = 0

        override fun writeToParcel(dest: Parcel, flags: Int) = Unit
    }

    /** Stands in for an intent whose extras Bundle throws when it is unparcelled. */
    private class ThrowingIntent : Intent(ACTION_SEARCH) {
        override fun getStringExtra(name: String?): String? = throw BadParcelableException("hostile")

        override fun getExtras(): Bundle? = throw BadParcelableException("hostile")
    }

    private companion object {
        const val ID = "dQw4w9WgXcQ"
    }
}
