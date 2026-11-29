package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/**
 * The account sign-in screen (`:feature:auth`), pushed on top of the current destination; it pops itself when the
 * user signs in or closes it. No deep link (app-shells §7 decision 4).
 */
@Serializable
public data object SignInRoute
