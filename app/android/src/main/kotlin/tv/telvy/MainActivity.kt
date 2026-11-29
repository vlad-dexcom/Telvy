package tv.telvy

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import tv.telvy.app.TelvyApp

/**
 * The only exported component (LAUNCHER + LEANBACK_LAUNCHER). Security §3.5: it accepts no extras or data. The
 * incoming intent is replaced with a clean launcher intent before composition, because NavHost's NavController reads
 * `activity.intent` for deep links (`deepLinkIds` extras, `data`); new intents are never forwarded.
 */
public class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        intent = launcherIntent()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { TelvyApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(launcherIntent())
    }

    private fun launcherIntent(): Intent =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(this, MainActivity::class.java)
}
