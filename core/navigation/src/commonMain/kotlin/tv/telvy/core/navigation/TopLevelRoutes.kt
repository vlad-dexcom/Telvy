package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/** Marker for routes of top-level destinations. Routes are @Serializable (type-safe navigation). */
@Serializable
public sealed interface TopLevelRoute

@Serializable
public data object HomeRoute : TopLevelRoute

@Serializable
public data object SearchRoute : TopLevelRoute

@Serializable
public data object LibraryRoute : TopLevelRoute

@Serializable
public data object SettingsRoute : TopLevelRoute

/** Order of declaration = order in the navigation bar/rail/side menu. Home is the start destination. */
public enum class TopLevelDestination(public val route: TopLevelRoute) {
    Home(HomeRoute),
    Search(SearchRoute),
    Library(LibraryRoute),
    Settings(SettingsRoute),
    ;

    public companion object {
        public val Start: TopLevelDestination = Home
    }
}
