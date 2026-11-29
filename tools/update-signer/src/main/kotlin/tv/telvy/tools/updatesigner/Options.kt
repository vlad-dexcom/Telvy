package tv.telvy.tools.updatesigner

/** Thrown for invalid command lines; leads to the usage text and exit code 2. */
internal class UsageException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal fun usageError(message: String, cause: Throwable? = null): Nothing = throw UsageException(message, cause)

/**
 * `--name value` options (single or repeatable) and `--flag` switches; no positional arguments. Rejected arguments
 * are never echoed back: someone might paste a secret on the command line.
 */
internal class Options private constructor(private val values: Map<String, List<String>>) {
    fun optional(name: String): String? = values[name]?.single()

    fun required(name: String): String = optional(name) ?: usageError("missing --$name")

    fun all(name: String): List<String> = values[name].orEmpty()

    fun flag(name: String): Boolean = name in values

    companion object {
        fun parse(
            args: List<String>,
            single: Set<String> = emptySet(),
            repeatable: Set<String> = emptySet(),
            flags: Set<String> = emptySet(),
        ): Options {
            val values = mutableMapOf<String, MutableList<String>>()
            var index = 0
            while (index < args.size) {
                val arg = args[index++]
                if (!arg.startsWith("--")) usageError("unexpected positional argument")
                val name = arg.removePrefix("--")
                when (name) {
                    in flags -> {
                        if (name in values) usageError("--$name given twice")
                        values[name] = mutableListOf()
                    }
                    in single, in repeatable -> {
                        if (name in single && name in values) usageError("--$name given twice")
                        val value = args.getOrNull(index++) ?: usageError("--$name needs a value")
                        values.getOrPut(name) { mutableListOf() } += value
                    }
                    else -> usageError("unknown option for this command")
                }
            }
            return Options(values)
        }
    }
}
