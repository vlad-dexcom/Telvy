package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.data.youtube.api.CipheredUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * signed-in-streams AC-14: the preprocessor on Telvy's synthetic players (`resources/playerjs/`, written from
 * scratch for these tests: they mirror only the structures of §3.3 step 3 and contain no YouTube, yt-dlp or SmartTube
 * code).
 */
class PlayerJsPreprocessorTest : LogCheckingTest() {
    private suspend fun solve(name: String, url: CipheredUrl): String {
        val deobfuscator = PlayerJsTesting.deobfuscator(
            PlayerJsTesting.downloaderFor(ID, mapOf(ID to PlayerJsTesting.synthetic(name))),
        )
        val player = deobfuscator.player().success()
        assertEquals(20_788, player.signatureTimestamp)
        assertEquals(ID, player.playerId)
        return player.deobfuscate(listOf(url)).success().single()
    }

    @Test
    fun ac14DirectPooledAndMaskedSolversProduceTheExpectedNAndSig() = runTest {
        listOf("direct", "pooled", "masked").forEach { name ->
            // Evaluation succeeds only if the dropped side effects never ran: each throws when executed.
            assertEquals(
                "$BASE?itag=18&n=yx-_321FEDcbazs&x=1&signature=9-_%3D.x876543210JIHGFEDC",
                solve(name, CipheredUrl("$BASE?itag=18&n=abcDEF123_-xyz&x=1", SIG_IN, null)),
                name,
            )
            assertEquals(
                "$BASE?itag=18&n=R7bV2xLq8Wp3kZtt&sig=9-_%3D.x876543210JIHGFEDC",
                solve(name, CipheredUrl("$BASE?itag=18&n=Zk3pW8qLx2Vb7Rt", SIG_IN, "sig")),
                name,
            )
        }
    }

    @Test
    fun ac14FindsTheSolverShapesAndKeepsOnlyDeclarationsAndAssignments() {
        listOf("direct" to 1, "pooled" to 1, "masked" to 1, "disagree" to 2).forEach { (name, solvers) ->
            val prepared = PlayerJsPreprocessor.preprocess(PlayerJsTesting.synthetic(name), ID)
            assertEquals(solvers, prepared.solverCount, name)
            assertEquals(20_788, prepared.signatureTimestamp)
            // g.boom(), (0,g.boom)() right after a declaration's `}`, the IIFE, document.body.appendChild(null)
            assertEquals(4, prepared.dropped, name)
            listOf("g.boom();", "(0,g.boom)();", "iife ran\")})();", "appendChild(null);").forEach {
                assertTrue(it !in prepared.script, "$name keeps $it")
            }
            listOf("inherit(U,Base);", "var re=/[;}{(]+\\/;/g", "str=\"};{(\"").forEach {
                assertTrue(it in prepared.script, "$name drops $it")
            }
        }
        assertTrue("3,4,\"https://www.youtube.com/watch?v=telvy\"" in preprocess("masked").script)
    }

    @Test
    fun ac14StructureAndNoSolverFailures() {
        mapOf(
            "no-wrapper" to PlayerJsFailure.Structure,
            "no-sts" to PlayerJsFailure.Structure,
            "bad-sts" to PlayerJsFailure.Structure,
            "no-solver" to PlayerJsFailure.NoSolver,
        ).forEach { (name, kind) ->
            val error = assertFailsWith<PlayerJsException>(name) { preprocess(name) }
            assertEquals(kind, error.failure, name)
            assertEquals("player js $ID: ${kind.label}", error.message)
        }
        val unbalanced = PlayerJsTesting.synthetic("direct").replace("var re=/[;}{(]+\\/;/g", "var re=\"unterminated")
        assertEquals(
            PlayerJsFailure.Structure,
            assertFailsWith<PlayerJsException> { PlayerJsPreprocessor.preprocess(unbalanced, ID) }.failure,
        )
        assertEquals(
            AppError.Unavailable(UnavailableReason.Unsupported, "player js $ID: structure"),
            PlayerJsException(PlayerJsFailure.Structure, ID).toAppError(),
        )
    }

    @Test
    fun ac14TenMegabyteInputIsLinearWithoutStackOverflow() {
        val small = largePlayer(1_000_000)
        val large = largePlayer(10_000_000)
        PlayerJsPreprocessor.preprocess(small, ID) // warm-up
        val smallTime = measureTime { PlayerJsPreprocessor.preprocess(small, ID) }
        val largeTime = measureTime {
            assertEquals(1, PlayerJsPreprocessor.preprocess(large, ID).solverCount)
        }
        // 10x the input: well below quadratic growth (100x), with slack for GC and JIT noise.
        assertTrue(largeTime < smallTime * 40, "1 MB: $smallTime, 10 MB: $largeTime")
    }

    /** The direct player padded with statements full of lexer edge cases and one deeply nested expression. */
    private fun largePlayer(size: Int): String {
        val direct = PlayerJsTesting.synthetic("direct")
        val insertAt = direct.indexOf("var tbl=")
        val filler = StringBuilder()
        var i = 0
        while (filler.length < size) {
            filler.append("var f").append(i).append("=function(a){return a/2+\"};{\"+/[;}]\\//.source+'(';};")
            filler.append("g.k").append(i).append("=[1,[2,(3)],{a:`x\${i}`}];/* } */\n")
            i++
        }
        filler.append("var deep=").append("(".repeat(DEEP)).append("1").append(")".repeat(DEEP)).append(";\n")
        return direct.substring(0, insertAt) + filler + direct.substring(insertAt)
    }

    private fun preprocess(name: String) = PlayerJsPreprocessor.preprocess(PlayerJsTesting.synthetic(name), ID)

    private companion object {
        const val ID = "0123abcd"
        const val BASE = "https://rr1---sn-test.googlevideo.com/videoplayback"
        const val SIG_IN = "ABCDEFGHIJ0123456789.=_-x"
        const val DEEP = 100_000
    }
}
