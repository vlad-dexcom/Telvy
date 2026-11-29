package tv.telvy.player.media3

import android.app.Application
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.IntSize
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-24: Picture-in-Picture params, actions and receiver. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [28, 31])
class PictureInPictureHelperTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun activity(pip: Boolean): ComponentActivity {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, pip)
        // Declared by androidx.core's manifest in the app; ContextCompat needs it for not-exported receivers < API 33.
        shadowOf(
            context as Application
        ).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        return Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    }

    @Test
    fun ac24SupportFollowsTheSystemFeature() = runWithPlayer { h ->
        val player = h.newController()
        PictureInPictureHelper(activity(pip = false), player).use { helper ->
            assertFalse(helper.isSupported)
            assertFalse(helper.enter())
        }
        PictureInPictureHelper(activity(pip = true), player).use { helper ->
            assertTrue(helper.isSupported)
            helper.onModeChanged(true)
            assertTrue(helper.isInPictureInPicture.value)
        }
    }

    @Test
    fun ac24AspectRatioIsClamped() {
        assertEquals(Rational(16, 9), PictureInPictureHelper.pipAspectRatio(IntSize.Zero))
        assertEquals(Rational(21, 9), PictureInPictureHelper.pipAspectRatio(IntSize(2100, 900)))
        assertEquals(Rational(1000, 2390), PictureInPictureHelper.pipAspectRatio(IntSize(100, 300)))
        assertEquals(Rational(2390, 1000), PictureInPictureHelper.pipAspectRatio(IntSize(3000, 1000)))
    }

    @Test
    fun ac24ActionsAreImmutableExplicitAndToggleThroughANotExportedReceiver() = runWithPlayer { h ->
        val player = h.newController()
        val activity = activity(pip = true)
        player.load(Media3Fixtures.item(), PlaybackPreferences(allowSoftwareDecoding = true), playWhenReady = false)
        player.awaitStatus(PlaybackStatus.Ready)
        PictureInPictureHelper(activity, player).use { helper ->
            val params = helper.buildParams()
            assertEquals(Rational(426, 240), ReflectionHelpers.getField<Rational>(params, "mAspectRatio"))
            val action = ReflectionHelpers.getField<List<RemoteAction>>(params, "mUserActions").single()
            val pending: PendingIntent = action.actionIntent
            val shadow = shadowOf(pending)
            assertTrue(shadow.isImmutable)
            assertEquals(context.packageName, shadow.savedIntent.`package`)

            val receiver = shadowOf(activity.application).registeredReceivers.single {
                it.broadcastReceiver.javaClass.enclosingClass == PictureInPictureHelper::class.java
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertTrue(receiver.flags and Context.RECEIVER_NOT_EXPORTED != 0)
            } else {
                assertTrue(receiver.broadcastPermission!!.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"))
            }
            // The play action (player paused) resumes; the next one (pause) pauses again.
            receiver.broadcastReceiver.onReceive(activity, shadow.savedIntent)
            assertTrue(player.state.value.playWhenReady)
            val pause = ReflectionHelpers.getField<List<RemoteAction>>(helper.buildParams(), "mUserActions").single()
            receiver.broadcastReceiver.onReceive(activity, shadowOf(pause.actionIntent).savedIntent)
            assertFalse(player.state.value.playWhenReady)
            // A foreign intent action is ignored.
            receiver.broadcastReceiver.onReceive(
                activity,
                Intent("other").putExtra(PictureInPictureHelper.EXTRA_CONTROL, 1)
            )
            assertFalse(player.state.value.playWhenReady)
        }
    }

    @Test
    fun ac24AutoEnterOnlyOnApi31() = runWithPlayer { h ->
        val helper = PictureInPictureHelper(activity(pip = true), h.newController())
        helper.setAutoEnterEnabled(true)
        val params: PictureInPictureParams = helper.buildParams()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertTrue(ReflectionHelpers.getField<Boolean>(params, "mAutoEnterEnabled"))
        } else {
            assertNull(params.javaClass.declaredFields.firstOrNull { it.name == "mAutoEnterEnabled" })
        }
        helper.close()
    }
}
