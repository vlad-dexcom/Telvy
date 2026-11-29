package tv.telvy.feature.auth

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FeatureAuthBuildTest {
    /** AC-40: every auth_* string exists in en and ru (key parity of all strings: core:resources AC-17). */
    @Test
    fun ac40AuthStringsExistInEnglishAndRussian() {
        val required = listOf(
            "auth_title", "auth_instructions", "auth_scan_qr", "auth_qr_description", "auth_code_expires_in",
            "auth_code_expired", "auth_get_new_code", "auth_denied", "auth_open_in_browser",
            "auth_storage_unavailable", "auth_client_rejected", "auth_too_many_accounts", "auth_default_account_name",
        )
        listOf("values", "values-ru").forEach { dir ->
            val xml = File("../../core/resources/src/commonMain/composeResources/$dir/strings.xml").readText()
            required.forEach { assertTrue("name=\"$it\"" in xml, "$it in $dir") }
        }
    }

    /** AC-41: :feature:auth depends on contracts only, and QR uses zxing core only. */
    @Test
    fun ac41FeatureDependsOnlyOnAuthApi() {
        val script = File("build.gradle.kts").readText()
        assertTrue("projects.data.authApi" in script)
        assertFalse(Regex("""projects\.data\.auth\b(?!Api)""").containsMatchIn(script))
        assertFalse("zxing.javase" in script || "zxing.android" in script)
        assertTrue("libs.zxing.core" in script)
    }
}
