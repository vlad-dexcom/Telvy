package tv.telvy.core.designsystem.focus

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key

public enum class DpadDirection {
    Up,
    Down,
    Left,
    Right,
    ;

    public fun toFocusDirection(): FocusDirection = when (this) {
        Up -> FocusDirection.Up
        Down -> FocusDirection.Down
        Left -> FocusDirection.Left
        Right -> FocusDirection.Right
    }

    public companion object {
        /** DirectionUp/Down/Left/Right (D-pad and arrow keys) → direction, else null. */
        public fun fromKey(key: Key): DpadDirection? = when (key) {
            Key.DirectionUp -> Up
            Key.DirectionDown -> Down
            Key.DirectionLeft -> Left
            Key.DirectionRight -> Right
            else -> null
        }
    }
}
