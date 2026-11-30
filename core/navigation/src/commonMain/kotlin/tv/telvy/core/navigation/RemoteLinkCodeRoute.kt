package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/** "Link with TV code" (`:feature:remote`, remote-control §3.8), pushed from Settings. No deep link. */
@Serializable
public data object RemoteLinkCodeRoute
