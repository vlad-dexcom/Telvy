package tv.telvy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import tv.telvy.app.TelvyApp

/**
 * The only exported component (LAUNCHER + LEANBACK_LAUNCHER). It reads no intent extras or data, so nothing can be
 * triggered from outside the app.
 */
public class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { TelvyApp() }
    }
}
