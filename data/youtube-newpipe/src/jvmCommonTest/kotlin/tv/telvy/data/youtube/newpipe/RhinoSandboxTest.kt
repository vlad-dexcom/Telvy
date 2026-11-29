package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.test.runTest
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.NativeJavaClass
import org.mozilla.javascript.NativeJavaObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.utils.JavaScript
import org.schabi.newpipe.extractor.utils.JavaScriptInterpreter
import tv.telvy.core.common.AppError
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Plan §3.7 / spec AC-8, AC-32…AC-34: YouTube player JS only runs in a shut Rhino. */
class RhinoSandboxTest : LogCheckingTest() {
    private fun installed(): TelvyRhinoContextFactory {
        FixtureSupport.source("player-js")
        return ContextFactory.getGlobal() as TelvyRhinoContextFactory
    }

    @Test
    fun ac32GlobalFactoryAndNewPipeInterpreterCannotReachJava() {
        val factory = installed()
        assertSame(factory, ContextFactory.getGlobal())
        val escapes = listOf(
            "java.lang.System.exit(1)",
            "Packages.java.io.File",
            "new Packages.java.io.File('/').list()",
            "java.lang.Runtime.getRuntime()",
            "''.getClass()",
            "importPackage(java.io)",
            "Packages.java.lang.Class.forName('java.lang.Runtime')",
        )
        escapes.forEach { script ->
            // Contexts NewPipe (or anyone) opens with Context.enter(), even with full standard objects.
            Context.enter().use { cx ->
                val scope = cx.initStandardObjects()
                val result = runCatching { cx.evaluateString(scope, script, "escape", 1, null) }
                val value = result.getOrNull()
                assertTrue(
                    result.isFailure || (value !is NativeJavaObject && value !is NativeJavaClass),
                    "$script reached Java",
                )
            }
            // NewPipe's own entry point (external interpreter, safe standard objects).
            assertFailsWith<Exception>(script) {
                JavaScript.run("function f(a) { return String($script); }", "f", "x")
            }
        }
        assertTrue(Runtime.getRuntime().availableProcessors() > 0, "the JVM keeps running")
    }

    @Test
    fun ac33NonTerminatingScriptIsAbortedAndMappedToSecurity() {
        installed()
        val started = TimeSource.Monotonic.markNow()
        val error = assertFailsWith<ScriptTimeoutError> {
            JavaScript.run("function f(a) { while (true) {} }", "f", "x")
        }
        assertTrue(started.elapsedNow() < FixtureSupport.defaultConfig.scriptTimeout + 1.seconds)
        assertIs<AppError.Security>(ErrorMapper.map(RuntimeException("wrapped", error)))
        // A script cannot swallow the abort with catch/finally.
        assertFailsWith<ScriptTimeoutError> {
            JavaScript.run("function f(a) { try { while (true) {} } catch (e) { return 'caught'; } }", "f", "x")
        }
    }

    @Test
    fun ac8DeobfuscationJsRunsUnchangedInTheSandbox() {
        val factory = installed()
        // The kind of code YouTube's n/sig functions consist of: arrays of closures, splice/reverse, try/catch.
        val nTransform = "function deobf(a){var b=a.split(''),c=[function(d,e){e=(e%d.length+d.length)%d.length;" +
            "d.splice(0,1,d.splice(e,1,d[0])[0])},function(d){d.reverse()},function(d,e){d.push(e)},-1234,'x',null];" +
            "try{c[0](b,5);c[1](b);c[0](b,c[3]);c[2](b,c[4]);c[5].x()}catch(f){b.push('!')}return b.join('')}"
        val calls = AtomicInteger()
        val sandbox = TelvyJavaScriptInterpreter(factory)
        JavaScript.setExternalJavaScriptInterpreter(
            JavaScriptInterpreter { code, name, params ->
                calls.incrementAndGet()
                @Suppress("SpreadOperator") // NewPipe's vararg API
                sandbox.run(code, name, *params)
            },
        )
        val sandboxed = JavaScript.run(nTransform, "deobf", "Zx9QpLm3TwVb7RkA")
        val reference = ContextFactory().enterContext().use { cx ->
            val scope = cx.initSafeStandardObjects()
            cx.evaluateString(scope, nTransform, "deobf", 1, null)
            (
                scope.get(
                    "deobf",
                    scope
                ) as org.mozilla.javascript.Function
                ).call(cx, scope, scope, arrayOf("Zx9QpLm3TwVb7RkA"))
                .toString()
        }
        assertEquals(reference, sandboxed)
        assertNotEquals("Zx9QpLm3TwVb7RkA", sandboxed)
        assertEquals(1, calls.get())
    }

