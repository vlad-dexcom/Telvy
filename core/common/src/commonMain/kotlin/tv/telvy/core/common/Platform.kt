package tv.telvy.core.common

/** Placeholder until the `core-modules` task; proves the KMP convention plugin works on all targets. */
public enum class Platform { Android, Desktop }

public expect val currentPlatform: Platform

public fun appTitle(platform: Platform = currentPlatform): String = "Telvy (${platform.name})"
