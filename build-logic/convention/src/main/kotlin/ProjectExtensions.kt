import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.version(alias: String): String = findVersion(alias).get().requiredVersion

internal fun VersionCatalog.intVersion(alias: String): Int = version(alias).toInt()

internal fun VersionCatalog.library(alias: String) = findLibrary(alias).get()

/** Shared namespace for all modules: `:core:common` -> `tv.telvy.core.common`. */
internal val Project.telvyNamespace: String
    get() = "tv.telvy" + path.replace(':', '.').replace('-', '_')
