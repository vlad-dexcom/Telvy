package tv.telvy.detekt

import io.github.detekt.test.utils.createEnvironment
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.core.config.YamlConfig
import io.gitlab.arturbosch.detekt.rules.style.ForbiddenImport
import io.gitlab.arturbosch.detekt.rules.style.ForbiddenMethodCall
import io.gitlab.arturbosch.detekt.test.lint
import io.gitlab.arturbosch.detekt.test.lintWithContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The shared detekt config enforces the crash-reporting bans (AC-9, AC-14). */
class CrashReportingDetektConfigTest {
    private val style: Config =
        YamlConfig.load(Paths.get(System.getProperty("telvy.detektConfig"))).subConfig("style")
    private val root: Path = Files.createTempDirectory("detekt-config")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    private fun file(relative: String, content: String): Path =
        root.resolve(relative).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, content)
        }

    private val networkImports = listOf(
        "io.ktor.client.HttpClient",
        "okhttp3.OkHttpClient",
        "java.net.http.HttpClient",
        "java.net.URL",
        "java.net.HttpURLConnection",
        "java.net.Socket",
    )

    /** AC-14: ForbiddenImport bans network APIs in :core:crash and app/desktop crash code only. */
    @Test
    fun ac14NetworkImportsForbiddenInCrashCode() {
        val rule = ForbiddenImport(style)
        val code = networkImports.joinToString("\n") { "import $it" } + "\n"
        listOf(
            "core/crash/src/desktopMain/kotlin/tv/telvy/core/crash/A.kt",
            "core/crash/src/commonMain/kotlin/tv/telvy/core/crash/B.kt",
            "app/desktop/src/main/kotlin/tv/telvy/desktop/crash/C.kt",
        ).forEach { path -> assertEquals(networkImports.size, rule.lint(file(path, code)).size, path) }
        assertEquals(0, rule.lint(file("core/network/src/commonMain/kotlin/N.kt", code)).size)
        assertEquals(0, rule.lint(file("core/crash/src/desktopMain/kotlin/Ok.kt", "import java.net.URI\n")).size)
    }

    /** AC-9: ForbiddenMethodCall reports FirebaseCrashlytics.setUserId and .log (with type resolution). */
    @Test
    fun ac9CrashlyticsUserIdAndLogForbidden() {
        val rule = ForbiddenMethodCall(style)
        val stub = """
            package com.google.firebase.crashlytics
            class FirebaseCrashlytics {
                fun setUserId(id: String) = Unit
                fun log(message: String) = Unit
                fun recordException(t: Throwable) = Unit
            }
        """.trimIndent()
        val code = """
            import com.google.firebase.crashlytics.FirebaseCrashlytics
            fun f(c: FirebaseCrashlytics) {
                c.setUserId("u")
                c.log("breadcrumb")
                c.recordException(IllegalStateException())
            }
        """.trimIndent()
        val wrapper = createEnvironment()
        try {
            assertEquals(2, rule.lintWithContext(wrapper.env, code, stub).size)
        } finally {
            wrapper.dispose()
        }
    }
}
