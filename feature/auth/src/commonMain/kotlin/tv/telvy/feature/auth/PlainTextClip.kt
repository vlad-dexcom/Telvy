package tv.telvy.feature.auth

import androidx.compose.ui.platform.ClipEntry

/** A plain-text clipboard entry (the user code only; the device code never leaves `:data:auth`). */
internal expect fun plainTextClip(text: String): ClipEntry
