package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/**
 * "Connect to TV" (`:feature:remote`, remote-sender §3.7), phones only. No arguments and no deep link: it is opened
 * only by a user action (cast button, mini-controller, Settings), never by incoming Lounge data (§3.9).
 */
@Serializable
public data object RemoteSenderConnectRoute

/** The phone's remote screen for the connected TV (remote-sender §3.7), phones only. No arguments, no deep link. */
@Serializable
public data object RemoteSenderControlRoute
