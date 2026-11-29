package tv.telvy.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import tv.telvy.core.common.appTitle

/** Placeholder window until the `app-shells` task. */
fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Telvy") {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            BasicText(appTitle(), style = TextStyle(color = Color.White))
        }
    }
}
