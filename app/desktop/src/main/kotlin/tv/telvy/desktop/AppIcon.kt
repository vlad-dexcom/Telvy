package tv.telvy.desktop

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.Taskbar
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * App icon at runtime (window/taskbar, macOS Dock). Packaged apps (jpackage sets `jpackage.app-version`) use the
 * release art; runs from Gradle use the "DEBUG" ribbon variant, like the Android debug build type.
 */
internal object AppIcon {
    internal fun resourcePath(jpackageVersion: String? = System.getProperty("jpackage.app-version")): String =
        if (jpackageVersion == null) "/icon/telvy-dev.png" else "/icon/telvy.png"

    private val image: BufferedImage? by lazy {
        AppIcon::class.java.getResourceAsStream(resourcePath())?.use(ImageIO::read)
    }

    val painter: Painter? by lazy { image?.let { BitmapPainter(it.toComposeImageBitmap()) } }

    /** The Dock shows the bundle icon for packaged apps; a Gradle run would otherwise show the Java icon. */
    fun installDockIcon() {
        val icon = image ?: return
        if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
            Taskbar.getTaskbar().iconImage = icon
        }
    }
}
