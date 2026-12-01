package tv.telvy.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Baseline Profile (tv-performance §3.2) and the Startup Profile (startup journey only, used for dex
 * layout). Run with `./gradlew :app:android:generateBaselineProfile` on a connected TV emulator (API 33+).
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(packageName = targetPackage, includeInStartupProfile = true) {
        TvJourneys(this).startToHome()
    }

    @Test
    fun tvJourneys() = rule.collect(packageName = targetPackage) {
        val journeys = TvJourneys(this)
        journeys.startToHome()
        journeys.browseHome()
        journeys.useDrawer()
        journeys.search()
        killProcess()
        journeys.startToHome()
        journeys.watch()
        killProcess()
        journeys.startToHome()
        journeys.watchVod()
    }
}
