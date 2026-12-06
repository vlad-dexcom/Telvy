package tv.telvy.data.youtube.newpipe

import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Scriptable

/** An evaluated player: its scope and the exported solver functions. Kept while the player is current. */
internal class PlayerScope(
    val scope: Scriptable,
    val solvers: List<Function>,
    /** Rhino parse+compile and top-level execution time of the evaluation (AC-18 measurements). */
    val compileMillis: Long = 0,
    val execMillis: Long = 0,
)

/** One solver call's outputs; either may be a non-string (rejected by the caller). */
internal class SolverOutput(val s: Any?, val n: Any?)

/**
 * Runs prepared player scripts (signed-in-streams §3.3 steps 4–6) in contexts of [factory], the installed
 * [TelvyRhinoContextFactory]: deny-all `ClassShutter`, interpreted mode, stack limit and `scriptTimeout` per top-level
 * call. Scopes get safe standard objects only (no `java`/`Packages`). Strings go in, values come out; callers
 * validate them. Not thread-safe: the caller serializes all calls.
 */
internal class PlayerJsRuntime(private val factory: ContextFactory) {
    /**
     * Evaluates [script] once and reads `_telvy.solvers` back. A script error is [PlayerJsFailure.Evaluation];
     * [ScriptTimeoutError] propagates (→ Security).
     */
    fun evaluate(script: String, playerId: String): PlayerScope = enter { cx ->
        val scope = cx.initSafeStandardObjects()
        val started = System.nanoTime()
        var compiled = started
        try {
            val program = cx.compileString(script, "player-$playerId", 1, null)
            compiled = System.nanoTime()
            program.exec(cx, scope)
        } catch (@Suppress("SwallowedException") e: RhinoException) {
            throw PlayerJsException(PlayerJsFailure.Evaluation, playerId)
        } catch (@Suppress("SwallowedException") e: StackOverflowError) {
            throw PlayerJsException(PlayerJsFailure.Evaluation, playerId)
        }
        val telvy = scope.get("_telvy", scope) as? Scriptable
        val array = telvy?.get("solvers", telvy) as? NativeArray
            ?: throw PlayerJsException(PlayerJsFailure.Evaluation, playerId)
        val solvers = (0 until array.length.toInt()).mapNotNull { array.get(it, array) as? Function }
        if (solvers.isEmpty()) throw PlayerJsException(PlayerJsFailure.Evaluation, playerId)
        val compileMillis = (compiled - started) / NANOS_PER_MILLI
        PlayerScope(scope, solvers, compileMillis, (System.nanoTime() - compiled) / NANOS_PER_MILLI)
    }

    /** Runs [block] with one entered context, so a batch of solves shares it. */
    fun <T> session(block: (Solver) -> T): T = enter { cx -> block(Solver(cx)) }

    inner class Solver(private val cx: Context) {
        /** Calls [solver] with ([sig], [n]); null if it throws a script error. Timeouts propagate. */
        fun call(scope: PlayerScope, solver: Function, sig: String?, n: String): SolverOutput? = try {
            val result = solver.call(cx, scope.scope, scope.scope, arrayOf(sig, n))
            (result as? NativeArray)?.let { SolverOutput(it.get(0, it), it.get(1, it)) }
        } catch (@Suppress("SwallowedException") e: RhinoException) {
            null
        } catch (@Suppress("SwallowedException") e: StackOverflowError) {
            null
        }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }

    private fun <T> enter(block: (Context) -> T): T = factory.enterContext().use { cx ->
        cx.languageVersion = Context.VERSION_ES6
        block(cx)
    }
}
