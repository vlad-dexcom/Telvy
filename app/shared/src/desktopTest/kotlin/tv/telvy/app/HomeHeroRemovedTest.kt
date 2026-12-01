package tv.telvy.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** continue-watching AC-25: the TV Home hero is gone from `:feature:home` and `:app:shared` main code. */
class HomeHeroRemovedTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val hero = Regex("hero|backdropFollowsFocus", RegexOption.IGNORE_CASE)

    @Test
    fun ac25NoHeroSymbolInHomeOrAppMainCode() {
        val sources = listOf("feature/home/src", "app/shared/src").flatMap { module ->
            File(root, module).listFiles().orEmpty().filter { it.name.endsWith("Main") }
                .flatMap { set -> set.walkTopDown().filter { it.extension == "kt" }.toList() }
        }
        assertTrue(sources.size > 10, "scanned ${sources.size} files")
        val hits = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                "${file.relativeTo(root)}:${index + 1}".takeIf { hero.containsMatchIn(line) }
            }
        }
        assertEquals(emptyList(), hits)
    }
}
