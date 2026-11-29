package tv.telvy

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.koin.android.ext.android.inject
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.TelvyApp

/**
 * The only exported component (LAUNCHER + LEANBACK_LAUNCHER). Security §3.5: it accepts no extras or data. The
 * incoming intent is replaced with a clean launcher intent before composition, because NavHost's NavController reads
 * `activity.intent` for deep links (`deepLinkIds` extras, `data`); new intents are never forwarded.
 */
public class MainActivity : ComponentActivity() {
    /** Window (AFR), MediaSession and PiP for the Media3 player (features-public §7 decision 18). */
    private val player: PlayerActivityHolder by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        intent = launcherIntent()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        player.attach(this)
        setContent { TelvyApp() }
    }

    override fun onDestroy() {
        player.detach(this)
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        player.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        player.onPictureInPictureModeChanged(isInPictureInPictureMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(launcherIntent())
    }

    private fun launcherIntent(): Intent =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(this, MainActivity::class.java)
}
