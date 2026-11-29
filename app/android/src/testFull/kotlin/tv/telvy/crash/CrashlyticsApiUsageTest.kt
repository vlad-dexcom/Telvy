package tv.telvy.crash

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * crash-reporting AC-9. detekt's ForbiddenMethodCall (config/detekt/detekt.yml) needs type resolution, which the
 * `com.android.application` module does not get (only the plain `detekt` task exists), so this guard also checks the
 * sources: Firebase is reached only through [CrashlyticsFacade], which has no user-ID or breadcrumb method.
 */
class CrashlyticsApiUsageTest {
    @Test
    fun ac9FacadeExposesNoUserIdOrLog() {
        assertEquals(
            setOf("setCollectionEnabled", "deleteUnsentReports", "recordException", "setCustomKey"),
            CrashlyticsFacade::class.java.declaredMethods.map { it.name }.toSet(),
        )
    }

    @Test
    fun ac9SourcesNeverCallSetUserIdOrLog() {
        val sources = listOf("src/main", "src/full", "src/foss").map(::File).filter { it.isDirectory }
        assertTrue(sources.isNotEmpty())
        val forbidden = Regex("""\bsetUserId\s*\(|\bFirebaseCrashlytics\b[^\n]*\.log\s*\(|\bcrashlytics\.log\s*\(""")
        val hits = sources.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
            .filter { forbidden.containsMatchIn(it.readText()) }
        assertEquals(emptyList(), hits)
        // Firebase types appear only in the facade file.
        val firebaseUsers = sources.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }
            .filter { "com.google.firebase" in it.readText() }
            .map { it.name }
        assertEquals(listOf("CrashlyticsFacade.kt"), firebaseUsers)
    }
}
