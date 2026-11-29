/** crash-reporting AC-14: `:core:crash` resolves no networking library and not `:core:network`. */
object NoNetworkDependencyRules {
    val ForbiddenGroups: List<String> = listOf("io.ktor", "com.squareup.okhttp3", "com.squareup.okhttp")

    const val NETWORK_PROJECT: String = "project :core:network"

    /** [components] are `group:name:version` or `project :path`. */
    fun violations(components: Collection<String>): List<String> = components.filter { component ->
        component == NETWORK_PROJECT ||
            component.substringBefore(':').let { group -> ForbiddenGroups.any { group == it || group.startsWith("$it.") } }
    }.sorted()
}
