/**
 * crash-reporting §3.5 / AC-17: `full` ships Crashlytics only, no Analytics, ad ID, NDK crash reporting,
 * Performance or Remote Config.
 */
object FullDependencyRules {
    /** `group:name` prefixes (on the artifact name) that must not be on `fullReleaseRuntimeClasspath`. */
    val ForbiddenModules: List<String> = listOf(
        "com.google.firebase:firebase-analytics",
        "com.google.firebase:firebase-measurement",
        "com.google.android.gms:play-services-measurement",
        "com.google.android.gms:play-services-ads-identifier",
        "com.google.firebase:firebase-crashlytics-ndk",
        "com.google.firebase:firebase-perf",
        "com.google.firebase:firebase-config",
    )

    /**
     * Interface-only artifacts Crashlytics itself depends on; they contain no collection or fetching code:
     * `firebase-measurement-connector` (Analytics connector interface, unused without Analytics) and
     * `firebase-config-interop` (Remote Config rollouts interface, unused without Remote Config).
     */
    val AllowedInterfaceModules: Set<String> = setOf(
        "com.google.firebase:firebase-measurement-connector",
        "com.google.firebase:firebase-config-interop",
    )

    fun violations(modules: Collection<String>): List<String> = modules.filter { coordinates ->
        val module = coordinates.split(':').take(2).joinToString(":")
        module !in AllowedInterfaceModules && ForbiddenModules.any { module.startsWith(it) }
    }.sorted()
}
