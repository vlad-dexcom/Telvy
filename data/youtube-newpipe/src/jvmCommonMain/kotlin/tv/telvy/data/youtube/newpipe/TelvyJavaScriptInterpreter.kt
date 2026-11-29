package tv.telvy.data.youtube.newpipe

import org.mozilla.javascript.Function
import org.schabi.newpipe.extractor.utils.JavaScriptInterpreter

/**
 * NewPipe's external JS interpreter (§3.4): runs deobfuscation functions in a [TelvyRhinoContextFactory] context with
 * safe standard objects only (no `Packages`/`java` globals) and string parameters.
 */
internal class TelvyJavaScriptInterpreter(private val factory: TelvyRhinoContextFactory) : JavaScriptInterpreter {
    override fun run(code: String, functionName: String, vararg parameters: String): String =
        factory.enterContext().use { context ->
            val scope = context.initSafeStandardObjects()
            context.evaluateString(scope, code, functionName, 1, null)
            val function = checkNotNull(scope.get(functionName, scope) as? Function) { "JavaScript function not found" }
            val args: Array<Any?> = arrayOf(*parameters)
            function.call(context, scope, scope, args).toString()
        }
}
