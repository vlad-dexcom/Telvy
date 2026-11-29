package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/**
 * The app update screen (`:feature:update`), pushed on top of the current destination (from the update banner or
 * settings); it pops itself when closed. Not a top-level destination, no deep link (updater spec §3.3).
 */
@Serializable
public data object UpdateRoute
