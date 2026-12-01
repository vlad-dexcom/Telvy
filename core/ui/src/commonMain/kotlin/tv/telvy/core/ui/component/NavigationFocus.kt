package tv.telvy.core.ui.component

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether the app's top-level navigation (the TV drawer) holds focus (navigation-restyle §3.8 "Launch focus"). A
 * destination checks it before its initial `requestFocus()`: if the user already moved into the navigation, the
 * initial focus is skipped, so it never takes focus out of an open drawer. Provided by the app chrome on TV only;
 * the default is always `false`. Read [State.value] only where a change should recompose or restart work.
 */
public val LocalNavigationFocus: ProvidableCompositionLocal<State<Boolean>> =
    staticCompositionLocalOf { NoNavigationFocus }

private object NoNavigationFocus : State<Boolean> {
    override val value: Boolean get() = false
}