    @Test
    fun ac8RecordedPlayerJsBehavesTheSameInTheSandboxAsInNewPipesDefaultRhino() = runTest {
        // visionOS stream URLs (the only ones v0.27.1 returns) need no deobfuscation, and NewPipe's n/sig function
        // extraction does not match the current player JS (upstream). The sandbox must not change that outcome. The
        // reference runs in a child JVM where no global ContextFactory is installed, i.e. NewPipe's unmodified Rhino.
        installed()
        val sandboxed = runInterruptible(Dispatchers.IO) { PlayerJsProbe.outcome() }
        val reference = runChild(PlayerJsProbe::class.java.name)
        assertEquals(
            sandboxed.joinToString("\n"),
            reference.lines().filter { it.startsWith("RESULT ") }
                .joinToString("\n") { it.removePrefix("RESULT ") },
            reference
        )
        assertTrue(ContextFactory.getGlobal() is TelvyRhinoContextFactory)
    }

    @Test
    fun ac34ForeignGlobalFactoryMakesCreateFailClosed() {
        // ContextFactory.initGlobal works once per JVM, so this runs in a child JVM.
        val output = runChild(ForeignContextFactoryMain::class.java.name)
        assertTrue("SecurityException" in output && "NewPipe not initialised" in output, output)
    }

    private fun runChild(mainClass: String): String {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), mainClass)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "child JVM did not finish")
        assertEquals(0, process.exitValue(), output)
        return output
    }
}

/** Runs NewPipe's n/sig deobfuscation on the recorded player JS; as a child-JVM main it uses NewPipe's own Rhino. */
internal object PlayerJsProbe {
    private const val VIDEO = "dQw4w9WgXcQ"
    private const val URL = "https://rr1---sn-test.googlevideo.com/videoplayback?expire=1&n=Zx9QpLm3TwVb7RkA"
    private const val SIGNATURE =
        "AOq0QJ8wRAIgV3aGzKLpkYtrJwm8QnhBq0xAbCdEfGhIjKlMnOpQrStUvWxYzAiAbCdEfGhIjKlMnOpQrStUvWxYz0123=="

    fun outcome(): List<String> {
        FixtureSupport.resetNewPipeState()
        return listOf(
            runCatching { YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(VIDEO, URL) },
            runCatching { YoutubeJavaScriptPlayerManager.deobfuscateSignature(VIDEO, SIGNATURE) },
        ).map { result ->
            result.getOrNull() ?: generateSequence(result.exceptionOrNull()) { it.cause }.last().message.orEmpty()
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        check(!ContextFactory.hasExplicitGlobal())
        org.schabi.newpipe.extractor.NewPipe.init(
            FixtureDownloader(File(FixtureSupport.fixturesRoot, "player-js").path),
        )
        outcome().forEach { println("RESULT $it") }
    }
}

/** Child-JVM entry point of AC-34: a foreign global factory is installed before `create`. */
internal object ForeignContextFactoryMain {
    @JvmStatic
    fun main(args: Array<String>) {
        ContextFactory.initGlobal(ContextFactory())
        val client = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { error("no requests") })
        val failure = runCatching { NewPipeYouTubeSourceFactory.create(client, FixtureSupport.defaultConfig) }
        println("create failed with ${failure.exceptionOrNull()?.javaClass?.simpleName}")
        val initialised = runCatching { org.schabi.newpipe.extractor.NewPipe.getDownloader() }.getOrNull() != null
        println(if (initialised) "NewPipe initialised" else "NewPipe not initialised")
        val ok = failure.exceptionOrNull() is SecurityException && !initialised
        kotlin.system.exitProcess(if (ok) 0 else 1)
    }
}
