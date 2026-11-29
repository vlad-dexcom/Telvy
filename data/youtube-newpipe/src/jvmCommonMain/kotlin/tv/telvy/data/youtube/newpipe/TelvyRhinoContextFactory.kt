package tv.telvy.data.youtube.newpipe

import org.mozilla.javascript.Callable
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Scriptable
import kotlin.time.Duration

/**
 * Rhino [ContextFactory] for YouTube player JS (plan §3.7, spec §3.4). Every context it creates:
 * - has a deny-all [ClassShutter], so scripts can reach no Java class;
 * - runs in interpreted mode (no bytecode generation) with a bounded interpreter stack;
 * - is aborted with [ScriptTimeoutError] once a top-level call runs longer than [scriptTimeout].
 *
 * Installed as Rhino's global factory, so contexts NewPipe opens with `Context.enter()` are shut too.
 */
internal class TelvyRhinoContextFactory private constructor(private val scriptTimeout: Duration) : ContextFactory() {
    override fun makeContext(): Context = TimedContext(this).apply {
        setInstructionObserverThreshold(INSTRUCTION_OBSERVER_THRESHOLD)
    }

    override fun onContextCreated(cx: Context) {
        super.onContextCreated(cx)
        cx.setClassShutter(DenyAllClassShutter)
        cx.setInterpretedMode(true)
        cx.setMaximumInterpreterStackDepth(MAX_STACK_DEPTH)
    }

    override fun observeInstructionCount(cx: Context, instructionCount: Int) {
        val context = cx as? TimedContext ?: return
        if (System.nanoTime() - context.startNanos > scriptTimeout.inWholeNanoseconds) {
            throw ScriptTimeoutError(scriptTimeout)
        }
    }

    override fun doTopCall(
        callable: Callable,
        cx: Context,
        scope: Scriptable,
        thisObj: Scriptable?,
        args: Array<out Any?>,
    ): Any? {
        (cx as? TimedContext)?.startNanos = System.nanoTime()
        return super.doTopCall(callable, cx, scope, thisObj, args)
    }

    private class TimedContext(factory: ContextFactory) : Context(factory) {
        @Volatile
        var startNanos: Long = System.nanoTime()
    }

    private object DenyAllClassShutter : ClassShutter {
        override fun visibleToScripts(fullClassName: String): Boolean = false
    }

    companion object {
        private const val INSTRUCTION_OBSERVER_THRESHOLD = 10_000
        private const val MAX_STACK_DEPTH = 2_000

        @Volatile
        private var installed: TelvyRhinoContextFactory? = null

        /**
         * Installs the factory as Rhino's global one (idempotent). Throws [SecurityException] if another global
         * factory is already installed (AC-34); the first [scriptTimeout] wins.
         */
        @Synchronized
        fun installGlobal(scriptTimeout: Duration): TelvyRhinoContextFactory {
            installed?.let { if (ContextFactory.getGlobal() === it) return it }
            if (ContextFactory.hasExplicitGlobal()) {
                throw SecurityException("A foreign Rhino global ContextFactory is installed")
            }
            val factory = TelvyRhinoContextFactory(scriptTimeout)
            ContextFactory.initGlobal(factory)
            installed = factory
            return factory
        }
    }
}

/** A script exceeded its time budget. An [Error], so JS `catch`/`finally` cannot swallow it; mapped to Security. */
internal class ScriptTimeoutError(timeout: Duration) : Error("Script exceeded its time budget of $timeout")
