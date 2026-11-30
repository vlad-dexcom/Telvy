package tv.telvy.core.designsystem.theme

import android.app.Application
import android.provider.Settings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** designsystem-v2 AC-15: the Android actual of rememberReducedMotion follows ANIMATOR_DURATION_SCALE. */
@RunWith(RobolectricTestRunner::class)
class ReducedMotionAndroidTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun setScale(scale: Float) {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    @Test
    fun ac15AnimatorDurationScaleZeroIsReducedMotion() {
        setScale(0f)
        assertTrue(isReducedMotion(app))
    }

    @Test
    fun ac15AnimatorDurationScaleOneIsNotReducedMotion() {
        setScale(1f)
        assertFalse(isReducedMotion(app))
    }
}
