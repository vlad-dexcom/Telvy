package tv.telvy

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.SearchEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.koin.android.ext.android.getKoin
import org.koin.android.ext.android.inject
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.TelvyApp
import tv.telvy.app.UiLanguageCache
import tv.telvy.app.voice.VoiceActivityHolder
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests

/**
 * The only exported component (LAUNCHER + LEANBACK_LAUNCHER). Security §3.5: it accepts no extras or data. The
 * incoming intent is replaced with a clean launcher intent before composition, because NavHost's NavController reads
 * `activity.intent` for deep links (`deepLinkIds` extras, `data`); new intents are never forwarded.
 */
public class MainActivity : ComponentActivity() {
    /** Window (AFR), MediaSession and PiP for the Media3 player (features-public §7 decision 18). */
    private val player: PlayerActivityHolder by inject()

    /** voice-search §3.3: RECORD_AUDIO launcher and running recognition sessions (optional in test graphs). */
    private val voice: VoiceActivityHolder? by lazy { getKoin().getOrNull() }

    /** settings-feature §3.7: the stored app language (a small cached value, no DataStore read). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiLanguageCache.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        intent = launcherIntent()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        player.attach(this)
        // Registers the permission launcher, which must happen before STARTED.
        voice?.attach(this)
        setContent { TelvyApp() }
    }

    override fun onStop() {
        // No listening in the background or in PiP (voice-search §3.3).
        voice?.onStop(this)
        super.onStop()
    }

    override fun onDestroy() {
        voice?.detach(this)
        player.detach(this)
        super.onDestroy()
    }

    /**
     * voice-search §3.4: the remote search key opens Search with voice input (TelvyApp navigates on the request);
     * returning true keeps the legacy system search dialog from appearing.
     */
    override fun onSearchRequested(searchEvent: SearchEvent?): Boolean = postStartVoice()

    override fun onSearchRequested(): Boolean = postStartVoice()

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

/** voice-search §3.4: hands the remote search key to TelvyApp (optional in test graphs); always handled. */
private fun MainActivity.postStartVoice(): Boolean {
    getKoin().getOrNull<SearchRequests>()?.post(SearchRequest.StartVoice)
    return true
}
