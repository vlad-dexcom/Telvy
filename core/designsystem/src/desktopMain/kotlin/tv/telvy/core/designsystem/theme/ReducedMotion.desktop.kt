package tv.telvy.core.designsystem.theme

import androidx.compose.runtime.Composable

/** designsystem-v2 §7 decision 7: not detected on Desktop. */
@Composable
public actual fun rememberReducedMotion(): Boolean = false
