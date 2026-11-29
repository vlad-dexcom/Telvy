package tv.telvy.core.ui

import tv.telvy.core.common.AppError

/** Loading state of a single value (channel/playlist headers, features-public §3.8). */
public sealed interface LoadState<out T> {
    public data object Loading : LoadState<Nothing>

    public data class Loaded<T>(val value: T) : LoadState<T>

    public data class Failed(val error: AppError) : LoadState<Nothing>
}
