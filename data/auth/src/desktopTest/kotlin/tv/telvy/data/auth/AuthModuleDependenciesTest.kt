package tv.telvy.data.auth

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthModuleDependenciesTest {
    /** AC-18 (build check): `:data:auth` cannot reach DataStore settings or SQLDelight, so tokens cannot either. */
    @Test
    fun ac18DataAuthDoesNotDependOnSettingsOrDatabase() {
        val script = File("build.gradle.kts").readText()
        assertTrue("projects.data.authApi" in script)
        listOf("projects.core.settings", "projects.core.database", "libs.androidx.datastore", "libs.sqldelight")
            .forEach { assertFalse(it in script, "data/auth must not depend on $it") }
        val authApi = File("../auth-api/build.gradle.kts").readText()
        listOf("projects.core.settings", "projects.core.database").forEach { assertFalse(it in authApi) }
    }
}
